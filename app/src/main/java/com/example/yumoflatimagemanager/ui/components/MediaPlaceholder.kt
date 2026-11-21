package com.example.yumoflatimagemanager.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 统一的媒体占位（网格 / 列表 / 明细通用）。
 *
 * - 中性底：取主题 `surfaceVariant`，跟随预设与明暗。
 * - `loading = true` 时叠一层轻微的呼吸动画（shimmer 的极简版），避免"卡住白色方块"；
 *   `loading = false` 时是静态占位（内容为空但已确定没有图）。
 * - 图标取 Material `Image`，不用应用图标。
 *
 * 刻意不做重 shimmer：本仓网格一屏几十格，逐格跑复杂微光会加主线程负担。
 */
@Composable
fun MediaPlaceholder(
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    iconSize: Dp = 20.dp
) {
    // 色度验收变体：未加载占位改用高饱和洋红，让"这一格还没内容"成为可程序化判定的信号。
    // 只改运行时内存里的绘制颜色，不动任何图片文件或缓存；其余变体走原主题色，零差异。
    val chromaMode = com.example.yumoflatimagemanager.BuildConfig.CHROMA
    val base = if (chromaMode) {
        androidx.compose.ui.graphics.Color(
            com.example.yumoflatimagemanager.ui.performance.ChromaProbe.CHROMA_MAGENTA
        )
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val iconTint = MaterialTheme.colorScheme.onSurfaceVariant

    val alpha = if (chromaMode) {
        // 色度模式必须是不透明纯色：半透明叠在主题底上会调不出精确的判定色。
        1f
    } else if (loading) {
        val transition = rememberInfiniteTransition(label = "mediaPlaceholder")
        val animated by transition.animateFloat(
            initialValue = 0.30f,
            targetValue = 0.55f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900),
                repeatMode = RepeatMode.Reverse
            ),
            label = "placeholderAlpha"
        )
        animated
    } else {
        0.35f
    }
    // 图标也不要在色度模式下稀释判定色
    val iconAlpha = if (chromaMode) 0f else 0.5f

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(base.copy(alpha = alpha)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Filled.Image,
            contentDescription = if (loading) "加载中" else null,
            modifier = Modifier.size(iconSize),
            tint = iconTint.copy(alpha = iconAlpha)
        )
    }
}
