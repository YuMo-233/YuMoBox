package com.example.yumoflatimagemanager.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import com.example.yumoflatimagemanager.feature.viewer.CanvasRect
import com.example.yumoflatimagemanager.feature.viewer.HdCanvasTransition
import com.github.chrisbanes.photoview.PhotoView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 云相册大图查看器「低清 -> 高清」换图后的像素级渲染判据（不是矩阵几何值）。
 *
 * 为什么还要这一层：ViewerCanvasSwapContractTest 只看 displayRect 的宽高比，
 * HdCanvasTransitionTest 只看纯几何。两者都回答不了「几何算对、但画出来的像素其实只剩
 * 左上角一块」这种病。本测试把真 PhotoView 放进 1080x1920 宿主，用四象限不同色的测试位图，
 * 走生产同一条链路（预览 -> 高清），再用 photoView.draw(Canvas) 真栅格化到 1080x1920 的
 * Bitmap 上，采样四象限中心 60x60 的平均色 —— 四个象限各是各的颜色，才算整张图真的铺满。
 *
 * 三个用例：1) 生产链路四象限完整；2) 就算 intrinsic 与基准矩阵故意错配，当前实现仍铺满
 * （drawBitmapLayer 把位图 scale 到 bounds）—— 结构上不可能只剩左上角；3) 反证：只有
 * 「原图 1:1 直画、不 scale 到 bounds」的旧写法才会只剩左上角，证明本判据对左上角有牙齿。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerCanvasSwapRenderTest {

    private val viewW = 1080
    private val viewH = 1920

    private val RED = Color.rgb(255, 0, 0)
    private val GREEN = Color.rgb(0, 255, 0)
    private val BLUE = Color.rgb(0, 0, 255)
    private val YELLOW = Color.rgb(255, 255, 0)

    private fun res() = RuntimeEnvironment.getApplication().resources

    /** 四象限测试位图：TL 红、TR 绿、BL 蓝、BR 黄。 */
    private fun quadBitmap(w: Int, h: Int): Bitmap {
        val hw = w / 2
        val hh = h / 2
        val px = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                px[y * w + x] = when {
                    x < hw && y < hh -> RED
                    x >= hw && y < hh -> GREEN
                    x < hw && y >= hh -> BLUE
                    else -> YELLOW
                }
            }
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(px, 0, w, 0, 0, w, h)
        return bmp
    }

    /** 已完成 measure/layout 的真 PhotoView，尺寸 1080x1920，缩放上下限跟生产 setupPhotoView 一样。 */
    private fun laidOutPhotoView(): PhotoView {
        val pv = ViewerPhotoView(RuntimeEnvironment.getApplication())
        pv.minimumScale = 1f
        pv.mediumScale = 1.75f
        pv.maximumScale = 10f
        pv.measure(
            View.MeasureSpec.makeMeasureSpec(viewW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(viewH, View.MeasureSpec.EXACTLY)
        )
        pv.layout(0, 0, viewW, viewH)
        return pv
    }

    /** 真栅格化：把 PhotoView 画到一张 1080x1920 的位图上。 */
    private fun render(pv: PhotoView): Bitmap {
        val out = Bitmap.createBitmap(viewW, viewH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        pv.draw(canvas)
        return out
    }

    /** 采样 (cx,cy) 附近 side x side 的平均 ARGB。 */
    private fun avgArgb(bmp: Bitmap, cx: Int, cy: Int, side: Int = 60): IntArray {
        val half = side / 2
        val x0 = (cx - half).coerceIn(0, bmp.width - side)
        val y0 = (cy - half).coerceIn(0, bmp.height - side)
        val arr = IntArray(side * side)
        bmp.getPixels(arr, 0, side, x0, y0, side, side)
        var r = 0L; var g = 0L; var b = 0L; var a = 0L
        for (p in arr) {
            a += (p ushr 24) and 0xff
            r += (p ushr 16) and 0xff
            g += (p ushr 8) and 0xff
            b += p and 0xff
        }
        val n = arr.size.toLong()
        return intArrayOf((r / n).toInt(), (g / n).toInt(), (b / n).toInt(), (a / n).toInt())
    }

    private fun quadCenters(rc: CanvasRect): List<IntArray> = listOf(
        intArrayOf((rc.left + rc.width * 0.25f).toInt(), (rc.top + rc.height * 0.25f).toInt()),
        intArrayOf((rc.left + rc.width * 0.75f).toInt(), (rc.top + rc.height * 0.25f).toInt()),
        intArrayOf((rc.left + rc.width * 0.25f).toInt(), (rc.top + rc.height * 0.75f).toInt()),
        intArrayOf((rc.left + rc.width * 0.75f).toInt(), (rc.top + rc.height * 0.75f).toInt()),
    )

    private fun fmt(c: IntArray) = "rgba(" + c[0] + "," + c[1] + "," + c[2] + ",a=" + c[3] + ")"

    private fun assertColor(actual: IntArray, expected: Int, tol: Int, msg: String) {
        val er = Color.red(expected); val eg = Color.green(expected); val eb = Color.blue(expected)
        val ok = kotlin.math.abs(actual[0] - er) <= tol &&
            kotlin.math.abs(actual[1] - eg) <= tol &&
            kotlin.math.abs(actual[2] - eb) <= tol &&
            actual[3] >= 200
        assertTrue(msg + "（实际=" + fmt(actual) + "，期望=rgba(" + er + "," + eg + "," + eb + ",a=255)）", ok)
    }

    @Test
    fun `放大拖动后等比原图和有取整误差的原图都原位淡入`() {
        checkUpgrade(600)
        checkUpgrade(602)
    }

    private fun checkUpgrade(fullWidth: Int) {
        val pv = laidOutPhotoView()
        val activity = org.robolectric.Robolectric.buildActivity(PhotoViewerActivity::class.java).get()
        val old = Bitmap.createBitmap(150, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(RED) }
        pv.setImageDrawable(FilterCrossfadeBitmapDrawable(res(), old).apply { lockIntrinsicSize(150, 300) })
        pv.setScale(3f, 280f, 1490f, false)
        val before = android.graphics.RectF(pv.displayRect!!)
        val cx = viewW / 2f
        val cy = viewH / 2f
        val u = (cx - before.left) / before.width()
        val v = (cy - before.top) / before.height()
        assertTrue("视野需要偏离中心", u < 0.4f && v > 0.6f)
        fun checkFocus() {
            val rect = pv.displayRect!!
            assertEquals(3f, pv.scale, 0.001f)
            assertEquals(cx, rect.left + rect.width() * u, 0.5f)
            assertEquals(cy, rect.top + rect.height() * v, 0.5f)
        }
        // 预览的短边取整，高清图的比例略有差异，触发真实的换画布分支。
        val full = Bitmap.createBitmap(fullWidth, 1200, Bitmap.Config.ARGB_8888).apply { eraseColor(BLUE) }
        val swap = PhotoViewerActivity::class.java.getDeclaredMethod(
            "setPhotoViewBitmap", PhotoView::class.java, Bitmap::class.java
        ).apply { isAccessible = true }
        swap.invoke(activity, pv, full)
        val target = pv.drawable as FilterCrossfadeBitmapDrawable
        // 最快的高清分块已就绪时，首帧也应当只看到预览。
        val tile = FilterCrossfadeBitmapDrawable.Tile(full, intArrayOf(0, 0, fullWidth, 1200), fullWidth, 1200)
        target.setTiles(listOf(tile))
        checkFocus()
        assertColor(avgArgb(render(pv), 540, 960), RED, 10, "首帧仍是预览")
        pv.layout(0, 0, viewW, viewH)
        // 直接驱动真实动画的时间轴，避免依赖设备动画速度或测试环境的帧调度。
        val animator = target.javaClass.getDeclaredField("upgradeAnimator").apply { isAccessible = true }
            .get(target) as android.animation.ValueAnimator
        animator.currentPlayTime = animator.duration / 2
        checkFocus()
        val middle = render(pv).getPixel(540, 960)
        assertTrue("过渡应叠加两张照片", Color.red(middle) in 1..254 && Color.blue(middle) in 1..254)
        animator.end()
        checkFocus()
        assertColor(avgArgb(render(pv), 540, 960), BLUE, 10, "淡入结束只显示原图")
    }

    private fun previewRect(): CanvasRect = HdCanvasTransition.fitRect(400, 400, viewW, viewH)!!
    private fun hdRect(): CanvasRect = HdCanvasTransition.fitRect(4000, 3000, viewW, viewH)!!

    /** 生产链路：预览(方形 400x400) -> 高清(4:3 4000x3000)，走 startCanvasSwap 同款步骤。 */
    @Test
    fun `生产链路_预览换高清后四象限完整`() {
        val pv = laidOutPhotoView()
        val preview = FilterCrossfadeBitmapDrawable(res(), quadBitmap(400, 400))
        preview.lockIntrinsicSize(400, 400)
        pv.setImageDrawable(preview)

        val before = render(pv)
        val pr = previewRect()
        val bq = quadCenters(pr).map { avgArgb(before, it[0], it[1]) }
        println("[preview] rect=" + pr + " quad=" + bq.joinToString { fmt(it) })
        assertColor(bq[0], RED, 60, "低清 TL 应红")
        assertColor(bq[1], GREEN, 60, "低清 TR 应绿")
        assertColor(bq[2], BLUE, 60, "低清 BL 应蓝")
        assertColor(bq[3], YELLOW, 60, "低清 BR 应黄")

        val plan = HdCanvasTransition.plan(
            oldImageWidth = 400, oldImageHeight = 400,
            oldScale = pv.scale,
            anchorX = viewW / 2f, anchorY = viewH / 2f,
            newImageWidth = 4000, newImageHeight = 3000,
            viewWidth = viewW, viewHeight = viewH,
            minScale = pv.minimumScale, maxScale = pv.maximumScale
        )!!
        assertTrue("方形预览换 4:3 高清必须判定为画布变了", plan.canvasChanged)

        val target = FilterCrossfadeBitmapDrawable(res(), quadBitmap(4000, 3000))
        target.setIntrinsicSize(4000, 3000)
        pv.setImageDrawable(target)
        pv.setScale(plan.target.scale, plan.target.focusX, plan.target.focusY, false)

        val after = render(pv)
        val hr = hdRect()
        val aq = quadCenters(hr).map { avgArgb(after, it[0], it[1]) }
        println("[hd] scale=" + pv.scale + " intrinsic=" + target.intrinsicWidth + "x" + target.intrinsicHeight + " rect=" + hr + " quad=" + aq.joinToString { fmt(it) })
        assertColor(aq[0], RED, 60, "高清 TL 应红")
        assertColor(aq[1], GREEN, 60, "高清 TR 应绿")
        assertColor(aq[2], BLUE, 60, "高清 BL 应蓝")
        assertColor(aq[3], YELLOW, 60, "高清 BR 应黄")
    }

    /**
     * 反证（本判据的牙齿）：intrinsic 从 400x400 改成 4000x3000，却**不通知宿主**——
     * 不 setImageDrawable、不重排。基准矩阵停在按 400x400 算的 FIT_CENTER，
     * 4000x3000 位图被放大到远超视口，屏幕只剩左上角一块（实测四点全为左上角红色）。
     * 这正好复现线上「先低清完整、稍后只剩左上角」的机制；生产链路靠
     * startCanvasSwap 里的 photoView.setImageDrawable(target) 强制重算基准矩阵，
     * 故用例一为完整四象限。去掉那颗 setImageDrawable 就会退化成这里的症状。
     */
    @Test
    fun `反证_intrinsic变化未通知宿主只剩左上角`() {
        val pv = laidOutPhotoView()
        val preview = FilterCrossfadeBitmapDrawable(res(), quadBitmap(400, 400))
        preview.lockIntrinsicSize(400, 400)
        pv.setImageDrawable(preview)
        render(pv)

        preview.replaceBitmap(quadBitmap(4000, 3000), fadeMillis = 0L)
        preview.setIntrinsicSize(4000, 3000)

        val after = render(pv)
        val hr = hdRect()
        val aq = quadCenters(hr).map { avgArgb(after, it[0], it[1]) }
        println("[mismatch] scale=" + pv.scale + " intrinsic=" + preview.intrinsicWidth + "x" + preview.intrinsicHeight + " rect=" + hr + " quad=" + aq.joinToString { fmt(it) })
        // 只剩左上角：右下角采样点不再是自己的黄色，而是被左上角的红色顶替。
        val sameAsTl = kotlin.math.abs(aq[3][0] - aq[0][0]) <= 12 &&
            kotlin.math.abs(aq[3][1] - aq[0][1]) <= 12 &&
            kotlin.math.abs(aq[3][2] - aq[0][2]) <= 12
        assertTrue("错配时 BR 应与 TL 同色（都已退化为左上角），实际 TL=" + fmt(aq[0]) + " BR=" + fmt(aq[3]), sameAsTl)
        val brIsYellow = aq[3][0] >= 180 && aq[3][1] >= 180 && aq[3][2] <= 90
        assertTrue("错配时 BR 不应是黄色，应只剩左上角（实际=" + fmt(aq[3]) + "）", !brIsYellow)
    }

    /**
     * 反证：旧写法「原图 1:1 直画、不 scale 到 bounds」，在按 400x400 算的基准矩阵下，
     * 4000x3000 被放大 2.7 倍，屏幕只剩左上角一块。证明本判据抓得到左上角。
     */
    @Test
    fun `反证_原图1比1直画才出现左上角`() {
        val scale = minOf(viewW / 400f, viewH / 400f)
        val tx = (viewW - 400f * scale) / 2f
        val ty = (viewH - 400f * scale) / 2f
        val out = Bitmap.createBitmap(viewW, viewH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.save()
        canvas.translate(tx, ty)
        canvas.scale(scale, scale)
        canvas.drawBitmap(quadBitmap(4000, 3000), 0f, 0f, null)
        canvas.restore()

        val hr = hdRect()
        val aq = quadCenters(hr).map { avgArgb(out, it[0], it[1]) }
        println("[natural-draw] scale=" + scale + " tx=" + tx + " ty=" + ty + " rect=" + hr + " quad=" + aq.joinToString { fmt(it) })
        val br = aq[3]
        val brIsYellow = br[0] >= 180 && br[1] >= 180 && br[2] <= 90 && br[3] >= 200
        assertTrue("反证：1:1 直画时右下角不应是黄色，应只剩左上角（实际=" + fmt(br) + "）", !brIsYellow)
    }
}
