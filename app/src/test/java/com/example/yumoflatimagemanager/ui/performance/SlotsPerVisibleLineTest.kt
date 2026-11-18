package com.example.yumoflatimagemanager.ui.performance

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 预取行步长换算（`ScrollAwareGridPrefetchStrategy.slotsPerVisibleLine`）。
 *
 * 这里守的是一个曾经真实存在的缺陷：把"一屏总格子数"当成"每行列数"当行步长，
 * 结果"向前预取一行"排到了好几行之后，目标行反而没被预取。
 * 纯数学，直接对输入列表断言；不需要 Compose 布局信息。
 */
class SlotsPerVisibleLineTest {

    @Test
    fun `四列六行满屏返回列数四`() {
        // 4 列 × 6 行，共 24 个可见格子；同一行 y 相同。
        val offsets = (0 until 6).flatMap { row -> List(4) { row * 300 } }
        assertEquals(4, slotsPerVisibleLine(offsets))
    }

    @Test
    fun `总格子数不是行步长`() {
        // 这是缺陷本身：若实现返回 24（可见总数），本断言失败。
        val offsets = (0 until 6).flatMap { row -> List(4) { row * 300 } }
        assertEquals(4, slotsPerVisibleLine(offsets))
        assertEquals(24, offsets.size)
    }

    @Test
    fun `只有一行可见时返回该行格子数`() {
        assertEquals(3, slotsPerVisibleLine(listOf(0, 0, 0)))
    }

    @Test
    fun `末行不满时取最大组而非最小组`() {
        // 4 列，最后一行只有 1 个格子（列表末尾）。
        val offsets = listOf(0, 0, 0, 0, 300, 300, 300, 300, 600)
        assertEquals(4, slotsPerVisibleLine(offsets))
    }

    @Test
    fun `首个可见行被顶部裁掉只剩两格时取下面满行`() {
        // 向上滚动时首行可能只露出 2 格，下面几行仍是 4 格。
        val offsets = listOf(0, 0, 300, 300, 300, 300, 600, 600, 600, 600)
        assertEquals(4, slotsPerVisibleLine(offsets))
    }

    @Test
    fun `单格返回一`() {
        assertEquals(1, slotsPerVisibleLine(listOf(0)))
    }

    @Test
    fun `空列表兜底返回一`() {
        assertEquals(1, slotsPerVisibleLine(emptyList()))
    }
}
