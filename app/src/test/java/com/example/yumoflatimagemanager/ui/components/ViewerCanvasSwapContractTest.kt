package com.example.yumoflatimagemanager.ui.components

import android.graphics.Bitmap
import android.graphics.RectF
import android.view.View
import com.github.chrisbanes.photoview.PhotoView
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * 云相册大图查看器「低清占位 → 高清」换图后的**显示矩形比例**契约钉死。
 *
 * 为什么要有这一层：
 * - `HdCanvasTransitionTest` 只验纯几何（`plan`/`fitRect`），保证"算得对"；
 * - 但真正决定用户看到什么的，是**真实 PhotoView（chrisbanes 2.0.0）+ 真实
 *   FilterCrossfadeBitmapDrawable** 组合出来的 `displayRect`。纯几何绿不等于画面绿，中间
 *   隔着一层宿主矩阵与 drawable bounds。
 * - 这里用真的 PhotoView 在 1080×2400 视口里跑真 drawable，直接量 `displayRect` 的比例，
 *   把"高清到位后画面比例必须等于高清图的比例（误差<1%）"钉成可证伪断言。
 *
 * 注意：只断言**宽高比**、不断言绝对尺寸。PhotoView 的 `getDisplayRect()` 对宿主矩阵的
 * 具体口径（是否含 base 适配缩放）随库版本而变，但适配与 supp 都是等比矩阵，等比变换保
 * 持宽高比，所以比例是唯一稳定、且与"画面是否铺对"直接对应的量。
 *
 * 三条验收场景：
 *  1. 400×300 缩略图 → 4000×3000 原图（同 4:3）：走原地换位图，画布不变，比例仍 4:3；
 *  2. 方形预览（1024×1024）→ 4:3 原图：必须走画布切换，否则比例错；
 *  3. 1:1 缩略图（800×800）→ 4:3 原图：同上。
 *
 * 两条反证：naive（方画布上原地换 4:3 位图、不换画布）会把画面压成 1:1，与原图 4:3 偏差
 * 约 25% —— 说明 ADR 0056 的画布切换分支是唯一能让画面比例正确的方式。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ViewerCanvasSwapContractTest {

    private val viewW = 1080
    private val viewH = 2400

    private fun res() = RuntimeEnvironment.getApplication().resources

    private fun bmp(w: Int, h: Int): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

    /** 造一个已完成 measure/layout 的真实 PhotoView，尺寸 1080×2400。 */
    private fun laidOutPhotoView(): PhotoView {
        val pv = PhotoView(RuntimeEnvironment.getApplication())
        pv.measure(
            View.MeasureSpec.makeMeasureSpec(viewW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(viewH, View.MeasureSpec.EXACTLY)
        )
        pv.layout(0, 0, viewW, viewH)
        return pv
    }

    private fun aspect(r: RectF): Float = r.width() / r.height()

    private fun assertAspect(r: RectF, expected: Float, tolPct: Float, msg: String) {
        val rel = abs(aspect(r) - expected) / expected
        assertTrue("$msg（实际比例=${aspect(r)}，期望=$expected，相对误差=$rel）", rel < tolPct)
    }

    // 用例 1：400×300 缩略图 → 4000×3000 原图（同 4:3），原地换位图
    @Test
    fun `同比例升级后显示矩形保持四比三`() {
        val pv = laidOutPhotoView()
        val d = FilterCrossfadeBitmapDrawable(res(), bmp(400, 300))
        d.lockIntrinsicSize(400, 300)
        pv.setImageDrawable(d)
        val before = pv.displayRect
        assertThat(before).isNotNull()
        assertAspect(before!!, 4f / 3f, 0.01f, "升级前")

        // 高清到位：同一 4:3，画布比例不变，原地换位图（不碰 ImageView）
        d.replaceBitmap(bmp(4000, 3000), fadeMillis = 0L)

        val after = pv.displayRect
        assertThat(after).isNotNull()
        assertAspect(after!!, 4f / 3f, 0.01f, "同比例升级")
        // 位图确实换了（真实位图已是 4000×3000）
        assertThat(d.bitmapWidth).isEqualTo(4000)
    }

    // 用例 2：方形预览 1024×1024 → 4:3 原图 4000×3000，走画布切换
    @Test
    fun `方预览换四比三原图走画布切换后比例正确`() {
        val pv = laidOutPhotoView()
        val d = FilterCrossfadeBitmapDrawable(res(), bmp(1024, 1024))
        d.lockIntrinsicSize(1024, 1024)
        pv.setImageDrawable(d)
        val before = pv.displayRect
        assertThat(before).isNotNull()
        assertAspect(before!!, 1f, 0.01f, "升级前是方的")

        // 高清（4:3）到位：比例变了 → 必须先 setIntrinsicSize 换画布，再重设让 PhotoView 重算 base
        d.replaceBitmap(bmp(4000, 3000), fadeMillis = 0L)
        d.setIntrinsicSize(4000, 3000)
        pv.setImageDrawable(d)

        val after = pv.displayRect
        assertThat(after).isNotNull()
        assertAspect(after!!, 4f / 3f, 0.01f, "方预览→4:3")
    }

    // 用例 3：1:1 缩略图 800×800 → 4:3 原图 4000×3000
    @Test
    fun `一比一缩略图换四比三原图后比例正确`() {
        val pv = laidOutPhotoView()
        val d = FilterCrossfadeBitmapDrawable(res(), bmp(800, 800))
        d.lockIntrinsicSize(800, 800)
        pv.setImageDrawable(d)

        d.replaceBitmap(bmp(4000, 3000), fadeMillis = 0L)
        d.setIntrinsicSize(4000, 3000)
        pv.setImageDrawable(d)

        val after = pv.displayRect
        assertThat(after).isNotNull()
        assertAspect(after!!, 4f / 3f, 0.01f, "1:1→4:3")
    }

    // 反证：方画布上原地换 4:3 位图、**不换画布** → 显示比例仍是 1:1，与原图 4:3 偏差约 25%
    @Test
    fun `反证_方画布原地换四比三位图比例会错`() {
        val pv = laidOutPhotoView()
        val d = FilterCrossfadeBitmapDrawable(res(), bmp(1024, 1024))
        d.lockIntrinsicSize(1024, 1024)
        pv.setImageDrawable(d)

        // 故意 naive：只 replaceBitmap，不换画布
        d.replaceBitmap(bmp(4000, 3000), fadeMillis = 0L)

        val after = pv.displayRect
        assertThat(after).isNotNull()
        val relToFourThree = abs(aspect(after!!) - 4f / 3f) / (4f / 3f)
        assertTrue("naive 换图后与 4:3 的偏差应约 25%，实际 $relToFourThree", relToFourThree > 0.20f)
    }

    // 纯 drawable 契约：画布尺寸（intrinsic）与位图尺寸相互独立
    //  - lockIntrinsicSize 后 intrinsic 报旧值，bitmapWidth 报真实位图宽；
    //  - 换到更大的位图，锁住的画布不变（原地换图不清缩放的根基）；
    //  - setIntrinsicSize 显式换画布后 intrinsic 才跟着变。
    @Test
    fun `画布尺寸与位图尺寸相互独立`() {
        val d = FilterCrossfadeBitmapDrawable(res(), bmp(4000, 3000))
        assertThat(d.intrinsicWidth).isEqualTo(4000)
        d.lockIntrinsicSize(1024, 1024)
        assertThat(d.intrinsicWidth).isEqualTo(1024)
        assertThat(d.bitmapWidth).isEqualTo(4000)
        d.replaceBitmap(bmp(8000, 6000), fadeMillis = 0L)
        assertThat(d.intrinsicWidth).isEqualTo(1024)
        assertThat(d.bitmapWidth).isEqualTo(8000)
        d.setIntrinsicSize(4000, 3000)
        assertThat(d.intrinsicWidth).isEqualTo(4000)
    }
}
