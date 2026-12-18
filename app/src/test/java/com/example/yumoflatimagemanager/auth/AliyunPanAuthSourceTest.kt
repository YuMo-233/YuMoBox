package com.example.yumoflatimagemanager.auth

import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * AliyunPanAuthSource 测试：假令牌端点/假令牌库/可控时钟，覆盖取令牌、刷新轮换落盘、
 * 失效/临时失败、健康状态迁移、登录回调与网页登录 token 提取/风控兜底。全部硬编码字面量。
 */
class AliyunPanAuthSourceTest {

    @Test
    fun getAccessToken_returnsCachedToken_whenNotExpired() = runBlocking {
        val store = FakeTokenStore(
            AliyunStoredCredentials(refreshToken = "rt_1", accessToken = "at_cached", accessExpiresAtMillis = 2_000_000L)
        )
        val endpoint = FakeEndpoint()
        val source = AliyunPanAuthSource(tokenStore = store, endpoint = endpoint, clock = { 1_000_000L })

        val token = source.getAccessToken()

        assertThat(token).isEqualTo("at_cached")
        assertThat(endpoint.calls).isEmpty()
        assertThat(source.health).isEqualTo(CloudAuthSource.Health.AVAILABLE)
    }

    @Test
    fun refresh_rotatesRefreshToken_andPersistsNewValue() = runBlocking {
        val store = FakeTokenStore(AliyunStoredCredentials(refreshToken = "rt_old", accessToken = "", accessExpiresAtMillis = 0L))
        val endpoint = FakeEndpoint(
            mutableListOf(
                AliyunTokenEndpointResult.Success(
                    accessToken = "at_new",
                    refreshToken = "rt_new",
                    expiresInSeconds = 7200L
                )
            )
        )
        val source = AliyunPanAuthSource(tokenStore = store, endpoint = endpoint, clock = { 1_000_000L })

        val result = source.refresh()

        assertThat(result).isInstanceOf(CloudAuthSource.RefreshResult.Success::class.java)
        val success = result as CloudAuthSource.RefreshResult.Success
        assertThat(success.accessToken).isEqualTo("at_new")
        assertThat(success.expiresAtMillis).isEqualTo(1_000_000L + 7200L * 1000L)
        assertThat(store.saved.last().refreshToken).isEqualTo("rt_new")
        assertThat(store.saved.last().accessToken).isEqualTo("at_new")
        assertThat(source.health).isEqualTo(CloudAuthSource.Health.AVAILABLE)
        assertThat(source.prompt().action).isEqualTo(AliyunRecoveryAction.AUTO_REFRESH)
    }

    @Test
    fun refresh_returnsNeedsReauth_clearsStore_andMarksInvalidPendingRescan() = runBlocking {
        val store = FakeTokenStore(AliyunStoredCredentials(refreshToken = "rt_bad", accessToken = "at_old", accessExpiresAtMillis = 0L))
        val endpoint = FakeEndpoint(mutableListOf(AliyunTokenEndpointResult.NeedsReauth("invalid_grant")))
        val source = AliyunPanAuthSource(tokenStore = store, endpoint = endpoint, clock = { 5_000L })

        val result = source.refresh()

        assertThat(result).isEqualTo(CloudAuthSource.RefreshResult.NeedsReauth)
        assertThat(store.clearedCount).isEqualTo(1)
        assertThat(store.load()).isNull()
        assertThat(source.health).isEqualTo(CloudAuthSource.Health.INVALID_PENDING_RESCAN)
        assertThat(source.getAccessToken()).isNull()
        assertThat(source.prompt().action).isEqualTo(AliyunRecoveryAction.MANUAL_REFRESH)
    }

