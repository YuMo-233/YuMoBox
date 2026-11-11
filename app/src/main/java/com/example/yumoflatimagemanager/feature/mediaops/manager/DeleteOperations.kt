package com.example.yumoflatimagemanager.feature.mediaops.manager

import android.content.Context
import android.widget.Toast
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.media.FileOperationManager
import com.example.yumoflatimagemanager.ui.MediaOperationStateManager
import com.example.yumoflatimagemanager.ui.SelectionManager
import com.example.yumoflatimagemanager.utils.CloudGuard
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
    private val onUpdateAllTagStatistics: () -> Unit
) {

    // ===== 延迟真删（undo-delete 议题）=====
    // 用户点删除 → 立刻从列表隐藏并弹「撤销」，窗口期（5s）内不落盘；
    // 窗口结束才真正 deleteFiles。撤销则把图片放回列表、取消 Job。
    /** 撤销窗口时长：与标签删除的 5s 保持一致 */
    private val undoWindowMillis = 5_000L
    /** 待真删的图片（窗口期内可撤销） */
    private var pendingDeleteImages: List<ImageItem> = emptyList()
    /** 窗口定时任务：到点执行真删 */
    private var pendingDeleteJob: kotlinx.coroutines.Job? = null
    /** 最近一次待删的照片名（供 Snackbar 文案） */
    var pendingDeleteCount: Int = 0
        private set
    /** 是否有可撤销的删除 */
    var canUndoPhotoDelete: Boolean = false
        private set

    /** 撤销上一次照片删除：取消定时任务并把图片放回列表。 */
    fun undoDelete(): Boolean {
        val job = pendingDeleteJob ?: return false
        job.cancel()
        pendingDeleteJob = null
        val restored = pendingDeleteImages
        pendingDeleteImages = emptyList()
        canUndoPhotoDelete = false
        pendingDeleteCount = 0
        if (restored.isNotEmpty()) {
            // 放回列表（保持原有顺序：直接与当前列表合并后按 data 里顺序由刷新保证）
            // 把恢复项加回，按 uri 去重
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

        // 云图无本地文件：删除本地会静默失败，且这里的架构是"删本地文件"。
        // 云图的"删除"要连云端一起删（走 Graph），属 P2；P0 先剔除并提示。
        val localOnly = CloudGuard.localOnly(context, selectedImages, "删除")
        if (localOnly.isEmpty()) return

        // 立即退出多选模式并隐藏要删除的图片
        val imagesToDelete = localOnly.toList()

        // 先缓存已删除图片的信息（缩略图 + 哈希 + 标签关联）— 必须在文件删除前完成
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

        // ===== 延迟真删：先挂起 5s，窗口内可撤销 =====
        // 若上一批删还在窗口内，先把它立即落盘（否则会被覆盖 → 永远不真删 = 泄漏）
        val previousPending = pendingDeleteImages
        if (previousPending.isNotEmpty()) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    FileOperationManager.deleteFiles(
                        context = context,
                        images = previousPending,
                        callback = object : FileOperationManager.OperationProgressCallback {
                            override fun onProgress(current: Int, total: Int, fileName: String) {}
                            override fun onCompleted(result: FileOperationManager.OperationResult) {}
                        }
                    )
                }
            }
        }
        pendingDeleteJob?.cancel()
        pendingDeleteImages = imagesToDelete
        pendingDeleteCount = imagesToDelete.size
        canUndoPhotoDelete = true
        pendingDeleteJob = scope.launch(Dispatchers.IO) {
            try {
                kotlinx.coroutines.delay(undoWindowMillis)
                // 窗口结束仍未撤销 → 真正落盘删除
                canUndoPhotoDelete = false
                pendingDeleteImages = emptyList()
                pendingDeleteCount = 0
                FileOperationManager.deleteFiles(
                    context = context,
                    images = imagesToDelete,
                    callback = object : FileOperationManager.OperationProgressCallback {
                        override fun onProgress(current: Int, total: Int, fileName: String) {
                            // 静默执行，不更新UI
                        }

                        override fun onCompleted(result: FileOperationManager.OperationResult) {
                            // 删除完成后刷新媒体内容和标签统计
                            if (result.success) {
                                // 注意：不再自动删除标签关联，用户可在"标签回收站"中手动管理

                                // 刷新媒体内容（包括标签同步）
                                onRefreshMedia()

                                // 刷新标签统计信息
                                onUpdateAllTagStatistics()

                                // 在主线程显示删除成功提示
                                scope.launch(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        "已删除${imagesToDelete.size}张图片",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            } else {
                                // 删除失败，重新加载媒体内容恢复图片显示
                                onRefreshMedia()

                                // 在主线程显示删除失败提示
                                scope.launch(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        "删除操作失败: ${result.message}",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                // 删除异常，重新加载媒体内容恢复图片显示
                onRefreshMedia()

                // 在主线程显示异常提示
                scope.launch(Dispatchers.Main) {
                    Toast.makeText(
                        context,
                        "删除操作失败: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
}
