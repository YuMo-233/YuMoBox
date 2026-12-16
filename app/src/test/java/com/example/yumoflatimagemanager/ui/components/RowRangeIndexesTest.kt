package com.example.yumoflatimagemanager.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「精确区间模式」的格子展开（`collectRowRangeIndexes`）。
 *
 * 守的是 prewarmRowsBlocking 的 rowRange 路径：拖动跟手每步只进几行，
 * 调用方（preparePx）直接给"本步即将进屏"的索引区间，函数只把它映射成格子下标。
 * 三条不变量——不越界（末尾/负向越界过滤掉，不抛）、不扩窗（严格等于区间内合法下标）、
 * 保序去重（区间内每个下标恰好一次）。这三条任一破坏都会直接表现为落地帧露洋红或空转。
 */
class RowRangeIndexesTest {

    private val cols = 4
    private val size = 100

    @Test
    fun `区间内下标原样保序展开`() {
        val r = collectRowRangeIndexes(size, cols, 12..15)
        assertEquals(listOf(12, 13, 14, 15), r)
    }

    @Test
    fun `末尾越界下标被截断不抛`() {
        // 相册 100 格，请求 96..120，只保留 96..99
        val r = collectRowRangeIndexes(size, cols, 96..120)
        assertEquals(listOf(96, 97, 98, 99), r)
    }

    @Test
    fun `负向下标被过滤`() {
        val r = collectRowRangeIndexes(size, cols, -5..6)
        assertEquals((0..6).toList(), r)
    }

    @Test
    fun `区间完全越界返回空`() {
        assertTrue(collectRowRangeIndexes(size, cols, 200..300).isEmpty())
        assertTrue(collectRowRangeIndexes(size, cols, -100..-50).isEmpty())
    }

    @Test
    fun `空区间返回空`() {
        assertTrue(collectRowRangeIndexes(size, cols, 5..4).isEmpty())
    }

    @Test
    fun `非法参数返回空`() {
        assertTrue(collectRowRangeIndexes(0, cols, 0..10).isEmpty())
        assertTrue(collectRowRangeIndexes(size, 0, 0..10).isEmpty())
    }

    @Test
    fun `单元素区间`() {
        assertEquals(listOf(42), collectRowRangeIndexes(size, cols, 42..42))
    }

    @Test
    fun `无重复无越界不变量`() {
        val r = collectRowRangeIndexes(size, cols, 3..250)
        assertEquals(r.distinct().size, r.size)          // 无重复
        assertTrue(r.all { it in 0 until size })          // 无越界
        assertEquals(r.first(), 3)
        assertEquals(r.last(), size - 1)
    }
}