    @Test
    fun transientFailure_entersCooldown_thenRecoversAfterCooldown() = runBlocking {
        var now = 10_000L
        val store = FakeTokenStore(AliyunStoredCredentials(refreshToken = "rt_1", accessToken = "", accessExpiresAtMillis = 0L))
        val endpoint = FakeEndpoint(
            mutableListOf(
                AliyunTokenEndpointResult.TransientFailure("network"),
                AliyunTokenEndpointResult.Success(accessToken = "at_after", refreshToken = "rt_2", expiresInSeconds = 7200L)
            )
        )
        val source = AliyunPanAuthSource(tokenStore = store, endpoint = endpoint, clock = { now }, cooldownMillis = 30_000L)

        val fail = source.refresh()
        assertThat(fail).isInstanceOf(CloudAuthSource.RefreshResult.TransientFailure::class.java)
        assertThat(source.health).isEqualTo(CloudAuthSource.Health.COOLDOWN)
        assertThat(source.prompt().action).isEqualTo(AliyunRecoveryAction.WAIT_RETRY)
        // 冷却中不再打端点，也不返回旧/新 token。
        assertThat(source.getAccessToken()).isNull()
        assertThat(endpoint.calls).isEqualTo(listOf("rt_1"))

        now = 41_000L
        val ok = source.refresh()
        assertThat(ok).isInstanceOf(CloudAuthSource.RefreshResult.Success::class.java)
        assertThat(source.health).isEqualTo(CloudAuthSource.Health.AVAILABLE)
        assertThat(store.saved.last().refreshToken).isEqualTo("rt_2")
        assertThat(endpoint.calls).isEqualTo(listOf("rt_1", "rt_1"))
    }

    @Test
    fun loginCaptured_savesRefreshToken_andResetsInvalidState() = runBlocking {
        val store = FakeTokenStore()
        val endpoint = FakeEndpoint(mutableListOf(AliyunTokenEndpointResult.NeedsReauth("invalid_grant")))
        val source = AliyunPanAuthSource(tokenStore = store, endpoint = endpoint, clock = { 1_000L })

        // 先制造失效状态。
        store.save(AliyunStoredCredentials(refreshToken = "rt_bad", accessToken = "", accessExpiresAtMillis = 0L))
        source.refresh()
        assertThat(source.health).isEqualTo(CloudAuthSource.Health.INVALID_PENDING_RESCAN)

        val accepted = source.onLoginCaptured(CapturedAliyunTokens(refreshToken = "rt_login", accessToken = "at_login", expiresInSeconds = 7200L))

        assertThat(accepted).isTrue()
        assertThat(source.health).isEqualTo(CloudAuthSource.Health.AVAILABLE)
        assertThat(source.getAccessToken()).isEqualTo("at_login")
        assertThat(store.saved.last().refreshToken).isEqualTo("rt_login")
    }

    @Test
    fun webLogin_extractsRefreshTokenFromLocalStorage_andAccepts() {
        val states = mutableListOf<AliyunWebLoginController.LoginState>()
        val captured = mutableListOf<CapturedAliyunTokens>()
        val errors = mutableListOf<String>()
        val controller = AliyunWebLoginController(
            onStateChanged = { states += it },
            onTokenCaptured = { captured += it },
            onError = { errors += it }
        )

        controller.startOfficialLogin { }
        controller.onPageFinished("https://www.alipan.com/sign/in") { _, cb ->
            cb("""{"token":"{"refresh_token":"rt_from_ls","access_token":"at_from_ls","expires_in":7200}"}""")
        }

        assertThat(captured).hasSize(1)
        assertThat(captured[0].refreshToken).isEqualTo("rt_from_ls")
        assertThat(captured[0].accessToken).isEqualTo("at_from_ls")
        assertThat(states.last()).isEqualTo(AliyunWebLoginController.LoginState.TokenCaptured)
        assertThat(errors).isEmpty()
    }

