package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class TagSelectionScreenSelectedBarTest {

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

    private class ScreenState(initial: Set<Long>) {
        val selected = mutableStateOf(initial)
        val toggles = mutableListOf<Long>()
        var confirmed = 0
        var cancelled = 0
        var removed = 0
        var created = 0
    }

    private fun setScreen(
        tags: List<TagWithChildren> = threeTags,
        initialSelected: Set<Long> = emptySet()
    ): ScreenState {
        val state = ScreenState(initialSelected)
        compose.setContent {
            TagSelectionScreen(
                tagsFlow = flowOf(tags),
                selectedTagIds = state.selected.value,
                onToggleTag = { id ->
                    state.toggles.add(id)
                    state.selected.value = if (id in state.selected.value) {
                        state.selected.value - id
                    } else {
                        state.selected.value + id
                    }
                },
                onConfirm = { state.confirmed++ },
                onRemove = { state.removed++ },
                onCancel = { state.cancelled++ },
                onCreateTag = { state.created++ },
                viewModel = null
            )
        }
        compose.waitForIdle()
        return state
    }

    private fun searchField() = compose.onNode(hasSetTextAction())

    private fun editableText(): String =
        searchField().fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun `非空时 IME Done 清空搜索并保留焦点且列表回到分组全量`() {
        setScreen(initialSelected = emptySet())
        searchField().performTextInput("风景")
        compose.waitForIdle()
        compose.onNodeWithText("旅行").assertDoesNotExist()
        compose.onNodeWithText("无引用标签的本体标签").assertDoesNotExist()

        searchField().performImeAction()
        compose.waitForIdle()

        assertEquals("", editableText())
        searchField().assertIsFocused()
        compose.onNodeWithText("无引用标签的本体标签").assertIsDisplayed()
        compose.onNodeWithText("旅行").assertIsDisplayed()
        compose.onNodeWithText("人像").assertIsDisplayed()
        compose.onNodeWithText("创建标签教程").assertDoesNotExist()
    }

    @Test
    fun `空搜索按 IME Done 不崩且不触发创建教程`() {
        setScreen(initialSelected = emptySet())
        searchField().performImeAction()
        compose.waitForIdle()
        assertEquals("", editableText())
        compose.onNodeWithText("创建标签教程").assertDoesNotExist()
        compose.onNodeWithText("风景").assertIsDisplayed()
    }

    @Test
    fun `零个已选时已选条不显示`() {
        setScreen(initialSelected = emptySet())
        compose.onNodeWithTag("selected_tag_bar").assertDoesNotExist()
        compose.onAllNodesWithContentDescription("取消选中").assertCountEquals(0)
    }

    @Test
    fun `点击已选 chip 取消选择并同步列表勾选与底部按钮`() {
        val state = setScreen(initialSelected = setOf(1L, 2L, 3L))
        compose.onNodeWithTag("selected_tag_bar").assertIsDisplayed()
        compose.onAllNodes(isToggleable()).assertCountEquals(3)
        compose.onAllNodes(isToggleable())[0].assertIsOn()
        compose.onAllNodes(isToggleable())[1].assertIsOn()
        compose.onAllNodes(isToggleable())[2].assertIsOn()
        compose.onNodeWithText("移除").assertIsEnabled()
        compose.onNodeWithText("确定").assertIsEnabled()

        compose.onNodeWithTag("selected_tag_chip_2").performClick()
        compose.waitForIdle()
        assertEquals(listOf(2L), state.toggles)
        assertEquals(setOf(1L, 3L), state.selected.value)
        compose.onNodeWithTag("selected_tag_chip_2").assertDoesNotExist()
        compose.onAllNodes(isToggleable())[1].assertIsOff()
        compose.onNodeWithText("移除").assertIsEnabled()
        compose.onNodeWithText("确定").assertIsEnabled()

        compose.onNodeWithTag("selected_tag_chip_1").performClick()
        compose.onNodeWithTag("selected_tag_chip_3").performClick()
        compose.waitForIdle()
        assertEquals(emptySet<Long>(), state.selected.value)
        compose.onNodeWithTag("selected_tag_bar").assertDoesNotExist()
        compose.onNodeWithText("移除").assertIsNotEnabled()
        compose.onNodeWithText("确定").assertIsNotEnabled()
    }

    @Test
    fun `勾选列表项后已选条出现 chip 且按钮可用`() {
        val state = setScreen(initialSelected = emptySet())
        compose.onNodeWithTag("selected_tag_bar").assertDoesNotExist()
        compose.onAllNodes(isToggleable())[0].performClick()
        compose.waitForIdle()
        assertEquals(listOf(1L), state.toggles)
        assertEquals(setOf(1L), state.selected.value)
        compose.onNodeWithTag("selected_tag_chip_1").assertIsDisplayed()
        compose.onAllNodes(isToggleable())[0].assertIsOn()
        compose.onNodeWithText("移除").assertIsEnabled()
        compose.onNodeWithText("确定").assertIsEnabled()
    }

    @Test
    fun `搜索过滤与清除按钮行为不变`() {
        setScreen(initialSelected = emptySet())
        searchField().performTextInput("旅行")
        compose.waitForIdle()
        compose.onNodeWithText("旅行").assertIsDisplayed()
        compose.onNodeWithText("风景").assertDoesNotExist()
        compose.onNodeWithContentDescription("清除搜索").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("风景").assertIsDisplayed()
        compose.onNodeWithText("无引用标签的本体标签").assertIsDisplayed()
    }

    @Test
    fun `取消 确定 移除按钮回调不受影响`() {
        val state = setScreen(initialSelected = setOf(1L))
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("确定").performClick()
        compose.onNodeWithText("移除").performClick()
        compose.waitForIdle()
        assertEquals(1, state.cancelled)
        assertEquals(1, state.confirmed)
        assertEquals(1, state.removed)
    }
}
