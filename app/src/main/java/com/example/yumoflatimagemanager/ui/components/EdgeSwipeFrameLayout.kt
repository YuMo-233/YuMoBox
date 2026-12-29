package com.example.yumoflatimagemanager.ui.components

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.widget.FrameLayout
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.example.yumoflatimagemanager.R
import com.github.chrisbanes.photoview.PhotoView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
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
        // detach 时清掉已登记的系统手势排除区：页面回收/重绑后若刷新没跟上，
        // 残留窄条会挂到下一次手势上，形成「既不翻页也不返回」的死区。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            setSystemGestureExclusionRects(emptyList())
        }
        lastExclusionSides = emptySet()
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

    /**
     * 缓存系统手势内边距（实测，px）。返回区宽度与排除区宽度都取自这里，
     * 不写死像素：不同 OEM 的左右返回手势内边距差异很大（常见约 20dp，部分更大）。
     */
    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val compat = WindowInsetsCompat.toWindowInsetsCompat(insets)
        val gesture = compat.getInsets(WindowInsetsCompat.Type.systemGestures())
        systemGestureInsetsLeft = gesture.left
        systemGestureInsetsRight = gesture.right
        return super.onApplyWindowInsets(insets)
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    /** 本次手势的按下时刻（SystemClock.uptimeMillis），用于估算平均速度判断是否「用力快划」。 */
    private var downTime = 0L

    /** 1x 时在「返回手势让位区」内起手置位：整场手势吞掉，不翻页也不下放给 PhotoView。 */
    private var backZoneGesture = false

    /** 系统手势内边距（px），在 [onApplyWindowInsets] 实测缓存。0 表示尚未收到 insets。 */
    private var systemGestureInsetsLeft = 0
    private var systemGestureInsetsRight = 0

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

    /** 已接管纵向下滑关闭：本场手势的 MOVE 全部转成透明度反馈，不再交给子 View。 */
    private var dismissTracking = false
    /** 下滑关闭累计的纵向位移（px），仅 [dismissTracking] 期间有效。 */
    private var dismissDy = 0f

    /**
     * 下滑关闭回调：纵向为主且未放大、松手时超过 [DISMISS_FRACTION] 屏高即触发。
     * 由宿主 Activity 注入（原实现挂在 pager.setOnTouchListener 旁路上，图片页收不到事件）。
     */
    var onDismiss: (() -> Unit)? = null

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
                // 上一场 fakeDrag 若因异常路径没收尾，先把 pager 放回吸附态再开始新手势，
                // 否则 beginFakeDrag 会返回 false，整场手势变成「手指动了但画面不动」。
                if (stealing || fakeDragging) {
                    runCatching { if (fakeDragging) pager.endFakeDrag() }
                }
                resetGesture()
                downTime = SystemClock.uptimeMillis()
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
                // 1x 且落在「返回手势让位区」（系统实测 inset + touchSlop）内：整场吞掉，
                // 不翻页也不下放给 PhotoView，把这段边缘横滑让给系统「侧滑=返回」。
                // 方向在 DOWN 时刻还判不出，故整段手势按让位处理（见 [isBackZoneDown]）。
                if (isBackZoneDown(
                        scale = pv?.scale ?: 1f,
                        downX = ev.x,
                        viewWidth = width,
                        insetLeftPx = systemGestureInsetsLeft,
                        insetRightPx = systemGestureInsetsRight,
                        touchSlopPx = touchSlop
                    )
                ) {
                    backZoneGesture = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                return super.dispatchTouchEvent(ev)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (backZoneGesture) return true
                // 第二根手指落下：本场手势彻底放弃接管。若已抢到事件，先把 fake drag
                // 收尾，避免 pager 停在半页。
                if (stealing) abortDrag(pager)
                abandoned = true
                return super.dispatchTouchEvent(ev)
            }

            MotionEvent.ACTION_MOVE -> {
                if (backZoneGesture) return true
                if (dismissTracking) {
                    updateDismissAlpha(ev.y - downY)
                    return true
                }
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

                if (abandoned) return passToChild(ev)
                if (ev.pointerCount > 1) {
                    abandoned = true
                    return passToChild(ev)
                }

                val dx = ev.x - downX
                val dy = ev.y - downY
                val pv = photoView()
                val scale = pv?.scale ?: 1f

                // 纵向为主 + 未放大 → 下滑关闭。这条判定原本挂在 PhotoViewerActivity 的
                // pager.setOnTouchListener 旁路上（图片页 PhotoView 吃掉手势后该旁路收不到
                // 事件，是死代码），现在整体搬进本类，与横滑翻页共用同一个裁决点。
                if (pv != null && !tracking && isVerticalDismissDrag(scale, dx, dy, touchSlop)) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    sendCancelToChild(ev)
                    dismissTracking = true
                    updateDismissAlpha(dy)
                    return true
                }

                if (pv == null) return passToChild(ev)
                val horizontalDominant = abs(dx) > touchSlop && abs(dx) > abs(dy)
                if (!horizontalDominant) return passToChild(ev)

                // 翻页目标见 [pageTargetFor]：未放大时整幅横滑即翻页；放大时只有图已顶到
                // 该方向边缘才翻页，否则继续交给 PhotoView 平移。
                val target = resolvePageTarget(pager, dx)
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
                if (backZoneGesture) {
                    backZoneGesture = false
                    refreshSystemGestureExclusion()
                    return true
                }
                if (dismissTracking) {
                    val commit = shouldDismissOnRelease(dismissDy, height, DISMISS_FRACTION)
                    finishDismiss(commit)
                    refreshSystemGestureExclusion()
                    return true
                }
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
                if (backZoneGesture) {
                    backZoneGesture = false
                    refreshSystemGestureExclusion()
                    return true
                }
                if (dismissTracking) {
                    finishDismiss(false)
                    refreshSystemGestureExclusion()
                    return true
                }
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
        // 收尾统一走 [commitRelease]：「速度优先、位移兜底」——快划直接强制翻页，
        // 治「放大贴边时用力划也翻不动（便秘）」。
        commitRelease(
            pager = pager,
            totalDx = ev.x - downX,
            elapsedMs = SystemClock.uptimeMillis() - downTime,
            step = ev.x - lastX,
            fakeDragging = fakeDragging,
            stealTarget = stealTarget,
            stolenDx = stolenDx,
            viewWidth = width
        )
        resetGesture()
    }

    /**
     * 手势收尾的统一提交逻辑（供 [finishDrag] 调用，也便于单测直接注入参数）。
     *
     * 治「便秘」的核心：fakeDrag 期间手指行程大部分被「先把图平移到边」吃掉，
     * 剩余位移不足以让 PagerSnapHelper 吸附到下一页。这里改成「速度优先、位移兜底」：
     *  - 平均速度 v >= minFling * [COMMIT_FLING_FACTOR] → 先 endFakeDrag 再
     *    setCurrentItem(target, true) 强制翻页（绕过吸附回弹）；
     *  - 否则维持 endFakeDrag 由吸附决定（慢速小幅不会误翻）。
     * fakeDrag 不可用时（兜底分支）：速度达标 或 位移超过 [COMMIT_FRACTION] 屏宽，
     * 满足其一即翻。
     *
     * @return 是否强制翻页（true = 已调 [ViewPager2.setCurrentItem] 翻到 stealTarget）。
     */
    internal fun commitRelease(
        pager: ViewPager2,
        totalDx: Float,
        elapsedMs: Long,
        step: Float,
        fakeDragging: Boolean,
        stealTarget: Int,
        stolenDx: Float,
        viewWidth: Int,
        minFlingVelocityPxPerSec: Float = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat()
    ): Boolean {
        val force = decideReleaseCommit(
            totalDx = totalDx,
            elapsedMs = elapsedMs,
            fakeDragging = fakeDragging,
            stolenDx = stolenDx,
            viewWidth = viewWidth,
            minFlingVelocityPxPerSec = minFlingVelocityPxPerSec,
            commitFraction = COMMIT_FRACTION,
            flingFactor = COMMIT_FLING_FACTOR
        ) == ReleaseCommit.FORCE_COMMIT
        if (fakeDragging) {
            if (step != 0f) pager.fakeDragBy(step)
            pager.endFakeDrag()
        }
        if (force && stealTarget >= 0) pager.setCurrentItem(stealTarget, true)
        return force && stealTarget >= 0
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
        backZoneGesture = false
        dismissTracking = false
        dismissDy = 0f
    }

    /**
     * 收集「此刻横滑该翻到哪一页」的现场参数，判定本体见纯函数 [pageTargetFor]。
     *
     * 未放大（scale≈1）：整幅横滑就是翻页，右滑→上一页、左滑→下一页；
     * 已放大且图横向可平移：只有图已顶到该方向边缘才翻页，否则留给 PhotoView 平移；
     * 已放大但图不比视口宽（没有平移余地）：与未放大同样整幅横滑翻页。
     */
    private fun resolvePageTarget(pager: ViewPager2, dx: Float): Int {
        val pv = photoView() ?: return -1
        val zoomed = pv.scale > MIN_TRACK_SCALE
        val pannable = zoomed && isHorizontallyPannable(pv)
        val rect = pv.displayRect
        val viewWidth = pv.width.toFloat()
        val atLeftEdge = rect != null && viewWidth > 0f && rect.left >= -edgeEps
        val atRightEdge = rect != null && viewWidth > 0f && rect.right <= viewWidth + edgeEps
        return pageTargetFor(
            dx = dx,
            currentItem = pager.currentItem,
            itemCount = pager.adapter?.itemCount ?: 0,
            zoomed = zoomed,
            pannable = pannable,
            atLeftEdge = atLeftEdge,
            atRightEdge = atRightEdge
        )
    }

    /** 下滑关闭进行中：整体透明度跟着纵向位移走，给「即将关闭」的反馈。 */
    private fun updateDismissAlpha(dy: Float) {
        dismissDy = dy.coerceAtLeast(0f)
        val maxDrag = height.coerceAtLeast(1)
        pager?.alpha = (1f - dismissDy / maxDrag).coerceIn(0.3f, 1f)
    }

    /** 下滑关闭收尾：达标就回调宿主关闭页面，否则回弹透明度。 */
    private fun finishDismiss(commit: Boolean) {
        if (commit) {
            onDismiss?.invoke()
        } else {
            pager?.animate()?.alpha(1f)?.setDuration(150)?.start()
        }
        dismissTracking = false
        dismissDy = 0f
    }

    /** 图横向是否可平移（displayRect 比视口宽）。不可平移时交给 PhotoView 原生放行。 */
    private fun isHorizontallyPannable(pv: PhotoView): Boolean {
        val rect = pv.displayRect ?: return false
        val viewWidth = pv.width.toFloat()
        return viewWidth > 0f && rect.width() > viewWidth + edgeEps
    }

    private fun photoView(): PhotoView? = findViewById<PhotoView>(R.id.photo_view)

    /** 本控件是否是「此刻贴在 pager 视口内」的那一页（邻页会被平移整整一屏）。 */
    private fun isCurrentPageView(): Boolean {
        val pager = pager ?: return false
        if (!isAttachedToWindow || !pager.isAttachedToWindow || width <= 0) return false
        val me = IntArray(2)
        val pg = IntArray(2)
        getLocationInWindow(me)
        pager.getLocationInWindow(pg)
        return abs(me[0] - pg[0]) < width / 2
    }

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
        // offscreenPageLimit=1 时邻页也持有本控件、也会调本方法；排除区用的是窗口坐标，
        // 用被平移出屏的邻页去登记会造出位置错误的排除带（既不返回也不翻页的死区）。
        // 因此只让「与 pager 左边缘重合」的当前页登记。
        if (!isCurrentPageView()) {
            if (systemGestureExclusionRects.isNotEmpty()) setSystemGestureExclusionRects(emptyList())
            lastExclusionSides = emptySet()
            return
        }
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
        // 条宽取「实测系统手势 inset」与 GESTURE_EDGE_DP 的较大者，不写死 24dp：
        // inset 偏大的机型上 24dp 会比系统返回区窄，留下「既不返回也不翻页」的死区。
        val dpStrip = (GESTURE_EDGE_DP * resources.displayMetrics.density).roundToInt()
        val rects = mutableListOf<Rect>()
        if (EdgeSide.LEFT in sides) {
            rects += Rect(0, 0, exclusionStripPx(systemGestureInsetsLeft, dpStrip, w), h)
        }
        if (EdgeSide.RIGHT in sides) {
            rects += Rect(w - exclusionStripPx(systemGestureInsetsRight, dpStrip, w), 0, w, h)
        }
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
        /**
         * 翻页提交的「速度优先」倍率：平均速度达到系统最小 fling 速度的该倍数即强制翻页。
         * 初值 1.5（≈75dp/s，1080p 约 225px/s）；与 0.15 屏宽位移兜底一起构成「速度/位移双阈值」。
         * 数值需真机手感回归。
         */
        const val COMMIT_FLING_FACTOR = 1.5f
        /**
         * 下滑关闭的位移阈值（占视口高度比例）：松手时纵向位移超过该比例即关闭页面。
         * 0.2 沿用原 PhotoViewerActivity 旁路的数值，保证手感不变；需真机回归。
         */
        const val DISMISS_FRACTION = 0.2f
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
 * 规则（方案B：翻页只走 fakeDrag，本集合只管「系统手势排除区」，两者判据对齐但职责分开）：
 * - 未放大(scale<=MIN_TRACK_SCALE)、视口无效、单图 → emptySet()
 *   （未放大时横滑由整幅翻页分支处理，左右边缘不是系统手势竞争区）
 * - LEFT 入集合：图已顶左边缘(contentLeft>=-edgeEps) 且非首图(currentItem>0)
 * - RIGHT 入集合：图已顶右边缘(contentRight<=viewWidth+edgeEps) 且非末图(currentItem<itemCount-1)
 *
 * 与 resolvePageTarget 的接管判据逐条对齐：dx>0→LEFT 侧接管(cur-1) 需 currentItem>0；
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

