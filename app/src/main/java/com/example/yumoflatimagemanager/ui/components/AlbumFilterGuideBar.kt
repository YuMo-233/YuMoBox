package com.example.yumoflatimagemanager.ui.components

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.ui.screens.CustomAlbumFilter
import com.example.yumoflatimagemanager.ui.theme.Radius
import com.example.yumoflatimagemanager.ui.theme.Sizes
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.ui.theme.Stroke

/** 图标徽章容器的固有尺寸（组件个别尺寸，不进 Spacing 档位）。 */
private const val GuideBadgeDp = 40

/**
 * 「仅本地 / 仅云端」筛选态下、相册列表**末尾**的引导条卡片（Item 385）。
 *
 * 形态：它是相册列表内容的**最后一项**，由 [com.example.yumoflatimagemanager.ui.screens.AlbumsScreen]
 * 作为网格最后一个 item 渲染，**不是贴在屏幕底部的浮层**，也不再叠在网格内容之上。
 *
 * 样式依据 ui-design-system：
 *  - A1 / A2：颜色角色化——背景用容器层 surfaceContainerHigh，图标徽章用 primaryContainer +
 *    onPrimaryContainer，「显示全部」用 tonal 主操作，强调走 primary，全程没有错误红（这本来就不是错误状态）；
 *  - B1 / B3：暗色分层靠亮度差 + 1px 描边，列表内不抬 elevation（浮起阴影在暗色下几乎无效）；
 *  - B5：标题 onSurface、次行 onSurfaceVariant，按三级文字分级；
 *  - C3：信息语义走主强调，语义色固定，不用珊瑚红；
 *  - D1：按钮最小可点区由 M3 的 minimumInteractiveComponentSize 保证 ≥48dp，卡片最小高度 72dp；
 *  - E4 / E5：卡片圆角 Radius.lg、描边 1px 低对比，圆角档位全屏统一；
 *  - F2：按卡片语义组织密度（图标 + 两层文字 + 主操作），不做低密度堆叠。
 *
 * 交互（要求 4）：点击「显示全部」后**先强调脉冲（闪一下），再慢慢淡出**，时序由 [AlbumFilterGuideDismiss]
 * 纯算，本文件只负责把时序里的不透明度 / 强调强度画出来；[reduceMotion] 为真时退化为静态，不闪不抖（D5 回退）。
 */
@Composable
fun AlbumFilterGuideBar(
    state: CustomAlbumFilter,
    hiddenCount: Int,
    onShowAll: () -> Unit,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    // 未筛选（ALL）时整体不渲染：不留占位、不占语义树（要求 1 / 可见性判据）。
    if (!AlbumFilterGuide.isVisible(state)) return

    val titleText = AlbumFilterGuide.title(state)
    val supportingText = AlbumFilterGuide.supporting(state, hiddenCount)

    var dismissing by remember { mutableStateOf(false) }
    val enterProgress = remember { Animatable(1f) }
    val dismissProgress = remember { Animatable(0f) }
    var entered by remember { mutableStateOf(false) }

    // 进场淡入：进入筛选态时从 0 淡到 1，时长取 ANIM_MILLIS（D5 的 80~150ms）。
    // 只在本条**首次出现**时淡入一次；LOCAL↔CLOUD 之间切换时不重复淡入（避免每切一态就闪一下）。
    LaunchedEffect(state) {
        if (!AlbumFilterGuide.isVisible(state) || entered) return@LaunchedEffect
        entered = true
        enterProgress.snapTo(0f)
        enterProgress.animateTo(1f, tween(AlbumFilterGuide.ANIM_MILLIS, easing = LinearEasing))
    }

    // 退场：先强调脉冲（闪一下）再慢淡出（[AlbumFilterGuideDismiss]），结束才回调 [onShowAll]。
    LaunchedEffect(dismissing) {
        if (!dismissing) return@LaunchedEffect
        if (reduceMotion) {
            // 减少动效：不闪不抖，立即结束。
            onShowAll()
            return@LaunchedEffect
        }
        dismissProgress.snapTo(0f)
        dismissProgress.animateTo(
            AlbumFilterGuideDismiss.TOTAL_MILLIS.toFloat(),
            tween(AlbumFilterGuideDismiss.TOTAL_MILLIS.toInt(), easing = LinearEasing),
        )
        onShowAll()
    }

    val dismissElapsed = if (dismissing) dismissProgress.value.toLong() else 0L
    val cardAlpha = if (dismissing) {
        if (reduceMotion) 1f else AlbumFilterGuideDismiss.alphaAt(dismissElapsed)
    } else {
        if (reduceMotion) 1f else enterProgress.value
    }
    val emphasis = if (dismissing && !reduceMotion) AlbumFilterGuideDismiss.emphasisAt(dismissElapsed) else 0f

    val colors = MaterialTheme.colorScheme
    val blocking = dismissing && !reduceMotion

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = AlbumFilterGuideBarHeightDp.dp)
            .graphicsLayer {
                alpha = cardAlpha
                scaleX = 1f + 0.02f * emphasis
                scaleY = 1f + 0.02f * emphasis
            }
            .semantics { stateDescription = AlbumFilterGuide.message(state, hiddenCount) },
        shape = RoundedCornerShape(Radius.lg),
        color = colors.surfaceContainerHigh,
        border = BorderStroke(
            Stroke.hairline,
            if (emphasis > 0f) colors.primary.copy(alpha = emphasis) else colors.outlineVariant,
        ),
        // 列表内卡片不抬阴影：暗色下浮起几乎无效，靠亮度差 + 描边分层（B3）。
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = Spacing.md,
                    top = Spacing.sm,
                    bottom = Spacing.sm,
                    end = Spacing.sm,
                ),
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(GuideBadgeDp.dp)
                    .background(colors.primaryContainer)
                    .border(Stroke.hairline, colors.onPrimaryContainer, RoundedCornerShape(Radius.md)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.FilterAlt,
                    contentDescription = null,
                    tint = colors.onPrimaryContainer,
                    modifier = Modifier.size(Sizes.iconMd),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                )
                Text(
                    text = supportingText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Start,
                )
            }

            FilledTonalButton(
                onClick = {
                    if (blocking) return@FilledTonalButton
                    dismissing = true
                },
                enabled = !blocking,
            ) {
                Text(text = AlbumFilterGuide.SHOW_ALL_LABEL, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/**
 * 系统级「减少动效」开关：设置里把动画时长倍率调到 0（开发者选项/无障碍）即算开启。
 * 读一次即记住：这类系统设置不该在每次重组时都跨进程查。
 */
@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f) == 0f
    }
}
