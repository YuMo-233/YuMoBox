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

/**
 * 接入前必须展示给用户的封号 / 隐私风险提示。
 *
 * 背景：官方 OpenAPI 端点需注册应用（client_id + client_secret），但个人开发者注册已于 2025-07 停止；
 * 因此本应用内置 OpenList 公共令牌刷新服务（第三方中继）作为可用通道。 */
const val ALIYUN_AUTH_RISK_NOTICE =
    "风险提示：官方阿里云盘端点需注册应用，个人开发者注册已停止；本应用改用 OpenList 公共中继刷新令牌。" +
        "你的 refresh_token 会交给第三方服务器（api.oplist.org），存在封号与隐私风险，且该公共服务可能失效或收费。" +
        "请知悉后再决定是否接入。"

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
    val message: String,
    /** 当前实际使用的端点 id；显式告知用户令牌来自哪个端点。 */
    val endpointId: String
)

/**
 * 阿里云盘认证源（Item 388 第 2 步建单端点，第 3 步换成端点池）。
 *
 * 流程：应用内 WebView 登录（见 [AliyunWebLoginBridge]）拿到 refresh_token → 存进 [AliyunTokenStore]
 * （生产为 Keystore AES-GCM 加密库）→ 用 refresh_token 向端点池换 access_token；续期时服务端会轮换
 * refresh_token，**必须把响应里的新值覆盖存回**。
 *
 * 端点池（[AliyunTokenEndpointPool]）：按优先级取当前健康端点；当前端点失败（临时失败 / 需要重登）
 * 自动切到下一个健康端点重试，端点冷却恢复后自动回切高优先级端点；全部端点不可用时返回明确的
 * 失败语义，不伪装成账号不存在、不静默。健康状态：
 * - [CloudAuthSource.Health.AVAILABLE]：有凭据且端点池有可用端点；
 * - [CloudAuthSource.Health.COOLDOWN]：端点池暂无可用端点（均在冷却）；
 * - [CloudAuthSource.Health.INVALID_PENDING_RESCAN]：无凭据、或端点池判定需重新登录。
 * 失败一律用返回值表达，不抛异常；过期/失效必须通过 [prompt] 显式告知用户。
 */
