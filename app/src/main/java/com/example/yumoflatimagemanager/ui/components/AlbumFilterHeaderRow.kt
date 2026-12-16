package com.example.yumoflatimagemanager.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
