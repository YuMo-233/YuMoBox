package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.feature.tag.state.TagDialogState
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * item343：编辑标签页「勾选 → 取消 → 再次打开」的交互回归。
 *
 * 驱动的是**生产状态类** [TagDialogState]：屏幕只负责把 `selectedTagIdsForOperation`
 * 渲染成勾选态、把点击回传给状态类。所以「取消后再次打开是否干净」这条链路上，
 * 状态复位、UI 重绘、确认按钮可用性三者是一起被验证的。
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class TagSelectionScreenCancelResetTest {

    @get:Rule
    val compose = createComposeRule()

    private fun rootTag(id: Long, name: String) = TagWithChildren(
        tag = TagEntity(id = id, name = name, normalGroupSortOrder = id.toInt()),
        children = emptyList(),
        referencedTags = emptyList()
    )

    private val threeTags = listOf(
        rootTag(1, "风景"),
        rootTag(2, "旅行"),
        rootTag(3, "人像")
    )

    /** 与 MainActivity 的接线一致：屏幕只在弹窗打开时挂载，回调直接落到生产状态类。 */
    private fun setScreen(dialogState: TagDialogState) {
        compose.setContent {
            if (dialogState.showTagSelectionDialog) {
                TagSelectionScreen(
                    tagsFlow = flowOf(threeTags),
                    selectedTagIds = dialogState.selectedTagIdsForOperation,
                    onToggleTag = { dialogState.toggleTagSelectionForOperation(it) },
                    onConfirm = {
                        dialogState.clearTagSelection()
                        dialogState.hideTagSelection()
                    },
                    onRemove = {
                        dialogState.clearTagSelection()
                        dialogState.hideTagSelection()
                    },
                    onCancel = { dialogState.hideTagSelection() },
                    onCreateTag = {},
                    viewModel = null
                )
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `勾选后取消 再次打开无勾选且确定不可点`() {
        val dialogState = TagDialogState()
        dialogState.showTagSelection()
        setScreen(dialogState)

        compose.onAllNodes(isToggleable())[0].performClick()
        compose.waitForIdle()
        assertEquals(setOf(1L), dialogState.selectedTagIdsForOperation)
        compose.onNodeWithTag("selected_tag_bar").assertIsDisplayed()
        compose.onNodeWithText("确定").assertIsEnabled()

        compose.onNodeWithText("取消").performClick()
        compose.waitForIdle()

        assertFalse("取消必须关闭编辑标签页", dialogState.showTagSelectionDialog)
        assertEquals("取消必须清空已选缓冲", emptySet<Long>(), dialogState.selectedTagIdsForOperation)

        // 再次进入编辑标签页
        dialogState.showTagSelection()
        compose.waitForIdle()

        assertTrue(dialogState.showTagSelectionDialog)
        assertEquals(emptySet<Long>(), dialogState.selectedTagIdsForOperation)
        compose.onAllNodes(isToggleable())[0].assertIsOff()
        compose.onAllNodes(isToggleable())[1].assertIsOff()
        compose.onAllNodes(isToggleable())[2].assertIsOff()
        compose.onNodeWithTag("selected_tag_bar").assertDoesNotExist()
        compose.onNodeWithText("确定").assertIsNotEnabled()
        compose.onNodeWithText("移除").assertIsNotEnabled()
    }

    @Test
    fun `勾选后确定 退出清空且再次打开无残留`() {
        val dialogState = TagDialogState()
        dialogState.showTagSelection()
        setScreen(dialogState)

        compose.onAllNodes(isToggleable())[1].performClick()
        compose.waitForIdle()
        assertEquals(setOf(2L), dialogState.selectedTagIdsForOperation)

        compose.onNodeWithText("确定").performClick()
        compose.waitForIdle()

        assertFalse(dialogState.showTagSelectionDialog)
        assertEquals(emptySet<Long>(), dialogState.selectedTagIdsForOperation)

        dialogState.showTagSelection()
        compose.waitForIdle()
        compose.onAllNodes(isToggleable())[1].assertIsOff()
        compose.onNodeWithText("确定").assertIsNotEnabled()
    }

    @Test
    fun `勾选后移除 退出清空且再次打开无残留`() {
        val dialogState = TagDialogState()
        dialogState.showTagSelection()
        setScreen(dialogState)

        compose.onAllNodes(isToggleable())[2].performClick()
        compose.waitForIdle()
        assertEquals(setOf(3L), dialogState.selectedTagIdsForOperation)

        compose.onNodeWithText("移除").performClick()
        compose.waitForIdle()

        assertFalse(dialogState.showTagSelectionDialog)
        assertEquals(emptySet<Long>(), dialogState.selectedTagIdsForOperation)

        dialogState.showTagSelection()
        compose.waitForIdle()
        compose.onAllNodes(isToggleable())[2].assertIsOff()
        compose.onNodeWithText("移除").assertIsNotEnabled()
    }
}