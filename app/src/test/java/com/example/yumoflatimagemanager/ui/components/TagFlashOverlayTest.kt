package com.example.yumoflatimagemanager.ui.components

import com.example.yumoflatimagemanager.utils.TagFlashTiming
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 标签闪光动画的时间轴与几何算式。
 *
 * 这些东西没法靠看截图判断对错：『t=0 整格都被染上』『t=500ms 连四个角都干净』
 * 都是一句话，但错一格像素就是另一回事。所以每个关键时刻在这里逐个采样钉死。
 *
 * 取样格子：1080p 四列时格子边长约 264px，半对角线 186.68px、软边 26.4px。
 */
class TagFlashOverlayTest {

    private val cell = 264f
    private val maxRadius = TagFlashOverlay.halfDiagonal(cell, cell)
    private val softEdge = TagFlashOverlay.softEdgeWidth(cell, cell)

    /** 格子中心到四角的距离就是外接圆半径；宽高不等时按真实对角线算。 */
    @Test
    fun halfDiagonalReachesCellCorners() {
        assertEquals(186.68f, maxRadius, 0.01f)
        // 300×400 → 对角线 500 → 半对角线 250
        assertEquals(250f, TagFlashOverlay.halfDiagonal(300f, 400f), 1e-3f)
    }

    /** 软边带宽度固定取短边的 10%（非正方形格子也必须按短边，不然长边方向会糊成一片）。 */
    @Test
    fun softEdgeBandIsTenPercentOfShortSide() {
        assertEquals(0.10f * cell, softEdge, 1e-3f)
        assertEquals(20f, TagFlashOverlay.softEdgeWidth(400f, 200f), 1e-3f)
    }

    /** 整格染色的不透明度落在约定的 0.55~0.65 区间，且是 0.60。 */
    @Test
    fun stainAlphaSitsInTheAgreedRange() {
        assertEquals(0.60f, TagFlashOverlay.STAIN_ALPHA, 1e-6f)
        assertTrue(TagFlashOverlay.STAIN_ALPHA in 0.55f..0.65f)
    }

    /**
     * t=0：圆半径约等于 0，格心与四个角全被染色盖满（图仍从半透明里透出来）。
     */
    @Test
    fun atStartTheWholeCellIsStained() {
        val radius = TagFlashOverlay.circleRadius(
            TagFlashOverlay.sweepFraction(0L), maxRadius, softEdge
        )
        assertEquals(0f, radius, 1e-3f)
        assertEquals(
            TagFlashOverlay.STAIN_ALPHA,
            TagFlashOverlay.stainAlphaAt(0f, radius, softEdge),
            1e-4f
        )
        // 四角：距离 = 半对角线
        assertEquals(
            TagFlashOverlay.STAIN_ALPHA,
            TagFlashOverlay.stainAlphaAt(maxRadius, radius, softEdge),
            1e-4f
        )
    }

    /**
     * t=500ms：圆扩满，四个角（距离=半对角线）染色 alpha 归零，边框恰好 alpha=1。
     * 这一条是『收束成现在这圈边框』的判据：角上还剩一点颜色就不算收干净。
     */
    @Test
    fun atFiveHundredMillisCornersAreCleanAndBorderIsOpaque() {
        val elapsed = TagFlashTiming.SWEEP_MILLIS
        val sweep = TagFlashOverlay.sweepFraction(elapsed)
        assertEquals(1f, sweep, 1e-6f)
        val radius = TagFlashOverlay.circleRadius(sweep, maxRadius, softEdge)
        assertEquals(0f, TagFlashOverlay.stainAlphaAt(maxRadius, radius, softEdge), 1e-4f)
        assertEquals(1f, TagFlashOverlay.borderAlpha(elapsed), 1e-6f)
    }

    /**
     * 缓动必须是先快后慢（FastOutSlowIn），不能退化成线性：
     * 半程（250ms）时圆的半径已经走过一半以上——线性只有 0.5，匀速扩散看不出「收束」的劲。
     */
    @Test
    fun sweepEasesInFastThenSettles() {
        val half = TagFlashOverlay.sweepFraction(TagFlashTiming.SWEEP_MILLIS / 2L)
        assertEquals(0.777f, half, 5e-3f)
        assertTrue("半程进度只有 $half，不像先快后慢", half > 0.6f)
        // 收束段结束之后就钉在 1，不会继续涨。
        assertEquals(1f, TagFlashOverlay.sweepFraction(TagFlashTiming.SWEEP_MILLIS * 2), 1e-6f)
    }

    /** 半径随时间单调不减（缓动只改变快慢，不许出现回缩的抖动）。 */
    @Test
    fun radiusNeverShrinks() {
        var previous = -1f
        var elapsed = 0L
        while (elapsed <= TagFlashTiming.SWEEP_MILLIS) {
            val radius = TagFlashOverlay.circleRadius(
                TagFlashOverlay.sweepFraction(elapsed), maxRadius, softEdge
            )
            assertTrue("t=${elapsed}ms 半径回缩了", radius >= previous)
            previous = radius
            elapsed += 25L
        }
    }

