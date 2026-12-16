package com.example.yumoflatimagemanager.feature.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ViewerPlaceholderPolicyTest {

    // ==================== fitSize ====================

    @Test
    fun `横图按宽度适配`() {
        // 4000x3000 放进 1080x1920：宽度方向 0.27、高度方向 0.64，取小者 → 宽满、高约 810。
        // 注意 float 下 1080/4000 略大于 0.27，ceil 后是 811——这一像素差正是要夹在视图内的原因
        val r = ViewerPlaceholderPolicy.fitSize(4000, 3000, 1080, 1920)!!
        assertEquals(1080, r[0])
        assertEquals(811, r[1])
    }

    @Test
    fun `竖图按高度适配`() {
        // 3000x4000 放进 1080x1920：宽 0.36、高 0.48，取小者 → 高满、宽 1440 > 视图宽
        // 实际取宽方向 0.36 → 1080x1440
        val r = ViewerPlaceholderPolicy.fitSize(3000, 4000, 1080, 1920)!!
        assertEquals(1080, r[0])
        assertEquals(1440, r[1])
    }

    @Test
    fun `正方形取短边方向适配`() {
        val r = ViewerPlaceholderPolicy.fitSize(1000, 1000, 1080, 1920)!!
        assertEquals(1080, r[0])
        assertEquals(1080, r[1])
    }

    @Test
    fun `长条图按宽度适配且高度很小`() {
        // 8000x2000 放进 1080x1920：宽 0.135、高 0.96 → 取 0.135 → 1080x270
        val r = ViewerPlaceholderPolicy.fitSize(8000, 2000, 1080, 1920)!!
        assertEquals(1080, r[0])
        assertEquals(270, r[1])
    }

    @Test
    fun `结果绝不超过视图尺寸`() {
        // ceil 可能多出 1px；必须夹掉，否则触发一次多余布局。
        // 1053 与 1071 是实测会让 float 算出 1080.0001、ceil 后变 1081 的宽度；
        // 19/23/25 是同样会算出 1920.0001 的高度。少了夹取这几组就会越界。
        val widths = listOf(3, 7, 13, 999, 1053, 1071, 4000)
        val heights = listOf(3, 7, 13, 19, 23, 999, 3000)
        for (sw in widths) {
            for (sh in heights) {
                val r = ViewerPlaceholderPolicy.fitSize(sw, sh, 1080, 1920)!!
                assert(r[0] in 1..1080) { "宽越界: ${r[0]} for $sw x $sh" }
                assert(r[1] in 1..1920) { "高越界: ${r[1]} for $sw x $sh" }
            }
        }
    }

    @Test
    fun `源图尺寸非法返回 null`() {
        assertNull(ViewerPlaceholderPolicy.fitSize(0, 3000, 1080, 1920))
        assertNull(ViewerPlaceholderPolicy.fitSize(4000, 0, 1080, 1920))
        assertNull(ViewerPlaceholderPolicy.fitSize(-1, 3000, 1080, 1920))
    }

    @Test
    fun `视图尺寸非法返回 null`() {
        assertNull(ViewerPlaceholderPolicy.fitSize(4000, 3000, 0, 1920))
        assertNull(ViewerPlaceholderPolicy.fitSize(4000, 3000, 1080, 0))
        assertNull(ViewerPlaceholderPolicy.fitSize(4000, 3000, -5, 1920))
    }

    @Test
    fun `极小源图放大后仍不超视图`() {
        // 1x1 源图放大会得到 1080x1080（正方形取宽方向）
        val r = ViewerPlaceholderPolicy.fitSize(1, 1, 1080, 1920)!!
        assertEquals(1080, r[0])
        assertEquals(1080, r[1])
    }

    @Test
    fun `极端细长源图宽度仍为整屏`() {
        val r = ViewerPlaceholderPolicy.fitSize(100000, 10, 1080, 1920)!!
        assertEquals(1080, r[0])
        assertEquals(1, r[1])   // 1080*10/100000 = 0.108 → ceil = 1
    }

    // ==================== thumbnailEdge ====================

    @Test
    fun `缩略图边长取短边`() {
        assertEquals(810, ViewerPlaceholderPolicy.thumbnailEdge(1080, 810))
        assertEquals(270, ViewerPlaceholderPolicy.thumbnailEdge(1080, 270))
    }

    @Test
    fun `缩略图边长下限 128`() {
        assertEquals(
            ViewerPlaceholderPolicy.MIN_THUMB_EDGE,
            ViewerPlaceholderPolicy.thumbnailEdge(1080, 10)
        )
    }

    @Test
    fun `缩略图边长上限 1024`() {
        assertEquals(
            ViewerPlaceholderPolicy.MAX_THUMB_EDGE,
            ViewerPlaceholderPolicy.thumbnailEdge(4000, 3000)
        )
    }

    @Test
    fun `缩略图边长遇到非法尺寸给兜底值`() {
        assertEquals(
            ViewerPlaceholderPolicy.DEFAULT_THUMB_EDGE,
            ViewerPlaceholderPolicy.thumbnailEdge(0, 810)
        )
        assertEquals(
            ViewerPlaceholderPolicy.DEFAULT_THUMB_EDGE,
            ViewerPlaceholderPolicy.thumbnailEdge(1080, -3)
        )
    }
}
