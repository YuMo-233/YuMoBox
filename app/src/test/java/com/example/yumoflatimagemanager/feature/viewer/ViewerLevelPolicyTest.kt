package com.example.yumoflatimagemanager.feature.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerLevelPolicyTest {

    // ==================== baseDecodeEdge ====================

    @Test
    fun `普通图按 3072 打底`() {
        assertEquals(3072, ViewerLevelPolicy.baseDecodeEdge(4000, 3000))
    }

    @Test
    fun `普通超高分辨率图按 6144 打底`() {
        // 边长 > 8192 但不是长条
        assertEquals(6144, ViewerLevelPolicy.baseDecodeEdge(10000, 9000))
    }

    @Test
    fun `长条图按 4096 打底`() {
        // 8000x2000，倍率 4 > 3，长边未过 8192，落在"普通长条"档
        assertEquals(4096, ViewerLevelPolicy.baseDecodeEdge(8000, 2000))
    }

    @Test
    fun `长条图超过 8192 用 6144`() {
        assertEquals(6144, ViewerLevelPolicy.baseDecodeEdge(9000, 2000))
    }

    @Test
    fun `超长条图超过 12288 用 8192`() {
        assertEquals(8192, ViewerLevelPolicy.baseDecodeEdge(20000, 2000))
    }

    @Test
    fun `零尺寸回退 3072`() {
        assertEquals(3072, ViewerLevelPolicy.baseDecodeEdge(0, 0))
        assertEquals(3072, ViewerLevelPolicy.baseDecodeEdge(-1, 100))
    }

    // ==================== progressAlpha ====================

    @Test
    fun `进度层淡出起点是全不透明`() {
        assertEquals(1.0f, ViewerLevelPolicy.progressAlpha(0f), 0.0001f)
    }

    @Test
    fun `进度层淡出终点不降到零`() {
        val end = ViewerLevelPolicy.progressAlpha(1f)
        assertEquals(ViewerLevelPolicy.PROGRESS_FADE_END_ALPHA, end, 0.0001f)
        assertTrue("终点必须 > 0，避免末帧硬切", end > 0f)
    }

    @Test
    fun `进度层淡出单调下降且越界被夹住`() {
        val mid = ViewerLevelPolicy.progressAlpha(0.5f)
        assertTrue(mid < 1f && mid > ViewerLevelPolicy.PROGRESS_FADE_END_ALPHA)
        // 越界输入不应产生超出端点的值
        assertEquals(1f, ViewerLevelPolicy.progressAlpha(-3f), 0.0001f)
        assertEquals(
            ViewerLevelPolicy.PROGRESS_FADE_END_ALPHA,
            ViewerLevelPolicy.progressAlpha(9f),
            0.0001f
        )
    }

    // ==================== shouldPreferRegion ====================

    @Test
    fun `放大超过一屏一源像素才走区域解码`() {
        assertTrue(ViewerLevelPolicy.shouldPreferRegion(1.01f))
        assertFalse(ViewerLevelPolicy.shouldPreferRegion(1.0f))
        assertFalse(ViewerLevelPolicy.shouldPreferRegion(0.5f))
    }

    // ==================== isDecodeGoodEnough ====================

    @Test
    fun `达到源图九成就算够清晰`() {
        assertTrue(ViewerLevelPolicy.isDecodeGoodEnough(decodedEdge = 900, sourceEdge = 1000))
        assertFalse(ViewerLevelPolicy.isDecodeGoodEnough(decodedEdge = 800, sourceEdge = 1000))
    }

    @Test
    fun `源图尺寸未知时视为够清晰不再重解`() {
        assertTrue(ViewerLevelPolicy.isDecodeGoodEnough(decodedEdge = 100, sourceEdge = 0))
    }
}
