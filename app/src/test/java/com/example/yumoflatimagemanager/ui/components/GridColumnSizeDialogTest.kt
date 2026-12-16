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
 * GridColumnSizeDialog Compose 交互测试（ADR 0029）。
 *
 * viewModel-free 叶子组件：初始显示当前列数，「取消」触发关闭，「确定」把选中值回调出去。
 * 列数范围固定 2..8（组件内部常量），初始值会被 coerce 到该区间。
 */
@RunWith(RobolectricTestRunner::class)
class GridColumnSizeDialogTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `显示标题与当前列数`() {
        compose.setContent {
            AppGridColumnsDialog(currentColumns = 4, onConfirm = {}, onCancel = {})
        }
        compose.onNodeWithText("调整网格列数").assertIsDisplayed()
        compose.onNodeWithText("当前选择: 4 列").assertIsDisplayed()
    }

    @Test
    fun `确认回调传出当前列数`() {
        var confirmed: Int? = null
        compose.setContent {
            AppGridColumnsDialog(currentColumns = 5, onConfirm = { confirmed = it }, onCancel = {})
        }
        compose.onNodeWithText("确定").performClick()
        assertThat(confirmed).isEqualTo(5)
    }

    @Test
    fun `取消触发关闭回调`() {
        var cancelled = false
        compose.setContent {
            AppGridColumnsDialog(currentColumns = 3, onConfirm = {}, onCancel = { cancelled = true })
        }
        compose.onNodeWithText("取消").performClick()
        assertThat(cancelled).isTrue()
    }

    @Test
    fun `超出范围的初始列数被收进 2 到 8`() {
        compose.setContent {
            AppGridColumnsDialog(currentColumns = 99, onConfirm = {}, onCancel = {})
        }
        // 99 应被 coerce 到上限 8
        compose.onNodeWithText("当前选择: 8 列").assertIsDisplayed()
    }
}
