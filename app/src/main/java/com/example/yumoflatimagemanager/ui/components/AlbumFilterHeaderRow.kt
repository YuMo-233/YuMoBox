package com.example.yumoflatimagemanager.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Brush
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.ui.screens.CustomAlbumFilter
import com.example.yumoflatimagemanager.utils.TagFlashTiming

/** 回位闪光总时长：扫过（[TagFlashTiming.SWEEP_MILLIS]）+ 描边淡出（[TagFlashTiming.DISPLAY_MILLIS]）。 */
private val AlbumFilterRowFlashMillis: Long =
    TagFlashTiming.SWEEP_MILLIS + TagFlashTiming.DISPLAY_MILLIS

/**
 * 主页「我的相册」标题行（三态筛选开关，Item 344 起在 AlbumsScreen 内联，Item 354 抽出成组件）。
 *
 * Item 451：开关回退到 529a0e9 之前的「景深标题字」版式——「我的相册 / 云相册」用 [DepthTitleText]
 * 做 1.16/0.82 的 spring 缩放，不再用筛选 chip。
 *
 * Item 454：回位闪光改为与标签编辑一致的整格闪光（复用 [TagFlashOverlay] 与 [TagFlashTiming]）：
 * 满格染色 → 中心软边圆向外扩 → 收束成描边 → 描边淡出，一次且只播一遍。
 */
@Composable
fun AlbumFilterHeaderRow(
    state: CustomAlbumFilter,
    hasCloudAlbum: Boolean,
    showToggleHint: Boolean,
    flashCount: Int,
    showFilterHint: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = rememberReduceMotion(),
) {
    val flashing = flashCount > 0
    // 回位闪光时钟：flashCount 递增时从头播一遍标签编辑同款的整格闪光（扫过 + 描边淡出）。
    val flashClock = remember { Animatable(0f) }
    LaunchedEffect(flashCount, reduceMotion) {
        if (flashCount <= 0) {
            flashClock.snapTo(0f)
            return@LaunchedEffect
        }
        flashClock.snapTo(0f)
        if (reduceMotion) {
            // 减少动效：不闪，直接停在收束态（无染色、无描边）。
            flashClock.snapTo(AlbumFilterRowFlashMillis.toFloat())
        } else {
            flashClock.animateTo(
                targetValue = AlbumFilterRowFlashMillis.toFloat(),
                animationSpec = tween(AlbumFilterRowFlashMillis.toInt(), easing = LinearEasing),
            )
        }
    }
    val flashElapsed = flashClock.value.toLong()
    val flashSweep = TagFlashOverlay.sweepFraction(flashElapsed)
    val flashBorderColor = if (flashing) {
        MaterialTheme.colorScheme.primary.copy(alpha = TagFlashOverlay.borderAlpha(flashElapsed))
    } else {
        null
    }
    Box(
        modifier = modifier
            .then(if (hasCloudAlbum) Modifier.clickable(onClick = onToggle) else Modifier)
            .semantics {
                // 只在闪光进行中播报一次位置提示（liveRegion 常驻不会重复播）。
                if (flashing && showFilterHint) {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = "筛选开关就在这里，点击可切换相册筛选"
                }
            }
            // 内容先画、闪光后画：染色层盖在标题上，中心软边圆把标题透出来，最后只留一圈描边。
            .drawWithContent {
                drawContent()
                val w = size.width.toFloat()
                val h = size.height.toFloat()
                if (flashing && flashSweep < 1f) {
                    val stainColor = MaterialTheme.colorScheme.primary
                    val maxRadius = TagFlashOverlay.halfDiagonal(w, h)
                    val softEdge = TagFlashOverlay.softEdgeWidth(w, h)
                    val circle = TagFlashOverlay.circleRadius(flashSweep, maxRadius, softEdge)
                    val stops = TagFlashOverlay.stainGradientStops(circle, maxRadius, softEdge)
                    val colorStops = Array(stops.size / 2) { i ->
                        stops[i * 2] to stainColor.copy(alpha = stops[i * 2 + 1])
                    }
                    drawRect(
                        brush = Brush.radialGradient(
                            *colorStops,
                            center = center,
                            radius = maxRadius,
                            tileMode = TileMode.Clamp
                        )
                    )
                }
                if (flashBorderColor != null) {
                    val strokeW = 3.dp.toPx()
                    drawRect(
                        color = flashBorderColor,
                        topLeft = Offset(strokeW / 2f, strokeW / 2f),
                        size = Size((w - strokeW).coerceAtLeast(0f), (h - strokeW).coerceAtLeast(0f)),
                        style = Stroke(width = strokeW),
                    )
                }
            }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            if (!hasCloudAlbum) {
                // 无云相册：标题保持现样式（单段「我的相册」，onSurfaceVariant 灰）。
                Text(
                    text = "我的相册",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium,
                )
            } else {
                // 三态过滤：整行可点循环 ALL→LOCAL→CLOUD。
                // 选中段（当前过滤包含的那段）用主文字色、未选中段用次要文字色；远近另用字号区分：
                // 启用段大（贴近屏幕）、关闭段小（远离屏幕），切换时 spring 回弹。
                val onColor = MaterialTheme.colorScheme.onSurface
                val offColor = MaterialTheme.colorScheme.onSurfaceVariant
                val titleStyle = MaterialTheme.typography.titleSmall
                val strongOn = state == CustomAlbumFilter.ALL || state == CustomAlbumFilter.LOCAL
                val strongCloud = state == CustomAlbumFilter.ALL || state == CustomAlbumFilter.CLOUD
                // 都开启 = 默认大小(1.0)；只有一个开启时，开启的那个放大突出(1.16)，另一个缩小。
                val onlyOne = state != CustomAlbumFilter.ALL
                val onScale = if (onlyOne && strongOn) 1.16f else if (strongOn) 1f else 0.82f
                val cloudScale = if (onlyOne && strongCloud) 1.16f else if (strongCloud) 1f else 0.82f
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    DepthTitleText(
                        "我的相册", onScale, titleStyle,
                        if (strongOn) onColor else offColor,
                    )
                    // 斜杠只作分隔，恒用次要色，不参与选中态。
                    DepthTitleText("/", 0.76f, titleStyle, offColor)
                    DepthTitleText(
                        "云相册", cloudScale, titleStyle,
                        if (strongCloud) onColor else offColor,
                    )
                    // 可点暗示：轻量 ⇄ 图标，仅在头几次点击前出现；不显示时不占位。
                    if (showToggleHint) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Filled.SwapHoriz,
                            contentDescription = "点击切换相册筛选",
                            tint = offColor,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    // 位置提示（D4）：闪光不只靠颜色，配一句「筛选开关」把眼睛引到这一行；闪光结束即收回、不占位。
                    if (showFilterHint) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "筛选开关",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 景深标题字（原 AlbumsScreen 私有实现，随筛选行一起搬入，行为不变）。 */
@Composable
internal fun DepthTitleText(
    label: String,
    targetScale: Float,
    baseStyle: TextStyle,
    color: Color,
) {
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "depthTitleScale",
    )
    val reserve = ((scale - 1f).coerceAtLeast(0f) * 30f).dp
    Text(
        text = label,
        color = color,
        style = baseStyle,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier
            .padding(horizontal = reserve)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
    )
}
