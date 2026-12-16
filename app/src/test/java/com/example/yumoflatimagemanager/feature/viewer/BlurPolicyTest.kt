package com.example.yumoflatimagemanager.feature.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlurPolicyTest {

    // ==================== shouldBlur ====================

    @Test
    fun `放大超过 12 倍才糊`() {
        // 1.2 是"不必糊"的上限：恰好 1.2 不算超过
        assertFalse(BlurPolicy.shouldBlur(500, 600))
    }

    @Test
    fun `恰好等于阈值不糊`() {
        assertFalse(BlurPolicy.shouldBlur(1000, 1200))
    }

    @Test
    fun `明显放大时糊`() {
        // 128px 缩略图铺到 1080px：8.4 倍，必须糊
        assertTrue(BlurPolicy.shouldBlur(128, 1080))
    }

    @Test
    fun `缩略图比显示还大不糊`() {
        assertFalse(BlurPolicy.shouldBlur(1024, 500))
    }

    @Test
    fun `尺寸非法不糊`() {
        assertFalse(BlurPolicy.shouldBlur(0, 1080))
        assertFalse(BlurPolicy.shouldBlur(128, 0))
        assertFalse(BlurPolicy.shouldBlur(-1, 1080))
        assertFalse(BlurPolicy.shouldBlur(128, -1))
    }

    // ==================== blurTargetEdge ====================

    @Test
    fun `模糊目标边长封顶 300`() {
        // 缩略图比 300 大：缩到 300 就够，别在更大的图上白烧 CPU
        assertEquals(300, BlurPolicy.blurTargetEdge(1024))
        assertEquals(300, BlurPolicy.blurTargetEdge(301))
    }

    @Test
    fun `缩略图比 300 小时保持原尺寸`() {
        // 只缩不放：放大再糊没有意义，反而更慢
        assertEquals(128, BlurPolicy.blurTargetEdge(128))
        assertEquals(300, BlurPolicy.blurTargetEdge(300))
    }

    // ==================== blurRadius ====================

    @Test
    fun `模糊半径随放大倍数上升`() {
        // 方向性断言：放得越大，需要的糊半径越大（至少不减少）
        val r2 = BlurPolicy.blurRadius(512, 1080)
        val r4 = BlurPolicy.blurRadius(128, 1080)
        assertTrue("放大倍数更大时半径不应更小: r2=$r2 r4=$r4", r4 >= r2)
    }

    @Test
    fun `模糊半径至少为 1`() {
        // 只要决定要糊，就不会给出 0（否则等于没糊）。
        // 300px 目标放大到 400px，倍数 1.33 → 四舍五入仍是 1
        assertEquals(1, BlurPolicy.blurRadius(300, 400))
    }

    @Test
    fun `模糊半径不超过上限`() {
        assertEquals(BlurPolicy.MAX_BLUR_RADIUS, BlurPolicy.blurRadius(1, 100000))
    }
}
