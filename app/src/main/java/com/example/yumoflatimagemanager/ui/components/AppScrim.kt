package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * 全应用统一遮罩（抽屉 / 覆盖层共用唯一实现）。
 *
 * 此前抽屉有两份自绘遮罩：TagManagerDrawer 0.5、TagDrawerHost 0.3，
 * 同一交互两种力度。这里收口成单一 alpha。
 *
 * @param alpha 遮罩不透明度上限（默认 [AppScrimAlpha]）。抽屉需要随开合动画淡入淡出时，
 *   传动画值即可（0 → AppScrimAlpha），仍保持"单一实现 + 单一口径"。
 * @param onClick 点击遮罩的动作（通常是关闭）
 */
const val AppScrimAlpha = 0.4f

@Composable
fun AppScrim(
    modifier: Modifier = Modifier,
    alpha: Float = AppScrimAlpha,
    onClick: (() -> Unit)? = null
) {
    val color = MaterialTheme.colorScheme.scrim.copy(alpha = alpha)
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(color)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
    )
}
