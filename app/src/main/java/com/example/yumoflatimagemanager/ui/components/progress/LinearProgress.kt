package com.example.yumoflatimagemanager.ui.components.progress

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * 统一线性进度条（determinate）。
 *
 * 视觉配方（三家共性，见报告 token 表）：
 * 1. **圆角全通**：轨道与填充都是高度一半的圆角端点（M3 `shape=full`、AntD Mobile `radius=track-width`）；
 * 2. **轻底**：轨道 = 背景叠 10% 墨色，不是纯灰块，暗色下也不会发光（WeUI `bgColorDefault` / Fluent `colorNeutralBackground6`）；
 * 3. **主色填充 + 极轻渐变**：填充用品牌主色按 WCAG 压到达标，尾部往白推 10%~18% 做一点高光层次，不花；
 * 4. **不动满宽粗条**：高度走 [ProgressHeight] 阶梯，调用方不该再自己 `.height(8.dp)`。
 *
 * @param progress 0..1，超出范围会被夹住；显示值见 [ProgressMetrics.percentValue]。
 * @param height 高度阶梯，默认 [ProgressHeight.Standard]（4dp）。
 * @param status 业务状态；失败必须配图标（用 [ProgressRow] 时自动带）。
 * @param colors 颜色；默认按 [status] 从主题派生。
 * @param labelPlacement 百分比摆放方式；[ProgressLabelPlacement.Trailing] 时用 labelLarge（14sp）+ tabular 数字。
 * @param fadeOutOnComplete 完成态是否「短暂 100% 再淡出」。行内进度（[ProgressRow]）用 true，常驻面板用 false。
 */
@Composable
fun LinearProgress(
    progress: Float,
    modifier: Modifier = Modifier,
    height: ProgressHeight = ProgressHeight.Standard,
    status: ProgressStatus = ProgressStatus.Active,
    colors: ProgressColors = progressColorsFor(status),
    labelPlacement: ProgressLabelPlacement = ProgressLabelPlacement.None,
    contentDescription: String? = null,
    fadeOutOnComplete: Boolean = false,
) {
    val motionEnabled = progressMotionEnabled()
    val target = ProgressMetrics.fillFraction(progress)
    val animated by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(ProgressMetrics.ChangeDurationMillis, easing = ProgressMotion.Easing),
        label = "linearProgressFill",
    )
    // 减少动效：不补间，直接到目标值。
    val fill = if (motionEnabled) animated else target

    // 完成态：先满格保持，再线性淡出（时长与曲线来自 ProgressMetrics，纯函数可单测）。
    var fadeAlpha by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(status, fadeOutOnComplete) {
        fadeAlpha = 1f
        if (status != ProgressStatus.Completed || !fadeOutOnComplete) return@LaunchedEffect
        if (!motionEnabled) return@LaunchedEffect
        val start = withFrameMillis { it }
        while (true) {
            val now = withFrameMillis { it }
            fadeAlpha = ProgressMetrics.completionAlpha(now - start)
            if (fadeAlpha <= 0f) break
        }
    }

    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(height.value)
                .alpha(fadeAlpha)
                .progressSemantics(progress, status, contentDescription)
        ) {
            drawLinearTrack(height = size.height, colors = colors)
            drawLinearFill(
                fraction = fill,
                height = size.height,
                colors = colors,
            )
        }
        if (labelPlacement == ProgressLabelPlacement.Trailing) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = ProgressMetrics.percentText(progress),
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = percentColor(status, colors),
                textAlign = TextAlign.End,
                // 固定最小宽度 + 等宽数字：42% → 100% 时不推动整行布局（"不跳动"）。
                modifier = Modifier.widthIn(min = 44.dp).clearAndSetSemantics { },
            )
        }
    }
}

/**
 * 统一线性进度条（indeterminate）。
 *
 * 匀速推进的单段（宽度 [ProgressMetrics.IndeterminateSegmentFraction]），
 * 不用 M3 的双段波浪：双段在这个项目的列表/对话框尺度上容易被看成"两个东西在跑"。
 * 系统要求减少动效时退化为**静态条纹**（固定 10% 处的一段），不再位移。
 */
@Composable
fun LinearProgressIndeterminate(
    modifier: Modifier = Modifier,
    height: ProgressHeight = ProgressHeight.Standard,
    colors: ProgressColors = progressColorsFor(ProgressStatus.Active),
    contentDescription: String? = null,
) {
    val motionEnabled = progressMotionEnabled()
    val transition = rememberInfiniteTransition(label = "linearProgressIndeterminate")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(ProgressMetrics.IndeterminatePeriodMillis, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "linearProgressPhase",
    )
    val startFraction = if (motionEnabled) {
        // 段从 -段宽 滑到 1.0，视觉上是匀速穿过整条轨道。
        -ProgressMetrics.IndeterminateSegmentFraction + phase * (1f + ProgressMetrics.IndeterminateSegmentFraction)
    } else {
        ProgressMetrics.staticIndeterminateStart()
    }

    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(height.value)
                .indeterminateProgressSemantics(contentDescription)
        ) {
            drawLinearTrack(height = size.height, colors = colors)
            drawLinearFill(
                fraction = ProgressMetrics.IndeterminateSegmentFraction,
                height = size.height,
                colors = colors,
                startFraction = startFraction,
            )
        }
    }
}

/** 轨道：全圆角底条。 */
internal fun DrawScope.drawLinearTrack(height: Float, colors: ProgressColors) {
    val radius = height / 2f
    drawRoundRect(
        color = colors.track,
        size = Size(size.width, height),
        cornerRadius = CornerRadius(radius, radius),
    )
}

/**
 * 填充：全圆角主色条 + 极轻横向渐变。
 *
 * @param startFraction 左端起点比例（indeterminate 用；determinate 恒为 0）。
 */
internal fun DrawScope.drawLinearFill(
    fraction: Float,
    height: Float,
    colors: ProgressColors,
    startFraction: Float = 0f,
) {
    val radius = height / 2f
    val left = size.width * startFraction
    val width = size.width * fraction
    if (width <= 0f) return
    // 段被滑出轨道时裁掉越界部分，避免在边缘画出一条不该出现的横线。
    val clippedLeft = maxOf(left, 0f)
    val clippedRight = minOf(left + width, size.width)
    val drawWidth = clippedRight - clippedLeft
    if (drawWidth <= 0f) return
    val brushStart = left
    val brushEnd = maxOf(left + width, brushStart + 1f)
    drawRoundRect(
        brush = Brush.horizontalGradient(
            colors = listOf(colors.fill, colors.fillEnd),
            startX = brushStart,
            endX = brushEnd,
        ),
        topLeft = Offset(clippedLeft, 0f),
        size = Size(drawWidth, height),
        cornerRadius = CornerRadius(radius, radius),
    )
}

/** 百分比文案颜色：失败/完成/暂停各有语义色，正常态用辅助文字色（对比度实测 5.24:1 / 8.36:1）。 */
internal fun percentColor(status: ProgressStatus, colors: ProgressColors): Color = when (status) {
    ProgressStatus.Active -> colors.label
    ProgressStatus.Paused -> colors.paused
    ProgressStatus.Failed -> colors.failed
    ProgressStatus.Completed -> colors.completed
}
