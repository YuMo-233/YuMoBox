package com.example.yumoflatimagemanager.auth

import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * 阿里云盘授权源（网页版扫码直连，Item 388）。
 *
 * - 凭证经 [AliyunTokenStore] 加密落盘（EncryptedSharedPreferences），auth_ref 存指针；
 * - 每账号维护一组候选授权源（[AuthSourceRotation]），失败指数退避、换下一个、恢复回；
 * - refresh_token 滚动签发：每次刷新后**覆盖写回**最新值；
 * - 全部源冷却中 / 凭证失效 → 上层显式提示，绝不静默。
 */
class AliyunPanAuthSource(
    private val candidates: List<AuthSourceCandidate>,
    private val tokenStore: AliyunTokenStore,
    private val refresher: AliyunTokenRefresher,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : CloudAuthSource {

    private val mutex = Mutex()
    private val rotations = ConcurrentHashMap<String, AuthSourceRotation>()

    private fun rotationFor(accountId: String): AuthSourceRotation =
        rotations.getOrPut(accountId) { AuthSourceRotation(candidates, clock = clock) }

    override val provider: CloudProvider = CloudProvider.ALIYUN
    override val sourceId: String = "aliyun-web-scan"
    override val priority: Int = candidates.minOfOrNull { it.priority } ?: 100

    override fun isAuthorized(accountId: String): Boolean = tokenStore.hasRefreshToken(accountId)

    override suspend fun getAccessToken(accountId: String): AuthTokenOutcome = mutex.withLock {
        tokenStore.loadRefreshToken(accountId)?.let { refresh ->
            tryAcquire(accountId, refresh)
        } ?: AuthTokenOutcome.NotAuthorized
    }

    private suspend fun tryAcquire(accountId: String, refreshToken: String): AuthTokenOutcome {
        val rotation = rotationFor(accountId)
        val candidate = rotation.nextAvailable()
        if (candidate == null) {
            return AuthTokenOutcome.TransientFailure("全部授权源冷却中")
        }
        return when (val result = refresher.refresh(candidate.endpoint, refreshToken)) {
            is AliyunRefreshResult.Refreshed -> {
                // 滚动刷新：覆盖写回最新 refresh_token，旧值即失效。
                tokenStore.saveRefreshToken(accountId, result.refreshToken)
                rotation.onSuccess(candidate.sourceId)
                AuthTokenOutcome.Success(result.accessToken, result.expiresAtMillis)
            }
            AliyunRefreshResult.Unauthorized -> {
                rotation.onFailure(candidate.sourceId, "401/403 凭证失效")
                AuthTokenOutcome.NeedsReauth
            }
            is AliyunRefreshResult.Unavailable -> {
                rotation.onFailure(candidate.sourceId, "HTTP " + result.statusCode)
                AuthTokenOutcome.TransientFailure("站点不可用（HTTP " + result.statusCode + "）")
            }
        }
    }

    override suspend fun refresh(accountId: String): AuthTokenOutcome = getAccessToken(accountId)

    override suspend fun signOut(accountId: String): Boolean {
        tokenStore.deleteRefreshToken(accountId)
        rotations.remove(accountId)
        return true
    }

    override fun health(accountId: String, nowMillis: Long): AuthSourceHealth {
        val rotation = rotations[accountId] ?: return AuthSourceHealth.Available
        return rotation.health(sourceId, nowMillis)
    }

    /** 每账号各候选源的健康状态快照（界面/单测用）。 */
    fun sourceHealths(accountId: String, nowMillis: Long = clock()): Map<String, AuthSourceHealth> {
        val rotation = rotations[accountId] ?: return emptyMap()
        return rotation.candidates.associate { it.sourceId to rotation.health(it.sourceId, nowMillis) }
    }

    companion object {
        /** 生产实例：默认候选集（res/raw）+ 加密存储 + HTTPS 刷新。 */
        val Default: AliyunPanAuthSource by lazy {
            val ctx = AppApplication.appContext
            val candidates = if (ctx != null) AuthSourceConfig.loadDefault(ctx) else emptyList()
            val store = AliyunTokenStore(EncryptedPrefsTokenStore(ctx ?: throw IllegalStateException("AppApplication 未初始化")))
            AliyunPanAuthSource(candidates = candidates, tokenStore = store, refresher = HttpAliyunTokenRefresher())
        }
    }
}
