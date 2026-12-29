package com.example.yumoflatimagemanager.auth

import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.data.cloud.OneDriveAccountLinker
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * 按账号取令牌的结果（Item 377 阶段 2b）。**失败一律用返回值表达，不抛异常**。
 * 与 [OneDriveTokenResult] 的差别：语义落在"某个 cloud_accounts 账号"上，且多一个
 * [AccountNotFound]（账号未落库 / 已删除 / 不是 OneDrive 服务商）。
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
 * - 入参 [accountId] 是 cloud_accounts.id；内部查 homeAccountId（provider_account_id），
 *   再走 [OneDriveAccountLinker.acquireToken] —— NeedsReauth 由它写库，TransientFailure 不改账号状态。
 * - 内存缓存：key = accountId，存 accessToken + expiresAt；过期前 [EXPIRY_SKEW_MS]（5 分钟）即视为过期重取。
 * - [invalidate] 供登出 / 改授权时清（[MsalAuthManager] 已接）。
 *
 * 依赖（开库 / 会话 / 时钟）都可注入，便于单测用假会话与内存库。
 * 非 OneDrive 服务商按 provider 分派到 [CloudAuthSource]（[cloudAuthSourceFor]）；未注册实现时
 * 仍返回 [TokenOutcome.AccountNotFound]，与改造前行为一致。
 */
class CloudTokenSource(
    private val openStore: () -> CloudStore = { CloudStore(AppApplication.appContext) },
    private val session: OneDriveAccountSession = MsalAuthManager,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val cloudAuthSourceFor: (CloudProvider) -> CloudAuthSource? = ::defaultCloudAuthSourceFor
) {

    private data class CachedToken(val accessToken: String, val expiresAtMillis: Long)

    private val cache = ConcurrentHashMap<String, CachedToken>()
    private val mutex = Mutex()

    /**
     * 取某个账号的令牌。
     * 缓存命中且未进入过期窗口 → 直接返回，不再向 MSAL 取；否则按账号回源并更新缓存。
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
                val account = store.accountById(accountId) ?: return@withLock TokenOutcome.AccountNotFound
                when (account.provider) {
                    CloudProvider.ONEDRIVE -> {
                        val homeAccountId = account.providerAccountId
                        if (homeAccountId.isBlank()) return@withLock TokenOutcome.AccountNotFound
                        when (val result = OneDriveAccountLinker.acquireToken(session, store, homeAccountId)) {
                            is OneDriveTokenResult.Success -> {
                                cache[accountId] = CachedToken(result.accessToken, result.expiresAtMillis)
                                TokenOutcome.Success(result.accessToken)
                            }
                            OneDriveTokenResult.NeedsReauth -> {
                                // Linker 已把该行置 NEEDS_REAUTH；这里只清缓存，不影响别的账号。
                                cache.remove(accountId)
                                TokenOutcome.NeedsReauth
                            }
                            is OneDriveTokenResult.TransientFailure -> {
                                // 临时失败：不写库、不写缓存，下次调用重试。
                                cache.remove(accountId)
                                TokenOutcome.TransientFailure(result.reason)
                            }
                        }
                    }
                    else -> dispatchToCloudAuthSource(account)
                }
            } finally {
                runCatching { store.close() }
            }
        }
    }

    /**
     * 非 OneDrive 服务商：按 provider 分派到 [CloudAuthSource]（Item 388 第一步）。
     * 未注册该 provider 的实现、或取不到令牌 → [TokenOutcome.AccountNotFound]，与原行为一致。
     */
    private suspend fun dispatchToCloudAuthSource(account: CloudAccount): TokenOutcome {
        val source = cloudAuthSourceFor(account.provider) ?: return TokenOutcome.AccountNotFound
        val token = source.getAccessToken()
        if (!token.isNullOrBlank()) return TokenOutcome.Success(token)
        // 失败要显式：失效要求手动刷新/重登；冷却要求等待重试；其它临时失败不装作“账号不存在”。
        return when (source.health) {
            CloudAuthSource.Health.INVALID_PENDING_RESCAN -> TokenOutcome.NeedsReauth
            CloudAuthSource.Health.COOLDOWN -> TokenOutcome.TransientFailure("aliyun_cooldown")
            CloudAuthSource.Health.AVAILABLE -> TokenOutcome.TransientFailure("aliyun_token_unavailable")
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

        /** 生产实例：开真实库 + 真 MSAL 会话。 */
        val Default: CloudTokenSource by lazy {
            CloudTokenSource(
                openStore = { CloudStore(AppApplication.appContext) },
                session = MsalAuthManager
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
