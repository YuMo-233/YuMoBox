package com.example.yumoflatimagemanager.data

import com.example.yumoflatimagemanager.data.MenuDragLogic.DragRect
import com.example.yumoflatimagemanager.data.MenuDragLogic.IndexedCell
import com.example.yumoflatimagemanager.data.MenuDragLogic.ScrollDirection
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 拖拽落点与自动滚动的纯几何测试（JVM，无 Robolectric）。
 *
 * 这两类计算错了都不会崩，只会「拖到一半顺序莫名跳」或「贴边不滚」，
 * 属于用户能感知、却极难靠肉眼复现的缺陷，所以边界必须逐个钉死。
 */
class MenuDragLogicTest {

    // ── 4 列、每格 100×100、间距 0 的整齐网格，方便手算 ──
    // 下标:  0 1 2 3
    //        4 5 6 7
    private fun grid(cell: Float = 100f): List<IndexedCell> = (0 until 8).map { i ->
        val col = i % 4
        val row = i / 4
        IndexedCell(
            index = i,
            rect = DragRect(
                left = col * cell,
                top = row * cell,
                right = (col + 1) * cell,
                bottom = (row + 1) * cell,
            ),
        )
    }

    private fun at(col: Int, row: Int, cell: Float = 100f) = DragRect(
        left = col * cell,
        top = row * cell,
        right = (col + 1) * cell,
        bottom = (row + 1) * cell,
    )

    // ==================== 落点判定 ====================

    @Test
    fun `拖到某格正上方_选中该格`() {
        val target = MenuDragLogic.resolveDropTarget(
            draggedRect = at(2, 0),
            draggingIndex = 0,
            cells = grid(),
        )
        assertThat(target).isEqualTo(2)
    }

    @Test
    fun `被拖项本身不会被选中`() {
        val target = MenuDragLogic.resolveDropTarget(
            draggedRect = at(0, 0),
            draggingIndex = 0,
            cells = grid(),
        )
        assertThat(target).isNotEqualTo(0)
        assertThat(target).isNotNull()
    }

    @Test
    fun `指针掉进行间空隙_仍吸附本行最近格`() {
        // 拖拽矩形中心 y 落在两行交界（100），不应判到空处
        val dragged = DragRect(left = 120f, top = 60f, right = 220f, bottom = 140f)
        val target = MenuDragLogic.resolveDropTarget(dragged, draggingIndex = 7, cells = grid())
        // 中心 y=100 同时贴第 0 行底與第 1 行顶，取 x 最近的列 1 → 下标 1 或 5，二者皆属「距中心最近」
        assertThat(target).isIn(listOf(1, 5))
    }

    @Test
    fun `同格不同列_按 x 距离取最近`() {
        // 拖拽矩形横跨第 1、2 列中间，中心偏向右（x=150）
        val dragged = DragRect(left = 100f, top = 0f, right = 200f, bottom = 100f)
        val target = MenuDragLogic.resolveDropTarget(dragged, draggingIndex = 3, cells = grid())
        // 第 0 行内：中心 x=150 与列 1(中心150) 距离 0，应选列 1
        assertThat(target).isEqualTo(1)
    }

    @Test
    fun `可见格为空_返回null_不移动`() {
        assertThat(MenuDragLogic.resolveDropTarget(at(0, 0), 0, emptyList())).isNull()
    }

    @Test
    fun `只有被拖项一格_返回null`() {
        val only = listOf(grid().first())
        assertThat(MenuDragLogic.resolveDropTarget(at(0, 0), 0, only)).isNull()
    }

    @Test
    fun `拖到很远的空白处_兜底取欧氏最近`() {
        val dragged = DragRect(left = 1000f, top = 1000f, right = 1100f, bottom = 1100f)
        val target = MenuDragLogic.resolveDropTarget(dragged, draggingIndex = 0, cells = grid())
        assertThat(target).isEqualTo(7) // 右下角离 (1000,1000) 最近
    }

    // ==================== 方向守卫 ====================

    @Test
    fun `向下滚动时只接受更靠后的目标`() {
        assertThat(
            MenuDragLogic.isFartherInDirection(2, 5, ScrollDirection.DOWN),
        ).isTrue()
        assertThat(
            MenuDragLogic.isFartherInDirection(5, 2, ScrollDirection.DOWN),
        ).isFalse()
    }

    @Test
    fun `向上滚动时只接受更靠前的目标`() {
        assertThat(
            MenuDragLogic.isFartherInDirection(5, 2, ScrollDirection.UP),
        ).isTrue()
        assertThat(
            MenuDragLogic.isFartherInDirection(2, 5, ScrollDirection.UP),
        ).isFalse()
    }

    @Test
    fun `不滚动时任何目标都接受`() {
        assertThat(
            MenuDragLogic.isFartherInDirection(5, 2, ScrollDirection.NONE),
        ).isTrue()
    }

    // ==================== 自动滚动速度 ====================

    @Test
    fun `两带之外不滚动`() {
        val m = MenuDragLogic.autoScrollMultiplier(
            pointerY = 500f, viewportTop = 0f, viewportBottom = 1000f, band = 48f,
        )
        assertThat(m).isEqualTo(0f)
        assertThat(MenuDragLogic.directionOf(m)).isEqualTo(ScrollDirection.NONE)
    }

    @Test
    fun `贴顶部边缘_向上满速`() {
        val m = MenuDragLogic.autoScrollMultiplier(
            pointerY = 0f, viewportTop = 0f, viewportBottom = 1000f, band = 48f,
        )
        assertThat(m).isEqualTo(-MenuDragLogic.MAX_SCROLL_SPEED_MULTIPLIER)
        assertThat(MenuDragLogic.directionOf(m)).isEqualTo(ScrollDirection.UP)
    }

    @Test
    fun `贴底部边缘_向下满速`() {
        val m = MenuDragLogic.autoScrollMultiplier(
            pointerY = 1000f, viewportTop = 0f, viewportBottom = 1000f, band = 48f,
        )
        assertThat(m).isEqualTo(MenuDragLogic.MAX_SCROLL_SPEED_MULTIPLIER)
        assertThat(MenuDragLogic.directionOf(m)).isEqualTo(ScrollDirection.DOWN)
    }

    @Test
    fun `触发带边界处速度为0`() {
        val top = MenuDragLogic.autoScrollMultiplier(
            pointerY = 48f, viewportTop = 0f, viewportBottom = 1000f, band = 48f,
        )
        val bottom = MenuDragLogic.autoScrollMultiplier(
            pointerY = 952f, viewportTop = 0f, viewportBottom = 1000f, band = 48f,
        )
        assertThat(top).isEqualTo(0f)
        assertThat(bottom).isEqualTo(0f)
    }

