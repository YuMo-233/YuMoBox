package com.example.yumoflatimagemanager

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.activity.result.ActivityResultLauncher
import kotlinx.coroutines.launch
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.TagConfig
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.ui.screens.Screen
import com.example.yumoflatimagemanager.ui.AlbumManagerImpl
import com.example.yumoflatimagemanager.ui.SelectionManagerImpl
import com.example.yumoflatimagemanager.ui.ScreenManagerImpl
import com.example.yumoflatimagemanager.ui.UiStateManagerImpl
import com.example.yumoflatimagemanager.ui.RefreshManager
import com.example.yumoflatimagemanager.ui.createRefreshManager
import com.example.yumoflatimagemanager.data.model.TagFileManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.example.yumoflatimagemanager.data.local.AppDatabase
import com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl
import com.example.yumoflatimagemanager.domain.usecase.ObserveTagsUseCase
import kotlinx.coroutines.flow.Flow
import android.net.Uri

/**
 * MainViewModel 用于管理应用的主要状态和逻辑
 */
class MainViewModel private constructor(
    internal val context: Context,
    isColdStart: Boolean,
    tagActions: com.example.yumoflatimagemanager.feature.tag.TagActions,
    mediaActions: com.example.yumoflatimagemanager.feature.media.manager.MediaActionsImpl,
    selectionActions: com.example.yumoflatimagemanager.feature.selection.manager.SelectionActionsImpl
) : ViewModel(),
    com.example.yumoflatimagemanager.feature.tag.TagActions by tagActions,
    com.example.yumoflatimagemanager.feature.media.MediaActions by mediaActions,
    com.example.yumoflatimagemanager.feature.selection.SelectionActions by selectionActions {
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
    internal val albumManager = AlbumManagerImpl()
    
    // 选择管理器
    val selectionManager = SelectionManagerImpl()
    
    // 屏幕管理器
    internal val screenManager = ScreenManagerImpl()

    // UI状态管理器
    internal val uiStateManager = UiStateManagerImpl()
    
    // 配置管理器 - 替换原有的 preferencesManager
    // ConfigManager 是一个单例对象，直接使用即可
    
    // ============ 标签域依赖：TagViewModelNew 与标签仓库 ============
    // 使用新的 TagViewModel 来管理所有标签功能
    // 注意：使用 lazy 初始化以避免循环依赖，但确保在需要时已初始化
    private val _tagViewModel by lazy {
        com.example.yumoflatimagemanager.feature.tag.TagViewModelNew(
            context, mediaContentManager, tagRepo,
            // 云图打标签前先落地（阶段二 T3）：延迟取 components 里的下载器，避免构造期依赖
            cloudDownloaderProvider = { components.mediaCloudDownloader }
        )
    }
    
    // 公开的标签视图模型，供UI组件使用
    val tagViewModel get() = _tagViewModel
    
    // 刷新管理器
    internal val refreshManager: RefreshManager = createRefreshManager(selectionManager, screenManager)

    // 数据层：Room 数据库 / 标签仓库 / 标签树 Flow
    internal val db by lazy { AppDatabase.get(context) }
    internal val tagRepo by lazy { FileTagRepositoryImpl(db.tagDao(), context) }
    val tagsFlow: Flow<List<com.example.yumoflatimagemanager.data.local.TagWithChildren>> =
        ObserveTagsUseCase(tagRepo).invoke()

    // 组合根：16 个域管理器的装配外提至 composition/MainComponents.kt（见 ADR 0023）。
    // lazy 保证首次访问（start() / 各转发方法）时宿主已构造完成。
    internal val components by lazy {
        com.example.yumoflatimagemanager.composition.MainComponents(this, mediaActions, isColdStart)
    }

    // 标签排序/分组（委托到 tagSortOps，与 TagSortManager 并行存在，见 ADR 0022 Q6）
    private val tagSortOps get() = components.tagSortOps

    // 主题配置
    var selectedThemePresetId by mutableStateOf(ConfigManager.readThemeConfig().selectedPresetId)
        private set
    
    fun changeThemePreset(presetId: String) {
        selectedThemePresetId = presetId
        val config = ConfigManager.readThemeConfig()
        config.selectedPresetId = presetId
        ConfigManager.writeThemeConfig(config)
    }
    
    // 媒体操作状态管理器（管理删除/移动/复制/水印的 UI 状态）
    val mediaOpState = com.example.yumoflatimagemanager.ui.MediaOperationStateManager()

    // 复制/移动操作（委托到 copyMoveOps，见 ADR 0022）
    private val copyMoveOps get() = components.copyMoveOps

    // 删除图片时的标签回收站建档（标签域，见 ADR 0022 ⑤3b）
    private val tagRecycleArchiver get() = components.tagRecycleArchiver

    // 删除选中图片（委托到 deleteOps，见 ADR 0022 ⑤3b）
    private val deleteOps get() = components.deleteOps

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

    // 相册删除确认对话框（与图片删除分开）
    val showDeleteAlbumConfirmDialog get() = mediaOpState.showDeleteAlbumConfirmDialog
    val deleteAlbumConfirmMessage get() = mediaOpState.deleteAlbumConfirmMessage

    // 私有相册确认对话框
    var showPrivateAlbumConfirmDialog by mutableStateOf(false)
        private set
    private var _privateAlbumConfirmAlbumsInfo by mutableStateOf<List<com.example.yumoflatimagemanager.ui.components.AlbumSubFoldersInfo>>(emptyList())
    val privateAlbumConfirmAlbumsInfo: List<com.example.yumoflatimagemanager.ui.components.AlbumSubFoldersInfo> get() = _privateAlbumConfirmAlbumsInfo
    private var _privateAlbumConfirmAction by mutableStateOf<(() -> Unit)?>(null)
    val privateAlbumConfirmAction: (() -> Unit)? get() = _privateAlbumConfirmAction

    // ==================== 水印委托对象 + 水印 UI 状态转发 ====================
    // 说明：水印的具体方法在文件末尾「水印方法」段，此处只是转发
    private val watermarkOps get() = components.watermarkOps
    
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

    // 过滤结果 StateFlow - 非阻塞式响应式数据流
    internal val _filteredImagesFlow = MutableStateFlow<List<ImageItem>>(emptyList())
    val filteredImagesFlow: StateFlow<List<ImageItem>> = _filteredImagesFlow

    // 过滤状态：是否正在过滤
    internal val _isFiltering = MutableStateFlow(false)
    val isFiltering: StateFlow<Boolean> = _isFiltering

    // 疑似云图（阶段二 T6）：大小与标签候选相符但无法确认归属的云图，单独提示，不占正式结果
    internal val _suspectedCloudImages = MutableStateFlow<List<ImageItem>>(emptyList())
    val suspectedCloudImages: StateFlow<List<ImageItem>> = _suspectedCloudImages
    
    // 过滤缓存键已下沉到 FilterEngine
    private val filterEngine get() = components.filterEngine
    
    // 兼容性：保留旧的 getter 用于向后兼容，但现在它只是返回 Flow 的当前值
    @Deprecated("Use filteredImagesFlow.collectAsState() instead", ReplaceWith("filteredImagesFlow.value"))
    val filteredImages: List<ImageItem>
        get() = _filteredImagesFlow.value

    // 清理过滤缓存并触发重新过滤（委托到 filterEngine，见 ADR 0022）
    private fun clearFilterCache() = filterEngine.clearFilterCache()

    /**
     * 异步触发过滤更新 - 在后台线程执行，不阻塞主线程（委托到 filterEngine）
     */
    internal fun triggerFilterUpdate() = filterEngine.triggerFilterUpdate()
    
    // ============ 标签统计（ADR 0014：统一收敛到 TagStatisticsManager，事件驱动失效） ============
    // 唯一实现与唯一缓存在 TagStatisticsManager（经 TagViewModelNew 代理）；
    // 失效由 TagFileManager.tagChanges 事件驱动，不再保留第二套缓存与手动 clear。

    fun updateTagStatistics(tagId: Long) = _tagViewModel.updateTagStatistics(tagId)

    fun updateTagStatisticsBatch(tagIds: List<Long>) = _tagViewModel.updateTagStatisticsBatch(tagIds)

    fun updateTagStatisticsBatchIfNeeded(tagIds: List<Long>) = _tagViewModel.updateTagStatisticsBatchIfNeeded(tagIds)

    fun clearTagStatisticsCache() = _tagViewModel.clearTagStatisticsCache()

    // ============ 标签结构缓存 + 封面（委托到 TagStructureCache / TagCoverManager，见 ADR 0022） ============

    private val tagStructureCache get() = components.tagStructureCache

    private val tagCoverManager get() = components.tagCoverManager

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
    
    // 获取相册列表 - 使用可观察的状态变量
    var mainAlbums: List<Album> by mutableStateOf(emptyList())
        internal set

    var customAlbums: List<Album> by mutableStateOf(emptyList())
        internal set

    // 标签相册封面URI映射（tagId -> coverUri），排序变化后自动更新
    var tagCoverUris: Map<Long, Uri?> by mutableStateOf(emptyMap())
        internal set
    
    val mergedAlbums: List<Album>
        get() = albumManager.mergedAlbums
    
    // 所有相册列表
    val albums: List<Album>
        get() = mergedAlbums
    
    /**
     * 刷新UI状态
     */
    fun refreshUI() {
        refreshManager.refreshAll()
    }
    
    // 当前相册的网格列数
    var gridColumnCount by mutableStateOf(4)
    
    // 主页面相册列表的网格列数
    var albumsGridColumnCount by mutableStateOf(4)

    // 相册中的图片列表
    var images: List<ImageItem> by mutableStateOf(emptyList())
        internal set
    
    // 滚动位置状态
    val isAlbumDetailNearTop: Boolean
        get() = uiStateManager.isNearTop
    
    // 已移动图片的文件名集合（当前视图有效，离开页面清空）
    private var _movedImageNames by mutableStateOf<Set<String>>(emptySet())
    val movedImageNames: Set<String> get() = _movedImageNames
    
    // 进行中的移动/复制操作涉及的图片 id（乐观更新期间防止缓存闪回）
    internal var _pendingOperationImageIds by mutableStateOf<Set<String>>(emptySet())
    val pendingOperationImageIds: Set<String> get() = _pendingOperationImageIds

    // 移动后仍属于当前相册、因而原地保留的图片 id（界面显示"移动中"旋转圈）
    internal var _movingInPlaceImageIds by mutableStateOf<Set<String>>(emptySet())
    val movingInPlaceImageIds: Set<String> get() = _movingInPlaceImageIds
    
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
    private val startupCoordinator get() = components.startupCoordinator

    /**
     * 启动初始化。**必须由宿主在构造完成后显式调用**（MainActivity 构造后立即调 start()）。
     *
     * 不能放回 init 块：initialize() 会同步回调本类的委托方法
     * （clearScrollPositionOnAppRestart / updateAlbumsGridColumnCountForOrientation），
     * 而这些方法搬进各域 impl 后要经由 hostProvider 读取实例状态；构造尚未返回时
     * 实例引用还没赋值，会直接抛 UninitializedPropertyAccessException。见 ADR 0023。
     */
    fun start() {
        queuedStartCloudState() // 启动即读一次云意图状态（角标首帧就有值）
        startupCoordinator.initialize()
    }

    /** 启动时异步读一次云意图状态（读盘，避免阻塞主线程）。 */
    private fun queuedStartCloudState() {
        viewModelScope.launch(Dispatchers.IO) { refreshCloudAlbumState() }
    }

    // ==================== 相册数据加载（委托到 albumLoadManager，见 ADR 0022 ⑤2） ====================

    private val albumLoadManager get() = components.albumLoadManager

    private suspend fun saveCacheAndWarmup() = albumLoadManager.saveCacheAndWarmup()

    private fun updateAlbumsFromCache(cachedAlbums: List<Album>) = albumLoadManager.updateAlbumsFromCache(cachedAlbums)

    private suspend fun loadLatestDataAsyncWithoutUIUpdate() = albumLoadManager.loadLatestDataAsyncWithoutUIUpdate()

    private suspend fun loadLatestDataAsync() = albumLoadManager.loadLatestDataAsync()

    private fun sortAlbums(albums: List<Album>, sortConfig: SortConfig): List<Album> =
        albumLoadManager.sortAlbums(albums, sortConfig)

    private fun loadAlbumData() = albumLoadManager.loadAlbumData()

    fun loadAllDataAsync() = albumLoadManager.loadAllDataAsync()

    fun loadAlbumImages(album: Album) = albumLoadManager.loadAlbumImages(album)

    // ==================== 标签虚拟相册（委托到 tagAlbumProvider，见 ADR 0022 ⑤4） ====================

    private val tagAlbumProvider get() = components.tagAlbumProvider

    fun openTagAsAlbum(tagId: Long) = tagAlbumProvider.openTagAsAlbum(tagId)
    fun openTagAsAlbum(tagId: Long, tagName: String) = tagAlbumProvider.openTagAsAlbum(tagId, tagName)
    internal fun loadTagAlbumImages(album: Album) = tagAlbumProvider.loadTagAlbumImages(album)
    suspend fun getTagAlbumImages(
        tagId: Long,
        sortConfig: SortConfig = ConfigManager.readAlbumConfig().sortConfigs["tag_$tagId"] ?: SortConfig()
    ): List<ImageItem> = tagAlbumProvider.getTagAlbumImages(tagId, sortConfig)

    /**
     * 获取选中的相册列表
     */
    val selectedAlbums: List<Album>
        get() = selectionManager.selectedAlbums
        
    // ==================== 相册隐私切换（委托到 albumPrivacyManager，见 ADR 0022 ⑤5） ====================

    private val albumPrivacyManager get() = components.albumPrivacyManager

    fun toggleSelectedAlbumsPrivacy() = albumPrivacyManager.toggleSelectedAlbumsPrivacy()
    
    // ==================== 删除选中图片（委托到 deleteOps，见 ADR 0022 ⑤3b） ====================

    fun showDeleteConfirmDialog() = deleteOps.showDeleteConfirmDialog()
    fun hideDeleteConfirmDialog() = deleteOps.hideDeleteConfirmDialog()
    fun confirmDeleteSelectedImages() = deleteOps.confirmDeleteSelectedImages()

    // 照片删除撤销（undo-delete 议题）：延迟真删窗口内可撤销
    val canUndoPhotoDelete: Boolean get() = deleteOps.canUndoPhotoDelete
    val pendingDeletePhotoCount: Int get() = deleteOps.pendingDeleteCount
    fun undoDeletePhotos(): Boolean = deleteOps.undoDelete()
    fun deleteSelectedImages() = deleteOps.deleteSelectedImages()

    /**
     * 显示私有相册确认对话框
     */
    internal fun showPrivateAlbumConfirmDialog(albumsInfo: List<com.example.yumoflatimagemanager.ui.components.AlbumSubFoldersInfo>, onConfirm: () -> Unit) {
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

    private val albumMetaManager get() = components.albumMetaManager

    fun deleteSelectedAlbums() = albumMetaManager.deleteSelectedAlbums()
    fun createNewAlbum(name: String) = albumMetaManager.createNewAlbum(name)
    fun canRenameSelectedAlbum(): Boolean = albumMetaManager.canRenameSelectedAlbum()
    /** 相册删除：可删守卫 + 确认框 + 真实删除（三入口）。 */
    fun canDeleteSelectedAlbums(): Boolean = albumMetaManager.canDeleteSelectedAlbums()
    fun showDeleteAlbumConfirm() = albumMetaManager.showDeleteAlbumConfirm()
    fun hideDeleteAlbumConfirm() = albumMetaManager.hideDeleteAlbumConfirm()
    fun confirmDeleteSelectedAlbums() = albumMetaManager.confirmDeleteSelectedAlbums()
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
    /** 当前全局随机排序配置（设置页维护）。排序菜单只读取它，不写全局配置。 */
    fun currentRandomConfig(): com.example.yumoflatimagemanager.data.RandomConfig =
        ConfigManager.readAlbumConfig().randomConfig ?: com.example.yumoflatimagemanager.data.RandomConfig()
    fun updateAlbumsGridColumns(columns: Int) = albumMetaManager.updateAlbumsGridColumns(columns)
    
    /**
     * 处理返回按钮点击
     */
    // 返回键编排（委托到 navCoordinator，见 ADR 0022 ⑤4）
    private val navCoordinator get() = components.navCoordinator

    fun handleBackPress() = navCoordinator.handleBackPress()
    
    // 此处的对话框显示/隐藏方法已在文件上方提供，不再重复定义
    
    /**
     * 释放资源
     */
    override fun onCleared() {
        super.onCleared()
        mediaContentManager.release()
    }

    // 时间属性更新（委托到 mediaTimeManager，见 ADR 0022 ⑤6）
    private val mediaTimeManager get() = components.mediaTimeManager

    // 时间属性更新入口：对选中图片批量更新拍摄或修改时间。先触发（内部读选中项）再退出多选。
    fun updateSelectedTakenTime(takenTimeMillis: Long) {
        mediaTimeManager.updateSelectedTakenTime(takenTimeMillis)
        selectionManager.exitSelectionMode()
    }

    // 将选中图片的修改时间与拍摄时间批量设为当前时间（按网格顺序每秒递减，保持原有先后）
    fun updateSelectedModifyTimeToNow(orderedTargets: List<ImageItem>) {
        mediaTimeManager.updateSelectedModifyTimeToNow(orderedTargets)
        selectionManager.exitSelectionMode()
    }
    
    // ==================== 分享与临时展示（委托到 shareActions，见 ADR 0022 ⑤6） ====================

    private val shareActions get() = components.shareActions

    fun shareSelectedImages() {
        // 先触发分享（内部要读选中项），再退出多选——顺序不能反，否则选区被清空
        shareActions.shareSelectedImages()
        selectionManager.exitSelectionMode()
    }

    fun temporaryExposeSelectedImages() {
        shareActions.temporaryExposeSelectedImages()
        selectionManager.exitSelectionMode()
    }

    // ==================== 云图按需下载（阶段二 P1） ====================

    private val mediaCloudDownloader get() = components.mediaCloudDownloader

    /** 下载进行中进度（已处理, 总数）；null = 空闲。UI 据此把"下载"按钮显示进度并变灰。 */
    val cloudDownloadProgress get() = mediaCloudDownloader.downloadProgress

    /**
     * 下载选中的云图到本地，完成后刷新媒体（新文件入列、云占位消失）。
     *
     * **下载期间不退出多选**：否则二级底栏消失、"下载中 N/M"按钮也就没了，用户看不到进度
     * （真机反馈）。下载**完成后**再退出多选——届时按钮已完成使命。
     */
    fun downloadSelectedCloudImages(orderedItems: List<ImageItem>) {
        mediaCloudDownloader.downloadSelected(orderedItems) {
            refreshMedia()
            selectionManager.exitSelectionMode() // 下载完成才退出，全程保留进度按钮
        }
    }

    // ==================== 本地相册接入云端（阶段二 P2a） ====================

    private val mediaCloudUploader get() = components.mediaCloudUploader

    /** 接入进行中进度（已处理, 总数）；null = 空闲。UI 据此把"接入云端"按钮变灰。 */
    val cloudAttachProgress get() = mediaCloudUploader.attachProgress

    /**
     * 云相册意图状态（albumDriveId/相册名 → PINNED/RELEASED），**可观察**。
     *
     * 此前 `localCloudState` 只存盘（`media_sync_state.json`），UI 读不到"当前值"——只能靠操作后
     * 整体刷新，角标不会实时变。这里暴露成 StateFlow，[refreshCloudAlbumState] 在固定/释放/取消接入/
     * 载入相册后刷新；图标据此画"已固定/已释放"。
     */
    internal val _cloudAlbumStateFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    val cloudAlbumStateFlow: StateFlow<Map<String, String>> = _cloudAlbumStateFlow

    /** 从磁盘读一次本地云意图状态并推给 UI（固定/释放/取消接入后调用）。 */
    internal fun refreshCloudAlbumState() {
        _cloudAlbumStateFlow.value = ConfigManager.readMediaSyncState().localCloudState.toMap()
    }

    // ==================== 云媒体动作：释放空间 / 删除云端（P2b） ====================

    private val mediaCloudActions get() = components.mediaCloudActions

    /** 释放空间（图片级）：删除选中图片的本地文件、云端保留（不改相册级 RELEASED 意图）。发起即退出多选。 */
    fun releaseSelectedImages(images: List<ImageItem>) {
        selectionManager.exitSelectionMode()
        mediaCloudActions.releaseImages(images) {
            refreshCloudAlbumState()
            refreshMedia()
            // 重跑 applyCached 让刚释放的图**当场**变回云占位（否则内存云清单停在过滤后的旧快照，
            // 要重启才恢复——真机反馈）。
            refreshCloudInventory()
            loadAlbumData()
        }
    }

    /** 释放空间（相册级）：删本地文件、云端保留。 */
    fun releaseSpaceForAlbum(album: Album) {
        selectionManager.exitSelectionMode()
        val locals = mediaContentManager.getImagesByAlbumId(album.id, SortConfig()).filterNot { it.isCloudOnly }
        mediaCloudActions.releaseSpace(album, locals) {
            refreshCloudAlbumState() // 意图状态变了，让角标实时变"已释放"
            refreshCloudInventory()
            loadAlbumData()
        }
    }

    /** 主页相册多选：把选中的已接入相册逐个**固定到设备**（持续下载保持同步）。 */
    fun pinSelectedAlbumsToDevice() {
        val targets = getSelectedAlbumsList().filter { mediaContentManager.isCloudLinked(it) }
        if (targets.isEmpty()) {
            android.widget.Toast.makeText(context, "所选相册未接入云端", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        selectionManager.exitSelectionMode()
        targets.forEach { pinAlbumToDevice(it) }
    }

    /** 主页相册多选：把选中的已固定相册逐个**取消固定**（保留本地文件、停止自动回拉）。 */
    fun unpinSelectedAlbumsFromDevice() {
        val targets = getSelectedAlbumsList().filter { mediaContentManager.isCloudLinked(it) }
        if (targets.isEmpty()) {
            android.widget.Toast.makeText(context, "所选相册未接入云端", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        selectionManager.exitSelectionMode()
        targets.forEach { album ->
            mediaCloudActions.unpinAlbum(album) {
                refreshCloudAlbumState()
                loadAlbumData()
            }
        }
    }

    /** 主页相册多选：把选中的已接入相册逐个**释放空间**（删本地、云端保留）。 */
    fun releaseSelectedAlbumsSpace() {
        val targets = getSelectedAlbumsList().filter { mediaContentManager.isCloudLinked(it) }
        if (targets.isEmpty()) {
            android.widget.Toast.makeText(context, "所选相册未接入云端", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        selectionManager.exitSelectionMode()
        targets.forEach { releaseSpaceForAlbum(it) }
    }

    /**
     * 重跑一次云端清单刷新并重建内存云图表（`MediaCloudRepository.refresh` → `applyCached`）。
     * 释放/取消固定等改变"本地↔云端"关系的操作后调用，让云占位当场回来。
     */
    private fun refreshCloudInventory() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(
                    context, mediaContentManager
                ).refresh()
            }
            withContext(Dispatchers.Main) { loadAlbumData() }
        }
    }

    /** 删除云端备份（取消接入），设置页云空间面板用。 */
    fun deleteCloudBackup(album: Album) {
        mediaCloudActions.deleteCloudAlbum(album) {
            refreshCloudAlbumState()
            loadAlbumData()
        }
    }

    /** 固定到本机（相册级）：下载云端内容并持续保持。 */
    fun pinAlbumToDevice(album: Album) {
        mediaCloudActions.pinAlbum(album) {
            refreshCloudAlbumState() // 变"已固定"角标
            refreshMedia(); loadAlbumData()
        }
    }

    /**
     * 打开未下载的云图：**先取大档缩略图**（秒开），回调其本地 file:// uri；失败回调 null。
     * 原图仅在放大超过大档时才需要（该放大触发为后续 TODO，不在 2600 行查看器上硬改）。
     * 供查看器按需展示（P3d）。
     */
    /**
     * 云图缩略图 uri → 原图本地文件（阻塞下载/已缓存）。供查看器放大超档时拉原图。
     * 依赖 [CloudViewUriMap]（openCloudImage 时登记 thumbUri→remoteId）。
     */
    fun resolveCloudOriginal(thumbUri: android.net.Uri): java.io.File? {
        val remoteId = com.example.yumoflatimagemanager.sync.media.CloudViewUriMap.remoteIdOf(thumbUri.toString())
            ?: return null
        val dir = java.io.File(context.cacheDir, "cloud_view").apply { mkdirs() }
        val sink = java.io.File(dir, "full_${remoteId.hashCode()}.img")
        if (sink.exists() && sink.length() > 0) return sink
        val token = runCatching {
            kotlinx.coroutines.runBlocking {
                com.example.yumoflatimagemanager.auth.MsalAuthManager.acquireTokenSilentSuspend()
            }
        }.getOrNull() ?: return null
        return if (com.example.yumoflatimagemanager.graph.GraphClientManager
                .downloadFileBlocking(token, remoteId, sink)) sink else null
    }

    /**
     * 打开未下载的云视频：取 `@microsoft.graph.downloadUrl` 直链，回调其 uri 供 ExoPlayer 在线
     * 边下边播（Range 请求触发分段）。直链约 1 小时过期；播放失败需重新调用取新链。
     */
    fun openCloudVideo(image: ImageItem, onReady: (android.net.Uri?) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val remoteId = image.remoteId
            val token = com.example.yumoflatimagemanager.auth.MsalAuthManager.acquireTokenSilentSuspend()
            if (remoteId == null || token == null) {
                withContext(Dispatchers.Main) { onReady(null) }
                return@launch
            }
            val url = com.example.yumoflatimagemanager.graph.GraphClientManager.getDownloadUrl(token, remoteId)
            android.util.Log.i("MainViewModel", "openCloudVideo remoteId=$remoteId url=${url?.take(60)}")
            if (url != null) {
                com.example.yumoflatimagemanager.sync.media.CloudViewUriMap.registerVideo(url)
            }
            withContext(Dispatchers.Main) {
                onReady(url?.let { android.net.Uri.parse(it) })
            }
        }
    }

    /**
     * 构建"本地也在云端"的路径键集合（一次读盘 + 归一，供网格逐图 O(1) 查询）。
     *
     * 本地图从不带 `remoteId`，故用落点表 `downloadedLocations`（remoteId → 本机落点）反查：
     * 把落点归一成磁盘路径键。只认"经本 App 下载/上传过的图"——你手动放进相册又被同步上去的图
     * 落点表里没有（可接受：宁可少画勾，不误画）。
     */
    fun cloudLinkedPathKeys(): Set<String> {
        val locations = ConfigManager.readMediaSyncState().downloadedLocations
        if (locations.isEmpty()) return emptySet()
        return locations.values.mapTo(HashSet()) {
            com.example.yumoflatimagemanager.sync.media.CloudTagLinker.pathKeyOf(context, it)
        }
    }

    /** 本地图的路径键（与 [cloudLinkedPathKeys] 同口径）。 */
    fun localPathKeyOf(image: ImageItem): String =
        com.example.yumoflatimagemanager.sync.media.CloudTagLinker.pathKeyOf(context, image.uri.toString())

    /** 云图已缓存缩略图（网格档）的本地 uri；未缓存返回 null。供查看器相邻页填充。 */
    fun cachedCloudThumbUri(image: ImageItem): android.net.Uri? {
        val remoteId = image.remoteId ?: return null
        val eTag = com.example.yumoflatimagemanager.sync.media.CloudThumbIndex.eTagOf(remoteId)
        val f = com.example.yumoflatimagemanager.sync.media.CloudThumbCache
            .cached(context, remoteId, eTag, com.example.yumoflatimagemanager.sync.media.CloudThumbCache.SIZE_GRID)
            ?: return null
        return android.net.Uri.fromFile(f)
    }

    /**
     * 打开未下载的云图（两档）：先给大档缩略图秒开（[onThumb]），同时后台取原图，
     * 到达即回调 [onFull] 供无缝替换。见 ADR 0031"两档缩略图"。
     *
     * 说明：本项目查看器刻意禁用"放大触发动态分辨率切换"（避免回弹，见 PhotoViewerActivity
     * setupZoomListener 注释），故这里用"秒开缩略图 + 后台并行拉原图、到达即替换"实现两档，
     * 不依赖放大动作、无回弹风险。
     */
    fun openCloudImage(
        image: ImageItem,
        onThumb: (android.net.Uri?) -> Unit,
        onFull: (android.net.Uri?) -> Unit = {},
        /** 是否需要后台拉原图。默认 false：只有确实要"两档"的调用方（查看器）才开，避免白占带宽。 */
        wantFull: Boolean = false
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val remoteId = image.remoteId
            if (remoteId == null) {
                withContext(Dispatchers.Main) { onThumb(null); onFull(null) }
                return@launch
            }
            val eTag = com.example.yumoflatimagemanager.sync.media.CloudThumbIndex.eTagOf(remoteId)
            val cache = com.example.yumoflatimagemanager.sync.media.CloudThumbCache

            // 1) **优先复用网格档缓存**（网格显示时已落盘）→ 立即回调，**不联网、不阻塞**。
            //    真机反馈：此前无条件 ensure(SIZE_VIEW)（token + HTTP + 写盘）才打开，明显滞后。
            var thumb = cache.cached(context, remoteId, eTag, cache.SIZE_GRID)
            // 2) 网格档没缓存 → 退而求其次看大档缓存
            if (thumb == null) thumb = cache.cached(context, remoteId, eTag, cache.SIZE_VIEW)
            if (thumb != null) {
                com.example.yumoflatimagemanager.sync.media.CloudViewUriMap
                    .register(android.net.Uri.fromFile(thumb).toString(), remoteId)
                withContext(Dispatchers.Main) { onThumb(android.net.Uri.fromFile(thumb)) }
            } else {
                // 3) 两档都没缓存 → 才拉大档（冷启动首次打开）
                val fetched = cache.ensure(context, remoteId, eTag, cache.SIZE_VIEW)
                if (fetched != null) {
                    com.example.yumoflatimagemanager.sync.media.CloudViewUriMap
                        .register(android.net.Uri.fromFile(fetched).toString(), remoteId)
                }
                withContext(Dispatchers.Main) { onThumb(fetched?.let { android.net.Uri.fromFile(it) }) }
            }

            // 4) 原图：仅当调用方**确实要**（wantFull）才后台拉，避免白占带宽。
            if (wantFull) {
                val token = com.example.yumoflatimagemanager.auth.MsalAuthManager.acquireTokenSilentSuspend()
                if (token != null) {
                    val dir = java.io.File(context.cacheDir, "cloud_view").apply { mkdirs() }
                    val sink = java.io.File(dir, "full_${remoteId.hashCode()}.img")
                    val ok = sink.exists() || com.example.yumoflatimagemanager.graph.GraphClientManager
                        .downloadFile(token, remoteId, sink) is com.example.yumoflatimagemanager.graph.GraphResult.Ok
                    withContext(Dispatchers.Main) {
                        onFull(if (ok && sink.exists()) android.net.Uri.fromFile(sink) else null)
                    }
                }
            }
        }
    }

    /** 手动/自动触发一次云媒体同步：先双向 reconcile（上/下/冲突），再刷新清单到 UI。 */
    fun refreshCloudMedia() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                com.example.yumoflatimagemanager.sync.media.MediaSyncReconciler(
                    context, mediaContentManager
                ).runOnce(mediaContentManager.allImages)
            }
            com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(
                context, mediaContentManager
            ).refresh()
            withContext(Dispatchers.Main) { loadAlbumData() }
        }
    }

    /** 把选中的本地相册接入云端：上传其全部图片，完成后刷新云相册清单。 */
    fun attachSelectedAlbumsToCloud() {
        val all = getSelectedAlbumsList()
        val selected = all
            .filterNot { it.type == com.example.yumoflatimagemanager.data.AlbumType.MAIN }
            .filterNot { it.isCloudOnly }
            // 系统虚拟相册（相机/截图/录屏）不参与接入（按目录名收口，阶段二 P0 规格）
            .filterNot { com.example.yumoflatimagemanager.media.AlbumProjection.isSystemVirtualAlbum(it.name) }
        android.util.Log.i(
            "MainViewModel",
            "接入云端：选中 ${all.size} 个，可接入 ${selected.size} 个"
        )
        if (selected.isEmpty()) {
            android.widget.Toast.makeText(
                context, "请选择本地相册（相机/截图/录屏等系统相册不参与接入）", android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }
        val albums = selected.associate { album ->
            album.name to mediaContentManager.getImagesByAlbumId(album.id, com.example.yumoflatimagemanager.data.SortConfig())
        }
        mediaCloudUploader.attachAlbums(albums) {
            // 上传完成后必须**刷新云端清单**（只 loadAlbumData 只重扫本地，新云相册不会出现——
            // 真机实测："接入成功但设置页/主页看不到"的直接原因）。
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    com.example.yumoflatimagemanager.sync.media.MediaCloudInventory.refresh(context)
                }
                com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(
                    context, mediaContentManager
                ).refresh()
                withContext(Dispatchers.Main) { loadAlbumData() }
            }
        }
    }

    /**
     * 取消选中的相册接入云端：删除其**云端备份目录**（本地文件保留 → 退回纯本地相册）。
     * 与"删除相册"（两端都删）不同；复用 [MediaCloudActions.deleteCloudAlbumAwait]。
     */
    fun detachSelectedAlbumsFromCloud() {
        val selected = getSelectedAlbumsList().filter {
            it.type != com.example.yumoflatimagemanager.data.AlbumType.MAIN &&
                (it.cloudDriveId != null || mediaContentManager.isCloudLinked(it))
        }
        if (selected.isEmpty()) {
            android.widget.Toast.makeText(context, "所选相册未接入云端", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            var ok = 0
            for (album in selected) {
                if (mediaCloudActions.deleteCloudAlbumAwait(album)) ok++
            }
            // 删完刷新云端清单 + 本地列表，卡片会退回纯本地态
            runCatching { com.example.yumoflatimagemanager.sync.media.MediaCloudInventory.refresh(context) }
            com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(context, mediaContentManager).refresh()
            val done = ok
            withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(
                    context,
                    if (done > 0) "已取消接入 $done 个相册（本地保留）" else "取消接入失败",
                    android.widget.Toast.LENGTH_LONG
                ).show()
                selectionManager.clearSelection()
                selectionManager.toggleSelectionMode()
                refreshCloudAlbumState()
                loadAlbumData()
            }
        }
    }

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
                onTagGroupSwitch = { tagId, hasRefs -> ref.vm.handleTagGroupSwitch(tagId, hasRefs) },
                onExitSelection = { ref.vm.selectionManager.exitSelectionMode() }
            )
            val mediaActions = com.example.yumoflatimagemanager.feature.media.manager.MediaActionsImpl(
                contextProvider = { ref.vm.context },
                scopeProvider = { ref.vm.viewModelScope },
                mediaContentManagerProvider = { ref.vm.mediaContentManager },
                uiStateManagerProvider = { ref.vm.uiStateManager },
                selectedAlbumProvider = { ref.vm.selectedAlbum },
                imagesProvider = { ref.vm.images },
                onImagesChanged = { list -> ref.vm.images = list },
                filteredImagesProvider = { ref.vm._filteredImagesFlow.value },
                onFilteredImagesChanged = { list -> ref.vm._filteredImagesFlow.value = list },
                onAlbumsGridColumnCountChanged = { n -> ref.vm.albumsGridColumnCount = n },
                onGridColumnCountChanged = { n -> ref.vm.gridColumnCount = n },
                movedImageNamesProvider = { ref.vm.movedImageNames },
                onMovedImageNamesChanged = { names -> ref.vm._movedImageNames = names },
                pendingOperationIdsProvider = { ref.vm._pendingOperationImageIds },
                onPendingOperationIdsChanged = { ids -> ref.vm._pendingOperationImageIds = ids },
                onLoadAlbumData = { ref.vm.loadAlbumData() },
                onUpdateAllTagStatistics = { ref.vm.updateAllTagStatistics() },
                onUpdateAlbumSortConfig = { album, cfg -> ref.vm.updateAlbumSortConfig(album, cfg) },
                onLaunchPermissions = { perms -> ref.vm.permissionLauncher.launch(perms) },
                onRestoreTagStates = { ref.vm.tagViewModel.restoreAllTagStates() }
            )
            val selectionActions = com.example.yumoflatimagemanager.feature.selection.manager.SelectionActionsImpl(
                contextProvider = { ref.vm.context },
                selectionManagerProvider = { ref.vm.selectionManager },
                screenManagerProvider = { ref.vm.screenManager },
                refreshManagerProvider = { ref.vm.refreshManager },
                albumManagerProvider = { ref.vm.albumManager },
                isSelectionModeProvider = { ref.vm.isSelectionMode },
                filteredImagesProvider = { ref.vm.filteredImages },
                mergedAlbumsProvider = { ref.vm.mergedAlbums },
                selectedAlbumsProvider = { ref.vm.selectedAlbums },
                onLoadAlbumImages = { album -> ref.vm.loadAlbumImages(album) },
                onClearMovedImages = { mediaActions.clearMovedImages() }
            )
            ref.vm = MainViewModel(context, isColdStart, tagActions, mediaActions, selectionActions)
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
