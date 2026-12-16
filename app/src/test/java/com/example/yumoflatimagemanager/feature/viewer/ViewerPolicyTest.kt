package com.example.yumoflatimagemanager.feature.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 查看器纯策略（ADR 0039）：档位、深解码护栏、像素化过渡、入场页自动播放。
 * 这些是 CONTEXT.md 的不变量（入场页严格一次、像素画不参与过渡、解码大小护栏）。
 */
class ViewerPolicyTest {

    // ==================== 档位 ====================

    @Test
    fun `2048 及以下不算高分辨率 2049 起算`() {
        assertFalse(ViewerPolicy.isHighResolution(2048, 2048))
        assertTrue(ViewerPolicy.isHighResolution(2049, 100))
        assertTrue(ViewerPolicy.isHighResolution(100, 2049))
    }

    @Test
    fun `4096 及以下不算超高 4097 起算`() {
        assertFalse(ViewerPolicy.isUltraHighResolution(4096, 4096))
        assertTrue(ViewerPolicy.isUltraHighResolution(4097, 100))
        assertTrue(ViewerPolicy.isUltraHighResolution(100, 4097))
    }

    @Test
    fun `内存低于阈值取大档初始尺寸 否则小档`() {
        assertEquals(1024, ViewerPolicy.initialDecodeSize(0.799f))
        assertEquals(512, ViewerPolicy.initialDecodeSize(0.8f))
        assertEquals(512, ViewerPolicy.initialDecodeSize(0.95f))
    }

    // ==================== 深解码 ====================

    @Test
    fun `解码大小不超护栏时不降采样`() {
        // 4096x4096x4 = 64MB ≤ 128MB
        assertEquals(1, ViewerPolicy.deepDecodeSampleSize(4096, 4096))
    }

    @Test
    fun `超护栏时翻倍到最长边不超过目标`() {
        // 10000x10000x4 = 400MB > 128MB → 最长边需 ≤8192 → sampleSize=2
        assertEquals(2, ViewerPolicy.deepDecodeSampleSize(10000, 10000))
        // 20000x20000x4 = 1.6GB > 128MB，最长边 20000 需 ≤8192 → sampleSize=4
        assertEquals(4, ViewerPolicy.deepDecodeSampleSize(20000, 20000))
    }

    @Test
    fun `深解码触发点在 fadeStart 的 95%`() {
        assertFalse(ViewerPolicy.shouldDeepDecode(scale = 0.94f, fadeStart = 1.0f))
        assertTrue(ViewerPolicy.shouldDeepDecode(scale = 0.96f, fadeStart = 1.0f))
    }

    // ==================== 像素化过渡 ====================

    @Test
    fun `pixelMix 在过渡带前为0 中为半 后为1`() {
        val ceiling = 10f
        // fadeStart=5, fadeEnd=6.5
        assertEquals(0f, ViewerPolicy.pixelMix(4f, ceiling), 1e-4f)
        assertEquals(1f, ViewerPolicy.pixelMix(7f, ceiling), 1e-4f)
        val mid = ViewerPolicy.pixelMix(5.75f, ceiling)
        assertTrue("中点应在(0,1)之间，实际=$mid", mid > 0f && mid < 1f)
    }

    @Test
    fun `pixelMix 对 scale 越界做 clamp`() {
        assertEquals(0f, ViewerPolicy.pixelMix(-100f, 10f), 1e-4f)
        assertEquals(1f, ViewerPolicy.pixelMix(100f, 10f), 1e-4f)
    }

    @Test
    fun `像素画不参与像素化过渡 任何缩放都满档`() {
        // CONTEXT「像素画」：本来就恒定最近邻，不能跟着普通照片走"平滑→方块"渐变。
        val ceiling = 10f
        assertEquals(1f, ViewerPolicy.pixelMixFor(isPixelArt = true, scale = 1f, ceiling = ceiling), 1e-4f)
        assertEquals(1f, ViewerPolicy.pixelMixFor(isPixelArt = true, scale = 5.75f, ceiling = ceiling), 1e-4f)
        assertEquals(1f, ViewerPolicy.pixelMixFor(isPixelArt = true, scale = 100f, ceiling = ceiling), 1e-4f)
        // 普通图不受影响：过渡带前仍为 0
        assertEquals(0f, ViewerPolicy.pixelMixFor(isPixelArt = false, scale = 1f, ceiling = ceiling), 1e-4f)
    }

    // ==================== 入场页自动播放（CONTEXT 不变量） ====================

    @Test
    fun `入场页且未滑离时自动播放`() {
        assertTrue(ViewerPolicy.shouldAutoPlay(position = 2, entryPageIndex = 2, hasLeftEntryPage = false))
    }

    @Test
    fun `滑离入场页后不再自动播放`() {
        assertFalse(ViewerPolicy.shouldAutoPlay(position = 2, entryPageIndex = 2, hasLeftEntryPage = true))
    }

    @Test
    fun `非入场页不自动播放`() {
        assertFalse(ViewerPolicy.shouldAutoPlay(position = 3, entryPageIndex = 2, hasLeftEntryPage = false))
    }
}
