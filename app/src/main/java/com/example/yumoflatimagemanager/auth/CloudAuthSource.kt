package com.example.yumoflatimagemanager.auth

import com.example.yumoflatimagemanager.data.cloud.CloudProvider

/**
 * 授权源健康状态（Item 388）。**失败/不可用一律显式表达，绝不静默**。
 */
sealed class AuthSourceHealth {
    /** 可用。 */
    object Available : AuthSourceHealth()

    /**
     * 连续失败后冷却中：指数退避到 [untilMillis] 前不参与轮换。
     * 到点后自动恢复为 [Available]，无需用户干预。
     */
    data class CoolingDown(val untilMillis: Long, val reason: String) : AuthSourceHealth()

    /**
     * 失效待重扫：凭证已过期且无法自动续期（refresh_token 已滚动作废），
     * 需要用户重新扫码授权。
     */
    object NeedsRescan : AuthSourceHealth()
}

/**
 * 取访问令牌的结果（**不抛异常**，失败用返回值表达，与 [TokenOutcome] 同口径）。
 */
sealed class AuthTokenOutcome {
    data class Success(val accessToken: String, val expiresAtMillis: Long) : AuthTokenOutcome()
    /** 凭证需重新授权（上层引导重新扫码）。 */
    object NeedsReauth : AuthTokenOutcome()
    /** 临时失败（网络/站点 5xx 等），可重试，不改账号身份。 */
    data class TransientFailure(val reason: String) : AuthTokenOutcome()
    /** 该账号尚无凭证（未落库 / 未授权）。 */
    object NotAuthorized : AuthTokenOutcome()
}

/**
 * 授权源契约（Item 388）。OneDrive 走 MSAL，阿里云盘走网页版扫码直连；
 * 两者统一实现本接口，由 [com.example.yumoflatimagemanager.auth.CloudTokenSource] 按 provider 分派。
 *
 * 换源不换账号身份：同一账号可有多个候选源，上层只关心本账号是否可用。
 */
interface CloudAuthSource {
    val provider: CloudProvider
    val sourceId: String
    /** 越小越优先。 */
    val priority: Int

    /** 该账号是否已授权（有可用凭证）。 */
    fun isAuthorized(accountId: String): Boolean

    /** 取访问令牌（内部按健康状态做轮换与滚动刷新）。 */
    suspend fun getAccessToken(accountId: String): AuthTokenOutcome

    /** 主动刷新；默认与 [getAccessToken] 同口径。 */
    suspend fun refresh(accountId: String): AuthTokenOutcome = getAccessToken(accountId)

    /** 登出：清掉本源的凭证与状态。 */
    suspend fun signOut(accountId: String): Boolean

    /** 源级健康状态（可用 / 冷却中 / 失效待重扫）。 */
    fun health(accountId: String, nowMillis: Long): AuthSourceHealth
}