/**
 * 手势收尾时的翻页判定。纯 JVM 函数（参数全部来自触摸事件与接管状态，不碰 View 实例），
 * 便于单测直接覆盖「速度优先、位移兜底」的每个分支。
 *
 * @return [ReleaseCommit.FORCE_COMMIT] 越过吸附直接翻页；[ReleaseCommit.SNAP] 交回弹吸附。
 */
internal fun decideReleaseCommit(
    totalDx: Float,
    elapsedMs: Long,
    fakeDragging: Boolean,
    stolenDx: Float,
    viewWidth: Int,
    minFlingVelocityPxPerSec: Float,
    commitFraction: Float,
    flingFactor: Float
): ReleaseCommit {
    val velocity = if (elapsedMs > 0L) abs(totalDx) / (elapsedMs / 1000f) else 0f
    val flingCommit = velocity >= minFlingVelocityPxPerSec * flingFactor
    // 位移兜底只在 fakeDrag 不可用（走不了速度分支）时生效：fakeDrag 期间手指行程已被
    // 「先把图平移到边」吃掉，此时再用位移阈值强制翻页会与吸附回弹叠加、反而误翻。
    val displacementCommit = !fakeDragging && viewWidth > 0 && abs(stolenDx) > viewWidth * commitFraction
    return if (flingCommit || displacementCommit) ReleaseCommit.FORCE_COMMIT else ReleaseCommit.SNAP
}

