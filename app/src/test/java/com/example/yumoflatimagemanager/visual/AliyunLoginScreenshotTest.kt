package com.example.yumoflatimagemanager.visual

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController.LoginState
import com.example.yumoflatimagemanager.testutil.RoborazziMode
import com.example.yumoflatimagemanager.ui.screens.AliyunLoginContent
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 阿里云盘应用内登录页视觉基线（Item 388 第 4 步）：风险告知态、风控兜底态、失败显式展示态。
 * 纯状态渲染（不实例化 WebView），输入写死、无网络无时间因素。
 * 录制：`ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests '*AliyunLoginScreenshotTest'`。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp")
class AliyunLoginScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private fun host(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
            ) { content() }
        }
    }

    @Test
    fun `阿里云盘登录风险告知态基线`() {
        RoborazziMode
        host {
            AliyunLoginContent(
                state = LoginState.RiskWarning,
                onConfirmRisk = {},
                onRetryAuthorizeBrowser = {},
                onOpenOfficialPage = {},
                onQrFallback = {},
                onBack = {},
            )
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("aliyun_login_risk_warning.png"))
    }

    @Test
    fun `阿里云盘登录风控兜底态基线`() {
        RoborazziMode
        host {
            AliyunLoginContent(
                state = LoginState.RiskControlFallbackQr,
                onConfirmRisk = {},
                onRetryAuthorizeBrowser = {},
                onOpenOfficialPage = {},
                onQrFallback = {},
                onBack = {},
            )
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("aliyun_login_risk_fallback.png"))
    }

    @Test
    fun `阿里云盘登录失败态基线`() {
        RoborazziMode
        host {
            AliyunLoginContent(
                state = LoginState.Blocked("阿里云盘登录凭据保存失败，请重试。"),
                onConfirmRisk = {},
                onRetryAuthorizeBrowser = {},
                onOpenOfficialPage = {},
                onQrFallback = {},
                onBack = {},
            )
        }
        compose.onRoot().captureRoboImage(RoborazziMode.baselineFile("aliyun_login_blocked.png"))
    }
}
