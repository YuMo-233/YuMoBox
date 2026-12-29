package com.example.yumoflatimagemanager.ui.components

import android.graphics.Bitmap
import android.view.View
import com.github.chrisbanes.photoview.PhotoView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * 尺寸时序 -> 基准矩阵重算 的契约测试。
 *
 * 针对假设：View 宽高还是 0 / 旧值时 setImageDrawable，PhotoView 的 FIT_CENTER 基准矩阵
 * 按 0 尺寸算出来后再不重算，位图被按原始像素 1:1 绘制，视口只露出左上角一块。
 *
 * 关键辨别点：PhotoView.getDisplayRect() 是把「drawable 的 intrinsic 矩形」经 draw 矩阵映射
 * 回视口坐标，所以——
 *   正确（fit-center）：4000x3000 装进 1080x2400 -> scale=0.27 -> 显示矩形宽 1080、高 810；
 *   假设成立（1:1 原生像素）：显示矩形宽 4000、高 3000（视口只露左上角）。
 * 两者宽高比都是 4:3，只有绝对尺寸能区分，所以断言绝对宽度，不断言宽高比。
 *
 * 同时用探针验证 Robolectric 是否真的派发 OnLayoutChangeListener，避免把「测试框架没派发」
 * 误判成「产品 bug」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PhotoViewLayoutTimingTest {

    private val viewW = 1080
    private val viewH = 2400

    private fun bmp(w: Int, h: Int): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

    private fun viewerPhoto(): PhotoView {
        val context = RuntimeEnvironment.getApplication()
        val root = android.view.LayoutInflater.from(context).inflate(
            com.example.yumoflatimagemanager.R.layout.item_photo_view, null
        )
        return root.findViewById<PhotoView>(com.example.yumoflatimagemanager.R.id.photo_view).apply {
            maximumScale = 10f
            layoutTo(this, viewW, viewH)
            setImageDrawable(drawable(150, 300))
            setScale(3f, 300f, 1750f, false)
        }
    }

    private fun upgrade(photo: PhotoView, width: Int) {
        val viewer = org.robolectric.Robolectric.buildActivity(PhotoViewerActivity::class.java).get()
        PhotoViewerActivity::class.java.getDeclaredMethod(
            "setPhotoViewBitmap", PhotoView::class.java, Bitmap::class.java,
        ).apply { isAccessible = true }.invoke(viewer, photo, bmp(width, 1200))
    }

    private fun assertRetained(photo: PhotoView, w: Int = viewW, h: Int = viewH) {
        val before = android.graphics.RectF(photo.displayRect!!)
        val u = (photo.width / 2f - before.left) / before.width()
        val v = (photo.height / 2f - before.top) / before.height()
        val scale = photo.scale
        assertTrue("测量前必须已放大", scale > 1f)
        photo.requestLayout()
        layoutTo(photo, w, h)
        val after = photo.displayRect!!
        assertEquals("重新布局后倍率", scale, photo.scale, 0.001f)
        assertEquals("横向焦点", w / 2f, after.left + u * after.width(), 0.5f)
        assertEquals("纵向焦点", h / 2f, after.top + v * after.height(), 0.5f)
    }

    @Test fun sameAspectUpgradeSurvivesRepeatedLayout() {
        val photo = viewerPhoto()
        upgrade(photo, 600)
        repeat(3) { assertRetained(photo) }
    }

    @Test fun changedAspectSurvivesMoreThanOneLayout() {
        val photo = viewerPhoto()
        upgrade(photo, 602)
        repeat(3) { assertRetained(photo) }
    }

    @Test fun gestureAfterUpgradeWinsOverPendingLayout() {
        val photo = viewerPhoto()
        upgrade(photo, 602)
        photo.setScale(4f, 790f, 720f, false)
        assertRetained(photo)
        assertRetained(photo, viewW - 40, viewH - 120)
    }

    @Test fun returningToFitBeforeLayoutStaysAtFit() {
        val photo = viewerPhoto()
        upgrade(photo, 602)
        photo.setScale(1f, false)
        photo.requestLayout()
        layoutTo(photo, viewW, viewH)
        assertEquals(1f, photo.scale, 0.001f)
    }

    private fun newPhotoView() = PhotoView(RuntimeEnvironment.getApplication())

    private fun drawable(w: Int, h: Int) =
        FilterCrossfadeBitmapDrawable(RuntimeEnvironment.getApplication().resources, bmp(w, h))

    private fun layoutTo(pv: PhotoView, w: Int, h: Int) {
        pv.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        pv.layout(0, 0, w, h)
    }

    /** 任务描述的精确时序：先 size=0 时设图，再 layout 到 1080x2400。断言显示矩形是 fit-center（宽 1080），不是 1:1（宽 4000）。 */
    @Test
    fun `零尺寸时先设图后布局_显示矩形应为适配尺寸而非原图像素`() {
        val pv = newPhotoView()
        var layoutChangeFired = 0
        pv.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutChangeFired++ }

        val d = drawable(4000, 3000)
        pv.setImageDrawable(d)
        val atZero = pv.displayRect
        println("[zero-size] before layout: width=" + pv.width + " height=" + pv.height + " displayRect=" + atZero)

        layoutTo(pv, viewW, viewH)
        val after = pv.displayRect
        println("[zero-size] layoutChangeFired=" + layoutChangeFired + " after=" + after +
            " w=" + after?.width() + " h=" + after?.height())

        assertTrue("onLayoutChange 应被派发（否则此测试无意义）", layoutChangeFired > 0)
        assertTrue("displayRect 不应为 null", after != null)
        val dw = after!!.width()
        val dh = after.height()
        assertTrue(
            "显示宽应为适配宽≈" + viewW + "（fit-center），实际=" + dw + "；若为原图 1:1 则约 4000（左上角一块）",
            abs(dw - viewW) < viewW * 0.01f
        )
        assertTrue("显示高应为适配高≈810，实际=" + dh, abs(dh - 810f) < 810f * 0.01f)
        assertTrue("显示宽 " + dw + " 不应超过视口宽 " + viewW + "（超出即 1:1 原生绘制）", dw <= viewW + 0.5f)
    }

    /** 对照组：先 layout 再设图，结果应与上面一致。 */
    @Test
    fun `先布局后设图_显示矩形为适配尺寸`() {
        val pv = newPhotoView()
        layoutTo(pv, viewW, viewH)
        pv.setImageDrawable(drawable(4000, 3000))
        val after = pv.displayRect
        println("[layout-first] after=" + after + " w=" + after?.width() + " h=" + after?.height())
        assertTrue("displayRect 不应为 null", after != null)
        assertTrue("显示宽应为适配宽≈" + viewW + "，实际=" + after!!.width(), abs(after.width() - viewW) < viewW * 0.01f)
        assertTrue("显示高应为适配高≈810，实际=" + after.height(), abs(after.height() - 810f) < 810f * 0.01f)
    }

    /** 回收复用（旧尺寸）场景：view 已是 1080x2400，直接换一张 4000x3000 -> 仍应适配。 */
    @Test
    fun `旧尺寸复用视图换图仍适配`() {
        val pv = newPhotoView()
        layoutTo(pv, viewW, viewH)
        pv.setImageDrawable(drawable(1024, 1024))
        pv.setImageDrawable(drawable(4000, 3000))
        val after = pv.displayRect
        println("[reuse] after=" + after + " w=" + after?.width() + " h=" + after?.height())
        assertTrue("displayRect 不应为 null", after != null)
        assertTrue("显示宽应为适配宽≈" + viewW + "，实际=" + after!!.width(), abs(after.width() - viewW) < viewW * 0.01f)
    }
}
