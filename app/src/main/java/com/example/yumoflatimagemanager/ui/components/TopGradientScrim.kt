package com.example.yumoflatimagemanager.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * 顶部渐变遮罩（全应用唯一实现）。
 *
 * 用途：顶栏容器常透明，内容从栏下穿过；当页面滚离顶部时，在顶部叠一层
 * 「黑(0.6) → 透明」的垂直渐变，让顶栏文字/图标在任意内容上保持可读。
 *
 * 参数与行为**完全取自相册详情页原有实现**（Black 0.6、endY 800、fillMaxSize、
 * 首次加载不播动画），抽成组件是为了主页与详情页共用、避免两套参数走散。
 *
 * @param isNearTop 是否接近顶部。为 true（在顶部）时**不显示**遮罩。
 */
@Composable
fun TopGradientScrim(
    isNearTop: Boolean,
    modifier: Modifier = Modifier
) {
    // 首次加载标志位：首次进入不播 300ms 淡入，避免页面刚打开就闪一下
    val isFirstLoad = remember { mutableStateOf(true) }

    AnimatedVisibility(
        visible = !isNearTop,
        enter = if (isFirstLoad.value) {
            fadeIn(animationSpec = tween(durationMillis = 0))
        } else {
            fadeIn(animationSpec = tween(durationMillis = 300))
        },
        exit = fadeOut(animationSpec = tween(durationMillis = 300)),
        modifier = modifier
    ) {
        LaunchedEffect(Unit) {
            isFirstLoad.value = false
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.6f),
                            Color.Transparent
                        ),
                        startY = 0f,
                        endY = 800f
                    )
                )
        ) {}
    }
}
