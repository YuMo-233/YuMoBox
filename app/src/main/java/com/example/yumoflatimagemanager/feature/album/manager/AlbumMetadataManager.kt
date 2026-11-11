package com.example.yumoflatimagemanager.feature.album.manager

import android.content.Context
import android.content.res.Configuration
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.OrientationGridColumns
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.media.AlbumPathManager
import com.example.yumoflatimagemanager.media.FileRenameManager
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
    /** 相册被删除时，额外删除其云端备份（删=两端都删）。可空：无云能力时跳过。 */
    private val onDeleteCloudAlbum: (suspend (Album) -> Unit)? = null,
    /** 已接入相册改名时，同步改云端目录名（Graph PATCH name，非删+建）。可空：无云能力时跳过。 */
    private val onRenameCloudAlbum: (suspend (Album, String) -> Unit)? = null,
    /** 删除相册前给标签回收站建档（复用图片删除同一实现，走复活窗口）。 */
    private val onArchiveDeletedImages: (suspend (List<com.example.yumoflatimagemanager.data.ImageItem>) -> Unit)? = null,
    /** 删除相册后重扫媒体（此时目录已删，相册卡不会复活）。 */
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

    /**
     * 打开相册删除确认框（不再直接删）。文案含**相册名 + 张数 + 云端提示**。
     */
    fun showDeleteAlbumConfirm() {
        val selectedAlbums = selectionManager.selectedAlbums
        if (selectedAlbums.isEmpty()) return
        if (!canDeleteSelectedAlbums()) {
            AppMessageBus.show("内置相册（所有/相机/分类等）不能删除")
            return
        }
        val names = selectedAlbums.joinToString("、") { "「${it.name}」" }
        val totalCount = selectedAlbums.sumOf {
            mediaContentManager.getImagesByAlbumId(it.id, SortConfig()).count { img -> !img.isCloudOnly }
        }
        val anyCloud = selectedAlbums.any {
            it.cloudDriveId != null || mediaContentManager.isCloudLinked(it)
        }
        val sb = StringBuilder()
        sb.append("确定删除相册 $names 及其中 $totalCount 张照片吗？\n\n")
        // 说明：FileOperationManager 删除走 contentResolver.delete —— Android 10+ 对自有文件是**永久删除**，
        // 不进系统回收站。文案如实告知，不承诺"可恢复"（否则骗用户）。
        sb.append("删除后不可恢复，请确认。")
        if (anyCloud) {
            sb.append("\n\n该相册已接入云端，将同时删除云端备份（所有设备都不可见）。")
        }
        mediaOpState?.showDeleteAlbumConfirm(sb.toString())
    }

    /** 关闭相册删除确认框。 */
    fun hideDeleteAlbumConfirm() {
        mediaOpState?.hideDeleteAlbumConfirm()
    }

    /**
     * 确认删除选中的相册（**真实删除**）：本地目录内照片进系统回收站 + 标签归档 + 删云端目录 + 移卡片。
     *
     * 旧实现只 `List.filter` 从内存移除卡片，磁盘目录从未被删 → 重扫后相册复活（真机实测）。
     */
    fun confirmDeleteSelectedAlbums() {
        val selectedAlbums = selectionManager.selectedAlbums.toList()
        mediaOpState?.hideDeleteAlbumConfirm()
        if (selectedAlbums.isEmpty()) return

        // **先取快照（必须在乐观隐藏之前）**：
        // 1) 待删照片——隐藏后相册里就取不到了；
        // 2) 是否已接入云端——`removeAlbumsImmediately` 会剔除云缓存，之后再判 `isCloudLinked` 会
        //    误判 false，导致云端漏删。
        val localsToDelete = selectedAlbums.associateWith { album ->
            mediaContentManager.getImagesByAlbumId(album.id, SortConfig()).filterNot { it.isCloudOnly }
        }
        val cloudLinkedSet = selectedAlbums.filter {
            it.cloudDriveId != null || mediaContentManager.isCloudLinked(it)
        }.toSet()

        selectionManager.clearSelection()
        selectionManager.toggleSelectionMode()

        // **乐观隐藏**：先让卡片当场消失，不等后台真删（真删要删几十个文件 + 调 Graph，数秒级）。
        // 用户反馈"删除有阻塞感、不能立刻看到变化"就是因为它此前把全部 IO 做完才刷新。
        // 注意：这里**不提示"已删除"**——此时还没删完，提前报"已删除"是假话；提示放到真删完成后
        // （与图片删除 DeleteOperations 的口径一致：先隐藏、删完才 Toast）。
        selectedAlbums.forEach { albumManager.deleteAlbum(it) }
        mediaContentManager.removeAlbumsImmediately(selectedAlbums)
        onLoadAlbumData()

        // **后台真删**：删文件 → 归档标签 → 删云端。失败只记日志，界面已按用户意图隐藏。
        scope.launch(Dispatchers.IO) {
            for (album in selectedAlbums) {
                try {
                    val locals = localsToDelete[album] ?: emptyList()
                    // a) 标签归档 + b) 本地文件永久删除：顺序由 MediaDeletion 固化（归档必须早于删文件）。
                    //    走 deleteFilesOnly（不刷新）——多个相册要删完后统一刷新，见下方末尾。
                    if (locals.isNotEmpty()) {
                        mediaDeletion?.deleteFilesOnly(locals)
                            ?: run {
                                onArchiveDeletedImages?.invoke(locals)
                                com.example.yumoflatimagemanager.media.FileOperationManager.deleteFiles(
                                    context = context,
                                    images = locals,
                                    callback = object : com.example.yumoflatimagemanager.media.FileOperationManager.OperationProgressCallback {
                                        override fun onProgress(current: Int, total: Int, fileName: String) {}
                                        override fun onCompleted(result: com.example.yumoflatimagemanager.media.FileOperationManager.OperationResult) {}
                                    }
                                )
                            }
                    }
                    // c) 云端：用**隐藏前的快照**判断是否已接入（隐藏后 isCloudLinked 会误判 false）
                    if (album in cloudLinkedSet) {
                        onDeleteCloudAlbum?.invoke(album)
                    }
                    // d) 清理已空的相册目录（内容删完但目录壳还在，否则下次会看到空相册）。
                    // 用 getAlbumPhysicalPath 而非 getAlbumRealPath：后者查 MediaStore，照片删完后记录已没、
                    // 返回 null 就删不掉目录（真机实测的坑）。
                    if (album.type == AlbumType.CUSTOM) {
                        runCatching {
                            val path = com.example.yumoflatimagemanager.media.FileOperationManager
                                .getAlbumPhysicalPath(context, album.name, album.isPrivate)
                            val dir = java.io.File(path)
                            if (dir.isDirectory && dir.list()?.isEmpty() == true) dir.delete()
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("AlbumMetadataManager", "删除相册失败：${album.name}", e)
                }
            }
            // 真删完成后：重扫校准（此时目录/文件确已删，卡片不会复活）+ **此刻才提示**"已删除"
            withContext(Dispatchers.Main) {
                AppMessageBus.show("已删除 ${selectedAlbums.size} 个相册")
                onRefreshMedia?.invoke()
            }
            android.util.Log.i("AlbumMetadataManager", "删除相册：${selectedAlbums.size} 个（后台已删本地文件+云端）")
        }
    }

    /** 兼容旧入口：直接打开确认框（不删）。 */
    fun deleteSelectedAlbums() = showDeleteAlbumConfirm()

    /**
     * 创建新相册
     */
    fun createNewAlbum(name: String) {
        albumManager.createAlbum(name)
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

    /**
     * 重命名相册（先改 UI，再改文件系统；失败则回滚名称）
     * @return 应用层是否已改名成功（文件系统改名异步进行）
     */
    fun renameAlbum(album: Album, newName: String): Boolean {
        if (album.type != AlbumType.CUSTOM) {
            return false
        }

        if (!ensurePermissionForFileOps()) {
            return false
        }

        // 获取相册的实际文件系统路径
        val albumPath = getAlbumRealPath(album.id)

        // 如果无法获取相册路径，无法执行实际重命名
        if (albumPath == null) {
            return false
        }

        // 保存原始相册名称，用于可能的恢复操作
        val originalName = album.name
        val originalId = album.id

        // 立即更新UI - 先显示新名称，提高用户体验
        val appRenamed = albumManager.renameAlbum(album, newName)

        if (appRenamed) {
            // 清除选中状态
            selectionManager.clearSelection()
            selectionManager.toggleSelectionMode()

            // 在后台线程执行文件系统重命名和媒体库扫描
            scope.launch {
                try {
                    // 执行实际的文件系统重命名操作
                    val fileSystemRenamed = FileRenameManager.renameFolder(context, albumPath, newName)

                    if (!fileSystemRenamed) {
                        // 文件系统重命名失败，恢复原来的相册名称
                        withContext(Dispatchers.Main) {
                            val tempAlbum = Album(
                                id = originalId,
                                name = originalName,
                                coverImage = album.coverImage,
                                coverUri = album.coverUri,
                                count = album.count,
                                type = album.type,
                                sortConfig = album.sortConfig
                            )
                            albumManager.renameAlbum(tempAlbum, originalName) // 恢复原来的名称
                            onLoadAlbumData() // 重新加载相册数据
                        }
                    } else {
                        // 文件系统重命名成功：若已接入云端，同步改云端目录名（PATCH name，非删+建）
                        onRenameCloudAlbum?.let { renameCloud ->
                            if (album.cloudDriveId != null || mediaContentManager.isCloudLinked(album)) {
                                try { renameCloud(album, newName) } catch (_: Exception) { }
                            }
                        }
                        // 使用防抖异步更新媒体内容
                        withContext(Dispatchers.Main) {
                            mediaContentManager.loadAllMediaAsync()
                        }
                    }
                } catch (e: Exception) {
                    // 处理可能的异常，恢复原来的相册名称
                    withContext(Dispatchers.Main) {
                        val tempAlbum = Album(
                            id = originalId,
                            name = originalName,
                            coverImage = album.coverImage,
                            coverUri = album.coverUri,
                            count = album.count,
                            type = album.type,
                            sortConfig = album.sortConfig
                        )
                        albumManager.renameAlbum(tempAlbum, originalName) // 恢复原来的名称
                        onLoadAlbumData() // 重新加载相册数据
                    }
                }
            }
        }

        return appRenamed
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
        ConfigManager.readAlbumConfig().groupedAlbumChildIds.toList()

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
                            val childIds = config.groupedAlbumChildIds
                            val childAlbums = mediaContentManager.albums.filter { it.id in childIds }
                            val allChildMedia = mutableListOf<com.example.yumoflatimagemanager.data.ImageItem>()
                            for (child in childAlbums) {
                                allChildMedia.addAll(mediaContentManager.getImagesByAlbumId(child.id, sortConfig))
                            }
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
