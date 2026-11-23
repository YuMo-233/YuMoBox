package com.example.yumoflatimagemanager.ui.components

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 全局提示总线：**全应用唯一**的短暂反馈出口（VIEW/MANAGER/同步层 → UI 提示条）。
 *
 * 历史背景：曾有两套提示——自绘"深色带进度条、点击可消失"的提示条（好用的那套），以及
 * Material3 Snackbar（无进度条、点不掉）。同一种反馈两种长相、业务层各发各的。现在收敛为**一条**：
 * 所有提示都走这里，UI 只有 [AppNoticeBarHost] 一个渲染点。
 *
 * 约束（见项目 CLAUDE.md「反馈与状态」）：
 * - 任何操作按钮必须产生反馈：即时提示 **或** 可见状态切换（进行中/完成/失败），二者至少其一。
 * - **禁止**再新建 `SnackbarHostState().showSnackbar(...)` 或裸 `Toast.makeText`（新代码）。
 * - 单条常驻：新消息覆盖旧（不排队，不堆一屏）。
 *
 * 同操作链抑制（toast-chain-dedupe）：
 * 一次操作里常先弹"可撤回"提示（[NoticeKind.INTERACTIVE]，带 [Notice.opToken]），窗口结束后
 * 再弹"已删除 N 张"这种完成信息（[NoticeKind.INFO]，同一 opToken）。若用户中途**主动点掉**
 * 了撤回提示，说明他已知情、不再需要事后那条完成提示——此时登记抑制，让后继同 token 的 INFO
 * 静默。失败/错误提示（[NoticeKind.ERROR]）**永不抑制**，超时/程序性消失也不登记抑制。
 */
object AppMessageBus {

    /** 提示类别：决定"用户点掉后是否抑制同操作链的下游成功提示"。 */
    enum class NoticeKind {
        /** 带动作按钮的交互型提示（如"已删除 X + 撤回"）。用户主动点掉它才登记抑制。 */
        INTERACTIVE,

        /** 信息型成功提示（如"已删除 N 张"）。可被同 token 的抑制挡住。 */
        INFO,

        /** 失败/错误提示。**永不抑制**，任何情况下都照常显示。 */
        ERROR,
    }

    /** 提示消失原因：只有 [DismissReason.USER_CLICK] 才可能登记抑制。 */
    enum class DismissReason {
        /** 业务代码主动清空（任务结束/切换），如 `dismiss()` 默认值。 */
        PROGRAMMATIC,

        /** 提示条自身倒计时到期自动消失。 */
        TIMEOUT,

        /** 用户点击提示条本体（非动作按钮）主动关掉。 */
        USER_CLICK,

        /** 用户点击了提示条上的动作按钮（如"撤回"）。 */
        ACTION,
    }

    /**
     * 一条提示内容。
     * @param progress 确定进度 0f..1f；null 表示"不确定进度"（长任务在跑，画不定长动画）。
     * @param actionLabel 非空则渲染一个动作按钮（如"撤回"）。
     * @param opToken 操作链标识：同一次操作的交互提示与后继完成提示共享它，用于抑制去重。
     * @param kind 提示类别，决定是否参与抑制。[NoticeKind.ERROR] 永不被抑制。
     */
    data class Notice(
        val id: Long,
        val text: String,
        val progress: Float? = null,
        val actionLabel: String? = null,
        val opToken: String? = null,
        val kind: NoticeKind = NoticeKind.INFO,
    )

    private val _notice = MutableStateFlow<Notice?>(null)

    /** 当前正在显示的提示（null = 无）。UI 订阅它渲染唯一提示条。 */
    val notice: StateFlow<Notice?> = _notice.asStateFlow()

    private val seq = AtomicLong(0)

    /** 可注入时钟（单测用虚拟时间）；生产走系统墙钟。 */
    internal var clock: () -> Long = { System.currentTimeMillis() }

    /** opToken → 抑制截止时间(ms)。UI 主线程与 IO 回调都可能并发 show/dismiss，用并发表。 */
    private val suppressed = ConcurrentHashMap<String, Long>()

