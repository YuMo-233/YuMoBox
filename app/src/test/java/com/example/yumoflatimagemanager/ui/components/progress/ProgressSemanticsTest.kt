package com.example.yumoflatimagemanager.ui.components.progress

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 进度语义测试：TalkBack 要读出「百分比」与「状态」，色盲用户要靠文案区分失败/暂停/完成。
 *
 * 断言不用 ProgressBarRangeInfo 的 equals（那是实现细节），而是直接读语义里的 current 值，
 * 这样即便上游改了范围表示方式，测试仍然盯住「读屏念出来的百分比对不对」这件事。
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class ProgressSemanticsTest {

    @get:Rule
    val compose = createComposeRule()

    /** 断言存在一个"进度 = expected"的节点。 */
    private fun expectProgress(expected: Float) = SemanticsMatcher("progress==$expected") { node ->
        val info = node.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
            ?: return@SemanticsMatcher false
        kotlin.math.abs(info.current - expected) <= 1e-4f
    }

    private fun wrap(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalProgressMotionOverride provides false) {
                MaterialTheme { content() }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `确定进度暴露进度值供读屏念百分比`() {
        wrap { LinearProgress(progress = 0.42f) }
        compose.onNode(expectProgress(0.42f)).assertExists()
    }

    @Test
    fun `失败态把状态念出来而不是只变色`() {
        wrap { LinearProgress(progress = 0.3f, status = ProgressStatus.Failed) }
        compose.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "失败")
        ).assertExists()
        // 失败态进度条仍保留 0.3 的真实进度，用户看得到"卡在哪"
        compose.onNode(expectProgress(0.3f)).assertExists()
    }

    @Test
    fun `ProgressRow失败态带重试图标`() {
        wrap {
            ProgressRow(
                title = "下载 cover.jpg",
                progress = 0.66f,
                status = ProgressStatus.Failed,
                actionLabel = "重试",
                onAction = {},
            )
        }
        // 失败图标（Error）无障碍文案 = "失败"
        compose.onNodeWithContentDescription("失败", useUnmergedTree = true).assertExists()
        // 右侧操作是「重试」文字按钮
        compose.onNodeWithText("重试", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `完成态语义是已完成`() {
        wrap { ProgressRow(title = "同步相册", progress = 0.9f, status = ProgressStatus.Completed) }
        compose.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已完成")
        ).assertExists()
    }

    @Test
    fun `不定长进度暴露进行中语义`() {
        wrap { LinearProgressIndeterminate() }
        compose.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "进行中")
        ).assertExists()
    }
}
