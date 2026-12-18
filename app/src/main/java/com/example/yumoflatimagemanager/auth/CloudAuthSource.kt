package com.example.yumoflatimagemanager.auth

import com.example.yumoflatimagemanager.data.cloud.CloudProvider

/**
 * 云盘认证源（Item 388 第一步）：非 OneDrive 服务商的认证 / 取令牌契约。
 *
 * 与 [OneDriveAccountSession] 平行的通用契约，不泄漏具体 SDK（MSAL / 阿里云盘 WebView）。
 * [CloudTokenSource] 按 provider 分派：ONEDRIVE 仍走 MSAL 原路径，其余服务商走本接口。
 * 本轮只定契约与分派，具体服务商实现留下一步。**失败一律用返回值表达，不抛异常。**
 */
sealed interface CloudAuthSource {

    /** 本源服务的服务商。 */
    val provider: CloudProvider

    /** 本源的稳定标识（账号行 auth_ref / 注册 key），用于登记与排查。 */
    val sourceId: String

    /** 健康状态：可用 / 冷却 / 失效待重扫。 */
    val health: Health

    /** 当前是否已授权。 */
    suspend fun isAuthorized(): Boolean

    /** 取访问令牌；未授权或取不到返回 null。 */
    suspend fun getAccessToken(): String?

    /** 主动刷新令牌（过期或失效时调用）。 */
    suspend fun refresh(): RefreshResult

    /** 登出并清除本源凭据；成功返回 true。 */
    suspend fun signOut(): Boolean

    /** 健康状态（Item 388 第一步：可用 / 冷却 / 失效待重扫）。 */
    enum class Health {
        /** 可用：可直接取令牌。 */
        AVAILABLE,
        /** 冷却：短时间勿重复触发（如刷新/扫码过频）。 */
        COOLDOWN,
        /** 失效待重扫：需重新扫描 / 重新授权才能恢复。 */
        INVALID_PENDING_RESCAN
    }

    /** 刷新结果：失败一律用返回值表达，不抛异常。 */
    sealed class RefreshResult {
        data class Success(val accessToken: String, val expiresAtMillis: Long) : RefreshResult()
        object NeedsReauth : RefreshResult()
        data class TransientFailure(val reason: String) : RefreshResult()
    }
}
