package com.example.yumoflatimagemanager.visual

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.example.yumoflatimagemanager.testutil.RoborazziMode
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.ui.components.AppNoticeBarHost
import com.example.yumoflatimagemanager.ui.screens.UpdateScreenContent
import com.example.yumoflatimagemanager.update.ReleaseInfo
import com.example.yumoflatimagemanager.update.UpdateDownloadController
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 更新提示条 + 更新页截图基线（Item 357 验收第 2 条）。
 * 提示条直接渲染全应用唯一的 [AppNoticeBarHost]，与「撤回」提示同位置同形状，
 * 只有文案和动作按钮不同；更新页渲染纯展示层，下载进度条为 Item 358 的占位实现。
 * 录制：ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests "*UpdateVisualTest*"
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp-xxhdpi")
class UpdateVisualTest {

    @get:Rule
    val compose = createComposeRule()

    private fun release(version: String, notes: String): ReleaseInfo = ReleaseInfo(
        version = version,
        tag = "v" + version,
        title = "YuMoBox " + version,
        notes = notes,
        publishedAt = "2025-02-01T00:00:00Z",
        prerelease = false,
        htmlUrl = "https://github.com/YuMo-233/YuMoBox/releases/tag/v" + version,
        apkUrl = "https://github.com/YuMo-233/YuMoBox/releases/download/v" + version + "/app-release.apk",
        apkName = "app-release.apk",
        apkSizeBytes = 18_432_000L
    )

    @Test
    fun `更新提示条与撤回同形基线`() {
        // 提示条有入场动画与 5 秒自动消失：手动推时钟到「入场结束、尚未消失」的固定一帧，
        // 否则不同机器/不同运行会录到动画中间态，基线抖动（实测 CI 一次红一次绿）。
        compose.mainClock.autoAdvance = false
        AppMessageBus.showAction(
            text = "有新版本 1.2.0",
            actionLabel = "查看",
            opToken = "update-check"
        ) {}
        compose.setContent {
            MaterialTheme {
                val notice by AppMessageBus.notice.collectAsState()
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    AppNoticeBarHost(
                        notice = notice,
                        onTimeout = {},
                        onUserDismiss = {},
                        onAction = {}
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000L)
        compose.mainClock.advanceTimeByFrame()
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("update_notice_bar.png"))
        AppMessageBus.dismiss()
    }

    @Test
    fun `更新页含下载进度基线`() {
        val releases = listOf(
            release(
                "1.2.0",
                "## 新增\n- 应用内更新：检查新版本、查看更新日志、下载安装\n- 标签批量去重\n\n## 修复\n- 云同步偶发漏图"
            ),
            release("1.1.7", "- 修复横屏切换时网格列数错乱"),
            release("1.1.6", "- 相册封面支持视频首帧")
        )
        compose.setContent {
            MaterialTheme {
                UpdateScreenContent(
                    currentVersion = "1.1.7",
                    releases = releases,
                    loading = false,
                    errorMessage = null,
                    downloadState = UpdateDownloadController.State.Downloading(
                        bytes = 7_340_000L,
                        total = 18_432_000L
                    ),
                    onBack = {},
                    onRefresh = {},
                    onDownload = {},
                    onPause = {},
                    onResume = {},
                    onCancel = {},
                    onInstall = {}
                )
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("update_screen_downloading.png"))
    }
}
