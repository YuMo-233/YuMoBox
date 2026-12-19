package com.example.yumoflatimagemanager.ui.cloud

import com.example.yumoflatimagemanager.auth.AliyunWebLoginController
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController.LoginState
import com.example.yumoflatimagemanager.auth.CapturedAliyunTokens
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * 阿里云盘系统浏览器登录流程（Item 469 任务一）单测：协议勾选闸门、系统浏览器发起、
 * 自定义 scheme 回跳换码落库、退集分支、失败显式停在 Blocked。全部硬编码字面量、无网络。
 */
class AliyunLoginFlowTest {

    private val fakeTokens = CapturedAliyunTokens(
        refreshToken = "rt_code",
        accessToken = "at_code",
        expiresInSeconds = 7200L,
    )

    @Test
    fun `未勾选同意时不打开系统浏览器也不处理回跳`() = runBlocking {
        val launched = mutableListOf<String>()
        var exchanged = 0
        val flow = AliyunLoginFlow(
            persistAccount = { "acc-1" },
            codeExchange = { _, _ -> exchanged++; fakeTokens },
        )

        flow.onRedirect("aliyunlogin://oauth/callback?code=c1")

        assertThat(launched).isEmpty()
        assertThat(exchanged).isEqualTo(0)
        assertThat(flow.state).isEqualTo(LoginState.RiskWarning)
    }

    @Test
    fun `勾选同意后用系统浏览器打开官方 OAuth 授权页`() {
        val launched = mutableListOf<String>()
        val flow = AliyunLoginFlow(persistAccount = { "acc-1" })

        flow.confirmRisk { url -> launched += url }

        assertThat(launched).hasSize(1)
        val url = launched.single()
        assertThat(url).startsWith(AliyunWebLoginController.ALIYUN_OAUTH_AUTHORIZE_URL)
        assertThat(url).contains("response_type=code")
        assertThat(url).contains("client_id=25dzX3vbYqktVxyX")
        assertThat(url).contains("redirect_uri=")
        assertThat(flow.state).isEqualTo(LoginState.OpeningSystemBrowserLogin)
    }

    @Test
    fun `授权回跳用授权码换令牌并落库`() = runBlocking {
        val states = mutableListOf<LoginState>()
        val linked = mutableListOf<String>()
        val flow = AliyunLoginFlow(
            persistAccount = { "acc-1" },
            onStateChanged = { states += it },
            onAccountLinked = { linked += it },
            codeExchange = { code, redirectUri ->
                assertThat(code).isEqualTo("c1")
                assertThat(redirectUri).isEqualTo(AliyunWebLoginController.ALIYUN_OAUTH_REDIRECT_URI)
                fakeTokens
            },
        )
        flow.confirmRisk { }
        val state = flow.controller.currentRedirectState

        flow.onRedirect("aliyunlogin://oauth/callback?code=c1&state=" + state)

        assertThat(linked).containsExactly("acc-1")
        assertThat(states.last()).isEqualTo(LoginState.TokenCaptured)
    }

    @Test
    fun `非授权回调不处理也不换码`() = runBlocking {
        var exchanged = 0
        val flow = AliyunLoginFlow(
            persistAccount = { "acc-1" },
            codeExchange = { _, _ -> exchanged++; fakeTokens },
        )
        flow.confirmRisk { }

        flow.onRedirect("https://www.alipan.com/")

        assertThat(exchanged).isEqualTo(0)
        assertThat(flow.state).isEqualTo(LoginState.OpeningSystemBrowserLogin)
    }

    @Test
    fun `授权码换令牌失败显式停在 Blocked`() = runBlocking {
        val errors = mutableListOf<String>()
        val flow = AliyunLoginFlow(
            persistAccount = { "acc-1" },
            onError = { errors += it },
            codeExchange = { _, _ -> null },
        )
        flow.confirmRisk { }

        flow.onRedirect("aliyunlogin://oauth/callback?code=c1")

        assertThat(flow.state).isInstanceOf(LoginState.Blocked::class.java)
        assertThat(errors).isNotEmpty()
    }

    @Test
    fun `state 校验失败显式停在 Blocked`() = runBlocking {
        val flow = AliyunLoginFlow(
            persistAccount = { "acc-1" },
            codeExchange = { _, _ -> fakeTokens },
        )
        flow.confirmRisk { }

        flow.onRedirect("aliyunlogin://oauth/callback?code=c1&state=forged")

        assertThat(flow.state).isInstanceOf(LoginState.Blocked::class.java)
    }

    @Test
    fun `系统浏览器打不开切到官方登录页退集`() {
        val flow = AliyunLoginFlow(persistAccount = { "acc-1" })
        flow.confirmRisk { }

        flow.onAuthorizeFailed("no browser")

        assertThat(flow.state).isInstanceOf(LoginState.SystemBrowserFallback::class.java)
        assertThat((flow.state as LoginState.SystemBrowserFallback).reason).isEqualTo("no browser")
    }

    @Test
    fun `风控只停在扫码兜底`() {
        val flow = AliyunLoginFlow(persistAccount = { "acc-1" })
        flow.confirmRisk { }

        flow.onQrFallback()

        assertThat(flow.state).isEqualTo(LoginState.RiskControlFallbackQr)
    }

    @Test
    fun `落库失败停在 Blocked 并上报`() = runBlocking {
        val errors = mutableListOf<String>()
        var linked = 0
        val flow = AliyunLoginFlow(
            persistAccount = { null },
            onAccountLinked = { linked++ },
            onError = { errors += it },
            codeExchange = { _, _ -> fakeTokens },
        )
        flow.confirmRisk { }

        flow.onRedirect("aliyunlogin://oauth/callback?code=c1")

        assertThat(flow.state).isInstanceOf(LoginState.Blocked::class.java)
        assertThat((flow.state as LoginState.Blocked).reason).isEqualTo(AliyunLoginFlow.SAVE_FAILED_MESSAGE)
        assertThat(errors).containsExactly(AliyunLoginFlow.SAVE_FAILED_MESSAGE)
        assertThat(linked).isEqualTo(0)
    }

    @Test
    fun `显式拦截也停在 Blocked 并上报原因`() {
        val errors = mutableListOf<String>()
        val flow = AliyunLoginFlow(persistAccount = { "acc-1" }, onError = { errors += it })
        flow.confirmRisk { }

        flow.block("无法读取登录状态")

        assertThat(flow.state).isInstanceOf(LoginState.Blocked::class.java)
        assertThat((flow.state as LoginState.Blocked).reason).isEqualTo("无法读取登录状态")
        assertThat(errors).containsExactly("无法读取登录状态")
    }
}