    /**
     * 软边带内 alpha 从 0 平滑升到满：取 5 个采样点验证单调与两端点。
     * 带的内沿（圆内一侧）必须是 0，带的外沿必须是满值。
     */
    @Test
    fun softEdgeRampsSmoothlyFromZeroToFull() {
        val radius = TagFlashOverlay.circleRadius(1f, maxRadius, softEdge)
        val inner = radius - softEdge
        val alphas = (0 until 5).map { i ->
            TagFlashOverlay.stainAlphaAt(inner + softEdge * (i.toFloat() / 4f), radius, softEdge)
        }
        assertEquals(0f, alphas.first(), 1e-4f)
        assertEquals(TagFlashOverlay.STAIN_ALPHA, alphas.last(), 1e-4f)
        for (i in 1 until alphas.size) {
            assertTrue("第 ${i} 个采样点没有比前一个更满", alphas[i] > alphas[i - 1])
        }
    }

    /**
     * 软边用 smoothstep 而不是线性：带内 1/4 处 alpha ≈ 0.6×0.15625 = 0.09375，
     * 线性会给出 0.15 —— 后者两端有折点，放大看是一道硬棱。
     */
    @Test
    fun softEdgeUsesSmoothstepNotLinear() {
        val radius = TagFlashOverlay.circleRadius(1f, maxRadius, softEdge)
        val inner = radius - softEdge
        val quarter = TagFlashOverlay.stainAlphaAt(inner + softEdge * 0.25f, radius, softEdge)
        assertEquals(TagFlashOverlay.STAIN_ALPHA * 0.15625f, quarter, 1e-4f)
        assertTrue(quarter < TagFlashOverlay.STAIN_ALPHA * 0.25f)
    }

    /**
     * 渐变的停靠点必须与逐像素算式完全一致（两者一旦分家，画出来的软边和被测的东西就不是一回事）。
     * 同时 offset 必须严格递增，否则渐变会出现色阶跳变。
     */
    @Test
    fun gradientStopsAreOrderedAndMatchPerPixelAlpha() {
        val radius = TagFlashOverlay.circleRadius(
            TagFlashOverlay.sweepFraction(250L), maxRadius, softEdge
        )
        val stops = TagFlashOverlay.stainGradientStops(radius, maxRadius, softEdge)
        assertTrue("停靠点太少，画不出软边", stops.size >= 8)
        var previousOffset = -1f
        var i = 0
        while (i < stops.size) {
            val offset = stops[i]
            assertTrue("offset 越界：$offset", offset in 0f..1f)
            assertTrue("offset 没有严格递增：$offset", offset > previousOffset)
            previousOffset = offset
            assertEquals(
                TagFlashOverlay.stainAlphaAt(offset * maxRadius, radius, softEdge),
                stops[i + 1],
                1e-4f
            )
            i += 2
        }
        assertEquals(0f, stops.first(), 1e-6f)
        assertEquals(1f, stops[stops.size - 2], 1e-6f)
    }

    /**
     * 软边带起在「干净圆」的内侧，不是外侧：圆半径处必须是满值，带内 1/2 处必须正好一半。
     * 把带起点挪到圆半径上（圆看着小一圈、染色区变大）时这条必须挂。
     */
    @Test
    fun softEdgeStartsJustInsideTheCleanCircle() {
        val radius = TagFlashOverlay.circleRadius(1f, maxRadius, softEdge)
        assertEquals(0f, TagFlashOverlay.stainAlphaAt(radius - softEdge, radius, softEdge), 1e-4f)
        assertEquals(
            TagFlashOverlay.STAIN_ALPHA * 0.5f,
            TagFlashOverlay.stainAlphaAt(radius - softEdge * 0.5f, radius, softEdge),
            1e-4f
        )
    }

    /**
     * 软边带内部必须足够密：停靠点里要有一个贴近软边中点（偏差 < 0.005 归一化偏移）。
     * 采样点不够时带内就是一条折线，肉眼看是硬棱。
     */
    @Test
    fun gradientDensifiesTheSoftEdge() {
        // 让带内沿正好落在 0.25（外层 0.25 + 短边/半对角线 ≈ 0.1414），软边中点在 0.3207 附近。
        val radius = 0.25f * maxRadius + softEdge
        val stops = TagFlashOverlay.stainGradientStops(radius, maxRadius, softEdge)
        val midOffset = ((radius - softEdge) + softEdge * 0.5f) / maxRadius
        var closest = Float.MAX_VALUE
        var i = 0
        while (i + 1 < stops.size) {
            closest = minOf(closest, abs(stops[i] - midOffset))
            i += 2
        }
        assertTrue("软边带内的停靠点太稀疏，画出来是折线", closest < 0.005f)
    }

    /**
     * 淡出段：t = 500 + 10000ms 时边框 alpha 归零，中点 5000ms 处正好一半；
     * 清理状态的时间点必须晚于『收束 + 慢淡』的总长，否则动画没播完状态就被清掉。
     */
    @Test
    fun borderFadesToZeroAndStateClearsAfterTheWholeAnimation() {
        val total = TagFlashTiming.SWEEP_MILLIS + TagFlashTiming.DISPLAY_MILLIS
        assertEquals(500L, TagFlashTiming.SWEEP_MILLIS)
        assertEquals(10000L, TagFlashTiming.DISPLAY_MILLIS)
        assertEquals(0f, TagFlashOverlay.borderAlpha(total), 1e-6f)
        assertEquals(
            0.5f,
            TagFlashOverlay.borderAlpha(TagFlashTiming.SWEEP_MILLIS + TagFlashTiming.DISPLAY_MILLIS / 2L),
            1e-3f
        )
        assertTrue(
            "清理点必须晚于收束+慢淡",
            TagFlashTiming.CLEAR_AFTER_MILLIS > total
        )
    }
}
