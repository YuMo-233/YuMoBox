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
}
