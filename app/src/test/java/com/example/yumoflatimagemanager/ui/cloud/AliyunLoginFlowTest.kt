package com.example.yumoflatimagemanager.ui.cloud

import com.example.yumoflatimagemanager.auth.AliyunWebLoginController
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController.LoginState
import com.example.yumoflatimagemanager.auth.CapturedAliyunTokens
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 阿里云盘应用内登录流程（Item 388 第 4 步）：风险确认后才开官方网页、拿到 refresh_token 落库、
 * 风控只到兜底提示、失败显式停在 Blocked。纯 JVM，不碰 WebView / SQLite。
 */
class AliyunLoginFlowTest {

    private val localStorageJson =
        """{"token":"{"refresh_token":"rt_from_ls","access_token":"at_from_ls","expires_in":7200}"}"""

    @Test
    fun `确认风险前不加载官方网页也不响应网页回调`() {
        val loaded = mutableListOf<String>()
        val persisted = mutableListOf<CapturedAliyunTokens>()
        val flow = AliyunLoginFlow(persistAccount = { tokens -> persisted += tokens; "acc-1" })

        assertThat(flow.state).isInstanceOf(LoginState.RiskWarning::class.java)
        assertThat(loaded).isEmpty()

        // 未确认前网页回调先到：不探测、不落库、状态仍停在风险告知
        flow.onPageFinished("https://www.alipan.com/sign/in") { _, cb -> cb(localStorageJson) }
        assertThat(flow.state).isInstanceOf(LoginState.RiskWarning::class.java)
        assertThat(persisted).isEmpty()

        flow.confirmRisk { loaded += it }
        assertThat(loaded).containsExactly(AliyunWebLoginController.OFFICIAL_LOGIN_ENTRY_URL)
        assertThat(flow.state).isEqualTo(LoginState.LoadingOfficialLogin)
    }

    @Test
    fun `确认后拿到 refresh_token 落库并通知账号`() {
        var saved: CapturedAliyunTokens? = null
        var linked: String? = null
        val states = mutableListOf<LoginState>()
        val flow = AliyunLoginFlow(
            persistAccount = { tokens -> saved = tokens; "acc-aliyun" },
            onStateChanged = { states += it },
            onAccountLinked = { linked = it },
        )
        flow.confirmRisk { }
        flow.onPageFinished("https://www.alipan.com/sign/in") { _, cb -> cb(localStorageJson) }

        assertThat(saved?.refreshToken).isEqualTo("rt_from_ls")
        assertThat(saved?.accessToken).isEqualTo("at_from_ls")
        assertThat(linked).isEqualTo("acc-aliyun")
        assertThat(states.last()).isEqualTo(LoginState.TokenCaptured)
    }

    @Test
    fun `风控命中只停在扫码兜底提示且不落库`() {
        var persisted = 0
        val flow = AliyunLoginFlow(persistAccount = { persisted++; "acc-1" })
        flow.confirmRisk { }
        flow.onPageStarted("https://passport.alipan.com/captcha/index.htm?token=abc")

        assertThat(flow.state).isEqualTo(LoginState.RiskControlFallbackQr)
        assertThat(AliyunWebLoginController.QR_FALLBACK_MESSAGE).contains("需用官方阿里云盘 App 扫码")
        assertThat(persisted).isEqualTo(0)

        // 重试入口重新加载官方网页，仍走默认网页登录
        val loaded = mutableListOf<String>()
        flow.retryOfficialLogin { loaded += it }
        assertThat(flow.state).isEqualTo(LoginState.LoadingOfficialLogin)
        assertThat(loaded).containsExactly(AliyunWebLoginController.OFFICIAL_LOGIN_ENTRY_URL)
    }

    @Test
    fun `落库失败显式停在 Blocked 并给出原因`() {
        val errors = mutableListOf<String>()
        var linked = 0
        val flow = AliyunLoginFlow(
            persistAccount = { null },
            onAccountLinked = { linked++ },
            onError = { errors += it },
        )
        flow.confirmRisk { }
        flow.onPageFinished("https://www.alipan.com/sign/in") { _, cb -> cb(localStorageJson) }

        val state = flow.state
        assertThat(state).isInstanceOf(LoginState.Blocked::class.java)
        assertThat((state as LoginState.Blocked).reason).isEqualTo(AliyunLoginFlow.SAVE_FAILED_MESSAGE)
        assertThat(errors).containsExactly(AliyunLoginFlow.SAVE_FAILED_MESSAGE)
        assertThat(linked).isEqualTo(0)
    }

    @Test
    fun `显式拦截也停在 Blocked 并上报原因`() {
        val errors = mutableListOf<String>()
        val flow = AliyunLoginFlow(persistAccount = { "acc-1" }, onError = { errors += it })
        flow.confirmRisk { }
        flow.block("无法读取登录状态")

        val state = flow.state
        assertThat(state).isInstanceOf(LoginState.Blocked::class.java)
        assertThat((state as LoginState.Blocked).reason).isEqualTo("无法读取登录状态")
        assertThat(errors).containsExactly("无法读取登录状态")
    }
}
