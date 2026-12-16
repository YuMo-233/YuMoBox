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

    /**
     * 指针是否落在以 [rowRect] 为基准的「行带」内（纵向中心距 ≤ 半行高 + [extraTolerance]）。
     *
     * 用途：底行（含焊死的「更多」）没有可拖落点格时（外层空），仍要能把抽屉项拖回底行；
     * 判据就是「指针纵向在这条行带里」，不必依赖任何可拖格命中。
     */
    fun isInRowBand(pointerY: Float, rowRect: DragRect, extraTolerance: Float = 0f): Boolean {
        val half = rowRect.height / 2f + extraTolerance
        return pointerY >= rowRect.centerY - half && pointerY <= rowRect.centerY + half
    }

    /**
     * 一次让位解算的完整结果：**位移表**与**必须淡出的格**。
     *
     * 两者必须由同一次解算成套产出。渲染层若分头各算一遍，就会出现两种可见缺陷：
     * ①淡了但周围没人动（实测几何不足时位移表为空、跨行集合却非空 → 无故变暗）；
     * ②被兜底摘掉却没淡（它停在原地、邻居滑过来正好压在它身上 → 用户说的"重叠"）。
     */
    data class YieldPlan(
        /** id → (dx, dy)。表里没有的可见格位移为 0；被拖项自身不在表里（它跟手）。 */
        val deltas: Map<String, Pair<Float, Float>>,
        /** 本次放弃位移、必须随动画淡出的格。渲染层据此给 alpha 与降 z 序。 */
        val faded: Set<String>,
    ) {
        companion object {
            val EMPTY = YieldPlan(emptyMap(), emptySet())
        }
    }

    /**
     * 拖拽让位：算出每个**非被拖可见格**要平移多少（dx, dy），松手落位后才正好躺在它的新槽位上。
     *
     * 旧实现拿「目标视觉槽位在当前布局里的占位格矩形」当目标，有两种必然重叠：
     * 1) 占位格不存在（新开一行、隐藏项腾出的空位、行尾空槽）→ 本格原地不动，而邻居已经占住
     *    它腾出的坑，两格压在一起；
     * 2) 占位格存在但各格宽度不等（按钮宽度随文案变化）→ 中心互换后首尾仍然相交。
     *
     * 这里改为「按落位后的几何直接解目标中心」：先用 [MenuOrderLogic.reorderOnDrop] 试算落位后的
     * 顺序（与松手落位完全同口径），再按**落位后的行成员**重新做一次 SpaceEvenly 均分。行盒
     * （左右边界）与行中心线从**当前实测矩形**反推（取相邻间距的中位数外扩），不硬编码格宽，
     * 因此 compact/non-compact 两档、文案长短、真实行宽变化都不会让预测漂移。
     *
     * 抽屉行数变化（被挤入/挤出一项）时行高与行距同样取实测中位数，并以当前抽屉最下沿为锚、
     * 自底向上推每一行的中心线——与 Column「面板贴底、抽屉向上长」的真实布局一致。
     *
     * 返回 [YieldPlan]：位移表 + **本次被放弃位移的格**（跨行的 + 兜底摘掉的）。
     * 两者必须由同一次计算产出——渲染层若各算一遍，就会出现「淡了但没人动」或
     * 「被兜底摘了却没淡」（挑刺抓到的 M1）。被放弃位移的格必须淡出，否则它停在原地、
     * 邻居滑过来正好压在它身上。
     *
     * 不变量（[MenuDragLogicTest] 断言）：位移目标两两不相交；一个目标槽位只对应一个源格。
     */
    fun planYield(
        flat: List<String>,
        draggedId: String,
        hoverIndex: Int,
        rowSpacing: Float,
        rects: Map<String, DragRect>,
        isVisible: (String) -> Boolean,
    ): YieldPlan {
        val from = flat.indexOf(draggedId)
        if (from < 0 || hoverIndex !in flat.indices || hoverIndex == from) return YieldPlan.EMPTY
        if (flat[from] == MenuOrderLogic.MORE_SENTINEL) return YieldPlan.EMPTY
        val preview = MenuOrderLogic.reorderOnDrop(flat, from, hoverIndex).flat
        if (preview == flat) return YieldPlan.EMPTY

        val deltas = LinkedHashMap<String, Pair<Float, Float>>()

        // ── 底行：可见外层项 + 焊死的「更多」（「更多」永远参与均分）──
        val curBottom = rowMembers(flat, isVisible, bottom = true)
        val newBottom = rowMembers(preview, isVisible, bottom = true)
        val bottomBox = rowBox(curBottom, rects)
        val bottomCenterY = rowCenterY(curBottom, rects)
        if (bottomBox != null && bottomCenterY != null) {
            distributeRow(curBottom, newBottom, bottomBox, bottomCenterY, draggedId, rects, deltas)
        }

        // ── 抽屉：每 DRAWER_COLUMNS 个一行 ──
        val curRows = rowMembers(flat, isVisible, bottom = false).chunked(MenuOrderLogic.DRAWER_COLUMNS)
        val newRows = rowMembers(preview, isVisible, bottom = false).chunked(MenuOrderLogic.DRAWER_COLUMNS)
        // 兜底行盒：只在「本行实测不足两格」（新开的一行）时用，取格数最多的那行（样本多、反推最稳）。
        val fallbackDrawerBox = curRows.sortedByDescending { it.size }
            .firstNotNullOfOrNull { rowBox(it, rects) }
        if (curRows.isNotEmpty() && newRows.isNotEmpty()) {
            val rowCentersY = if (curRows.size == newRows.size) {
                curRows.map { rowCenterY(it, rects) }
            } else {
                drawerFlowRowCenters(curRows, newRows.size, rowSpacing, rects)
            }
            newRows.forEachIndexed { rowIndex, newRow ->
                val centerY = rowCentersY.getOrNull(rowIndex) ?: return@forEachIndexed
                val curRow = curRows.getOrNull(rowIndex) ?: emptyList()
                // **每行用自己那一行的实测盒**：各行的格数不同 → SpaceEvenly 的真实留白也不同，
                // 共用「最宽那行」的盒会把没变动的行也算出非 0 位移（无端挪位）。
                // 只有本行实测不足（新开行）才退回兜底盒。
                val box = rowBox(curRow, rects) ?: fallbackDrawerBox ?: return@forEachIndexed
                distributeRow(curRow, newRow, box, centerY, draggedId, rects, deltas)
            }
        }

        // ── 只保留「同一行内」的让位：跨行的格不预演 ──
        //
        // 为什么同行内一定是安全的（**可证**，不是抽样）：设某行相邻两格 i、j（i 在 j 左），
        // 当前布局与目标布局都互不相交 → 间距 `left_j - right_i` 在两端都 ≥ 0；而线性插值下
        // 该间距 = (1-t)·当前间距 + t·目标间距，是两个非负数的凸组合 → 任意 t ∈ [0,1] 仍 ≥ 0。
        // 又因为 preview 只是把**一个**元素搬到别处，同行的其余元素相对顺序不变，故上式对每对
        // 相邻格成立，逐对推出整行不叠。行整体纵向平移（行数变化时各行中心同步移动）不影响该结论。
        //
        // 跨行的格则不安全：它要纵穿整个行距，而目标行里的格正横向顺移，进入时对方还没让开
        // （实测 t≈0.1~0.9 多段重叠）。**只把这一格从让位表摘掉**——它停在原位，落位时由真实
        // 布局一次性归位。绝不去摘它撞到的那些格：那些格本身轨迹完好，摘了等于让整行失去动画
        // （早期实现就是逐轮摘，被挑刺抓到"连锁误摘 → 该场景零动画"）。
        //
        // 被拖项不参与：它抬层浮在最上面，与谁重叠都是正常的"拿着卡片划过"。
        val crossing = crossBandIds(flat, draggedId, hoverIndex, isVisible)
        deltas.entries.removeAll { (id, _) -> id in crossing }

        val removedByResidual = LinkedHashSet<String>()
        resolveResidualOverlaps(rects, deltas, removedByResidual)

        // 弃动即淡出：**跨行的**与**兜底被摘的**都要淡，否则它们停在原地、邻居滑过来正好压住
        // （挑刺 M2：兜底摘掉的那一格以前没有淡出通道，正是"两格叠住"的来源）。
        // 但若整张位移表本就是空的（实测几何不足，谁都不动），就**什么都不淡**——否则会无缘
        // 无故把跨行格变暗而周围一格没动（挑刺 M1 后果 A）。
        val faded: Set<String> = if (deltas.isEmpty()) {
            emptySet()
        } else {
            (crossing + removedByResidual).toSet()
        }
        return YieldPlan(deltas, faded)
    }

    /**
     * 这次拖拽里哪些格会**换行**（从底行进抽屉、或从抽屉进底行）。
     *
     * 这些格不能做位移预演：它们要纵穿整个行距，而目标行里的格正横向顺移，进入时对方还没让开
     * （实测多段重叠）；纯平移不存在能绕开别人的路径（横着走撞同行，竖着走撞目标行的占位者）。
     *
     * 只把它们从让位表里摘掉还不够——被摘的格停在原地，而同行的格会滑进它腾出的坑，
     * 于是「静止的跨行格」和「滑过来的同行格」在动画末尾叠在一起。所以渲染层还要把它们的
     * alpha 随进度淡出（Material fade-through）：几何上仍有交叠，但那时它已经看不见了。
     * 松手落位后布局真实重排，它在新位置重新以不透明出现。
     */
    fun crossBandIds(
        flat: List<String>,
        draggedId: String,
        hoverIndex: Int,
        isVisible: (String) -> Boolean,
    ): Set<String> {
        val from = flat.indexOf(draggedId)
        if (from < 0 || hoverIndex !in flat.indices || hoverIndex == from) return emptySet()
        // 「更多」哨兵不可拖：reorderOnDrop 会原样返回 flat，因而 preview == flat → 空集。
        val preview = MenuOrderLogic.reorderOnDrop(flat, from, hoverIndex).flat
        if (preview == flat) return emptySet()
        val cur = bandOf(flat, isVisible)
        val next = bandOf(preview, isVisible)
        return cur.keys.filter { id ->
            id != draggedId && next[id] != null && cur[id] != next[id]
        }.toSet()
    }

    /** 底行的分区号。 */
    private const val BAND_BOTTOM = 0

    /**
     * 每个可见格当前属于哪一「行带」：底行 = [BAND_BOTTOM]，抽屉第 k 行 = k+1。
     * 行带是判断"这一格会不会纵穿别的行"的依据（见 [planYield] 的安全证明）。
     */
    private fun bandOf(flat: List<String>, isVisible: (String) -> Boolean): Map<String, Int> {
        val moreIndex = flat.indexOf(MenuOrderLogic.MORE_SENTINEL)
        val out = HashMap<String, Int>(flat.size)
        if (moreIndex < 0) return out
        for (i in 0 until moreIndex) {
            val id = flat[i]
            if (isVisible(id)) out[id] = BAND_BOTTOM
        }
        var ordinal = 0
        for (i in moreIndex + 1 until flat.size) {
            val id = flat[i]
            if (!isVisible(id)) continue
            out[id] = 1 + ordinal / MenuOrderLogic.DRAWER_COLUMNS
            ordinal++
        }
        return out
    }

    /**
     * 防御性兜底：摘掉「动画中途仍会相交」的**移动中**的格，直到没有冲突。
     *
     * 正常情况下 [planYield] 的「跨行格一律不预演 + 同行凸组合可证不相交」已足够，
     * 本函数一次都不会触发。留着是因为"宁可少动一格，也不能让两格叠在一起"：万一实测几何
     * 与假设不符（例如布局动画中途测到怪异的行盒），这里能兜住。
     *
     * 只摘**移动的**那一方：静止格（不在表里或位移为 0）永不摘——早期版本按"谁更跨行"摘，
     * 摘下的格变静止障碍，逐轮把同一行横移格连锁摘空，表现为该场景完全没有让位动画。
     */
    internal fun resolveResidualOverlaps(
        rects: Map<String, DragRect>,
        deltas: MutableMap<String, Pair<Float, Float>>,
        removed: MutableSet<String> = LinkedHashSet(),
    ): Map<String, Pair<Float, Float>> {
        var guard = 0
        while (guard++ <= deltas.size) {
            val ids = deltas.keys.toList()
            var victim: String? = null
            search@ for (i in ids.indices) {
                for (j in i + 1 until ids.size) {
                    if (trajectoriesOverlap(
                            rects.getValue(ids[i]), deltas.getValue(ids[i]),
                            rects.getValue(ids[j]), deltas.getValue(ids[j]),
                        )
                    ) {
                        val di = deltas.getValue(ids[i])
                        val dj = deltas.getValue(ids[j])
                        val mi = di.first * di.first + di.second * di.second
                        val mj = dj.first * dj.first + dj.second * dj.second
                        victim = if (mi >= mj) ids[i] else ids[j]
                        break@search
                    }
                }
            }
            val v = victim ?: break
            deltas.remove(v)
            removed.add(v)
        }
        return deltas
    }

    /**
     * 两格沿各自直线轨迹平移时，在 t∈(0,1) 内是否存在某一时刻相交。**精确解，不采样**。
     *
     * x 轴重叠 ⟺ `a.left+t·dax < b.right+t·dbx` 且 `b.left+t·dbx < a.right+t·dax`；y 轴同理。
     * 四条都是 `t·c < d` 的形式 → 各自给出 t 的半轴区间，求交后若仍有正长度即有相交时刻。
     * t 取开区间：端点 t=0 是当前真实布局（本就不相交），t=1 是目标布局（已验过不相交）。
     */
    internal fun trajectoriesOverlap(
        a: DragRect,
        da: Pair<Float, Float>,
        b: DragRect,
        db: Pair<Float, Float>,
    ): Boolean {
        var lo = 0f
        var hi = 1f
        fun apply(c: Float, d: Float): Boolean = when {
            c > 1e-6f -> { hi = minOf(hi, d / c); hi > lo }
            c < -1e-6f -> { lo = maxOf(lo, d / c); hi > lo }
            else -> d > 0f
        }
        val feasible = apply(da.first - db.first, b.right - a.left) &&
            apply(db.first - da.first, a.right - b.left) &&
            apply(da.second - db.second, b.bottom - a.top) &&
            apply(db.second - da.second, a.bottom - b.top)
        return feasible && lo < hi - 1e-4f
    }

    /**
     * 一行的成员（只看可见项）。[bottom] = 底行：可见外层项 + 「更多」；否则为「更多」之后的抽屉项。
     * 「更多」无论 visible 与否都焊在底行末尾（它由 [MenuOrderLogic.MORE_SENTINEL] 表达，不是真实条目）。
     */
    private fun rowMembers(
        flat: List<String>,
        isVisible: (String) -> Boolean,
        bottom: Boolean,
    ): List<String> {
        val moreIndex = flat.indexOf(MenuOrderLogic.MORE_SENTINEL)
        if (bottom) {
            val end = if (moreIndex >= 0) moreIndex else flat.size
            val members = ArrayList<String>(end + 1)
            for (i in 0 until end) {
                val id = flat[i]
                if (isVisible(id)) members.add(id)
            }
            if (moreIndex >= 0) members.add(MenuOrderLogic.MORE_SENTINEL)
            return members
        }
        if (moreIndex < 0) return emptyList()
        val members = ArrayList<String>(flat.size - moreIndex - 1)
        for (i in moreIndex + 1 until flat.size) {
            val id = flat[i]
            if (isVisible(id)) members.add(id)
        }
        return members
    }

    /**
     * 由当前实测矩形反推一行 SpaceEvenly 的**内容盒**（左右边界）。
     * 取相邻格间距的中位数当「两端留白」，向最左格左侧 / 最右格右侧外扩。实测不足两格时返回
     * null（无从反推，宁可不预演也不瞎猜——少动一格绝不会造成重叠，多动错一格才会）。
     */
    private fun rowBox(members: List<String>, rects: Map<String, DragRect>): Pair<Float, Float>? {
        val measured = members.mapNotNull { rects[it] }.sortedBy { it.left }
        if (measured.size < 2) return null
        val gap = medianOf(measured.zipWithNext { a, b -> b.left - a.right }).coerceAtLeast(0f)
        return (measured.first().left - gap) to (measured.last().right + gap)
    }

    /** 一行当前的中心线（取实测矩形上下沿的中点，纵向排布对 SpaceEvenly 无影响）。 */
    private fun rowCenterY(members: List<String>, rects: Map<String, DragRect>): Float? {
        val measured = members.mapNotNull { rects[it] }
        if (measured.isEmpty()) return null
        return (measured.minOf { it.top } + measured.maxOf { it.bottom }) / 2f
    }

    /**
     * 把 [newMembers] 按 SpaceEvenly 铺在内容盒 [box] 内、中心线 [centerY] 上，逐个算平移量。
     *
     * 宽度优先用各自实测；未实测（新出现的格）用本行中位宽兜底。被拖项若本来就属于这一行，
     * 用它的实测宽（精确）；若它是从另一档飞过来的（compact ↔ 非 compact，宽度不同），
     * 用目标行的中位宽更接近落位后的真实值。
     */
    private fun distributeRow(
        curMembers: List<String>,
        newMembers: List<String>,
        box: Pair<Float, Float>,
        centerY: Float,
        draggedId: String,
        rects: Map<String, DragRect>,
        out: MutableMap<String, Pair<Float, Float>>,
    ) {
        if (newMembers.isEmpty()) return
        val measuredNew = newMembers.mapNotNull { rects[it] }
        if (measuredNew.isEmpty()) return
        val fallbackWidth = medianOf(measuredNew.filter { it.width > 0f }.map { it.width })
        val widths = newMembers.map { id ->
            val rect = rects[id]
            when {
                id != draggedId -> rect?.width ?: fallbackWidth
                rect != null && curMembers.contains(id) -> rect.width
                else -> fallbackWidth
            }
        }
        val totalWidth = widths.sum()
        val gap = ((box.second - box.first) - totalWidth).let { if (it > 0f) it / (newMembers.size + 1) else 0f }
        var cursor = box.first + gap
        for (i in newMembers.indices) {
            val id = newMembers[i]
            val width = widths[i]
            val centerX = cursor + width / 2f
            cursor += width + gap
            if (id == draggedId) continue
            val rect = rects[id] ?: continue
            out[id] = (centerX - rect.centerX) to (centerY - rect.centerY)
        }
    }

    /**
     * 抽屉行数变化时每行的中心线：以当前抽屉最下沿为锚、实测行距/行高为步长自底向上推。
     * 真实布局里抽屉紧贴底行、面板贴底，行数增加时整体向上长，故新增行落在最下方。
     */
    private fun drawerFlowRowCenters(
        curRows: List<List<String>>,
        newRowCount: Int,
        rowSpacing: Float,
        rects: Map<String, DragRect>,
    ): List<Float?> {
        val measured = curRows.flatten().mapNotNull { rects[it] }
        if (measured.isEmpty()) return List(newRowCount) { null }
        val rowHeight = medianOf(measured.filter { it.height > 0f }.map { it.height })
        val pitch = if (curRows.size >= 2) {
            val tops = curRows.mapNotNull { row -> row.mapNotNull { rects[it] }.minOfOrNull { it.top } }
            val diffs = tops.zipWithNext { a, b -> b - a }.filter { it > 0f }
            if (diffs.isNotEmpty()) medianOf(diffs) else rowHeight + rowSpacing
        } else {
            rowHeight + rowSpacing
        }
        val bottom = measured.maxOf { it.bottom }
        return (0 until newRowCount).map { index ->
            bottom - (newRowCount - 1 - index) * pitch - rowHeight / 2f
        }
    }

    /** 中位数（偶数个取中间两数均值）；空表返回 0。 */
    private fun medianOf(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
    }

    /** 落点「无候选」的哨兵值，与渲染层 `Int.MIN_VALUE` 约定一致。 */
    const val NO_TARGET = Int.MIN_VALUE

    /**
     * 让位动画**每帧读取的归一进度**。
     *
     * [readRawProgress] 是「读动画进度快照」的那一步，**必须无条件调用**：只有在绘制阶段真正
     * 读了快照状态，该图层才会登记失效依赖，动画每帧推进才会触发重绘。若写成
     * `if (running) progress.value else 0f`，起手那一帧（动画协程还没把 running 置真）根本不读
     * 状态 → 不登记依赖 → 之后整个动画不再触发任何重绘，让位静默消失（跨容器落位后第二次
     * 拖拽就是这样）。`running` 只用来屏蔽插值，绝不能用来决定「要不要读状态」。
     *
     * 之所以把「读」抽成函数参数、而不在这里直接读某个 State：JVM 单测能注入一个带计数器的
     * 假进度源，断言 `running=true` 与 `running=false` 两种情况都恰好调用了一次——把「无条件读」
     * 这条最容易回退的不变量钉住（这正是原缺陷的根因，见 SelectionActionGrid 的 offsets()）。
     *
     * **必须是 inline**：调用点在 `graphicsLayer{}` 的 Draw 热路径上（每格每帧两次），那里的
     * lambda 捕获了各自的 state 对象；非 inline 时每个调用点每帧都要新建一个 Function0，
     * 分配量比省下的装箱还多。inline 后调用点不产生闭包对象。
     */
    inline fun yieldFrameProgress(running: Boolean, readRawProgress: () -> Float): Float {
        // 无条件读：这一行是「每次绘制都登记依赖」的保证，任何分支都不得跳过它。
        val raw = readRawProgress()
        return if (running) raw.coerceIn(0f, 1f) else 0f
    }

    /**
     * 标量插值（位移单轴 / 透明度 / 进度共用）：两端精确，中间线性。
     *
     * 刻意只做一维标量、不返回 `Pair`：让位动画在 `graphicsLayer{}` 的 Draw 热路径上每帧对每格
     * 调用多次，`Pair<Float, Float>` 会把两个 Float 装箱再 new 一个 Pair（每次约 3 个临时对象）；
     * 拆成两个标量则可直接喂给 `Offset` 构造。注意这**不是**全程零分配：结果要放进
     * `HashMap<String, Offset>`，value class 进泛型容器仍会装箱一次（只在进度值变化、
     * 重新填表时发生；同一进度值下调用方直接复用上一帧那张表的实例，不再逐格装箱），
     * 这里省的只是额外的 Float 装箱与 Pair 对象。
     */
    fun yieldLerpScalar(from: Float, to: Float, t: Float): Float = when {
        t <= 0f -> from
        t >= 1f -> to
        else -> from + (to - from) * t
    }

    /**
     * 拖拽落点的滞回（hysteresis）状态机。
     *
     * 为什么需要：落点是每帧按几何实时算出来的纯函数，指针停在两格中线、或底行行带上沿附近
     * 微抖 1~2dp，原始命中就会在相邻值之间来回翻面；一批非被拖格跟着半格幅度反复预移，
     * 用户看到的就是「除被拖项外其他元素在闪」。布局层已经不再逐帧重排，这条是剩下的视觉路径。
     *
     * 规则：落点**要变**时，指针必须离「上次接受变更的位置」超过 [activationDistance] 才生效；
     * 抖动幅度远小于该距离，因此永不翻面。首次有候选时无条件接受（起手要立刻有预演）。
     *
     * 本类不依赖 Android，读写都在手势协程里，可在 JVM 单测里逐帧推进验证。
     */
    class DragHoverHysteresis {
        /** 当前已接受的落点（扁平下标），[NO_TARGET] = 无。 */
        var index: Int = NO_TARGET
            private set

        /** 上次接受变更时的指针坐标；仅当 [index] 有效时才有意义。 */
        var acceptedX: Float = 0f
            private set
        var acceptedY: Float = 0f
            private set

        /** 新一次拖拽会话开始时清空记忆。 */
        fun reset() {
            index = NO_TARGET
            acceptedX = 0f
            acceptedY = 0f
        }

        /**
         * 输入本帧的原始落点，返回**经过滞回过滤后**应当生效的落点。
         *
         * - [raw] == 当前值：不动，直接返回（没有视觉变化，无需任何距离判定）；
         * - 首次出现候选（当前为 [NO_TARGET]）：立即接受，保证起手就有预演；
         * - 其余情况：位移不足 [activationDistance] 则保持原值。
         */
        fun accept(
            raw: Int,
            pointerX: Float,
            pointerY: Float,
            activationDistance: Float,
        ): Int {
            if (raw == index) return index
            if (index == NO_TARGET) {
                index = raw
                acceptedX = pointerX
                acceptedY = pointerY
                return index
            }
            val dx = pointerX - acceptedX
            val dy = pointerY - acceptedY
            val threshold = if (activationDistance > 0f) activationDistance else 0f
            if (dx * dx + dy * dy < threshold * threshold) return index
            index = raw
            acceptedX = pointerX
            acceptedY = pointerY
            return index
        }
    }
}
