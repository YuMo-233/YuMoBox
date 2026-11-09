package com.example.yumoflatimagemanager.feature.mediaops.manager

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.MediaOperationStateManager
import com.example.yumoflatimagemanager.ui.SelectionManager
import com.example.yumoflatimagemanager.utils.CloudGuard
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
    private val currentAlbumProvider: () -> Album?,
    private val groupedChildIdsProvider: () -> List<String>,
    private val onRemoveImagesFromView: (Set<String>) -> Unit,
    private val onAddMovedImageName: (String) -> Unit,
    private val onAddPendingOperationImageIds: (Set<String>) -> Unit,
    private val onRemovePendingOperationImageIds: (Set<String>) -> Unit,
    private val onAddMovingInPlaceImageIds: (Set<String>) -> Unit,
    private val onRemoveMovingInPlaceImageIds: (Set<String>) -> Unit,
    private val onRefreshMedia: (onDone: (() -> Unit)?) -> Unit,
    /** 云图→本地下载器（复制/移动前先把未下载云图落地）。可空：无云能力时跳过。 */
    private val cloudDownloaderProvider: (() -> com.example.yumoflatimagemanager.sync.media.MediaCloudDownloader)? = null
) {
    /** 把列表里的未下载云图先下载到本地（用完即替换为本地项）；无云图能力时退回剔除。 */
    private fun resolveLocal(items: List<ImageItem>, action: String): List<ImageItem> {
        if (items.none { it.isCloudOnly }) return items
        val downloader = cloudDownloaderProvider?.invoke()
        if (downloader == null) return CloudGuard.localOnly(context, items, action)
        return kotlinx.coroutines.runBlocking { downloader.ensureLocal(items) }
    }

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
        // ★ 快照选中列表（只一次）。含未下载云图 → 先下载落地再走原移动流程（规格：先下载再走原流程）。
        val snapshotImages = resolveLocal(selectionManager.selectedImages, "移动")
        if (snapshotImages.isEmpty()) return

        if (!ensurePermissionForFileOps()) {
            mediaOpState.showMoveCopyDialog = false
            return
        }
        mediaOpState.showMoveCopyDialog = false
        // 立即退出多选：避免用户连点时两次调用都读到同一批选中项
        selectionManager.toggleSelectionMode()

        // 乐观更新必须立即发生，否则转圈前会先卡一次 MediaStore 查询。
        // 目标目录名由相册名直接折叠得到，与实际解析出的路径 basename 恒等，无需查询。
        val targetFolderName = com.example.yumoflatimagemanager.media.AlbumMembership
            .targetFolderNameOf(targetAlbum.name)
        val currentAlbum = currentAlbumProvider()
        val groupedChildIds = groupedChildIdsProvider()

        // ★ 按成员关系拆分：仍属于当前相册的留在原位（转圈），真正离开的才立即移除
        val inPlaceImages = if (currentAlbum == null) emptyList() else {
            snapshotImages.filter { image ->
                com.example.yumoflatimagemanager.media.AlbumMembership.staysInAlbum(
                    currentAlbum, image.albumId, targetFolderName, groupedChildIds
                )
            }
        }
        val leavingImages = snapshotImages - inPlaceImages.toSet()
        val leavingIds = leavingImages.map { it.id }.toSet()
        val inPlaceIds = inPlaceImages.map { it.id }.toSet()

        if (leavingIds.isNotEmpty()) {
            onRemoveImagesFromView(leavingIds)
            onAddPendingOperationImageIds(leavingIds)
        }
        if (inPlaceIds.isNotEmpty()) {
            onAddMovingInPlaceImageIds(inPlaceIds)
        }

        val isQueued = operationInProgress.get() && operationQueue.isNotEmpty()
        android.widget.Toast.makeText(
            context,
            if (isQueued) "已排队移动${snapshotImages.size}张图片到${targetAlbum.name}…"
            else "正在移动${snapshotImages.size}张图片到${targetAlbum.name}…",
            android.widget.Toast.LENGTH_SHORT
        ).show()

        enqueueOperation {
            executeMoveOperation(targetAlbum, snapshotImages, leavingIds, inPlaceIds)
        }
    }

    private fun executeMoveOperation(
        targetAlbum: Album,
        snapshotImages: List<ImageItem>,
        leavingIds: Set<String>,
        inPlaceIds: Set<String>
    ) {
        currentOperationJob?.cancel()
        currentOperationJob = scope.launch(Dispatchers.IO) {
            try {
                // 实际搬文件前才解析目标路径（要查 MediaStore）；乐观更新已先行，不受此处阻塞影响
                val targetPath = com.example.yumoflatimagemanager.media.FileOperationManager
                    .getAlbumPhysicalPath(context, targetAlbum.name, targetAlbum.isPrivate)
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
                                    // 角标按文件名匹配，原文件名与最终文件名都登记（重名时实际写入的是 name(1)）
                                    snapshotImages.forEach { image ->
                                        val originalName = image.name ?: ""
                                        onAddMovedImageName(originalName)
                                        result.finalNames[image.id]?.let { onAddMovedImageName(it) }
                                    }
                                    // 先解除原地标记再刷新：否则 carryOverMovingInPlace 会把 uri 已失效的旧条目补回列表
                                    if (leavingIds.isNotEmpty()) onRemovePendingOperationImageIds(leavingIds)
                                    if (inPlaceIds.isNotEmpty()) onRemoveMovingInPlaceImageIds(inPlaceIds)
                                    onRefreshMedia(null)
                                    android.widget.Toast.makeText(
                                        context,
                                        "已移动${snapshotImages.size}张图片到${targetAlbum.name}",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    // 失败：先解除标记再刷新，让重扫把图片按真实状态恢复
                                    if (leavingIds.isNotEmpty()) onRemovePendingOperationImageIds(leavingIds)
                                    if (inPlaceIds.isNotEmpty()) onRemoveMovingInPlaceImageIds(inPlaceIds)
                                    onRefreshMedia(null)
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
                    if (leavingIds.isNotEmpty()) onRemovePendingOperationImageIds(leavingIds)
                    if (inPlaceIds.isNotEmpty()) onRemoveMovingInPlaceImageIds(inPlaceIds)
                    onRefreshMedia(null)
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
        // 含未下载云图 → 先下载落地再走原复制流程。
        val snapshotImages = resolveLocal(selectionManager.selectedImages, "复制")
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