/** 翻页提交结果：强制翻页 / 交吸附回弹。 */
internal enum class ReleaseCommit { FORCE_COMMIT, SNAP }

/**
 * 1x 时判断这次按下是否落在「系统返回手势让位区」内。纯函数，便于单测。
 *
 * 让位区宽度 = 实测系统手势内边距(inset) + touchSlop（约 28dp）。落在其中且未放大时，
 * 该次手势整体吞掉、不翻页也不下放给 PhotoView，把这段边缘横滑让给系统「侧滑=返回」。
 * 方向在按下瞬间判不出，故整段手势按让位处理（见 [EdgeSwipeFrameLayout.dispatchTouchEvent]）。
 */
internal fun isBackZoneDown(
    scale: Float,
    downX: Float,
    viewWidth: Int,
    insetLeftPx: Int,
    insetRightPx: Int,
    touchSlopPx: Int
): Boolean {
    if (scale > EdgeSwipeFrameLayout.MIN_TRACK_SCALE || viewWidth <= 0) return false
    val left = insetLeftPx + touchSlopPx
    val right = insetRightPx + touchSlopPx
    return downX <= left || downX >= viewWidth - right
}

/**
 * 计算某侧系统手势排除区窄条宽度（px）。取「实测 inset」与 [EdgeSwipeFrameLayout.GESTURE_EDGE_DP]
 * 的较大者，再夹到 [1, 视口宽/2]。纯函数，便于单测。
 */
