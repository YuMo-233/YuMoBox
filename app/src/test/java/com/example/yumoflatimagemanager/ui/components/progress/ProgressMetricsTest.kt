package com.example.yumoflatimagemanager.ui.components.progress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 进度纯计算层单测（不依赖 Compose / Robolectric）。
 *
 * 覆盖验收点：百分比 → 宽度映射、完成态淡出时机、减少动效判定。
 * 这些断言同时是变异测试的靶子（见 scripts/mutation_test.py 的 progress_metrics）。
 */
class ProgressMetricsTest {

    @Test
    fun `进度为零时填充宽度为零_不留底`() {
        assertEquals(0f, ProgressMetrics.fillFraction(0f), 0f)
    }

    @Test
    fun `极小非零进度给出可见下限`() {
        assertEquals(ProgressMetrics.MinVisibleFraction, ProgressMetrics.fillFraction(0.0001f), 1e-6f)
    }

    @Test
    fun `中间进度按原值映射`() {
        assertEquals(0.5f, ProgressMetrics.fillFraction(0.5f), 1e-6f)
        assertEquals(0.42f, ProgressMetrics.fillFraction(0.42f), 1e-6f)
    }

    @Test
    fun `越界与NaN被夹住`() {
        assertEquals(1f, ProgressMetrics.fillFraction(1.8f), 0f)
        assertEquals(0f, ProgressMetrics.fillFraction(-2f), 0f)
        assertEquals(0f, ProgressMetrics.fillFraction(Float.NaN), 0f)
    }

    @Test
    fun `总数非法时比例为0不做除法`() {
        assertEquals(0f, ProgressMetrics.fraction(3, 0), 0f)
        assertEquals(0f, ProgressMetrics.fraction(0, 0), 0f)
        assertEquals(0.25f, ProgressMetrics.fraction(2, 8), 1e-6f)
        assertEquals(1f, ProgressMetrics.fraction(9, 8), 0f)
    }

    @Test
    fun `未跑满最多显示99_不许显示100`() {
        assertEquals(99, ProgressMetrics.percentValue(0.9999f))
        assertEquals(99, ProgressMetrics.percentValue(0.996f))
        assertEquals(100, ProgressMetrics.percentValue(1f))
        assertEquals(50, ProgressMetrics.percentValue(0.5f))
        assertEquals(0, ProgressMetrics.percentValue(0f))
        assertEquals("99%", ProgressMetrics.percentText(0.999f))
        assertEquals("100%", ProgressMetrics.percentText(1f))
    }

    @Test
    fun `完成后先满格保持再线性淡出`() {
        // 保持段（0 ~ 400ms）
        assertEquals(1f, ProgressMetrics.completionAlpha(0L), 0f)
        assertEquals(1f, ProgressMetrics.completionAlpha(400L), 0f)
        // 淡出段（400 ~ 600ms）：450ms 走四分之一 → 0.75；500ms 一半 → 0.5
        assertEquals(0.75f, ProgressMetrics.completionAlpha(450L), 1e-6f)
        assertEquals(0.5f, ProgressMetrics.completionAlpha(500L), 1e-6f)
        // 结束
        assertEquals(0f, ProgressMetrics.completionAlpha(600L), 0f)
        assertEquals(0f, ProgressMetrics.completionAlpha(5000L), 0f)
    }

    @Test
    fun `减少动效按动画时长缩放判定`() {
        assertTrue(ProgressMetrics.isReducedMotion(0f))
        assertTrue(ProgressMetrics.isReducedMotion(-1f))
        assertFalse(ProgressMetrics.isReducedMotion(1f))
        assertFalse(ProgressMetrics.isReducedMotion(0.5f))
    }

    @Test
    fun `完成判定带浮点容差`() {
        assertTrue(ProgressMetrics.isComplete(1f))
        assertTrue(ProgressMetrics.isComplete(0.99999f))
        assertFalse(ProgressMetrics.isComplete(0.99f))
    }

    @Test
    fun `不确定进度静态段落点固定`() {
        assertEquals(0.10f, ProgressMetrics.staticIndeterminateStart(), 0f)
        assertTrue(ProgressMetrics.IndeterminateSegmentFraction in 0.2f..0.5f)
    }
}
