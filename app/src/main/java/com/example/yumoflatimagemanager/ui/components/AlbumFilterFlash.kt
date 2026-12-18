package com.example.yumoflatimagemanager.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.ui.theme.Radius
import kotlinx.coroutines.delay

/**
 * 筛选行的「强调色描边脉冲」（Item 354）。
 *
 * 为什么是描边而不是背景闪：筛选行本身是标题行，背景一闪会把标题字吞掉；描边只在行外沿走，
 * 文案始终可读。flashCount 由页面在「滚回筛选行」到位后 +1，本 modifier 监听到递增就放一遍脉冲。
 *
 * 形状与时长全部取自 [AlbumFilterFlashTiming]（纯逻辑，可单测）：
 * 2 次 × 120ms = 240ms < 1s；[reduceMotion] 时不闪，退化为静态描边停留 [AlbumFilterFlashTiming.STATIC_MILLIS]。
 * 颜色只走主强调，不用错误红——被筛掉不是错误。
 */
fun Modifier.albumFilterFlash(
    flashCount: Int,
    accentColor: Color,
    reduceMotion: Boolean = false,
): Modifier = composed {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(flashCount, reduceMotion) {
        if (flashCount <= 0) {
            progress.snapTo(0f)
            return@LaunchedEffect
        }
        if (reduceMotion) {
            // 减少动效：不闪，静态描边亮一次即收。
            progress.snapTo(1f)
            delay(AlbumFilterFlashTiming.STATIC_MILLIS)
            progress.snapTo(0f)
        } else {
            progress.snapTo(0f)
            progress.animateTo(
                targetValue = AlbumFilterFlashTiming.TOTAL_MILLIS.toFloat(),
                animationSpec = tween(
                    durationMillis = AlbumFilterFlashTiming.TOTAL_MILLIS.toInt(),
                    easing = LinearEasing,
                ),
            )
            progress.snapTo(0f)
        }
    }
    val elapsed = progress.value.toLong()
    val alpha = if (reduceMotion) {
        AlbumFilterFlashTiming.staticAlpha() * if (elapsed > 0L) 1f else 0f
    } else {
        AlbumFilterFlashTiming.pulseAlpha(elapsed)
    }
    val width = if (reduceMotion) {
        AlbumFilterFlashTiming.STATIC_WIDTH_DP
    } else {
        AlbumFilterFlashTiming.PULSE_WIDTH_DP
    }
    if (alpha <= 0f) {
        this
    } else {
        this.border(
            border = BorderStroke(width.dp, accentColor.copy(alpha = alpha)),
            // Item 385：圆角跟设计系统档位走（不另立常量）。
            shape = RoundedCornerShape(Radius.lg),
        )
    }
}
