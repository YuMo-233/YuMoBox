package com.example.yumoflatimagemanager.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.unit.IntOffset
import com.example.yumoflatimagemanager.DebugEnv

/**
 * 全应用页面转场语汇（唯一来源）。
 *
 * 此前 MainActivity 里每个屏幕写死 enter/exit，分不清本次是前进还是返回，
 * 导致旧页与新页同向滑动（例如设置一级页进入二级页时两页一起往右滑）。
 * 这里收口成按本次导航方向取转场：[enter] / [exit]。
 *
 * 方向约定：
 *  - [NavDirection.Forward]（进入更深层）：新页从右侧滑入（+it），旧页向左滑出（-it）
 *  - [NavDirection.Back]（返回上层）：新页从左侧滑入（-it），旧页向右滑出（+it）
 *
 * 时长：debug 下为 0（截图/无人调试需要稳定帧）；release 下进出统一 300ms
 * [FastOutSlowInEasing]，纯水平滑动，不再叠加淡入淡出。
 */
object ScreenTransitions {

    /** debug 下 0ms：避免截图测试与无人调试受动画抖动干扰 */
    private val slideMillis: Int get() = if (DebugEnv.isDebug) 0 else 300

    private fun slideSpec() = tween<IntOffset>(durationMillis = slideMillis, easing = FastOutSlowInEasing)

    /** 进入页面的起点 X 偏移（px）：正 = 右侧，负 = 左侧。纯函数，便于单测断言方向符号。 */
    internal fun enterOffsetX(direction: NavDirection, fullWidth: Int): Int = when (direction) {
        NavDirection.Forward -> fullWidth
        NavDirection.Back -> -fullWidth
    }

    /** 退出页面的终点 X 偏移（px）：前进时向左（-），返回时向右（+）。 */
    internal fun exitOffsetX(direction: NavDirection, fullWidth: Int): Int = when (direction) {
        NavDirection.Forward -> -fullWidth
        NavDirection.Back -> fullWidth
    }

    /** 按本次导航方向取进入转场。 */
    fun enter(direction: NavDirection): EnterTransition =
        slideInHorizontally(initialOffsetX = { enterOffsetX(direction, it) }, animationSpec = slideSpec())

    /** 按本次导航方向取退出转场。 */
    fun exit(direction: NavDirection): ExitTransition =
        slideOutHorizontally(targetOffsetX = { exitOffsetX(direction, it) }, animationSpec = slideSpec())

    /** 进入更深层级：新页面从右侧滑入 */
    val forwardEnter: EnterTransition get() = enter(NavDirection.Forward)

    /** 进入更深层级：旧页面向左滑出 */
    val forwardExit: ExitTransition get() = exit(NavDirection.Forward)

    /** 返回层级：新页面从左侧滑入 */
    val backEnter: EnterTransition get() = enter(NavDirection.Back)

    /** 返回层级：旧页面向右滑出 */
    val backExit: ExitTransition get() = exit(NavDirection.Back)

    /** 纯淡出（用于"取消/失败"等非层级切换的退出） */
    val fadeExit: ExitTransition
        get() = fadeOut(animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing))
}