    @Test
    fun `侵入越深速度越大_单调`() {
        var prev = 0f
        // 从带外沿(48)一路挪到顶部边缘(0)
        for (y in intArrayOf(47, 36, 24, 12, 0)) {
            val m = MenuDragLogic.autoScrollMultiplier(
                pointerY = y.toFloat(), viewportTop = 0f, viewportBottom = 1000f, band = 48f,
            )
            assertThat(-m).isAtLeast(prev)
            prev = -m
        }
        assertThat(prev).isEqualTo(MenuDragLogic.MAX_SCROLL_SPEED_MULTIPLIER)
    }

    @Test
    fun `退化输入不滚动`() {
        assertThat(
            MenuDragLogic.autoScrollMultiplier(0f, 0f, 1000f, band = 0f),
        ).isEqualTo(0f)
        assertThat(
            MenuDragLogic.autoScrollMultiplier(0f, 1000f, 0f, band = 48f),
        ).isEqualTo(0f)
    }

    @Test
    fun `切片像素与切片时长成正比`() {
        val full = MenuDragLogic.scrollSlicePixels(multiplier = 10f, sliceDurationMs = 100L)
        val half = MenuDragLogic.scrollSlicePixels(multiplier = 10f, sliceDurationMs = 50L)
        assertThat(half).isEqualTo(full / 2f)
    }

    @Test
    fun `零或负切片时长不产生位移`() {
        assertThat(MenuDragLogic.scrollSlicePixels(5f, 0L)).isEqualTo(0f)
        assertThat(MenuDragLogic.scrollSlicePixels(5f, -10L)).isEqualTo(0f)
    }

    @Test
    fun `切片位移带符号_向上为负`() {
        assertThat(MenuDragLogic.scrollSlicePixels(-10f)).isLessThan(0f)
        assertThat(MenuDragLogic.scrollSlicePixels(10f)).isGreaterThan(0f)
    }

    // ==================== 让位方向 ====================

    @Test
    fun `目标在左_向右让位`() {
        assertThat(MenuDragLogic.yieldShift(fromCenterX = 200f, toCenterX = 100f)).isEqualTo(1)
    }

    @Test
    fun `目标在右_向左让位`() {
        assertThat(MenuDragLogic.yieldShift(fromCenterX = 100f, toCenterX = 200f)).isEqualTo(-1)
    }

    @Test
    fun `几乎重合不让位`() {
        assertThat(MenuDragLogic.yieldShift(fromCenterX = 100f, toCenterX = 100f)).isEqualTo(0)
    }

    // ==================== 行带判定（底行落点） ====================

    private val rowRect = DragRect(left = 0f, top = 500f, right = 400f, bottom = 560f)

    @Test
    fun `行带内_中心线上下各半高都算`() {
        assertThat(MenuDragLogic.isInRowBand(pointerY = 530f, rowRect = rowRect)).isTrue()
        assertThat(MenuDragLogic.isInRowBand(pointerY = 500f, rowRect = rowRect)).isTrue()
        assertThat(MenuDragLogic.isInRowBand(pointerY = 560f, rowRect = rowRect)).isTrue()
    }

    @Test
    fun `行带外_超出行高一像素即不算`() {
        assertThat(MenuDragLogic.isInRowBand(pointerY = 499f, rowRect = rowRect)).isFalse()
        assertThat(MenuDragLogic.isInRowBand(pointerY = 561f, rowRect = rowRect)).isFalse()
    }

    @Test
    fun `行带容差_只补行间空隙`() {
        // 行距一半 = 4px：529..561+4=564 内的外沿仍算底行
        assertThat(MenuDragLogic.isInRowBand(pointerY = 498f, rowRect = rowRect, extraTolerance = 4f))
            .isTrue()
        assertThat(MenuDragLogic.isInRowBand(pointerY = 495f, rowRect = rowRect, extraTolerance = 4f))
            .isFalse()
    }

    // ==================== 落点滞回（必修 M1） ====================

    @Test
    fun `滞回_首次候选无条件接受`() {
        val h = MenuDragLogic.DragHoverHysteresis()
        // 起手要立刻有预演，不能因为「还没动够」而没有落点
        assertThat(h.accept(raw = 3, pointerX = 100f, pointerY = 100f, activationDistance = 40f))
            .isEqualTo(3)
    }

    @Test
    fun `滞回_抖动幅度小于死区时落点不翻面`() {
        val h = MenuDragLogic.DragHoverHysteresis()
        h.accept(raw = 3, pointerX = 100f, pointerY = 100f, activationDistance = 40f)
        // 指针在 ±2px 内来回抖 6 次，原始命中一直在 3 和 4 之间翻面
        val raws = listOf(4, 3, 4, 3, 4, 3)
        val jitters = listOf(2f, -2f, 1f, -1f, 2f, -2f)
        val accepted = raws.zip(jitters).map { (raw, j) ->
            h.accept(raw = raw, pointerX = 100f + j, pointerY = 100f, activationDistance = 40f)
        }
        // 全部保持首次的 3：屏幕上不该有任何东西移动
        assertThat(accepted).containsExactly(3, 3, 3, 3, 3, 3).inOrder()
    }

    @Test
    fun `滞回_真正移动超过死区才接受新落点`() {
        val h = MenuDragLogic.DragHoverHysteresis()
        h.accept(raw = 3, pointerX = 100f, pointerY = 100f, activationDistance = 40f)
        // 移动 41px > 死区 40px → 接受
        assertThat(h.accept(raw = 4, pointerX = 141f, pointerY = 100f, activationDistance = 40f))
            .isEqualTo(4)
        // 之后基准点随之更新，回退 5px 不足以再翻回去
        assertThat(h.accept(raw = 3, pointerX = 136f, pointerY = 100f, activationDistance = 40f))
            .isEqualTo(4)
    }

    @Test
    fun `滞回_同一落点重复上报永远不触发变更`() {
        val h = MenuDragLogic.DragHoverHysteresis()
        h.accept(raw = 2, pointerX = 50f, pointerY = 50f, activationDistance = 40f)
        // 落点没变，即使指针跑了很远（例如换了一种算法得出同一结果）也保持不动
        repeat(5) {
            assertThat(h.accept(raw = 2, pointerX = 500f, pointerY = 500f, activationDistance = 40f))
                .isEqualTo(2)
        }
    }

