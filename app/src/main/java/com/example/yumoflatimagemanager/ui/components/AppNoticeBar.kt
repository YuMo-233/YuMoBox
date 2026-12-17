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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

/**
 * 全应用**唯一**提示条（把原 `MainActivity` 自绘的 ReferenceSnackbar/UndoSnackbar 收敛成一个）。
 *
 * 形态：深色圆角卡，底部居中浮起；文字 + 进度条 + 可选动作按钮；点整条即关闭。
 * 进度条含义随提示类型变：带业务进度（如需接/下载的百分比）时画业务进度，
 * 只有文字时画**倒计时**（还剩多久自动消失，白条从满走到空）。
 * 自动消失时长见 [NoticeDurations]（debug 30 秒 / release 6 秒），同时也是撤回窗口。
 *
 * 调用方只需 [com.example.yumoflatimagemanager.ui.components.AppMessageBus]，不直接用它。
 */
@Composable
fun AppNoticeBarHost(
    notice: AppMessageBus.Notice?,
    /** 倒计时到期自动消失（不是用户主动关掉，不登记抑制）。 */
    onTimeout: () -> Unit,
    /** 用户点击提示条本体关掉（主动，可能登记同操作链抑制）。 */
    onUserDismiss: () -> Unit,
    /** 用户点击动作按钮（如"撤回"）；调用方负责触发动作并清空提示。 */
    onAction: () -> Unit,
    /**
     * 仅供截图基线：固定倒计时进度。倒计时进度用 [System.currentTimeMillis] 计算，
     * 录基线时会因机器快慢差出几像素而假红，因此基线测试传固定值绕过墙钟。
     * 生产调用一律不传（null = 真实倒计时）。
     */
    timeProgressOverride: Float? = null
) {
    val countdownMillis = NoticeDurations.countdownMillis
    val running = remember { mutableStateOf(true) }
    val remaining = remember { mutableLongStateOf(countdownMillis) }
    val visible = notice != null

    // 每条新提示（id 变化）都重置倒计时。
    LaunchedEffect(notice?.id) {
        if (notice == null) return@LaunchedEffect
        running.value = true
        remaining.value = countdownMillis
        val start = System.currentTimeMillis()
        while (running.value && System.currentTimeMillis() - start < countdownMillis) {
            remaining.value = countdownMillis - (System.currentTimeMillis() - start)
            kotlinx.coroutines.delay(16)
        }
        if (running.value) {
            running.value = false
            onTimeout()
        }
    }

    val timeProgress = timeProgressOverride
        ?: (remaining.longValue.toFloat() / countdownMillis).coerceIn(0f, 1f)

    Box(
        // zIndex 必须高于所有业务覆盖层（标签全屏页 300、相册编辑 1000），否则在标签抽屉里
        // 删标签弹的提示会被压在页面下方看不见；仍低于 debug 状态条（9997）。
        modifier = Modifier.fillMaxSize().zIndex(2000f),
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
                        onUserDismiss()
                    },
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF1C1C1E).copy(alpha = 0.85f),
                tonalElevation = 6.dp
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    // 固定行高：带"撤回"按钮与不带按钮、带进度与不带进度，四条路径高度一致，
                    // 不再出现"标签撤回弹窗比别人高"。
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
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
                            // 用可点击 Text 而非 TextButton：Material3 TextButton 自带
                            // defaultMinSize(minHeight = 40.dp)，contentPadding 压不下去，
                            // 会把整行从 ~20dp 撑到 40dp，导致带按钮的提示条比不带的明显更高。
                            Text(
                                text = actionLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        running.value = false
                                        onAction()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    val progress = notice?.progress
                    if (progress != null) {
                        // 有业务进度（接入/下载）：画确定的业务进度，用户看的是"任务完成多少"。
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                            color = Color.White.copy(alpha = 0.5f),
                            trackColor = Color.Transparent
                        )
                    } else {
                        // 无业务进度（普通成功/失败/撤回提示）：画**倒计时**，白条从满走到空，
                        // 用户一眼知道"还有多久这条提示会自己消失"。
                        LinearProgressIndicator(
                            progress = { timeProgress },
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                            color = Color.White.copy(alpha = 0.5f),
                            trackColor = Color.Transparent
                        )
                    }
                }
            }
        }
    }
}
