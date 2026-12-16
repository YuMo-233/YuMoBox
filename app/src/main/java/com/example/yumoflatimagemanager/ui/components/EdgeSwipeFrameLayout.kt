package com.example.yumoflatimagemanager.ui.components

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.viewpager2.widget.ViewPager2
import com.example.yumoflatimagemanager.R
import com.github.chrisbanes.photoview.PhotoView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 图片页容器：在「图片已放大且横向已顶到左右边缘」时，把横向手势升级成翻页。
 *
 * 为什么判定放在 dispatchTouchEvent 而不是 onInterceptTouchEvent：
 * PhotoView 2.0.0 在 ACTION_DOWN 里就对 parent 调 `requestDisallowInterceptTouchEvent(true)`
 * （见 PhotoViewAttacher.onTouch 字节码），此后整场手势本类的 onInterceptTouchEvent 都不会被调用；
 * 而 dispatchTouchEvent 不受这个标志影响。接管时先给 PhotoView 发 CANCEL 结束它的拖拽手势，
 * 再由本类驱动 ViewPager2 的 fakeDrag 跟手翻页。
 *
 * 只在「displayRect 宽度 > 视口宽度（图横向可平移）且已到对应边缘」时接管：
 * - scale≈1 或图宽未超视口：PhotoView 自身走 EDGE_BOTH/EDGE_LEFT/RIGHT 的原生放行路径，
 *   本类完全不参与，保持原有翻页手感（也避免双重翻页）。
 * - 多指（捏合）：整场手势永久放弃接管。
 * - 拖动中非边缘：不接管，但会持续把 parent 的「禁止拦截」标志按住，
 *   让 ViewPager2 无法在半路抢走手势（横向平移期间不应翻页）。
 */
class EdgeSwipeFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
    defStyleRes: Int = 0
) : FrameLayout(context, attrs, defStyleAttr, defStyleRes) {

    /**
     * 翻页的目标 ViewPager2；由 PhotoViewHolder 绑定时注入。
     *
     * 注入时顺带注册翻页回调：翻页后当前页变了，左右可翻性随之改变，
     * 系统手势排除区必须重算（否则会出现「翻到新页后排除区过期」的死区/误吞）。
     * 换 pager / 置空时注销旧回调，避免泄漏。
     */
    var pager: ViewPager2? = null
        set(value) {
            if (field === value) return
            field?.unregisterOnPageChangeCallback(pageChangeCallback)
            callbackRegistered = false
            field = value
            if (value != null && isAttachedToWindow) {
                value.registerOnPageChangeCallback(pageChangeCallback)
                callbackRegistered = true
            }
            refreshSystemGestureExclusion()
        }

    /** 回调是否已注册，防 detach/attach 与 setter 之间重复注册（register 列表允许重复会泄漏）。 */
    private var callbackRegistered = false

    private val pageChangeCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) {
            refreshSystemGestureExclusion()
        }
        override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
            refreshSystemGestureExclusion()
        }
    }

    override fun onDetachedFromWindow() {
        if (callbackRegistered) {
            pager?.unregisterOnPageChangeCallback(pageChangeCallback)
            callbackRegistered = false
        }
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // holder 回收后重新 attach：detach 时注销过回调，这里补回注册。
        val p = pager
        if (p != null && !callbackRegistered) {
            p.registerOnPageChangeCallback(pageChangeCallback)
            callbackRegistered = true
        }
        refreshSystemGestureExclusion()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 尺寸变了：条宽/高度都要重算，缓存作废。
        lastExclusionSides = emptySet()
        refreshSystemGestureExclusion()
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    /** 边缘容差（px）：displayRect 与视口/0 的比较留一点浮点余量。 */
    private val edgeEps = 1f

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    /** 接管之后累计的横向位移，用于 fakeDrag 不可用时的兜底翻页判定。 */
    private var stolenDx = 0f

    /** 本次手势有资格接管（单指、已放大、图横向可平移）。 */
    private var tracking = false
    /** 本次手势已被否决（多指等），直到下一次 DOWN。 */
    private var abandoned = false
    /** 已抢到事件，正在驱动翻页。 */
    private var stealing = false
    private var fakeDragging = false
    private var stealTarget = -1

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val pager = pager
        val count = pager?.adapter?.itemCount ?: 0
        if (pager == null || count <= 1) {
            // 单图/无 pager 不参与边缘翻页，但排除区的「手势收尾刷新」不能跳过：
            // 否则单图从放大到回落的整个过程里，UP/CANCEL 不会重算排除区，
            // 之前登记的条可能残留（R2-6）。只在 UP/CANCEL 刷，避免逐 MOVE 空转。
            when (ev.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    refreshSystemGestureExclusion()
            }
            return super.dispatchTouchEvent(ev)
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resetGesture()
                downX = ev.x
                downY = ev.y
                lastX = ev.x
                val pv = photoView()
                tracking = pv != null && pv.scale > MIN_TRACK_SCALE && isHorizontallyPannable(pv)
                if (tracking) {
                    // 先按住上层：否则 RecyclerView 可能在后续 MOVE 里抢先拦截，
                    // 我们就再也看不到这些事件，边缘翻页逻辑无法接管。
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                return super.dispatchTouchEvent(ev)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // 第二根手指落下：本场手势彻底放弃接管。若已抢到事件，先把 fake drag
                // 收尾，避免 pager 停在半页。
                if (stealing) abortDrag(pager)
                abandoned = true
                return super.dispatchTouchEvent(ev)
            }

            MotionEvent.ACTION_MOVE -> {
                if (stealing) {
                    if (ev.pointerCount > 1) {
                        // 理论上前面的 POINTER_DOWN 已处理；兜底再判一次
                        abortDrag(pager)
                        abandoned = true
                        return super.dispatchTouchEvent(ev)
                    }
                    val step = ev.x - lastX
                    lastX = ev.x
                    stolenDx += step
                    // fakeDragBy 入参是「指针位移」：手指左移(step<0) → scrollBy 正 → 下一页。
                    if (fakeDragging) pager.fakeDragBy(step)
                    return true
                }

                if (!tracking || abandoned) return passToChild(ev)
                if (ev.pointerCount > 1) {
                    abandoned = true
                    return passToChild(ev)
                }

                val dx = ev.x - downX
                val dy = ev.y - downY
                val horizontalDominant = abs(dx) > touchSlop && abs(dx) > abs(dy)
                if (!horizontalDominant) return passToChild(ev)

                val target = resolveEdgeTarget(pager, dx)
                if (target < 0) return passToChild(ev)

                // 接管：先按住 parent 的禁止拦截（防 RecyclerView 半路 CANCEL 我们），
                // 再 CANCEL 掉 PhotoView 的拖拽手势，最后起 fake drag 跟手。
                parent?.requestDisallowInterceptTouchEvent(true)
                sendCancelToChild(ev)
                stealing = true
                stealTarget = target
                lastX = ev.x
                stolenDx = 0f
                fakeDragging = pager.beginFakeDrag()
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (stealing) {
                    finishDrag(pager, ev)
                } else {
                    super.dispatchTouchEvent(ev)
                }
                // 手势结束、缩放已定：此刻刷新系统手势排除区，作用于「下一次」手势。
                refreshSystemGestureExclusion()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (stealing) {
                    abortDrag(pager)
                } else {
                    super.dispatchTouchEvent(ev)
                }
                refreshSystemGestureExclusion()
                return true
            }

            else -> return super.dispatchTouchEvent(ev)
        }
    }

    /**
     * 正常路径：事件继续给 PhotoView，并按住 parent 的「禁止拦截」标志。
     *
     * PhotoView 在 onDrag 里到达边界时会主动 `requestDisallowInterceptTouchEvent(false)`，
     * 若这时再让 ViewPager2 的 RecyclerView 抢手势，会与我们的边缘接管相互竞争、手感不一。
     * 这里在子 View 处理完之后把标志重新按住，保证「谁翻页」由本类统一决定。
     */
    private fun passToChild(ev: MotionEvent): Boolean {
        val handled = super.dispatchTouchEvent(ev)
        if (tracking && !abandoned) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return handled
    }

    private fun finishDrag(pager: ViewPager2, ev: MotionEvent) {
        if (fakeDragging) {
            val step = ev.x - lastX
            if (step != 0f) pager.fakeDragBy(step)
            pager.endFakeDrag()
        } else if (stealTarget >= 0 && abs(stolenDx) > width * COMMIT_FRACTION) {
            // fakeDrag 不可用时的兜底：位移过阈值才翻页
            pager.setCurrentItem(stealTarget, true)
        }
        resetGesture()
    }

    private fun abortDrag(pager: ViewPager2) {
        if (fakeDragging) {
            // 已接管却被上层取消：结束 fake drag，让它按当前位移吸附
            pager.endFakeDrag()
        }
        resetGesture()
    }

    private fun resetGesture() {
        tracking = false
        abandoned = false
        stealing = false
        fakeDragging = false
        stealTarget = -1
        stolenDx = 0f
    }

    /**
     * 判断此刻的横滑应翻到哪一页；返回 -1 表示不接管。
     *
     * dx > 0（手指向右）要求图已顶到左边缘 → 上一页；
     * dx < 0（手指向左）要求图已顶到右边缘 → 下一页。
     */
    private fun resolveEdgeTarget(pager: ViewPager2, dx: Float): Int {
        val pv = photoView() ?: return -1
        if (!isHorizontallyPannable(pv)) return -1
        val rect = pv.displayRect ?: return -1
        val viewWidth = pv.width.toFloat()
        if (viewWidth <= 0f) return -1

        val atLeftEdge = rect.left >= -edgeEps
        val atRightEdge = rect.right <= viewWidth + edgeEps
        val cur = pager.currentItem
        val target = when {
            dx > 0f && atLeftEdge -> cur - 1
            dx < 0f && atRightEdge -> cur + 1
            else -> -1
        }
        val count = pager.adapter?.itemCount ?: 0
        return if (target in 0 until count) target else -1
    }

    /** 图横向是否可平移（displayRect 比视口宽）。不可平移时交给 PhotoView 原生放行。 */
    private fun isHorizontallyPannable(pv: PhotoView): Boolean {
        val rect = pv.displayRect ?: return false
        val viewWidth = pv.width.toFloat()
        return viewWidth > 0f && rect.width() > viewWidth + edgeEps
    }

    private fun photoView(): PhotoView? = findViewById<PhotoView>(R.id.photo_view)

    private fun sendCancelToChild(ev: MotionEvent) {
        val cancel = MotionEvent.obtain(ev)
        cancel.action = MotionEvent.ACTION_CANCEL
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    /**
     * 同步系统返回手势排除区（Android 10 / API 29+）。
     *
     * 背景：这是本类边缘翻页与系统「左右边缘侧滑=返回」的手势争夺。
     * 只有当图片「已放大且横向可平移」时，从屏幕左右边缘起手的横滑才应是翻页，
     * 此时把左右各一条窄竖条登记为系统手势排除区，让系统别把它吞成「返回」。
     *
     * 关键约束：
     * - 「登记」与「边缘接管」用同一判据（见 [exclusionSidesFor]）：只有某一侧
     *   已放大、横向可平移、且**已顶到该侧边缘**、且翻过去有页可翻时，才登记该侧窄条。
     *   两侧分别独立判断，避免「图两侧都还能平移时两条都登记、但都不接管」的死区。
     * - 未放大 / 单图 / 两侧都能平移时**清空**排除区，保持「边缘侧滑=返回」的系统默认行为。
     * - 排除区只取必要的窄条（各 ~24dp 宽、全高），远小于系统每边 200dp 的预算上限。
     * - API<29 无此方法，直接跳过（低版本本就没有边缘返回手势）。
     *
     * 触发点：pager 注入、缩放监听(外部)、attach/detach、尺寸变化、翻页回调、手势收尾。
     * 侧边集合未变时跳过重复 setSystemGestureExclusionRects（onPageScrolled 逐帧）。
     */
    fun refreshSystemGestureExclusion() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val w = width
        val h = height
        val pv = photoView()
        val rect = pv?.displayRect
        val pager = pager
        val itemCount = pager?.adapter?.itemCount ?: 0
        val sides = if (w <= 0 || h <= 0 || pv == null || rect == null || pager == null) {
            emptySet()
        } else {
            exclusionSidesFor(
                scale = pv.scale,
                contentLeft = rect.left,
                contentRight = rect.right,
                viewWidth = w,
                currentItem = pager.currentItem,
                itemCount = itemCount
            )
        }
        if (sides.isEmpty()) {
            if (systemGestureExclusionRects.isNotEmpty()) setSystemGestureExclusionRects(emptyList())
            lastExclusionSides = sides
            return
        }
        // onPageScrolled 逐帧回调；侧边集合不变时不重复调系统 API。
        if (sides == lastExclusionSides && systemGestureExclusionRects.size == sides.size) return
        val strip = (GESTURE_EDGE_DP * resources.displayMetrics.density)
            .roundToInt()
            .coerceIn(1, w / 2)
        val rects = mutableListOf<Rect>()
        if (EdgeSide.LEFT in sides) rects += Rect(0, 0, strip, h)
        if (EdgeSide.RIGHT in sides) rects += Rect(w - strip, 0, w, h)
        setSystemGestureExclusionRects(rects)
        lastExclusionSides = sides
    }

    /** 上次登记的侧边集合，用于避免 onPageScrolled 逐帧重复调用系统 API。 */
    private var lastExclusionSides: Set<EdgeSide> = emptySet()

    internal companion object {
        /** 低于这个倍率视为未放大：翻页走 PhotoView 原生路径。 */
        const val MIN_TRACK_SCALE = 1.01f
        /** fakeDrag 不可用时的兜底翻页位移阈值（占视口宽度比例）。 */
        const val COMMIT_FRACTION = 0.15f
        /** 系统返回手势排除区左右窄条的宽度（dp）。远小于系统每边 200dp 预算。 */
        const val GESTURE_EDGE_DP = 24f
    }
}

