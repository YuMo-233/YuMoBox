package com.example.yumoflatimagemanager.auth

import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** 阿里云盘网页端公开 client_id（非开发者 key；灰色逆向，官方可能无通知改版）。 */
const val ALIYUN_WEB_CLIENT_ID = "25dzX3vbYqktVxyX"

/** 接入前必须展示给用户的封号 / 隐私风险提示。 */
const val ALIYUN_AUTH_RISK_NOTICE =
    "风险提示：阿里云盘登录走官方网页端入口，属灰色逆向、官方可能无通知改版；" +
        "把 refresh_token 交给第三方中继存在封号与隐私风险，请知悉后再决定是否接入。"

/** 默认登录路径：应用内 WebView 打开官方网页登录页输账号密码；仅风控拦截时才提示扫码兜底。 */
const val ALIYUN_QR_FALLBACK_HINT =
    "当前登录被官方风控拦截，需用官方阿里云盘 App 扫码登录（默认仍为应用内账号密码登录）。"

/** 网页登录成功时从官方网页登录态中截获的令牌（仅内存流转，不落日志/仓库）。 */
data class CapturedAliyunTokens(
    val refreshToken: String,
    val accessToken: String = "",
    val expiresInSeconds: Long = 0L
)

/** 换取令牌的结果：失败一律用返回值表达，不抛异常。 */
sealed class AliyunTokenEndpointResult {
    data class Success(
        val accessToken: String,
        val refreshToken: String,
        val expiresInSeconds: Long
    ) : AliyunTokenEndpointResult()

    /** refresh_token 已被服务端判定无效（过期 / 撤销 / 轮换冲突），必须重新登录。 */
    data class NeedsReauth(val reason: String) : AliyunTokenEndpointResult()

    /** 网络 / 限流 / 服务端临时故障，可稍后重试。 */
    data class TransientFailure(val reason: String) : AliyunTokenEndpointResult()
}

/** refresh_token 换 access_token 的网络端点（可注入假实现写单测）。 */
interface AliyunTokenEndpoint {
    suspend fun refresh(refreshToken: String): AliyunTokenEndpointResult
}

/** 官方 OpenAPI 令牌端点实现；续期响应里的 refresh_token 会轮换，由调用方负责存新值。 */
class HttpAliyunTokenEndpoint(
    private val client: OkHttpClient = OkHttpClient(),
    private val endpointUrl: String = DEFAULT_ENDPOINT_URL,
    private val clientId: String = ALIYUN_WEB_CLIENT_ID
) : AliyunTokenEndpoint {

    override suspend fun refresh(refreshToken: String): AliyunTokenEndpointResult = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject()
                .put("client_id", clientId)
                .put("grant_type", "refresh_token")
                .put("refresh_token", refreshToken)
                .toString()
            val request = Request.Builder()
                .url(endpointUrl)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                val errorCode = runCatching { JSONObject(raw).optString("code") }.getOrDefault("")
                if (!response.isSuccessful) {
                    return@withContext if (response.code == 400 || response.code == 401 || errorCode in NEEDS_REAUTH_CODES) {
                        AliyunTokenEndpointResult.NeedsReauth(errorCode.ifBlank { "http_" + response.code })
                    } else {
                        AliyunTokenEndpointResult.TransientFailure("http_" + response.code)
                    }
                }
                val json = JSONObject(raw)
                val accessToken = json.optString("access_token")
                val rotatedRefresh = json.optString("refresh_token")
                val expiresIn = json.optLong("expires_in", 0L)
                if (accessToken.isBlank()) {
                    AliyunTokenEndpointResult.TransientFailure("empty_access_token")
                } else {
                    AliyunTokenEndpointResult.Success(accessToken, rotatedRefresh, expiresIn)
                }
            }
        } catch (e: Exception) {
            AliyunTokenEndpointResult.TransientFailure(e.javaClass.simpleName.ifBlank { "io" })
        }
    }

    companion object {
        const val DEFAULT_ENDPOINT_URL = "https://openapi.alipan.com/oauth/access_token"
        /** 内置默认降级端点：官方备用域名，官方端点不可用时按优先级切换。 */
        const val DEFAULT_FALLBACK_ENDPOINT_URL = "https://openapi.aliyundrive.com/oauth/access_token"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val NEEDS_REAUTH_CODES = setOf(
            "invalid_grant", "invalid_token", "refresh_token_expired", "RefreshTokenExpired", "InvalidParameter.RefreshToken"
        )
    }
}

/** 失效时的显式处置（禁止静默失效）。 */
enum class AliyunRecoveryAction {
    /** 可用：App 自动刷新。 */
    AUTO_REFRESH,
    /** 冷却 / 临时失败：等待重试。 */
    WAIT_RETRY,
    /** 已失效待重扫：提示用户手动重新登录 / 刷新。 */
    MANUAL_REFRESH
}

