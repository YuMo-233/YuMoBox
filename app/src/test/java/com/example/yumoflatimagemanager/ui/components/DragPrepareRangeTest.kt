package com.example.yumoflatimagemanager.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 拖动跟手预备区间（`dragPrepareRange`）。
 *
 * 守的是「行数背离零取整」——旧实现 `(step / rowH).toInt()` 直接朝零截断：
 * 每步 -4.4 行变成 -4 行，每步欠 0.4 行没备到，累积到最后一帧缺口无人补，
 * 落地帧露洋红（实测恒 3 格 = 恰好一行少 1 格）。改为 floor/ceil 后，
 * 小数行被整行盖住，连续多步合计覆盖 = 步长合计的上整。
 */
class DragPrepareRangeTest {

    private val cols = 4
    private val rowH = 271.5f   // 详情页实测行高（px）

    @Test
    fun `向上滚 -4点4 行按 -5 行备（不截断成 -4）`() {
        val step = -4.4f * rowH
        val r = dragPrepareRange(step, rowH, firstIdx = 40, lastIdx = 43, columnCount = cols)
        // 旧实现给 24..39（-4 行）；修复后给 20..39（-5 行）
        assertEquals(20, r!!.first)
        assertEquals(39, r.last)
    }

    @Test
    fun `向下滚 +4点4 行按 5 行备`() {
        val step = 4.4f * rowH
        val r = dragPrepareRange(step, rowH, firstIdx = 8, lastIdx = 11, columnCount = cols)
        // 末格 11 之后 5 行 → 12..31
        assertEquals(12, r!!.first)
        assertEquals(31, r.last)
    }

    @Test
    fun `整行步长不受取整影响`() {
        val step = -4f * rowH
        val r = dragPrepareRange(step, rowH, firstIdx = 40, lastIdx = 43, columnCount = cols)
        assertEquals(24, r!!.first)   // 40 - 16
        assertEquals(39, r.last)
    }

    @Test
    fun `连续十步 -4点4 行合计覆盖 44 行`() {
        // 模拟拖动：可见窗逐帧上移，每步 -4.4 行。旧实现每步只备 4 行 → 累计 40 行，
        // 与真实位移 44 行差 4 行；修复后每步备 5 行 → 累计 50 ≥ 44，无缺口。
        var first = 200
        var totalPrepared = 0
        repeat(10) {
            val step = -4.4f * rowH
            val r = dragPrepareRange(step, rowH, firstIdx = first, lastIdx = first + 3, columnCount = cols)!!
            totalPrepared += (r.last - r.first + 1)
            first -= 5 * cols   // 可见窗按真实 4.4 行 ≈ 上移一行取整后的位置推进
        }
        // 10 步真实位移 = 44 行 = 176 格；备的量必须 ≥ 它
        assertEquals("每步备满 5 行 × 10 步 = 200 格", 200, totalPrepared)
    }

    @Test
    fun `位移过小不预备`() {
        assertNull(dragPrepareRange(0.3f, rowH, 0, 3, cols))
        assertNull(dragPrepareRange(-0.4f, rowH, 0, 3, cols))
    }

    @Test
    fun `行高非法不预备`() {
        assertNull(dragPrepareRange(-100f, 0f, 0, 3, cols))
    }

    @Test
    fun `单帧行数被 maxRows 钳制`() {
        // 瞬跳一次几千像素，不能按实际行数备几万格
        val r = dragPrepareRange(-50000f, rowH, firstIdx = 5000, lastIdx = 5003, columnCount = cols)
        assertEquals(-12, (r!!.first - 5000) / cols)   // 正好 -12 行
        assertEquals(4999, r.last)
    }

    @Test
    fun `向下滚整段紧贴可见窗末尾`() {
        val r = dragPrepareRange(4.4f * rowH, rowH, firstIdx = 0, lastIdx = 3, columnCount = cols)
        assertEquals("第一格紧贴末格之后", 4, r!!.first)
    }
}
