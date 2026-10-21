package com.example.yumoflatimagemanager

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.activity.result.ActivityResultLauncher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.R
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ConfigMigration
import com.example.yumoflatimagemanager.data.PrefKeys
import com.example.yumoflatimagemanager.data.TagConfig
import com.example.yumoflatimagemanager.data.AlbumConfig
import com.example.yumoflatimagemanager.data.ScrollPosition
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.media.AlbumPathManager
import com.example.yumoflatimagemanager.media.FileRenameManager
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.permissions.PermissionsManager
import com.example.yumoflatimagemanager.ui.screens.Screen
import com.example.yumoflatimagemanager.ui.AlbumManagerImpl
import com.example.yumoflatimagemanager.ui.SelectionManagerImpl
import com.example.yumoflatimagemanager.ui.ScreenManagerImpl
import com.example.yumoflatimagemanager.ui.UiStateManagerImpl
import com.example.yumoflatimagemanager.ui.RefreshManager
import com.example.yumoflatimagemanager.ui.RefreshManagerImpl
import com.example.yumoflatimagemanager.ui.createRefreshManager
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.utils.naturalCompare
import com.example.yumoflatimagemanager.utils.VideoIdentityUtils
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.model.TagFileManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import com.example.yumoflatimagemanager.data.local.AppDatabase
import com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl
import com.example.yumoflatimagemanager.domain.usecase.ObserveTagsUseCase
import com.example.yumoflatimagemanager.sync.OneDriveSyncWorker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.drop
import com.example.yumoflatimagemanager.media.TimeMetadataUpdater
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagReferenceEntity
import com.example.yumoflatimagemanager.data.local.MediaTagCrossRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import android.util.Log
import android.net.Uri
import androidx.core.content.FileProvider
import android.widget.Toast
import java.io.File

/**
 * MainViewModel 用于管理应用的主要状态和逻辑
 */
