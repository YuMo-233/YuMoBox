package com.example.yumoflatimagemanager.ui.components

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
 */
object AppMessageBus {

    /**
     * 一条提示内容。
     * @param progress 确定进度 0f..1f；null 表示"不确定进度"（长任务在跑，画不定长动画）。
     * @param actionLabel 非空则渲染一个动作按钮（如"撤回"）。
     */
    data class Notice(
        val id: Long,
        val text: String,
        val progress: Float? = null,
        val actionLabel: String? = null
    )

    private val _notice = MutableStateFlow<Notice?>(null)

    /** 当前正在显示的提示（null = 无）。UI 订阅它渲染唯一提示条。 */
    val notice: StateFlow<Notice?> = _notice.asStateFlow()

    private val seq = AtomicLong(0)

    /** 纯文字提示（成功/失败/信息）。保留最常用的入口，历史 100+ 处调用无需改动。 */
    fun show(message: String) {
        if (message.isBlank()) return
        pendingAction = null // 覆盖旧提示时，旧的动作按钮必须失效，否则会误触发
        _notice.value = Notice(seq.incrementAndGet(), message)
    }

    /** 带确定进度的提示（接入/下载等可算比例的長任务）。[progress] 为 null 时即"不确定进度"。 */
    fun showProgress(text: String, progress: Float?) {
        if (text.isBlank()) return
        pendingAction = null
        _notice.value = Notice(
            seq.incrementAndGet(),
            text,
            progress = progress?.coerceIn(0f, 1f)
        )
    }

    /** 不确定进度的长任务提示（"正在取消接入…""正在删除…"）。 */
    fun showIndeterminate(text: String) = showProgress(text, null)

    /** 带动作按钮的提示（如"已删除 N 张" + "撤回"）。[onAction] 在点按钮时回调一次。 */
    fun showAction(text: String, actionLabel: String, onAction: () -> Unit) {
        if (text.isBlank()) return
        pendingAction = onAction
        _notice.value = Notice(seq.incrementAndGet(), text, actionLabel = actionLabel)
    }

    /** 当前提示绑定的动作（点提示条上的按钮时调用）。 */
    private var pendingAction: (() -> Unit)? = null

    /** 触发当前提示的动作按钮（若无动作则空操作）。 */
    fun invokeAction() {
        val a = pendingAction
        pendingAction = null
        a?.invoke()
    }

    /** 主动清空提示（任务结束/用户点击关闭）。 */
    fun dismiss() {
        pendingAction = null
        _notice.value = null
    }
}
