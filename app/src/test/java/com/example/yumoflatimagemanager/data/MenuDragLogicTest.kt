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
}
