package com.example.yumoflatimagemanager.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 封面目标尺寸算式。
 *
 * 这个数算错的后果不是"图小一点"，而是**预热全部失效**：缓存键是 `model|targetSize`，
 * 预热值跟布局实测值差 1px 就永远命不中，白烧一次解码。所以第一个用例锚死实测值。
 */
class AlbumCoverMetricsTest {

    /** 锚点：1080×2340@440dpi 四列，实测 `cell_sharp_ms ... size=286`。 */
    @Test
    fun matchesMeasuredValueOn1080pFourColumns() {
        assertEquals(286, AlbumCoverMetrics.coverTargetPx(spanCount = 4, widthPx = 1080, density = 2.75f))
    }

    /**
     * 封面区比格子窄时取格子宽度。
     *
     * 1080@440dpi 单列：格子宽 992px，封面区高只有 160dp×0.65×2.75 ≈ 286px，
     * 长边应取格子宽——否则单列布局会按高度解码出严重偏小的图。
     */
    @Test
    fun takesCellWidthWhenWiderThanCoverHeight() {
        assertEquals(992, AlbumCoverMetrics.coverTargetPx(spanCount = 1, widthPx = 1080, density = 2.75f))
    }

    /**
     * 列数变多时结果下降，但**有地板**：封面区的长边不可能小于卡片封面区的高度
     * （1080@440dpi 下 160dp × 0.65 × 2.75 ≈ 286px）。列数再多也停在 286，
     * 因为 Crop 显示要覆盖整个封面区，比它再小就必然放大发虚。
     */
    @Test
    fun shrinksAsSpanGrowsButFloorsAtCoverHeight() {
        val two = AlbumCoverMetrics.coverTargetPx(spanCount = 2, widthPx = 1080, density = 2.75f)
        val four = AlbumCoverMetrics.coverTargetPx(spanCount = 4, widthPx = 1080, density = 2.75f)
        val six = AlbumCoverMetrics.coverTargetPx(spanCount = 6, widthPx = 1080, density = 2.75f)
        assertEquals(480, two)
        assertEquals(286, four)
        assertEquals(286, six)
    }

    /** 列间距要按密度换算，不能当像素直接减。 */
    @Test
    fun spacingScalesWithDensity() {
        val at1x = AlbumCoverMetrics.coverTargetPx(spanCount = 4, widthPx = 1200, density = 1f)
        val at2x = AlbumCoverMetrics.coverTargetPx(spanCount = 4, widthPx = 1200, density = 2f)
        // 1x：可用 1200-32=1168，减 3×12=36 → 1132/4=283；封面高 104 → 取 283
        assertEquals(283, at1x)
        // 2x：可用 1200-64=1136，减 3×24=72 → 1064/4=266；封面高 208 → 取 266
        assertEquals(266, at2x)
    }

    /** 列数非法（0/负数）按单列处理，不能除零、不能返回 0（0 会让解码器拒绝）。 */
    @Test
    fun treatsNonPositiveSpanAsOneColumn() {
        assertEquals(
            AlbumCoverMetrics.coverTargetPx(spanCount = 1, widthPx = 1080, density = 2.75f),
            AlbumCoverMetrics.coverTargetPx(spanCount = 0, widthPx = 1080, density = 2.75f),
        )
        assertEquals(
            AlbumCoverMetrics.coverTargetPx(spanCount = 1, widthPx = 1080, density = 2.75f),
            AlbumCoverMetrics.coverTargetPx(spanCount = -3, widthPx = 1080, density = 2.75f),
        )
    }

    /**
     * 结果至少为 1，且列数多到格子算成负数时也不会返回 0——
     * 0 会让解码器直接拒绝（`targetSize <= 0` 是 `decode` 的第一条失败分支）。
     */
    @Test
    fun neverReturnsZeroEvenWhenCellWidthIsNegative() {
        // 40 列 × 4.0 密度，可用宽度 100-128 = -28px，格子宽算出来是负的 → 退回封面区高度 416
        assertEquals(416, AlbumCoverMetrics.coverTargetPx(spanCount = 40, widthPx = 100, density = 4f))
        // 密度 0 且宽度极小：格子宽 0.25px、封面高 0 → 下界兜到 1（0 会被解码器当成非法目标尺寸）
        assertEquals(1, AlbumCoverMetrics.coverTargetPx(spanCount = 40, widthPx = 10, density = 0f))
    }
}
