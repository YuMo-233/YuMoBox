package com.example.yumoflatimagemanager.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    // ---- 收尾翻页判据 decideReleaseCommit（方案A：速度优先、位移兜底）----

    @Test
    fun `快速横滑强制翻页`() {
        // v = |300px| / 0.1s = 3000px/s，远超 minFling*1.5 → 翻
        assertEquals(
            ReleaseCommit.FORCE_COMMIT,
            decideReleaseCommit(
                totalDx = 300f, elapsedMs = 100, fakeDragging = true, stolenDx = 10f,
                viewWidth = 1080, minFlingVelocityPxPerSec = 100f,
                commitFraction = EdgeSwipeFrameLayout.COMMIT_FRACTION,
                flingFactor = EdgeSwipeFrameLayout.COMMIT_FLING_FACTOR
            )
        )
    }

    @Test
    fun `慢速小幅横滑维持吸附`() {
        // v = 149px/s < 阈值 150，且 stolenDx 小、fakeDrag 期位移不参与 → 吸附
        assertEquals(
            ReleaseCommit.SNAP,
            decideReleaseCommit(
                totalDx = 149f, elapsedMs = 1000, fakeDragging = true, stolenDx = 10f,
                viewWidth = 1080, minFlingVelocityPxPerSec = 100f,
                commitFraction = EdgeSwipeFrameLayout.COMMIT_FRACTION,
                flingFactor = EdgeSwipeFrameLayout.COMMIT_FLING_FACTOR
            )
        )
    }

    @Test
    fun `速度恰好等于阈值即翻页`() {
        // v = 150px/s == minFling*1.5 → >= 成立 → 翻（边界）
        assertEquals(
            ReleaseCommit.FORCE_COMMIT,
            decideReleaseCommit(
                totalDx = 150f, elapsedMs = 1000, fakeDragging = true, stolenDx = 10f,
                viewWidth = 1080, minFlingVelocityPxPerSec = 100f,
                commitFraction = EdgeSwipeFrameLayout.COMMIT_FRACTION,
                flingFactor = EdgeSwipeFrameLayout.COMMIT_FLING_FACTOR
            )
        )
    }

    @Test
    fun `速度略低于阈值不翻页`() {
        assertEquals(
            ReleaseCommit.SNAP,
            decideReleaseCommit(
                totalDx = 149.5f, elapsedMs = 1000, fakeDragging = true, stolenDx = 10f,
                viewWidth = 1080, minFlingVelocityPxPerSec = 100f,
                commitFraction = EdgeSwipeFrameLayout.COMMIT_FRACTION,
                flingFactor = EdgeSwipeFrameLayout.COMMIT_FLING_FACTOR
            )
        )
    }

    @Test
    fun `兜底分支位移恰好等于阈值不翻页`() {
        // 0.15 * 1080 = 162，stolenDx == 162 → > 不成立 → 吸附（严格大于）
        assertEquals(
            ReleaseCommit.SNAP,
            decideReleaseCommit(
                totalDx = 0f, elapsedMs = 1000, fakeDragging = false, stolenDx = 162f,
                viewWidth = 1080, minFlingVelocityPxPerSec = 100f,
                commitFraction = EdgeSwipeFrameLayout.COMMIT_FRACTION,
                flingFactor = EdgeSwipeFrameLayout.COMMIT_FLING_FACTOR
            )
        )
    }

    @Test
    fun `兜底分支位移超过阈值就翻页`() {
        // 速度不达标但位移 163 > 162 → 翻（位移兜底）
        assertEquals(
            ReleaseCommit.FORCE_COMMIT,
            decideReleaseCommit(
                totalDx = 0f, elapsedMs = 1000, fakeDragging = false, stolenDx = 163f,
                viewWidth = 1080, minFlingVelocityPxPerSec = 100f,
                commitFraction = EdgeSwipeFrameLayout.COMMIT_FRACTION,
                flingFactor = EdgeSwipeFrameLayout.COMMIT_FLING_FACTOR
            )
        )
    }

    @Test
    fun `fakeDrag期间大位移不参与兜底仍吸附`() {
        // fakeDragging=true 时位移兜底被关闭；stolenDx 大但速度低 → 仍吸附
        assertEquals(
            ReleaseCommit.SNAP,
            decideReleaseCommit(
                totalDx = 20f, elapsedMs = 2000, fakeDragging = true, stolenDx = 500f,
                viewWidth = 1080, minFlingVelocityPxPerSec = 100f,
                commitFraction = EdgeSwipeFrameLayout.COMMIT_FRACTION,
                flingFactor = EdgeSwipeFrameLayout.COMMIT_FLING_FACTOR
            )
        )
    }

    @Test
    fun `耗时为0时速度视为0`() {
        // elapsedMs<=0 → v=0；位移小 → 吸附（防除零）
        assertEquals(
            ReleaseCommit.SNAP,
            decideReleaseCommit(
                totalDx = 9999f, elapsedMs = 0, fakeDragging = false, stolenDx = 10f,
                viewWidth = 1080, minFlingVelocityPxPerSec = 100f,
                commitFraction = EdgeSwipeFrameLayout.COMMIT_FRACTION,
                flingFactor = EdgeSwipeFrameLayout.COMMIT_FLING_FACTOR
            )
        )
    }

    @Test
    fun `负向滑动同样按绝对值判速度`() {
        assertEquals(
            ReleaseCommit.FORCE_COMMIT,
            decideReleaseCommit(
                totalDx = -320f, elapsedMs = 40, fakeDragging = true, stolenDx = 320f,
                viewWidth = 1080, minFlingVelocityPxPerSec = 100f,
                commitFraction = EdgeSwipeFrameLayout.COMMIT_FRACTION,
                flingFactor = EdgeSwipeFrameLayout.COMMIT_FLING_FACTOR
            )
        )
    }

    // ---- 1x 返回区判据 isBackZoneDown ----

    @Test
    fun `1x时左边缘inset加slop内起手判为返回区`() {
        assertTrue(
            isBackZoneDown(
                scale = 1f, downX = 32f, viewWidth = 1080,
                insetLeftPx = 24, insetRightPx = 0, touchSlopPx = 8
            )
        )
    }

    @Test
    fun `返回区外起手不判返回区`() {
        assertFalse(
            isBackZoneDown(
                scale = 1f, downX = 500f, viewWidth = 1080,
                insetLeftPx = 24, insetRightPx = 24, touchSlopPx = 8
            )
        )
    }

    @Test
    fun `1x时右边缘返回区`() {
        // 右边界 = 1080 - (24+8) = 1048；downX=1048 内 → true
        assertTrue(
            isBackZoneDown(
                scale = 1f, downX = 1048f, viewWidth = 1080,
                insetLeftPx = 0, insetRightPx = 24, touchSlopPx = 8
            )
        )
    }

    @Test
    fun `已放大时返回区不生效`() {
        assertFalse(
            isBackZoneDown(
                scale = 1.02f, downX = 5f, viewWidth = 1080,
                insetLeftPx = 24, insetRightPx = 0, touchSlopPx = 8
            )
        )
    }

    @Test
    fun `恰好等于放大门槛视为未放大返回区生效`() {
        assertTrue(
            isBackZoneDown(
                scale = EdgeSwipeFrameLayout.MIN_TRACK_SCALE, downX = 5f, viewWidth = 1080,
                insetLeftPx = 24, insetRightPx = 0, touchSlopPx = 8
            )
        )
    }

    @Test
    fun `视口宽度无效时不判返回区`() {
        assertFalse(
            isBackZoneDown(
                scale = 1f, downX = 5f, viewWidth = 0,
                insetLeftPx = 24, insetRightPx = 0, touchSlopPx = 8
            )
        )
    }

    // ---- 排除区窄条宽度 exclusionStripPx（取实测 inset 与 24dp 的较大者）----

    @Test
    fun `inset比24dp大时用实测inset`() {
        // dpStripPx=48，inset=60 → 取 60
        assertEquals(60, exclusionStripPx(insetPx = 60, dpStripPx = 48, viewWidth = 1080))
    }

    @Test
    fun `inset小于24dp时用24dp`() {
        assertEquals(48, exclusionStripPx(insetPx = 20, dpStripPx = 48, viewWidth = 1080))
    }

    @Test
    fun `窄条不超过视口一半`() {
        assertEquals(500, exclusionStripPx(insetPx = 999, dpStripPx = 999, viewWidth = 1000))
    }

    // ---- 横滑翻页目标 pageTargetFor（方案B：单一裁决点的判定本体）----

    @Test
    fun `未放大左滑翻到下一页`() {
        assertEquals(
            2,
            pageTargetFor(
                dx = -100f, currentItem = 1, itemCount = 3,
                zoomed = false, pannable = false, atLeftEdge = false, atRightEdge = false
            )
        )
    }

    @Test
    fun `未放大右滑翻到上一页`() {
        assertEquals(
            0,
            pageTargetFor(
                dx = 100f, currentItem = 1, itemCount = 3,
                zoomed = false, pannable = false, atLeftEdge = false, atRightEdge = false
            )
        )
    }

    @Test
    fun `放大且已在平移中不翻页`() {
        assertEquals(
            -1,
            pageTargetFor(
                dx = -100f, currentItem = 1, itemCount = 3,
                zoomed = true, pannable = true, atLeftEdge = false, atRightEdge = false
            )
        )
    }

    @Test
    fun `放大且图已顶右边缘才翻下一页`() {
        assertEquals(
            2,
            pageTargetFor(
                dx = -100f, currentItem = 1, itemCount = 3,
                zoomed = true, pannable = true, atLeftEdge = false, atRightEdge = true
            )
        )
    }

    @Test
    fun `放大且图已顶左边缘才翻上一页`() {
        assertEquals(
            0,
            pageTargetFor(
                dx = 100f, currentItem = 1, itemCount = 3,
                zoomed = true, pannable = true, atLeftEdge = true, atRightEdge = false
            )
        )
    }

    @Test
    fun `放大但无平移余地时按整幅横滑翻页`() {
        assertEquals(
            1,
            pageTargetFor(
                dx = -100f, currentItem = 0, itemCount = 3,
                zoomed = true, pannable = false, atLeftEdge = false, atRightEdge = false
            )
        )
    }

    @Test
    fun `首图右滑不翻页`() {
        assertEquals(
            -1,
            pageTargetFor(
                dx = 100f, currentItem = 0, itemCount = 3,
                zoomed = false, pannable = false, atLeftEdge = false, atRightEdge = false
            )
        )
    }

    @Test
    fun `末图左滑不翻页`() {
        assertEquals(
            -1,
            pageTargetFor(
                dx = -100f, currentItem = 2, itemCount = 3,
                zoomed = false, pannable = false, atLeftEdge = false, atRightEdge = false
            )
        )
    }

    @Test
    fun `单图永不翻页`() {
        assertEquals(
            -1,
            pageTargetFor(
                dx = -100f, currentItem = 0, itemCount = 1,
                zoomed = false, pannable = false, atLeftEdge = false, atRightEdge = false
            )
        )
    }

    // ---- 纵向下滑关闭 isVerticalDismissDrag / shouldDismissOnRelease ----

    @Test
    fun `未放大纵向为主判为下滑关闭`() {
        assertTrue(isVerticalDismissDrag(scale = 1f, dx = 12f, dy = 60f, touchSlopPx = 8))
    }

    @Test
    fun `已放大不做下滑关闭`() {
        assertFalse(isVerticalDismissDrag(scale = 1.5f, dx = 12f, dy = 200f, touchSlopPx = 8))
    }

    @Test
    fun `横滑为主不判下滑关闭`() {
        assertFalse(isVerticalDismissDrag(scale = 1f, dx = 120f, dy = 60f, touchSlopPx = 8))
    }

    @Test
    fun `纵向未越touchSlop不判下滑关闭`() {
        assertFalse(isVerticalDismissDrag(scale = 1f, dx = 1f, dy = 8f, touchSlopPx = 8))
    }

    @Test
    fun `超过两成屏高松手即关闭`() {
        assertTrue(shouldDismissOnRelease(dy = 200.1f, viewHeight = 1000, fraction = 0.2f))
    }

    @Test
    fun `恰好两成屏高不关闭`() {
        assertFalse(shouldDismissOnRelease(dy = 200f, viewHeight = 1000, fraction = 0.2f))
    }

    @Test
    fun `视口高度无效时不关闭`() {
        assertFalse(shouldDismissOnRelease(dy = 999f, viewHeight = 0, fraction = 0.2f))
    }
    @Test
    fun `未放大右滑翻上一页`() {
        assertEquals(1, pageTargetFor(50f, 2, 5, false, false, false, false))
    }
    @Test
    fun `未放大左滑翻下一页`() {
        assertEquals(3, pageTargetFor(-50f, 2, 5, false, false, false, false))
    }
    @Test
    fun `单图不翻页`() {
        assertEquals(-1, pageTargetFor(-50f, 0, 1, false, false, false, false))
    }
    @Test
    fun `放大可平移未顶边不翻页`() {
        assertEquals(-1, pageTargetFor(-50f, 2, 5, true, true, false, false))
    }
    @Test
    fun `横滑位移为零不翻页`() {
        assertEquals(-1, pageTargetFor(0f, 2, 5, false, false, false, false))
    }
    @Test
    fun `未放大纵向下滑判为关闭`() {
        assertTrue(isVerticalDismissDrag(1f, 5f, 40f, 24))
    }
    @Test
    fun `放大后纵向下滑不判关闭`() {
        assertFalse(isVerticalDismissDrag(2f, 5f, 40f, 24))
    }
    @Test
    fun `纵向位移未超slop不判关闭`() {
        assertFalse(isVerticalDismissDrag(1f, 5f, 10f, 24))
    }
    @Test
    fun `下滑超过两成屏高触发关闭`() {
        assertTrue(shouldDismissOnRelease(250f, 1000, 0.2f))
    }
    @Test
    fun `下滑不足两成屏高不关闭`() {
        assertFalse(shouldDismissOnRelease(199f, 1000, 0.2f))
    }
    @Test
    fun `视口高度无效不关闭`() {
        assertFalse(shouldDismissOnRelease(500f, 0, 0.2f))
    }
}
