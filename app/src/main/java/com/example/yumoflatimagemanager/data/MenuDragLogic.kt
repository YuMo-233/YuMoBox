package com.example.yumoflatimagemanager.data

import kotlin.math.abs

/**
 * 「更多」整理态拖拽的纯几何与速度计算（无 Android 依赖，可 JVM 单测）。
 *
 * 拖拽期间每帧要做两件事：判断「指针下的目标格是谁」和「靠近边缘时要不要替用户滚动」。
 * 这两件事都只跟坐标、尺寸有关，抽成纯函数后可以脱离 Compose 直接验证，
 * 也避免把易错的边界判断散落在手势回调里。
 */
object MenuDragLogic {

    /** 自动滚动触发带宽度（dp）：指针进入距视口上/下边缘这么近的区域才开始滚动。 */
    const val SCROLL_TRIGGER_BAND_DP = 48

    /** 触发带最外沿的峰值速度倍率（相对基础速度）。 */
    const val MAX_SCROLL_SPEED_MULTIPLIER = 10f

    /** 单次程序化滚动的最大时长（毫秒）。 */
    const val SCROLL_SLICE_MAX_DURATION_MS = 100L

    /** 滚动无法推进（已到真边缘）时的重试间隔（毫秒）。 */
    const val SCROLL_SLICE_WAIT_WHEN_BLOCKED_MS = 100L

    /** 倍率 1× 时每秒滚动的像素。 */
    const val BASE_SCROLL_PX_PER_SECOND = 120f

    /** 一次落点变更后，等待布局反映新位置的上限（毫秒）。 */
    const val MOVE_LAYOUT_TIMEOUT_MS = 1000L

    /** 视口内的一块矩形，单位像素，原点为视口左上角。 */
    data class DragRect(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f

        fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom

        fun shiftedBy(dx: Float, dy: Float): DragRect =
            DragRect(left + dx, top + dy, right + dx, bottom + dy)
    }

    /** 视口内的一个可见格：它在扁平列表里的下标，以及它在视口里的矩形。 */
    data class IndexedCell(val index: Int, val rect: DragRect)

    /** 滚动方向；[NONE] 表示当前没有程序化滚动。 */
    enum class ScrollDirection { UP, DOWN, NONE }

    /**
     * 指针在触发带内的速度倍率。
     *
     * 返回值**带符号**：负=向上滚，正=向下滚，0=两带之外（不滚）。
     * 侵入深度线性映射到 `0 → maxMultiplier`，带的最外沿即视口边缘时取到峰值。
     */
    fun autoScrollMultiplier(
        pointerY: Float,
        viewportTop: Float,
        viewportBottom: Float,
        band: Float,
        maxMultiplier: Float = MAX_SCROLL_SPEED_MULTIPLIER,
    ): Float {
        if (band <= 0f || viewportBottom <= viewportTop || maxMultiplier <= 0f) return 0f
        val intoTop = pointerY - viewportTop
        val intoBottom = viewportBottom - pointerY
        return when {
            intoTop < band -> {
                val depth = ((band - intoTop) / band).coerceIn(0f, 1f)
                -depth * maxMultiplier
            }
            intoBottom < band -> {
                val depth = ((band - intoBottom) / band).coerceIn(0f, 1f)
                depth * maxMultiplier
            }
            else -> 0f
        }
    }

    /** 由倍率推出滚动方向。 */
    fun directionOf(multiplier: Float): ScrollDirection = when {
        multiplier > 0f -> ScrollDirection.DOWN
        multiplier < 0f -> ScrollDirection.UP
        else -> ScrollDirection.NONE
    }

    /**
     * 一个滚动切片应移动的像素（带符号）。
     * 切片时长参与换算，保证「同样的倍率、不同的切片长度」速度一致。
     */
    fun scrollSlicePixels(
        multiplier: Float,
        sliceDurationMs: Long = SCROLL_SLICE_MAX_DURATION_MS,
        basePxPerSecond: Float = BASE_SCROLL_PX_PER_SECOND,
    ): Float {
        if (sliceDurationMs <= 0L) return 0f
        return basePxPerSecond * (sliceDurationMs / 1000f) * multiplier
    }

    /**
     * 落点判定：拖拽矩形压住了哪个格。
     *
     * 顺序为「行带包含 → 中心包含 → 最近中心」：
     * 1. 先把拖拽矩形纵向扩成整行（用行高的一半向上下展开），命中该行的格再按 x 距离取最近——
     *    这样在一行中间松开也能吸附到离手指最近的那一格，而不是掉进行间空隙；
     * 2. 行带没命中时退回严格中心包含；
     * 3. 仍没有则退化为欧氏最近中心，保证边缘处也有确定结果。
     *
     * 被拖项自身不参与判定。可见格为空时返回 null（调用方据此不移动，原地归位）。
     */
    fun resolveDropTarget(
        draggedRect: DragRect,
        draggingIndex: Int,
        cells: List<IndexedCell>,
    ): Int? {
        val others = cells.filter { it.index != draggingIndex }
        if (others.isEmpty()) return null

        val rowHeight = others.maxOfOrNull { it.rect.height } ?: draggedRect.height
        val bandTop = draggedRect.centerY - rowHeight / 2f
        val bandBottom = draggedRect.centerY + rowHeight / 2f

        val inRowBand = others.filter {
            it.rect.centerY >= bandTop && it.rect.centerY <= bandBottom &&
                it.rect.centerX >= draggedRect.left && it.rect.centerX <= draggedRect.right
        }
        if (inRowBand.isNotEmpty()) {
            return inRowBand.minByOrNull { abs(it.rect.centerX - draggedRect.centerX) }?.index
        }

        val centerInside = others.filter { draggedRect.contains(it.rect.centerX, it.rect.centerY) }
        if (centerInside.isNotEmpty()) {
            return centerInside.minByOrNull { abs(it.rect.centerX - draggedRect.centerX) }?.index
        }

        return others.minByOrNull {
            val dx = it.rect.centerX - draggedRect.centerX
            val dy = it.rect.centerY - draggedRect.centerY
            dx * dx + dy * dy
        }?.index
    }

    /**
     * 目标是否比当前位置更靠「滚动方向」的远端。
     *
     * 自动滚动把新格滚进视野时，若不加这道约束，指针停在原地也会把落到带里的格当成目标，
     * 导致顺序来回跳。只接受沿滚动方向更远的目标即可消除这种抖动。
     */
    fun isFartherInDirection(
        from: Int,
        to: Int,
        direction: ScrollDirection,
    ): Boolean = when (direction) {
        ScrollDirection.DOWN -> to > from
        ScrollDirection.UP -> to < from
        ScrollDirection.NONE -> true
    }

    /**
     * 拖动中被挤开的项应向哪个方向让位：目标在拖拽点右侧显示在左边，反之在右。
     * 仅供渲染层做位移提示，返回 -1/0/1。
     */
    fun yieldShift(fromCenterX: Float, toCenterX: Float, minGap: Float = 1f): Int {
        val delta = fromCenterX - toCenterX
        return when {
            delta > minGap -> 1
            delta < -minGap -> -1
            else -> 0
        }
    }
}
