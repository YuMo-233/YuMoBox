package com.example.yumoflatimagemanager.ui.utils

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics

/**
 * 可复用手势 Modifier（收口零散的 pointerInput 手写）。
 *
 * 这些 Modifier 只封装「可复用的手势/反馈形状」，不含业务判定；
 * 业务回调由调用方传入，避免把具体页面逻辑塞进通用工具。
 */

/**
 * 按下即回调（用于驱动自绘按下态，如缩放/变暗）。
 *
 * 与 `clickable` 不同：它不消费事件、不画涟漪，只把「按下/抬起」通过 interactionSource 暴露，
 * 让调用方用 `collectIsPressedAsState()` 驱动动画，同时把点击交给别处的手势处理器。
 */
fun Modifier.pressFeedback(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
): Modifier = composed {
    if (!enabled) return@composed this
    pointerInput(interactionSource) {
        detectTapGestures(
            onPress = { offset ->
                val press = PressInteraction.Press(offset)
                interactionSource.emit(press)
                tryAwaitRelease()
                interactionSource.emit(PressInteraction.Release(press))
            }
        )
    }
}

/**
 * 长按进入多选（语义 + 手势的最小封装）。
 *
 * 注意：这里只负责「识别长按并回调 + 声明长按语义」，**不**包含选中态、拖动选择等业务；
 * 需要长按后立即拖动的场景（如图片网格滑动多选）仍用各自的 pointerInput 处理器。
 */
fun Modifier.longPressToSelect(
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: () -> Unit,
): Modifier = composed {
    semantics {
        onLongClick(label = "选择") {
            onLongClick()
            true
        }
    }.pointerInput(enabled, onLongClick) {
        if (!enabled) return@pointerInput
        detectTapGestures(
            onTap = { onClick?.invoke() },
            onLongPress = { onLongClick() },
        )
    }
}
