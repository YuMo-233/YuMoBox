package com.example.yumoflatimagemanager.feature.mediaops.manager

import com.example.yumoflatimagemanager.data.ImageItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 一批"待删"批次的可观察快照（UI 弹「撤回」条用）。
 *
 * 为什么必须是可观察的：原先 MainActivity 用 LaunchedEffect 读普通 getter 当键，
 * 两次删除的键值完全相同（true / 1 / 同一句文案）→ 没有任何 State 变化驱动重组重启
 * effect → 第二批复用「撤回」条从不弹出，用户点不到撤回（缺陷③）。
 * 现在每批 schedule 都推一个新快照，UI 按 [batchId]（批次序号）驱动，不同批次各弹一次。
 *
 * @param batchId 批次自增序号（每次 [PendingDeleteManager.schedule] +1）。只用于"每批弹一次"
 *   的身份判定：即便两批图片相同、token 相同，序号也不同，StateFlow 不会因数据类相等而吞掉
 *   第二次 emit，UI 的 effect 键必然变化。
 * @param opToken 本批操作链标识（后继"已删除"完成提示用同一 token 做抑制匹配）。
 * @param count 本批图片数。
 * @param message 「撤回」条文案（与完成提示同口径，避免同一批两种说法）。
 */
data class PendingDeleteSnapshot(
    val batchId: Long,
    val opToken: String?,
    val count: Int,
    val message: String,
)

/**
 * 照片"延迟真删"状态机（undo-delete 议题）。
 *
 * 纯逻辑、不依赖 Android，便于用纯 JVM 测试（虚拟时间）覆盖三种关键路径：
 * 1. 窗口内撤销 → 不落盘，返回被恢复的图片
 * 2. 窗口到期 → 落盘（调用 commit）
 * 3. 窗口内再次删除 → 上一批立即落盘，否则会被覆盖后永远不删（泄漏）
 *
 * 线程约束：所有方法应在同一协程作用域（主线程/测试调度器）调用；[scope] 用于起定时任务。
 * 状态以 [StateFlow] 暴露（线程安全、可被 Compose collectAsState 订阅），快照本身不可变。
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

    /**
     * 当前待删批次的可观察快照（null = 无待撤销批次）。
     * UI 订阅它按批次 [PendingDeleteSnapshot.batchId] 驱动「撤回」条，保证不同批次各弹一次。
     * 仅在 schedule / 撤销 / 提交「清空」时更新。
     *
     * 线程：用的是 [MutableStateFlow] 而不是 Compose `mutableStateOf`——前者本身线程安全，
     * 后台协程 emit 不会破坏快照；UI 侧 `collectAsState()` 在组合线程读取，等价于"只在
     * 主线程写 Compose State"的约束。
     */
    private val _snapshot = MutableStateFlow<PendingDeleteSnapshot?>(null)
    val snapshot: StateFlow<PendingDeleteSnapshot?> = _snapshot.asStateFlow()

    /** 批次自增序号（见 [PendingDeleteSnapshot.batchId]）。 */
    private var nextBatchId: Long = 1L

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
     * @param message 「撤回」条文案（由调用方按同一口径给出，塞进可观察快照）。
     * @param commit 窗口到期后被下一批顶掉后真正执行删除的回调（接收本批图片）。
     */
    fun schedule(
        images: List<ImageItem>,
        opToken: String? = null,
        message: String = "",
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
        _snapshot.value = PendingDeleteSnapshot(
            batchId = nextBatchId++,
            opToken = opToken,
            count = images.size,
            message = message
        )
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
        _snapshot.value = null
    }
}
