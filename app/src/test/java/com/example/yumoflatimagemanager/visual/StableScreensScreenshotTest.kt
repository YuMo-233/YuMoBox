package com.example.yumoflatimagemanager.visual

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.example.yumoflatimagemanager.testutil.RoborazziMode
import com.example.yumoflatimagemanager.ui.components.DeleteConfirmDialog
import com.example.yumoflatimagemanager.ui.components.GridColumnSizeDialog
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * 稳定界面截图基线（ADR 0029 / 术语「回归基线」）。
 *
 * 只给「内容确定、无网络、无 viewModel、无时间戳」的叶子组件建基线——避免动画/异步/字体
 * 差异导致的假失败。这里选 DeleteConfirmDialog 与 GridColumnSizeDialog 两个纯输入驱动的对话框。
 *
 * 包名刻意用 `visual` 而非 `screenshot`：仓库 .gitignore 的 `screenshot*` 会连目录一起忽略，
 * 放在叫 screenshot 的包里会导致本文件不入库（基线目录同理，见 RoborazziMode）。
 *
 * 录制：`ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests "*StableScreensScreenshotTest"`
 * 之后默认跑校验模式。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StableScreensScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `删除确认对话框基线`() {
        RoborazziMode // 触发 init：设定 record/verify 模式
        compose.setContent {
            DeleteConfirmDialog(
                showDialog = true,
                message = "将删除 3 张图片",
                onConfirm = {},
                onDismiss = {}
            )
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("delete_confirm_dialog.png"))
    }

    @Test
    fun `网格列数对话框基线`() {
        RoborazziMode
        compose.setContent {
            GridColumnSizeDialog(currentColumns = 4, onConfirm = {}, onCancel = {})
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("grid_column_size_dialog.png"))
    }
}
