package com.example.yumoflatimagemanager.feature.mediaops.manager

import android.content.Context
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.ui.components.NoticeDurations
import com.example.yumoflatimagemanager.media.FileOperationManager
import com.example.yumoflatimagemanager.ui.MediaOperationStateManager
import com.example.yumoflatimagemanager.ui.SelectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    private val onDeleteCloudCounterparts: suspend (List<ImageItem>) -> Unit = {},
    private val prepareCloudDelete: (suspend (List<ImageItem>) -> (suspend () -> Unit))? = null,
    /**
     * 删除进入撤销窗口时登记"待删 id"：让窗口内的磁盘重读（AlbumLoadManager 的 pending 过滤）
     * 跳过这些行，避免整表写回把已乐观隐藏的图又塞回网格（DF-1 回闪）。窗口结束再注销。
     */
    private val onAddPendingOperationImageIds: (Set<String>) -> Unit = {},
    /** 撤销窗口任一出口（提交/撤销/失败）注销上述 id。默认空实现保持向后兼容。 */
    private val onRemovePendingOperationImageIds: (Set<String>) -> Unit = {}
) {
    /**
     * 纯逻辑伴生（便于纯 JVM 单测锁定口径）：
     * - [splitForDelete]：删除分流（审查 P0-4）。纯云图 → 只删云端；本地图 → 本地删 + 云端删。
     * - [deletedMessage]：删除完成文案口径（整批纯云图说"云图"，否则说"照片"）。
     */
    internal companion object {
        fun splitForDelete(images: List<ImageItem>): Pair<List<ImageItem>, List<ImageItem>> =
            images.filter { it.isCloudOnly } to images.filterNot { it.isCloudOnly }

        fun deletedMessage(batch: List<ImageItem>): String =
            if (batch.isNotEmpty() && batch.all { it.isCloudOnly }) {
                "已删除 ${batch.size} 张云图（含云端）"
            } else {
                "已删除${batch.size}张图片"
            }

        /** 批次图片的稳定标识：按 id 排序后拼串取哈希，保证同一批图片无论顺序如何得到同一 token。 */
        fun stableBatchToken(images: List<ImageItem>): String {
            val joined = images.map { it.id }.sorted().joinToString(",")
            var h = 1125899906842597L // FNV-1a 64 偏移基
            for (ch in joined) {
                h = h xor ch.code.toLong()
                h *= 1099511628211L
            }
            return (h and Long.MAX_VALUE).toString(36)
        }
    }

    // ===== 延迟真删（undo-delete 议题）=====
    // 状态机抽到 PendingDeleteManager（纯 JVM 可测，见 PendingDeleteManagerTest）。
    // 窗口时长 = 提示条存活时长（NoticeDurations），保证"提示条还在 = 撤回还有效"。
    private val pendingDelete = PendingDeleteManager(
        scope = scope,
        windowMillis = NoticeDurations.countdownMillis,
    )

    /** 待删数量（供 Snackbar 文案） */
    val pendingDeleteCount: Int get() = pendingDelete.pendingCount
    /** 是否有可撤销的删除 */
    val canUndoPhotoDelete: Boolean get() = pendingDelete.canUndo

    /**
     * 当前待删批次的操作链标识（toast 同操作链抑制用）。
     * MainActivity 弹「撤回」条时把它传给 showAction；后继"已删除"完成提示用同一 token 才能被抑制。
     */
    val pendingDeleteOpToken: String? get() = pendingDelete.pendingOpToken

    /**
     * 待删批次文案（撤回提示条用）：与 [deletedMessage] 同一口径，
     * 整批纯云图说"云图"、否则说"照片/图片"，避免撤回条与完成条两种说法。
     */
    val pendingDeleteMessage: String get() = deletedMessage(pendingDelete.pendingImages)

    /**
     * 待撤销批次的可观察快照（null = 无）。UI（MainActivity）订阅它按批次序号 [PendingDeleteSnapshot.batchId]
     * 驱动「撤回」条：连续两批删除时批次序号不同，effect 必然重启，第二批撤回条不会被吞（缺陷③）。
     */
    val pendingDeleteSnapshot: StateFlow<PendingDeleteSnapshot?> =
        pendingDelete.snapshot

    /** 撤销上一次照片删除：取消定时任务并把图片放回列表。 */
    fun undoDelete(): Boolean {
        val restored = pendingDelete.undo() ?: return false
        if (restored.isNotEmpty()) {
            // 撤销即窗口结束：注销待删 id，否则这些行会一直被重读过滤掉、回不来
            onRemovePendingOperationImageIds(restored.map { it.id }.toSet())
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

        // 删除 = 两端都删（审查 P0-4）。纯云图与本地图都进**同一个延迟窗口**：
        // 窗口内可撤回、此时云端与本机文件都原封不动；窗口到期才真正提交删除。
        // 这样"删除云端图片"也获得了和删除本地图片一致的撤回能力。
        val (cloudOnly, local) = splitForDelete(selectedImages)
        // 快照和版本核对在 IO 完成。窗口内仅做只读准备，用户撤销后不执行返回的删除动作。
        val prepared = prepareCloudDelete?.let { prepare ->
            scope.async(Dispatchers.IO) {
                runCatching {
                    val selected = local.associate { image ->
                        image.id to checkNotNull(FileOperationManager.snapshotForDeletion(context, image))
                    }
                    check(selected.size == local.size && selected.values.all { it.version.key != null })
                    selected to prepare(selectedImages)
                }
            }
        }

        // 本地图需先建档（标签归档）— 必须在文件删除前完成，且撤销窗口内不落盘。
        // 纯云图本机无文件，无归档意义，跳过。
        //
        // 归档要读像素算 SHA-256，量大有 ANR 风险。原来 runBlocking(Dispatchers.IO) 只是把工作
        // 搬到 IO 线程、主线程仍阻塞等它跑完，卡顿原样保留。这里改为只「启动」后台任务，真正的
        // 顺序保证（归档完成 → 再删文件）放在下面延迟删文件块里 join：撤销窗口内用户撤销时
        // 归档可能还在跑，但此时文件没删、撤销只把行塞回列表，归档完成也只是多写一份回收站档案，
        // 由惰性回收检查在图片仍然存在时丢弃档案、标签关联保持（ADR 0004），不污染可见列表。
        // 失败只记日志不外抛：TagRecycleArchiver 逐图自吞异常，取标签表失败也不该阻断删除。
        val archiveJob = if (local.isNotEmpty()) {
            scope.launch(Dispatchers.IO) {
                runCatching { onArchiveDeletedImages(local) }
                    .onFailure { it.printStackTrace() }
            }
        } else null

        // 清理 Coil 缓存，避免删除后显示错误的缓存图片（两类都有缩略图缓存）
        // 放到 IO：这里是 N 张 × 7 档内存/磁盘删除，全在主线程会卡住 UI；此段不碰任何 UI state
        scope.launch(Dispatchers.IO) {
            try {
                // 必须用应用的单例 loader。原来这里 `coil.ImageLoader(context)` 新建了一个
                // 默认配置的实例（20% 内存、默认磁盘、无云图 Fetcher），清的是它自己的缓存，
                // 而屏幕上的图来自单例（25% + 300MB 磁盘）——等于没清，删完仍可能看到旧图。
                val imageLoader = coil.Coil.imageLoader(context)
                selectedImages.forEach { image ->
                    // 自建的三张同步缓存也要按 model 前缀作废：它们命中时首帧直接出图，
                    // 不清的话已删除的图片会在滚回时再出现一次
                    com.example.yumoflatimagemanager.ui.components
                        .invalidateImageCachesFor(image.uri)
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

        // 从当前图片列表中移除要删除的图片，实现立即隐藏效果（纯云图同样立即消失）
        val currentImages = imagesProvider().toMutableList()
        currentImages.removeAll { image ->
            selectedImages.any { toDelete -> toDelete.uri == image.uri }
        }
        onImagesChanged(currentImages)

        // 登记待删 id：撤销窗口内任何"重读磁盘→整表写回"都会按此过滤，防止已隐藏的行回闪（DF-1）
        onAddPendingOperationImageIds(selectedImages.map { it.id }.toSet())

        // 触发过滤更新，确保删除后的图片列表正确应用标签过滤
        onTriggerFilterUpdate()

        // ===== 延迟真删：交给状态机（窗口内可撤销，连删也不会泄漏）=====
        // opToken 贯穿整条删除操作链：撤回条(MainActivity)与后继"已删除"完成提示共用它。
        // 用户若中途主动关掉撤回条，这条 token 被记入抑制，后继 INFO 完成提示会被静默丢弃。
        // token 只取批次图片 id 的稳定哈希，避免把一长串 id 串进总线。
        val opToken = "del-photos:" + stableBatchToken(selectedImages)
        pendingDelete.schedule(
            selectedImages,
            opToken = opToken,
            message = deletedMessage(selectedImages)
        ) { batch ->
            scope.launch(Dispatchers.IO) {
                try {
                    val cloudBatch = batch.filter { it.isCloudOnly }
                    val localBatch = batch.filterNot { it.isCloudOnly }

                    // 本地图：归档任务（confirmDeleteSelectedImages 里启动）必须在真删前完成——
                    // 归档要读像素算哈希，文件删了就算不出来。这里 join 才能保住
                    // 「归档 → 删文件 → 刷新」顺序不变量。用 withContext(非取消) 保底不必要：
                    // 该协程若被取消，说明整个 VM 已销毁、延迟块不会继续删文件，顺序仍不被破坏。
                    // 归档失败已在启动处吞掉，join 不会抛。
                    archiveJob?.join()

                    val frozen = prepared?.await()?.getOrThrow()
                    if (frozen != null) {
                        // 先持久化删除范围并使旧传输失效。云端未能确认时保留本机副本。
                        frozen.second.invoke()
                    } else {
                        onDeleteCloudCounterparts(cloudBatch + localBatch)
                    }
                    val localResult = when {
                        localBatch.isEmpty() -> null
                        frozen != null -> MediaDeletion.deleteConfirmed(context, localBatch, frozen.first)
                        else -> mediaDeletion.deleteFilesArchived(localBatch)
                    }

                    onRefreshMedia()
                    // 纯云图批次没有本地删除结果，视为成功；混合/本地批次以本地删除结果为准。
                    if (localResult == null || localResult.success) {
                        onUpdateAllTagStatistics()
                        scope.launch(Dispatchers.Main) {
                            // 成功提示带同一 opToken：若用户已主动关掉撤回条，此处被抑制。
                            // 注意用闭包捕获的局部 opToken：此刻 PendingDeleteManager 已 clear，
                            // pendingOpToken 已置空，不能读属性。
                            //
                            // 无条件避让更新的同族「撤回」条：本批完成提示到达时，屏幕上若挂着
                            // **另一批**删除的撤回条（连续删两批时极常见——旧批被顶掉立即提交，
                            // 或旧批超时提交恰好压在新批窗口内），覆盖它会让用户点不到撤回。
                            // 总线只对"同族(del-photos:) 且不同 token 的 INTERACTIVE"避让，
                            // 跨族/同批不受影响，不会误吞正常提示。
                            AppMessageBus.show(
                                deletedMessage(batch),
                                opToken = opToken,
                                kind = AppMessageBus.NoticeKind.INFO,
                                yieldToInteractive = true
                            )
                        }
                    } else {
                        scope.launch(Dispatchers.Main) {
                            AppMessageBus.show(
                                "删除操作失败: ${localResult.message}",
                                kind = AppMessageBus.NoticeKind.ERROR
                            )
                        }
                    }
                } catch (e: Exception) {
                    onRefreshMedia()
                    scope.launch(Dispatchers.Main) {
                        AppMessageBus.show(
                            "删除操作失败: ${e.message}",
                            kind = AppMessageBus.NoticeKind.ERROR
                        )
                    }
                } finally {
                    // 窗口到期/本批被立即落盘 = 这批图已处理完（成功或失败）：此时文件已从磁盘和
                    // MediaStore 摘掉，后到的重扫读不到它们，才可以注销待删 id。
                    // 不能在真删之前注销：deleteFilesArchived 删 N 张文件期间 MediaStore 持续发变更，
                    // 那些重扫读到的是"文件仍在"的旧表，pending 已注销就会把已乐观隐藏的行塞回网格
                    // （即 DF-1 回闪在"窗口到期提交"路径上复现，CP-1）。
                    // 必须切主线程：pending id 落在 mutableStateOf 上，写口径是"读旧集合再整体覆盖"，
                    // 与 CopyMoveOperations 的并发读改写叠加会丢更新（本仓库约定：所有 pending-id
                    // 变更都在 withContext(Dispatchers.Main) 内，见 CopyMoveOperations:270/310/322/382）。
                    // 已知可接受边缘：协程在 withContext 处被取消（ViewModel clear）时注销可能不执行，
                    // 但那时 _pendingOperationImageIds 随 VM 一起销毁，不存在永久过滤。
                    withContext(Dispatchers.Main) {
                        onRemovePendingOperationImageIds(batch.map { it.id }.toSet())
                    }
                }
            }
        }

    }
}
