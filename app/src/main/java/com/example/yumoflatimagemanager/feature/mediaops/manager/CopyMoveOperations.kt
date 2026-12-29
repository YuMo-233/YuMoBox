package com.example.yumoflatimagemanager.feature.mediaops.manager

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.MediaOperationStateManager
import com.example.yumoflatimagemanager.ui.SelectionManager
import com.example.yumoflatimagemanager.sync.media.CloudMediaMover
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
    private val cloudDownloaderProvider: (() -> com.example.yumoflatimagemanager.sync.media.MediaCloudDownloader)? = null,
    /** 云媒体内容管理器。移动后云端收尾（刷新/摘占位）需要它。可空：无云能力时跳过云端收尾。 */
    private val mediaContentManagerProvider: (() -> com.example.yumoflatimagemanager.media.MediaContentManager)? = null,
    /** 目标相册是否已接入云端（本地+云都有）。决定移动后云端是"move"还是"删源"。可空：视为未接入（删源）。 */
    private val isCloudLinkedProvider: ((Album) -> Boolean)? = null
) {
    /** 下载云图时**无登录态**的标志：调用方据此提示「请先登录云账号」，不再误报「云图下载失败」。 */
    private val cloudDownloadNotLoggedIn = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * 下载云图并给出进度反馈（不确定进度条），下载完成/失败后清掉。
     * 返回落地后的本地项列表（云图被替换；下载失败的云图被剔除）。
     */
    private suspend fun downloadCloudItems(
        items: List<ImageItem>,
        action: String,
        opToken: String? = null
    ): List<ImageItem> {
        cloudDownloadNotLoggedIn.set(false)
        if (items.none { it.isCloudOnly }) return items
        val downloader = cloudDownloaderProvider?.invoke()
        if (downloader == null) return CloudGuard.localOnly(context, items, action)
        withContext(Dispatchers.Main) { AppMessageBus.showIndeterminate("正在下载云图…", opToken = opToken) }
        return try {
            downloader.ensureLocal(items) { cloudDownloadNotLoggedIn.set(true) }
        } finally {
            withContext(Dispatchers.Main) { AppMessageBus.dismiss() }
        }
    }

    /**
     * 移动后处理源相册的**云端那份**（真移动：源云端也要消失）。
     * - 目标已接入云端 / 纯云相册 → 云端 move 到目标目录；
     * - 目标纯本地相册 → 删除源云端文件。
     * @return 追加到完成提示的短注（失败时说明）。
     */
    private suspend fun cloudMoveSideAfterLocal(
        snapshot: List<ImageItem>,
        sourceAlbumNames: Set<String>,
        targetAlbum: Album
    ): Pair<String, Int> {
        val mcm = mediaContentManagerProvider?.invoke() ?: return "" to 0
        // 纯本地移动（snapshot 无任何云端句柄）直接跳过，既不删云端也不会误报「未定位」。
        val hasCloud = snapshot.any { it.isCloudOnly || it.remoteId != null }
        if (!hasCloud) return "" to 0
        val targetCloudLinked = isCloudLinkedProvider?.invoke(targetAlbum) == true ||
            targetAlbum.type == com.example.yumoflatimagemanager.data.AlbumType.CLOUD
        val outcome = com.example.yumoflatimagemanager.sync.media.CloudMediaMover.applyCloudSideAfterMove(
            context = context,
            mediaContentManager = mcm,
            snapshot = snapshot,
            sourceAlbumNames = sourceAlbumNames,
            targetAlbumName = targetAlbum.name,
            targetCloudLinked = targetCloudLinked
        )
        // 删源失败单独返回：调用方要把它变成「部分失败」的明确提示，不能只当成功文案的括号注。
        return cloudUnresolvedNote(outcome) to outcome.failed
    }

    /** 只翻译「未定位」这一半：这些项云端**根本没动**，源云端照旧保留。 */
    private fun cloudUnresolvedNote(outcome: com.example.yumoflatimagemanager.sync.media.CloudMediaMover.Outcome): String =
        if (outcome.unresolved > 0) "（${outcome.unresolved} 张未定位到云端对应项，未删源）" else ""

    /**
     * 把云端收尾结果翻译成提示尾巴：**未定位**与**失败**分开说，不合并成「云端处理失败」。
     * - 未定位（拿不到 remoteId/落点）：云端**根本没动**，源云端照旧保留；
     * - 失败（move/delete 报错）：请求发了但没成，源云端也照旧保留。
     */
    private fun cloudOutcomeNote(outcome: CloudMediaMover.Outcome): String {
        val unresolved = if (outcome.unresolved > 0) "（${outcome.unresolved} 张未定位到云端对应项，未删源）" else ""
        val failed = if (outcome.failed > 0) "（云端处理失败 ${outcome.failed} 张，源相册云端可能仍保留）" else ""
        return unresolved + failed
    }

    /**
     * 目标=纯云相册：只做云端 move（源云目录→目标云目录），不下载、不落本地。
     * 纯云→纯云场景：云端有源文件就直接 move；源是纯本地图（云端无）则移到预期本地目录，靠 reconcile 上传。
     * @return 追加到完成提示的短注。
     */
    private suspend fun moveToPureCloudAlbum(
        targetAlbum: Album,
        snapshot: List<ImageItem>,
        sourceAlbumNames: Set<String>
    ): Pair<String, Int> {
        val mcmProvider = mediaContentManagerProvider ?: return "" to 0
        val outcome = com.example.yumoflatimagemanager.sync.media.CloudMediaMover.applyCloudSideAfterMove(
            context = context,
            mediaContentManager = mcmProvider.invoke(),
            snapshot = snapshot,
            sourceAlbumNames = sourceAlbumNames,
            targetAlbumName = targetAlbum.name,
            targetCloudLinked = true // 目标是纯云相册 → 走 move 分支
        )
        // 源是纯本地图（云端无）的项：移到预期本地目录 Pictures/<目标名>，靠 reconcile 自动上传。
        // 用同一套拆分（纯云图已由上面的云端 move 处理，绝不会落到这里被当本地图搬）。
        val cloudUnresolved = splitMoveSnapshot(snapshot).second.filter { it.remoteId == null }
        var localMoved = 0
        if (cloudUnresolved.isNotEmpty()) {
            val targetPath = com.example.yumoflatimagemanager.media.FileOperationManager
                .getAlbumPhysicalPath(context, targetAlbum.name, targetAlbum.isPrivate)
            val localResult = com.example.yumoflatimagemanager.media.FileOperationManager.moveFilesToAlbum(
                context = context,
                images = cloudUnresolved,
                targetAlbumPath = targetPath,
                callback = object : com.example.yumoflatimagemanager.media.FileOperationManager.OperationProgressCallback {
                    override fun onProgress(current: Int, total: Int, fileName: String) {}
                    override fun onCompleted(result: com.example.yumoflatimagemanager.media.FileOperationManager.OperationResult) {}
                }
            )
            localMoved = localResult.successCount
        }
        // 真实成功数 = 云端 move 成功 + 本地落成功的纯本地项；不用 snapshot.size（有失败会虚高）。
        return cloudOutcomeNote(outcome) to (outcome.moved + localMoved)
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
     *
     * 主线程只做快照与乐观 UI；真正的"云图下载 + 本地搬文件 + 云端收尾"全部在
     * [executeMoveOperation] 的 IO 协程里。**绝不在主线程 runBlocking 等下载**——那会与下载流程里
     * 回主线程摘云占位的派发互相等待而死锁（早期真机 ANR 的根因）。
     */
    fun performMoveOperation() {
        val targetAlbum = mediaOpState.selectedTargetAlbum ?: return
        // ★ 快照选中列表（只一次，主线程，纯内存）。未下载云图不在此下载，留到 IO 协程里。
        val snapshotImages = selectionManager.selectedImages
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
        // 操作链 token：进行中提示与它的**结果提示**共享，用户点掉进行中提示后结果不再出现。
        // 每批唯一（图片 id + 目标相册 + 时间戳），不会串到别的批次。
        val opToken = "move:" + batchToken(snapshotImages, targetAlbum.name)
        AppMessageBus.show(
            if (isQueued) "已排队移动${snapshotImages.size}张图片到${targetAlbum.name}…"
            else "正在移动${snapshotImages.size}张图片到${targetAlbum.name}…",
            opToken = opToken
        )

        enqueueOperation {
            executeMoveOperation(targetAlbum, snapshotImages, leavingIds, inPlaceIds, opToken)
        }
    }

    private fun executeMoveOperation(
        targetAlbum: Album,
        snapshotImages: List<ImageItem>,
        leavingIds: Set<String>,
        inPlaceIds: Set<String>,
    opToken: String? = null,
    ) {
        currentOperationJob?.cancel()
        currentOperationJob = scope.launch(Dispatchers.IO) {
            try {
                val sourceAlbumNames = snapshotImages.map { it.albumId }.toSet()

                // ⓪ 目标=纯云相册：只做云端 move，不下载、不落本地（纯云→纯云场景）。
                if (targetAlbum.type == com.example.yumoflatimagemanager.data.AlbumType.CLOUD) {
                    val (note, movedCount) = moveToPureCloudAlbum(targetAlbum, snapshotImages, sourceAlbumNames)
                    withContext(Dispatchers.Main) {
                        if (leavingIds.isNotEmpty()) onRemovePendingOperationImageIds(leavingIds)
                        if (inPlaceIds.isNotEmpty()) onRemoveMovingInPlaceImageIds(inPlaceIds)
                        onRefreshMedia(null)
                        AppMessageBus.show("已移动${movedCount}张图片到${targetAlbum.name}$note")
                    }
                    return@launch
                }

                // ⓪' 目标=已接入云端的本地相册（混合目标）：纯云图同样直接走云端 move，
                //     不下载不落本地（真移动语义）。这是修复点——此前只对"纯云相册"目标做云端
                //     直移，混合目标会把纯云图误下载到本地再搬文件。本地图仍走 ①→②→③。
                val targetCloudLinked = isCloudLinkedProvider?.invoke(targetAlbum) == true
                val (cloudOnlyImages, localOnlyImages) = splitMoveSnapshot(snapshotImages)
                var directCloudNote = ""
                var directCloudMoved = 0
                if (targetCloudLinked && cloudOnlyImages.isNotEmpty()) {
                    directCloudNote = runCatching {
                        val mcm = mediaContentManagerProvider?.invoke()
                        if (mcm == null) "" else {
                            val outcome = com.example.yumoflatimagemanager.sync.media.CloudMediaMover
                                .applyCloudSideAfterMove(
                                    context = context,
                                    mediaContentManager = mcm,
                                    snapshot = cloudOnlyImages,
                                    sourceAlbumNames = sourceAlbumNames,
                                    targetAlbumName = targetAlbum.name,
                                    targetCloudLinked = true
                                )
                            directCloudMoved = outcome.moved
                            cloudOutcomeNote(outcome)
                        }
                    }.getOrElse { e ->
                        android.util.Log.w("MainViewModel", "移动后云端直移失败", e)
                        "（云端处理失败，源相册云端可能仍保留）"
                    }
                }

                // 需要走"下载 + 本地搬"的图：混合目标时只有本地图；否则（目标非云）全部。
                val imagesToMoveLocally = if (targetCloudLinked) localOnlyImages else snapshotImages
                if (imagesToMoveLocally.isEmpty()) {
                    // 全是纯云图且已云端直移完成，本地无可搬 → 直接收尾。
                    withContext(Dispatchers.Main) {
                        if (leavingIds.isNotEmpty()) onRemovePendingOperationImageIds(leavingIds)
                        if (inPlaceIds.isNotEmpty()) onRemoveMovingInPlaceImageIds(inPlaceIds)
                        onRefreshMedia(null)
                        // 全纯云直移：真实成功数 = 云端 move 成功数（directCloudMoved），不用选中数。
                        AppMessageBus.show("已移动${directCloudMoved}张图片到${targetAlbum.name}$directCloudNote", opToken = if (directCloudNote.isEmpty()) opToken else null)
                    }
                    return@launch
                }

                // ① 云图先落地（IO 协程内挂起等待，主线程空闲，不会死锁）。
                val localImages = downloadCloudItems(imagesToMoveLocally, "移动", opToken = opToken)
                if (localImages.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        if (leavingIds.isNotEmpty()) onRemovePendingOperationImageIds(leavingIds)
                        if (inPlaceIds.isNotEmpty()) onRemoveMovingInPlaceImageIds(inPlaceIds)
                        onRefreshMedia(null)
                        // 无登录态不是「下载失败」：云图一张都拉不下来是因为没登录，提示要对症。
                        AppMessageBus.show(
                            if (cloudDownloadNotLoggedIn.get()) "请先登录云账号，已取消移动"
                            else "云图下载失败，已取消移动"
                        )
                    }
                    return@launch
                }

                // ② 本地搬文件
                val targetPath = com.example.yumoflatimagemanager.media.FileOperationManager
                    .getAlbumPhysicalPath(context, targetAlbum.name, targetAlbum.isPrivate)
                android.util.Log.d("MainViewModel", "移动操作目标路径: $targetPath, 相册: ${targetAlbum.name}, isPrivate: ${targetAlbum.isPrivate}")

                val result = com.example.yumoflatimagemanager.media.FileOperationManager.moveFilesToAlbum(
                    context = context,
                    images = localImages,
                    targetAlbumPath = targetPath,
                    callback = object : com.example.yumoflatimagemanager.media.FileOperationManager.OperationProgressCallback {
                        override fun onProgress(current: Int, total: Int, fileName: String) {}

                        override fun onCompleted(result: com.example.yumoflatimagemanager.media.FileOperationManager.OperationResult) {}
                    }
                )

                // ③ 云端收尾：真移动——源相册云端那份也要消失（目标为云端相册则 move，否则删源）。
                //    只对**本地真正搬成功**的项收尾（[localMoveSubset]）；已走云端直移的纯云图不重复处理。
                //    红线：本地没搬成功的项**绝不**去删云端源——那会变成「本地没了、云端也没了」。
                // 基数必须用 localImages（真正喂给 moveFilesToAlbum 的那份）：
                // ensureLocal 已把云图替换成 id="downloaded_<hash>"、remoteId 保留的本地项，
                // finalNames 的键是这些下载后的 id；拿原来的 imagesToMoveLocally 去比对会一张都命中不了，
                // 结果「本地搬成功、云端源却不删」→ 云端留下重复。
                val cloudSnapshot = localMoveSubset(localImages, result.finalNames)
                val downloadFailed = (imagesToMoveLocally.size - localImages.size).coerceAtLeast(0)
                val localMoveFailed = localImages.size - cloudSnapshot.size
                var cloudNote = ""
                var cloudFailed = 0
                if (result.success) {
                    val cleanup = runCatching {
                        cloudMoveSideAfterLocal(
                            snapshot = cloudSnapshot,
                            sourceAlbumNames = sourceAlbumNames,
                            targetAlbum = targetAlbum
                        )
                    }.getOrElse { e ->
                        android.util.Log.w("MainViewModel", "移动后云端收尾失败", e)
                        "" to cloudSnapshot.size
                    }
                    cloudNote = cleanup.first
                    cloudFailed = cleanup.second
                }
                // 下载失败/本地未移动的项：云端源都保持不动，必须分别让用户看见，不能笼统「已移动 N 张」。
                val downloadFailNote = if (downloadFailed > 0) "（${downloadFailed} 张云图下载失败，未移动）" else ""
                val localFailNote = if (localMoveFailed > 0) "（${localMoveFailed} 张本地未移动，云端源保留）" else ""

                withContext(Dispatchers.Main) {
                    if (result.success) {
                        snapshotImages.forEach { image ->
                            val originalName = image.name ?: ""
                            onAddMovedImageName(originalName)
                            result.finalNames[image.id]?.let { onAddMovedImageName(it) }
                        }
                        if (leavingIds.isNotEmpty()) onRemovePendingOperationImageIds(leavingIds)
                        if (inPlaceIds.isNotEmpty()) onRemoveMovingInPlaceImageIds(inPlaceIds)
                        onRefreshMedia(null)
                        // 数量用**本地真正搬成功**的张数（OperationResult.successCount），不是选中的张数。
                        // 与 finalNames.size 恒等（成功才会写入 finalNames），但用 successCount 语义更直白。
                        val movedCount = result.successCount
                        val allNote = directCloudNote + downloadFailNote + localFailNote + cloudNote
                        // 删源失败**不许静默成功**：明说「已移动，但云端原件没删掉、源云相册仍保留」。
                        val head = if (cloudFailed > 0)
                            "已移动${movedCount}张图片到${targetAlbum.name}，但云端原件删除失败${cloudFailed}张（源云相册仍保留）"
                        else
                            "已移动${movedCount}张图片到${targetAlbum.name}"
                        AppMessageBus.show(
                            head + allNote,
                            opToken = if (allNote.isEmpty() && cloudFailed == 0) opToken else null
                        )
                    } else {
                        if (leavingIds.isNotEmpty()) onRemovePendingOperationImageIds(leavingIds)
                        if (inPlaceIds.isNotEmpty()) onRemoveMovingInPlaceImageIds(inPlaceIds)
                        onRefreshMedia(null)
                        AppMessageBus.show("移动操作失败: ${result.message}")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (leavingIds.isNotEmpty()) onRemovePendingOperationImageIds(leavingIds)
                    if (inPlaceIds.isNotEmpty()) onRemoveMovingInPlaceImageIds(inPlaceIds)
                    onRefreshMedia(null)
                    AppMessageBus.show("移动操作失败: ${e.message}")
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
        // 主线程只快照；未下载云图在 IO 协程里下载（不阻塞主线程）。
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
        // 操作链 token：进行中提示与结果提示共享（每批唯一）。
        val opToken = "copy:" + batchToken(snapshotImages, targetAlbum.name)
        AppMessageBus.show(
            if (isQueued) "已排队复制${snapshotImages.size}张图片到${targetAlbum.name}…"
            else "正在复制${snapshotImages.size}张图片到${targetAlbum.name}…",
            opToken = opToken
        )

        enqueueOperation {
            executeCopyOperation(targetAlbum, snapshotImages, opToken)
        }
    }

    private fun executeCopyOperation(
        targetAlbum: Album,
        snapshotImages: List<ImageItem>,
    opToken: String? = null,
    ) {
        currentOperationJob?.cancel()
        currentOperationJob = scope.launch(Dispatchers.IO) {
            try {
                val localImages = downloadCloudItems(snapshotImages, "复制", opToken = opToken)
                if (localImages.isEmpty()) {
                    withContext(Dispatchers.Main) { AppMessageBus.show("云图下载失败，已取消复制") }
                    return@launch
                }
                val targetPath = com.example.yumoflatimagemanager.media.FileOperationManager.getAlbumPhysicalPath(context, targetAlbum.name, targetAlbum.isPrivate)
                android.util.Log.d("MainViewModel", "复制操作目标路径: $targetPath, 相册: ${targetAlbum.name}, isPrivate: ${targetAlbum.isPrivate}")

                val result = com.example.yumoflatimagemanager.media.FileOperationManager.copyFilesToAlbum(
                    context = context,
                    images = localImages,
                    targetAlbumPath = targetPath,
                    callback = object : com.example.yumoflatimagemanager.media.FileOperationManager.OperationProgressCallback {
                        override fun onProgress(current: Int, total: Int, fileName: String) {}

                        override fun onCompleted(result: com.example.yumoflatimagemanager.media.FileOperationManager.OperationResult) {}
                    }
                )
                withContext(Dispatchers.Main) {
                    if (result.success) {
                        onRefreshMedia(null)
                        AppMessageBus.show("已复制${snapshotImages.size}张图片到${targetAlbum.name}", opToken = opToken)
                    } else {
                        // 失败提示不带 token：错误必须看得见，不受抑制影响。
                        AppMessageBus.show("复制操作失败: ${result.message}")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("复制操作失败: ${e.message}")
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
    /**
     * 批次稳定标识：图片 id 排序后哈希 + 目标相册名 + 时间戳。
     * 同一批（无论选中顺序）得到同一串，不同批次（哪怕图片与相册完全相同）也绝不重复，
     * 这样用户的"点掉一次"不会误伤下一次操作。
     */
    private fun batchToken(images: List<ImageItem>, targetAlbumName: String): String {
        val ids = images.map { it.id }.sorted().joinToString(",")
        var hash = -0x340d631b7bdddcdbL // FNV-1a 64 offset basis
        for (ch in "${images.size}:$ids:$targetAlbumName") {
            hash = hash xor ch.code.toLong()
            hash *= 0x100000001b3L
        }
        return hash.toULong().toString(16) + "@" + System.nanoTime().toString(16)
    }
}
