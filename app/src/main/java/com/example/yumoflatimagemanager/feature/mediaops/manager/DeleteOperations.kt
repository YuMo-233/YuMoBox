package com.example.yumoflatimagemanager.feature.mediaops.manager

import android.content.Context
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.media.FileOperationManager
import com.example.yumoflatimagemanager.ui.MediaOperationStateManager
import com.example.yumoflatimagemanager.ui.SelectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * 删除选中图片。
 *
 * 承载：删除确认对话框的开合与文案、删除执行（回收站/删除 API 由 FileOperationManager 负责）、
 * 删除前的标签回收站建档（委托 [onArchiveDeletedImages]）、删除后 UI 即时撤销与刷新。
 *
 * 与 CopyMoveOperations 同域（媒体文件操作），见 ADR 0022 ⑤3b。
 */
class DeleteOperations(
    private val context: Context,
    private val scope: CoroutineScope,
    private val selectionManager: SelectionManager,
    private val mediaOpState: MediaOperationStateManager,
    private val imagesProvider: () -> List<ImageItem>,
    private val onImagesChanged: (List<ImageItem>) -> Unit,
    private val onArchiveDeletedImages: suspend (List<ImageItem>) -> Unit,
    private val onTriggerFilterUpdate: () -> Unit,
    private val onRefreshMedia: () -> Unit,
    private val onUpdateAllTagStatistics: () -> Unit,
    /** 删除顺序不变量（归档 → 删文件 → 刷新），由 MainComponents 装配。 */
    private val mediaDeletion: MediaDeletion,
    /**
     * 删除图片时**同时删除云端对应文件**（"删除=两端都删"，审查 P0-4）。
     * 传空实现即可退化为"只删本地"。在延迟真删提交后调用（撤销窗口内不动云端）。
     */
    private val onDeleteCloudCounterparts: suspend (List<ImageItem>) -> Unit = {}
) {
    /**
     * 删除分流（纯逻辑，审查 P0-4）：纯云图 → 只删云端（立即）；本地图 → 本地删 + 云端删。
     * 抽成伴生纯函数，便于单测锁定"两端都删"的分流口径。
     */
    internal companion object {
        fun splitForDelete(images: List<ImageItem>): Pair<List<ImageItem>, List<ImageItem>> =
            images.filter { it.isCloudOnly } to images.filterNot { it.isCloudOnly }
    }

    // ===== 延迟真删（undo-delete 议题）=====
    // 状态机抽到 PendingDeleteManager（纯 JVM 可测，见 PendingDeleteManagerTest）。
    private val pendingDelete = PendingDeleteManager(scope = scope, windowMillis = 5_000L)

    /** 待删数量（供 Snackbar 文案） */
    val pendingDeleteCount: Int get() = pendingDelete.pendingCount
    /** 是否有可撤销的删除 */
    val canUndoPhotoDelete: Boolean get() = pendingDelete.canUndo

    /** 撤销上一次照片删除：取消定时任务并把图片放回列表。 */
    fun undoDelete(): Boolean {
        val restored = pendingDelete.undo() ?: return false
        if (restored.isNotEmpty()) {
            val merged = (imagesProvider() + restored).distinctBy { it.uri }
            onImagesChanged(merged)
            onTriggerFilterUpdate()
            onRefreshMedia()
        }
        return true
    }

    /** 显示删除确认对话框 */
    fun showDeleteConfirmDialog() {
        mediaOpState.showDeleteConfirm(selectionManager.selectedImages.size)
    }

    /** 隐藏删除确认对话框 */
    fun hideDeleteConfirmDialog() {
        mediaOpState.hideDeleteConfirm()
    }

    /** 删除选中的图片（旧方法，保留兼容性：仅打开确认对话框） */
    fun deleteSelectedImages() {
        showDeleteConfirmDialog()
    }

    /** 确认删除选中的图片 */
    fun confirmDeleteSelectedImages() {
        val selectedImages = selectionManager.selectedImages
        if (selectedImages.isEmpty()) {
            hideDeleteConfirmDialog()
            return
        }

        hideDeleteConfirmDialog()

        // 删除 = 两端都删（审查 P0-4）。纯云图本机无文件，直接走云端删除，不参与本地删文件；
        // 本地图（含已下载云图）先删本地，**云端对应文件在延迟真删提交后再删**（撤销窗口内不动云端）。
        val (cloudOnly, local) = splitForDelete(selectedImages)
        if (cloudOnly.isNotEmpty()) {
            // 纯云图：立即删云端（无本地文件、无归档意义）
            scope.launch(Dispatchers.IO) {
                runCatching { onDeleteCloudCounterparts(cloudOnly) }
            }
        }
        // 立即退出多选模式并隐藏要删除的图片
        val imagesToDelete = local

        if (imagesToDelete.isEmpty()) {
            // 全是纯云图：已提交云端删除，直接退出选择并提示
            selectionManager.clearSelection()
            selectionManager.toggleSelectionMode()
            onRefreshMedia()
            scope.launch(Dispatchers.Main) {
                AppMessageBus.show("已删除 ${cloudOnly.size} 张云图（含云端）")
            }
            return
        }

        // 先缓存已删除图片的信息（缩略图 + 哈希 + 标签关联）— 必须在文件删除前完成。
        // 注意：此处与真删窗口（5 秒可撤销）不同步——即便撤销，标签关联已归档（复活窗口会兜住）。
        // 真删走 deleteFilesArchived（已归档），避免重复归档。
        runBlocking(Dispatchers.IO) {
            onArchiveDeletedImages(imagesToDelete)
        }

        // 清理 Coil 缓存，避免删除后显示错误的缓存图片
        scope.launch(Dispatchers.Main) {
            try {
                val imageLoader = coil.ImageLoader(context)
                imagesToDelete.forEach { image ->
                    // 清理内存缓存
                    imageLoader.memoryCache?.remove(coil.memory.MemoryCache.Key(image.uri.toString()))
                    // 清理磁盘缓存（通过多种可能的缓存键）
                    val sizes = listOf(150, 160, 180, 200, 250, 300, 400)
                    sizes.forEach { size ->
                        imageLoader.memoryCache?.remove(coil.memory.MemoryCache.Key("${image.uri}_${size}"))
                        imageLoader.diskCache?.remove("${image.uri}_${size}")
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        selectionManager.clearSelection() // 清除选中状态
        selectionManager.toggleSelectionMode() // 退出选择模式

        // 从当前图片列表中移除要删除的图片，实现立即隐藏效果
        val currentImages = imagesProvider().toMutableList()
        currentImages.removeAll { image ->
            imagesToDelete.any { toDelete -> toDelete.uri == image.uri }
        }
        onImagesChanged(currentImages)

        // 触发过滤更新，确保删除后的图片列表正确应用标签过滤
        onTriggerFilterUpdate()

        // ===== 延迟真删：交给状态机（窗口内可撤销，连删也不会泄漏）=====
        pendingDelete.schedule(imagesToDelete) { batch ->
            scope.launch(Dispatchers.IO) {
                try {
                    // 归档已在乐观隐藏时完成，这里只删文件；删除顺序仍由 MediaDeletion 兜底（归档幂等）。
                    val result = mediaDeletion.deleteFilesArchived(batch)
                    // 真删提交后（撤销窗口已过）**同步删云端对应文件**：删除=两端都删（审查 P0-4）。
                    // 撤销时不会走到这里 → 云端不受影响。
                    if (batch.any { !it.isCloudOnly }) {
                        runCatching { onDeleteCloudCounterparts(batch.filterNot { it.isCloudOnly }) }
                            .onFailure { /* 云端删除失败不影响本地删除结果 */ }
                    }
                    onRefreshMedia()
                    if (result.success) {
                        onUpdateAllTagStatistics()
                        scope.launch(Dispatchers.Main) {
                            AppMessageBus.show("已删除${batch.size}张图片")
                        }
                    } else {
                        scope.launch(Dispatchers.Main) {
                            AppMessageBus.show("删除操作失败: ${result.message}")
                        }
                    }
                } catch (e: Exception) {
                    onRefreshMedia()
                    scope.launch(Dispatchers.Main) {
                        AppMessageBus.show("删除操作失败: ${e.message}")
                    }
                }
            }
        }

    }
}