internal fun exclusionStripPx(insetPx: Int, dpStripPx: Int, viewWidth: Int): Int =
    max(insetPx, dpStripPx).coerceIn(1, (viewWidth / 2).coerceAtLeast(1))

/**
 * 横滑翻页的目标页判定（纯函数，便于单测）。返回 -1 表示本类不接管。
 *
 * 这是「单一裁决点」的落点：ViewPager2 的 isUserInputEnabled 已关闭，翻页只由本类
 * 的 fakeDrag 驱动，所以「什么时候翻页」只在这里判一次。
 *
 * - 放大且图横向可平移：图顶到左边缘且右滑 → 上一页；顶到右边缘且左滑 → 下一页；
 *   其余情况（图两侧都还能平移）返回 -1，交 PhotoView 平移。
 * - 未放大、或放大但图不比视口宽：整幅横滑即翻页。
 * - 首/末页越界返回 -1。
 */
internal fun pageTargetFor(
    dx: Float,
    currentItem: Int,
    itemCount: Int,
    zoomed: Boolean,
    pannable: Boolean,
    atLeftEdge: Boolean,
    atRightEdge: Boolean
): Int {
    if (itemCount <= 1) return -1
    val target = when {
        zoomed && pannable -> when {
            dx > 0f && atLeftEdge -> currentItem - 1
            dx < 0f && atRightEdge -> currentItem + 1
            else -> -1
        }
        dx > 0f -> currentItem - 1
        dx < 0f -> currentItem + 1
        else -> -1
    }
    return if (target in 0 until itemCount) target else -1
}

/**
 * 这次 MOVE 是否构成「下滑关闭」：未放大（scale<=MIN_TRACK_SCALE）且纵向为主、超过 touchSlop。
 * 纯函数，便于单测；与横滑翻页共用同一份位移/touchSlop，避免两套阈值打架。
 */
internal fun isVerticalDismissDrag(scale: Float, dx: Float, dy: Float, touchSlopPx: Int): Boolean =
    scale <= EdgeSwipeFrameLayout.MIN_TRACK_SCALE && dy > touchSlopPx && dy > abs(dx)

/** 松手时纵向位移是否够「关闭」：超过 [EdgeSwipeFrameLayout.DISMISS_FRACTION] 屏高。纯函数。 */
internal fun shouldDismissOnRelease(dy: Float, viewHeight: Int, fraction: Float): Boolean =
    viewHeight > 0 && dy > viewHeight * fraction
