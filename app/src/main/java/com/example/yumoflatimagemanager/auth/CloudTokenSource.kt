package com.example.yumoflatimagemanager.auth

import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.data.cloud.OneDriveAccountLinker
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * 按账号取令牌的结果（Item 377 阶段 2b）。**失败一律用返回值表达，不抛异常**。
 * 与 [OneDriveTokenResult] 的差别：语义落在"某个 cloud_accounts 账号"上，且多一个
 * [AccountNotFound]（账号未落库 / 已删除 / 该 provider 尚未接入授权源）。
 */
sealed class TokenOutcome {
    data class Success(val accessToken: String) : TokenOutcome()
    object NeedsReauth : TokenOutcome()
    data class TransientFailure(val reason: String) : TokenOutcome()
    object AccountNotFound : TokenOutcome()
}

/**
 * 按账号取令牌（ADR 0057 R4/R5：云端读写由调用方显式传账号，不依赖全局"当前账号"）。
 *
 * - 入参 [accountId] 是 cloud_accounts.id；先查库确认账号存在与 provider，
 *   再按 provider 从 [registry] 取授权源（[CloudAuthSource] 接口）取令牌。
 * - OneDrive 源复用既有 MSAL 路径；阿里云盘源走网页版扫码直连 + 多站点轮换（Item 388）。
 * - 内存缓存：key = accountId，存 accessToken + expiresAt；过期前 [EXPIRY_SKEW_MS]（5 分钟）即视为过期重取。
 * - [invalidate] 供登出 / 改授权时清（[MsalAuthManager] 已接）。
 *
 * 依赖（开库 / 会话 / 时钟）都可注入，便于单测用假会话与内存库。
 */
class CloudTokenSource(
    private val openStore: () -> CloudStore = { CloudStore(AppApplication.appContext) },
    private val session: OneDriveAccountSession = MsalAuthManager,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val registry: CloudAuthSourceRegistry = CloudAuthSourceRegistry.from(openStore, session),
) {

    private data class CachedToken(val accessToken: String, val expiresAtMillis: Long)

    private val cache = ConcurrentHashMap<String, CachedToken>()
    private val mutex = Mutex()

    /**
     * 取某个账号的令牌。
     * 缓存命中且未进入过期窗口 → 直接返回，不再向源取；否则按账号回源并更新缓存。
     */
    suspend fun tokenFor(accountId: String): TokenOutcome {
        if (accountId.isBlank()) return TokenOutcome.AccountNotFound
        cache[accountId]?.let { cached ->
            if (isFresh(cached)) return TokenOutcome.Success(cached.accessToken)
        }
        return mutex.withLock {
            // 双重检查：等锁期间别的协程可能已经取回来了。
            cache[accountId]?.let { cached ->
                if (isFresh(cached)) return@withLock TokenOutcome.Success(cached.accessToken)
            }
            val store = openStore()
            try {
                val account = store.accountById(accountId)
                if (account == null) return@withLock TokenOutcome.AccountNotFound
                val source = registry.sourceFor(account.provider)
                    ?: return@withLock TokenOutcome.AccountNotFound
                when (val result = source.getAccessToken(accountId)) {
                    is AuthTokenOutcome.Success -> {
                        cache[accountId] = CachedToken(result.accessToken, result.expiresAtMillis)
                        TokenOutcome.Success(result.accessToken)
                    }
                    AuthTokenOutcome.NeedsReauth -> {
                        cache.remove(accountId)
                        TokenOutcome.NeedsReauth
                    }
                    is AuthTokenOutcome.TransientFailure -> {
                        cache.remove(accountId)
                        TokenOutcome.TransientFailure(result.reason)
                    }
                    AuthTokenOutcome.NotAuthorized -> {
                        // 账号已落库但尚未授权：显式引导重新扫码，绝不静默。
                        cache.remove(accountId)
                        TokenOutcome.NeedsReauth
                    }
                }
            } finally {
                runCatching { store.close() }
            }
        }
    }

    /** 清掉某账号的缓存（登出 / 改授权 / 令牌失效时调用）。 */
    fun invalidate(accountId: String) {
        cache.remove(accountId)
    }

    /** 清掉全部账号缓存。 */
    fun invalidateAll() {
        cache.clear()
    }

    private fun isFresh(cached: CachedToken): Boolean =
        cached.expiresAtMillis > clock() + EXPIRY_SKEW_MS

    companion object {
        /** 过期前 5 分钟视为过期。 */
        const val EXPIRY_SKEW_MS = 5 * 60 * 1000L

        /** 生产实例：开真实库 + 真 MSAL 会话 + 云端授权源注册表。 */
        val Default: CloudTokenSource by lazy {
            CloudTokenSource(
                openStore = { CloudStore(AppApplication.appContext) },
                session = MsalAuthManager,
            )
        }

        suspend fun tokenFor(accountId: String): TokenOutcome = Default.tokenFor(accountId)

        /** 只要令牌字符串的便捷入口（账号不明确/无效时返回 null）。 */
        suspend fun accessTokenOrNull(accountId: String?): String? {
            if (accountId.isNullOrBlank()) return null
            return (Default.tokenFor(accountId) as? TokenOutcome.Success)?.accessToken
        }

        fun invalidate(accountId: String) = Default.invalidate(accountId)

        /** 按云端身份（homeAccountId）清缓存：查库换成账号行 id 后再清。 */
        fun invalidateByHomeAccountId(homeAccountId: String) {
            if (homeAccountId.isBlank()) return
            runCatching {
                val store = CloudStore(AppApplication.appContext)
                try {
                    OneDriveAccountLinker.linkedAccountId(store, homeAccountId)?.let { Default.invalidate(it) }
                } finally {
                    store.close()
                }
            }
        }
    }
}