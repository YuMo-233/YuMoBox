package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController.LoginState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 阿里云盘登录页各状态（协议勾选 / 退集 / 风控兜底 / 失败）的可见文案与按钮接线。 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class AliyunLoginContentTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `协议未勾选时开始登录不可用`() {
        var confirmed = 0
        compose.setContent {
            AliyunLoginContent(
                state = LoginState.RiskWarning,
                onConfirmRisk = { confirmed++ },
                onRetryAuthorizeBrowser = {},
                onOpenOfficialPage = {},
                onQrFallback = {},
                onBack = {},
            )
        }
        compose.waitForIdle()
        compose.onNodeWithTag(ALIYUN_LOGIN_AGREE_CHECKBOX_TAG).assertIsDisplayed()
        compose.onNodeWithText(AliyunWebLoginController.AGREEMENT_PREFIX).assertIsDisplayed()
        // 默认折叠：长文不可见，书名号标题本身就是可点入口。
        compose.onNodeWithTag(ALIYUN_LOGIN_AGREEMENT_TITLE_TAG).assertIsDisplayed()
        compose.onNodeWithText(AliyunWebLoginController.AGREEMENT_TEXT).assertDoesNotExist()
        compose.onNodeWithText("开始登录").assertIsNotEnabled()
        // 未勾选点确认不生效。
        compose.onNodeWithText("开始登录").performClick()
        assertEquals(0, confirmed)
        // 勾选后按钮可用，再点才触发确认。
        compose.onNodeWithTag(ALIYUN_LOGIN_AGREE_CHECKBOX_TAG).performClick()
        compose.onNodeWithText("开始登录").assertIsEnabled()
        compose.onNodeWithText("开始登录").performClick()
        assertEquals(1, confirmed)
    }

    @Test
    fun `展开协议详情后长文可见`() {
        compose.setContent {
            AliyunLoginContent(
                state = LoginState.RiskWarning,
                onConfirmRisk = {},
                onRetryAuthorizeBrowser = {},
                onOpenOfficialPage = {},
                onQrFallback = {},
                onBack = {},
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText(AliyunWebLoginController.AGREEMENT_TEXT).assertDoesNotExist()
        // 点书名号那段文字展开详情的具体文案，而不是点独立按钮。
        compose.onNodeWithText(AliyunWebLoginController.AGREEMENT_TITLE).performClick()
        compose.onNodeWithText(AliyunWebLoginController.AGREEMENT_TEXT).assertIsDisplayed()
        // 再点同一段可收起。
        compose.onNodeWithText(AliyunWebLoginController.AGREEMENT_TITLE).performClick()
        compose.onNodeWithText(AliyunWebLoginController.AGREEMENT_TEXT).assertDoesNotExist()
    }

    @Test
    fun `退集态提供官方登录页与扫码入口`() {
        var opened = 0
        var qr = 0
        compose.setContent {
            AliyunLoginContent(
                state = LoginState.SystemBrowserFallback("no browser"),
                onConfirmRisk = {},
                onRetryAuthorizeBrowser = {},
                onOpenOfficialPage = { opened++ },
                onQrFallback = { qr++ },
                onBack = {},
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText("原因：no browser").assertIsDisplayed()
        compose.onNodeWithText("用系统浏览器打开官方登录页").performClick()
        assertEquals(1, opened)
        compose.onNodeWithText("改用官方 App 扫码登录").performClick()
        assertEquals(1, qr)
    }

    @Test
    fun `风控兜底页显示官方 App 扫码提示且提供重试`() {
        var retried = 0
        compose.setContent {
            AliyunLoginContent(
                state = LoginState.RiskControlFallbackQr,
                onConfirmRisk = {},
                onRetryAuthorizeBrowser = { retried++ },
                onOpenOfficialPage = {},
                onQrFallback = {},
                onBack = {},
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText(AliyunWebLoginController.QR_FALLBACK_MESSAGE).assertIsDisplayed()
        compose.onNodeWithText("重试系统浏览器登录").performClick()
        assertEquals(1, retried)
    }

    @Test
    fun `失败态显式显示原因且提供重试`() {
        var retried = 0
        compose.setContent {
            AliyunLoginContent(
                state = LoginState.Blocked("登录凭据保存失败，请重试。"),
                onConfirmRisk = {},
                onRetryAuthorizeBrowser = { retried++ },
                onOpenOfficialPage = {},
                onQrFallback = {},
                onBack = {},
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText("无法完成阿里云盘登录").assertIsDisplayed()
        compose.onNodeWithText("登录凭据保存失败，请重试。").assertIsDisplayed()
        compose.onNodeWithText("重试系统浏览器登录").performClick()
        assertEquals(1, retried)
    }

    @Test
    fun `嵌套在垂直滚动外壳里也能正常测量不崩`() {
        compose.setContent {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
            ) {
                AliyunLoginContent(
                    state = LoginState.RiskWarning,
                    onConfirmRisk = {},
                    onRetryAuthorizeBrowser = {},
                    onOpenOfficialPage = {},
                    onQrFallback = {},
                    onBack = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(ALIYUN_LOGIN_AGREE_CHECKBOX_TAG).assertIsDisplayed()
    }
}
