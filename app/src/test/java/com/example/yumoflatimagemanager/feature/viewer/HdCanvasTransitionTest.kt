package com.example.yumoflatimagemanager.feature.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 画布换尺寸的几何换算钉死。
 *
 * 这些数字出错时的表现是"高清图一到，用户正看的地方跳到别处"或"画面被裁掉一部分"，
 * 都是肉眼立刻能看出来、事后极难复现的毛病，所以每个关键分支都写死期望值。
 */
class HdCanvasTransitionTest {

    private val viewW = 1080
    private val viewH = 2400

    /** 按 PhotoView 的变换语义把一个归一化点投到屏幕，用来验证"锚点没动"。 */
    private fun screenOf(rect: CanvasRect, u: Float, v: Float, t: CanvasTransform): FloatArray {
        val px = rect.left + u * rect.width
        val py = rect.top + v * rect.height
        return floatArrayOf(
            t.scale * px + (1f - t.scale) * t.focusX,
            t.scale * py + (1f - t.scale) * t.focusY,
        )
    }

    @Test
    fun `横图竖图拖到不同位置后按真实显示区域还原焦点`() {
        for ((w, h) in listOf(150 to 300, 300 to 150, 300 to 300, 60 to 300)) {
            val fit = HdCanvasTransition.fitRect(w, h, viewW, viewH)!!
            val cx = viewW / 2f
            val cy = viewH / 2f
            val zoom = 8f
            val displayed = CanvasRect(cx - fit.width * zoom * 0.35f, cy - fit.height * zoom * 0.60f,
                fit.width * zoom, fit.height * zoom)
            val plan = HdCanvasTransition.plan(w, h, zoom, cx, cy, w * 10 + 2, h * 10,
                viewW, viewH, 1f, 10f, displayedRect = displayed)!!
            assertEquals(zoom, plan.target.scale, 0f)
            val point = screenOf(plan.newRect, 0.35f, 0.60f, plan.target)
            assertEquals(cx, point[0], 0.5f)
            assertEquals(cy, point[1], 0.5f)
        }
    }

    @Test
    fun `适配矩形与 PhotoView 的 FIT_CENTER 同口径`() {
        // 方图：宽贴合 1080，上下留白各 660。
        val square = HdCanvasTransition.fitRect(1024, 1024, viewW, viewH)!!
        assertEquals(0f, square.left, 0.01f)
        assertEquals(660f, square.top, 0.01f)
        assertEquals(1080f, square.width, 0.01f)
        assertEquals(1080f, square.height, 0.01f)
        // 竖图：宽贴合 1080，高 1440，上下留白各 480。
        val portrait = HdCanvasTransition.fitRect(2304, 3072, viewW, viewH)!!
        assertEquals(0f, portrait.left, 0.01f)
        assertEquals(480f, portrait.top, 0.01f)
        assertEquals(1080f, portrait.width, 0.01f)
        assertEquals(1440f, portrait.height, 0.01f)
    }

    @Test
    fun `非法尺寸返回 null`() {
        assertNull(HdCanvasTransition.fitRect(0, 100, viewW, viewH))
        assertNull(HdCanvasTransition.fitRect(100, 0, viewW, viewH))
        assertNull(HdCanvasTransition.fitRect(100, 100, 0, viewH))
        assertNull(HdCanvasTransition.fitRect(100, 100, viewW, 0))
        assertNull(
            HdCanvasTransition.plan(0, 768, 1f, 540f, 1200f, 3072, 2304, viewW, viewH, 1f, 10f)
        )
        assertNull(
            HdCanvasTransition.plan(1024, 768, 1f, 540f, 1200f, 3072, 2304, 0, viewH, 1f, 10f)
        )
    }

