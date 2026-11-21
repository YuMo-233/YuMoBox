package com.example.yumoflatimagemanager.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 低清预取候选行顺序（`GridLowResPreloader.buildPrefetchCandidates`）。
 *
 * 守的是曾真实存在的结构性 bug：入队受在途上限（24）截断，固定升序时
 * 向下滚的近端恰好在队首（恰好正确），向上滚的队首却是窗口最远端——
 * 真正下一帧要进屏的行排在截断线之外（实测上甩洋红 18 > 下甩 11 格）。
 * 改为「按距视口由近及远」后，两个方向首元素都应当紧贴可见窗。
 */
class PrefetchOrderTest {

    private val cols = 4

    private fun first(candidates: List<Int>) = candidates.first()
    private fun second(candidates: List<Int>) = candidates.getOrNull(1)

    @Test
    fun `向下滚首元素紧贴可见窗末尾下方`() {
        // 可见首格=0（第 0 行）末格=3（第 0 行），向下滚 → 前方窗口第 1 行起
        val c = buildPrefetchCandidates(
            down = true, first = 0, last = 3, columnCount = cols,
            aheadRows = 6, behindRows = 3, imagesSize = 100
        )
        // 近端（第 1 行的 0~3 列）应在队首
        assertEquals(listOf(4, 5, 6, 7), c.take(4))
    }

    @Test
    fun `向上滚首元素紧贴可见窗上方由近及远`() {
        // 可见首格=16（第 4 行）末格=19（第 4 行），向上滚 → 前方窗口第 3 行起
        val c = buildPrefetchCandidates(
            down = false, first = 16, last = 19, columnCount = cols,
            aheadRows = 6, behindRows = 3, imagesSize = 100
        )
        // **缺陷本身**：旧实现固定升序 → 队首是窗口最远端（第 0 行），
        // 近端（第 3 行）排在截断线外。修复后首元素必须是第 3 行。
        assertEquals(listOf(12, 13, 14, 15), c.take(4))
    }

    @Test
    fun `向上滚次近是再上一行保持降序`() {
        val c = buildPrefetchCandidates(
            down = false, first = 16, last = 19, columnCount = cols,
            aheadRows = 6, behindRows = 3, imagesSize = 100
        )
        // 队首行是第 3 行 [12,13,14,15]（行内按列升序），次行必须是第 2 行，
        // 不是回到窗口最远端第 0 行
        assertEquals(13, second(c))          // 第 3 行第 1 列
        assertEquals(listOf(8, 9, 10, 11), c.subList(4, 8))
    }

    @Test
    fun `进屏提示排在一切候选之前`() {
        // 可见第 0 行，向下滚；但宿主写入 hint 指向第 5 行（落点 20~23）
        val c = buildPrefetchCandidates(
            down = true, first = 0, last = 3, columnCount = cols,
            aheadRows = 6, behindRows = 3, imagesSize = 100,
            hintRange = 20..23, hintCap = cols * 24
        )
        assertEquals(listOf(20, 21, 22, 23), c.take(4))
    }

    @Test
    fun `进屏提示超过上限被截断`() {
        // hintCap=2 时只取 20、21，其余丢弃
        val c = buildPrefetchCandidates(
            down = true, first = 0, last = 3, columnCount = cols,
            aheadRows = 6, behindRows = 3, imagesSize = 100,
            hintRange = 20..23, hintCap = 2
        )
        assertEquals(20, c[0])
        assertEquals(21, c[1])
        // hint 用尽后回到常规窗口（第 1 行起）
        assertTrue(c.subList(2, 6).containsAll(listOf(4, 5, 6, 7)))
    }

    @Test
    fun `可见窗内的格子不进入候选`() {
        val c = buildPrefetchCandidates(
            down = true, first = 8, last = 11, columnCount = cols,
            aheadRows = 6, behindRows = 3, imagesSize = 100
        )
        // 可见行（第 2 行 8~11）不该出现在候选里
        assertTrue((8..11).none { it in c })
    }

    @Test
    fun `负行与末行之后越界被过滤`() {
        // 滚到第 0 行向上 → 前方窗口含负行；末尾含末行之后
        val c = buildPrefetchCandidates(
            down = false, first = 4, last = 7, columnCount = cols,
            aheadRows = 6, behindRows = 6, imagesSize = 12
        )
        assertTrue("候选全在 0..11 内", c.all { it in 0 until 12 })
    }

    @Test
    fun `无重复`() {
        // ahead 与 behind 窗口可能重叠（小屏），LinkedHashSet 去重
        val c = buildPrefetchCandidates(
            down = true, first = 0, last = 3, columnCount = cols,
            aheadRows = 32, behindRows = 32, imagesSize = 100
        )
        assertEquals("去重后大小 = 元素个数", c.size, c.toSet().size)
    }

    @Test
    fun `两方向近端行都在队首`() {
        // 同一可见窗，两方向首元素都应紧贴可见窗（一个在末行下方、一个在首行上方）
        val downC = buildPrefetchCandidates(
            down = true, first = 16, last = 19, columnCount = cols,
            aheadRows = 6, behindRows = 3, imagesSize = 100
        )
        val upC = buildPrefetchCandidates(
            down = false, first = 16, last = 19, columnCount = cols,
            aheadRows = 6, behindRows = 3, imagesSize = 100
        )
        // 向下滚近端 = 第 5 行（末行下方）；向上滚近端 = 第 3 行（首行上方）
        assertEquals(20, first(downC))
        assertEquals(12, first(upC))
        assertEquals(21, second(downC))
        assertEquals(13, second(upC))
        // 两个方向的整段首行都紧贴可见窗
        assertEquals(listOf(20, 21, 22, 23), downC.take(4))
        assertEquals(listOf(12, 13, 14, 15), upC.take(4))
    }
}
