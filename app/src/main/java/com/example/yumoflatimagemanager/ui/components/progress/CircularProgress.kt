package com.example.yumoflatimagemanager.ui.components.progress

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 统一圆形进度条。
 *
 * 用在三处尺度：
 * - [ProgressSizes.CircularSmall] 16dp：卡片角标（缩略图右上角的"移动中"）；
 * - [ProgressSizes.CircularMedium] 24dp：行内状态位；
 * - [ProgressSizes.CircularLarge] 56dp：对话框主视觉。
 *
 * 圆头端点（StrokeCap.Round）+ 起笔 12 点方向（-90°），与 M3 circular 一致；
 * 轨道画满一圈，填充从 -90° 顺时针扫 sweep = 360 × progress。
 * 渐变刻意不加：圆形尺度小，加上去只会糊成一圈脏色。
 */
@Composable
fun CircularProgress(
    progress: Float,
    modifier: Modifier = Modifier,
    size: Dp = ProgressSizes.CircularMedium,
    strokeWidth: Dp = ProgressSizes.CircularStrokeMedium,
    status: ProgressStatus = ProgressStatus.Active,
    colors: ProgressColors = progressColorsFor(status),
    contentDescription: String? = null,
) {
    val motionEnabled = progressMotionEnabled()
    val target = ProgressMetrics.fillFraction(progress)
    val animated by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(ProgressMetrics.ChangeDurationMillis, easing = ProgressMotion.Easing),
        label = "circularProgressSweep",
    )
    val sweepFraction = if (motionEnabled) animated else target
    Canvas(
        modifier = modifier
            .size(size)
            .progressSemantics(progress, status, contentDescription)
    ) {
        drawCircularTrack(strokeWidth.toPx(), colors)
        drawCircularFill(sweepFraction, strokeWidth.toPx(), colors)
    }
}

/**
 * 不定长圆形进度（转圈）。
 *
 * 匀速自转 + 固定 270° 弧长：比"弧长伸缩"更安静，列表里一整屏转圈不会让人心烦。
 * 减少动效时画成固定 25% 的静态弧。
 */
@Composable
fun CircularProgressIndeterminate(
    modifier: Modifier = Modifier,
    size: Dp = ProgressSizes.CircularMedium,
    strokeWidth: Dp = ProgressSizes.CircularStrokeMedium,
    colors: ProgressColors = progressColorsFor(ProgressStatus.Active),
    contentDescription: String? = null,
) {
    val motionEnabled = progressMotionEnabled()
    val transition = rememberInfiniteTransition(label = "circularProgressIndeterminate")
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "circularProgressRotation",
    )
    Canvas(
        modifier = modifier
            .size(size)
            .indeterminateProgressSemantics(contentDescription)
    ) {
        drawCircularTrack(strokeWidth.toPx(), colors)
        val stroke = strokeWidth.toPx()
        // 用 DrawScope 自己的尺寸（Canvas 已由 modifier 钉成 Dp 尺寸），显式 this. 避免与外层 Dp 参数同名互遮。
        val diameter = this.size.minDimension - stroke
        val topLeft = Offset(stroke / 2f, stroke / 2f)
        val arcSize = Size(diameter, diameter)
        if (motionEnabled) {
            drawArc(
                color = colors.fill,
                startAngle = rotation - 90f,
                sweepAngle = 270f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        } else {
            drawArc(
                color = colors.fill,
                startAngle = -90f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCircularTrack(
    stroke: Float,
    colors: ProgressColors,
) {
    val diameter = size.minDimension - stroke
    drawArc(
        color = colors.track,
        startAngle = 0f,
        sweepAngle = 360f,
        useCenter = false,
        topLeft = Offset(stroke / 2f, stroke / 2f),
        size = Size(diameter, diameter),
        style = Stroke(width = stroke, cap = StrokeCap.Round),
    )
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCircularFill(
    fraction: Float,
    stroke: Float,
    colors: ProgressColors,
) {
    if (fraction <= 0f) return
    val diameter = size.minDimension - stroke
    drawArc(
        color = colors.fill,
        startAngle = -90f,
        sweepAngle = 360f * fraction.coerceIn(0f, 1f),
        useCenter = false,
        topLeft = Offset(stroke / 2f, stroke / 2f),
        size = Size(diameter, diameter),
        style = Stroke(width = stroke, cap = StrokeCap.Round),
    )
}
