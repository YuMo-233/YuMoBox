package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.ui.components.progress.LinearProgress
import com.example.yumoflatimagemanager.ui.components.progress.ProgressHeight
import com.example.yumoflatimagemanager.ui.components.progress.ProgressLabelPlacement
import com.example.yumoflatimagemanager.ui.components.progress.ProgressStatus
import com.example.yumoflatimagemanager.ui.components.progress.progressColorsFor
import com.example.yumoflatimagemanager.ui.theme.Spacing

/**
 * 滚动位置进度条：列表滚到哪，顶部细线就走到哪。
 *
 * 这里只做"位置指示"这一件事，视觉与动画全部复用
 * [com.example.yumoflatimagemanager.ui.components.progress.LinearProgress] 的细档（3dp 圆角 + 轻底），
 * 不再自己拼两条 Box（旧实现是纯色直角方块，无圆角、无轨道层次）。
 *
 * @param scrollProgress 0..1 的滚动位置比例。
 * @param color 已废弃：颜色统一由主题派生，仅为兼容旧调用保留。
 * @param backgroundColor 已废弃：同上。
 * @param height 已废弃：高度走 ProgressHeight 阶梯，仅为兼容旧调用保留。
 */
@Composable
fun ScrollProgressBar(
    scrollProgress: Float,
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER") color: Color = MaterialTheme.colorScheme.primary,
    @Suppress("UNUSED_PARAMETER") backgroundColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    @Suppress("UNUSED_PARAMETER") height: Dp = 3.dp,
    horizontalPadding: Dp = Spacing.lg,
    enabled: Boolean = true,
) {
    if (!enabled) return
    Box(modifier = modifier.fillMaxWidth().padding(horizontal = horizontalPadding)) {
        LinearProgress(
            progress = scrollProgress,
            height = ProgressHeight.Thin,
            colors = progressColorsFor(ProgressStatus.Active),
            labelPlacement = ProgressLabelPlacement.None,
        )
    }
}
