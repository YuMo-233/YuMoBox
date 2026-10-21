package com.example.yumoflatimagemanager.feature.mediaops.manager

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.MediaOperationStateManager
import com.example.yumoflatimagemanager.ui.SelectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 相册选择屏幕的退出动画类型
 */
enum class AlbumSelectionExitAnimation {
    SLIDE_OUT,  // 从左边滑出
    FADE_OUT    // 淡出
}

/**
 * 复制/移动文件操作。
 *
 * 承载：相册选择流程的状态（目标相册/对话框/退出动画）、移动与复制的执行、
 * 串行操作队列（连续操作逐个执行，防止重复点击）、当前操作取消。
 *
 * 由 MainViewModel 创建并通过委托方式暴露状态和方法（与 WatermarkOperations 同构）。
 */
class CopyMoveOperations(
    private val context: Context,
    private val scope: CoroutineScope,
    private val selectionManager: SelectionManager,
    private val mediaOpState: MediaOperationStateManager,
    private val ensurePermissionForFileOps: () -> Boolean,
    private val onRemoveImagesFromView: (Set<String>) -> Unit,
    private val onAddMovedImageName: (String) -> Unit,
    private val onAddPendingOperationImageIds: (Set<String>) -> Unit,
    private val onRemovePendingOperationImageIds: (Set<String>) -> Unit,
    private val onRefreshMedia: (onDone: (() -> Unit)?) -> Unit
) {
    // 相册选择屏幕的退出动画类型
    var albumSelectionExitAnimation by mutableStateOf(AlbumSelectionExitAnimation.SLIDE_OUT)
        private set

    private var currentOperationJob: Job? = null
    /** 原子锁，防止移动/复制操作重复点击 */
    private val operationInProgress = AtomicBoolean(false)
    /** 待执行的移动/复制操作队列（连续操作逐个执行） */
    private val operationQueue = ArrayDeque<() -> Unit>()

    private fun enqueueOperation(op: () -> Unit) {
        operationQueue.addLast(op)
        processNextOperation()
    }

    private fun processNextOperation() {
        if (operationInProgress.get()) return
        val next = operationQueue.pollFirst() ?: return
        if (!operationInProgress.compareAndSet(false, true)) {
            operationQueue.addFirst(next)
            return
        }
        next()
    }

    /**
     * 显示相册选择屏幕
     */
    fun showAlbumSelection() {
        mediaOpState.showAlbumSelectionScreen = true
    }

    /**
     * 隐藏相册选择屏幕
     */
    fun hideAlbumSelection() {
        albumSelectionExitAnimation = AlbumSelectionExitAnimation.SLIDE_OUT
        mediaOpState.showAlbumSelectionScreen = false
        mediaOpState.selectedTargetAlbum = null
    }

    /**
     * 选择目标相册
     */
    fun selectTargetAlbum(album: Album) {
        mediaOpState.selectedTargetAlbum = album
        albumSelectionExitAnimation = AlbumSelectionExitAnimation.FADE_OUT
        mediaOpState.showAlbumSelectionScreen = false
        mediaOpState.showMoveCopyDialog = true
    }

    /**
     * 隐藏移动/复制对话框
     */
    fun hideMoveCopyDialog() {
        mediaOpState.showMoveCopyDialog = false
        mediaOpState.selectedTargetAlbum = null
    }

    /**
     * 执行移动操作（带防重复点击和 IO 调度器）
     */
    fun performMoveOperation() {
        val targetAlbum = mediaOpState.selectedTargetAlbum ?: return
        // ★ 在 Main 上快照选中列表（只需一次）
        val snapshotImages = selectionManager.selectedImages
        if (snapshotImages.isEmpty()) return

        if (!ensurePermissionForFileOps()) {
            mediaOpState.showMoveCopyDialog = false
            return
        }
        mediaOpState.showMoveCopyDialog = false

        val imageIds = snapshotImages.map { it.id }.toSet()

        // ★ 乐观更新：立即反馈，不等文件处理完（排队时也立即生效）
        selectionManager.toggleSelectionMode()
        onRemoveImagesFromView(imageIds)
        onAddPendingOperationImageIds(imageIds)
        val isQueued = operationInProgress.get() && operationQueue.isNotEmpty()
        android.widget.Toast.makeText(
            context,
            if (isQueued) "已排队移动${snapshotImages.size}张图片到${targetAlbum.name}…"
            else "正在移动${snapshotImages.size}张图片到${targetAlbum.name}…",
            android.widget.Toast.LENGTH_SHORT
        ).show()

        enqueueOperation {
            executeMoveOperation(targetAlbum, snapshotImages, imageIds)
        }
    }

    private fun executeMoveOperation(
        targetAlbum: Album,
        snapshotImages: List<ImageItem>,
        imageIds: Set<String>
    ) {
        currentOperationJob?.cancel()
        currentOperationJob = scope.launch(Dispatchers.IO) {
            try {
                val targetPath = com.example.yumoflatimagemanager.media.FileOperationManager.getAlbumPhysicalPath(context, targetAlbum.name, targetAlbum.isPrivate)
                android.util.Log.d("MainViewModel", "移动操作目标路径: $targetPath, 相册: ${targetAlbum.name}, isPrivate: ${targetAlbum.isPrivate}")

                val result = com.example.yumoflatimagemanager.media.FileOperationManager.moveFilesToAlbum(
                    context = context,
                    images = snapshotImages,
                    targetAlbumPath = targetPath,
                    callback = object : com.example.yumoflatimagemanager.media.FileOperationManager.OperationProgressCallback {
                        override fun onProgress(current: Int, total: Int, fileName: String) {}

                        override fun onCompleted(result: com.example.yumoflatimagemanager.media.FileOperationManager.OperationResult) {
                            // ★ 通过 Main 协程更新 UI（回调非挂起函数）
                            scope.launch(Dispatchers.Main) {
                                if (result.success) {
                                    snapshotImages.forEach { image ->
                                        onAddMovedImageName(image.name ?: "")
                                    }
                                    // 刷新完成后才移除 pending，避免中途缓存闪回
                                    onRefreshMedia { onRemovePendingOperationImageIds(imageIds) }
                                    android.widget.Toast.makeText(
                                        context,
                                        "已移动${snapshotImages.size}张图片到${targetAlbum.name}",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    // 失败：重新加载，恢复被乐观移除的图片
                                    onRefreshMedia { onRemovePendingOperationImageIds(imageIds) }
                                    android.widget.Toast.makeText(
                                        context,
                                        "移动操作失败: ${result.message}",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onRefreshMedia { onRemovePendingOperationImageIds(imageIds) }
                    android.widget.Toast.makeText(
                        context,
                        "移动操作失败: ${e.message}",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                // ★ 解锁并处理下一个排队操作
                operationInProgress.set(false)
                processNextOperation()
            }
        }
    }

    /**
     * 执行复制操作（带队列和 IO 调度器）
     */
    fun performCopyOperation() {
        val targetAlbum = mediaOpState.selectedTargetAlbum ?: return
        val snapshotImages = selectionManager.selectedImages
        if (snapshotImages.isEmpty()) return

        if (!ensurePermissionForFileOps()) {
            mediaOpState.showMoveCopyDialog = false
            return
        }
        mediaOpState.showMoveCopyDialog = false

        // ★ 乐观更新：立即反馈，不等文件处理完（排队时也立即生效）
        selectionManager.toggleSelectionMode()
        val isQueued = operationInProgress.get() && operationQueue.isNotEmpty()
        android.widget.Toast.makeText(
            context,
            if (isQueued) "已排队复制${snapshotImages.size}张图片到${targetAlbum.name}…"
            else "正在复制${snapshotImages.size}张图片到${targetAlbum.name}…",
            android.widget.Toast.LENGTH_SHORT
        ).show()

        enqueueOperation {
            executeCopyOperation(targetAlbum, snapshotImages)
        }
    }

    private fun executeCopyOperation(
        targetAlbum: Album,
        snapshotImages: List<ImageItem>
    ) {
        currentOperationJob?.cancel()
        currentOperationJob = scope.launch(Dispatchers.IO) {
            try {
                val targetPath = com.example.yumoflatimagemanager.media.FileOperationManager.getAlbumPhysicalPath(context, targetAlbum.name, targetAlbum.isPrivate)
                android.util.Log.d("MainViewModel", "复制操作目标路径: $targetPath, 相册: ${targetAlbum.name}, isPrivate: ${targetAlbum.isPrivate}")

                val result = com.example.yumoflatimagemanager.media.FileOperationManager.copyFilesToAlbum(
                    context = context,
                    images = snapshotImages,
                    targetAlbumPath = targetPath,
                    callback = object : com.example.yumoflatimagemanager.media.FileOperationManager.OperationProgressCallback {
                        override fun onProgress(current: Int, total: Int, fileName: String) {}

                        override fun onCompleted(result: com.example.yumoflatimagemanager.media.FileOperationManager.OperationResult) {
                            scope.launch(Dispatchers.Main) {
                                if (result.success) {
                                    onRefreshMedia(null)
                                    android.widget.Toast.makeText(
                                        context,
                                        "已复制${snapshotImages.size}张图片到${targetAlbum.name}",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    android.widget.Toast.makeText(
                                        context,
                                        "复制操作失败: ${result.message}",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        "复制操作失败: ${e.message}",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                // ★ 解锁并处理下一个排队操作
                operationInProgress.set(false)
                processNextOperation()
            }
        }
    }

    /**
     * 取消当前操作
     */
    fun cancelCurrentOperation() {
        currentOperationJob?.cancel()
        mediaOpState.finishProgress()
    }
}
