package com.example.yumoflatimagemanager.ui.components

import android.app.Activity
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/**
 * EdgeSwipeFrameLayout 收尾提交与「返回手势让位区」的 Robolectric 行为测试。
 *
 * 这里用真的 ViewPager2 + 真的 RecyclerView.Adapter 观察翻页副作用：
 * 强制翻页时 pager.currentItem 会变成目标页；仅 endFakeDrag 吸附时它保持不变。
 * 阈值本身的逐值钉死见 EdgeSwipeExclusionTest（纯 JVM）。
 */
@RunWith(RobolectricTestRunner::class)
class EdgeSwipeFrameLayoutRoboTest {

    private val viewWidth = 1080
    private val viewHeight = 1920

    private fun activity(): Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun newView(context: Context): EdgeSwipeFrameLayout {
        val view = EdgeSwipeFrameLayout(context)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(viewWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(viewHeight, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, viewWidth, viewHeight)
        return view
    }

    private fun simpleAdapter(count: Int): RecyclerView.Adapter<RecyclerView.ViewHolder> =
        object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val v = View(parent.context)
                v.layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                return object : RecyclerView.ViewHolder(v) {}
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {}

            override fun getItemCount(): Int = count
        }

    private fun newPager(context: Context, count: Int): ViewPager2 {
        val pager = ViewPager2(context)
        pager.adapter = simpleAdapter(count)
        return pager
    }

    @Test
    fun fastSwipeForcesPageTurn() {
        val activity = activity()
        val view = newView(activity)
        val pager = newPager(activity, 3)
        view.pager = pager
        assertEquals(0, pager.currentItem)

        // 合成一次高速度手势：中心按下 -> 40ms 内横移 320px（8000px/s）。
        val t0 = 1_000_000L
        val down = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 540f, 900f, 0)
        view.dispatchTouchEvent(down)
        down.recycle()
        val up = MotionEvent.obtain(t0, t0 + 40, MotionEvent.ACTION_UP, 860f, 900f, 0)

        val committed = view.commitRelease(
            pager = pager,
            totalDx = up.x - 540f,
            elapsedMs = up.eventTime - t0,
            step = 0f,
            fakeDragging = true,
            stealTarget = 2,
            stolenDx = 320f,
            viewWidth = viewWidth,
            minFlingVelocityPxPerSec = 100f
        )
        up.recycle()

        assertTrue(committed)
        // currentItem 变成目标页 => commitRelease 里确实调了 setCurrentItem(target, true)。
        assertEquals(2, pager.currentItem)
    }

    @Test
    fun slowSwipeKeepsSnapBack() {
        val activity = activity()
        val view = newView(activity)
        val pager = newPager(activity, 3)
        view.pager = pager

        // 3000ms 走 60px -> 20px/s，远低于阈值；fakeDrag 期间位移兜底不参与。
        val committed = view.commitRelease(
            pager = pager,
            totalDx = 60f,
            elapsedMs = 3000L,
            step = 0f,
            fakeDragging = true,
            stealTarget = 2,
            stolenDx = 60f,
            viewWidth = viewWidth,
            minFlingVelocityPxPerSec = 100f
        )

        assertFalse(committed)
        assertEquals(0, pager.currentItem)
    }

    @Test
    fun fallbackLargeDisplacementTurnsPage() {
        val activity = activity()
        val view = newView(activity)
        val pager = newPager(activity, 3)
        view.pager = pager

        // 速度接近 0，但位移 200px > 162px（0.15 屏宽），靠位移兜底翻页。
        val committed = view.commitRelease(
            pager = pager,
            totalDx = 10f,
            elapsedMs = 2000L,
            step = 0f,
            fakeDragging = false,
            stealTarget = 2,
            stolenDx = 200f,
            viewWidth = viewWidth,
            minFlingVelocityPxPerSec = 100f
        )

        assertTrue(committed)
        assertEquals(2, pager.currentItem)
    }

    @Test
    fun backZoneDownIsSwallowedAtOneX() {
        val activity = activity()
        val view = newView(activity)
        val pager = newPager(activity, 3)
        view.pager = pager

        // x=0 必然落在「实测 inset + touchSlop」的返回区内（两者都非负）。
        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 0f, 900f, 0)
        val handled = view.dispatchTouchEvent(down)
        down.recycle()

        assertTrue(handled)
        assertEquals(0, pager.currentItem)
    }

    @Test
    fun centerDownIsNotBackZone() {
        val activity = activity()
        val view = newView(activity)
        val pager = newPager(activity, 3)
        view.pager = pager

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 540f, 900f, 0)
        val handled = view.dispatchTouchEvent(down)
        down.recycle()

        // 不在返回区：不吞掉；无子 View 消费，FrameLayout 返回 false。
        assertFalse(handled)
    }
}