    /**
     * 抑制窗口：撤回提示存活时长 + 一个窗口余量。
     * 撤回提示消失与"窗口到期提交"几乎同时发生，多留一个窗口以免完成提示刚好压在边界上漏抑制。
     */
    private val suppressTtlMillis: Long get() = NoticeDurations.countdownMillis * 2

    private fun isSuppressed(token: String): Boolean {
        val expireAt = suppressed[token] ?: return false
        if (clock() < expireAt) return true
        suppressed.remove(token) // 过期即清，避免表无限增长
        return false
    }

    /** 只有"信息型 + 有 token + 该 token 处于抑制窗口"才丢弃；ERROR 永远放行。 */
    private fun shouldDrop(opToken: String?, kind: NoticeKind): Boolean =
        kind == NoticeKind.INFO && opToken != null && isSuppressed(opToken)

    /** 纯文字提示（成功/失败/信息）。默认 INFO 且无 token，历史 100+ 处调用行为不变。 */
    fun show(message: String, opToken: String? = null, kind: NoticeKind = NoticeKind.INFO) {
        if (message.isBlank()) return
        if (shouldDrop(opToken, kind)) return
        pendingAction = null // 覆盖旧提示时，旧的动作按钮必须失效，否则会误触发
        _notice.value = Notice(seq.incrementAndGet(), message, opToken = opToken, kind = kind)
    }

    /** 带确定进度的提示（接入/下载等可算比例的長任务）。[progress] 为 null 时即"不确定进度"。 */
    fun showProgress(
        text: String,
        progress: Float?,
        opToken: String? = null,
        kind: NoticeKind = NoticeKind.INFO
    ) {
        if (text.isBlank()) return
        if (shouldDrop(opToken, kind)) return
        pendingAction = null
        _notice.value = Notice(
            seq.incrementAndGet(),
            text,
            progress = progress?.coerceIn(0f, 1f),
            opToken = opToken,
            kind = kind
        )
    }

    /** 不确定进度的长任务提示（"正在取消接入…""正在删除…"）。 */
    fun showIndeterminate(text: String) = showProgress(text, null)

    /**
     * 带动作按钮的提示（如"已删除 N 张" + "撤回"）。[onAction] 在点按钮时回调一次。
     * @param opToken 操作链标识，供后继完成提示匹配抑制。
     * @param kind 默认 [NoticeKind.INTERACTIVE]（有动作按钮即交互型）。
     */
    fun showAction(
        text: String,
        actionLabel: String,
        opToken: String? = null,
        kind: NoticeKind = NoticeKind.INTERACTIVE,
        onAction: () -> Unit
    ) {
        if (text.isBlank()) return
        pendingAction = onAction
        _notice.value = Notice(
            seq.incrementAndGet(),
            text,
            actionLabel = actionLabel,
            opToken = opToken,
            kind = kind
        )
    }

    /** 当前提示绑定的动作（点提示条上的按钮时调用）。 */
    private var pendingAction: (() -> Unit)? = null

    /** 触发当前提示的动作按钮（若无动作则空操作）。 */
    fun invokeAction() {
        val a = pendingAction
        pendingAction = null
        a?.invoke()
    }

    /**
     * 主动清空提示。
     * @param reason 消失原因。仅当 [DismissReason.USER_CLICK] 且当前是带 token 的
     *   [NoticeKind.INTERACTIVE] 提示时，登记"抑制该 opToken 的后继 INFO 提示"。
     */
    fun dismiss(reason: DismissReason = DismissReason.PROGRAMMATIC) {
        val current = _notice.value
        if (reason == DismissReason.USER_CLICK &&
            current != null &&
            current.kind == NoticeKind.INTERACTIVE &&
            current.opToken != null
        ) {
            suppressed[current.opToken] = clock() + suppressTtlMillis
        }
        pendingAction = null
        _notice.value = null
    }

    // ===== 单测辅助（生产不调用）=====

    /** 清空抑制表（测试隔离用）。 */
    internal fun clearSuppressionsForTest() {
        suppressed.clear()
    }
}
