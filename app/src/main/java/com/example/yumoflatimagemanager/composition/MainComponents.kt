package com.example.yumoflatimagemanager.composition

import androidx.lifecycle.viewModelScope
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.feature.album.manager.AlbumLoadManager
import com.example.yumoflatimagemanager.feature.album.manager.AlbumMetadataManager
import com.example.yumoflatimagemanager.feature.filter.manager.FilterEngine
import com.example.yumoflatimagemanager.feature.media.manager.MediaActionsImpl
import com.example.yumoflatimagemanager.feature.mediaops.manager.CopyMoveOperations
import com.example.yumoflatimagemanager.feature.mediaops.manager.DeleteOperations
import com.example.yumoflatimagemanager.feature.mediaops.manager.MediaTimeManager
import com.example.yumoflatimagemanager.feature.nav.NavigationCoordinator
import com.example.yumoflatimagemanager.feature.secure.manager.AlbumPrivacyManager
import com.example.yumoflatimagemanager.feature.share.manager.ShareActions
import com.example.yumoflatimagemanager.feature.tag.manager.TagAlbumProvider
import com.example.yumoflatimagemanager.feature.tag.manager.TagCoverManager
import com.example.yumoflatimagemanager.feature.tag.manager.TagRecycleArchiver
import com.example.yumoflatimagemanager.feature.tag.manager.TagSortOperations
import com.example.yumoflatimagemanager.feature.tag.manager.TagStructureCache
import com.example.yumoflatimagemanager.feature.watermark.WatermarkOperations
import com.example.yumoflatimagemanager.startup.StartupCoordinator
import com.example.yumoflatimagemanager.ui.screens.Screen

/**
 * MainViewModel 的组合根：集中装配 16 个域管理器（见 ADR 0023）。
 *
 * 由 MainViewModel 以 `by lazy { MainComponents(this, mediaActions, isColdStart) }` 持有，
 * 首次访问发生在宿主构造完成之后（start() / 各转发方法），因此：
 * - 构造参数里的直接引用（tagsFlow / mediaContentManager / selectionManager 等）取到的都是已初始化字段；
 * - 回调一律走 lambda（`{ vm.images }` / `{ vm.loadTagAlbumImages(album) }`），捕获引用、延迟求值，
 *   即使回调目标再转发回 MainViewModel 的其他组件也不会在构造期产生递归。
 *
 * 声明顺序即构造顺序，被依赖者必须在前：
 *   filterEngine ← tagAlbumProvider / albumMetaManager
 *   tagRecycleArchiver ← deleteOps
 *   watermarkOps / albumLoadManager ← startupCoordinator
 */