/** 给界面直接展示的显式状态与提示。 */
data class AliyunAuthPrompt(
    val health: CloudAuthSource.Health,
    val action: AliyunRecoveryAction,
    val message: String
)

/**
 * 阿里云盘认证源（Item 388 第 2 步）。
 *
 * 流程：应用内 WebView 登录（见 [AliyunWebLoginBridge]）拿到 refresh_token → 存进 [AliyunTokenStore]
 * （生产为 Keystore AES-GCM 加密库）→ 用 refresh_token 向 [AliyunTokenEndpoint] 换 access_token；
 * 续期时服务端会轮换 refresh_token，**必须把响应里的新值覆盖存回**。
 *
 * 健康状态：
 * - [CloudAuthSource.Health.AVAILABLE]：有凭据且不在冷却期；
 * - [CloudAuthSource.Health.COOLDOWN]：临时失败后的冷却期，到期自动可重试；
 * - [CloudAuthSource.Health.INVALID_PENDING_RESCAN]：无凭据或 refresh_token 被判失效，需用户手动重新登录。
 * 失败一律用返回值表达，不抛异常；过期/失效必须通过 [prompt] 显式告知用户。
 */
class AliyunPanAuthSource(
    override val sourceId: String = SOURCE_ID,
    private val tokenStore: AliyunTokenStore,
    private val endpoint: AliyunTokenEndpoint,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val cooldownMillis: Long = DEFAULT_COOLDOWN_MS
) : CloudAuthSource {

    override val provider: CloudProvider = CloudProvider.ALIYUN

    private val refreshMutex = Mutex()

    @Volatile
    private var reauthRequired: Boolean = false

    @Volatile
    private var cooldownSinceMillis: Long = 0L

    override val health: CloudAuthSource.Health
        get() {
            if (reauthRequired) return CloudAuthSource.Health.INVALID_PENDING_RESCAN
            val creds = tokenStore.load() ?: return CloudAuthSource.Health.INVALID_PENDING_RESCAN
            if (creds.refreshToken.isBlank()) return CloudAuthSource.Health.INVALID_PENDING_RESCAN
            if (isCoolingDown()) return CloudAuthSource.Health.COOLDOWN
            return CloudAuthSource.Health.AVAILABLE
        }

    override suspend fun isAuthorized(): Boolean = health != CloudAuthSource.Health.INVALID_PENDING_RESCAN

    /** 登录成功后由 WebView 登录流程回调写入：把拦截到的 refresh_token（及可选 access_token）加密落盘。 */
    fun onLoginCaptured(captured: CapturedAliyunTokens): Boolean {
        if (captured.refreshToken.isBlank()) return false
        val expiresAt = if (captured.accessToken.isNotBlank() && captured.expiresInSeconds > 0) {
            clock() + captured.expiresInSeconds * 1000L
        } else {
            0L
        }
        val saved = tokenStore.save(
            AliyunStoredCredentials(
                refreshToken = captured.refreshToken,
                accessToken = captured.accessToken,
                accessExpiresAtMillis = expiresAt
            )
        )
        if (saved) {
            reauthRequired = false
            cooldownSinceMillis = 0L
        }
        return saved
    }

    override suspend fun getAccessToken(): String? {
        if (health == CloudAuthSource.Health.INVALID_PENDING_RESCAN) return null
        if (health == CloudAuthSource.Health.COOLDOWN) return null
        val creds = tokenStore.load() ?: run {
            reauthRequired = true
            return null
        }
        if (creds.accessToken.isNotBlank() && creds.accessExpiresAtMillis > clock() + EXPIRY_SKEW_MS) {
            return creds.accessToken
        }
        return when (val result = refresh()) {
            is CloudAuthSource.RefreshResult.Success -> result.accessToken
            else -> null
        }
    }

    override suspend fun refresh(): CloudAuthSource.RefreshResult = refreshMutex.withLock {
        if (reauthRequired) return@withLock CloudAuthSource.RefreshResult.NeedsReauth
        val creds = tokenStore.load()
        if (creds == null || creds.refreshToken.isBlank()) {
            markInvalid()
            return@withLock CloudAuthSource.RefreshResult.NeedsReauth
        }
        val remainingCooldown = cooldownRemainingMillis()
        if (remainingCooldown > 0) {
            return@withLock CloudAuthSource.RefreshResult.TransientFailure("cooldown:" + remainingCooldown)
        }
        val result = try {
            endpoint.refresh(creds.refreshToken)
        } catch (e: Exception) {
            AliyunTokenEndpointResult.TransientFailure(e.javaClass.simpleName.ifBlank { "io" })
        }
        when (result) {
            is AliyunTokenEndpointResult.Success -> {
                // refresh_token 会轮换：响应给了新值必须覆盖存新值，没给才保留旧值。
                val rotatedRefresh = result.refreshToken.ifBlank { creds.refreshToken }
                val expiresAt = clock() + normalizeExpiresSeconds(result.expiresInSeconds) * 1000L
                val saved = tokenStore.save(
                    AliyunStoredCredentials(
                        refreshToken = rotatedRefresh,
                        accessToken = result.accessToken,
                        accessExpiresAtMillis = expiresAt
                    )
                )
                if (!saved) {
                    markCooldown()
                    return@withLock CloudAuthSource.RefreshResult.TransientFailure("token_store_write_failed")
                }
                reauthRequired = false
                cooldownSinceMillis = 0L
                CloudAuthSource.RefreshResult.Success(result.accessToken, expiresAt)
            }
            is AliyunTokenEndpointResult.NeedsReauth -> {
                markInvalid()
                CloudAuthSource.RefreshResult.NeedsReauth
            }
            is AliyunTokenEndpointResult.TransientFailure -> {
                markCooldown()
                CloudAuthSource.RefreshResult.TransientFailure(result.reason)
            }
        }
    }

    override suspend fun signOut(): Boolean {
        val cleared = tokenStore.clear()
        reauthRequired = true
        cooldownSinceMillis = 0L
        return cleared
    }

    /** 显式状态提示：界面用它告诉用户现在是自动刷新 / 等待重试 / 手动重新登录，绝不无声失败。 */
    fun prompt(): AliyunAuthPrompt = when (val h = health) {
        CloudAuthSource.Health.AVAILABLE -> AliyunAuthPrompt(
            health = h,
            action = AliyunRecoveryAction.AUTO_REFRESH,
            message = "阿里云盘登录可用，令牌过期时由 App 自动刷新。"
        )
        CloudAuthSource.Health.COOLDOWN -> AliyunAuthPrompt(
            health = h,
            action = AliyunRecoveryAction.WAIT_RETRY,
            message = "阿里云盘刷新暂时失败，请等待约 " +
                ((cooldownRemainingMillis() + 999L) / 1000L) + " 秒后重试。"
        )
        CloudAuthSource.Health.INVALID_PENDING_RESCAN -> AliyunAuthPrompt(
            health = h,
            action = AliyunRecoveryAction.MANUAL_REFRESH,
            message = "阿里云盘登录已失效，请手动重新刷新或重新登录（必要时用官方 App 扫码兜底）。"
        )
    }

    private fun markInvalid() {
        tokenStore.clear()
        reauthRequired = true
        cooldownSinceMillis = 0L
    }

    private fun markCooldown() {
        cooldownSinceMillis = clock().coerceAtLeast(1L)
    }

    private fun cooldownRemainingMillis(): Long {
        if (cooldownSinceMillis <= 0L) return 0L
        val elapsed = clock() - cooldownSinceMillis
        if (elapsed < 0L || elapsed >= cooldownMillis) return 0L
        return cooldownMillis - elapsed
    }

    private fun isCoolingDown(): Boolean = cooldownRemainingMillis() > 0L

    private fun normalizeExpiresSeconds(raw: Long): Long =
        if (raw > 0L) raw else DEFAULT_ACCESS_EXPIRES_SECONDS

    companion object {
        const val SOURCE_ID = "aliyun_web"
        const val EXPIRY_SKEW_MS = 5 * 60 * 1000L
        const val DEFAULT_COOLDOWN_MS = 30 * 1000L
        const val DEFAULT_ACCESS_EXPIRES_SECONDS = 2 * 60 * 60L
        /** 接入前展示的封号/隐私风险提示（与 [ALIYUN_AUTH_RISK_NOTICE] 同义，便于 UI 直接引用）。 */
        const val RISK_WARNING = ALIYUN_AUTH_RISK_NOTICE

        /** 生产默认实例：加密令牌库 + 官方 OpenAPI 端点。 */
        val Default: AliyunPanAuthSource by lazy {
            AliyunPanAuthSource(
                tokenStore = EncryptedAliyunTokenVault(
                    context = AppApplication.appContext,
                    cipher = AesGcmTokenCipher { AndroidKeystoreAesKeyProvider.getOrCreateKey() }
                ),
                endpoint = HttpAliyunTokenEndpoint()
            )
        }
    }
}

/** 默认分派映射：ALIYUN 走 [AliyunPanAuthSource]；其余（含 ONEDRIVE，仍走 MSAL 原路径）返回 null。 */
fun defaultCloudAuthSourceFor(provider: CloudProvider): CloudAuthSource? = when (provider) {
    CloudProvider.ALIYUN -> AliyunPanAuthSource.Default
    CloudProvider.ONEDRIVE -> null
}
