package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController.LoginState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 阿里云盘登录页三态（风险告知 / 风控兜底 / 失败显式展示）的可见文案与按钮接线。 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class AliyunLoginContentTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `风险告知页显示风险文案且点击继续才触发确认`() {
        var confirmed = 0
        compose.setContent {
            AliyunLoginContent(
                state = LoginState.RiskWarning,
                onConfirmRisk = { confirmed++ },
                onRetryOfficialLogin = {},
                onBack = {},
            )
        }
        compose.waitForIdle()
        compose.onNodeWithTag("aliyun_login_risk_warning").assertIsDisplayed()
        compose.onNodeWithText(AliyunWebLoginController.RISK_WARNING_MESSAGE).assertIsDisplayed()
        assertEquals(0, confirmed)
        compose.onNodeWithTag("aliyun_login_confirm").performClick()
        assertEquals(1, confirmed)
    }

    @Test
    fun `风控兜底页显示官方 App 扫码提示且提供重试`() {
        var retried = 0
        compose.setContent {
            AliyunLoginContent(
                state = LoginState.RiskControlFallbackQr,
                onConfirmRisk = {},
                onRetryOfficialLogin = { retried++ },
                onBack = {},
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText(AliyunWebLoginController.QR_FALLBACK_MESSAGE).assertIsDisplayed()
        compose.onNodeWithTag("aliyun_login_retry").performClick()
        assertEquals(1, retried)
    }

    @Test
    fun `失败态显式显示原因且提供重试`() {
        var retried = 0
        compose.setContent {
            AliyunLoginContent(
                state = LoginState.Blocked("登录凭据保存失败，请重试。"),
                onConfirmRisk = {},
                onRetryOfficialLogin = { retried++ },
                onBack = {},
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText("登录未完成").assertIsDisplayed()
        compose.onNodeWithTag("aliyun_login_blocked_reason").assertIsDisplayed()
        compose.onNodeWithText("登录凭据保存失败，请重试。").assertIsDisplayed()
        compose.onNodeWithTag("aliyun_login_retry").performClick()
        assertEquals(1, retried)
    }
}
