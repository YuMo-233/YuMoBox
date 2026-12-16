package com.example.yumoflatimagemanager.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 系统手势排除区「按侧登记」判据（exclusionSidesFor）的单测。
 *
 * 背景：排除区的登记门槛必须与边缘翻页的接管门槛完全一致——
 * 若登记了排除区但该侧不接管（图两侧都还能平移、或首/末图翻过去没页），
 * 那段手势既不翻页、系统返回又被屏蔽，形成死区（R2-6/R2-7）。
 * 这里逐条钉死：登记 ⇔ 该侧真正可翻页。
 */
class EdgeSwipeExclusionTest {

    private val w = 1000

    private fun sides(
        scale: Float,
        contentLeft: Float,
        contentRight: Float,
        currentItem: Int,
        itemCount: Int,
        viewWidth: Int = w
    ): Set<EdgeSide> = exclusionSidesFor(
        scale = scale,
        contentLeft = contentLeft,
        contentRight = contentRight,
        viewWidth = viewWidth,
        currentItem = currentItem,
        itemCount = itemCount
    )

    // ---- 整体不登记（emptySet）----

    @Test
    fun `未放大时两侧都不登记`() {
        assertEquals(
            emptySet<EdgeSide>(),
            sides(scale = 1.0f, contentLeft = 0f, contentRight = w.toFloat(), currentItem = 1, itemCount = 3)
        )
    }

    @Test
    fun `恰好等于放大门槛也视为未放大`() {
        // MIN_TRACK_SCALE=1.01f，判据是 scale <= 门槛 → 不登记
        assertEquals(
            emptySet<EdgeSide>(),
            sides(scale = EdgeSwipeFrameLayout.MIN_TRACK_SCALE, contentLeft = 0f, contentRight = w.toFloat(), currentItem = 1, itemCount = 3)
        )
    }

    @Test
    fun `单图两侧都不登记`() {
        assertEquals(
            emptySet<EdgeSide>(),
            sides(scale = 3f, contentLeft = 0f, contentRight = w.toFloat(), currentItem = 0, itemCount = 1)
        )
    }

    @Test
    fun `视口宽度无效时不登记`() {
        assertEquals(
            emptySet<EdgeSide>(),
            sides(scale = 2f, contentLeft = 0f, contentRight = 1000f, currentItem = 1, itemCount = 3, viewWidth = 0)
        )
        assertEquals(
            emptySet<EdgeSide>(),
            sides(scale = 2f, contentLeft = 0f, contentRight = 1000f, currentItem = 1, itemCount = 3, viewWidth = -5)
        )
    }

    // ---- 死区回归（本轮必修的核心场景）----

    @Test
    fun `中间图两侧都还能平移时两侧都不登记`() {
        // 死区回归用例：contentLeft<0 且 contentRight>viewWidth → 两向都接管不了，
        // 若登记排除区，边缘横滑既不翻页也返回不了。必须两侧都不登记。
        assertEquals(
            emptySet<EdgeSide>(),
            sides(scale = 5f, contentLeft = -150f, contentRight = 1150f, currentItem = 1, itemCount = 3)
        )
    }

    // ---- 首图：左侧永远没有上一页，左侧永不登记 ----

    @Test
    fun `首图左顶边只登记右侧`() {
        // 首图左贴边但左无上一页→LEFT 不登记；右贴边且还有下一页→只登记 RIGHT
        assertEquals(
            setOf(EdgeSide.RIGHT),
            sides(scale = 2f, contentLeft = 0f, contentRight = w.toFloat(), currentItem = 0, itemCount = 3)
        )
    }

    @Test
    fun `首图两向都顶边也只登记右侧`() {
        assertEquals(
            setOf(EdgeSide.RIGHT),
            sides(scale = 2f, contentLeft = 0f, contentRight = w.toFloat(), currentItem = 0, itemCount = 3)
        )
    }

    // ---- 末图：右侧永远没有下一页，右侧永不登记 ----

    @Test
    fun `末图右顶边只登记左侧`() {
        // 末图右贴边但右无下一页→RIGHT 不登记；左贴边且还有上一页→只登记 LEFT
        assertEquals(
            setOf(EdgeSide.LEFT),
            sides(scale = 2f, contentLeft = 0f, contentRight = w.toFloat(), currentItem = 2, itemCount = 3)
        )
    }

    @Test
    fun `末图两向都顶边也只登记左侧`() {
        assertEquals(
            setOf(EdgeSide.LEFT),
            sides(scale = 2f, contentLeft = 0f, contentRight = w.toFloat(), currentItem = 2, itemCount = 3)
        )
    }

    // ---- 中间图：顶边哪侧登记哪侧 ----

    @Test
    fun `中间图两向都顶边两侧都登记`() {
        assertEquals(
            setOf(EdgeSide.LEFT, EdgeSide.RIGHT),
            sides(scale = 2f, contentLeft = 0f, contentRight = w.toFloat(), currentItem = 1, itemCount = 3)
        )
    }

    @Test
    fun `中间图只有左顶边只登记左侧`() {
        assertEquals(
            setOf(EdgeSide.LEFT),
            sides(scale = 2f, contentLeft = 0f, contentRight = 1300f, currentItem = 1, itemCount = 3)
        )
    }

    @Test
    fun `中间图只有右顶边只登记右侧`() {
        assertEquals(
            setOf(EdgeSide.RIGHT),
            sides(scale = 2f, contentLeft = -1300f, contentRight = w.toFloat(), currentItem = 1, itemCount = 3)
        )
    }

    // ---- 边缘容差（edgeEps=1f，与接管判据 resolveEdgeTarget 同一余量）----

    @Test
    fun `左边缘容差1px内视为顶边`() {
        // -1f 恰好在容差内 → 登记；-1.5f 超出 → 不登记
        assertEquals(
            setOf(EdgeSide.LEFT, EdgeSide.RIGHT),
            sides(scale = 2f, contentLeft = -1f, contentRight = w.toFloat(), currentItem = 1, itemCount = 3)
        )
        assertEquals(
            setOf(EdgeSide.RIGHT),
            sides(scale = 2f, contentLeft = -1.5f, contentRight = w.toFloat(), currentItem = 1, itemCount = 3)
        )
    }

    @Test
    fun `右边缘容差1px内视为顶边`() {
        assertEquals(
            setOf(EdgeSide.LEFT, EdgeSide.RIGHT),
            sides(scale = 2f, contentLeft = 0f, contentRight = w + 1f, currentItem = 1, itemCount = 3)
        )
        assertEquals(
            setOf(EdgeSide.LEFT),
            sides(scale = 2f, contentLeft = 0f, contentRight = w + 1.5f, currentItem = 1, itemCount = 3)
        )
    }
}