class MainViewModel private constructor(
    private val context: Context,
    isColdStart: Boolean,
    tagActions: com.example.yumoflatimagemanager.feature.tag.TagActions
) : ViewModel(), com.example.yumoflatimagemanager.feature.tag.TagActions by tagActions {
    /*
     * ── 文件导航（按关键词 grep 比数行号可靠）────────────────────────────
     * 已委托给 feature 包的部分：
     *   标签施加 → tagActions         水印 → watermarkOps            复制移动 → copyMoveOps
     *   删除 → deleteOps              排序 → tagSortOps              筛选引擎 → filterEngine
     *   相册加载 → albumLoadManager   元数据 → albumMetaManager      隐私 → albumPrivacyManager
     *   分享 → shareActions           时间 → mediaTimeManager        导航 → navCoordinator
     *   启动 → startupCoordinator     封面 → tagCoverManager         结构缓存 → tagStructureCache
     * 尚未抽出、仍散落本文件的域（见 ADR 0023 抽取计划）：
     *   [B] 媒体刷新/权限/网格/滚动   [C] 点击与选择分发
     * ─────────────────────────────────────────────────────────────────────
     */

    // 权限启动器
    lateinit var permissionLauncher: ActivityResultLauncher<Array<String>>
    
    // 媒体内容管理器
    val mediaContentManager = MediaContentManager(context)
    
    // 相册管理器
    private val albumManager = AlbumManagerImpl()
    
    // 选择管理器
    val selectionManager = SelectionManagerImpl()
    
    // 屏幕管理器
    private val screenManager = ScreenManagerImpl()
    
    // UI状态管理器
    private val uiStateManager = UiStateManagerImpl()
    
    // 配置管理器 - 替换原有的 preferencesManager
    // ConfigManager 是一个单例对象，直接使用即可
    
    // ============ 标签域依赖：TagViewModelNew 与标签仓库 ============
    // 使用新的 TagViewModel 来管理所有标签功能
    // 注意：使用 lazy 初始化以避免循环依赖，但确保在需要时已初始化
    private val _tagViewModel by lazy {
        com.example.yumoflatimagemanager.feature.tag.TagViewModelNew(context, mediaContentManager, tagRepo)
    }
    
    // 公开的标签视图模型，供UI组件使用
    val tagViewModel get() = _tagViewModel
    
    // 安全模式管理器
    private val secureModeManager = SecureModeManager
    
    // 刷新管理器
    private val refreshManager: RefreshManager = createRefreshManager(selectionManager, screenManager)

    // 数据层：Room 数据库 / 标签仓库 / 标签树 Flow
    private val db by lazy { AppDatabase.get(context) }
    private val tagRepo by lazy { FileTagRepositoryImpl(db.tagDao(), context) }
    val tagsFlow: Flow<List<com.example.yumoflatimagemanager.data.local.TagWithChildren>> =
        ObserveTagsUseCase(tagRepo).invoke()

    // 标签排序/分组（委托到 tagSortOps，与 TagSortManager 并行存在，见 ADR 0022 Q6）
    private val tagSortOps = com.example.yumoflatimagemanager.feature.tag.manager.TagSortOperations(
        scope = viewModelScope,
        tagsFlow = tagsFlow,
        tagRepo = tagRepo,
        onTriggerTagReferenceRefresh = { _tagViewModel.triggerTagReferenceRefresh() }
    )

    // 主题配置
    var selectedThemePresetId by mutableStateOf(ConfigManager.readThemeConfig().selectedPresetId)
        private set
    
    fun changeThemePreset(presetId: String) {
        selectedThemePresetId = presetId
        val config = ConfigManager.readThemeConfig()
        config.selectedPresetId = presetId
        ConfigManager.writeThemeConfig(config)
    }
    
    val availableThemePresets = com.example.yumoflatimagemanager.data.ThemePresets.allPresets
    
    // 媒体操作状态管理器（管理删除/移动/复制/水印的 UI 状态）
    val mediaOpState = com.example.yumoflatimagemanager.ui.MediaOperationStateManager()

    // 复制/移动操作（委托到 copyMoveOps，见 ADR 0022）
    private val copyMoveOps = com.example.yumoflatimagemanager.feature.mediaops.manager.CopyMoveOperations(
        context = context,
        scope = viewModelScope,
        selectionManager = selectionManager,
        mediaOpState = mediaOpState,
        ensurePermissionForFileOps = { ensureManageAllFilesPermissionForFileOps() },
        onRemoveImagesFromView = { ids -> removeImagesFromView(ids) },
        onAddMovedImageName = { name -> addMovedImageName(name) },
        onAddPendingOperationImageIds = { ids -> addPendingOperationImageIds(ids) },
        onRemovePendingOperationImageIds = { ids -> removePendingOperationImageIds(ids) },
        onRefreshMedia = { onDone -> refreshMedia(onDone) }
    )

    // 删除图片时的标签回收站建档（标签域，见 ADR 0022 ⑤3b）
    private val tagRecycleArchiver =
        com.example.yumoflatimagemanager.feature.tag.manager.TagRecycleArchiver(
            context = context,
            tagRepo = tagRepo
        )

    // 删除选中图片（委托到 deleteOps，见 ADR 0022 ⑤3b）
    private val deleteOps = com.example.yumoflatimagemanager.feature.mediaops.manager.DeleteOperations(
        context = context,
        scope = viewModelScope,
        selectionManager = selectionManager,
        mediaOpState = mediaOpState,
        imagesProvider = { images },
        onImagesChanged = { list -> images = list },
        onArchiveDeletedImages = { imagesToDelete -> tagRecycleArchiver.archiveDeletedImages(imagesToDelete) },
        onTriggerFilterUpdate = { triggerFilterUpdate() },
        onRefreshMedia = { refreshMedia() },
        onUpdateAllTagStatistics = { updateAllTagStatistics() }
    )

    // 以下为兼容委托属性（保持对外接口不变，新代码请直接使用 mediaOpState）
    var showAlbumSelectionScreen
        get() = mediaOpState.showAlbumSelectionScreen
        set(v) { mediaOpState.showAlbumSelectionScreen = v }
    // 相册选择屏幕的退出动画类型（委托到 copyMoveOps）
    val albumSelectionExitAnimation: com.example.yumoflatimagemanager.feature.mediaops.manager.AlbumSelectionExitAnimation
        get() = copyMoveOps.albumSelectionExitAnimation
    var showMoveCopyDialog
        get() = mediaOpState.showMoveCopyDialog
        set(v) { mediaOpState.showMoveCopyDialog = v }
    var selectedTargetAlbum
        get() = mediaOpState.selectedTargetAlbum
        set(v) { mediaOpState.selectedTargetAlbum = v }
    var showOperationProgressDialog
        get() = mediaOpState.showProgressDialog
        set(v) { mediaOpState.showProgressDialog = v }
    var operationProgress
        get() = mediaOpState.operationProgress
        set(v) { mediaOpState.operationProgress = v }
    var operationTotal
        get() = mediaOpState.operationTotal
        set(v) { mediaOpState.operationTotal = v }
    var currentOperationFileName
        get() = mediaOpState.currentOperationFileName
        set(v) { mediaOpState.currentOperationFileName = v }

    // 删除确认对话框
    var showDeleteConfirmDialog
        get() = mediaOpState.showDeleteConfirmDialog
        set(v) { mediaOpState.showDeleteConfirmDialog = v }

    // 私有相册确认对话框
    var showPrivateAlbumConfirmDialog by mutableStateOf(false)
        private set
    private var _privateAlbumConfirmAlbumsInfo by mutableStateOf<List<com.example.yumoflatimagemanager.ui.components.AlbumSubFoldersInfo>>(emptyList())
    val privateAlbumConfirmAlbumsInfo: List<com.example.yumoflatimagemanager.ui.components.AlbumSubFoldersInfo> get() = _privateAlbumConfirmAlbumsInfo
    private var _privateAlbumConfirmAction by mutableStateOf<(() -> Unit)?>(null)
    val privateAlbumConfirmAction: (() -> Unit)? get() = _privateAlbumConfirmAction

    // ==================== 水印委托对象 + 水印 UI 状态转发 ====================
    // 说明：水印的具体方法在文件末尾「水印方法」段，此处只是构造与状态转发
    private val watermarkOps = com.example.yumoflatimagemanager.feature.watermark.WatermarkOperations(
        context = context,
        db = db,
        scope = viewModelScope,
        selectionManager = selectionManager,
        images = { images },
        onRefreshMedia = { refreshMedia() },
        showProgressDialog = { showOperationProgressDialog = it },
        setOperationProgress = { operationProgress = it },
        setOperationTotal = { operationTotal = it },
        setOperationFileName = { currentOperationFileName = it }
    )
    
    var showWatermarkPresetDialog: Boolean
        get() = watermarkOps.showWatermarkPresetDialog
        set(v) { watermarkOps.showWatermarkPresetDialog = v }
    var showWatermarkEditor: Boolean
        get() = watermarkOps.showWatermarkEditor
        set(v) { watermarkOps.showWatermarkEditor = v }
    var showWatermarkPreview: Boolean
        get() = watermarkOps.showWatermarkPreview
        set(v) { watermarkOps.showWatermarkPreview = v }
    var showWatermarkSaveOption: Boolean
        get() = watermarkOps.showWatermarkSaveOption
        set(v) { watermarkOps.showWatermarkSaveOption = v }
    var watermarkPreviewTrigger: Int
        get() = watermarkOps.watermarkPreviewTrigger
        set(v) { watermarkOps.watermarkPreviewTrigger = v }
    val watermarkPresets: List<com.example.yumoflatimagemanager.data.WatermarkPreset>
        get() = watermarkOps.watermarkPresets
    val editingPreset: com.example.yumoflatimagemanager.data.WatermarkPreset?
        get() = watermarkOps.editingPreset
    var currentWatermarkState: com.example.yumoflatimagemanager.data.WatermarkState?
        get() = watermarkOps.currentWatermarkState
        set(v) { watermarkOps.currentWatermarkState = v }
    val imageWatermarkParamsList: List<com.example.yumoflatimagemanager.data.ImageWatermarkParams>?
        get() = watermarkOps.imageWatermarkParamsList
    val selectedWatermarkSaveOption: com.example.yumoflatimagemanager.data.WatermarkSaveOption?
        get() = watermarkOps.selectedWatermarkSaveOption
    
    var deleteConfirmMessage
        get() = mediaOpState.deleteConfirmMessage
        set(v) { mediaOpState.deleteConfirmMessage = v }

    // 标签展开状态与滚动位置持久化key
    private val PREF_ACTIVE_TAGS = PrefKeys.ACTIVE_TAGS
    private val PREF_EXCLUDED_TAGS = PrefKeys.EXCLUDED_TAGS
    private val PREF_EXPANDED_TAGS = PrefKeys.EXPANDED_TAGS
    private val PREF_EXPANDED_REFERENCED_TAGS = PrefKeys.EXPANDED_REFERENCED_TAGS
    private val PREF_TAG_DRAWER_SCROLL_INDEX = PrefKeys.TAG_DRAWER_SCROLL_INDEX
    private val PREF_GRID_SCROLL_INDEX = PrefKeys.GRID_SCROLL_INDEX
    private val PREF_GRID_SCROLL_OFFSET = PrefKeys.GRID_SCROLL_OFFSET

    // 过滤结果 StateFlow - 非阻塞式响应式数据流
    private val _filteredImagesFlow = MutableStateFlow<List<ImageItem>>(emptyList())
    val filteredImagesFlow: StateFlow<List<ImageItem>> = _filteredImagesFlow
    
    // 过滤状态：是否正在过滤
    private val _isFiltering = MutableStateFlow(false)
    val isFiltering: StateFlow<Boolean> = _isFiltering
    
    // 过滤缓存键已下沉到 FilterEngine
    private val filterEngine = com.example.yumoflatimagemanager.feature.filter.manager.FilterEngine(
        context = context,
        scope = viewModelScope,
        tagRepo = tagRepo,
        selectionManager = selectionManager,
        imagesProvider = { images },
        activeFilterIdsProvider = { _tagViewModel.activeTagFilterIds },
        excludedIdsProvider = { _tagViewModel.excludedTagIds },
        reconcilerMediaProvider = {
            mediaContentManager.allImages + mediaContentManager.allVideos + mediaContentManager.allPrivateImages
        },
        currentResultProvider = { _filteredImagesFlow.value },
        onResult = { result -> _filteredImagesFlow.value = result },
        onFilteringChanged = { filtering -> _isFiltering.value = filtering }
    )
    
    // 兼容性：保留旧的 getter 用于向后兼容，但现在它只是返回 Flow 的当前值
    @Deprecated("Use filteredImagesFlow.collectAsState() instead", ReplaceWith("filteredImagesFlow.value"))
    val filteredImages: List<ImageItem>
        get() = _filteredImagesFlow.value

    // 清理过滤缓存并触发重新过滤（委托到 filterEngine，见 ADR 0022）
    private fun clearFilterCache() = filterEngine.clearFilterCache()

    /**
     * 异步触发过滤更新 - 在后台线程执行，不阻塞主线程（委托到 filterEngine）
     */
    private fun triggerFilterUpdate() = filterEngine.triggerFilterUpdate()
    
    // ============ 标签统计（ADR 0014：统一收敛到 TagStatisticsManager，事件驱动失效） ============
    // 唯一实现与唯一缓存在 TagStatisticsManager（经 TagViewModelNew 代理）；
    // 失效由 TagFileManager.tagChanges 事件驱动，不再保留第二套缓存与手动 clear。

    fun updateTagStatistics(tagId: Long) = _tagViewModel.updateTagStatistics(tagId)

    fun updateTagStatisticsBatch(tagIds: List<Long>) = _tagViewModel.updateTagStatisticsBatch(tagIds)

    fun updateTagStatisticsBatchIfNeeded(tagIds: List<Long>) = _tagViewModel.updateTagStatisticsBatchIfNeeded(tagIds)

    fun clearTagStatisticsCache() = _tagViewModel.clearTagStatisticsCache()

    // ============ 标签结构缓存 + 封面（委托到 TagStructureCache / TagCoverManager，见 ADR 0022） ============

    private val tagStructureCache =
        com.example.yumoflatimagemanager.feature.tag.manager.TagStructureCache(tagRepo)

    private val tagCoverManager = com.example.yumoflatimagemanager.feature.tag.manager.TagCoverManager(
        tagRepo = tagRepo,
        scope = viewModelScope,
        tagCoverUrisProvider = { tagCoverUris },
        onTagCoverUrisChanged = { uris -> tagCoverUris = uris },
        mediaPoolProvider = {
            mediaContentManager.allImages + mediaContentManager.allVideos + mediaContentManager.allPrivateImages
        },
        mediaUriSetProvider = { mediaContentManager.mediaUriSet }
    )

    // 失效结构缓存（结构变化时整体失效）
    private fun invalidateTagStructureCache() = tagStructureCache.invalidate()

    // 为 UI 加载任意标签的 TagWithChildren（含直接引用标签与直接引用）
    suspend fun getTagWithChildrenForUi(tagId: Long) =
        tagStructureCache.getTagWithChildrenForUi(tagId)

    // 获取某父标签下「子标签网格」需要的全部卡片数据
    suspend fun getTagGridChildren(parentTagId: Long) =
        tagStructureCache.getTagGridChildren(parentTagId)

    // 封面回写入队（去抖合并落盘）
    fun queueTagCoverPersist(tagId: Long, uri: Uri?) = tagCoverManager.queueTagCoverPersist(tagId, uri)

    // 一次性把待持久化封面写入 tagCoverUris（内存态 + album.json）
    private fun flushPendingTagCovers() = tagCoverManager.flushPendingTagCovers()

    // 清理残留封面 key（删除/合并标签时联动移除）
    private fun removeTagCoverPersistence(tagId: Long) = tagCoverManager.removeTagCoverPersistence(tagId)

    // 启动时扫一次兜底，防止 tagCoverUris 无界堆积
    private suspend fun pruneStaleTagCovers() = tagCoverManager.pruneStaleTagCovers()

    // 获取标签的第一张图片路径（用于标签相册封面）
    suspend fun getFirstMediaPathForTag(tagId: Long) = tagCoverManager.getFirstMediaPathForTag(tagId)

    // 获取标签相册排序后的第一张图片URI（用于封面）
    suspend fun getFirstMediaUriForTag(
        tagId: Long,
        sortConfig: com.example.yumoflatimagemanager.data.SortConfig
    ) = tagCoverManager.getFirstMediaUriForTag(tagId, sortConfig)

    // 校验持久化封面 URI 是否仍指向当前媒体池中的有效条目
    fun isTagCoverUriValid(uri: Uri): Boolean = tagCoverManager.isTagCoverUriValid(uri)

    // ==================== [B] 滚动位置 · 媒体刷新 · 权限 · 网格列数（散落本文件，待抽为 MediaActions） ====================

    // 保存/恢复网格滚动位置
    fun saveGridScroll(firstIndex: Int, firstOffset: Int) {
        // 从配置文件读取当前相册配置
        val albumConfig = ConfigManager.readAlbumConfig()
        // 更新默认相册的滚动位置
        albumConfig.gridScrollPositions["default"] = ScrollPosition(firstIndex, firstOffset)
        // 保存回配置文件
        ConfigManager.writeAlbumConfig(albumConfig)
    }
    
    fun loadGridScroll(): Pair<Int, Int> {
        // 从配置文件读取当前相册配置
        val albumConfig = ConfigManager.readAlbumConfig()
        // 获取默认相册的滚动位置
        val scrollPosition = albumConfig.gridScrollPositions["default"] ?: ScrollPosition()
        return scrollPosition.index to scrollPosition.offset
    }
    
    /**
     * 清除已保存的滚动位置数据
     */
    fun clearSavedScrollPosition() {
        // 从配置文件读取当前相册配置
        val albumConfig = ConfigManager.readAlbumConfig()
        // 清除默认相册的滚动位置
        albumConfig.gridScrollPositions.remove("default")
        // 保存回配置文件
        ConfigManager.writeAlbumConfig(albumConfig)
    }
    
    /**
     * 应用重启时清除滚动位置（在Application中调用）
     */
    fun clearScrollPositionOnAppRestart() {
        clearSavedScrollPosition()
    }
    
    // 当前选中的相册
    val selectedAlbum: Album?
        get() = albumManager.selectedAlbum
    
    // 是否处于选择模式
    val isSelectionMode: Boolean
        get() = selectionManager.isSelectionMode
    
    // 当前选中的图片列表
    val selectedImages: List<ImageItem>
        get() = selectionManager.selectedImages
    
    // 当前显示的屏幕
    val currentScreen: Screen
        get() = screenManager.currentScreen
    
    // 获取刷新key，用于强制组件重新创建
    val refreshKey: Int
        get() = refreshManager.refreshKey
    
    // 获取相册列表 - 使用可观察的状态变量
    var mainAlbums: List<Album> by mutableStateOf(emptyList())
        private set
    
    var customAlbums: List<Album> by mutableStateOf(emptyList())
        private set
    
    // 标签相册封面URI映射（tagId -> coverUri），排序变化后自动更新
    var tagCoverUris: Map<Long, Uri?> by mutableStateOf(emptyMap())
        private set
    
    val mergedAlbums: List<Album>
        get() = albumManager.mergedAlbums
    
    // 所有相册列表
    val albums: List<Album>
        get() = mergedAlbums
    
    // ==================== [C] 屏幕导航 · 点击与选择分发（散落本文件，待抽为 SelectionActions） ====================

    // 导航到相册列表
    fun navigateToAlbums() {
        // 清空移动图片标记
        clearMovedImages()
        // 只刷新选择模式状态，不刷新所有UI状态
        refreshManager.refreshSelectionMode()
        screenManager.navigateToAlbums()
        // 同化检查（返回主页面时触发）
        com.example.yumoflatimagemanager.secure.SecureModeManager.requestAssimilation(context)
    }

    // 导航到设置页面
    fun navigateToSettings() {
        // 进入设置时也刷新选择模式状态
        refreshManager.refreshSelectionMode()
        screenManager.navigateToSettings()
    }

    // 导航到关于页面
    fun navigateToAbout() {
        // 进入关于页时也刷新选择模式状态
        refreshManager.refreshSelectionMode()
        screenManager.navigateToAbout()
    }
    
    // 导航到分类相册编辑页面
    fun navigateToAlbumEdit() {
        refreshManager.refreshSelectionMode()
        screenManager.navigateToAlbumEdit()
    }
    
    // 更新滚动位置
    fun updateScrollPosition(isNearTop: Boolean) {
        uiStateManager.updateScrollPosition(isNearTop)
    }
    
    // 刷新媒体内容
    fun refreshMedia(onDone: (() -> Unit)? = null) {
        // 先异步加载所有媒体内容，然后再加载相册数据
        viewModelScope.launch {
            // 在IO线程中异步加载媒体内容和私密相册内容
            withContext(Dispatchers.IO) {
                mediaContentManager.loadAllMedia()
                // 在IO线程预加载私密相册内容，避免loadAlbumData在主线程执行文件I/O
                val privateIds = com.example.yumoflatimagemanager.secure.SecureModeManager.getPrivateAlbumIds(context)
                if (privateIds.isNotEmpty()) {
                    mediaContentManager.loadPrivateContent(context, privateIds)
                } else if (mediaContentManager.privateAlbums.isNotEmpty()) {
                    mediaContentManager.loadPrivateContent(context, emptyList())
                }
            }

            // 在主线程中更新UI数据（loadPrivateContent缓存已命中，不阻塞）
            withContext(Dispatchers.Main) {
                loadAlbumData()
                // 刷新标签统计信息
                updateAllTagStatistics()
                onDone?.invoke()
            }
        }
    }
    
    /**
     * 刷新UI状态
     */
    fun refreshUI() {
        refreshManager.refreshAll()
    }
    
    /**
     * 从当前视图立即移除指定 ID 的图片，不等 refreshMedia。
     * 适用于删除、移动等操作后，用户即时看到变化。
     */
    private fun removeImagesFromView(imageIds: Set<String>) {
        viewModelScope.launch(Dispatchers.Main) {
            images = images.filter { it.id !in imageIds }
            _filteredImagesFlow.value = _filteredImagesFlow.value.filter { it.id !in imageIds }
        }
    }
    
    // 当前相册的网格列数
    var gridColumnCount by mutableStateOf(4)
    
    // 主页面相册列表的网格列数
    var albumsGridColumnCount by mutableStateOf(4)

    private fun hasStoragePermission(): Boolean {
        return PermissionsManager.hasRequiredPermissions(context)
    }
    
    /**
     * 获取当前屏幕方向
     * @return Configuration.ORIENTATION_PORTRAIT 或 Configuration.ORIENTATION_LANDSCAPE
     */
    private fun getCurrentOrientation(): Int {
        return context.resources.configuration.orientation
    }
    
    /**
     * 根据屏幕方向更新主页面网格列数
     */
    fun updateAlbumsGridColumnCountForOrientation() {
        if (!hasStoragePermission()) return
        val orientation = getCurrentOrientation()
        val albumConfig = ConfigManager.readAlbumConfig()
        albumsGridColumnCount = when (orientation) {
            android.content.res.Configuration.ORIENTATION_LANDSCAPE -> {
                albumConfig.albumsGridColumns.landscape
            }
            else -> {
                albumConfig.albumsGridColumns.portrait
            }
        }
    }
    
    /**
     * 根据屏幕方向更新当前相册网格列数
     */
    private fun updateGridColumnCountForOrientation(album: Album) {
        if (!hasStoragePermission()) return
        val orientation = getCurrentOrientation()
        val albumConfig = ConfigManager.readAlbumConfig()
        val gridColumns = albumConfig.gridColumns[album.id]
        gridColumnCount = when (orientation) {
            android.content.res.Configuration.ORIENTATION_LANDSCAPE -> {
                gridColumns?.landscape ?: 6
            }
            else -> {
                gridColumns?.portrait ?: 4
            }
        }
    }
    
    // 相册中的图片列表
    var images: List<ImageItem> by mutableStateOf(emptyList())
        private set
    
    // 滚动位置状态
    val isAlbumDetailNearTop: Boolean
        get() = uiStateManager.isNearTop
    
    // 已移动图片的文件名集合（当前视图有效，离开页面清空）
    private var _movedImageNames by mutableStateOf<Set<String>>(emptySet())
    val movedImageNames: Set<String> get() = _movedImageNames
    
    fun addMovedImageName(name: String) {
        _movedImageNames = _movedImageNames + name
    }
    
    fun clearMovedImages() {
        _movedImageNames = emptySet()
    }
    
    // 进行中的移动/复制操作涉及的图片 id（乐观更新期间防止缓存闪回）
    private var _pendingOperationImageIds by mutableStateOf<Set<String>>(emptySet())
    val pendingOperationImageIds: Set<String> get() = _pendingOperationImageIds
    
    private fun addPendingOperationImageIds(ids: Set<String>) {
        _pendingOperationImageIds = _pendingOperationImageIds + ids
    }
    
    private fun removePendingOperationImageIds(ids: Set<String>) {
        _pendingOperationImageIds = _pendingOperationImageIds - ids
    }
    
    // 打标签后的边框闪烁状态（绿=新增，红=已存在重复）
    private var _tagFlashGreen by mutableStateOf<Set<String>>(emptySet())
    private var _tagFlashRed by mutableStateOf<Set<String>>(emptySet())
    val tagFlashGreen: Set<String> get() = _tagFlashGreen
    val tagFlashRed: Set<String> get() = _tagFlashRed

    /** 供 [com.example.yumoflatimagemanager.feature.tag.manager.TagActionsImpl] 写入闪烁状态 */
    private fun applyTagFlashState(green: Set<String>, red: Set<String>) {
        _tagFlashGreen = green
        _tagFlashRed = red
    }
    
    // 创建相册对话框是否显示
    val showCreateAlbumDialog: Boolean
        get() = uiStateManager.isCreateAlbumDialogVisible
    
    // 初始化（启动编排委托到 StartupCoordinator，见 ADR 0022 ⑤1）
    private val startupCoordinator = com.example.yumoflatimagemanager.startup.StartupCoordinator(
        context = context,
        scope = viewModelScope,
        mediaContentManager = mediaContentManager,
        isColdStart = isColdStart,
        tagsFlow = tagsFlow,
        host = object : com.example.yumoflatimagemanager.startup.StartupCoordinator.StartupHost {
            override fun clearScrollPositionOnAppRestart() = this@MainViewModel.clearScrollPositionOnAppRestart()
            override fun restoreTagStates() { _tagViewModel.restoreAllTagStates() }
            override fun updateGridColumnCountForOrientation() = this@MainViewModel.updateAlbumsGridColumnCountForOrientation()
            override fun loadWatermarkPresets() = watermarkOps.loadWatermarkPresets()
            override fun invalidateTagStructureCache() = this@MainViewModel.invalidateTagStructureCache()
            override suspend fun pruneStaleTagCovers() = this@MainViewModel.pruneStaleTagCovers()
            override fun updateAlbumsFromCache(albums: List<Album>) = this@MainViewModel.updateAlbumsFromCache(albums)
            override fun loadAlbumData() = this@MainViewModel.loadAlbumData()
            override suspend fun saveCacheAndWarmup() = this@MainViewModel.saveCacheAndWarmup()
        }
    )

    /**
     * 启动初始化。**必须由宿主在构造完成后显式调用**（MainActivity 构造后立即调 start()）。
     *
     * 不能放回 init 块：initialize() 会同步回调本类的委托方法
     * （clearScrollPositionOnAppRestart / updateAlbumsGridColumnCountForOrientation），
     * 而这些方法搬进各域 impl 后要经由 hostProvider 读取实例状态；构造尚未返回时
     * 实例引用还没赋值，会直接抛 UninitializedPropertyAccessException。见 ADR 0023。
     */
    fun start() {
        startupCoordinator.initialize()
    }

    // ==================== 相册数据加载（委托到 albumLoadManager，见 ADR 0022 ⑤2） ====================

    private val albumLoadManager =
        com.example.yumoflatimagemanager.feature.album.manager.AlbumLoadManager(
            context = context,
            scope = viewModelScope,
            mediaContentManager = mediaContentManager,
            albumManager = albumManager,
            pendingOperationImageIdsProvider = { _pendingOperationImageIds },
            onMainAlbumsChanged = { albums -> mainAlbums = albums },
            onCustomAlbumsChanged = { albums -> customAlbums = albums },
            onImagesChanged = { list -> images = list },
            onUpdateAllTagStatistics = { updateAllTagStatistics() },
            onUpdateGridColumnCount = { album -> updateGridColumnCountForOrientation(album) },
            onTriggerFilterUpdate = { triggerFilterUpdate() },
            onLoadTagAlbumImages = { album -> loadTagAlbumImages(album) }
        )

    private suspend fun saveCacheAndWarmup() = albumLoadManager.saveCacheAndWarmup()

    private fun updateAlbumsFromCache(cachedAlbums: List<Album>) = albumLoadManager.updateAlbumsFromCache(cachedAlbums)

    private suspend fun loadLatestDataAsyncWithoutUIUpdate() = albumLoadManager.loadLatestDataAsyncWithoutUIUpdate()

    private suspend fun loadLatestDataAsync() = albumLoadManager.loadLatestDataAsync()

    private fun sortAlbums(albums: List<Album>, sortConfig: SortConfig): List<Album> =
        albumLoadManager.sortAlbums(albums, sortConfig)

    private fun loadAlbumData() = albumLoadManager.loadAlbumData()

    fun loadAllDataAsync() = albumLoadManager.loadAllDataAsync()

    fun loadAlbumImages(album: Album) = albumLoadManager.loadAlbumImages(album)

    /**
     * 触发随机排序的种子刷新（用户点击设置中的"重新随机排序"按钮时调用）
     */
    fun triggerRandomRefresh() {
        com.example.yumoflatimagemanager.media.MediaManager.triggerManualRefresh()
        selectedAlbum?.let { album ->
            val globalRandomConfig = ConfigManager.readAlbumConfig().randomConfig ?: com.example.yumoflatimagemanager.data.RandomConfig()
            val currentRandomConfig = album.sortConfig.randomConfig ?: com.example.yumoflatimagemanager.data.RandomConfig()
            // 随机模式已改为全局配置（设置页），刷新时整体同步，避免相册快照残留旧模式
            val mergedRandomConfig = currentRandomConfig.copy(
                mode = globalRandomConfig.mode,
                timeWindowHours = globalRandomConfig.timeWindowHours,
                similarityThreshold = globalRandomConfig.similarityThreshold,
                newImagePosition = globalRandomConfig.newImagePosition
            )
            val updatedConfig = album.sortConfig.copy(randomConfig = mergedRandomConfig)
            updateAlbumSortConfig(album, updatedConfig)
        }
        Toast.makeText(context, "已刷新随机排序", Toast.LENGTH_SHORT).show()
    }

    /**
     * 确保存储权限（特别是“管理所有文件”）满足文件操作需求
     */
    private fun ensureManageAllFilesPermissionForFileOps(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !PermissionsManager.isManageAllFilesGranted()) {
            viewModelScope.launch(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    "需要“管理所有文件”权限才能执行此操作，请在设置中授权",
                    Toast.LENGTH_LONG
                ).show()
                PermissionsManager.openManageAllFilesPermissionSettings(context)
            }
            return false
        }
        
        if (!PermissionsManager.hasRequiredPermissions(context)) {
            viewModelScope.launch(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    "存储权限不足，请授予后重试",
                    Toast.LENGTH_LONG
                ).show()
            }
            return false
        }
        
        return true
    }
    
    /**
     * 检查是否拥有所有必要的权限
     */
    fun hasRequiredPermissions(): Boolean {
        return PermissionsManager.hasRequiredPermissions(context)
    }
    
    /**
     * 请求媒体权限
     */
    fun requestPermission() {
        val permissions = PermissionsManager.getPermissionsToRequest(context)
        permissionLauncher.launch(permissions)
    }

    /**
     * 存储权限授予后的回调
     * 重新加载配置，避免默认值覆盖磁盘数据
     */
    fun onStoragePermissionGranted() {
        ConfigManager.clearCache()
        // 重新加载标签与网格配置到内存
        _tagViewModel.restoreAllTagStates()
        updateAlbumsGridColumnCountForOrientation()
        selectedAlbum?.let { updateGridColumnCountForOrientation(it) }
    }
    
    /**
     * 加载媒体数据
     */
    fun loadMediaData() {
        // 使用异步方式重新加载所有媒体内容，确保权限变更后能获取最新数据
        refreshMedia()
    }
    
    /**
     * 处理相册点击
     */
    fun onAlbumClick(album: Album) {
        // 分类相册：首次无配置时进入编辑页
        if (album.type == AlbumType.GROUPED) {
            val childIds = ConfigManager.readAlbumConfig().groupedAlbumChildIds
            if (childIds.isEmpty()) {
                screenManager.navigateToAlbumEdit()
                return
            }
        }

        // 只刷新选择模式状态，不刷新所有UI状态
        refreshManager.refreshSelectionMode()
        
        // 切换到相册详情屏幕
        screenManager.navigateToAlbumDetail()
        
        // 选中该相册
        albumManager.switchToAlbum(album)
        
        // 加载该相册的图片
        loadAlbumImages(album)
    }

    // ==================== 标签虚拟相册（委托到 tagAlbumProvider，见 ADR 0022 ⑤4） ====================

    private val tagAlbumProvider =
        com.example.yumoflatimagemanager.feature.tag.manager.TagAlbumProvider(
            context = context,
            scope = viewModelScope,
            tagRepo = tagRepo,
            mediaContentManager = mediaContentManager,
            albumManager = albumManager,
            screenManager = screenManager,
            filterEngine = filterEngine,
            clearAllTagFilters = { _tagViewModel.clearAllTagFilters() },
            imagesProvider = { images },
            onImagesChanged = { list -> images = list },
            onUpdateGridColumnCount = { album -> updateGridColumnCountForOrientation(album) },
            pendingOperationImageIdsProvider = { _pendingOperationImageIds }
        )

    fun openTagAsAlbum(tagId: Long) = tagAlbumProvider.openTagAsAlbum(tagId)
    fun openTagAsAlbum(tagId: Long, tagName: String) = tagAlbumProvider.openTagAsAlbum(tagId, tagName)
    private fun loadTagAlbumImages(album: Album) = tagAlbumProvider.loadTagAlbumImages(album)
    suspend fun getTagAlbumImages(
        tagId: Long,
        sortConfig: SortConfig = ConfigManager.readAlbumConfig().sortConfigs["tag_$tagId"] ?: SortConfig()
    ): List<ImageItem> = tagAlbumProvider.getTagAlbumImages(tagId, sortConfig)

    /**
     * 处理图片点击
     */
    fun onImageClick(image: ImageItem) {
        if (isSelectionMode) {
            // 选择模式下，点击图片切换选择状态
            selectionManager.selectImage(image)
        } else {
            // 非选择模式下，图片查看功能已移至UI层处理
        }
    }
    
    /**
     * 处理图片长按
     */
    fun onImageLongClick(image: ImageItem): Boolean {
        if (!isSelectionMode) {
            // 非选择模式下，长按图片进入选择模式并选中当前项
            selectionManager.toggleSelectionMode()
            // 立即选中当前项，作为锚点
            selectionManager.selectImage(image)
        }
        return true
    }
    
    /**
     * 处理图片滑动选择
     */
    fun onImageDragSelect(imagesToSelect: List<ImageItem>) {
        // 直接同步选中列表到外部的SelectionManager，避免调用selectImages的复杂逻辑
        // 这样可以确保单击操作的结果正确同步，不会被selectImages的条件判断干扰
        if (isSelectionMode) {
            // 直接设置选中列表，不通过selectImages方法
            val currentSelected = selectionManager.selectedImages.toMutableList()
            currentSelected.clear()
            currentSelected.addAll(imagesToSelect)
            selectionManager.selectedImages = currentSelected
        }
    }
    
    /**
     * 切换选择模式
     */
    fun toggleSelectionMode() {
        selectionManager.toggleSelectionMode()
    }
    
    /**
     * 全选或取消全选图片
     */
    fun selectAllImages() {
        selectionManager.selectAllImages(filteredImages)
    }
    
    /**
     * 处理相册点击
     */
    fun onAlbumSelect(album: Album) {
        if (isSelectionMode) {
            // 选择模式下，点击相册切换选择状态
            selectionManager.selectAlbum(album)
        }
    }
    
    /**
     * 处理相册长按
     */
    fun onAlbumLongClick(album: Album): Boolean {
        if (!isSelectionMode) {
            // 非选择模式下，长按相册进入选择模式
            selectionManager.toggleSelectionMode()
            selectionManager.selectAlbum(album)
        }
        return true
    }
    
    /**
     * 全选或取消全选相册
     */
    fun selectAllAlbums() {
        val allAlbums = mergedAlbums
        selectionManager.selectAllAlbums(allAlbums)
    }
    
    /**
     * 检查相册是否被选中
     */
    fun isAlbumSelected(album: Album): Boolean {
        return selectionManager.isAlbumSelected(album)
    }
    
    /**
     * 获取选中的相册列表
     */
    val selectedAlbums: List<Album>
        get() = selectionManager.selectedAlbums
        
    /**
     * 获取选中的相册列表（用于AlbumsScreen）
     */
    fun getSelectedAlbumsList(): List<Album> {
        return selectedAlbums
    }
    
    // ==================== 相册隐私切换（委托到 albumPrivacyManager，见 ADR 0022 ⑤5） ====================

    private val albumPrivacyManager =
        com.example.yumoflatimagemanager.feature.secure.manager.AlbumPrivacyManager(
            context = context,
            scope = viewModelScope,
            selectionManager = selectionManager,
            mediaContentManager = mediaContentManager,
            findAlbumRealPath = { albumId -> getAlbumRealPath(albumId) },
            onRequestSubfolderConfirm = { albumsInfo, onConfirm ->
                showPrivateAlbumConfirmDialog(albumsInfo, onConfirm)
            },
            onLoadAlbumData = { loadAlbumData() }
        )

    fun toggleSelectedAlbumsPrivacy() = albumPrivacyManager.toggleSelectedAlbumsPrivacy()
    
    // ==================== 删除选中图片（委托到 deleteOps，见 ADR 0022 ⑤3b） ====================

    fun showDeleteConfirmDialog() = deleteOps.showDeleteConfirmDialog()
    fun hideDeleteConfirmDialog() = deleteOps.hideDeleteConfirmDialog()
    fun confirmDeleteSelectedImages() = deleteOps.confirmDeleteSelectedImages()
    fun deleteSelectedImages() = deleteOps.deleteSelectedImages()

    /**
     * 显示私有相册确认对话框
     */
    private fun showPrivateAlbumConfirmDialog(albumsInfo: List<com.example.yumoflatimagemanager.ui.components.AlbumSubFoldersInfo>, onConfirm: () -> Unit) {
        _privateAlbumConfirmAlbumsInfo = albumsInfo
        _privateAlbumConfirmAction = onConfirm
        showPrivateAlbumConfirmDialog = true
    }

    /**
     * 隐藏私有相册确认对话框
     */
    fun hidePrivateAlbumConfirmDialog() {
        showPrivateAlbumConfirmDialog = false
        _privateAlbumConfirmAction = null
    }
    
    // ==================== 相册元数据与配置（委托到 albumMetaManager，见 ADR 0022 ⑤3a） ====================

    private val albumMetaManager =
        com.example.yumoflatimagemanager.feature.album.manager.AlbumMetadataManager(
            context = context,
            scope = viewModelScope,
            mediaContentManager = mediaContentManager,
            albumManager = albumManager,
            selectionManager = selectionManager,
            uiStateManager = uiStateManager,
            ensurePermissionForFileOps = { ensureManageAllFilesPermissionForFileOps() },
            orientationProvider = { getCurrentOrientation() },
            onLoadAlbumData = { loadAlbumData() },
            onLoadAlbumImages = { album -> loadAlbumImages(album) },
            onInvalidateFilterCache = { filterEngine.invalidateCache() },
            onGetFirstMediaUriForTag = { tagId, sortConfig -> getFirstMediaUriForTag(tagId, sortConfig) },
            mainAlbumsProvider = { mainAlbums },
            onMainAlbumsChanged = { albums -> mainAlbums = albums },
            customAlbumsProvider = { customAlbums },
            onCustomAlbumsChanged = { albums -> customAlbums = albums },
            tagCoverUrisProvider = { tagCoverUris },
            onTagCoverUrisChanged = { uris -> tagCoverUris = uris },
            onGridColumnCountChanged = { value -> gridColumnCount = value },
            onAlbumsGridColumnCountChanged = { value -> albumsGridColumnCount = value }
        )

    fun deleteSelectedAlbums() = albumMetaManager.deleteSelectedAlbums()
    fun createNewAlbum(name: String) = albumMetaManager.createNewAlbum(name)
    fun canRenameSelectedAlbum(): Boolean = albumMetaManager.canRenameSelectedAlbum()
    fun getSingleSelectedCustomAlbum(): Album? = albumMetaManager.getSingleSelectedCustomAlbum()
    fun canEditSelectedAlbum(): Boolean = albumMetaManager.canEditSelectedAlbum()
    fun getAlbumRealPath(albumId: String): String? = albumMetaManager.getAlbumRealPath(albumId)
    fun isValidAlbumPath(path: String?): Boolean = albumMetaManager.isValidAlbumPath(path)
    fun formatAlbumPath(path: String?): String? = albumMetaManager.formatAlbumPath(path)
    fun getAlbumDisplayNameFromPath(path: String?): String = albumMetaManager.getAlbumDisplayNameFromPath(path)
    fun renameAlbum(album: Album, newName: String): Boolean = albumMetaManager.renameAlbum(album, newName)
    fun saveGroupedAlbumChildIds(ids: List<String>) = albumMetaManager.saveGroupedAlbumChildIds(ids)
    fun getGroupedAlbumChildIds(): List<String> = albumMetaManager.getGroupedAlbumChildIds()
    fun updateAlbumSortConfig(album: Album, sortConfig: SortConfig) = albumMetaManager.updateAlbumSortConfig(album, sortConfig)
    fun updateVirtualAlbumCover(tagId: Long, sortConfig: SortConfig) = albumMetaManager.updateVirtualAlbumCover(tagId, sortConfig)
    fun setAlbumsSortConfig(sortConfig: SortConfig) = albumMetaManager.setAlbumsSortConfig(sortConfig)
    fun updateMainAlbumsSortConfig(sortConfig: SortConfig) = albumMetaManager.updateMainAlbumsSortConfig(sortConfig)
    fun updateAlbumsSortConfig(sortConfig: SortConfig) = albumMetaManager.updateAlbumsSortConfig(sortConfig)
    fun updateAlbumGridColumns(album: Album, columns: Int) = albumMetaManager.updateAlbumGridColumns(album, columns)
    fun updateAlbumsGridColumns(columns: Int) = albumMetaManager.updateAlbumsGridColumns(columns)
    
    /**
     * 处理返回按钮点击
     */
    // 返回键编排（委托到 navCoordinator，见 ADR 0022 ⑤4）
    private val navCoordinator = com.example.yumoflatimagemanager.feature.nav.NavigationCoordinator(
        host = object : com.example.yumoflatimagemanager.feature.nav.NavigationCoordinator.NavigationHost {
            override fun isSelectionMode(): Boolean = this@MainViewModel.isSelectionMode
            override fun clearSelectionAndExitSelectionMode() {
                selectionManager.clearSelection()
                selectionManager.toggleSelectionMode()
            }
            override fun isCreateAlbumDialogVisible(): Boolean = this@MainViewModel.showCreateAlbumDialog
            override fun hideCreateAlbumDialog() { uiStateManager.hideCreateAlbumDialog() }
            override fun isInAlbumDetail(): Boolean = this@MainViewModel.currentScreen is Screen.AlbumDetail
            override fun refreshSelectionMode() { refreshManager.refreshSelectionMode() }
            override fun screenBack() { screenManager.handleBackPress() }
        }
    )

    fun handleBackPress() = navCoordinator.handleBackPress()
    
    // 此处的对话框显示/隐藏方法已在文件上方提供，不再重复定义
    
    /**
     * 检查图片是否被选中
     */
    fun isImageSelected(image: ImageItem): Boolean {
        return selectionManager.isImageSelected(image)
    }
    
    /**
     * 释放资源
     */
    override fun onCleared() {
        super.onCleared()
        mediaContentManager.release()
    }

    // 时间属性更新（委托到 mediaTimeManager，见 ADR 0022 ⑤6）
    private val mediaTimeManager = com.example.yumoflatimagemanager.feature.mediaops.manager.MediaTimeManager(
        context = context,
        scope = viewModelScope,
        selectionManager = selectionManager,
        onRefreshMedia = { refreshMedia() }
    )

    // 时间属性更新入口：对选中图片批量更新拍摄或修改时间
    fun updateSelectedTakenTime(takenTimeMillis: Long) = mediaTimeManager.updateSelectedTakenTime(takenTimeMillis)

    // 将选中图片的修改时间与拍摄时间批量设为当前时间（按网格顺序每秒递减，保持原有先后）
    fun updateSelectedModifyTimeToNow(orderedTargets: List<ImageItem>) =
        mediaTimeManager.updateSelectedModifyTimeToNow(orderedTargets)
    
    // ==================== 分享与临时展示（委托到 shareActions，见 ADR 0022 ⑤6） ====================

    private val shareActions = com.example.yumoflatimagemanager.feature.share.manager.ShareActions(
        context = context,
        scope = viewModelScope,
        selectionManager = selectionManager
    )

    fun shareSelectedImages() = shareActions.shareSelectedImages()

    fun temporaryExposeSelectedImages() = shareActions.temporaryExposeSelectedImages()

    // ==================== 标签排序/分组（委托到 tagSortOps，见 ADR 0022） ====================

    fun moveTag(fromIndex: Int, toIndex: Int) = tagSortOps.moveTag(fromIndex, toIndex)
    fun moveTagInGroup(
        fromIndex: Int,
        toIndex: Int,
        isWithReferences: Boolean,
        visibleTags: List<com.example.yumoflatimagemanager.data.local.TagWithChildren>
    ) = tagSortOps.moveTagInGroup(fromIndex, toIndex, isWithReferences, visibleTags)
    fun refreshTags() = tagSortOps.refreshTags()
    fun moveChildTag(parentTagId: Long, fromIndex: Int, toIndex: Int) = tagSortOps.moveChildTag(parentTagId, fromIndex, toIndex)
    fun resetTagSort() = tagSortOps.resetTagSort()
    fun resetReferencedTagSort(parentTagId: Long) = tagSortOps.resetReferencedTagSort(parentTagId)
    fun checkAndFixAllSortOrders() = tagSortOps.checkAndFixAllSortOrders()
    fun moveTagToCorrectGroup(tagId: Long, hasReferences: Boolean) = tagSortOps.moveTagToCorrectGroup(tagId, hasReferences)
    fun handleTagGroupSwitch(tagId: Long, hasReferences: Boolean) = tagSortOps.handleTagGroupSwitch(tagId, hasReferences)
    fun setNewTagDefaultPosition(tagId: Long) = tagSortOps.setNewTagDefaultPosition(tagId)
    
    // ==================== 文件操作相关方法（委托到 copyMoveOps） ====================

    fun showAlbumSelection() = copyMoveOps.showAlbumSelection()
    fun hideAlbumSelection() = copyMoveOps.hideAlbumSelection()
    fun selectTargetAlbum(album: Album) = copyMoveOps.selectTargetAlbum(album)
    fun hideMoveCopyDialog() = copyMoveOps.hideMoveCopyDialog()
    fun performMoveOperation() = copyMoveOps.performMoveOperation()
    fun performCopyOperation() = copyMoveOps.performCopyOperation()
    fun cancelCurrentOperation() = copyMoveOps.cancelCurrentOperation()

    // ==================== 水印方法（委托到 watermarkOps） ====================
    
    fun showWatermarkDialog() = watermarkOps.showWatermarkDialog()
    fun selectWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) = watermarkOps.selectWatermarkPreset(preset)
    fun confirmWatermarkPosition(state: com.example.yumoflatimagemanager.data.WatermarkState) = watermarkOps.confirmWatermarkPosition(state)
    fun confirmWatermarkPositionWithParams(
        paramsList: List<com.example.yumoflatimagemanager.data.ImageWatermarkParams>,
        preset: com.example.yumoflatimagemanager.data.WatermarkPreset
    ) = watermarkOps.confirmWatermarkPositionWithParams(paramsList, preset)
    fun confirmWatermarkSaveOption(option: com.example.yumoflatimagemanager.data.WatermarkSaveOption) = watermarkOps.confirmWatermarkSaveOption(option)
    fun createWatermarkPreset() = watermarkOps.createWatermarkPreset()
    fun editWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) = watermarkOps.editWatermarkPreset(preset)
    fun saveWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) = watermarkOps.saveWatermarkPreset(preset)
    fun deleteWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) = watermarkOps.deleteWatermarkPreset(preset)
    fun dismissWatermarkDialogs() = watermarkOps.dismissWatermarkDialogs()
    fun shareWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) =
        watermarkOps.shareWatermarkPreset(preset)
    fun importWatermarkPreset(uri: android.net.Uri) = watermarkOps.importWatermarkPreset(uri)

    companion object {
        /**
         * 构造入口。保持 `MainViewModel(context, isColdStart)` 的调用签名不变，
         * 同时把各域契约实现作为委托对象注入（Kotlin 的 `by` 要求委托出现在构造参数里）。
         *
         * 各 impl 的 provider lambda 捕获 [VmSelfRef.vm]，**只在构造完成之后才会被调用**；
         * 启动初始化也已从 `init` 块移到 [start]。这两点共同保证 provider 不会在
         * 实例尚未就绪时被解引用（ADR 0023）。
         */
        operator fun invoke(context: Context, isColdStart: Boolean = false): MainViewModel {
            val ref = VmSelfRef()
            val tagActions = com.example.yumoflatimagemanager.feature.tag.manager.TagActionsImpl(
                contextProvider = { ref.vm.context },
                scopeProvider = { ref.vm.viewModelScope },
                tagViewModelProvider = { ref.vm.tagViewModel },
                tagRepoProvider = { ref.vm.tagRepo },
                selectedImagesProvider = { ref.vm.selectedImages },
                tagsFlowProvider = { ref.vm.tagsFlow },
                mediaContentManagerProvider = { ref.vm.mediaContentManager },
                onApplyTagFlash = { green, red -> ref.vm.applyTagFlashState(green, red) },
                onInvalidateFilterCache = { ref.vm.filterEngine.clearFilterCache() },
                onRemoveTagCover = { tagId -> ref.vm.removeTagCoverPersistence(tagId) },
                onTagGroupSwitch = { tagId, hasRefs -> ref.vm.handleTagGroupSwitch(tagId, hasRefs) }
            )
            ref.vm = MainViewModel(context, isColdStart, tagActions)
            return ref.vm
        }
    }
}

/**
 * 构造期自引用持有者：companion 里先建 impl（其 provider 只捕获引用、不立即求值），
 * 再把构造好的实例塞进来，从而绕开"impl 需要宿主、宿主需要 impl"的构造循环。
 */
private class VmSelfRef {
    lateinit var vm: MainViewModel
}

