package com.example.yumoflatimagemanager.feature.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WritingWindowPolicyTest {

    private val now = 1_700_000_000_000L

    // ==================== isRecentlyWritten ====================

    @Test
    fun `刚刚写入算命中`() {
        assertTrue(WritingWindowPolicy.isRecentlyWritten(now, now - 500L))
    }

    @Test
    fun `宽窗口内算命中`() {
        // 默认宽窗口 120 秒
        assertTrue(WritingWindowPolicy.isRecentlyWritten(now, now - 60_000L))
        assertTrue(WritingWindowPolicy.isRecentlyWritten(now, now - 120_000L))
    }

    @Test
    fun `超出宽窗口不算命中`() {
        assertFalse(WritingWindowPolicy.isRecentlyWritten(now, now - 120_001L))
        assertFalse(WritingWindowPolicy.isRecentlyWritten(now, now - 3_600_000L))
    }

    @Test
    fun `mtime 为 0 视为未知不算命中`() {
        assertFalse(WritingWindowPolicy.isRecentlyWritten(now, 0L))
    }

    @Test
    fun `mtime 为负视为未知不算命中`() {
        assertFalse(WritingWindowPolicy.isRecentlyWritten(now, -1L))
    }

    @Test
    fun `mtime 在未来视为时钟回拨不算命中`() {
        // 桌面上复制文件、时区错乱都可能造出"未来时间"；这种情况不能当成正在写
        assertFalse(WritingWindowPolicy.isRecentlyWritten(now, now + 1_000L))
        assertFalse(WritingWindowPolicy.isRecentlyWritten(now, now + 86_400_000L))
    }

    @Test
    fun `窗口参数非法不算命中`() {
        assertFalse(WritingWindowPolicy.isRecentlyWritten(now, now - 100L, window = 0L))
        assertFalse(WritingWindowPolicy.isRecentlyWritten(now, now - 100L, window = -1L))
    }

    // ==================== delayBeforeShowMs ====================

    @Test
    fun `未命中窗口不推迟`() {
        // 200 秒前写入，两个窗口都已过 → 不推迟
        assertEquals(0L, WritingWindowPolicy.delayBeforeShowMs(now, now - 200_000L))
        // 恰好 120 秒，落宽窗口边界 → 剩余 0
        assertEquals(0L, WritingWindowPolicy.delayBeforeShowMs(now, now - 120_000L))
    }

    @Test
    fun `mtime 未知不推迟`() {
        assertEquals(0L, WritingWindowPolicy.delayBeforeShowMs(now, 0L))
        assertEquals(0L, WritingWindowPolicy.delayBeforeShowMs(now, -5L))
    }

    @Test
    fun `mtime 在未来不推迟`() {
        assertEquals(0L, WritingWindowPolicy.delayBeforeShowMs(now, now + 1_000L))
    }

    @Test
    fun `推迟量取剩余窗口时间并被上限夹住`() {
        // 窄窗口 10s：刚写 1s → 剩 9s，但上限 2s，所以得 2s
        assertEquals(
            WritingWindowPolicy.MAX_DELAY_MS,
            WritingWindowPolicy.delayBeforeShowMs(now, now - 1_000L)
        )
    }

    @Test
    fun `窄窗口内按窄窗口算剩余`() {
        // 已写 9.5 秒：窄窗口（10s）只剩 0.5 秒；
        // 若错用宽窗口会算出 110.5 秒、被夹到 2 秒上限，白等 1.5 秒
        assertEquals(500L, WritingWindowPolicy.delayBeforeShowMs(now, now - 9_500L))
    }

    @Test
    fun `临近窗口末尾时推迟量接近 0`() {
        // 宽窗口 120s，已写 119.9s → 剩 0.1s
        val d = WritingWindowPolicy.delayBeforeShowMs(now, now - 119_900L)
        assertTrue("应接近 0，实际 $d", d in 0..200L)
    }

    @Test
    fun `推迟量永不为负`() {
        for (age in listOf(1L, 1_000L, 9_999L, 10_000L, 60_000L, 119_999L, 120_000L, 120_001L)) {
            val d = WritingWindowPolicy.delayBeforeShowMs(now, now - age)
            assertTrue("age=$age 给出负推迟 $d", d >= 0L)
            assertTrue("age=$age 超过上限 $d", d <= WritingWindowPolicy.MAX_DELAY_MS)
        }
    }
}
