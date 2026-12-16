package com.example.yumoflatimagemanager.ui.components

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * DeleteConfirmDialog Compose 交互测试（ADR 0029）。
 *
 * 选这个组件的原因：它是 viewModel-free 的稳定叶子（只吃 message + 两个回调），
 * 不受巨型 MainViewModel 与异步数据影响，适合做 Compose 测试的样板。
 *
 * Robolectric 下用 createComposeRule 在 JVM 里跑 Compose（无需真机/模拟器）。
 */
@RunWith(RobolectricTestRunner::class)
class DeleteConfirmDialogTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `显示标题与消息文本`() {
        compose.setContent {
            DeleteConfirmDialog(
                showDialog = true,
                message = "将删除 3 张图片，确定吗？",
                onConfirm = {},
                onDismiss = {}
            )
        }

        compose.onNodeWithText("确认删除").assertIsDisplayed()
        compose.onNodeWithText("将删除 3 张图片，确定吗？").assertIsDisplayed()
    }

    @Test
    fun `点击删除触发确认回调`() {
        var confirmed = false
        compose.setContent {
            DeleteConfirmDialog(
                showDialog = true,
                message = "msg",
                onConfirm = { confirmed = true },
                onDismiss = {}
            )
        }

        compose.onNodeWithText("删除").performClick()
        assertThat(confirmed).isTrue()
    }

    @Test
    fun `点击取消触发关闭回调而不触发确认`() {
        var confirmed = false
        var dismissed = false
        compose.setContent {
            DeleteConfirmDialog(
                showDialog = true,
                message = "msg",
                onConfirm = { confirmed = true },
                onDismiss = { dismissed = true }
            )
        }

        compose.onNodeWithText("取消").performClick()
        assertThat(dismissed).isTrue()
        assertThat(confirmed).isFalse()
    }

    @Test
    fun `showDialog 为假时不渲染内容`() {
        compose.setContent {
            DeleteConfirmDialog(
                showDialog = false,
                message = "不该出现",
                onConfirm = {},
                onDismiss = {}
            )
        }

        compose.onNodeWithText("确认删除").assertDoesNotExist()
        compose.onNodeWithText("不该出现").assertDoesNotExist()
    }
}