    @Test
    fun `滞回_无候选后重新出现候选按首次处理`() {
        val h = MenuDragLogic.DragHoverHysteresis()
        h.accept(raw = 1, pointerX = 10f, pointerY = 10f, activationDistance = 40f)
        // 指针离开面板 → 无候选
        assertThat(h.accept(raw = MenuDragLogic.NO_TARGET, pointerX = 900f, pointerY = 900f, activationDistance = 40f))
            .isEqualTo(MenuDragLogic.NO_TARGET)
        // 重新进入：虽然离上次接受点很远，也应立即接受（否则会出现「拖回来半天没反应」）
        assertThat(h.accept(raw = 5, pointerX = 20f, pointerY = 20f, activationDistance = 40f))
            .isEqualTo(5)
    }

    @Test
    fun `滞回_reset后回到未起手状态`() {
        val h = MenuDragLogic.DragHoverHysteresis()
        h.accept(raw = 7, pointerX = 30f, pointerY = 30f, activationDistance = 40f)
        h.reset()
        assertThat(h.index).isEqualTo(MenuDragLogic.NO_TARGET)
        assertThat(h.accept(raw = 1, pointerX = 31f, pointerY = 30f, activationDistance = 40f))
            .isEqualTo(1)
    }

    @Test
    fun `滞回_位移恰好等于死区时接受_差一点则不动`() {
        // 边界语义钉死：判定是**严格小于**才保持（`dx²+dy² < threshold²`），
        // 所以「恰好等于死区」落在**会翻面**的那一侧。把 `<` 改成 `<=` 就会让恰好等于不翻面，
        // 这条断言必须抓住它——否则边界被悄悄改了单测也不响。
        val eq = MenuDragLogic.DragHoverHysteresis()
        eq.accept(raw = 3, pointerX = 100f, pointerY = 100f, activationDistance = 40f)
        assertThat(eq.accept(raw = 4, pointerX = 140f, pointerY = 100f, activationDistance = 40f))
            .isEqualTo(4)

        // 差一点点（39.9px < 40px）必须保持不动
        val below = MenuDragLogic.DragHoverHysteresis()
        below.accept(raw = 3, pointerX = 100f, pointerY = 100f, activationDistance = 40f)
        assertThat(below.accept(raw = 4, pointerX = 139.9f, pointerY = 100f, activationDistance = 40f))
            .isEqualTo(3)

        // 斜向同理：3-4-5 直角三角形，(24,32) 位移模长恰为 40，同样落在「接受」侧
        val diag = MenuDragLogic.DragHoverHysteresis()
        diag.accept(raw = 3, pointerX = 100f, pointerY = 100f, activationDistance = 40f)
        assertThat(diag.accept(raw = 4, pointerX = 124f, pointerY = 132f, activationDistance = 40f))
            .isEqualTo(4)
    }

    @Test
    fun `滞回_落点变更后基准点随之前移`() {
        val h = MenuDragLogic.DragHoverHysteresis()
        h.accept(raw = 3, pointerX = 100f, pointerY = 100f, activationDistance = 40f)
        // 100 → 141：位移 41px 超过死区，接受 4；此时基准点必须前移到 141。
        assertThat(h.accept(raw = 4, pointerX = 141f, pointerY = 100f, activationDistance = 40f))
            .isEqualTo(4)
        // 再回到 raw=3 且 x=145：距**新**基准只有 4px（不足死区）→ 保持 4，不翻回 3。
        // 若接受新落点时忘了前移基准（仍停在 100），距基准 45px > 40px 就会误翻回 3。
        assertThat(h.accept(raw = 3, pointerX = 145f, pointerY = 100f, activationDistance = 40f))
            .isEqualTo(4)
    }

    @Test
    fun `滞回_零死区任何位移立即接受_负死区按零处理`() {
        // 零死区 = 死区判定失效，位移再小也要接受，否则相邻两格永远切不过去。
        val zero = MenuDragLogic.DragHoverHysteresis()
        zero.accept(raw = 1, pointerX = 10f, pointerY = 10f, activationDistance = 0f)
        assertThat(zero.accept(raw = 2, pointerX = 11f, pointerY = 10f, activationDistance = 0f))
            .isEqualTo(2)

        // 负数必须按零处理（`if (activationDistance > 0f) ... else 0f` 那条分支）。
        // 若三元退化成直接用 activationDistance，负值平方后变成正的真死区（100），
        // 1px 的小位移就会被挡住——所以这条用例专门喂负值，否则该分支无人覆盖。
        val negative = MenuDragLogic.DragHoverHysteresis()
        negative.accept(raw = 1, pointerX = 10f, pointerY = 10f, activationDistance = -10f)
        assertThat(negative.accept(raw = 2, pointerX = 11f, pointerY = 10f, activationDistance = -10f))
            .isEqualTo(2)
    }

    // ==================== 让位预演 planYield ====================
    //
    // 核心不变量（用户报的「未拖动按钮会重合」就是它被破坏）：
    //   1. 所有非被拖格的目标矩形**两两不相交**——任意两格都不会叠在一起；
    //   2. 目标位置是**直接解算**的（SpaceEvenly 落位后几何），不依赖「目标坑当前站着谁」，
    //      所以被拖走的空坑能被邻居精确填补，而不是「谁都没占就原地不动」。
    // 下面用两两相交断言 + 若干精确落位断言把这两条钉死。

    private val more = MenuOrderLogic.MORE_SENTINEL

    /** 把 delta(dx,dy) 叠到各格原始矩形上，得到「落位后的目标矩形」。 */
    private fun targetsOf(
        rects: Map<String, DragRect>,
        deltas: Map<String, Pair<Float, Float>>,
    ): Map<String, DragRect> = deltas.mapValues { (id, d) ->
        val r = rects.getValue(id)
        DragRect(r.left + d.first, r.top + d.second, r.right + d.first, r.bottom + d.second)
    }

    /** 断言所有目标矩形两两不相交（相同 y 带内 x 区间不得重叠）。 */
    private fun assertPairwiseDisjoint(targets: Map<String, DragRect>) {
        val entries = targets.entries.toList()
        for (i in entries.indices) {
            for (j in i + 1 until entries.size) {
                val a = entries[i].value
                val b = entries[j].value
                val overlapX = a.left < b.right && b.left < a.right
                val overlapY = a.top < b.bottom && b.top < a.bottom
                assertThat(overlapX && overlapY).isFalse()
            }
        }
    }

