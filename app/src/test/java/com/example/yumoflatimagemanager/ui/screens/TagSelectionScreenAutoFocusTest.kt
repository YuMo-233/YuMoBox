package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * item348：编辑标签页「打开即自动聚焦搜索栏」设置项（默认关）。
 *
 * 开关开 → 进页面搜索框拿到焦点（软键盘随之弹出）；
 * 开关关 → 保持原样，不抢焦点、不弹键盘。
 * 断言直接看搜索框的焦点态（与 TagSelectionScreenSelectedBarTest 同一取节点方式）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class TagSelectionScreenAutoFocusTest {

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

    private fun setScreen(autoFocus: Boolean) {
        compose.setContent {
            TagSelectionScreen(
                tagsFlow = flowOf(threeTags),
                selectedTagIds = emptySet(),
                onToggleTag = {},
                onConfirm = {},
                onRemove = {},
                onCancel = {},
                onCreateTag = {},
                viewModel = null,
                autoFocusSearch = autoFocus
            )
        }
        compose.waitForIdle()
    }

    private fun searchField() = compose.onNode(hasSetTextAction())

    @Test
    fun `开关开_进入页面搜索框自动获得焦点`() {
        setScreen(autoFocus = true)
        searchField().assertIsFocused()
    }

    @Test
    fun `开关关_进入页面不自动聚焦搜索框`() {
        setScreen(autoFocus = false)
        searchField().assertIsNotFocused()
    }
}
