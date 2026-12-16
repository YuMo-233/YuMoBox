package com.example.yumoflatimagemanager.visual

import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.example.yumoflatimagemanager.testutil.RoborazziMode
import com.example.yumoflatimagemanager.ui.screens.CloudMediaContent
import com.example.yumoflatimagemanager.ui.screens.CloudMediaEntry
import com.example.yumoflatimagemanager.ui.screens.SettingsIndexContent
import com.example.yumoflatimagemanager.ui.screens.SettingsIndexState
import com.example.yumoflatimagemanager.ui.screens.SettingsSubPage
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 设置改造视觉基线（Item 349 方案 B）：一级页入口列表 + 云媒体二级页。
 *
 * 与 `StableScreensScreenshotTest` 同一套口径：只给内容确定的纯输入界面建基线，
 * 文案/数量都是固定的常量，不含时间戳与网络状态，避免假失败。视觉 token 见
 * `docs/research/settings-redesign-visuals.md`（16dp 边距 / 16dp 圆角 / 1dp 描边 /
 * 72dp 双行 / 40dp 图标容器 / 20dp chevron 距右边 24dp）。
 *
 * 录制（基线缺失或改版后）：`ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests
 * "*SettingsRedesignScreenshotTest"`；平时跑校验模式，与基线不一致即失败。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// 固定成常见手机尺寸（411×891dp ≈ Pixel 5）：默认 320×470dp 太小，一级页第 6 行会被裁掉，
// 基线看不到完整 6 行就失去「对照 B1 一眼可查」的意义。
@Config(qualifiers = "w411dp-h891dp")
class SettingsRedesignScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `设置一级页基线`() {
        RoborazziMode // 触发 init：设定 record/verify 模式
        compose.setContent {
            SettingsIndexContent(
                state = SettingsIndexState(
                    accountSummary = "已登录 demo@outlook.com · 自动同步已开启",
                    cloudMediaSummary = "3 个相册 · 占用 3.2 GB",
                    randomSortSummary = "开启 · 完全随机",
                    tagRecycleSummary = "保留 7 天",
                    pixelArtSummary = "阈值 64 px",
                    appearanceSummary = "暖阳 · 滚动条常驻",
                ),
                onBack = {},
                onOpen = {},
            )
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("settings_index.png"))
    }

    @Test
    fun `云媒体二级页基线`() {
        RoborazziMode
        compose.setContent {
            SettingsSubPage(title = "云媒体", onBack = {}) {
                CloudMediaContent(
                    albums = listOf(
                        CloudMediaEntry("旅行", 12),
                        CloudMediaEntry("工作", 3),
                    ),
                    deleting = emptySet(),
                    onDelete = {},
                )
                Text("")
            }
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("settings_cloud_media.png"))
    }
}
