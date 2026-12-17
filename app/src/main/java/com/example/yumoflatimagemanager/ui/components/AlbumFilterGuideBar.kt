package com.example.yumoflatimagemanager.ui.components

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.ui.screens.CustomAlbumFilter
import com.example.yumoflatimagemanager.ui.theme.Sizes
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.ui.theme.Stroke
import kotlinx.coroutines.delay

/**
 * 当前是否处于「减少动效」模式：系统动画倍率被用户设为 0 时为 true。
 *
 * 判定只读系统设置，无副作用；[Composable] 内调用，结果会被记住。
 */
@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        val scale = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        )
        // 系统动画倍率为 0 → 用户要求静态、无位移/脉冲。
        scale == 0f
    }
}

/**
 * 相册筛选引导条（列表末尾的提示卡）。
 *
 * 它是相册列表内容的**最后一项**（由 [AlbumsScreen] 在网格末尾渲染），不是贴屏底的浮层：
 * 用户翻到列表末尾才看得到它。卡片按 ui-design-system 大厂规范分层（surfaceContainerHigh 卡 +
 * 描边）、颜色角色化（信息徽章用 secondaryContainer / onSecondaryContainer，**不是错误红**）、
 * 圆角与间距走 token。
 *
 * 点击反馈为「先闪一下、再慢慢变淡」：[exiting] 为 true 时先做强调脉冲（[AlbumFilterGuideExitTiming.flashAlpha]），
 * 再整体缓出（[AlbumFilterGuideExitTiming.fadeAlpha]）；减少动效（[reduceMotion]）时退化为静态，不闪不抖。
 *
 * @param state 当前筛选态，文案与可见性由 [AlbumFilterGuide] 统一给口径。
 * @param hiddenCount 被隐藏的相册数。
 * @param onShowAll 点击「显示全部」。
 * @param exiting 是否正在播放「先闪后淡」的退出动画。
 */
@Composable
fun AlbumFilterGuideBar(
    state: CustomAlbumFilter,
    hiddenCount: Int,
    onShowAll: () -> Unit,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = rememberReduceMotion(),
    exiting: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val message = remember(state, hiddenCount) { AlbumFilterGuide.message(state, hiddenCount) }
    // 未筛选（ALL）时不渲染：真实页面由网格只在筛选态渲染这一项；这里同样兜底，避免空文案卡占位。
    if (!AlbumFilterGuide.isVisible(state)) {
        Box(modifier)
        return
    }

    // 「先闪后淡」进度：0 → TOTAL_MILLIS。exiting 开始后从 0 跑到 TOTAL_MILLIS；
    // reduceMotion 时退化为静态：直接跳到静态窗口结束，不闪不抖。
    val progress = remember { Animatable(0f) }
    LaunchedEffect(exiting, reduceMotion) {
        if (!exiting) {
            progress.snapTo(0f)
            return@LaunchedEffect
        }
        if (reduceMotion) {
            // 退化为静态：窗口内 [0, STATIC_MILLIS] 保持恒定透明度，不闪不抖。
            progress.snapTo(0f)
            delay(AlbumFilterGuideExitTiming.STATIC_MILLIS)
            progress.snapTo((AlbumFilterGuideExitTiming.STATIC_MILLIS + 1).toFloat())
        } else {
            progress.snapTo(0f)
            progress.animateTo(
                targetValue = AlbumFilterGuideExitTiming.TOTAL_MILLIS.toFloat(),
                animationSpec = tween(
                    durationMillis = AlbumFilterGuideExitTiming.TOTAL_MILLIS.toInt(),
                    easing = LinearEasing,
                ),
            )
        }
    }
    val elapsed = progress.value.toLong()

    // 闪（强调脉冲描边）与淡（整体 alpha）互不重叠：闪在淡之前，闪的峰值 > 淡出起始值。
    val flashAlpha = if (exiting && !reduceMotion) AlbumFilterGuideExitTiming.flashAlpha(elapsed) else 0f
    val staticAlpha = if (exiting && reduceMotion) AlbumFilterGuideExitTiming.staticAlpha(elapsed) else 0f
    val accentAlpha = flashAlpha.coerceAtLeast(staticAlpha)
    val accentWidth = if (reduceMotion) AlbumFilterGuideExitTiming.STATIC_WIDTH_DP else AlbumFilterGuideExitTiming.FLASH_WIDTH_DP
    val contentAlpha = if (exiting) AlbumFilterGuideExitTiming.fadeAlpha(elapsed) else 1f

    Surface(
        color = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        shape = RoundedCornerShape(AlbumFilterGuideBarCornerRadiusDp.dp),
        border = BorderStroke(Stroke.hairline, scheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = AlbumFilterGuideBarHeightDp.dp)
            .alpha(contentAlpha)
            .then(
                if (accentAlpha > 0f) {
                    Modifier.border(
                        border = BorderStroke(
                            accentWidth.dp,
                            scheme.primary.copy(alpha = accentAlpha),
                        ),
                        shape = RoundedCornerShape(AlbumFilterGuideBarCornerRadiusDp.dp),
                    )
                } else {
                    Modifier
                }
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start,
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                    stateDescription = message
                }
                .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        ) {
            // 信息语义徽章：secondaryContainer / onSecondaryContainer，角色化、对比达标（非错误红）。
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(scheme.secondaryContainer),
            ) {
                Icon(
                    imageVector = Icons.Filled.FilterAlt,
                    contentDescription = null,
                    tint = scheme.onSecondaryContainer,
                    modifier = Modifier.size(Sizes.iconMd),
                )
            }
            Spacer(Modifier.width(Spacing.md))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(Spacing.md))
            Button(
                onClick = onShowAll,
                contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.sm),
                modifier = Modifier.heightIn(min = Sizes.touchMin),
            ) {
                Text(
                    text = AlbumFilterGuide.SHOW_ALL_LABEL,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
