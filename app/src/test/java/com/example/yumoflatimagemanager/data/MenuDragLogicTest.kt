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

    // ==================== 让位预演 yieldTranslations ====================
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
        val deltas = MenuDragLogic.yieldTranslations(
            flat = flat, draggedId = "a", hoverIndex = 2, rowSpacing = 0f,
            rects = rects, isVisible = { true },
        )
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
        val deltas = MenuDragLogic.yieldTranslations(
            flat = flat, draggedId = "d", hoverIndex = 3, rowSpacing = 0f,
            rects = rects, isVisible = { true },
        )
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
        val deltas = MenuDragLogic.yieldTranslations(
            flat = flat, draggedId = "a", hoverIndex = 2, rowSpacing = 0f,
            rects = rects, isVisible = { it != "b" },
        )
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
        val deltas = MenuDragLogic.yieldTranslations(
            flat = flat, draggedId = "d", hoverIndex = 3, rowSpacing = 0f,
            rects = rects, isVisible = { true },
        )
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
        val deltas = MenuDragLogic.yieldTranslations(
            flat = flat, draggedId = "a", hoverIndex = 0, rowSpacing = 0f,
            rects = rects, isVisible = { true },
        )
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
        val deltas = MenuDragLogic.yieldTranslations(
            flat = flat, draggedId = "a", hoverIndex = 2, rowSpacing = 0f,
            rects = rects, isVisible = { true },
        )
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
        val deltas = MenuDragLogic.yieldTranslations(
            flat = flat, draggedId = "a", hoverIndex = 1, rowSpacing = 0f,
            rects = rects, isVisible = { true },
        )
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
        val deltas = MenuDragLogic.yieldTranslations(
            flat = flat, draggedId = "e", hoverIndex = 1, rowSpacing = 0f,
            rects = rects, isVisible = { true },
        )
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
        val deltas = MenuDragLogic.yieldTranslations(
            flat = flat, draggedId = "b", hoverIndex = 6, rowSpacing = 8f,
            rects = rects, isVisible = { true },
        )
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
        val deltas = MenuDragLogic.yieldTranslations(
            flat = flat, draggedId = "a", hoverIndex = 1, rowSpacing = 0f,
            rects = emptyMap(), isVisible = { true },
        )
        assertThat(deltas).isEmpty()
    }
}
