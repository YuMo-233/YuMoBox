package com.example.yumoflatimagemanager.visual

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.testutil.RoborazziMode
import com.example.yumoflatimagemanager.ui.components.progress.CircularProgress
import com.example.yumoflatimagemanager.ui.components.progress.LinearProgress
import com.example.yumoflatimagemanager.ui.components.progress.LinearProgressIndeterminate
import com.example.yumoflatimagemanager.ui.components.progress.LocalProgressMotionOverride
import com.example.yumoflatimagemanager.ui.components.progress.ProgressHeight
import com.example.yumoflatimagemanager.ui.components.progress.ProgressLabelPlacement
import com.example.yumoflatimagemanager.ui.components.progress.ProgressRow
import com.example.yumoflatimagemanager.ui.components.progress.ProgressSizes
import com.example.yumoflatimagemanager.ui.components.progress.ProgressStatus
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 统一进度组件族视觉基线（Item 358）。
 *
 * 9 张：linear 细/标准/大三档、linear indeterminate 一帧、circular 小/大两档、
 * ProgressRow 下载中/暂停/失败三态。每张都能看出圆角端点、轻底轨道与主色填充的层次。
 *
 * 动效一律钉死为关闭（[LocalProgressMotionOverride] = false）：determinate 直接到目标值、
 * indeterminate 停在固定 10% 处，基线不随帧漂移。
 *
 * 录制：ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests "*ProgressComponentScreenshotTest*"
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class ProgressComponentScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private fun capture(name: String, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalProgressMotionOverride provides false) {
                MaterialTheme {
                    Box(
                        modifier = Modifier
                            .width(360.dp)
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 20.dp, vertical = 18.dp)
                    ) { content() }
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile(name))
    }

    @Test
    fun `线性细档基线`() {
        capture("progress_linear_thin.png") {
            LinearProgress(progress = 0.38f, height = ProgressHeight.Thin, labelPlacement = ProgressLabelPlacement.Trailing)
        }
    }

    @Test
    fun `线性标准档基线`() {
        capture("progress_linear_standard.png") {
            LinearProgress(progress = 0.62f, height = ProgressHeight.Standard, labelPlacement = ProgressLabelPlacement.Trailing)
        }
    }

    @Test
    fun `线性大档基线`() {
        capture("progress_linear_large.png") {
            LinearProgress(progress = 0.74f, height = ProgressHeight.Large, labelPlacement = ProgressLabelPlacement.Trailing)
        }
    }

    @Test
    fun `不定长一帧基线`() {
        capture("progress_linear_indeterminate.png") {
            LinearProgressIndeterminate(height = ProgressHeight.Standard)
        }
    }

    @Test
    fun `圆形小档基线`() {
        capture("progress_circular_small.png") {
            CircularProgress(progress = 0.55f, size = ProgressSizes.CircularSmall, strokeWidth = ProgressSizes.CircularStrokeSmall)
        }
    }

    @Test
    fun `圆形大档基线`() {
        capture("progress_circular_large.png") {
            CircularProgress(progress = 0.68f, size = ProgressSizes.CircularLarge, strokeWidth = ProgressSizes.CircularStrokeLarge)
        }
    }

    @Test
    fun `进度行下载中基线`() {
        capture("progress_row_downloading.png") {
            ProgressRow(
                title = "下载 海边日落.jpg",
                progress = 0.46f,
                detail = "12 / 26 · 3.2 MB/s",
                actionLabel = "暂停",
                onAction = {},
            )
        }
    }

    @Test
    fun `进度行暂停基线`() {
        capture("progress_row_paused.png") {
            ProgressRow(
                title = "同步 家庭相册",
                progress = 0.31f,
                status = ProgressStatus.Paused,
                detail = "已暂停 · 8 / 26",
                actionLabel = "继续",
                onAction = {},
            )
        }
    }

    @Test
    fun `进度行失败基线`() {
        capture("progress_row_failed.png") {
            ProgressRow(
                title = "上传 生日蛋糕.png",
                progress = 0.66f,
                status = ProgressStatus.Failed,
                detail = "网络中断，已保留断点",
                actionLabel = "重试",
                onAction = {},
            )
        }
    }
}