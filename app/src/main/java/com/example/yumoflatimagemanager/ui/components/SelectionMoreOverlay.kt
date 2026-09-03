package com.example.yumoflatimagemanager.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 多选"更多"浮层的通用宿主。
 * 调用方需将其放在能覆盖整个内容区的 Box 中。
 *
 * 包含：
 * 1. 主题自适的淡遮罩（淡入淡出，点击任意空白处关闭）
 * 2. 悬浮在底部操作栏上方的面板（整体上浮/下沉动画）
 *
 * @param expanded 是否展开
 * @param selectionActive 当前是否仍处于多选模式；退出多选时自动收起
 * @param bottomBarInset 底部操作栏占用的底部 inset，用于把面板浮到操作栏正上方
 * @param onDismiss 请求收起浮层
 * @param panel 面板内容，收到 panelModifier 后需应用到自身 Surface/容器上
 */
@Composable
fun SelectionMoreOverlay(
    expanded: Boolean,
    selectionActive: Boolean,
    bottomBarInset: Dp,
    onDismiss: () -> Unit,
    panel: @Composable (panelModifier: Modifier) -> Unit
) {
    BackHandler(enabled = expanded) {
        onDismiss()
    }

    LaunchedEffect(selectionActive) {
        if (!selectionActive) {
            onDismiss()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 遮罩
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(animationSpec = tween(200)),
            exit = fadeOut(animationSpec = tween(150))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.30f)
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss
                    )
            )
        }

        // 悬浮面板：从主操作栏上方浮起
        AnimatedVisibility(
            visible = expanded,
            enter = slideInVertically(
                initialOffsetY = { it },
                animationSpec = tween(280)
            ) + fadeIn(animationSpec = tween(220)),
            exit = slideOutVertically(
                targetOffsetY = { it },
                animationSpec = tween(240)
            ) + fadeOut(animationSpec = tween(160)),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            panel(
                Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = bottomBarInset + 8.dp)
            )
        }
    }
}
