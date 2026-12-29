/*
This Source Code Form is subject to the terms of the Apache Public License,
ver. 2.0. If a copy of the Apache 2.0 was not distributed with this file, You can
obtain one at

                    https://www.apache.org/licenses/LICENSE-2.0

Copyright (c) 2025 YuMo
*/
package com.example.yumoflatimagemanager.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import com.example.yumoflatimagemanager.utils.TagFlashTiming
import kotlin.math.sqrt

/**
 * 标签闪光动画的几何与透明度算式（纯函数，不碰任何 Compose 绘制 API）。
 *
 * 为什么抽出来：这套动画的每个「此刻该长什么样」都是时间与像素距离的连续函数，
 * 塞在 Composable 里就只能靠跑仪器看截图判断对错。抽成纯函数后，t=0 / t=500ms /
 * 淡出末尾这些关键时刻可以逐个采样断言，变异体也无处可藏。
 *
 * 时间轴（总长见 [TagFlashTiming]）：
 * 1. 0 ~ [TagFlashTiming.SWEEP_MILLIS]：整格盖一层半透明闪光色（图仍看得见），
 *    同时中心一个软边圆向外扩，圆内是「没有闪光色的原图」，圆外仍是整格闪光色；
 *    圆扩到「半对角线 + 软边宽度」时，整格（含四角）都不再有染色。
 * 2. 之后 10000ms（[TagFlashTiming.DISPLAY_MILLIS]）：只剩那圈 3dp 边框，alpha 1 → 0 慢淡。
 *
 * 软边不用 Modifier.blur / RenderEffect：minSdk 26，真模糊在 API < 31 是空实现，
 * 只有径向透明渐变能在所有版本上给出同一个观感。
 */
object TagFlashOverlay {

    /** 整格染色层的不透明度：底色要够透，图必须还看得见。 */
    const val STAIN_ALPHA = 0.60f

    /** 软边带宽度占格子短边的比例（8%~12% 区间内取中值）。 */
    const val SOFT_EDGE_FRACTION = 0.10f

    /** 软边带之外的均匀采样段数。 */
    private const val GRADIENT_BODY_STEPS = 16

    /** 软边带内部的采样段数：给 smoothstep 足够多的停靠点，观感才是渐变而不是折线。 */
    private const val GRADIENT_EDGE_STEPS = 8

    /** 格子中心到四个角的距离（外接圆半径）。 */
    fun halfDiagonal(width: Float, height: Float): Float =
        sqrt(width * width + height * height) / 2f

    /** 软边带宽度：格子短边 × [SOFT_EDGE_FRACTION]。 */
    fun softEdgeWidth(width: Float, height: Float): Float =
        minOf(width, height) * SOFT_EDGE_FRACTION

    /**
     * 扫过进度：0 = 圆还没开始扩（整格染色），1 = 圆已扩干净（整格无染色）。
     * 先快后慢的缓动套在半径上，视觉上是一下子铺开、收尾慢慢停稳。
     */
    fun sweepFraction(elapsedMillis: Long): Float {
        if (elapsedMillis <= 0L) return 0f
        if (elapsedMillis >= TagFlashTiming.SWEEP_MILLIS) return 1f
        return FastOutSlowInEasing.transform(
            elapsedMillis.toFloat() / TagFlashTiming.SWEEP_MILLIS.toFloat()
        )
    }

    /**
     * 当前「干净圆」的半径。
     *
     * 终点刻意取「半对角线 + 软边宽度」而不是半对角线：软边带的最外侧才是 alpha 满值处，
     * 半径必须比半对角线多出一整条软边，四个角才会干净到 0（否则角上永远留一撮颜色）。
     */
    fun circleRadius(sweepFraction: Float, maxRadius: Float, softEdge: Float): Float =
        sweepFraction.coerceIn(0f, 1f) * (maxRadius + softEdge)

    /**
     * 距中心 [distance] 处的染色 alpha：圆内 0（露出原图）、软边带内平滑升到满、圆外满值。
     *
     * 过渡用 smoothstep 而不是线性：线性渐变在带的两端有明显折点，放大看是一道硬棱。
     */
    fun stainAlphaAt(
        distance: Float,
        circleRadius: Float,
        softEdge: Float,
        surfaceAlpha: Float = STAIN_ALPHA
    ): Float {
        if (softEdge <= 0f) return surfaceAlpha
        val inner = circleRadius - softEdge
        val t = ((distance - inner) / softEdge).coerceIn(0f, 1f)
        return surfaceAlpha * (t * t * (3f - 2f * t))
    }

    /** 边框 alpha：扫过阶段恒为 1，之后 [TagFlashTiming.DISPLAY_MILLIS] 内线性淡到 0。 */
    fun borderAlpha(elapsedMillis: Long): Float {
        val afterSweep = elapsedMillis - TagFlashTiming.SWEEP_MILLIS
        if (afterSweep <= 0L) return 1f
        val faded = afterSweep.toFloat() / TagFlashTiming.DISPLAY_MILLIS.toFloat()
        return (1f - faded).coerceAtLeast(0f)
    }

    /**
     * 整格染色层的径向渐变停靠点：交错返回 (offset, alpha)，offset 以 [maxRadius] 归一化。
     *
     * 外侧用 TileMode.Clamp，offset=1 之后（也就是四个角）继续沿用最后一个 alpha——
     * 这正是「四角也被清干净」的落脚点。
     */
    fun stainGradientStops(circleRadius: Float, maxRadius: Float, softEdge: Float): FloatArray {
        if (maxRadius <= 0f) return floatArrayOf(0f, STAIN_ALPHA, 1f, STAIN_ALPHA)
        val offsets = ArrayList<Float>(GRADIENT_BODY_STEPS + GRADIENT_EDGE_STEPS + 2)
        for (i in 0..GRADIENT_BODY_STEPS) {
            offsets.add(i.toFloat() / GRADIENT_BODY_STEPS.toFloat())
        }
        val innerOffset = ((circleRadius - softEdge) / maxRadius).coerceIn(0f, 1f)
        val outerOffset = (circleRadius / maxRadius).coerceIn(0f, 1f)
        for (j in 0..GRADIENT_EDGE_STEPS) {
            offsets.add(innerOffset + (outerOffset - innerOffset) * (j.toFloat() / GRADIENT_EDGE_STEPS.toFloat()))
        }
        offsets.sort()
        val stops = ArrayList<Float>(offsets.size * 2)
        var previous = -1f
        for (offset in offsets) {
            // 相邻停靠点不能重合：渐变要求 offset 单调递增，重复值会让软边出现色阶跳变。
            if (offset <= previous + 1e-4f) continue
            previous = offset
            stops.add(offset)
            stops.add(stainAlphaAt(offset * maxRadius, circleRadius, softEdge))
        }
        return stops.toFloatArray()
    }
}
