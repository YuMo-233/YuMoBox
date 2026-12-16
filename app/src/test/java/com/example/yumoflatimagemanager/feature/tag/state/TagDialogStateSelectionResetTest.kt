package com.example.yumoflatimagemanager.feature.tag.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * item343：编辑标签页「打开即复位 / 退出即清空」的状态语义锁定。
 *
 * 回归的 bug：取消退出后已选标签残留，再次进入仍带着上次的勾选，
 * 随手点「确定」会把上一批标签误加到这批图片上。
 *
 * 本测试直接对生产状态类 [TagDialogState] 断言，不走 UI：
 * - 打开即复位：每次 [TagDialogState.showTagSelection] 都是干净起点；
 * - 取消即清空：[TagDialogState.hideTagSelection] 清掉缓冲；
 * - 重复清空幂等：确定/移除成功后的二次清空无副作用。
 */
@RunWith(RobolectricTestRunner::class)
class TagDialogStateSelectionResetTest {

    private fun freshState() = TagDialogState()

    @Test
    fun `打开标签页时清空上一轮已选缓冲`() {
        val state = freshState()
        state.toggleTagSelectionForOperation(1L)
        state.toggleTagSelectionForOperation(2L)
        assertEquals(setOf(1L, 2L), state.selectedTagIdsForOperation)

        state.showTagSelection()

        assertTrue(state.showTagSelectionDialog)
        assertEquals("打开必须复位，不能残留上一轮的勾选", emptySet<Long>(), state.selectedTagIdsForOperation)
    }

    @Test
    fun `取消退出时清空已选缓冲`() {
        val state = freshState()
        state.showTagSelection()
        state.toggleTagSelectionForOperation(1L)
        state.toggleTagSelectionForOperation(2L)
        assertEquals(setOf(1L, 2L), state.selectedTagIdsForOperation)

        state.hideTagSelection()

        assertFalse(state.showTagSelectionDialog)
        assertEquals("取消必须清空，不能残留上一轮的勾选", emptySet<Long>(), state.selectedTagIdsForOperation)
    }

    @Test
    fun `取消后再次打开是干净起点且原标签不再选中`() {
        val state = freshState()
        state.showTagSelection()
        state.toggleTagSelectionForOperation(1L)
        state.toggleTagSelectionForOperation(2L)
        state.hideTagSelection()

        state.showTagSelection()

        assertEquals(emptySet<Long>(), state.selectedTagIdsForOperation)
        assertFalse(state.selectedTagIdsForOperation.contains(1L))
        assertFalse(state.selectedTagIdsForOperation.contains(2L))
    }

    @Test
    fun `clearTagSelection 连续两次幂等`() {
        val state = freshState()
        state.toggleTagSelectionForOperation(1L)

        state.clearTagSelection()
        assertEquals(emptySet<Long>(), state.selectedTagIdsForOperation)

        // 确定/移除成功后已 clear，紧接着 hide 里的二次清空必须无副作用。
        state.clearTagSelection()
        assertEquals(emptySet<Long>(), state.selectedTagIdsForOperation)
    }

    @Test
    fun `hideTagSelection 重复调用幂等`() {
        val state = freshState()
        state.showTagSelection()
        state.toggleTagSelectionForOperation(1L)

        state.hideTagSelection()
        state.hideTagSelection()

        assertFalse(state.showTagSelectionDialog)
        assertEquals(emptySet<Long>(), state.selectedTagIdsForOperation)
    }
}