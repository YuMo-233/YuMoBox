package com.example.yumoflatimagemanager.ui.components

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * 全局消息总线：给**非 Compose 上下文**（ViewModel / Manager / 同步层）发短暂反馈用的唯一出口。
 *
 * 为什么需要它：这些层拿不到 `SnackbarHostState`，历史上只能裸调系统 Toast。
 * 建总线后，它们统一 `AppMessageBus.show("...")`，由 UI 层（MainActivity）订阅并转成 Snackbar。
 *
 * 使用约束：
 * - 只发「短暂信息（成功/失败/提示）」，不发需要用户决策的内容。
 * - 需要撤销/操作的反馈，仍应由发起方拿页面级 SnackbarHostState 直接 showMessage。
 * - `extraBufferCapacity` 兜住"UI 尚未订阅"时的一小批消息，避免主线程同步调用被挂起。
 */
object AppMessageBus {
    private val _messages = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val messages: SharedFlow<String> = _messages

    /** 发送一条短暂消息。线程安全，可在任意线程调用。 */
    fun show(message: String) {
        if (message.isBlank()) return
        _messages.tryEmit(message)
    }
}