class AliyunPanAuthSource(
    override val sourceId: String = SOURCE_ID,
    private val tokenStore: AliyunTokenStore,
    endpoints: List<AliyunEndpointSpec>,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val cooldownMillis: Long = DEFAULT_COOLDOWN_MS
) : CloudAuthSource {

    override val provider: CloudProvider = CloudProvider.ALIYUN

    private val refreshMutex = Mutex()

    private val endpointPool = AliyunTokenEndpointPool(endpoints, clock, cooldownMillis)

    @Volatile
    private var reauthRequired: Boolean = false

    override val health: CloudAuthSource.Health
        get() {
            if (reauthRequired) return CloudAuthSource.Health.INVALID_PENDING_RESCAN
            val creds = tokenStore.load() ?: return CloudAuthSource.Health.INVALID_PENDING_RESCAN
            if (creds.refreshToken.isBlank()) return CloudAuthSource.Health.INVALID_PENDING_RESCAN
            if (endpointPool.allEndpointsInvalid) return CloudAuthSource.Health.INVALID_PENDING_RESCAN
            if (!endpointPool.hasSelectableEndpoint) return CloudAuthSource.Health.COOLDOWN
            return CloudAuthSource.Health.AVAILABLE
        }

    override suspend fun isAuthorized(): Boolean = health != CloudAuthSource.Health.INVALID_PENDING_RESCAN

    /** 当前实际使用的端点 id（显式，供 UI/状态说明）。 */
    val currentEndpointId: String
        get() = endpointPool.currentEndpointId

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
            // 重新登录成功：端点池恢复全健康，让内置官方端点重新按优先级接管。
            endpointPool.reset()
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
        // 按优先级依次尝试当前可用端点：当前端点失败（临时失败 / 需要重登）自动切下一个，恢复后回切。
        for (spec in endpointPool.selectEndpointsInPriorityOrder()) {
            val result = try {
                spec.endpoint.refresh(creds.refreshToken)
            } catch (e: Exception) {
                AliyunTokenEndpointResult.TransientFailure(e.javaClass.simpleName.ifBlank { "io" })
            }
            when (result) {
                is AliyunTokenEndpointResult.Success -> {
                    endpointPool.reportSuccess(spec.id)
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
                        endpointPool.reportFailure(spec.id, AliyunEndpointFailureKind.TRANSIENT)
                        return@withLock CloudAuthSource.RefreshResult.TransientFailure("token_store_write_failed")
                    }
                    reauthRequired = false
                    return@withLock CloudAuthSource.RefreshResult.Success(result.accessToken, expiresAt)
                }
                is AliyunTokenEndpointResult.NeedsReauth -> {
                    endpointPool.reportFailure(spec.id, AliyunEndpointFailureKind.NEEDS_REAUTH)
                }
                is AliyunTokenEndpointResult.TransientFailure -> {
                    endpointPool.reportFailure(spec.id, AliyunEndpointFailureKind.TRANSIENT)
                }
            }
        }
        // 所有端点都不可用：显式失败语义，不伪装成 AccountNotFound、不假装成功。
        if (endpointPool.anyEndpointInvalid) {
            markInvalid()
            return@withLock CloudAuthSource.RefreshResult.NeedsReauth
        }
        return@withLock CloudAuthSource.RefreshResult.TransientFailure(
            "all_endpoints_unavailable:" + endpointPool.currentEndpointId
        )
    }

    override suspend fun signOut(): Boolean {
        val cleared = tokenStore.clear()
        reauthRequired = true
        endpointPool.reset()
        return cleared
    }

    /** 显式状态提示：界面用它告诉用户现在用的是哪个端点、自动刷新 / 等待重试 / 手动重新登录，绝不无声失败。 */
    fun prompt(): AliyunAuthPrompt = when (val h = health) {
        CloudAuthSource.Health.AVAILABLE -> AliyunAuthPrompt(
            health = h,
            action = AliyunRecoveryAction.AUTO_REFRESH,
            message = "阿里云盘登录可用（当前端点：" + endpointPool.currentEndpointId + "），令牌过期时由 App 自动刷新。",
            endpointId = endpointPool.currentEndpointId
        )
        CloudAuthSource.Health.COOLDOWN -> AliyunAuthPrompt(
            health = h,
            action = AliyunRecoveryAction.WAIT_RETRY,
            message = "阿里云盘刷新暂时失败（端点池暂无可用端点，当前端点：" + endpointPool.currentEndpointId + "），请等待约 " +
                ((endpointPool.maxCooldownRemainingMillis() + 999L) / 1000L) + " 秒后重试。",
            endpointId = endpointPool.currentEndpointId
        )
        CloudAuthSource.Health.INVALID_PENDING_RESCAN -> AliyunAuthPrompt(
            health = h,
            action = AliyunRecoveryAction.MANUAL_REFRESH,
            message = "阿里云盘登录已失效，请手动重新刷新或重新登录（必要时用官方 App 扫码兜底）。",
            endpointId = endpointPool.currentEndpointId
        )
    }

    private fun markInvalid() {
        tokenStore.clear()
        reauthRequired = true
    }

    private fun normalizeExpiresSeconds(raw: Long): Long =
        if (raw > 0L) raw else DEFAULT_ACCESS_EXPIRES_SECONDS

    companion object {
        const val SOURCE_ID = "aliyun_web"
        const val EXPIRY_SKEW_MS = 5 * 60 * 1000L
        const val DEFAULT_COOLDOWN_MS = 30 * 1000L
        const val DEFAULT_ACCESS_EXPIRES_SECONDS = 2 * 60 * 60L
        /** 接入前展示的封号/隐私风险提示（与 [ALIYUN_AUTH_RISK_NOTICE] 同义，便于 UI 直接引用）。 */
        const val RISK_WARNING = ALIYUN_AUTH_RISK_NOTICE

        /** 生产默认实例：加密令牌库 + 内置官方/降级端点池。 */
        val Default: AliyunPanAuthSource by lazy {
            AliyunPanAuthSource(
                tokenStore = EncryptedAliyunTokenVault(
                    context = AppApplication.appContext,
                    cipher = AesGcmTokenCipher { AndroidKeystoreAesKeyProvider.getOrCreateKey() }
                ),
                endpoints = AliyunTokenEndpointPool.builtInSpecs()
            )
        }
    }
}

/** 默认分派映射：ALIYUN 走 [AliyunPanAuthSource]；其余（含 ONEDRIVE，仍走 MSAL 原路径）返回 null。 */
fun defaultCloudAuthSourceFor(provider: CloudProvider): CloudAuthSource? = when (provider) {
    CloudProvider.ALIYUN -> AliyunPanAuthSource.Default
    CloudProvider.ONEDRIVE -> null
}