/**
 * 需要为系统返回手势登记排除区的屏幕侧边（可两侧、单侧或都不需要）。
 *
 * 为什么按侧分别登记：排除区的「登记」必须与「边缘接管」用同一判据——
 * 只有当某侧已放大、横向可平移、且**已顶到该侧边缘**时，从这侧起手的横滑才应是翻页；
 * 否则该段手势既不被本类接管（未顶边、target=-1）、系统返回又被排除区屏蔽 → 死区。
 * 故两侧各自独立判断，只登记真正要翻页的那条。
 */
internal enum class EdgeSide { LEFT, RIGHT }

/**
 * 计算当前状态应登记排除区的侧边集合。纯 JVM 函数（不传 RectF，只传 float，便于单测）。
 *
 * 规则：
 * - 未放大(scale<=MIN_TRACK_SCALE)、视口无效、单图 → emptySet()
 * - LEFT 入集合：图已顶左边缘(contentLeft>=-edgeEps) 且非首图(currentItem>0)
 * - RIGHT 入集合：图已顶右边缘(contentRight<=viewWidth+edgeEps) 且非末图(currentItem<itemCount-1)
 *
 * 与 resolveEdgeTarget 的接管判据逐条对齐：dx>0→LEFT 侧接管(cur-1) 需 currentItem>0；
 * dx<0→RIGHT 侧接管(cur+1) 需 currentItem<count-1。判据一致即无死区。
 */
internal fun exclusionSidesFor(
    scale: Float,
    contentLeft: Float,
    contentRight: Float,
    viewWidth: Int,
    currentItem: Int,
    itemCount: Int
): Set<EdgeSide> {
    val edgeEps = 1f
    if (scale <= EdgeSwipeFrameLayout.MIN_TRACK_SCALE || viewWidth <= 0 || itemCount <= 1) return emptySet()
    val sides = mutableSetOf<EdgeSide>()
    if (contentLeft >= -edgeEps && currentItem > 0) sides += EdgeSide.LEFT
    if (contentRight <= viewWidth + edgeEps && currentItem < itemCount - 1) sides += EdgeSide.RIGHT
    return sides
}
