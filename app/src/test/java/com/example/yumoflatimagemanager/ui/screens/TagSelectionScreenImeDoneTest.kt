package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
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
 * item347：编辑标签页搜索框的键盘「确定」（ImeAction.Done）三分支。
 *
 * 驱动的是**生产状态类** [TagDialogState]：确认动作走 `onConfirm` → 清空已选缓冲 + 关闭页面，
 * 与 MainActivity 的接线一致；额外的计数器只用来证明「确认回调确实被调用/没被调用」。
 * 三个分支分别钉住：有搜索词只清词、无搜索词有已选等同点「确定」、无搜索词无已选只收键盘。
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class TagSelectionScreenImeDoneTest {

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

    /** 与 MainActivity 的接线一致，另记确认回调次数。 */
    private class ScreenState(val dialogState: TagDialogState) {
        var confirmed = 0
    }

    private fun setScreen(): ScreenState {
        val dialogState = TagDialogState()
        dialogState.showTagSelection()
        val state = ScreenState(dialogState)
        compose.setContent {
            if (dialogState.showTagSelectionDialog) {
                TagSelectionScreen(
                    tagsFlow = flowOf(threeTags),
                    selectedTagIds = dialogState.selectedTagIdsForOperation,
                    onToggleTag = { dialogState.toggleTagSelectionForOperation(it) },
                    onConfirm = {
                        state.confirmed++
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
        return state
    }

    private fun searchField() = compose.onNode(hasSetTextAction())

    private fun editableText(): String =
        searchField().fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun `搜索词非空按 Done 只清空搜索不触发确认`() {
        val state = setScreen()
        compose.onAllNodes(isToggleable())[0].performClick()
        compose.waitForIdle()
        assertEquals(setOf(1L), state.dialogState.selectedTagIdsForOperation)
        compose.onNodeWithText("确定").assertIsEnabled()

        searchField().performTextInput("风景")
        compose.waitForIdle()
        searchField().performImeAction()
        compose.waitForIdle()

        assertEquals("有搜索词时按确定必须清空搜索词", "", editableText())
        assertEquals("有搜索词时按确定不能触发确认", 0, state.confirmed)
        assertTrue("页面不能因清空搜索词而关闭", state.dialogState.showTagSelectionDialog)
        assertEquals("已选标签不能被清空", setOf(1L), state.dialogState.selectedTagIdsForOperation)
    }

    @Test
    fun `搜索词为空且有已选按 Done 等同点确定`() {
        val state = setScreen()
        compose.onAllNodes(isToggleable())[1].performClick()
        compose.waitForIdle()
        assertEquals(setOf(2L), state.dialogState.selectedTagIdsForOperation)
        assertEquals("", editableText())

        searchField().performImeAction()
        compose.waitForIdle()

        assertEquals("空搜索有已选时按确定必须执行确认回调", 1, state.confirmed)
        assertFalse("确认后必须像点确定一样关闭页面", state.dialogState.showTagSelectionDialog)
        assertEquals("确认后已选缓冲必须清空", emptySet<Long>(), state.dialogState.selectedTagIdsForOperation)
    }

    @Test
    fun `搜索词为空且无已选按 Done 不触发确认`() {
        val state = setScreen()
        assertEquals(emptySet<Long>(), state.dialogState.selectedTagIdsForOperation)
        compose.onNodeWithText("确定").assertIsNotEnabled()

        searchField().performImeAction()
        compose.waitForIdle()

        assertEquals("没有已选标签时按确定不能触发确认", 0, state.confirmed)
        assertTrue("没有可确认内容时页面必须保持打开", state.dialogState.showTagSelectionDialog)
        assertEquals(emptySet<Long>(), state.dialogState.selectedTagIdsForOperation)
        assertEquals("", editableText())
    }
}
