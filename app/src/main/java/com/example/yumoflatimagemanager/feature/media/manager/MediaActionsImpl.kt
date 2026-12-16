package com.example.yumoflatimagemanager.feature.media.manager

import android.content.Context
import android.os.Build
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumsGridScrollMemory
import com.example.yumoflatimagemanager.data.AlbumsGridScrollPolicy
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.ScrollPosition
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.feature.media.MediaActions
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.permissions.PermissionsManager
import com.example.yumoflatimagemanager.ui.UiStateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [MediaActions] 的实现：整库刷新、存储权限、网格列数、滚动位置、移动/待操作标记。
 *
 * 依赖以 provider lambda 传入（同 TagActionsImpl），避免 feature 包反向依赖 ViewModel。
 * 其中若干方法原本是 ViewModel 的 private 成员、被其他管理器的构造回调直接引用，
 * 这里改为 `internal`：接口只承诺 UI 需要的能力，内部回调走具体类型（见 ADR 0023）。
 *
 * 日志/Toast 行为与原实现保持一致。
 */
class MediaActionsImpl(
    private val contextProvider: () -> Context,
    private val scopeProvider: () -> CoroutineScope,
    private val mediaContentManagerProvider: () -> MediaContentManager,
    private val uiStateManagerProvider: () -> UiStateManager,
    private val selectedAlbumProvider: () -> Album?,
    private val imagesProvider: () -> List<ImageItem>,
    private val onImagesChanged: (List<ImageItem>) -> Unit,
    private val filteredImagesProvider: () -> List<ImageItem>,
    private val onFilteredImagesChanged: (List<ImageItem>) -> Unit,
    private val onAlbumsGridColumnCountChanged: (Int) -> Unit,
    private val onGridColumnCountChanged: (Int) -> Unit,
    private val movedImageNamesProvider: () -> Set<String>,
    private val onMovedImageNamesChanged: (Set<String>) -> Unit,
    private val pendingOperationIdsProvider: () -> Set<String>,
    private val onPendingOperationIdsChanged: (Set<String>) -> Unit,
    private val onLoadAlbumData: () -> Unit,
    private val onUpdateAllTagStatistics: () -> Unit,
    private val onUpdateAlbumSortConfig: (Album, SortConfig) -> Unit,
    private val onRestoreTagStates: () -> Unit
) : MediaActions {

    private val context get() = contextProvider()
    private val scope get() = scopeProvider()
    private val media get() = mediaContentManagerProvider()

    // ── 整库刷新 ────────────────────────────────────────────────────

    override fun refreshMedia(onDone: (() -> Unit)?) {
        // 先异步加载所有媒体内容，然后再加载相册数据
        scope.launch {
            // 在IO线程中异步加载媒体内容和私密相册内容
            withContext(Dispatchers.IO) {
                media.loadAllMedia()
                // 在IO线程预加载私密相册内容，避免loadAlbumData在主线程执行文件I/O
                val privateIds = com.example.yumoflatimagemanager.secure.SecureModeManager
                    .getPrivateAlbumIds(context)
                if (privateIds.isNotEmpty()) {
                    media.loadPrivateContent(context, privateIds)
                } else if (media.privateAlbums.isNotEmpty()) {
                    media.loadPrivateContent(context, emptyList())
                }
            }

            // 在主线程中更新UI数据（loadPrivateContent缓存已命中，不阻塞）
            withContext(Dispatchers.Main) {
                onLoadAlbumData()
                // 刷新标签统计信息
                onUpdateAllTagStatistics()
                onDone?.invoke()
            }
        }
    }

    override fun loadMediaData() {
        // 使用异步方式重新加载所有媒体内容，确保权限变更后能获取最新数据
        refreshMedia()
    }

    /**
     * 回前台（RESUMED）时的轻量刷新：**已初始化过就只重算相册快照，不重扫全库**。
     *
     * 为什么：原先 RESUMED 每次都 `loadMediaData()` → `loadAllMedia()` 全量查 MediaStore，
     * 热启动/从相册返回首页都被这次冗余全表扫描拖慢（实测热启动 700ms 级）。
     * 而 MediaStore 的增删改本就有 [MediaContentManager] 内的 ContentObserver 兜底触发重扫，
     * 权限授予/调试等确需全量的路径仍走 [loadMediaData]。这里只把内存里的现有媒体重排成相册（便宜）。
     */
    override fun refreshOnResumeIfLoaded() {
        if (!media.isInitialized()) {
            // 冷启动早期：媒体还没初始化。**什么都不做，让启动编排负责**——它会把
            // 媒体初始化 + 相册数据合并（含云缓存）后**只写一次 UI**。
            // 曾经这里立刻 refreshMedia() 全量扫库并写 UI，于是冷启动首屏被写两遍：
            // 先是没有云卡的本地列表，再是补上云卡的最终列表，卡片因此"先少几张、
            // 再插入、其余整体下移"（场景四：开屏消失后相册元素仍在移动）。
            // 启动编排完成后 isInitialized() 即为 true，后续 resume 走下面的轻量路径。
            return
        }
        scope.launch {
            withContext(Dispatchers.Main) {
                onLoadAlbumData()
            }
        }
    }

    override fun triggerRandomRefresh() {
        com.example.yumoflatimagemanager.media.MediaManager.triggerManualRefresh()
        selectedAlbumProvider()?.let { album ->
            val globalRandomConfig = ConfigManager.readAlbumConfig().randomConfig
                ?: com.example.yumoflatimagemanager.data.RandomConfig()
            val currentRandomConfig = album.sortConfig.randomConfig
                ?: com.example.yumoflatimagemanager.data.RandomConfig()
            // 随机模式已改为全局配置（设置页），刷新时整体同步，避免相册快照残留旧模式
            val mergedRandomConfig = currentRandomConfig.copy(
                mode = globalRandomConfig.mode,
                timeWindowHours = globalRandomConfig.timeWindowHours,
                similarityThreshold = globalRandomConfig.similarityThreshold,
                newImagePosition = globalRandomConfig.newImagePosition
            )
            val updatedConfig = album.sortConfig.copy(randomConfig = mergedRandomConfig)
            onUpdateAlbumSortConfig(album, updatedConfig)
        }
        AppMessageBus.show("已刷新随机排序")
    }

    // ── 存储权限 ────────────────────────────────────────────────────

    override fun hasRequiredPermissions(): Boolean {
        return PermissionsManager.hasRequiredPermissions(context)
    }

    override fun onStoragePermissionGranted() {
        ConfigManager.clearCache()
        // 重新加载标签与网格配置到内存
        onRestoreTagStates()
        updateAlbumsGridColumnCountForOrientation()
        selectedAlbumProvider()?.let { updateGridColumnCountForOrientation(it) }
    }

    private fun hasStoragePermission(): Boolean {
        return PermissionsManager.hasRequiredPermissions(context)
    }

    /**
     * 文件操作前的权限闸门：缺 MANAGE_EXTERNAL_STORAGE 或基础存储权限时提示并拉起设置。
     * 被 CopyMoveOperations / AlbumMetadataManager 的构造回调引用，故为 internal。
     */
    internal fun ensureManageAllFilesPermissionForFileOps(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !PermissionsManager.isManageAllFilesGranted()) {
            scope.launch(Dispatchers.Main) {
                AppMessageBus.show("需要“管理所有文件”权限才能执行此操作，请在设置中授权")
                PermissionsManager.openManageAllFilesPermissionSettings(context)
            }
            return false
        }

        if (!PermissionsManager.hasRequiredPermissions(context)) {
            scope.launch(Dispatchers.Main) {
                AppMessageBus.show("存储权限不足，请授予后重试")
            }
            return false
        }

        return true
    }

    // ── 网格列数与滚动 ──────────────────────────────────────────────

    override fun updateAlbumsGridColumnCountForOrientation() {
        if (!hasStoragePermission()) return
        val orientation = getCurrentOrientation()
        val albumConfig = ConfigManager.readAlbumConfig()
        onAlbumsGridColumnCountChanged(
            when (orientation) {
                android.content.res.Configuration.ORIENTATION_LANDSCAPE ->
                    albumConfig.albumsGridColumns.landscape
                else -> albumConfig.albumsGridColumns.portrait
            }
        )
    }

    /** 按当前方向重算某个相册的网格列数；被 AlbumLoadManager / TagAlbumProvider 回调引用，故为 internal */
    internal fun updateGridColumnCountForOrientation(album: Album) {
        if (!hasStoragePermission()) return
        val orientation = getCurrentOrientation()
        val albumConfig = ConfigManager.readAlbumConfig()
        val gridColumns = albumConfig.gridColumns[album.id]
        onGridColumnCountChanged(
            when (orientation) {
                android.content.res.Configuration.ORIENTATION_LANDSCAPE -> gridColumns?.landscape ?: 6
                else -> gridColumns?.portrait ?: 4
            }
        )
    }

    /** 被 AlbumMetadataManager 的 orientationProvider 回调引用，故为 internal */
    internal fun getCurrentOrientation(): Int {
        return context.resources.configuration.orientation
    }

    override fun saveGridScroll(firstIndex: Int, firstOffset: Int, topAlbumId: String?) {
        val next = ScrollPosition(firstIndex, firstOffset, topAlbumId)
        val albumConfig = ConfigManager.readAlbumConfig()
        // 处置规则全部收敛在 AlbumsGridScrollPolicy（纯 JVM 可测），这里只做「读配置 → 交判定 → 需要时写盘」：
        //  - 会话内存**无条件**记实时位置（含 (0,0)、不经磁盘守卫）。缺陷 ① 的修复主体：
        //    从底部快速滚回顶部后立刻进相册，离屏那一刻位置是 (0,0)，磁盘守卫会拒绝落盘；
        //    没有内存记忆时，退回主页按磁盘旧底部值恢复 → 回弹。见 AlbumsGridScrollMemory。
        //  - 磁盘写受两道守卫约束（无变化不写 / (0,0) 不写）。这两道是防止「默认值＋新 mtime」
        //    覆盖云端配置的红线（真机实测缺陷，见 ConfigMigrationContent 说明），语义不变。
        AlbumsGridScrollPolicy.applySave(
            memory = AlbumsGridScrollMemory.shared,
            previous = albumConfig.gridScrollPositions["default"],
            next = next,
        ) { toWrite ->
            albumConfig.gridScrollPositions["default"] = toWrite
            ConfigManager.writeAlbumConfig(albumConfig)
        }
    }

    override fun loadGridScroll(): ScrollPosition {
        val albumConfig = ConfigManager.readAlbumConfig()
        // 会话内存优先（能记住磁盘守卫拒绝落盘的顶部 (0,0)）；无记忆（冷启动/进程重建）才用磁盘。
        return AlbumsGridScrollPolicy.resolveRestore(
            memory = AlbumsGridScrollMemory.shared,
            disk = albumConfig.gridScrollPositions["default"] ?: ScrollPosition(),
        )
    }

    override fun clearSavedScrollPosition() {
        val albumConfig = ConfigManager.readAlbumConfig()
        // 冷启动清盘：先作废会话记忆（否则上一会话的位置会让冷启动"接着旧位置"），
        // 再按「本来无记录就绝不写盘」的守卫决定是否落盘——无配置启动写盘会造出
        // "默认＋新 mtime" 的 album.json 并覆盖云端配置（真机实测缺陷）。
        val hadEntry = albumConfig.gridScrollPositions.remove("default") != null
        if (!AlbumsGridScrollPolicy.prepareClear(AlbumsGridScrollMemory.shared, hadEntry)) return
        ConfigManager.writeAlbumConfig(albumConfig)
    }

    override fun clearScrollPositionOnAppRestart() {
        clearSavedScrollPosition()
    }

    override fun updateScrollPosition(isNearTop: Boolean) {
        uiStateManagerProvider().updateScrollPosition(isNearTop)
    }

    // ── 移动/待操作标记 ─────────────────────────────────────────────

    override fun addMovedImageName(name: String) {
        onMovedImageNamesChanged(movedImageNamesProvider() + name)
    }

    override fun clearMovedImages() {
        onMovedImageNamesChanged(emptySet())
    }

    /** 删除/移动后立刻从当前视图剔除图片，不等整库刷新；被 DeleteOperations 回调引用，故为 internal */
    internal fun removeImagesFromView(imageIds: Set<String>) {
        scope.launch(Dispatchers.Main) {
            onImagesChanged(imagesProvider().filter { it.id !in imageIds })
            onFilteredImagesChanged(filteredImagesProvider().filter { it.id !in imageIds })
        }
    }

    /** 标记"正在执行文件操作"的图片 id，UI 据此显示进行中遮罩；被 CopyMoveOperations 回调引用 */
    internal fun addPendingOperationImageIds(ids: Set<String>) {
        onPendingOperationIdsChanged(pendingOperationIdsProvider() + ids)
    }

    internal fun removePendingOperationImageIds(ids: Set<String>) {
        onPendingOperationIdsChanged(pendingOperationIdsProvider() - ids)
    }
}
