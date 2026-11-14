package com.example.yumoflatimagemanager.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.yumoflatimagemanager.DebugEnv

/**
 * 全应用**唯一**提示条（把原 `MainActivity` 自绘的 ReferenceSnackbar/UndoSnackbar 收敛成一个）。
 *
 * 形态：深色圆角卡，底部居中浮起；文字 + 进度条（确定/不确定）+ 可选动作按钮；点整条即关闭。
 * 自动消失：debug 下常驻（AI 截图慢，一闪而过会漏看），release 下 4 秒倒计时。
 *
 * 调用方只需 [com.example.yumoflatimagemanager.ui.components.AppMessageBus]，不直接用它。
 */
@Composable
fun AppNoticeBarHost(
    notice: AppMessageBus.Notice?,
    onAction: () -> Unit,
    onDismiss: () -> Unit
) {
    val countdownMillis = 4000L
    val running = remember { mutableStateOf(true) }
    val remaining = remember { mutableLongStateOf(countdownMillis) }
    val visible = notice != null

    // 每条新提示（id 变化）都重置倒计时。
    LaunchedEffect(notice?.id) {
        if (notice == null) return@LaunchedEffect
        running.value = true
        remaining.value = countdownMillis
        // debug 下常驻不自动消失：AI 截图节奏慢，4 秒一闪而过的提示容易漏看；点击才关闭
        if (DebugEnv.isDebug) return@LaunchedEffect
        val start = System.currentTimeMillis()
        while (running.value && System.currentTimeMillis() - start < countdownMillis) {
            remaining.value = countdownMillis - (System.currentTimeMillis() - start)
            kotlinx.coroutines.delay(16)
        }
        if (running.value) {
            running.value = false
            onDismiss()
        }
    }

    val timeProgress = (remaining.longValue.toFloat() / countdownMillis).coerceIn(0f, 1f)

    Box(
        modifier = Modifier.fillMaxSize().zIndex(20f),
        contentAlignment = Alignment.BottomCenter
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(initialOffsetY = { it / 4 }) +
                fadeIn(animationSpec = tween(250, easing = FastOutSlowInEasing)) +
                scaleIn(initialScale = 0.9f, animationSpec = tween(250, easing = FastOutSlowInEasing)),
            exit = slideOutVertically(targetOffsetY = { it / 4 }) +
                fadeOut(animationSpec = tween(200, easing = FastOutSlowInEasing)) +
                scaleOut(targetScale = 0.95f, animationSpec = tween(200, easing = FastOutSlowInEasing))
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 20.dp)
                    .clickable {
                        running.value = false
                        onDismiss()
                    },
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF1C1C1E).copy(alpha = 0.85f),
                tonalElevation = 6.dp
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = notice?.text.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.92f),
                            modifier = Modifier.weight(1f)
                        )
                        val actionLabel = notice?.actionLabel
                        if (!actionLabel.isNullOrBlank()) {
                            Spacer(modifier = Modifier.width(8.dp))
                            TextButton(
                                onClick = {
                                    running.value = false
                                    onAction()
                                    onDismiss()
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = actionLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White.copy(alpha = 0.85f)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    val progress = notice?.progress
                    if (progress != null) {
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                            color = Color.White.copy(alpha = 0.5f),
                            trackColor = Color.Transparent
                        )
                    } else {
                        // 不确定进度：画一条滚动条，告诉用户"还在跑"，别以为卡死。
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                            color = Color.White.copy(alpha = 0.5f),
                            trackColor = Color.Transparent
                        )
                    }
                    // 需要时也可显示倒计时进度（release 下让用户知道还有多久消失）。
                    // 目前主进度条已够用；倒计时只驱动自动消失，不再单独画一条，避免两条进度条混淆。
                    @Suppress("UNUSED_EXPRESSION")
                    timeProgress
                }
            }
        }
    }
}
