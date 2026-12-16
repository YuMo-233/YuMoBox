package com.example.yumoflatimagemanager.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.unit.IntOffset
import com.example.yumoflatimagemanager.DebugEnv

/**
 * 全应用页面转场语汇（唯一来源）。
 *
 * 为什么集中：此前 `MainActivity` 里同一段 `slideInHorizontally + fadeIn` 被复制了十几遍，
 * 每加一个屏幕就复制一次，时长/曲线极易走散。这里收口成 4 个入口。
 *
 * 时长：debug 下为 0（截图/无人调试需要稳定帧），release 下 300ms 滑动 + 200ms 淡入。
 * 方向：`Forward` = 从右进（进入更深层级），`Back` = 从左进（返回）。
 */
object ScreenTransitions {

    /** debug 下 0ms：避免截图测试与无人调试受动画抖动干扰 */
    private val slideMillis: Int get() = if (DebugEnv.isDebug) 0 else 300
    private val fadeMillis: Int get() = if (DebugEnv.isDebug) 0 else 200

    private fun slideSpec() = tween<IntOffset>(durationMillis = slideMillis, easing = FastOutSlowInEasing)
    private fun fadeSpec() = tween<Float>(durationMillis = fadeMillis)

    /** 进入更深层级：新页面从右侧滑入 */
    val forwardEnter: EnterTransition
        get() = slideInHorizontally(initialOffsetX = { it }, animationSpec = slideSpec()) +
            fadeIn(animationSpec = fadeSpec())

    val forwardExit: ExitTransition
        get() = slideOutHorizontally(targetOffsetX = { it }, animationSpec = slideSpec()) +
            fadeOut(animationSpec = fadeSpec())

    /** 返回层级：新页面从左侧滑入 */
    val backEnter: EnterTransition
        get() = slideInHorizontally(initialOffsetX = { -it }, animationSpec = slideSpec()) +
            fadeIn(animationSpec = fadeSpec())

    val backExit: ExitTransition
        get() = slideOutHorizontally(targetOffsetX = { -it }, animationSpec = slideSpec()) +
            fadeOut(animationSpec = fadeSpec())

    /** 纯淡出（用于"取消/失败"等非层级切换的退出） */
    val fadeExit: ExitTransition
        get() = fadeOut(animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing))
}
