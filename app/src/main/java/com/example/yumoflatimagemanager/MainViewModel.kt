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
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.PreferencesManager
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

    // 标签排序/分组（委托到 tagSortOps，见 ADR 0022 Q6；旧并行实现已随 ADR 0036 删除）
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

    // 滚动条常驻：长列表右侧的拖拽快滚胶囊是否一直显示（不淡出）。
    // 存在 theme.json 里，随云同步跨设备一致；Compose 侧读它即时生效，无需重启。
    var persistentScrollThumb by mutableStateOf(
        ConfigManager.readThemeConfig().persistentScrollThumb
    )
        private set

    fun changePersistentScrollThumb(enabled: Boolean) {
        persistentScrollThumb = enabled
        val config = ConfigManager.readThemeConfig()
        config.persistentScrollThumb = enabled
        ConfigManager.writeThemeConfig(config)
    }

    // 编辑标签自动聚焦搜索：打开编辑标签页时把焦点落到搜索栏并弹键盘。
    // 存在 SharedPreferences 里（默认关），Compose 侧读它即时生效，无需重启。
    var tagSelectionAutoFocus by mutableStateOf(
        PreferencesManager.getInstance(context).isTagSelectionAutoFocusEnabled()
    )
        private set

    fun changeTagSelectionAutoFocus(enabled: Boolean) {
        tagSelectionAutoFocus = enabled
        PreferencesManager.getInstance(context).putTagSelectionAutoFocusEnabled(enabled)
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
    private var _privateAlbumConfirmCancelAction by mutableStateOf<(() -> Unit)?>(null)
    val privateAlbumConfirmCancelAction: (() -> Unit)? get() = _privateAlbumConfirmCancelAction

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
    // 失效由标签仓库的 tagChanges 事件驱动，不再保留第二套缓存与手动 clear。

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

    // 本次导航方向（决定屏幕转场用前进还是返回那一组）
    val navDirection: com.example.yumoflatimagemanager.ui.NavDirection
        get() = screenManager.navDirection
    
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
    
    // 打标签后的边框闪烁状态（绿=新增，红=已存在重复）。item334 起按「批次」管理：
    // 每次打标签产生一个带批次号的 TagFlashBatch，卡片按批次号重播（同色重复也重播）；
    // 每批各带自己的清理定时器，到期按批次号清自己那批，互不牵连。
    private val tagFlashState = com.example.yumoflatimagemanager.feature.tag.model.TagFlashBatchState()
    /** 仍活着的辉光批次列表（界面据此逐格取色 + 取批次号） */
    val tagFlashBatches: List<com.example.yumoflatimagemanager.feature.tag.model.TagFlashBatch> get() = tagFlashState.batches

    /**
     * 供 [com.example.yumoflatimagemanager.feature.tag.manager.TagActionsImpl] 下发一批辉光。
     * 返回本批的批次号（空批返回 null）；返回的号要交给清理定时器，到期时按号清自己那批。
     */
    private fun applyTagFlashState(green: Set<String>, red: Set<String>): Long? =
        tagFlashState.apply(green, red)

    /** 供 [TagActionsImpl] 的清理定时器调用：只清 batchId 那批，别的批次不受影响 */
    private fun clearTagFlashBatch(batchId: Long) {
        tagFlashState.clear(batchId)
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
        sortConfig: SortConfig = ConfigManager.readAlbumConfig().sortConfigs["tag_$tagId"]
            ?: com.example.yumoflatimagemanager.data.defaultSortConfigFor("tag_$tagId")
    ): List<ImageItem> = tagAlbumProvider.getTagAlbumImages(tagId, sortConfig)

    // ==================== 虚拟相册内的临时标签选择（不触发外部刷新/落盘） ====================
    fun beginVirtualAlbumTagSelection() = tagViewModel.beginVirtualAlbumTagSelection()
    fun clearVirtualAlbumTagSelection() = tagViewModel.clearVirtualAlbumTagSelection()
    fun clearVirtualAlbumTagFilters() = tagViewModel.clearVirtualAlbumTagFilters()
    fun toggleVirtualAlbumTagFilter(tagId: Long) = tagViewModel.toggleVirtualAlbumTagFilter(tagId)
    fun toggleVirtualAlbumTagExclusion(tagId: Long) = tagViewModel.toggleVirtualAlbumTagExclusion(tagId)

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

    // 照片/云图删除撤销（undo-delete 议题）：延迟真删窗口内可撤销
    //
    // 注意：这批**普通 getter** 不可观察，UI 侧不能拿它们当 LaunchedEffect 的键——
    // 连续两批删除（如都是 1 张本地图）时键值完全相同（true / 1 / "已删除1张图片"），
    // 没有 State 变更 → effect 不重启 → 第二批「撤回」条永不弹出（缺陷③）。
    // UI 一律订阅下面的 [pendingDeleteSnapshot]（可观察、按批次序号变化）。
    val canUndoPhotoDelete: Boolean get() = deleteOps.canUndoPhotoDelete
    val pendingDeletePhotoCount: Int get() = deleteOps.pendingDeleteCount
    /** 待删批次操作链标识（toast 同操作链抑制用），弹撤回条时传给 showAction。 */
    val pendingDeleteOpToken: String? get() = deleteOps.pendingDeleteOpToken
    /** 待删批次文案（撤回提示条用，区分"云图"/"照片"）。 */
    val pendingDeleteMessage: String get() = deleteOps.pendingDeleteMessage

    /**
     * 待撤销批次的**可观察**快照（null = 无待撤销批次）。
     * 每批 schedule 推一个新快照（含批次序号 / token / 数量 / 文案），撤销与提交时置空。
     * MainActivity 按 `batchId` 驱动「撤回」条，保证不同批次各弹一次。
     */
    val pendingDeleteSnapshot: StateFlow<com.example.yumoflatimagemanager.feature.mediaops.manager.PendingDeleteSnapshot?>
        get() = deleteOps.pendingDeleteSnapshot
    fun undoDeletePhotos(): Boolean = deleteOps.undoDelete()
    fun deleteSelectedImages() = deleteOps.deleteSelectedImages()

    /**
     * 显示私有相册确认对话框
     */
    internal fun showPrivateAlbumConfirmDialog(
        albumsInfo: List<com.example.yumoflatimagemanager.ui.components.AlbumSubFoldersInfo>,
        onConfirm: () -> Unit,
        onCancel: () -> Unit
    ) {
        _privateAlbumConfirmAlbumsInfo = albumsInfo
        _privateAlbumConfirmAction = onConfirm
        _privateAlbumConfirmCancelAction = onCancel
        showPrivateAlbumConfirmDialog = true
    }

    /**
     * 隐藏私有相册确认对话框
     */
    fun hidePrivateAlbumConfirmDialog() {
        showPrivateAlbumConfirmDialog = false
        _privateAlbumConfirmAction = null
        _privateAlbumConfirmCancelAction = null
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
        randomConfig

    /**
     * 设置域全局状态（Item 349 方案 B）：一级页 6 行副标题与二级页控件都读这里，改完立即落盘。
     * 做成 ViewModel 状态而不是二级页各自 remember：否则返回一级页时副标题不会刷新。
     */
    var randomConfig: com.example.yumoflatimagemanager.data.RandomConfig by mutableStateOf(
        ConfigManager.readAlbumConfig().randomConfig ?: com.example.yumoflatimagemanager.data.RandomConfig()
    )
        private set

    var tagRecycleConfig: TagConfig by mutableStateOf(ConfigManager.readTagConfig())
        private set

    /** 随机排序总开关（二级页开关 → 一级页副标题 → 相册排序菜单/排序计算三处共读）。 */
    fun updateRandomConfig(config: com.example.yumoflatimagemanager.data.RandomConfig) {
        randomConfig = config
        val albumConfig = ConfigManager.readAlbumConfig()
        albumConfig.randomConfig = config
        ConfigManager.writeAlbumConfig(albumConfig)
    }

    /** 标签回收站失效时间（二级页选项 → 一级页副标题）。 */
    fun updateTagRecycleConfig(config: TagConfig) {
        tagRecycleConfig = config
        ConfigManager.writeTagConfig(config)
    }

    // ---- 设置导航（Item 349 方案 B）：设置一级页为落地页，6 个二级页返回一级页 ----
    // navigateToAlbums / navigateToSettings 已由 SelectionActions 委托提供（进入设置时会顺带
    // 刷新选择模式），这里只补设置域新增的「按入口进二级页」。
    fun navigateToSettingsEntry(entry: com.example.yumoflatimagemanager.ui.screens.SettingsEntry) =
        screenManager.navigateToSettingsEntry(entry)
    fun navigateToAliyunLogin() = screenManager.navigateToAliyunLogin()
    fun updateAlbumsGridColumns(columns: Int) = albumMetaManager.updateAlbumsGridColumns(columns)
    
    /**
     * 处理返回按钮点击
     */
    // 返回键编排（委托到 navCoordinator，见 ADR 0022 ⑤4）
    private val navCoordinator get() = components.navCoordinator

    /** 处理返回键：优先级由纯函数决策，返回本次动作供 Activity 分派 UI 侧行为。 */
    fun handleBackPress(
        state: com.example.yumoflatimagemanager.feature.nav.NavigationCoordinator.BackLayerState
    ): com.example.yumoflatimagemanager.ui.BackAction = navCoordinator.handleBackPress(state)

    /**
     * 离开当前界面（退后台、打开大图等场景下 Activity 走 onStop）时清掉
     * "仅当前视图有效"的瞬态 UI 状态：目前只有"已移动"文件名角标。幂等。
     *
     * **刻意不清多选**：多选不是"仅当前视图有效"的瞬态——打开独立大图（PhotoViewerActivity）
     * 也会让宿主走 onStop，若在这里退出多选，用户"长按进入多选 → 点开大图 → 返回"后
     * 勾选全部丢失。多选只由用户显式退出（顶部栏取消 / 返回键退出多选），
     * 生命周期回调不代做决定。
     *
     * 历史注记：本方法曾与 [com.example.yumoflatimagemanager.ui.RefreshManager.refreshSelectionMode]
     * 同口径清多选；后者服务"离开相册回首页"的导航路径，语义仍正确，此处两者已分化。
     */
    fun clearTransientViewStateForLeave() {
        clearMovedImages() // 经 MediaActions 委托（by mediaActions）转发
    }
    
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

    // ==================== 云媒体编排（委托到 cloudOrchestrator，见 ADR 0038） ====================

    private val cloudOrchestrator get() = components.cloudOrchestrator

    val cloudDownloads get() = cloudOrchestrator.cloudDownloads
    val cloudDownloadingIds: StateFlow<Set<String>> get() = cloudOrchestrator.cloudDownloadingIds
    val cloudAttachProgress get() = cloudOrchestrator.cloudAttachProgress
    val cloudPendingAttach: StateFlow<Map<String, com.example.yumoflatimagemanager.data.PendingAttach>>
        get() = cloudOrchestrator.cloudPendingAttach
    val cancellingAlbums: StateFlow<Set<String>> get() = cloudOrchestrator.cancellingAlbums
    val deletingBackups: StateFlow<Set<String>> get() = cloudOrchestrator.deletingBackups
    val cloudAlbumStateFlow: StateFlow<Map<String, String>> get() = cloudOrchestrator.cloudAlbumStateFlow

    /** 启动时同步一次云意图状态（角标首帧就有值）。 */
    internal fun refreshCloudAlbumState() = cloudOrchestrator.refreshCloudAlbumState()

    /** 启动时同步一次未完成接入进度（让"继续接入"按钮首帧就有值）。 */
    internal fun refreshCloudPendingAttach() = cloudOrchestrator.refreshCloudPendingAttach()

    fun downloadSelectedCloudImages(orderedItems: List<ImageItem>) =
        cloudOrchestrator.downloadSelectedCloudImages(orderedItems)

    fun releaseSelectedImages(images: List<ImageItem>) = cloudOrchestrator.releaseSelectedImages(images)
    fun releaseSpaceForAlbum(album: Album) = cloudOrchestrator.releaseSpaceForAlbum(album)
    fun pinSelectedAlbumsToDevice() = cloudOrchestrator.pinSelectedAlbumsToDevice()
    fun unpinSelectedAlbumsFromDevice() = cloudOrchestrator.unpinSelectedAlbumsFromDevice()
    fun releaseSelectedAlbumsSpace() = cloudOrchestrator.releaseSelectedAlbumsSpace()
    fun deleteCloudBackup(album: Album) = cloudOrchestrator.deleteCloudBackup(album)
    fun pinAlbumToDevice(album: Album) = cloudOrchestrator.pinAlbumToDevice(album)
    fun resolveCloudOriginal(thumbUri: Uri): java.io.File? = cloudOrchestrator.resolveCloudOriginal(thumbUri)
    fun openCloudVideo(image: ImageItem, onReady: (Uri?) -> Unit) =
        cloudOrchestrator.openCloudVideo(image, onReady)
    fun cachedCloudThumbUri(image: ImageItem): Uri? = cloudOrchestrator.cachedCloudThumbUri(image)
    fun openCloudImage(
        image: ImageItem,
        onThumb: (Uri?) -> Unit,
        onFull: (Uri?) -> Unit = {},
        wantFull: Boolean = false
    ) = cloudOrchestrator.openCloudImage(image, onThumb, onFull, wantFull)
    fun refreshCloudMedia() = cloudOrchestrator.refreshCloudMedia()
    fun attachSelectedAlbumsToCloud(accountId: String? = null) =
        cloudOrchestrator.attachSelectedAlbumsToCloud(accountId)
    fun cancelSelectedAlbumsAttach() = cloudOrchestrator.cancelSelectedAlbumsAttach()
    fun detachSelectedAlbumsFromCloud() = cloudOrchestrator.detachSelectedAlbumsFromCloud()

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

    // ==================== 云盘中心（ADR 0057 阶段 3 · 方案 A） ====================

    private val _cloudAccounts = MutableStateFlow<List<com.example.yumoflatimagemanager.data.cloud.CloudAccount>>(emptyList())
    val cloudAccounts: StateFlow<List<com.example.yumoflatimagemanager.data.cloud.CloudAccount>> get() = _cloudAccounts

    private val _cloudAlbumBadges = MutableStateFlow<Map<String, com.example.yumoflatimagemanager.ui.components.CloudAlbumBadge>>(emptyMap())
    val cloudAlbumBadges: StateFlow<Map<String, com.example.yumoflatimagemanager.ui.components.CloudAlbumBadge>> get() = _cloudAlbumBadges

    // ==================== 云图去重（Item 406 阶段 B） ====================

    private val _duplicateSuggestions = MutableStateFlow<List<com.example.yumoflatimagemanager.data.cloud.dedup.DuplicateSuggestion>>(emptyList())
    val duplicateSuggestions: StateFlow<List<com.example.yumoflatimagemanager.data.cloud.dedup.DuplicateSuggestion>> get() = _duplicateSuggestions

    private val _duplicateHintVisible = MutableStateFlow(false)
    val duplicateHintVisible: StateFlow<Boolean> get() = _duplicateHintVisible

    /** 关闭首次重复提示：写持久化标记，之后不再主动弹。 */
    fun dismissDuplicateHint() {
        com.example.yumoflatimagemanager.data.cloud.dedup.DuplicateNoticeStore.markHintShown(context)
        _duplicateHintVisible.value = false
    }

    /** 删除重复组里的若干成员（复用现有云端删除路径），完成后重扫刷新角标。 */
    fun deleteDuplicateMembers(members: List<com.example.yumoflatimagemanager.data.cloud.dedup.DuplicateMember>) {
        if (members.isEmpty()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    for ((albumName, list) in members.groupBy { it.albumName }) {
                        components.mediaCloudActions.deleteCloudCounterparts(
                            albumName = albumName,
                            names = list.map { it.name }.toSet(),
                            remoteIds = list.map { it.remoteId }.toSet(),
                        )
                    }
                }
            }
            refreshCloudAlbumBadges()
        }
    }

    /** 读云盘账号（云盘中心用）；DB 读走 IO，不阻塞主线程。 */
    fun refreshCloudAccounts() {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val store = com.example.yumoflatimagemanager.data.cloud.CloudStore(context)
                    try {
                        store.accounts()
                    } finally {
                        store.close()
                    }
                }.getOrDefault(emptyList<com.example.yumoflatimagemanager.data.cloud.CloudAccount>())
            }
            _cloudAccounts.value = loaded
            refreshCloudAccountQuotaAndInfo(loaded)
        }
    }

    /** 接入云盘动作发起那一刻读一次账号（不把「当前云盘」做成全局状态，ADR 0057 D15）。 */
    suspend fun loadCloudAccountsForAttach(): List<com.example.yumoflatimagemanager.data.cloud.CloudAccount> =
        withContext(Dispatchers.IO) {
            runCatching {
                val store = com.example.yumoflatimagemanager.data.cloud.CloudStore(context)
                try {
                    store.accounts()
                } finally {
                    store.close()
                }
            }.getOrDefault(emptyList())
        }

    /** 账号配额/展示名从 CloudDriveClient 读取并写回 DB（失败静默，不阻塞已有列表展示）。 */
    private suspend fun refreshCloudAccountQuotaAndInfo(accounts: List<com.example.yumoflatimagemanager.data.cloud.CloudAccount>) {
        if (accounts.isEmpty()) return
        val changed = withContext(Dispatchers.IO) {
            runCatching {
                val store = com.example.yumoflatimagemanager.data.cloud.CloudStore(context)
                try {
                    var any = false
                    accounts.filter {
                        it.status == com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus.ACTIVE
                    }.forEach { acc ->
                        val client = com.example.yumoflatimagemanager.sync.media.CloudDriveClients
                            .forProvider(acc.provider, acc.id)
                        val quota = (client.quota() as? com.example.yumoflatimagemanager.sync.media.CloudDriveResult.Ok<com.example.yumoflatimagemanager.sync.media.CloudDriveQuota>)?.value
                        if (quota != null) {
                            store.updateAccountQuota(acc.id, quota.totalBytes, quota.usedBytes)
                            any = true
                        }
                        val info = (client.accountInfo() as? com.example.yumoflatimagemanager.sync.media.CloudDriveResult.Ok<com.example.yumoflatimagemanager.sync.media.CloudDriveAccountInfo>)?.value
                        val name = info?.displayName?.takeIf { it.isNotBlank() }
                        if (name != null && name != acc.displayName) {
                            store.updateAccountProfile(acc.id, name, null)
                            any = true
                        }
                    }
                    any
                } finally {
                    store.close()
                }
            }.getOrDefault(false)
        }
        if (changed) {
            val refreshed = withContext(Dispatchers.IO) {
                runCatching {
                    val store = com.example.yumoflatimagemanager.data.cloud.CloudStore(context)
                    try { store.accounts() } finally { store.close() }
                }.getOrDefault(emptyList())
            }
            _cloudAccounts.value = refreshed
        }
    }

    /** 主页相册 → 云盘角标（相册名 → 服务商 + 账号 + 是否去重确认的重复副本）。 */
    fun refreshCloudAlbumBadges() {
        viewModelScope.launch {
            val scanned = com.example.yumoflatimagemanager.data.cloud.dedup.DuplicateScan.scan(context)
            _duplicateSuggestions.value = scanned
            _duplicateHintVisible.value = com.example.yumoflatimagemanager.ui.cloud.DuplicateUiLogic.shouldShowFirstHint(
                scanned.isNotEmpty(),
                com.example.yumoflatimagemanager.data.cloud.dedup.DuplicateNoticeStore.isHintShown(context),
            )
            val index = withContext(Dispatchers.IO) {
                runCatching {
                    val store = com.example.yumoflatimagemanager.data.cloud.CloudStore(context)
                    try {
                        val accounts = store.accounts().associateBy { it.id }
                        val albumNames = store.logicalAlbums().associate { it.id to it.name }
                        val confirmed = scanned.filter { it.confidence == com.example.yumoflatimagemanager.data.cloud.dedup.DuplicateConfidence.CONFIRMED }
                        val map = HashMap<String, com.example.yumoflatimagemanager.ui.components.CloudAlbumBadge>()
                        for (landing in store.landings()) {
                            val account = accounts[landing.accountId] ?: continue
                            val ui = com.example.yumoflatimagemanager.ui.cloud.cloudAccountUi(account)
                            val name = albumNames[landing.albumId]?.takeIf { it.isNotBlank() } ?: landing.remoteName
                            if (name.isBlank()) continue
                            val duplicateCount = confirmed.count { group ->
                                group.members.any { member ->
                                    member.accountId == landing.accountId &&
                                        (member.albumId == landing.albumId ||
                                            (landing.remoteName.isNotBlank() && member.albumName == landing.remoteName))
                                }
                            }
                            map[name] = com.example.yumoflatimagemanager.ui.components.CloudAlbumBadge(
                                providerLabel = ui.providerLabel,
                                accountLabel = ui.displayName,
                                duplicateCopies = duplicateCount > 0,
                                duplicateCount = duplicateCount,
                            )
                        }
                        map
                    } finally {
                        store.close()
                    }
                }.getOrDefault(emptyMap<String, com.example.yumoflatimagemanager.ui.components.CloudAlbumBadge>())
            }
            _cloudAlbumBadges.value = index
        }
    }

    // ==================== 整本相册迁移（Item 407 阶段 B） ====================

    private val _migratableAlbums = MutableStateFlow<List<com.example.yumoflatimagemanager.ui.cloud.MigratableAlbumUi>>(emptyList())
    val migratableAlbums: StateFlow<List<com.example.yumoflatimagemanager.ui.cloud.MigratableAlbumUi>> get() = _migratableAlbums

    private val _albumMigrationUi = MutableStateFlow<com.example.yumoflatimagemanager.ui.cloud.AlbumMigrationUiState?>(null)
    val albumMigrationUi: StateFlow<com.example.yumoflatimagemanager.ui.cloud.AlbumMigrationUiState?> get() = _albumMigrationUi

    /** 读「有云端 PRIMARY 落点」的相册（云盘中心「整本相册迁移」列表）；没有落点的相册不出现。 */
    fun refreshMigratableAlbums() {
        viewModelScope.launch {
            val counts = (customAlbums + mediaContentManager.cloudAlbums).associate { it.name to it.count }
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val store = com.example.yumoflatimagemanager.data.cloud.CloudStore(context)
                    try {
                        val accounts = store.accounts().associateBy { it.id }
                        val names = store.logicalAlbums().associate { it.id to it.name }
                        store.landings()
                            .filter {
                                it.role == com.example.yumoflatimagemanager.data.cloud.LandingRole.PRIMARY.wire &&
                                    it.state == com.example.yumoflatimagemanager.data.cloud.LandingState.ACTIVE.wire
                            }
                            .mapNotNull { landing ->
                                val account = accounts[landing.accountId] ?: return@mapNotNull null
                                if (account.status != com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus.ACTIVE) return@mapNotNull null
                                val name = names[landing.albumId]?.takeIf { it.isNotBlank() } ?: landing.remoteName
                                if (name.isBlank()) return@mapNotNull null
                                com.example.yumoflatimagemanager.ui.cloud.MigratableAlbumUi(
                                    albumName = name,
                                    sourceAccountId = account.id,
                                    sourceAccountLabel = com.example.yumoflatimagemanager.ui.cloud.cloudAccountUi(account).displayName,
                                    sourceProvider = account.provider,
                                    imageCount = counts[name] ?: 0,
                                )
                            }
                            .distinctBy { it.sourceAccountId to it.albumName }
                    } finally {
                        store.close()
                    }
                }.getOrDefault(emptyList())
            }
            _migratableAlbums.value = loaded
        }
    }

    /** 开始一次迁移（引擎在 IO 跑，进度从 album_migrations 轮询）。运行中拒绝重复触发。 */
    fun startAlbumMigration(
        album: com.example.yumoflatimagemanager.ui.cloud.MigratableAlbumUi,
        target: com.example.yumoflatimagemanager.ui.cloud.CloudAccountUi,
    ) {
        if (_albumMigrationUi.value?.running == true) return
        viewModelScope.launch {
            _albumMigrationUi.value = com.example.yumoflatimagemanager.ui.cloud.AlbumMigrationUiState(
                albumName = album.albumName,
                sourceAccountId = album.sourceAccountId,
                sourceAccountLabel = album.sourceAccountLabel,
                targetAccountId = target.id,
                targetAccountLabel = target.displayName,
                state = com.example.yumoflatimagemanager.data.cloud.migration.MigrationState.COPYING,
                totalCount = album.imageCount,
                running = true,
            )
            val poller = launch(Dispatchers.IO) { pollAlbumMigrationProgress(album.albumName, target.id) }
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    com.example.yumoflatimagemanager.data.cloud.migration.AlbumMigrationFactory.start(
                        context, album.sourceAccountId, target.id, album.albumName,
                    )
                }.getOrNull()
            }
            poller.cancel()
            finishAlbumMigration(outcome, target.displayName)
        }
    }

    /** 仅 FAILED 且已有记录时可重试：调 engine.recover(record.id)。 */
    fun retryAlbumMigration() {
        val current = _albumMigrationUi.value ?: return
        if (current.running) return
        val migrationId = current.migrationId ?: return
        if (!com.example.yumoflatimagemanager.ui.cloud.canRecover(current.state)) return
        viewModelScope.launch {
            _albumMigrationUi.value = current.copy(error = null, running = true)
            val poller = launch(Dispatchers.IO) { pollAlbumMigrationProgress(current.albumName, current.targetAccountId) }
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    com.example.yumoflatimagemanager.data.cloud.migration.AlbumMigrationFactory.recover(context, migrationId)
                }.getOrNull()
            }
            poller.cancel()
            finishAlbumMigration(outcome, current.targetAccountLabel)
        }
    }

    /** 关闭进度弹窗（运行中不可关）。 */
    fun dismissAlbumMigrationUi() {
        val current = _albumMigrationUi.value ?: return
        if (!current.running) _albumMigrationUi.value = null
    }

    private suspend fun pollAlbumMigrationProgress(albumName: String, targetAccountId: String) {
        while (true) {
            val record = withContext(Dispatchers.IO) {
                runCatching {
                    val store = com.example.yumoflatimagemanager.data.cloud.CloudStore(context)
                    try {
                        com.example.yumoflatimagemanager.data.cloud.migration.CloudStoreAlbumMigrationStore(store)
                            .migrations()
                            .filter { it.migration.albumName == albumName && it.migration.targetAccountId == targetAccountId }
                            .maxByOrNull { it.migration.updatedAt }
                    } finally {
                        store.close()
                    }
                }.getOrNull()
            }
            val current = _albumMigrationUi.value
            if (record != null && current != null && current.running && current.albumName == albumName) {
                _albumMigrationUi.value = current.copy(
                    state = record.migration.state,
                    copiedCount = record.migration.copiedCount,
                    totalCount = record.migration.totalCount.takeIf { it > 0 } ?: current.totalCount,
                    error = record.migration.error,
                    migrationId = record.migration.id,
                )
            }
            kotlinx.coroutines.delay(500)
        }
    }

    private fun finishAlbumMigration(
        outcome: com.example.yumoflatimagemanager.data.cloud.migration.MigrationOutcome?,
        targetLabel: String,
    ) {
        val current = _albumMigrationUi.value ?: return
        val done = when (outcome) {
            is com.example.yumoflatimagemanager.data.cloud.migration.MigrationOutcome.Completed -> current.copy(
                state = com.example.yumoflatimagemanager.data.cloud.migration.MigrationState.DONE,
                copiedCount = outcome.migration.copiedCount,
                totalCount = outcome.migration.totalCount,
                error = null,
                migrationId = outcome.migration.id,
                running = false,
            )
            is com.example.yumoflatimagemanager.data.cloud.migration.MigrationOutcome.Failed -> current.copy(
                state = com.example.yumoflatimagemanager.data.cloud.migration.MigrationState.FAILED,
                copiedCount = outcome.migration.copiedCount,
                totalCount = outcome.migration.totalCount,
                error = outcome.reason,
                migrationId = outcome.migration.id,
                running = false,
            )
            is com.example.yumoflatimagemanager.data.cloud.migration.MigrationOutcome.Rejected -> current.copy(
                state = com.example.yumoflatimagemanager.data.cloud.migration.MigrationState.FAILED,
                error = outcome.reason,
                running = false,
            )
            null -> current.copy(
                state = com.example.yumoflatimagemanager.data.cloud.migration.MigrationState.FAILED,
                error = "迁移失败：未知错误",
                running = false,
            )
        }
        _albumMigrationUi.value = done
        if (done.state == com.example.yumoflatimagemanager.data.cloud.migration.MigrationState.DONE) {
            AppMessageBus.show(
                "相册「" + done.albumName + "」已迁移到 " + targetLabel,
                kind = AppMessageBus.NoticeKind.INFO,
            )
            refreshCloudAccounts()
            refreshCloudAlbumBadges()
            refreshMigratableAlbums()
        }
    }

    /** 设为主账号（ADR 0060 D3）：配置同步改绑到该账号；旧主账号降为普通落点。 */
    fun cloudSetPrimaryAccount(accountId: String) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val store = com.example.yumoflatimagemanager.data.cloud.CloudStore(context)
                    try {
                        store.setPrimaryAccount(accountId)
                    } finally {
                        store.close()
                    }
                }.getOrDefault(false)
            }
            if (ok) {
                refreshCloudAccounts()
                AppMessageBus.show(
                    "已设为主账号，配置同步改绑到该账号",
                    kind = AppMessageBus.NoticeKind.INFO,
                )
            } else {
                AppMessageBus.show(
                    "设为主账号失败：只有已连接的微软账号才能设为主账号",
                    kind = AppMessageBus.NoticeKind.ERROR,
                )
            }
        }
    }

    /** 登出：清登录态、账号置 REMOVED，保留相册落点（可再「重新登录」）。 */
    fun cloudSignOut(accountId: String) {
        viewModelScope.launch {
            val account = _cloudAccounts.value.firstOrNull { it.id == accountId } ?: return@launch
            if (account.provider == com.example.yumoflatimagemanager.data.cloud.CloudProvider.ONEDRIVE) {
                runCatching { com.example.yumoflatimagemanager.auth.MsalAuthManager.signOutAccount(account.providerAccountId) }
                com.example.yumoflatimagemanager.data.cloud.OneDriveAccountLinker.linkSignedOut(context, account.providerAccountId)
            } else {
                withContext(Dispatchers.IO) {
                    val store = com.example.yumoflatimagemanager.data.cloud.CloudStore(context)
                    try {
                        store.updateAccountStatus(accountId, com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus.REMOVED)
                    } finally {
                        store.close()
                    }
                }
            }
            refreshCloudAccounts()
            refreshCloudAlbumBadges()
        }
    }

    /** 删除登录：清凭据 + 删账号行与它的相册落点（云端文件不动）。 */
    fun cloudDeleteLogin(accountId: String) {
        viewModelScope.launch {
            val account = _cloudAccounts.value.firstOrNull { it.id == accountId }
            if (account != null && account.provider == com.example.yumoflatimagemanager.data.cloud.CloudProvider.ONEDRIVE) {
                runCatching { com.example.yumoflatimagemanager.auth.MsalAuthManager.signOutAccount(account.providerAccountId) }
            }
            withContext(Dispatchers.IO) {
                val store = com.example.yumoflatimagemanager.data.cloud.CloudStore(context)
                try {
                    store.deleteAccountAndLandings(accountId)
                } finally {
                    store.close()
                }
            }
            refreshCloudAccounts()
            refreshCloudAlbumBadges()
        }
    }

    /**
     * 阿里云盘应用内登录拿到 refresh_token 后收尾（Item 388 第 4 步）：
     * 令牌落加密库 → 写 / 刷新 cloud_accounts 的 ALIYUN 账号行 → 清该账号 token 缓存。
     * 任一步失败返回 null（登录页据此显式停在失败态，不静默返回）。
     */
    fun cloudCompleteAliyunLogin(
        captured: com.example.yumoflatimagemanager.auth.CapturedAliyunTokens
    ): String? {
        val saved = com.example.yumoflatimagemanager.auth.AliyunPanAuthSource.Default.onLoginCaptured(captured)
        if (!saved) return null
        val accountId = com.example.yumoflatimagemanager.data.cloud.AliyunAccountLinker.linkSignedIn(context) ?: return null
        com.example.yumoflatimagemanager.auth.CloudTokenSource.invalidate(accountId)
        return accountId
    }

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
                // item334：定时器到期按批次号清自己那批（别的批次原样保留），互不牵连
                onApplyTagFlashClear = { batchId -> ref.vm.clearTagFlashBatch(batchId) },
                onInvalidateFilterCache = { ref.vm.filterEngine.clearFilterCache() },
                onRemoveTagCover = { tagId -> ref.vm.removeTagCoverPersistence(tagId) },
                onTagGroupSwitch = { tagId, hasRefs -> ref.vm.handleTagGroupSwitch(tagId, hasRefs) },
                // 打标签 / 移除标签确认后退出多选（幂等：内部自判是否在多选）
                onExitMultiSelect = { ref.vm.selectionManager.exitSelectionMode() }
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
