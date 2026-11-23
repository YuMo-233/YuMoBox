package com.example.yumoflatimagemanager.feature.mediaops.manager

import com.example.yumoflatimagemanager.data.ImageItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 照片"延迟真删"状态机（undo-delete 议题）。
 *
 * 纯逻辑、不依赖 Android，便于用纯 JVM 测试（虚拟时间）覆盖三种关键路径：
 * 1. 窗口内撤销 → 不落盘，返回被恢复的图片
 * 2. 窗口到期 → 落盘（调用 commit）
 * 3. 窗口内再次删除 → 上一批立即落盘，否则会被覆盖后永远不删（泄漏）
 *
 * 线程约束：所有方法应在同一协程作用域（主线程/测试调度器）调用；[scope] 用于起定时任务。
 */
class PendingDeleteManager(
    private val scope: CoroutineScope,
    // 默认与 NoticeDurations release 档（6s）一致；生产唯一调用点 DeleteOperations 显式传入，
    // 故此默认值实际无人用，仅作口径对齐（避免 feature 层 import ui 层 NoticeDurations，用字面量）。
    private val windowMillis: Long = 6_000L,
) {
    private var pending: List<ImageItem> = emptyList()
    private var pendingCommit: ((List<ImageItem>) -> Unit)? = null
    private var job: Job? = null

    /**
     * 当前待删批次的操作链标识（toast 同操作链抑制用）。MainActivity 弹「撤回」条时读它，
     * 后继"已删除"完成提示用同一 token 才能被抑制命中。
     */
    private var pendingToken: String? = null

    /** 当前待删批次的操作链标识（无可撤销批次时为 null）。 */
    val pendingOpToken: String? get() = pendingToken

    /** 处于撤销窗口内的待删图片数量 */
    var pendingCount: Int = 0
        private set

    /** 当前是否有可撤销的删除 */
    var canUndo: Boolean = false
        private set

    /** 窗口内待删图片的只读快照（供调用方决定提示文案，如区分"纯云图"）。 */
    val pendingImages: List<ImageItem> get() = pending

    /**
     * 安排一批延迟删除。
     * @param opToken 本批的操作链标识（toast 同操作链抑制用），后继完成提示复用它去重。
     * @param commit 窗口到期后真正执行删除的回调（接收本批图片）
     */
    fun schedule(
        images: List<ImageItem>,
        opToken: String? = null,
        commit: (List<ImageItem>) -> Unit
    ) {
        // 若上一批仍在窗口内，先让它立即落盘，避免被覆盖后永不删除（泄漏）
        val oldBatch = pending
        val oldCommit = pendingCommit
        job?.cancel()
        if (oldBatch.isNotEmpty() && oldCommit != null) {
            oldCommit(oldBatch)
        }

        pending = images
        pendingCommit = commit
        pendingToken = opToken
        pendingCount = images.size
        canUndo = true
        job = scope.launch {
            delay(windowMillis)
            val batch = pending
            val c = pendingCommit
            // 先清状态，再落盘
            clear()
            c?.invoke(batch)
        }
    }

    /**
     * 撤销当前待删批次。
     * @return 被恢复的图片列表；无可撤销批次时返回 null
     */
    fun undo(): List<ImageItem>? {
        if (job == null) return null
        job?.cancel()
        val restored = pending
        clear()
        return restored
    }

    private fun clear() {
        job = null
        pending = emptyList()
        pendingCommit = null
        pendingToken = null
        pendingCount = 0
        canUndo = false
    }
}