    @Test
    fun webLogin_riskControlSwitchesToQrFallback_notDefault() {
        val states = mutableListOf<AliyunWebLoginController.LoginState>()
        val controller = AliyunWebLoginController(
            onStateChanged = { states += it },
            onTokenCaptured = { },
            onError = { }
        )

        controller.startOfficialLogin { }
        // 官方账号密码登录页本身不是风控：默认路径必须留在应用内输账号密码。
        controller.onPageStarted("https://passport.alipan.com/mini_login.htm?lang=zh_cn&appName=aliyun_drive")

        assertThat(states).contains(AliyunWebLoginController.LoginState.LoadingOfficialLogin)
        assertThat(states).doesNotContain(AliyunWebLoginController.LoginState.RiskControlFallbackQr)

        // 只有真风控页（官方强制验证）才切到扫码兜底提示。
        controller.onPageStarted("https://passport.alipan.com/captcha/index.htm?token=abc")

        assertThat(states.last()).isEqualTo(AliyunWebLoginController.LoginState.RiskControlFallbackQr)
        assertThat(AliyunWebLoginController.QR_FALLBACK_MESSAGE).contains("需用官方阿里云盘 App 扫码")
        assertThat(AliyunWebLoginController.RISK_WARNING_MESSAGE).contains("封禁")
        assertThat(AliyunPanAuthSource.RISK_WARNING).contains("封号")
        assertThat(AliyunPanAuthSource.RISK_WARNING).contains("隐私")
    }

    @Test
    fun extractor_readsRefreshTokenFromUrl_andRejectsMissing() {
        val hit = AliyunRefreshTokenExtractor.extractFromUrl(
            "https://www.alipan.com/sign/callback?refresh_token=rt_url&access_token=at_url&expires_in=7200"
        )
        val miss = AliyunRefreshTokenExtractor.extractFromUrl("https://www.alipan.com/sign/in")

        assertThat(hit).isNotNull()
        assertThat(hit?.refreshToken).isEqualTo("rt_url")
        assertThat(hit?.accessToken).isEqualTo("at_url")
        assertThat(miss).isNull()
    }

    @Test
    fun prompt_messages_areExplicit_andContainRiskWarning() {
        val available = AliyunPanAuthSource(tokenStore = FakeTokenStore(AliyunStoredCredentials("rt", "at", 9_999_999L)), endpoint = FakeEndpoint(), clock = { 1L })
        val cooldown = AliyunPanAuthSource(tokenStore = FakeTokenStore(AliyunStoredCredentials("rt", "", 0L)), endpoint = FakeEndpoint(mutableListOf(AliyunTokenEndpointResult.TransientFailure("io"))), clock = { 1L }, cooldownMillis = 30_000L)
        runBlocking { cooldown.refresh() }
        val invalid = AliyunPanAuthSource(tokenStore = FakeTokenStore(AliyunStoredCredentials("rt", "", 0L)), endpoint = FakeEndpoint(mutableListOf(AliyunTokenEndpointResult.NeedsReauth("bad"))), clock = { 1L })
        runBlocking { invalid.refresh() }

        assertThat(available.prompt().message).contains("自动刷新")
        assertThat(cooldown.prompt().message).contains("等待")
        assertThat(invalid.prompt().message).contains("手动重新刷新")
        assertThat(AliyunPanAuthSource.RISK_WARNING).contains("封号")
        assertThat(AliyunPanAuthSource.RISK_WARNING).contains("隐私")
    }

    private class FakeTokenStore(initial: AliyunStoredCredentials? = null) : AliyunTokenStore {
        private var current: AliyunStoredCredentials? = initial
        val saved = mutableListOf<AliyunStoredCredentials>()
        var clearedCount: Int = 0

        override fun load(): AliyunStoredCredentials? = current

        override fun save(credentials: AliyunStoredCredentials): Boolean {
            current = credentials
            saved += credentials
            return true
        }

        override fun clear(): Boolean {
            current = null
            clearedCount += 1
            return true
        }
    }

    private class FakeEndpoint(
        private val results: MutableList<AliyunTokenEndpointResult> = mutableListOf()
    ) : AliyunTokenEndpoint {
        val calls = mutableListOf<String>()
        override suspend fun refresh(refreshToken: String): AliyunTokenEndpointResult {
            calls += refreshToken
            return if (results.isEmpty()) AliyunTokenEndpointResult.TransientFailure("no_stub") else results.removeAt(0)
        }
    }
}
