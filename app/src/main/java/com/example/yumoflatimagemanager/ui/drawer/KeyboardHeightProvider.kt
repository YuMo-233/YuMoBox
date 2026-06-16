package com.example.yumoflatimagemanager.ui.drawer

import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * 监听键盘高度，返回 dp 值
 * 适用于自定义覆盖层（ModalNavigationDrawer 不兼容场景）
 */
@Composable
fun rememberKeyboardHeight(): State<Int> {
    val rootView = LocalView.current
    val heightState = remember { mutableStateOf(0) }

    DisposableEffect(rootView) {
        var lastKnownHeight = 0

        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            val rect = Rect()
            rootView.getWindowVisibleDisplayFrame(rect)

            val screenHeight = rootView.height
            val visibleHeight = rect.bottom - rect.top
            val keyboardHeight = screenHeight - visibleHeight

            // 只有明显的高度差（>100px）才算键盘
            val estimatedHeight = if (keyboardHeight > 100) keyboardHeight else 0

            if (estimatedHeight != lastKnownHeight) {
                lastKnownHeight = estimatedHeight
                heightState.value = estimatedHeight
            }
        }

        rootView.viewTreeObserver.addOnGlobalLayoutListener(listener)

        onDispose {
            rootView.viewTreeObserver.removeOnGlobalLayoutListener(listener)
        }
    }

    return heightState
}