    @Test
    fun `底行左移_腾出的空坑由邻居直接填补_目标两两不相交`() {
        // a b c [更多]，把 a 拖到第 3 位 → 落位 b c a [更多]。
        // 旧实现靠「目标坑当前站着谁」平移：a 腾出的第 0 坑瞬间没人占，邻居就原地不动互相叠住。
        val flat = listOf("a", "b", "c", more)
        val rects = mapOf(
            "a" to at(0, 0), "b" to at(1, 0), "c" to at(2, 0), more to at(3, 0),
        )
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "a", hoverIndex = 2, rowSpacing = 0f,
            rects = rects, isVisible = { true },
        )
        val deltas = plan.deltas
        val targets = targetsOf(rects, deltas)
        // b 必须精确落到 a 原来的坑（左边 0），c 落到 b 的坑（左边 100）。
        assertThat(targets.getValue("b").left).isWithin(0.5f).of(0f)
        assertThat(targets.getValue("c").left).isWithin(0.5f).of(100f)
        // 被拖项自身不返回（它跟手）。
        assertThat(deltas.containsKey("a")).isFalse()
        assertPairwiseDisjoint(targets)
    }

    @Test
    fun `抽屉跨项移动_各格占不同槽位且不重叠`() {
        // 抽屉两行：[d e f g] / [h]，把 d 拖到第 3 位 → 落位[e f d g]。h 所在行不动。
        // 单格行在真实布局里是 fillMaxWidth + SpaceEvenly → 唯一一格永远居中（整行宽 0..400、
        // 格宽 100 → 居中左边就是 150）。这里刻意把 h 的**实测**放在左边 20（布局动画中途的
        // 非居中测量），断言它被拉回整行居中位 150：那就必须借「其它行」的实测盒来反推行宽
        // （本行只有 1 格，自身反推不出行宽）——这正是 rowBox 的 `<2 → null` 守卫存在的意义。
        // 若守卫被放宽、拿 h 自己那格当行盒，算出来的是「原地不动」（left 仍是 20）。
        val flat = listOf(more, "d", "e", "f", "g", "h")
        val rects = mapOf(
            more to DragRect(0f, -100f, 100f, 0f), // 底行，与抽屉不同 y 带
            "d" to at(0, 0), "e" to at(1, 0), "f" to at(2, 0), "g" to at(3, 0),
            "h" to DragRect(20f, 100f, 120f, 200f),
        )
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "d", hoverIndex = 3, rowSpacing = 0f,
            rects = rects, isVisible = { true },
        )
        val deltas = plan.deltas
        val targets = targetsOf(rects, deltas)
        assertThat(deltas.containsKey("d")).isFalse()
        // e 顶上 d 原来的坑（左 0），f 顶上 e 的坑（左 100）。
        assertThat(targets.getValue("e").left).isWithin(0.5f).of(0f)
        assertThat(targets.getValue("f").left).isWithin(0.5f).of(100f)
        // 单格行的 h 被拉回整行居中位（150），不会停在中途的 20。
        assertThat(targets.getValue("h").left).isWithin(0.5f).of(150f)
        assertPairwiseDisjoint(targets)
    }

    @Test
    fun `隐藏项不占槽_不产生它的目标`() {
        // 底行可见 a、c、[更多]（b 隐藏），空间按 3 格 SpaceEvenly 铺开。
        // 把 a 拖到第 3 位 → 落位 c a [更多]；b 是隐藏项，绝不能出现在让位结果里。
        val flat = listOf("a", "b", "c", more)
        val rects = mapOf(
            "a" to DragRect(25f, 0f, 125f, 100f),
            "c" to DragRect(150f, 0f, 250f, 100f),
            more to DragRect(275f, 0f, 375f, 100f),
        )
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "a", hoverIndex = 2, rowSpacing = 0f,
            rects = rects, isVisible = { it != "b" },
        )
        val deltas = plan.deltas
        assertThat(deltas.containsKey("b")).isFalse()
        val targets = targetsOf(rects, deltas)
        // c 顶上 a 腾出的坑（左 25）。
        assertThat(targets.getValue("c").left).isWithin(0.5f).of(25f)
        // 「更多」焊死在末尾：整行重排后它必须原地不动（SpaceEvenly 仍把右端留白算给它）。
        // 若逐格累加游标时漏掉留白（gap），末尾的「更多」会被往左挤。
        assertThat(targets.getValue(more).left).isWithin(0.5f).of(275f)
        assertPairwiseDisjoint(targets)
    }

    @Test
    fun `抽屉未变动的行_不产生位移`() {
        // 两行：[d e f g] / [h i]。把 d 拖到第 3 位，第二行完全没动。
        // 纵向不变，但若多行共用「格数最多那行」的实测盒，未变动行也会被算出横向位移（无端挪位）。
        // 第二行故意给一组「非满宽」实测（布局动画中途的测量就是这样），两种盒必然不同 →
        // 再犯共用盒的错就会被这条抓住。
        val flat = listOf(more, "d", "e", "f", "g", "h", "i")
        val rects = mapOf(
            more to DragRect(0f, -100f, 100f, 0f),
            "d" to at(0, 0), "e" to at(1, 0), "f" to at(2, 0), "g" to at(3, 0),
            "h" to DragRect(20f, 100f, 120f, 200f),
            "i" to DragRect(120f, 100f, 220f, 200f),
        )
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "d", hoverIndex = 3, rowSpacing = 0f,
            rects = rects, isVisible = { true },
        )
        val deltas = plan.deltas
        val targets = targetsOf(rects, deltas)
        assertThat(targets.getValue("h").left).isWithin(0.01f).of(20f)
        assertThat(targets.getValue("i").left).isWithin(0.01f).of(120f)
        assertPairwiseDisjoint(targets)
    }

    @Test
    fun `落点等于起点_不产生任何让位`() {
        val flat = listOf("a", "b", "c", more)
        val rects = mapOf(
            "a" to at(0, 0), "b" to at(1, 0), "c" to at(2, 0), more to at(3, 0),
        )
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "a", hoverIndex = 0, rowSpacing = 0f,
            rects = rects, isVisible = { true },
        )
        val deltas = plan.deltas
        assertThat(deltas).isEmpty()
    }

    // ── 下面几个用例补的是「一行装不下」的几何：行数变化、跨区、行盒反推、槽位唯一 ──

    /** 一行「实测」到的样子：按给定宽度依次排开、格间留 [gap]，得到各格矩形。 */
    private fun row(
        ids: List<String>,
        widths: List<Float>,
        left: Float,
        top: Float,
        height: Float = 100f,
        gap: Float = 0f,
    ): Map<String, DragRect> {
        var x = left
        return ids.mapIndexed { i, id ->
            val r = DragRect(x, top, x + widths[i], top + height)
            x += widths[i] + gap
            r.let { id to it }
        }.toMap()
    }

    /** 目标槽位唯一：不存在两个源格被算到同一位置（那正是「按钮叠在一起」）。 */
    private fun assertUniqueSlots(targets: Map<String, DragRect>) {
        val slots = targets.values.map { (it.left * 100f).toInt() to (it.top * 100f).toInt() }
        assertThat(slots).containsNoDuplicates()
    }

    @Test
    fun `拖到底行_目标横序与松手落位顺序一致`() {
        // a(40) b(90) c(60) [更多](50)，实测间距故意不等：30 / 10 / 20 → 行盒按**中位数 20**
        // 外扩得 (-20, 320)。若误取首段间距(30) 行盒会偏成 (-30, 330)，各格目标位置整体漂移。
        val flat = listOf("a", "b", "c", more)
        val rects = mapOf(
            "a" to DragRect(0f, 0f, 40f, 100f),
            "b" to DragRect(70f, 0f, 160f, 100f),
            "c" to DragRect(170f, 0f, 230f, 100f),
            more to DragRect(250f, 0f, 300f, 100f),
        )
        // a 拖到第 3 位 → 落位 b c a [更多]。
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "a", hoverIndex = 2, rowSpacing = 0f,
            rects = rects, isVisible = { true },
        )
        val deltas = plan.deltas
        val targets = targetsOf(rects, deltas).toList().sortedBy { it.second.left }
        // 横序必须是落位后的顺序（被拖项 a 由手指领着，不在表内）。
        assertThat(targets.map { it.first }).containsExactly("b", "c", more).inOrder()
        // 行盒 (-20, 320) 宽 340、总宽 240 → 留白 20：槽位左沿 -20 / 90 / 200 / 310 再加留白
        // = 0 / 110 / 220 / 330。b 从 70 挪到 0、c 从 170 挪到 110；「更多」因 a 正好落在它
        // 左边的槽位而原地不动（250）。
        assertThat(targets.first { it.first == "b" }.second.left).isWithin(0.01f).of(0f)
        assertThat(targets.first { it.first == "c" }.second.left).isWithin(0.01f).of(110f)
        assertThat(targets.first { it.first == more }.second.left).isWithin(0.01f).of(250f)
        assertPairwiseDisjoint(targets.toMap())
        assertUniqueSlots(targets.toMap())
        assertThat(deltas).doesNotContainKey("a")
    }

    @Test
    fun `行盒外扩的留白取实测间距中位数_间距个数为偶数时取中间两数均值`() {
        // 底行 3 项、两段间距 12 与 28 → 留白取中位数 20，行盒 (-20, 180) 宽 200。
        // 若误取首段间距(12)，行盒变 (-12, 172) 宽 184 → 因空格变窄，首格 b 左移到 4(而非 0)、
        // 末格「更多」左移到 116(而非 120)。这三处差异就是「宽度算错 → 落位整体漂移」。
        val flat = listOf("a", "b", more)
        val rects = mapOf(
            "a" to DragRect(0f, 0f, 40f, 100f),
            "b" to DragRect(52f, 0f, 92f, 100f),
            more to DragRect(120f, 0f, 160f, 100f),
        )
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "a", hoverIndex = 1, rowSpacing = 0f,
            rects = rects, isVisible = { true },
        )
        val deltas = plan.deltas
        val targets = targetsOf(rects, deltas)
        // 落位 b a [更多]：等宽 40、留白 20 → 槽位左沿 0 / 60 / 120。a 被手指领走不计，
        // 故 b 精确到 0、「更多」维持原位 120。
        assertThat(targets.getValue("b").left).isWithin(0.01f).of(0f)
        assertThat(targets.getValue(more).left).isWithin(0.01f).of(120f)
        assertPairwiseDisjoint(targets)
    }

    @Test
    fun `从抽屉拖回底行_抽屉抽走中间格后左右两格向中间收拢`() {
        // 抽屉 [d e f] 一行、底行 [b c 更多]，把中间的 e 拖进底行 → 抽屉只剩 [d f]，
        // 等比均分后 d 右移、f 左移相向收拢（而不是原地不动、让中间空一格）。
        val flat = listOf("b", "c", more, "d", "e", "f")
        val rects = row(listOf("b", "c", more), listOf(50f, 70f, 60f), left = 0f, top = 120f, height = 60f) +
            row(listOf("d", "e", "f"), listOf(60f, 60f, 60f), left = 0f, top = 0f)
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "e", hoverIndex = 1, rowSpacing = 0f,
            rects = rects, isVisible = { true },
        )
        val deltas = plan.deltas
        val targets = targetsOf(rects, deltas)
        assertThat(deltas).doesNotContainKey("e")
        // 抽屉行行数不变、纵中心不变 → dy 恒 0；横向 d(+20)、f(-20) 相向收拢。
        assertThat(deltas.getValue("d").first).isGreaterThan(0f)
        assertThat(deltas.getValue("f").first).isLessThan(0f)
        assertThat(deltas.getValue("d").second).isWithin(0.01f).of(0f)
        assertThat(deltas.getValue("f").second).isWithin(0.01f).of(0f)
        assertPairwiseDisjoint(targets)
        assertUniqueSlots(targets)
    }

    @Test
    fun `拖动让抽屉多出一行_新行落在最下方且原行整体上移`() {
        // 抽屉 4 项(一行) + 底行 2 项；把底行的 b 拖进抽屉末尾 → 抽屉变 5 项(两行)。
        // 行数变化时行中心必须重算：面板贴底、抽屉向上长，所以新行占最下面，原行整体上移，
        // 否则新旧两行会叠在同一水平带上。
        val flat = listOf("b", "c", more, "d", "e", "f", "g")
        val rects = row(listOf("d", "e", "f", "g"), listOf(60f, 80f, 70f, 90f), left = 0f, top = 0f) +
            row(listOf("b", "c", more), listOf(50f, 70f, 60f), left = 0f, top = 120f, height = 60f)
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "b", hoverIndex = 6, rowSpacing = 8f,
            rects = rects, isVisible = { true },
        )
        val deltas = plan.deltas
        val targets = targetsOf(rects, deltas)
        assertThat(deltas).doesNotContainKey("b")
        // 步长 = 实测行高 100 + 行距 8 = 108；原行 4 格整体上移 108（同量平移 → 仍互不相交）。
        for (id in listOf("d", "e", "f", "g")) {
            assertThat(deltas.getValue(id).second).isWithin(0.01f).of(-108f)
        }
        assertPairwiseDisjoint(targets)
        assertUniqueSlots(targets)
    }

    @Test
    fun `全无实测矩形时_宁可不让位也不瞎猜`() {
        // 布局动画中途可能一格都还没测到。此时行盒无从反推 → 返回空表（少动一格绝不会重叠，
        // 多动错一格才会），不能按 0 宽硬铺。
        val flat = listOf("a", "b", more, "d")
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "a", hoverIndex = 1, rowSpacing = 0f,
            rects = emptyMap(), isVisible = { true },
        )
        val deltas = plan.deltas
        assertThat(deltas).isEmpty()
    }

    // ── 动画中途帧：用户看到的是**过程**，不只是两端 ──
    //
    // YieldTransition 让整批格共用一个进度 t，逐帧位置 = 起点 + t·(目标−起点)。
    // 代码注释主张「两端各自不相交 ⇒ 任意帧不相交」——但**凸组合并不自动保持不相交**
    // （两格互换位置时，t=0.5 会精确重合）。这条主张必须被实测钉住，否则拖拽途中照样叠。
    // 下面把真实计算复刻成逐帧采样，穷举「外层↔抽屉跨区」「宽度不等」「行数增减」三类场景。

    /**
     * 逐帧断言：所有**非被拖格**在 t ∈ (0,1) 的任意采样点上都两两不相交。
     * 这是用户真正看到的过程，比只验两端更严格。
     */
    private fun assertDisjointThroughoutAnimation(
        rects: Map<String, DragRect>,
        deltas: Map<String, Pair<Float, Float>>,
    ) {
        val ids = deltas.keys.toList()
        for (step in 1..19) {
            val t = step / 20f
            val at = ids.associateWith { id ->
                val r = rects.getValue(id)
                val d = deltas.getValue(id)
                DragRect(
                    r.left + d.first * t, r.top + d.second * t,
                    r.right + d.first * t, r.bottom + d.second * t,
                )
            }
            for (i in ids.indices) {
                for (j in i + 1 until ids.size) {
                    val a = at.getValue(ids[i])
                    val b = at.getValue(ids[j])
                    val overlapX = a.left < b.right && b.left < a.right
                    val overlapY = a.top < b.bottom && b.top < a.bottom
                    assertThat(overlapX && overlapY).isFalse()
                }
            }
        }
    }


    @Test
    fun `轨迹重叠判定_直线互换必然相交_同向平移必然不交`() {
        // 直接对内部判据做单元级钉死：它是"任意帧不叠"的唯一保证。
        val a = DragRect(0f, 0f, 100f, 60f)
        val b = DragRect(200f, 0f, 300f, 60f)
        // 互换：a 右移 200、b 左移 200 → t=0.5 完全重合。
        assertThat(MenuDragLogic.trajectoriesOverlap(a, 200f to 0f, b, -200f to 0f)).isTrue()
        // 同向等速平移：相对位置恒定，永不改变相交性（当前不交 → 永不交）。
        assertThat(MenuDragLogic.trajectoriesOverlap(a, 50f to 0f, b, 50f to 0f)).isFalse()
        // 纵向错开：a 向下跨行、b 不动 → 交叠区间存在。
        val c = DragRect(0f, 120f, 100f, 180f)
        assertThat(MenuDragLogic.trajectoriesOverlap(a, 0f to 120f, c, 0f to 0f)).isTrue()
        // 贴着擦过（间距恰为 0 边界）：开区间下不算相交。
        val d = DragRect(100f, 0f, 200f, 60f)
        assertThat(MenuDragLogic.trajectoriesOverlap(a, 0f to 0f, d, 0f to 0f)).isFalse()
        // 终点贴边（最真实的一种）：b 从右边滑到 a 右侧紧邻的槽位，纵坐标完全相同。
        // 运动过程中 x 两轴一直分开，只在 t=1 **恰好**贴住（left == a.right）。
        // 若判据把「端点贴住」算相交，紧邻让位就会被误判成相撞 → 整格白白不动。
        val graze = DragRect(200f, 0f, 300f, 60f)
        assertThat(MenuDragLogic.trajectoriesOverlap(a, 0f to 0f, graze, -100f to 0f)).isFalse()
    }

    @Test
    fun `兜底消解_两格互撞时摘位移更大的一方`() {
        // 兜底路径只处理"两个都在动且真的相交"。这里造一个直接对撞：A 右移 200、B 左移 200。
        // 位移相同，按实现取 A（mi >= mj）。要点是**不能两格都摘光**——那会让整行失去动画。
        val rects = mapOf(
            "A" to DragRect(0f, 0f, 100f, 60f),
            "B" to DragRect(200f, 0f, 300f, 60f),
        )
        val deltas = mutableMapOf<String, Pair<Float, Float>>(
            "A" to (200f to 0f),
            "B" to (-200f to 0f),
        )
        val removed = LinkedHashSet<String>()
        val out = MenuDragLogic.resolveResidualOverlaps(rects, deltas, removed)
        assertThat(out.keys).hasSize(1)
        // 被摘的一方必须记进 removed：渲染层靠它淡出（否则"停在原地不淡 + 邻居压过来"）。
        assertThat(removed).hasSize(1)
        assertThat((out.keys + removed).toSet()).isEqualTo(setOf("A", "B"))
    }

    @Test
    fun `位移表为空时谁都不淡_避免无故变暗`() {
        // 挑刺 M1 后果 A：实测几何不足时位移表为空，但「谁换行」是纯顺序计算、照样非空。
        // 此时绝不能按跨行集合淡出——那会让一格无故变暗而周围一格没动。
        val flat = listOf("a", more, "d", "e", "f", "g", "h")
        // 故意不给任何实测矩形：rowBox 反推不出（<2 格）→ 位移表必空。
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "h", hoverIndex = 2, rowSpacing = 20f,
            rects = emptyMap(), isVisible = { true },
        )
        // 前提校验：这个场景确实有格换行（否则用例测不到那条守卫）。
        assertThat(MenuDragLogic.crossBandIds(flat, "h", 2, isVisible = { true })).isNotEmpty()
        assertThat(plan.deltas).isEmpty()
        assertThat(plan.faded).isEmpty()
    }

    @Test
    fun `兜底摘多格时_每一个都记进 removed`() {
        // 挑刺 M2 的数据通道：render 层靠 removed 决定"谁淡出"，漏记一个就等于那一格
        // 停在原地不淡、被邻居压住。这里造三格相互对撞，逼兜底摘掉不止一个。
        val rects = mapOf(
            "A" to DragRect(0f, 0f, 100f, 60f),
            "B" to DragRect(200f, 0f, 300f, 60f),
            "C" to DragRect(400f, 0f, 500f, 60f),
        )
        val deltas = mutableMapOf<String, Pair<Float, Float>>(
            "A" to (400f to 0f),
            "B" to (0f to 0f),
            "C" to (-400f to 0f),
        )
        val removed = LinkedHashSet<String>()
        val out = MenuDragLogic.resolveResidualOverlaps(rects, deltas, removed)
        // 不变量：位移表 + removed 恰好是原来那三格（不丢格、不凭空造格）。
        assertThat((out.keys + removed).toSet()).isEqualTo(setOf("A", "B", "C"))
        assertThat(out.keys.intersect(removed)).isEmpty()
        // 这个场景 A↔C 相交、A↔B 与 B↔C 也都穿过静止的 B，所以必须摘掉 A、C 两格，
        // 只剩 B。若退回"摘一个就早退"，剩下的一方仍与被打回原位的一方相撞 → 这里会红。
        assertThat(removed.toSet()).isEqualTo(setOf("A", "C"))
        assertThat(out.keys).containsExactly("B")
        // 复检：幸存轨迹之间必须真的全程不相交（防止"摘了但还剩一对叠着"）。
        val ids = out.keys.toList()
        for (i in ids.indices) {
            for (j in i + 1 until ids.size) {
                val a = ids[i]
                val b = ids[j]
                assertThat(
                    MenuDragLogic.trajectoriesOverlap(
                        rects.getValue(a), out.getValue(a), rects.getValue(b), out.getValue(b),
                    ),
                ).isFalse()
            }
        }
    }

    @Test
    fun `跨行格被排除预演_但仍能被 crossBandIds 精确识别`() {
        // 跨行格既不能做位移预演（会与目标行的格中途相撞），也不能只是"停着不动"
        // （同行格会滑进它腾出的坑、末尾叠在它身上）。契约：
        //  - planYield 不包含它（不预演）；
        //  - crossBandIds 精确列出它，渲染层据此淡出。
        val flat = listOf("a", "b", "c", "d", more, "e", "f", "g", "h")
        val rects = row(listOf("a", "b", "c", "d", more), List(5) { 100f }, left = 0f, top = 0f) +
            row(listOf("e", "f", "g", "h"), List(4) { 100f }, left = 0f, top = 120f)
        // drag e（抽屉首项）→ 底行最前：d 被 clampSentinel 挤出底行、进抽屉。
        val crossing = MenuDragLogic.crossBandIds(flat, "e", 0, isVisible = { true })
        assertThat(crossing).containsExactly("d")

        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "e", hoverIndex = 0, rowSpacing = 20f,
            rects = rects, isVisible = { true },
        )
        val deltas = plan.deltas
        assertThat(deltas.keys).containsNoneIn(crossing)
        // 关键契约（挑刺 M1/M2）：被摘出预演的格**必须**出现在 faded 里，否则它停在原地不淡、
        // 邻居滑过来正好压在它身上 = 用户报的"重叠"。位移与淡出必须是同一次解算的产物。
        assertThat(plan.faded).containsExactly("d")
    }

    @Test
    fun `同区内换位不会误判为跨行`() {
        // 底行内 a→c：底行成员不变，没有任何格跨行 → crossBandIds 必须为空，
        // 否则会把本来完好的同行让位动画白白淡出掉。
        val flat = listOf("a", "b", "c", more, "e")
        assertThat(MenuDragLogic.crossBandIds(flat, "a", 2, isVisible = { true })).isEmpty()
        // 抽屉内换行（第 1 行 ↔ 第 2 行）算跨行。
        val flat2 = listOf("a", more, "d", "e", "f", "g", "h")
        assertThat(MenuDragLogic.crossBandIds(flat2, "h", 2, isVisible = { true })).isNotEmpty()
    }

    @Test
    fun `抽屉内换位_只列出真正换行的那一格`() {
        // 抽屉 5 项（4 列）：d e f g | h。把末位的 h 拖到抽屉最前 → h d e f | g，
        // 只有原本独占第二行的 g 被挤下行（第 1 行 → 第 2 行）算跨行；d/e/f/h 仍在第 1 行。
        // 这条钉死两件事：①行带必须按 DRAWER_COLUMNS 分组而不是每项一群（否则全体误判跨行、
        // 整抽屉都被淡出）；②行带也不能全塌成一行（否则换行识别不出来、该淡出的格硬做纵向位移）。
        val flat = listOf("a", more, "d", "e", "f", "g", "h")
        val crossing = MenuDragLogic.crossBandIds(flat, "h", 2, isVisible = { true })
        assertThat(crossing).containsExactly("g")
    }

    @Test
    fun `拖「更多」哨兵本身不产生跨行集合`() {
        // 「更多」不是真实条目，它移动会破坏分区结构（bandOf 以它为分界）。
        // 它本身不可拖，任何情况下都不得进入淡出集合。
        val flat = listOf("a", "b", more, "e", "f")
        assertThat(MenuDragLogic.crossBandIds(flat, more, 0, isVisible = { true })).isEmpty()
    }

    @Test
    fun `跨行挤出的场景_横移格必须保留_不能被连锁摘空`() {
        // 挑刺抓到的真 bug（"连锁误摘"）：旧实现在摘掉跨行的 d 之后，把 d 当静止障碍，
        // 于是连续摘掉撞上它的 c、b、a，最终 a/b/c 的横移全被吞 = 该场景零避让动画。
        // 正确行为：只摘真正跨行的 d，同行的 a/b/c 必须全部保留并横向移动。
        val flat = listOf("a", "b", "c", "d", more, "e", "f", "g", "h")
        val rects = row(listOf("a", "b", "c", "d", more), List(5) { 100f }, left = 0f, top = 0f) +
            row(listOf("e", "f", "g", "h"), List(4) { 100f }, left = 0f, top = 120f)
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "e", hoverIndex = 0, rowSpacing = 20f,
            rects = rects, isVisible = { true },
        )
        val deltas = plan.deltas
        // 跨行的 d 不预演；底行的 a/b/c 必须逐个有非零横移。
        assertThat(deltas).doesNotContainKey("d")
        for (id in listOf("a", "b", "c")) {
            assertThat(deltas).containsKey(id)
            assertThat(kotlin.math.abs(deltas.getValue(id).first)).isGreaterThan(0.5f)
        }
        assertPairwiseDisjoint(targetsOf(rects, deltas))
        assertDisjointThroughoutAnimation(rects, deltas)
    }

    @Test
    fun `同区内跨区但不跨行时_仍然预演且全程不叠`() {
        // 对照组：底行内互换不产生纵向位移，绝不能被上面的「跨行放弃」误伤。
        val flat = listOf("a", "b", "c", more, "e")
        val rects = row(listOf("a", "b", "c", more), List(4) { 100f }, left = 0f, top = 0f) +
            row(listOf("e"), listOf(100f), left = 0f, top = 120f)
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "a", hoverIndex = 2, rowSpacing = 20f,
            rects = rects, isVisible = { true },
        )
        val deltas = plan.deltas
        assertThat(deltas).isNotEmpty()
        assertPairwiseDisjoint(targetsOf(rects, deltas))
        assertDisjointThroughoutAnimation(rects, deltas)
    }

    @Test
    fun `动画中途_宽度不等的抽屉行也不重叠`() {
        // 各格宽度差异大（real 布局里按钮文案长短不同），SpaceEvenly 重排后每格位移量不同；
        // 中心互换的旧实现会首尾相交，这里逐帧钉死。
        val flat = listOf("a", more, "w", "x", "y", "z")
        val rects = row(listOf("a"), listOf(80f), left = 0f, top = 0f) +
            row(listOf("w", "x", "y", "z"), listOf(40f, 120f, 60f, 100f), left = 0f, top = 120f, gap = 10f)
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "w", hoverIndex = 3, rowSpacing = 20f,
            rects = rects, isVisible = { true },
        )
        val deltas = plan.deltas
        // 防空转：空表会让下面几条几何断言退化成恒真。
        assertThat(deltas).isNotEmpty()
        assertPairwiseDisjoint(targetsOf(rects, deltas))
        assertDisjointThroughoutAnimation(rects, deltas)
        assertUniqueSlots(targetsOf(rects, deltas))
    }

    @Test
    fun `动画中途_抽屉行数变化也不重叠`() {
        // 从抽屉抽出最后一项放回底行 → 抽屉少一行。行中心整体下移、跨行的格还要横移。
        val flat = listOf("a", more, "d", "e", "f", "g", "h")
        val rects = row(listOf("a"), listOf(100f), left = 0f, top = 0f) +
            row(listOf("d", "e", "f", "g"), List(4) { 100f }, left = 0f, top = 120f) +
            row(listOf("h"), listOf(100f), left = 0f, top = 240f)
        val plan = MenuDragLogic.planYield(
            flat = flat, draggedId = "h", hoverIndex = 0, rowSpacing = 20f,
            rects = rects, isVisible = { true },
        )
        val deltas = plan.deltas
        // 防空转：若这里返回空表，下面两个"两两不相交"断言会遍历空集合而恒真，
        // 用例变成永远绿的空壳（挑刺指出的假绿形态）。
        assertThat(deltas).isNotEmpty()
        assertPairwiseDisjoint(targetsOf(rects, deltas))
        assertDisjointThroughoutAnimation(rects, deltas)
    }

    // ---- 让位动画的归一/插值（跨容器落位后"让位静默消失"的回归钉）----

    /**
     * 最关键的回归钉：`yieldFrameProgress` **无论 running 真假都必须读一次进度源**。
     *
     * 这正是原缺陷的根因——旧实现 `if (running) progress.value else 0f` 在 running=false 时
     * 根本没读快照状态，绘制阶段就没登记失效依赖，动画每帧推进都不重绘，让位静默消失。
     * 用一个带计数器的假进度源，断言两个分支的读取次数都是 1；若有人把「读」挪进 if 分支，
     * running=false 那条会读到 0 次，直接红。
     */
    @Test
    fun `每帧进度_无论running真假都必须读一次进度源`() {
        var reads = 0
        val read: () -> Float = { reads++; 0.5f }

        reads = 0
        MenuDragLogic.yieldFrameProgress(running = true, readRawProgress = read)
        assertThat(reads).isEqualTo(1)

        reads = 0
        MenuDragLogic.yieldFrameProgress(running = false, readRawProgress = read)
        assertThat(reads).isEqualTo(1)
    }

    @Test
    fun `running时归一进度_夹到0到1`() {
        assertThat(MenuDragLogic.yieldFrameProgress(running = true) { 0.5f }).isEqualTo(0.5f)
        // 越界必须夹住：动画帧偶尔给出略超 1 的插值（缓动反解），不夹会插到终点外。
        assertThat(MenuDragLogic.yieldFrameProgress(running = true) { 1.7f }).isEqualTo(1f)
        assertThat(MenuDragLogic.yieldFrameProgress(running = true) { -0.3f }).isEqualTo(0f)
    }

    @Test
    fun `running为假时归一进度恒为0_停在起点`() {
        // 换批到新批启动之间的空档：progress 还是上一批旧值，必须屏蔽成 0（= 本批起点）。
        // 这是"不跳一格"的关键；若直接返回 rawProgress，会把旧进度当新批进度用，整行先跳一下。
        assertThat(MenuDragLogic.yieldFrameProgress(running = false) { 0.9f }).isEqualTo(0f)
        assertThat(MenuDragLogic.yieldFrameProgress(running = false) { 0f }).isEqualTo(0f)
    }

    @Test
    fun `标量插值_两端精确_中间线性`() {
        assertThat(MenuDragLogic.yieldLerpScalar(0.05f, 1f, 0f)).isEqualTo(0.05f)
        assertThat(MenuDragLogic.yieldLerpScalar(0.05f, 1f, 1f)).isEqualTo(1f)
        assertThat(MenuDragLogic.yieldLerpScalar(0f, 1f, 0.5f)).isEqualTo(0.5f)
        assertThat(MenuDragLogic.yieldLerpScalar(0f, 4f, 0.25f)).isEqualTo(1f)
        // 越界一律贴端，避免浮点残差把格子停在终点外零点几像素。
        assertThat(MenuDragLogic.yieldLerpScalar(-263f, 0f, -5f)).isEqualTo(-263f)
        assertThat(MenuDragLogic.yieldLerpScalar(-263f, 0f, 5f)).isEqualTo(0f)
        assertThat(MenuDragLogic.yieldLerpScalar(1f, 0.05f, -1f)).isEqualTo(1f)
        assertThat(MenuDragLogic.yieldLerpScalar(1f, 0.05f, 9f)).isEqualTo(0.05f)
    }
}
