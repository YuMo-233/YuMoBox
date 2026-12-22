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
        val source = AliyunPanAuthSource(tokenStore = store, endpoints = singleEndpoint(endpoint), clock = { 1_000_000L })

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
        val source = AliyunPanAuthSource(tokenStore = store, endpoints = singleEndpoint(endpoint), clock = { 1_000_000L })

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
        val source = AliyunPanAuthSource(tokenStore = store, endpoints = singleEndpoint(endpoint), clock = { 5_000L })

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
        val source = AliyunPanAuthSource(tokenStore = store, endpoints = singleEndpoint(endpoint), clock = { now }, cooldownMillis = 30_000L)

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
        val source = AliyunPanAuthSource(tokenStore = store, endpoints = singleEndpoint(endpoint), clock = { 1_000L })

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
    fun systemBrowserLogin_buildsOfficialAuthorizeUrl_andExchangesCode() = runBlocking {
        val states = mutableListOf<AliyunWebLoginController.LoginState>()
        val captured = mutableListOf<CapturedAliyunTokens>()
        val errors = mutableListOf<String>()
        val controller = AliyunWebLoginController(
            onStateChanged = { states += it },
            onTokenCaptured = { captured += it },
            onError = { errors += it },
            codeExchange = { code, redirectUri ->
                assertThat(code).isEqualTo("code_from_browser")
                assertThat(redirectUri).isEqualTo(AliyunWebLoginController.ALIYUN_OAUTH_REDIRECT_URI)
                CapturedAliyunTokens(refreshToken = "rt_code", accessToken = "at_code", expiresInSeconds = 7200L)
            },
            stateProvider = { "state-fixed" },
        )

        val launched = mutableListOf<String>()
        controller.startSystemBrowserLogin { launched += it }

        assertThat(launched).hasSize(1)
        val url = launched.single()
        assertThat(url).startsWith(AliyunWebLoginController.ALIYUN_OAUTH_AUTHORIZE_URL)
        assertThat(url).contains("client_id=" + ALIYUN_WEB_CLIENT_ID)
        assertThat(url).contains("response_type=code")
        assertThat(url).contains("state=state-fixed")
        assertThat(states).contains(AliyunWebLoginController.LoginState.OpeningSystemBrowserLogin)

        controller.handleRedirect("aliyunlogin://oauth/callback?code=code_from_browser&state=state-fixed")

        assertThat(captured).hasSize(1)
        assertThat(captured[0].refreshToken).isEqualTo("rt_code")
        assertThat(captured[0].accessToken).isEqualTo("at_code")
        assertThat(states.last()).isEqualTo(AliyunWebLoginController.LoginState.TokenCaptured)
        assertThat(errors).isEmpty()
    }

    @Test
    fun systemBrowserLoginLaunchFailure_switchesToOfficialPageFallback() {
        val states = mutableListOf<AliyunWebLoginController.LoginState>()
        val controller = AliyunWebLoginController(
            onStateChanged = { states += it },
            onTokenCaptured = { },
            onError = { }
        )

        controller.startSystemBrowserLogin { }
        // 正常授权页打开时不走退集。
        assertThat(states.none { it is AliyunWebLoginController.LoginState.SystemBrowserFallback }).isTrue()

        controller.onBrowserLaunchFailed("no browser")

        assertThat(states.last()).isInstanceOf(AliyunWebLoginController.LoginState.SystemBrowserFallback::class.java)
        assertThat((states.last() as AliyunWebLoginController.LoginState.SystemBrowserFallback).reason)
            .isEqualTo("no browser")
        assertThat(AliyunWebLoginController.QR_FALLBACK_MESSAGE).contains("需用官方阿里云盘 App 扫码")
        assertThat(AliyunWebLoginController.RISK_WARNING_MESSAGE).contains("服务条款")
        assertThat(AliyunPanAuthSource.RISK_WARNING).contains("服务条款")
        assertThat(AliyunPanAuthSource.RISK_WARNING).contains("服务条款")
    }

    @Test
    fun systemBrowserLogin_redirectWithoutCode_isIgnored_andNoToken() = runBlocking {
        val captured = mutableListOf<CapturedAliyunTokens>()
        val controller = AliyunWebLoginController(
            onStateChanged = { },
            onTokenCaptured = { captured += it },
            onError = { }
        )
        controller.startSystemBrowserLogin { }

        controller.handleRedirect("aliyunlogin://oauth/callback?error=access_denied")

        assertThat(captured).isEmpty()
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
        val available = AliyunPanAuthSource(tokenStore = FakeTokenStore(AliyunStoredCredentials("rt", "at", 9_999_999L)), endpoints = singleEndpoint(FakeEndpoint()), clock = { 1L })
        val cooldown = AliyunPanAuthSource(tokenStore = FakeTokenStore(AliyunStoredCredentials("rt", "", 0L)), endpoints = singleEndpoint(FakeEndpoint(mutableListOf(AliyunTokenEndpointResult.TransientFailure("io")))), clock = { 1L }, cooldownMillis = 30_000L)
        runBlocking { cooldown.refresh() }
        val invalid = AliyunPanAuthSource(tokenStore = FakeTokenStore(AliyunStoredCredentials("rt", "", 0L)), endpoints = singleEndpoint(FakeEndpoint(mutableListOf(AliyunTokenEndpointResult.NeedsReauth("bad")))), clock = { 1L })
        runBlocking { invalid.refresh() }

        assertThat(available.prompt().message).contains("自动刷新")
        assertThat(cooldown.prompt().message).contains("等待")
        assertThat(invalid.prompt().message).contains("手动重新刷新")
        assertThat(AliyunPanAuthSource.RISK_WARNING).contains("服务条款")
        assertThat(AliyunPanAuthSource.RISK_WARNING).contains("服务条款")
    }

    private fun singleEndpoint(
        endpoint: AliyunTokenEndpoint,
        id: String = "test",
        priority: Int = 0
    ): List<AliyunEndpointSpec> =
        listOf(AliyunEndpointSpec(id = id, endpoint = endpoint, priority = priority))

    private fun successResult(accessToken: String, refreshToken: String = "rt_next"): AliyunTokenEndpointResult =
        AliyunTokenEndpointResult.Success(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresInSeconds = 7200L
        )

    @Test
    fun priority_picksHighestPriorityEndpoint_andExposesIt() = runBlocking {
        val low = FakeEndpoint(mutableListOf(successResult("at_low")))
        val high = FakeEndpoint(mutableListOf(successResult("at_high")))
        val source = AliyunPanAuthSource(
            tokenStore = FakeTokenStore(AliyunStoredCredentials("rt", "", 0L)),
            endpoints = listOf(
                AliyunEndpointSpec(id = "user_relay", endpoint = low, priority = 10),
                AliyunEndpointSpec(id = "official", endpoint = high, priority = 0)
            ),
            clock = { 1_000L }
        )

        val result = source.refresh()

        assertThat(result).isInstanceOf(CloudAuthSource.RefreshResult.Success::class.java)
        assertThat((result as CloudAuthSource.RefreshResult.Success).accessToken).isEqualTo("at_high")
        assertThat(high.calls).hasSize(1)
        assertThat(low.calls).isEmpty()
        assertThat(source.currentEndpointId).isEqualTo("official")
        assertThat(source.prompt().endpointId).isEqualTo("official")
        assertThat(source.prompt().message).contains("official")
    }

    @Test
    fun transientFailure_switchesToNextHealthyEndpoint_andSaysWhichEndpoint() = runBlocking {
        val official = FakeEndpoint(mutableListOf(AliyunTokenEndpointResult.TransientFailure("network")))
        val relay = FakeEndpoint(mutableListOf(successResult("at_relay")))
        val source = AliyunPanAuthSource(
            tokenStore = FakeTokenStore(AliyunStoredCredentials("rt", "", 0L)),
            endpoints = listOf(
                AliyunEndpointSpec(id = "official", endpoint = official, priority = 0),
                AliyunEndpointSpec(id = "relay", endpoint = relay, priority = 1)
            ),
            clock = { 1_000L }
        )

        val result = source.refresh()

        assertThat(result).isInstanceOf(CloudAuthSource.RefreshResult.Success::class.java)
        assertThat((result as CloudAuthSource.RefreshResult.Success).accessToken).isEqualTo("at_relay")
        assertThat(official.calls).hasSize(1)
        assertThat(relay.calls).hasSize(1)
        assertThat(source.health).isEqualTo(CloudAuthSource.Health.AVAILABLE)
        assertThat(source.currentEndpointId).isEqualTo("relay")
        assertThat(source.prompt().endpointId).isEqualTo("relay")
        assertThat(source.prompt().message).contains("relay")
    }

    @Test
    fun needsReauth_switchesToNextHealthyEndpoint() = runBlocking {
        val official = FakeEndpoint(mutableListOf(AliyunTokenEndpointResult.NeedsReauth("invalid_grant")))
        val relay = FakeEndpoint(mutableListOf(successResult("at_relay")))
        val source = AliyunPanAuthSource(
            tokenStore = FakeTokenStore(AliyunStoredCredentials("rt", "", 0L)),
            endpoints = listOf(
                AliyunEndpointSpec(id = "official", endpoint = official, priority = 0),
                AliyunEndpointSpec(id = "relay", endpoint = relay, priority = 1)
            ),
            clock = { 1_000L }
        )

        val result = source.refresh()

        assertThat(result).isInstanceOf(CloudAuthSource.RefreshResult.Success::class.java)
        assertThat((result as CloudAuthSource.RefreshResult.Success).accessToken).isEqualTo("at_relay")
        assertThat(source.currentEndpointId).isEqualTo("relay")
        assertThat(source.prompt().endpointId).isEqualTo("relay")
    }

    @Test
    fun recoveredEndpoint_switchesBackAutomatically_byPriority() = runBlocking {
        var now = 10_000L
        val official = FakeEndpoint(
            mutableListOf(
                AliyunTokenEndpointResult.TransientFailure("network"),
                successResult("at_official_again")
            )
        )
        val relay = FakeEndpoint(mutableListOf(successResult("at_relay_1"), successResult("at_relay_2")))
        val source = AliyunPanAuthSource(
            tokenStore = FakeTokenStore(AliyunStoredCredentials("rt", "", 0L)),
            endpoints = listOf(
                AliyunEndpointSpec(id = "official", endpoint = official, priority = 0),
                AliyunEndpointSpec(id = "relay", endpoint = relay, priority = 1)
            ),
            clock = { now },
            cooldownMillis = 30_000L
        )

        // 第一次：官方临时失败 → 自动切到 relay。
        val first = source.refresh()
        assertThat(first).isInstanceOf(CloudAuthSource.RefreshResult.Success::class.java)
        assertThat(source.currentEndpointId).isEqualTo("relay")
        assertThat(official.calls).hasSize(1)
        assertThat(relay.calls).hasSize(1)

        // 冷却期内仍走 relay，不再打官方。
        val duringCooldown = source.refresh()
        assertThat(duringCooldown).isInstanceOf(CloudAuthSource.RefreshResult.Success::class.java)
        assertThat(official.calls).hasSize(1)
        assertThat(relay.calls).hasSize(2)
        assertThat(source.currentEndpointId).isEqualTo("relay")

        // 冷却到期：官方恢复健康，自动回切到高优先级官方端点。
        now = 41_000L
        val recovered = source.refresh()
        assertThat(recovered).isInstanceOf(CloudAuthSource.RefreshResult.Success::class.java)
        assertThat((recovered as CloudAuthSource.RefreshResult.Success).accessToken).isEqualTo("at_official_again")
        assertThat(official.calls).hasSize(2)
        assertThat(relay.calls).hasSize(2)
        assertThat(source.currentEndpointId).isEqualTo("official")
    }

    @Test
    fun allEndpointsTransient_returnsExplicitTransientFailure_andPromptWaits() = runBlocking {
        val official = FakeEndpoint(mutableListOf(AliyunTokenEndpointResult.TransientFailure("net_a")))
        val relay = FakeEndpoint(mutableListOf(AliyunTokenEndpointResult.TransientFailure("net_b")))
        val source = AliyunPanAuthSource(
            tokenStore = FakeTokenStore(AliyunStoredCredentials("rt", "", 0L)),
            endpoints = listOf(
                AliyunEndpointSpec(id = "official", endpoint = official, priority = 0),
                AliyunEndpointSpec(id = "relay", endpoint = relay, priority = 1)
            ),
            clock = { 1_000L },
            cooldownMillis = 30_000L
        )

        val result = source.refresh()

        assertThat(result).isInstanceOf(CloudAuthSource.RefreshResult.TransientFailure::class.java)
        assertThat((result as CloudAuthSource.RefreshResult.TransientFailure).reason).contains("all_endpoints_unavailable")
        assertThat(source.health).isEqualTo(CloudAuthSource.Health.COOLDOWN)
        assertThat(source.prompt().action).isEqualTo(AliyunRecoveryAction.WAIT_RETRY)
        assertThat(source.prompt().message).contains("等待")
        assertThat(official.calls).hasSize(1)
        assertThat(relay.calls).hasSize(1)
    }

    @Test
    fun allEndpointsNeedReauth_returnsExplicitNeedsReauth_andPromptManual() = runBlocking {
        val official = FakeEndpoint(mutableListOf(AliyunTokenEndpointResult.NeedsReauth("bad_a")))
        val relay = FakeEndpoint(mutableListOf(AliyunTokenEndpointResult.NeedsReauth("bad_b")))
        val store = FakeTokenStore(AliyunStoredCredentials("rt", "", 0L))
        val source = AliyunPanAuthSource(
            tokenStore = store,
            endpoints = listOf(
                AliyunEndpointSpec(id = "official", endpoint = official, priority = 0),
                AliyunEndpointSpec(id = "relay", endpoint = relay, priority = 1)
            ),
            clock = { 1_000L }
        )

        val result = source.refresh()

        assertThat(result).isEqualTo(CloudAuthSource.RefreshResult.NeedsReauth)
        assertThat(store.load()).isNull()
        assertThat(source.health).isEqualTo(CloudAuthSource.Health.INVALID_PENDING_RESCAN)
        assertThat(source.prompt().action).isEqualTo(AliyunRecoveryAction.MANUAL_REFRESH)
        assertThat(source.prompt().message).contains("手动重新刷新")
        assertThat(source.getAccessToken()).isNull()
        assertThat(official.calls).hasSize(1)
        assertThat(relay.calls).hasSize(1)
    }

    @Test
    fun userAddedEndpoint_isUsable_andReportedAsCurrent() = runBlocking {
        val official = FakeEndpoint(mutableListOf(AliyunTokenEndpointResult.TransientFailure("net")))
        val userRelay = FakeEndpoint(mutableListOf(successResult("at_user")))
        val source = AliyunPanAuthSource(
            tokenStore = FakeTokenStore(AliyunStoredCredentials("rt", "", 0L)),
            endpoints = listOf(
                AliyunEndpointSpec(id = "official", endpoint = official, priority = 0),
                // 用户自添端点未显式给优先级：默认排在内置端点之后。
                AliyunEndpointSpec(id = "user_relay", endpoint = userRelay)
            ),
            clock = { 1_000L }
        )

        val result = source.refresh()

        assertThat(result).isInstanceOf(CloudAuthSource.RefreshResult.Success::class.java)
        assertThat((result as CloudAuthSource.RefreshResult.Success).accessToken).isEqualTo("at_user")
        assertThat(userRelay.calls).hasSize(1)
        assertThat(source.currentEndpointId).isEqualTo("user_relay")
        assertThat(source.prompt().endpointId).isEqualTo("user_relay")
        assertThat(source.prompt().message).contains("user_relay")
    }

    @Test
    fun builtInSpecs_webFirst_officialFallbackThenRelay_userAddedDefaultLast() {
        val specs = AliyunTokenEndpointPool.builtInSpecs()

        // 网页端点排第一（与登录同源、免注册），官方 / 官方备用域名保留作降级，中继置末兜底。
        assertThat(specs.map { it.id }).containsExactly(
            AliyunTokenEndpointPool.WEB_ENDPOINT_ID,
            AliyunTokenEndpointPool.OFFICIAL_ENDPOINT_ID,
            AliyunTokenEndpointPool.FALLBACK_ENDPOINT_ID,
            AliyunTokenEndpointPool.RELAY_ENDPOINT_ID
        ).inOrder()
        assertThat(specs[0].priority).isLessThan(specs[1].priority)
        assertThat(specs[2].priority).isLessThan(specs[3].priority)
        assertThat(AliyunEndpointSpec.DEFAULT_PRIORITY).isGreaterThan(specs.last().priority)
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
