package com.example.yumoflatimagemanager.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import com.example.yumoflatimagemanager.ui.theme.Radius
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.ui.screens.CustomAlbumFilter

/**
 * 主页「我的相册」标题行（三态筛选开关，Item 344 起在 AlbumsScreen 内联，Item 354 抽出成组件）。
 *
 * 抽出来的唯一目的是让「回位闪光」的静态描边态能被 Roborazzi 单独拍到，
 * 行为、位置、配色与抽出前**逐字一致**（D3：不为好看藏状态、不动位置）。
 *
 * 点击整行 = 切下一态（ALL→LOCAL→CLOUD→ALL），是否可点由 [hasCloudAlbum] 决定；
 * 闪光只在 [flashCount] 递增时出现一次（见 [albumFilterFlash]），并额外给一处文字位置提示，
 * 不让「就是这个按钮」只靠颜色表达（D4）。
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
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .then(
                if (flashing) {
                    Modifier
                        .semantics {
                            // 只在闪光进行中播报一次位置提示（liveRegion 常驻不会重复播）。
                            if (showFilterHint) {
                                liveRegion = LiveRegionMode.Polite
                                contentDescription = "筛选开关就在这里，点击可切换相册筛选"
                            }
                        }
                        .albumFilterFlash(
                            flashCount = flashCount,
                            accentColor = MaterialTheme.colorScheme.primary,
                            reduceMotion = reduceMotion,
                        )
                } else {
                    Modifier
                }
            )
            .then(if (hasCloudAlbum) Modifier.clickable(onClick = onToggle) else Modifier)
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
            // 三态筛选（Item 377 阶段 3）：ui-design-system chips 样式——单行横滑、高 32dp、圆角 8dp、间距 8dp。
            // 选中 = secondary-container 填充无边框 + on-secondary-container 文字；
            // 未选 = outline 1px 描边 + on-surface-variant 文字。label 14sp / 20sp / Medium。
            val strongOn = state == CustomAlbumFilter.ALL || state == CustomAlbumFilter.LOCAL
            val strongCloud = state == CustomAlbumFilter.ALL || state == CustomAlbumFilter.CLOUD
            val offColor = MaterialTheme.colorScheme.onSurfaceVariant
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                AlbumFilterChip(
                    text = "我的相册",
                    selected = strongOn,
                    onClick = onToggle,
                    modifier = Modifier.testTag("album_filter_chip_local"),
                )
                AlbumFilterChip(
                    text = "云相册",
                    selected = strongCloud,
                    onClick = onToggle,
                    modifier = Modifier.testTag("album_filter_chip_cloud"),
                )
                // 可点暗示：轻量 ⇄ 图标，仅在头几次点击前出现；不显示时不占位。
                if (showToggleHint) {
                    Icon(
                        imageVector = Icons.Filled.SwapHoriz,
                        contentDescription = "点击切换相册筛选",
                        tint = offColor,
                        modifier = Modifier.size(14.dp),
                    )
                }
                // 位置提示（D4）：闪光不只靠颜色，配一句「筛选开关」把眼睛引到这一行。
                if (showFilterHint) {
                    Text(
                        text = "筛选开关",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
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


/**
 * 筛选 chips（Item 377 阶段 3）：高 32dp / 圆角 8dp（ui-design-system J2）。
 * 选中 = secondary-container 填充无边框、on-secondary-container 文字；
 * 未选 = outline 1px 描边、on-surface-variant 文字；label 14sp / 20sp / Medium。
 * 整行仍可点切下一态（ALL→LOCAL→CLOUD→ALL），最小触摸高度由行整体兜底。
 */
@Composable
private fun AlbumFilterChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(32.dp)
            .clip(RoundedCornerShape(Radius.sm))
            .background(if (selected) scheme.secondaryContainer else scheme.surface)
            .then(
                if (selected) Modifier
                else Modifier.border(1.dp, scheme.outline, RoundedCornerShape(Radius.sm))
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}