internal class MainComponents(
    private val vm: MainViewModel,
    private val mediaActions: MediaActionsImpl,
    isColdStart: Boolean
) {
    // 筛选引擎（ADR 0015 三段式；被 tagAlbumProvider / albumMetaManager 依赖，最先声明）
    val filterEngine = FilterEngine(
        context = vm.context,
        scope = vm.viewModelScope,
        tagRepo = vm.tagRepo,
        selectionManager = vm.selectionManager,
        imagesProvider = { vm.images },
        activeFilterIdsProvider = { vm.tagViewModel.activeTagFilterIds },
        excludedIdsProvider = { vm.tagViewModel.excludedTagIds },
        reconcilerMediaProvider = {
            vm.mediaContentManager.allImages + vm.mediaContentManager.allVideos + vm.mediaContentManager.allPrivateImages
        },
        currentResultProvider = { vm._filteredImagesFlow.value },
        onResult = { result -> vm._filteredImagesFlow.value = result },
        onFilteringChanged = { filtering -> vm._isFiltering.value = filtering },
        onSuspectedChanged = { suspected -> vm._suspectedCloudImages.value = suspected }
    )

    // 标签结构缓存 + 封面
    val tagStructureCache = TagStructureCache(vm.tagRepo)

    val tagCoverManager = TagCoverManager(
        tagRepo = vm.tagRepo,
        scope = vm.viewModelScope,
        tagCoverUrisProvider = { vm.tagCoverUris },
        onTagCoverUrisChanged = { uris -> vm.tagCoverUris = uris },
        mediaPoolProvider = {
            vm.mediaContentManager.allImages + vm.mediaContentManager.allVideos + vm.mediaContentManager.allPrivateImages
        },
        mediaUriSetProvider = { vm.mediaContentManager.mediaUriSet }
    )

    // 删除图片时的标签回收站建档（标签域，ADR 0022 ⑤3b）
    val tagRecycleArchiver = TagRecycleArchiver(
        context = vm.context,
        tagRepo = vm.tagRepo
    )

    // 删除的**顺序不变量**（归档必须早于删文件）：删图片与删相册共用，见 CONTEXT「删除档案」。
    val mediaDeletion = com.example.yumoflatimagemanager.feature.mediaops.manager.MediaDeletion(
        archive = { images -> tagRecycleArchiver.archiveDeletedImages(images) },
        fileDeleter = { images ->
            val result = com.example.yumoflatimagemanager.media.FileOperationManager.deleteFiles(
                context = vm.context,
                images = images,
                callback = object : com.example.yumoflatimagemanager.media.FileOperationManager.OperationProgressCallback {
                    override fun onProgress(current: Int, total: Int, fileName: String) {}
                    override fun onCompleted(result: com.example.yumoflatimagemanager.media.FileOperationManager.OperationResult) {}
                }
            )
            com.example.yumoflatimagemanager.feature.mediaops.manager.DeletionResult(
                success = result.success,
                message = result.message
            )
        },
        onDeleted = { /* 删图片的刷新/提示由 DeleteOperations 按原时机处理 */ }
    )

    // 水印（feature/watermark）
    val watermarkOps = WatermarkOperations(
        context = vm.context,
        db = vm.db,
        scope = vm.viewModelScope,
        selectionManager = vm.selectionManager,
        images = { vm.images },
        onRefreshMedia = { mediaActions.refreshMedia() },
        showProgressDialog = { vm.showOperationProgressDialog = it },
        setOperationProgress = { vm.operationProgress = it },
        setOperationTotal = { vm.operationTotal = it },
        setOperationFileName = { vm.currentOperationFileName = it }
    )

    // 标签排序/分组（ADR 0022 Q6；旧并行实现已随 ADR 0036 删除）
    val tagSortOps = TagSortOperations(
        scope = vm.viewModelScope,
        tagsFlow = vm.tagsFlow,
        tagRepo = vm.tagRepo,
        onTriggerTagReferenceRefresh = { vm.tagViewModel.triggerTagReferenceRefresh() }
    )

    // 复制/移动操作（ADR 0022）
    // 云图按需下载（阶段二 P1/P3）：复制/移动/分享前把未下载云图落地；声明需早于 copyMoveOps。
    val mediaCloudDownloader = com.example.yumoflatimagemanager.sync.media.MediaCloudDownloader(
        context = vm.context,
        scope = vm.viewModelScope,
        mediaContentManager = vm.mediaContentManager
    )

    val copyMoveOps = CopyMoveOperations(
        context = vm.context,
        scope = vm.viewModelScope,
        selectionManager = vm.selectionManager,
        mediaOpState = vm.mediaOpState,
        ensurePermissionForFileOps = { mediaActions.ensureManageAllFilesPermissionForFileOps() },
        currentAlbumProvider = { vm.selectedAlbum },
        groupedChildIdsProvider = { vm.getGroupedAlbumChildIds() },
        onRemoveImagesFromView = { ids -> mediaActions.removeImagesFromView(ids) },
        onAddMovedImageName = { name -> vm.addMovedImageName(name) },
        onAddPendingOperationImageIds = { ids -> mediaActions.addPendingOperationImageIds(ids) },
        onRemovePendingOperationImageIds = { ids -> mediaActions.removePendingOperationImageIds(ids) },
        onAddMovingInPlaceImageIds = { ids -> vm._movingInPlaceImageIds = vm._movingInPlaceImageIds + ids },
        onRemoveMovingInPlaceImageIds = { ids -> vm._movingInPlaceImageIds = vm._movingInPlaceImageIds - ids },
        onRefreshMedia = { onDone -> mediaActions.refreshMedia(onDone) },
        cloudDownloaderProvider = { mediaCloudDownloader },
        mediaContentManagerProvider = { vm.mediaContentManager },
        isCloudLinkedProvider = { album -> vm.mediaContentManager.isCloudLinked(album) }
    )

    // 删除选中图片（ADR 0022 ⑤3b）
    val deleteOps = DeleteOperations(
        context = vm.context,
        scope = vm.viewModelScope,
        selectionManager = vm.selectionManager,
        mediaOpState = vm.mediaOpState,
        imagesProvider = { vm.images },
        onImagesChanged = { list -> vm.images = list },
        onArchiveDeletedImages = { imagesToDelete -> tagRecycleArchiver.archiveDeletedImages(imagesToDelete) },
        onTriggerFilterUpdate = { vm.triggerFilterUpdate() },
        onRefreshMedia = { mediaActions.refreshMedia() },
        onUpdateAllTagStatistics = { vm.updateAllTagStatistics() },
        mediaDeletion = mediaDeletion,
        // 删除=两端都删（审查 P0-4）：删本地时同步删云端对应文件
        onDeleteCloudCounterparts = { images -> mediaCloudActions.deleteCloudFilesForImages(images) },
        // 撤销窗口内登记/注销待删 id：让窗口内的磁盘重读跳过这些行，修删除后回闪（DF-1）
        onAddPendingOperationImageIds = { ids -> mediaActions.addPendingOperationImageIds(ids) },
        onRemovePendingOperationImageIds = { ids -> mediaActions.removePendingOperationImageIds(ids) }
    )

    // 本地相册接入云端（阶段二 P2a）
    val mediaCloudUploader = com.example.yumoflatimagemanager.sync.media.MediaCloudUploader(
        context = vm.context,
        scope = vm.viewModelScope,
        tagRepo = vm.tagRepo
    )

    // 云媒体动作：释放空间 / 删除云端（阶段二 P2b）
    val mediaCloudActions = com.example.yumoflatimagemanager.sync.media.MediaCloudActions(
        context = vm.context,
        scope = vm.viewModelScope,
        mediaContentManager = vm.mediaContentManager,
        tagRepo = vm.tagRepo
    )

    // 相册数据加载（ADR 0022 ⑤2）
    val albumLoadManager = AlbumLoadManager(
        context = vm.context,
        scope = vm.viewModelScope,
        mediaContentManager = vm.mediaContentManager,
        albumManager = vm.albumManager,
        pendingOperationImageIdsProvider = { vm._pendingOperationImageIds },
        movingInPlaceImageIdsProvider = { vm._movingInPlaceImageIds },
        previousImagesProvider = { vm.images },
        onMainAlbumsChanged = { albums -> vm.mainAlbums = albums },
        onCustomAlbumsChanged = { albums -> vm.customAlbums = albums },
        onImagesChanged = { list -> vm.images = list },
        onUpdateAllTagStatistics = { vm.updateAllTagStatistics() },
        onUpdateGridColumnCount = { album -> mediaActions.updateGridColumnCountForOrientation(album) },
        onTriggerFilterUpdate = { vm.triggerFilterUpdate() },
        onLoadTagAlbumImages = { album -> vm.loadTagAlbumImages(album) }
    )

    // 标签虚拟相册（ADR 0022 ⑤4）
    val tagAlbumProvider = TagAlbumProvider(
        context = vm.context,
        scope = vm.viewModelScope,
        tagRepo = vm.tagRepo,
        mediaContentManager = vm.mediaContentManager,
        albumManager = vm.albumManager,
        screenManager = vm.screenManager,
        filterEngine = filterEngine,
        clearAllTagFilters = { vm.tagViewModel.clearAllTagFilters() },
        imagesProvider = { vm.images },
        onImagesChanged = { list -> vm.images = list },
        onUpdateGridColumnCount = { album -> mediaActions.updateGridColumnCountForOrientation(album) },
        pendingOperationImageIdsProvider = { vm._pendingOperationImageIds },
        virtualAlbumActiveTagIdsProvider = { vm.tagViewModel.virtualAlbumActiveTagFilterIds },
        virtualAlbumExcludedTagIdsProvider = { vm.tagViewModel.virtualAlbumExcludedTagIds }
    )

    // 相册隐私切换（ADR 0022 ⑤5）
    val albumPrivacyManager = AlbumPrivacyManager(
        context = vm.context,
        scope = vm.viewModelScope,
        selectionManager = vm.selectionManager,
        mediaContentManager = vm.mediaContentManager,
        findAlbumRealPath = { albumId -> vm.getAlbumRealPath(albumId) },
        onRequestSubfolderConfirm = { albumsInfo, onConfirm, onCancel ->
            vm.showPrivateAlbumConfirmDialog(albumsInfo, onConfirm, onCancel)
        },
        onLoadAlbumData = { albumLoadManager.loadAlbumData() }
    )

    // 相册元数据与配置（ADR 0022 ⑤3a）
    val albumMetaManager = AlbumMetadataManager(
        context = vm.context,
        scope = vm.viewModelScope,
        mediaContentManager = vm.mediaContentManager,
        albumManager = vm.albumManager,
        selectionManager = vm.selectionManager,
        uiStateManager = vm.uiStateManager,
        ensurePermissionForFileOps = { mediaActions.ensureManageAllFilesPermissionForFileOps() },
        orientationProvider = { mediaActions.getCurrentOrientation() },
        onLoadAlbumData = { albumLoadManager.loadAlbumData() },
        onLoadAlbumImages = { album -> vm.loadAlbumImages(album) },
        onInvalidateFilterCache = { filterEngine.invalidateCache() },
        onGetFirstMediaUriForTag = { tagId, sortConfig -> vm.getFirstMediaUriForTag(tagId, sortConfig) },
        mainAlbumsProvider = { vm.mainAlbums },
        onMainAlbumsChanged = { albums -> vm.mainAlbums = albums },
        customAlbumsProvider = { vm.customAlbums },
        onCustomAlbumsChanged = { albums -> vm.customAlbums = albums },
        tagCoverUrisProvider = { vm.tagCoverUris },
        onTagCoverUrisChanged = { uris -> vm.tagCoverUris = uris },
        onGridColumnCountChanged = { value -> vm.gridColumnCount = value },
        onAlbumsGridColumnCountChanged = { value -> vm.albumsGridColumnCount = value },
        // 删除相册时同时删云端备份（删=两端都删）；用挂起版本等待云端删除完成
        onDeleteCloudAlbum = { album -> mediaCloudActions.deleteCloudAlbumAwait(album) },
        // 已接入相册改名时同步改云端目录名
        onRenameCloudAlbum = { album, newName -> mediaCloudActions.renameCloudAlbumAwait(album, newName) },
        // 相册删除：标签归档（复用图片删除同一实现）+ 删后重扫媒体
        onArchiveDeletedImages = { images -> tagRecycleArchiver.archiveDeletedImages(images) },
        onRefreshMedia = { mediaActions.refreshMedia() },
        mediaOpState = vm.mediaOpState,
        // 删除顺序不变量：归档必须早于删文件，与图片删除共用
        mediaDeletion = mediaDeletion
    )

    // 启动编排（ADR 0022 ⑤1）
    val startupCoordinator = StartupCoordinator(
        context = vm.context,
        scope = vm.viewModelScope,
        mediaContentManager = vm.mediaContentManager,
        isColdStart = isColdStart,
        tagsFlow = vm.tagsFlow,
        host = object : StartupCoordinator.StartupHost {
            override fun clearScrollPositionOnAppRestart() = mediaActions.clearScrollPositionOnAppRestart()
            override fun restoreTagStates() { vm.tagViewModel.restoreAllTagStates() }
            override fun updateGridColumnCountForOrientation() = mediaActions.updateAlbumsGridColumnCountForOrientation()
            override fun albumsGridColumnCount(): Int = vm.albumsGridColumnCount
            override fun loadWatermarkPresets() = watermarkOps.loadWatermarkPresets()
            override fun invalidateTagStructureCache() = tagStructureCache.invalidate()
            override suspend fun pruneStaleTagCovers() = tagCoverManager.pruneStaleTagCovers()
            override fun updateAlbumsFromCache(albums: List<Album>) = albumLoadManager.updateAlbumsFromCache(albums)
            override fun loadAlbumData(cloudAlbums: Pair<List<Album>, Map<String, List<ImageItem>>>?) =
                albumLoadManager.loadAlbumData(cloudAlbums)
            override fun refreshCloudState() {
                vm.refreshCloudAlbumState()
                vm.refreshCloudPendingAttach()
            }
            override suspend fun saveCacheAndWarmup() = albumLoadManager.saveCacheAndWarmup()
        }
    )

    // 云媒体编排（自 MainViewModel 抽出，ADR 0038）
    // 依赖 mediaCloudDownloader(106) / mediaCloudUploader(145) / mediaCloudActions(151)，均已在前声明。
    val cloudOrchestrator = com.example.yumoflatimagemanager.feature.cloud.manager.CloudMediaOrchestrator(
        context = vm.context,
        scope = vm.viewModelScope,
        mediaContentManager = vm.mediaContentManager,
        selectionManager = vm.selectionManager,
        mediaCloudDownloader = mediaCloudDownloader,
        mediaCloudUploader = mediaCloudUploader,
        mediaCloudActions = mediaCloudActions,
        selectedAlbumsProvider = { vm.getSelectedAlbumsList() },
        refreshMedia = { mediaActions.refreshMedia() },
        loadAlbumData = { albumLoadManager.loadAlbumData() },
        notify = { msg -> com.example.yumoflatimagemanager.ui.components.AppMessageBus.show(msg) }
    )

    // 返回键编排（ADR 0022 ⑤4）
    val navCoordinator = NavigationCoordinator(
        host = object : NavigationCoordinator.NavigationHost {
            override fun isSelectionMode(): Boolean = vm.isSelectionMode
            override fun clearSelectionAndExitSelectionMode() {
                vm.selectionManager.clearSelection()
                vm.selectionManager.toggleSelectionMode()
            }
            override fun isCreateAlbumDialogVisible(): Boolean = vm.showCreateAlbumDialog
            override fun hideCreateAlbumDialog() { vm.uiStateManager.hideCreateAlbumDialog() }
            override fun isInAlbumDetail(): Boolean = vm.currentScreen is Screen.AlbumDetail
            override fun refreshSelectionMode() { vm.refreshManager.refreshSelectionMode() }
            override fun screenBack() { vm.screenManager.handleBackPress() }
        }
    )

    // 时间属性更新（ADR 0022 ⑤6）
    val mediaTimeManager = MediaTimeManager(
        context = vm.context,
        scope = vm.viewModelScope,
        selectionManager = vm.selectionManager,
        onRefreshMedia = { mediaActions.refreshMedia() }
    )

    // 分享与临时展示（ADR 0022 ⑤6）
    val shareActions = ShareActions(
        context = vm.context,
        scope = vm.viewModelScope,
        selectionManager = vm.selectionManager,
        mediaContentManager = vm.mediaContentManager
    )
}