    @Test
    fun `同比例放大不换画布`() {
        // 预览 1024×768 → 高清 3072×2304，同一 4:3，适配矩形一模一样。
        val oldRect = HdCanvasTransition.fitRect(1024, 768, viewW, viewH)!!
        val newRect = HdCanvasTransition.fitRect(3072, 2304, viewW, viewH)!!
        assertTrue(HdCanvasTransition.sameCanvas(oldRect, newRect))
        val plan = HdCanvasTransition.plan(1024, 768, 1f, 540f, 1200f, 3072, 2304, viewW, viewH, 1f, 10f)!!
        assertFalse(plan.canvasChanged)
    }

    @Test
    fun `横竖比例不同要换画布`() {
        // 预览是方形缩略图，高清是竖图：适配高度从 1080 变成 1440。
        val plan = HdCanvasTransition.plan(1024, 1024, 1f, 540f, 1200f, 2304, 3072, viewW, viewH, 1f, 10f)!!
        assertTrue(plan.canvasChanged)
        assertEquals(1080f, plan.oldRect.height, 0.01f)
        assertEquals(1440f, plan.newRect.height, 0.01f)
    }

    @Test
    fun `宽高比从方到横画布高度收窄`() {
        // 云图典型场景：方形缩略图 → 3:2 原图，画布高度 1080 → 810。
        val plan = HdCanvasTransition.plan(1024, 1024, 1f, 540f, 1200f, 3072, 2048, viewW, viewH, 1f, 10f)!!
        assertTrue(plan.canvasChanged)
        assertEquals(720f, plan.newRect.height, 0.01f)
        assertEquals(840f, plan.newRect.top, 0.01f)
    }

    @Test
    fun `锚点在中心且未放大时目标是适配态`() {
        val plan = HdCanvasTransition.plan(1024, 1024, 1f, 540f, 1200f, 2304, 3072, viewW, viewH, 1f, 10f)!!
        assertEquals(1f, plan.target.scale, 0.0001f)
        assertEquals(540f, plan.target.focusX, 0.01f)
        assertEquals(1200f, plan.target.focusY, 0.01f)
        // 图像中心仍落在视口中心。
        val s = screenOf(plan.newRect, 0.5f, 0.5f, plan.target)
        assertEquals(540f, s[0], 0.5f)
        assertEquals(1200f, s[1], 0.5f)
    }

    @Test
    fun `锚点偏一侧且已放大时屏幕坐标不动`() {
        // 4:3 画布、放大 3 倍、盯着偏左的一点。
        val plan = HdCanvasTransition.plan(1024, 768, 3f, 200f, 1200f, 1024, 768, viewW, viewH, 1f, 10f)!!
        assertEquals(3f, plan.target.scale, 0.0001f)
        assertEquals(200f / 1080f, plan.anchorU, 0.0001f)
        assertEquals(0.5f, plan.anchorV, 0.0001f)
        val s = screenOf(plan.newRect, plan.anchorU, plan.anchorV, plan.target)
        assertEquals(200f, s[0], 0.5f)
        assertEquals(1200f, s[1], 0.5f)
    }

    @Test
    fun `比例变化且已放大时锚点仍不动`() {
        // 方形预览放大 2 倍看偏左区域 → 换成 3:2 高清，画布变矮，锚点屏幕坐标不变。
        // 横向偏一侧、纵向取图心：3:2 的画布放大 2 倍后仍矮于视口，纵向只能居中（没有可平移的余地）
        val anchorX = 300f
        val anchorY = 1200f
        val oldRect = HdCanvasTransition.fitRect(1024, 1024, viewW, viewH)!!
        val plan = HdCanvasTransition.plan(1024, 1024, 2f, anchorX, anchorY, 3072, 2048, viewW, viewH, 1f, 10f)!!
        assertEquals(2f, plan.target.scale, 0.0001f)
        val uv = HdCanvasTransition.normalizedOnImage(oldRect, anchorX, anchorY)
        assertEquals(uv[0], plan.anchorU, 0.0001f)
        assertEquals(uv[1], plan.anchorV, 0.0001f)
        val s = screenOf(plan.newRect, plan.anchorU, plan.anchorV, plan.target)
        assertEquals(anchorX, s[0], 0.5f)
        assertEquals(anchorY, s[1], 0.5f)
    }

