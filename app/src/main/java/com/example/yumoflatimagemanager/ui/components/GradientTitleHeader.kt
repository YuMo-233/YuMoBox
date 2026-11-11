package com.example.yumoflatimagemanager.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 渐变标题头组件
 * 仿照相册详情页面的设计，提供黑色渐变背景和根据滚动位置变色的字体
 * 
 * @param title 标题文本
 * @param isNearTop 是否在顶部（滚动位置接近顶部时为 true）
 * @param onScrollPositionChange 滚动位置变化回调
 * @param fontSize 字体大小，默认取 Typography.titleMedium（16sp）
 * @param fontWeight 字体粗细，默认 FontWeight.Bold
 * @param topPadding 顶部内边距，默认 8.dp
 * @param bottomPadding 底部内边距，默认 8.dp
 * @param gradientStartAlpha 渐变起始透明度，默认 0.6f
 * @param gradientEndY 渐变结束位置，默认 800f
 * @param contentColorNearTop 在顶部时的内容颜色，默认 Color.Black
 * @param contentColorNotNearTop 不在顶部时的内容颜色，默认 Color.White
 * @param modifier 修饰符
 */
@Composable
fun GradientTitleHeader(
    title: String,
    isNearTop: Boolean,
    onScrollPositionChange: (Boolean) -> Unit = {},
    fontSize: TextUnit = MaterialTheme.typography.titleMedium.fontSize,
    fontWeight: FontWeight = FontWeight.Bold,
    topPadding: Dp = 8.dp,
    bottomPadding: Dp = 8.dp,
    gradientStartAlpha: Float = 0.6f,
    gradientEndY: Float = 800f,
    contentColorNearTop: Color = Color.Black,
    contentColorNotNearTop: Color = Color.White,
    modifier: Modifier = Modifier
) {
    // 内容颜色动画
    val contentColor by androidx.compose.animation.animateColorAsState(
        targetValue = if (isNearTop) contentColorNearTop else contentColorNotNearTop,
        animationSpec = tween(durationMillis = 220),
        label = "gradientTitleContentColor"
    )
    
    // 首次加载标志位
    var isFirstLoad by remember { mutableStateOf(true) }
    
    // 在顶部时显示渐变层
    AnimatedVisibility(
        visible = !isNearTop,
        enter = if (isFirstLoad) {
            fadeIn(animationSpec = tween(durationMillis = 0))
        } else {
            fadeIn(animationSpec = tween(durationMillis = 300))
        },
        exit = fadeOut(animationSpec = tween(durationMillis = 300))
    ) {
        // 动画完成后，标记为非首次加载
        LaunchedEffect(Unit) {
            isFirstLoad = false
        }
        
        // 渐变背景层
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = gradientStartAlpha),
                            Color.Transparent
                        ),
                        startY = 0f,
                        endY = gradientEndY
                    )
                )
        ) {}
    }
    
    // 标题文本
    Text(
        text = title,
        fontSize = fontSize,
        fontWeight = fontWeight,
        color = contentColor,
        modifier = modifier
            .padding(top = topPadding, bottom = bottomPadding)
    )
}

/**
 * 渐变标题头容器组件
 * 提供完整的容器包装，包括渐变背景层和标题
 * 适用于需要独立布局的场景
 * 
 * @param title 标题文本
 * @param isNearTop 是否在顶部（滚动位置接近顶部时为 true）
 * @param onScrollPositionChange 滚动位置变化回调
 * @param fontSize 字体大小，默认取 Typography.titleMedium（16sp）
 * @param fontWeight 字体粗细
 * @param topPadding 顶部内边距
 * @param bottomPadding 底部内边距
 * @param gradientStartAlpha 渐变起始透明度
 * @param gradientEndY 渐变结束位置
 * @param contentColorNearTop 在顶部时的内容颜色
 * @param contentColorNotNearTop 不在顶部时的内容颜色
 * @param modifier 修饰符
 */
@Composable
fun GradientTitleHeaderContainer(
    title: String,
    isNearTop: Boolean,
    onScrollPositionChange: (Boolean) -> Unit = {},
    fontSize: TextUnit = MaterialTheme.typography.titleMedium.fontSize,
    fontWeight: FontWeight = FontWeight.Bold,
    topPadding: Dp = 8.dp,
    bottomPadding: Dp = 8.dp,
    gradientStartAlpha: Float = 0.6f,
    gradientEndY: Float = 800f,
    contentColorNearTop: Color = Color.Black,
    contentColorNotNearTop: Color = Color.White,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        // 渐变背景层
        AnimatedVisibility(
            visible = !isNearTop,
            enter = fadeIn(animationSpec = tween(durationMillis = 300)),
            exit = fadeOut(animationSpec = tween(durationMillis = 300))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = gradientStartAlpha),
                                Color.Transparent
                            ),
                            startY = 0f,
                            endY = gradientEndY
                        )
                    )
            ) {}
        }
        
        // 标题内容
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.Start
        ) {
            Spacer(modifier = Modifier.height(topPadding))
            
            Text(
                text = title,
                fontSize = fontSize,
                fontWeight = fontWeight,
                color = if (isNearTop) contentColorNearTop else contentColorNotNearTop,
                modifier = Modifier.padding(bottom = bottomPadding)
            )
            
            Spacer(modifier = Modifier.height(bottomPadding))
        }
    }
}
