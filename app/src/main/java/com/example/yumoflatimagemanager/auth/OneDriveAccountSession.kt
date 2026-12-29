package com.example.yumoflatimagemanager.auth

/**
 * 一个已登录的 OneDrive 账号（Item 377 阶段 2a）。
 * [homeAccountId] 是 MSAL 的稳定标识（`uid.utid`），也是 `cloud_accounts.provider_account_id` 的值。
 */
data class OneDriveAccount(
    val homeAccountId: String,
    val username: String = "",
    val displayName: String = ""
)

/** 按账号静默取令牌的结果。**失败一律用返回值表达，不抛异常、不崩**。 */
sealed class OneDriveTokenResult {
    data class Success(val accessToken: String, val expiresAtMillis: Long) : OneDriveTokenResult()

    /** 需要用户重新交互授权（密码变更/同意撤销/账号被移除等），上层应引导重新登录。 */
    object NeedsReauth : OneDriveTokenResult()

    /** 临时失败（网络/服务端），下次可重试，**不应**把账号判成需要重新授权。 */
    data class TransientFailure(val reason: String) : OneDriveTokenResult()
}

/**
 * 多账号会话的最小契约（纯 JVM，不泄漏 MSAL 类型，便于假实现写单测）。
 * [MsalAuthManager] 是唯一实现者；需要多账号能力的地方依赖本接口而不是 MSAL。
 */
interface OneDriveAccountSession {
    /** 列举当前所有已登录账号（无账号返回空表，不返回 null）。 */
    suspend fun listSignedInAccounts(): List<OneDriveAccount>

    /** 指定账号静默取访问令牌；需重新授权返回 [OneDriveTokenResult.NeedsReauth] 而不是抛异常。 */
    suspend fun acquireTokenSilentFor(homeAccountId: String): OneDriveTokenResult

    /** 只登出指定账号（其它账号不受影响）。成功登出返回 true。 */
    suspend fun signOutAccount(homeAccountId: String): Boolean
}