    @Test
    fun `一 比 一 不变时目标就是原样`() {
        val plan = HdCanvasTransition.plan(3072, 2304, 1f, 540f, 1200f, 3072, 2304, viewW, viewH, 1f, 10f)!!
        assertFalse(plan.canvasChanged)
        assertEquals(1f, plan.target.scale, 0.0001f)
        assertEquals(0f, plan.oldRect.left - plan.newRect.left, 0.001f)
        assertEquals(0f, plan.oldRect.height - plan.newRect.height, 0.001f)
    }

    @Test
    fun `超出缩放上限的倍率被夹回上限`() {
        assertEquals(10f, HdCanvasTransition.targetScale(12f, 1f, 10f), 0.0001f)
        assertEquals(1f, HdCanvasTransition.targetScale(0.2f, 1f, 10f), 0.0001f)
        assertEquals(1f, HdCanvasTransition.targetScale(Float.NaN, 1f, 10f), 0.0001f)
        assertEquals(1f, HdCanvasTransition.targetScale(1f, 0f, 0f), 0.0001f)
    }

    @Test
    fun `归一化坐标正反算自洽`() {
        val rect = HdCanvasTransition.fitRect(1024, 768, viewW, viewH)!!
        val uv = HdCanvasTransition.normalizedOnImage(rect, 200f, 1000f)
        val px = rect.left + uv[0] * rect.width
        val py = rect.top + uv[1] * rect.height
        assertEquals(200f, px, 0.01f)
        assertEquals(1000f, py, 0.01f)
    }

    @Test
    fun `任意锚点与倍率下画面都不越界`() {
        val views = listOf(1080 to 2400, 2400 to 1080)
        val images = listOf(1024 to 768, 1024 to 1024, 3000 to 1000, 800 to 2000)
        val scales = listOf(1f, 1.5f, 3f, 8f)
        for ((vw, vh) in views) {
            for ((iw, ih) in images) {
                for (scale in scales) {
                    val anchors = listOf(0f to 0f, vw / 2f to vh / 2f, vw.toFloat() to vh.toFloat())
                    for ((ax, ay) in anchors) {
                        val plan = HdCanvasTransition.plan(
                            iw, ih, scale, ax, ay, iw, ih, vw, vh, 1f, 10f,
                        )!!
                        val t = plan.target
                        assertEquals(scale, t.scale, 0.0001f)
                        val left = t.scale * plan.newRect.left + (1f - t.scale) * t.focusX
                        val top = t.scale * plan.newRect.top + (1f - t.scale) * t.focusY
                        val right = left + t.scale * plan.newRect.width
                        val bottom = top + t.scale * plan.newRect.height
                        if (t.scale * plan.newRect.width <= vw + 0.5f) {
                            assertEquals((vw - t.scale * plan.newRect.width) / 2f, left, 1f)
                        } else {
                            assertTrue("左边界露白 vw=$vw iw=$iw scale=$scale", left <= 1f)
                            assertTrue("右边界露白 vw=$vw iw=$iw scale=$scale", right >= vw - 1f)
                        }
                        if (t.scale * plan.newRect.height <= vh + 0.5f) {
                            assertEquals((vh - t.scale * plan.newRect.height) / 2f, top, 1f)
                        } else {
                            assertTrue("上边界露白 vh=$vh ih=$ih scale=$scale", top <= 1f)
                            assertTrue("下边界露白 vh=$vh ih=$ih scale=$scale", bottom >= vh - 1f)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `画布相同判定有亚像素容差`() {
        val a = CanvasRect(0f, 0f, 1080f, 810f)
        assertTrue(HdCanvasTransition.sameCanvas(a, CanvasRect(0f, 1f, 1080.5f, 810.5f)))
        assertFalse(HdCanvasTransition.sameCanvas(a, CanvasRect(0f, 0f, 1080f, 812f)))
    }
}
