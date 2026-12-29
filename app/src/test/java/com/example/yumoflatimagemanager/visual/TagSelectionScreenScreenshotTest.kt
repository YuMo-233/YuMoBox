package com.example.yumoflatimagemanager.visual

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.testutil.RoborazziMode
import com.example.yumoflatimagemanager.ui.screens.TagSelectionScreen
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 标签选择页「已选标签条」截图基线（方案 A，Item 340）。
 * 4 个已选标签 + 列表勾选态 + 底部按钮可用态。
 * 录制：ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests "*TagSelectionScreenScreenshotTest*"
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp-xxhdpi")
class TagSelectionScreenScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `标签选择页已选四个标签基线`() {
        RoborazziMode
        val tags = listOf("风景", "旅行", "人像", "美食").mapIndexed { index, name ->
            TagWithChildren(
                tag = TagEntity(id = index + 1L, name = name, normalGroupSortOrder = index + 1),
                children = emptyList(),
                referencedTags = emptyList()
            )
        }
        compose.setContent {
            TagSelectionScreen(
                tagsFlow = flowOf(tags),
                selectedTagIds = setOf(1L, 2L, 3L, 4L),
                onToggleTag = {},
                onConfirm = {},
                onRemove = {},
                onCancel = {},
                onCreateTag = {},
                viewModel = null
            )
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(
            RoborazziMode.baselineFile("tag_selection_screen_selected.png")
        )
    }
}
