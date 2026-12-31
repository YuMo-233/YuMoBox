package com.example.yumoflatimagemanager.feature.album.manager

import android.content.Context
import android.content.res.Configuration
import android.util.Log
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.OrientationGridColumns
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.media.AlbumPathManager
import android.os.Environment
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.media.FileOperationManager
import com.example.yumoflatimagemanager.media.LocalAlbumKey
import com.example.yumoflatimagemanager.media.isAlbumLeaf
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.sync.media.CloudMemberScope
import com.example.yumoflatimagemanager.sync.media.CloudRemovalLedger
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import java.io.File
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.media.MediaCoverHelper
import com.example.yumoflatimagemanager.ui.AlbumManager
import com.example.yumoflatimagemanager.ui.SelectionManager
import com.example.yumoflatimagemanager.ui.UiStateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 相册元数据与配置（自 MainViewModel 抽出，见 ADR 0022 ⑤3a）。
 *
 * 范围：相册的新建/删除/重命名（含文件系统改名与失败回滚）、路径工具、排序配置、
 * 封面重算、分类相册子项、网格列数。**不含**图片移动/删除等破坏性批量操作（⑤3b）。
 *
 * 状态（mainAlbums/customAlbums/tagCoverUris/gridColumnCount）仍由 ViewModel 持有，
 * 本类通过读写回调操作它们。
 */
class AlbumMetadataManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mediaContentManager: MediaContentManager,
    private val albumManager: AlbumManager,
    private val selectionManager: SelectionManager,
    private val uiStateManager: UiStateManager,
    private val ensurePermissionForFileOps: () -> Boolean,
    private val orientationProvider: () -> Int,
    private val onLoadAlbumData: () -> Unit,
    private val onLoadAlbumImages: (Album) -> Unit,
    private val onInvalidateFilterCache: () -> Unit,
    private val onGetFirstMediaUriForTag: suspend (Long, SortConfig) -> android.net.Uri?,
    private val mainAlbumsProvider: () -> List<Album>,
    private val onMainAlbumsChanged: (List<Album>) -> Unit,
    private val customAlbumsProvider: () -> List<Album>,
    private val onCustomAlbumsChanged: (List<Album>) -> Unit,
    private val tagCoverUrisProvider: () -> Map<Long, android.net.Uri?>,
    private val onTagCoverUrisChanged: (Map<Long, android.net.Uri?>) -> Unit,
    private val onGridColumnCountChanged: (Int) -> Unit,
    private val onAlbumsGridColumnCountChanged: (Int) -> Unit,
    /** 传递确认时的成员及版本，不允许回调按名查目录。 */
    private val onDeleteCloudAlbum: (suspend (CloudMemberScope) -> Boolean)? = null,
    /** 已接入相册改名时同步改云端目录名；返回是否成功（用于"先云端后本地"的顺序控制）。 */
    private val onRenameCloudAlbum: (suspend (Album, String) -> Boolean)? = null,
    /** 删除相册前给标签回收站建档（复用图片删除同一实现，走复活窗口）。 */
    private val onArchiveDeletedImages: (suspend (List<com.example.yumoflatimagemanager.data.ImageItem>) -> Unit)? = null,
    /** 删除后按剩余本层媒体刷新，保留子相册及其他文件。 */
    private val onRefreshMedia: (() -> Unit)? = null,
    /** 相册删除确认框状态（与图片删除分开）。 */
    private val mediaOpState: com.example.yumoflatimagemanager.ui.MediaOperationStateManager? = null,
    /** 删除顺序不变量（归档 → 删文件），供删相册复用。可空：未装配时退回原有分写逻辑。 */
    private val mediaDeletion: com.example.yumoflatimagemanager.feature.mediaops.manager.MediaDeletion? = null
) {

    // ==================== 相册增删改 ====================

    /**
     * 选中相册是否**全部**可删。**仅自定义相册 + 云相册可删**：
     * 主相册（所有/视频/相机/截图/录屏）每次媒体重扫无条件重建，删了必复活；分类相册（GROUPED）
     * 是虚拟聚合、磁盘上无目录，删无可删。两者删除按钮置灰。
     */
    fun canDeleteSelectedAlbums(): Boolean = canDeleteAlbums(selectionManager.selectedAlbums)

    private data class PendingAlbum(
        val album: Album, val images: List<ImageItem>,
        val files: Map<String, FileOperationManager.DeleteSnapshot>, val cloud: CloudMemberScope?
    )

    private var confirmation: List<PendingAlbum> = emptyList()
    private var request = 0

    /** 在展示确认框前封存成员，点击确认后不能再次扩展范围。 */
    fun showDeleteAlbumConfirm() {
        val albums = selectionManager.selectedAlbums.toList()
        if (!canDeleteAlbums(albums)) {
            AppMessageBus.show("仅可删除自定义相册和云相册")
            return
        }
        val seq = ++request
        confirmation = emptyList()
        val locals = albums.associateWith { album ->
            mediaContentManager.getImagesByAlbumId(album.id, SortConfig()).filter {
                !it.isCloudOnly && it.albumId == album.id
            }
        }
        val linked = albums.filter { it.cloudDriveId != null || mediaContentManager.isCloudLinked(it) }.toSet()
        AppMessageBus.showIndeterminate("正在核对相册成员…")
        scope.launch(Dispatchers.IO) {
            val pending = runCatching {
                val bindings = CloudAlbumBindings.snapshots()
                albums.map { album ->
                    val cloud = CloudMemberScope.capture(album.id, album.cloudDriveId, bindings)
                    check(cloud != null || (album !in linked && CloudAlbumBindings.find(album.id) == null &&
                        LocalAlbumKey.directory(album.id) != null))
                    val images = locals.getValue(album)
                    val files = images.associate { image ->
                        val file = checkNotNull(FileOperationManager.snapshotForDeletion(context, image))
                        check(file.version.key != null && CloudMemberScope.mediaName(file.file.name))
                        image.id to file
                    }
                    check(files.size == images.size)
                    PendingAlbum(album, images, files, cloud)
                }
            }.getOrNull()
            withContext(Dispatchers.Main) {
                if (request != seq) return@withContext
                if (pending == null || selectionManager.selectedAlbums.map { it.id } != albums.map { it.id }) {
                    AppMessageBus.show("相册成员或归属有变化，请刷新后重试")
                    return@withContext
                }
                confirmation = pending
                val names = albums.joinToString("、") { listOfNotNull("「${it.name}」", it.locationLabel).joinToString(" · ") }
                val localCount = pending.sumOf { it.images.size }
                val remoteCount = pending.sumOf { it.cloud?.members?.size ?: 0 }
                AppMessageBus.dismiss()
                mediaOpState?.showDeleteAlbumConfirm(
                    "确定删除相册 $names 吗？本机 $localCount 项，云端 $remoteCount 项。" +
                        "只删除本层已确认的照片和视频，保留子相册和其他文件。删除后不可恢复。"
                )
            }
        }
    }

    fun hideDeleteAlbumConfirm() {
        request++
        confirmation = emptyList()
        mediaOpState?.hideDeleteAlbumConfirm()
    }

    fun confirmDeleteSelectedAlbums() {
        val pending = confirmation
        hideDeleteAlbumConfirm()
        if (pending.isEmpty() || pending.map { it.album.id } != selectionManager.selectedAlbums.map { it.id }) {
            AppMessageBus.show("删除范围已变化，请重新确认")
            return
        }
        selectionManager.exitSelectionMode()
        AppMessageBus.showIndeterminate("正在删除已确认的相册成员…")
        scope.launch(Dispatchers.IO) {
            val finished = mutableListOf<Album>()
            var localPending = 0
            var cloudPending = 0
            for (entry in pending) {
                val cloud = entry.cloud
                val ready = runCatching {
                    if (cloud == null) CloudAlbumBindings.find(entry.album.id) == null
                    else cloud.markDeleting(entry.files.values.map {
                        check(com.example.yumoflatimagemanager.media.LocalFileVersion.read(it.file) == it.version)
                        checkNotNull(CloudRemovalLedger.fileIdentity(it.file))
                    }.toSet())
                }.getOrDefault(false)
                val localDone = ready && runCatching { removeLocal(entry) }.getOrDefault(false)
                val cloudDone = cloud == null || (ready && runCatching {
                    onDeleteCloudAlbum?.invoke(cloud) == true
                }.getOrDefault(false))
                if (!localDone) localPending++
                if (!cloudDone) cloudPending++
                if (localDone && cloudDone) finished.add(entry.album)
            }
            withContext(Dispatchers.Main) {
                finished.forEach { albumManager.deleteAlbum(it) }
                onRefreshMedia?.invoke()
                onLoadAlbumData()
                AppMessageBus.show(if (localPending == 0 && cloudPending == 0) "已删除 ${finished.size} 个相册的已确认成员"
                    else "本机 $localPending 个相册、云端 $cloudPending 个相册未完成，请刷新后重试")
            }
        }
    }

    private suspend fun removeLocal(entry: PendingAlbum): Boolean {
        if (entry.images.isEmpty()) return true
        mediaDeletion?.let { return it.deleteFilesOnly(context, entry.images, entry.files).success }
        onArchiveDeletedImages?.invoke(entry.images)
        return com.example.yumoflatimagemanager.feature.mediaops.manager.MediaDeletion
            .deleteConfirmed(context, entry.images, entry.files).success
    }

    /** 兼容旧入口：直接打开确认框（不删）。 */
    fun deleteSelectedAlbums() = showDeleteAlbumConfirm()

    /**
     * 创建新相册
     */
    fun createNewAlbum(name: String) {
        if (!isAlbumLeaf(name) || name != name.trim()) {
            AppMessageBus.show("请输入有效的相册名称")
            return
        }
        if (!ensurePermissionForFileOps()) return
        val pictures = StoragePathCompat.getPublicDirectory(context, Environment.DIRECTORY_PICTURES)
        val dir = File(pictures, name)
        val created = runCatching {
            check(pictures.isDirectory || pictures.mkdirs())
            val id = LocalAlbumKey.idFor(dir)
            check(!SecureModeManager.needsLocationReview(id))
            check(!SecureModeManager.isAlbumPrivate(context, id) && !SecureModeManager.isTransitioning(id))
            check(dir.mkdir())
            SecureModeManager.markManaged(context, dir)
        }.isSuccess
        if (!created) {
            AppMessageBus.show("目标目录已存在或无法创建，请换个名称后重试")
            return
        }
        albumManager.createAlbum(name, dir)
        uiStateManager.hideCreateAlbumDialog()
    }

    /**
     * 检查是否可以重命名选中的相册
     * 条件：只选中了一个相册，且不是主要相册
     */
    fun canRenameSelectedAlbum(): Boolean {
        val selectedAlbums = selectionManager.selectedAlbums
        return selectedAlbums.size == 1 && selectedAlbums[0].type == AlbumType.CUSTOM
    }

    /**
     * 获取选中的自定义相册（如果有且只有一个）
     */
    fun getSingleSelectedCustomAlbum(): Album? {
        val selectedAlbums = selectionManager.selectedAlbums
        if (selectedAlbums.size == 1 && selectedAlbums[0].type == AlbumType.CUSTOM) {
            return selectedAlbums[0]
        }
        return null
    }

    /**
     * 检查是否可以编辑选中的相册（选中单个分类相册）
     */
    fun canEditSelectedAlbum(): Boolean {
        val selectedAlbums = selectionManager.selectedAlbums
        return selectedAlbums.size == 1 && selectedAlbums[0].type == AlbumType.GROUPED
    }

    // ==================== 路径工具 ====================

    fun getAlbumRealPath(albumId: String): String? =
        AlbumPathManager.getAlbumRealPath(context, albumId)

    fun isValidAlbumPath(path: String?): Boolean =
        AlbumPathManager.isValidAlbumPath(path)

    fun formatAlbumPath(path: String?): String? =
        AlbumPathManager.formatAlbumPath(path)

    fun getAlbumDisplayNameFromPath(path: String?): String =
        AlbumPathManager.getAlbumDisplayNameFromPath(path)

    /** 改显示名时保留本机目录、子相册路径和原有绑定。 */
    fun renameAlbum(album: Album, newName: String): Boolean {
        if (album.type !in setOf(AlbumType.CUSTOM, AlbumType.CLOUD) || !isAlbumLeaf(newName)) return false
        val linked = album.cloudDriveId != null || mediaContentManager.isCloudLinked(album)
        if (!linked && LocalAlbumKey.directory(album.id) == null) return false
        AppMessageBus.showIndeterminate("正在更新相册名称…")
        scope.launch {
            val ok = runCatching {
                if (linked) onRenameCloudAlbum?.invoke(album, newName) == true
                else {
                    LocalAlbumKey.setDisplayName(context, album.id, newName)
                    mediaContentManager.rescanAlbums()
                    true
                }
            }.getOrDefault(false)
            if (ok) {
                albumManager.renameAlbum(album, newName)
                selectionManager.exitSelectionMode()
            }
            AppMessageBus.show(if (ok) "已更新相册名称" else "相册改名失败，请稍后重试")
            onLoadAlbumData()
        }
        return true
    }

    // ==================== 分类相册 ====================

    /**
     * 保存分类相册的子相册ID列表
     */
    fun saveGroupedAlbumChildIds(ids: List<String>) {
        val config = ConfigManager.readAlbumConfig()
        config.groupedAlbumChildIds.clear()
        config.groupedAlbumChildIds.addAll(ids)
        ConfigManager.writeAlbumConfig(config)
        onLoadAlbumData()
        AppMessageBus.show("分类相册已保存")
    }

    /**
     * 读取分类相册的子相册ID列表
     */
    fun getGroupedAlbumChildIds(): List<String> =
        mediaContentManager.resolveAlbumIds(ConfigManager.readAlbumConfig().groupedAlbumChildIds)

    // ==================== 排序配置与封面 ====================

    /**
     * 更新相册排序配置
     */
    fun updateAlbumSortConfig(album: Album, sortConfig: SortConfig) {
        // 更新相册的排序配置
        val updatedAlbum = albumManager.updateAlbumSortConfig(album, sortConfig)

        // 从配置文件读取当前相册配置
        val albumConfig = ConfigManager.readAlbumConfig()
        // 更新相册排序配置
        albumConfig.sortConfigs[album.id] = sortConfig
        // 保存回配置文件
        ConfigManager.writeAlbumConfig(albumConfig)

        // 清除过滤缓存，确保排序变更后重新计算
        onInvalidateFilterCache()

        // 重新加载相册图片
        onLoadAlbumImages(updatedAlbum)

        // 排序变更后，重新计算相册封面并更新主界面
        recomputeAlbumCover(album, sortConfig)
    }

    /**
     * 排序变更时重新计算相册封面并更新主界面
     */
    fun recomputeAlbumCover(album: Album, sortConfig: SortConfig) {
        scope.launch {
            val newCoverUri = withContext(Dispatchers.IO) {
                try {
                    when {
                        album.id.startsWith("tag_") -> {
                            val tagId = album.id.removePrefix("tag_").toLongOrNull()
                            if (tagId != null) onGetFirstMediaUriForTag(tagId, sortConfig) else null
                        }
                        album.type == AlbumType.GROUPED -> {
                            val config = ConfigManager.readAlbumConfig()
                            val allChildMedia = mediaContentManager.getImagesByAlbumIds(config.groupedAlbumChildIds, sortConfig)
                            MediaCoverHelper.getBestCoverFromMediaList(
                                context, allChildMedia, sortConfig
                            ).first
                        }
                        else -> {
                            val images = mediaContentManager.getImagesByAlbumId(album.id, sortConfig)
                            MediaCoverHelper.getBestCoverFromMediaList(
                                context, images, sortConfig
                            ).first
                        }
                    }
                } catch (e: Exception) {
                    null
                }
            }

            if (newCoverUri != null) {
                if (album.id.startsWith("tag_")) {
                    val tagId = album.id.removePrefix("tag_").toLongOrNull()
                    if (tagId != null) {
                        onTagCoverUrisChanged(tagCoverUrisProvider() + (tagId to newCoverUri))
                        val cfg = ConfigManager.readAlbumConfig()
                        cfg.tagCoverUris[album.id] = newCoverUri.toString()
                        ConfigManager.writeAlbumConfig(cfg)
                    }
                } else {
                    when (album.type) {
                        AlbumType.MAIN, AlbumType.GROUPED -> {
                            onMainAlbumsChanged(
                                mainAlbumsProvider().map {
                                    if (it.id == album.id) it.copy(coverUri = newCoverUri) else it
                                }
                            )
                        }
                        else -> {
                            onCustomAlbumsChanged(
                                customAlbumsProvider().map {
                                    if (it.id == album.id) it.copy(coverUri = newCoverUri) else it
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * 更新虚拟相册（标签相册）的排序封面缓存
     * 供 TagVirtualAlbumScreen 排序变更时调用
     */
    fun updateVirtualAlbumCover(tagId: Long, sortConfig: SortConfig) {
        scope.launch {
            val newCoverUri = withContext(Dispatchers.IO) {
                try {
                    onGetFirstMediaUriForTag(tagId, sortConfig)
                } catch (e: Exception) { null }
            }
            if (newCoverUri != null) {
                onTagCoverUrisChanged(tagCoverUrisProvider() + (tagId to newCoverUri))
                val albumConfig = ConfigManager.readAlbumConfig()
                albumConfig.tagCoverUris["tag_$tagId"] = newCoverUri.toString()
                ConfigManager.writeAlbumConfig(albumConfig)
            }
        }
    }

    /**
     * 设置相册列表的排序配置
     */
    fun setAlbumsSortConfig(sortConfig: SortConfig) {
        val albumConfig = ConfigManager.readAlbumConfig()
        albumConfig.albumsSortConfig = sortConfig
        ConfigManager.writeAlbumConfig(albumConfig)

        onLoadAlbumData()
    }

    /**
     * 更新主要相册排序配置
     */
    fun updateMainAlbumsSortConfig(sortConfig: SortConfig) {
        val albumConfig = ConfigManager.readAlbumConfig()
        albumConfig.mainAlbumsSortConfig = sortConfig
        ConfigManager.writeAlbumConfig(albumConfig)

        onLoadAlbumData()
    }

    /**
     * 更新我的相册排序配置
     */
    fun updateAlbumsSortConfig(sortConfig: SortConfig) {
        setAlbumsSortConfig(sortConfig)
    }

    // ==================== 网格列数 ====================

    /**
     * 更新相册网格列数配置
     */
    fun updateAlbumGridColumns(album: Album, columns: Int) {
        // 确保列数在有效范围内
        val validColumns = columns.coerceIn(2, 8)

        // 更新当前网格列数
        onGridColumnCountChanged(validColumns)

        val albumConfig = ConfigManager.readAlbumConfig()
        val currentGridColumns = albumConfig.gridColumns[album.id] ?: OrientationGridColumns()

        // 根据当前屏幕方向更新对应的列数
        when (orientationProvider()) {
            Configuration.ORIENTATION_LANDSCAPE -> currentGridColumns.landscape = validColumns
            else -> currentGridColumns.portrait = validColumns
        }

        albumConfig.gridColumns[album.id] = currentGridColumns
        ConfigManager.writeAlbumConfig(albumConfig)

        // 强制重新加载相册图片，以适应新的网格列数
        onLoadAlbumImages(album)
    }

    /**
     * 更新主页面相册列表网格列数配置
     */
    fun updateAlbumsGridColumns(columns: Int) {
        // 确保列数在有效范围内
        val validColumns = columns.coerceIn(2, 8)

        // 更新当前主页面网格列数
        onAlbumsGridColumnCountChanged(validColumns)

        val albumConfig = ConfigManager.readAlbumConfig()

        // 根据当前屏幕方向更新对应的列数
        when (orientationProvider()) {
            Configuration.ORIENTATION_LANDSCAPE -> albumConfig.albumsGridColumns.landscape = validColumns
            else -> albumConfig.albumsGridColumns.portrait = validColumns
        }

        ConfigManager.writeAlbumConfig(albumConfig)
    }

    companion object {
        /**
         * 纯函数：一组相册是否**全部**可删（仅自定义 + 云相册；空集不可删）。
         * 抽出来便于单测——完整 Manager 依赖过多。
         */
        fun canDeleteAlbums(albums: List<Album>): Boolean =
            albums.isNotEmpty() && albums.all {
                it.type == AlbumType.CUSTOM || it.type == AlbumType.CLOUD
            }
    }
}
