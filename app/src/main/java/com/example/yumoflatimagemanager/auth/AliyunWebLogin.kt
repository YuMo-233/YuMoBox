package com.example.yumoflatimagemanager.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID

/**
 * 阿里云盘系统浏览器登录（Item 469 任务一，对齐 OneDrive / MSAL）。
 *
 * 从「应用内 WebView 抓 localStorage」改为「**系统浏览器（Custom Tab / ACTION_VIEW）** 打开官方
 * OAuth 授权页 -> 用户在官方页登录并授权 -> 官方按自定义 scheme 回跳 -> [AliyunLoginCallbackActivity] 把
 * 回调交给 [AliyunLoginRedirectBus] -> 本控制器用授权码向官方令牌端点换 refresh_token / access_token 落库」。
 *
 * 前提（已核对官方开放平台文档）：阿里云盘 OpenAPI 提供 **OAuth 2.0 授权码** 网页授权，
 * 端点 https://openapi.alipan.com/oauth/authorize（参数 client_id / redirect_uri / scope /
 * response_type=code），令牌端点 https://openapi.alipan.com/oauth/access_token，与 OneDrive 的
 * msauth:// 回跳是同一类「先跳官方页、再跳回 App」的官方渠道。
 *
 * **退集（兜底）**：
 * - 系统浏览器授权页打不开 / 加载失败 -> [onBrowserLaunchFailed] 切到 [LoginState.SystemBrowserFallback]，
 *   界面用系统浏览器再打开官方登录页；二级退集保留原风控扫码提示 [LoginState.RiskControlFallbackQr]，
 *   不硬绕风控。
 *
 * 安全红线：不记录、不回传明文令牌到日志/仓库；凭据只交给 [onTokenCaptured]。
 */
class AliyunWebLoginController(
    private val onStateChanged: (LoginState) -> Unit,
    private val onTokenCaptured: (CapturedAliyunTokens) -> Unit,
    private val onError: (String) -> Unit,
    /** 授权码 -> 令牌的换发端点（可注入假实现写单测）。 */
    private val codeExchange: suspend (code: String, redirectUri: String) -> CapturedAliyunTokens? =
        { code, redirectUri -> HttpAliyunCodeTokenEndpoint.exchange(code, redirectUri) },
    private val redirectUri: String = ALIYUN_OAUTH_REDIRECT_URI,
    private val stateProvider: () -> String = { UUID.randomUUID().toString() },
) {

    sealed class LoginState {
        /** 已展示协议 / 风险告知，等待用户勾选同意后再打开系统浏览器。 */
        object RiskWarning : LoginState()
        /** 正在用系统浏览器打开阿里云盘官方授权页。 */
        object OpeningSystemBrowserLogin : LoginState()
        /**
         * 退集：系统浏览器授权页打不开 / 加载失败。界面用系统浏览器打开官方登录页，
         * 并提示可改用官方 App 扫码（二级退集）。
         */
        data class SystemBrowserFallback(val reason: String) : LoginState()
        /** 二级退集：官方风控强制要求扫码。**不是默认路径**。 */
        object RiskControlFallbackQr : LoginState()
        /** 已在官方页拿到授权码、正在换发令牌。 */
        object TokenCaptured : LoginState()
        /** 被拦截或无法取得令牌：已停下，不硬绕。 */
        data class Blocked(val reason: String) : LoginState()
    }

    @Volatile
    private var captured = false

    /** 本次授权请求生成的 state（CSRF 防护）；redirect 回来时原样校验。 */
    private var redirectState: String? = null

    /** 实际用于本次跳转的回跳地址（便于测试与调试）。 */
    val redirectUriUsed: String get() = redirectUri

    /** 生成但尚未完成的授权 state。 */
    val currentRedirectState: String? get() = redirectState

    /** 构造本次跳转的官方 OAuth 授权 URL（对齐 alipan 官方 authorize 端点参数）。 */
    fun buildAuthorizeUrl(): String {
        val state = redirectState ?: stateProvider().also { redirectState = it }
        val params = listOf(
            "client_id=" + encodeParam(ALIYUN_WEB_CLIENT_ID),
            "redirect_uri=" + encodeParam(redirectUri),
            "scope=" + encodeParam(ALIYUN_OAUTH_SCOPE),
            "response_type=" + encodeParam(ALIYUN_OAUTH_RESPONSE_TYPE),
            "state=" + encodeParam(state),
        )
        return ALIYUN_OAUTH_AUTHORIZE_URL + "?" + params.joinToString("&")
    }

    /** URL 查询参数编码（不用 android.net.Uri，纯 Kotlin 单测可跑）。 */
    private fun encodeParam(value: String): String =
        runCatching { java.net.URLEncoder.encode(value, "UTF-8") }.getOrDefault(value)

    /** 用户勾选协议同意后调用：用系统浏览器打开官方授权页。 */
    fun startSystemBrowserLogin(launchBrowser: (String) -> Unit) {
        captured = false
        val url = buildAuthorizeUrl()
        onStateChanged(LoginState.OpeningSystemBrowserLogin)
        launchBrowser(url)
    }

    /** 系统浏览器授权页打不开 / 加载失败：切到系统浏览器打开官方登录页的退集。 */
    fun onBrowserLaunchFailed(reason: String) {
        if (captured) return
        onStateChanged(LoginState.SystemBrowserFallback(reason))
    }

    /** 二级退集：用户主动改用官方 App 扫码。 */
    fun requestQrFallback() {
        if (captured) return
        onStateChanged(LoginState.RiskControlFallbackQr)
    }

    /** 官方按自定义 scheme 回跳后调用：解析授权码并换发令牌。 */
    suspend fun handleRedirect(redirectUrl: String?) {
        if (captured) return
        if (redirectUrl.isNullOrBlank()) return
        if (AliyunLoginRiskDetector.isRiskControlUrl(redirectUrl)) {
            // 官方风控（验证码 / 扫码验证）拦截：走扫码兜底，不硬绕。
            requestQrFallback()
            return
        }
        val code = extractQueryParam(redirectUrl, "code").takeIf { !it.isNullOrBlank() }
        if (code == null) {
            // 不是我们的授权回调（例如用户取消、回到了官方首页）：不处理、不切状态。
            return
        }
        val returnedState = extractQueryParam(redirectUrl, "state")
        val expected = redirectState
        if (expected != null && !returnedState.isNullOrBlank() && returnedState != expected) {
            val reason = "登录回调状态校验失败，请重新登录。"
            onStateChanged(LoginState.Blocked(reason))
            onError(reason)
            return
        }
        val tokens = try {
            codeExchange(code, redirectUri)
        } catch (e: Exception) {
            null
        }
        if (tokens == null || tokens.refreshToken.isBlank()) {
            val reason = "登录令牌换取失败，请重试或改用官方 App 扫码。"
            onStateChanged(LoginState.Blocked(reason))
            onError(reason)
            return
        }
        accept(tokens)
    }

    /** 明确失败并停下（例如被风控拦截）。 */
    fun block(reason: String) {
        onStateChanged(LoginState.Blocked(reason))
        onError(reason)
    }

    private fun accept(tokens: CapturedAliyunTokens) {
        if (captured) return
        captured = true
        onStateChanged(LoginState.TokenCaptured)
        onTokenCaptured(tokens)
    }

    private fun extractQueryParam(url: String, name: String): String? {
        val queryStart = url.indexOf('?')
        if (queryStart < 0) return null
        val query = url.substring(queryStart + 1)
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq < 0) continue
            if (pair.substring(0, eq) != name) continue
            val raw = pair.substring(eq + 1)
            return runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        }
        return null
    }

    companion object {
        /** OAuth 授权端点（官方 OpenAPI）。 */
        const val ALIYUN_OAUTH_AUTHORIZE_URL = "https://openapi.alipan.com/oauth/authorize"

        /** 申请授权范围（官方开放平台文档示例值）。 */
        const val ALIYUN_OAUTH_SCOPE = "user:base,file:all:read"

        /** 仅支持 code（授权码模式）。 */
        const val ALIYUN_OAUTH_RESPONSE_TYPE = "code"

        /** 自定义回跳 scheme（对齐 OneDrive 的 msauth://）。 */
        const val ALIYUN_LOGIN_REDIRECT_SCHEME = "aliyunlogin"

        /** 自定义回跳 host。 */
        const val ALIYUN_LOGIN_REDIRECT_HOST = "oauth"

        /** 自定义回跳 path。 */
        const val ALIYUN_LOGIN_REDIRECT_PATH = "/callback"

        /** 完整回跳地址：官方授权后按此地址跳回 App。 */
        const val ALIYUN_OAUTH_REDIRECT_URI =
            "$ALIYUN_LOGIN_REDIRECT_SCHEME://$ALIYUN_LOGIN_REDIRECT_HOST$ALIYUN_LOGIN_REDIRECT_PATH"

        /** 官方登录页（退集 / 风控兜底打开用）。 */
        const val OFFICIAL_LOGIN_ENTRY_URL = "https://www.alipan.com/"

        /** 协议复选框前缀（标题单独成可点节点，见 [AGREEMENT_TITLE]。）。 */
        const val AGREEMENT_PREFIX = "我已阅读并同意"

        /** 协议复选框的书名号标题，蓝色可点，点开 / 收起协议详情长文。 */
        const val AGREEMENT_TITLE = "《阿里云盘登录服务说明》"

        /** 协议 / 风险告知长文：以「定心丸」的方式写清边界与免责，不甩锅、不吓唬。 */
        val AGREEMENT_TEXT = """
            这份说明想让你先心里有底：接入阿里云盘，是把你的官方账号交给这个 App 用来存取你自己的照片；它不是把你的照片交给我们，而是用你阿里云盘的额度来存你自己的相册。

            这个 App 具体拿这个账号做什么：
            - 只在你的授权下，用官方开放接口读写你的阿里云盘目录：浏览相册、把选中的照片上传到你指定的目录、按需下载或预览；
            - 登录态（令牌）只保存在你这台设备的加密存储里，用来在需要时自动续期；我们不会把它上传、也不会交给任何第三方；
            - 你可以随时在云盘中心一键退出登录，本地登录态会立即清除，云端文件不受影响。

            关于登录方式与边界，坦白讲清楚：
            - 这是标准的网页授权登录：跳转到阿里云盘官方的授权页面，由你本人在官方页面上确认授权，App 只负责接回授权结果。它不是官方 SDK 直连，登录页面的样式与流程都由官方决定；
            - 官方政策可能调整，届时以官方页面为准；若授权方式变化，你可能需要重新授权一次；
            - 你用的是自己的账号和云盘额度，正常存取自己的照片不会有问题，不会影响账号本身；
            - 但请不要用它存违规内容、绕过官方限制、或异常高频调用；这种情况下即使换成任何第三方工具，官方也可能限制该账号，属账号本身的合规风险；
            - 我们不会主动把你的令牌、照片内容发给任何第三方；照片始终存放在你自己的阿里云盘里，这个 App 只是帮你管理。

            简单说：存你的照片、用你自己的云盘、随时可以退出；如果官方授权页面或政策有变化，请以官方说明为准。
        """.trimIndent()

        /** 旧风险告知文案的等价提示（保留给单测与风控文案引用）。 */
        const val RISK_WARNING_MESSAGE =
            "风险提示：阿里云盘登录走官方网页授权，属标准网页授权方式、非官方 SDK 直连，可能不在官方服务条款的支持范围内，官方政策可能调整；" +
                "备用公共中继方案会将 refresh_token 发送给第三方服务器。请知悉后再决定是否接入。"

        /** 风控兜底提示（二级退集）。 */
        const val QR_FALLBACK_MESSAGE =
            "当前登录被官方风控拦截，需用官方阿里云盘 App 扫码登录（可稍后重试系统浏览器登录）。"
    }
}

/**
 * 授权码换令牌端点（官方 OpenAPI），可注入假实现写单测。
 * 与 OneDrive 的 acquireTokenByAuthorizationCode 同类：用 code 换 access_token / refresh_token。
 */
interface AliyunCodeTokenEndpoint {
    suspend fun exchange(code: String, redirectUri: String): CapturedAliyunTokens?
}

/** 官方授权码换令牌端点实现；响应里的 refresh_token 会轮换，由调用方负责存新值。 */
object HttpAliyunCodeTokenEndpoint : AliyunCodeTokenEndpoint {

    private const val CODE_GRANT_TYPE = "authorization_code"

    override suspend fun exchange(code: String, redirectUri: String): CapturedAliyunTokens? =
        withContext(Dispatchers.IO) {
            try {
                val payload = JSONObject()
                    .put("client_id", ALIYUN_WEB_CLIENT_ID)
                    .put("grant_type", CODE_GRANT_TYPE)
                    .put("code", code)
                    .put("redirect_uri", redirectUri)
                    .toString()
                val request = Request.Builder()
                    .url(HttpAliyunTokenEndpoint.DEFAULT_ENDPOINT_URL)
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                OkHttpClient().newCall(request).execute().use { response ->
                    val raw = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext null
                    }
                    val json = JSONObject(raw)
                    val accessToken = json.optString("access_token")
                    val refreshToken = json.optString("refresh_token")
                    val expiresIn = json.optLong("expires_in", 0L)
                    if (accessToken.isBlank() || refreshToken.isBlank()) {
                        null
                    } else {
                        CapturedAliyunTokens(
                            refreshToken = refreshToken,
                            accessToken = accessToken,
                            expiresInSeconds = expiresIn,
                        )
                    }
                }
            } catch (e: Exception) {
                null
            }
        }

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
}

/**
 * 系统浏览器登录回跳总线：官方按自定义 scheme 回跳 -> [AliyunLoginCallbackActivity] 发布 -> 登录页订阅并处理。
 * 用 CONFLATED 通道：登录页不在前台时只保留最后一次回跳，回到前台立刻拿到。
 */
object AliyunLoginRedirectBus {

    private val channel = Channel<String>(Channel.CONFLATED)

    /** 回调 Activity 收到回跳后发布回调地址。 */
    fun publish(redirectUrl: String) {
        if (redirectUrl.isBlank()) return
        channel.trySend(redirectUrl)
    }

    /** 登录页订阅回跳流。 */
    fun observe(): Flow<String> = channel.receiveAsFlow()
}

/** 用系统浏览器（Custom Tab / ACTION_VIEW）打开授权页；对齐 OneDrive 的系统浏览器登录。 */
fun buildAliyunSystemBrowserIntent(authorizeUrl: String): Intent =
    CustomTabsIntent.Builder().build().intent.apply {
        action = Intent.ACTION_VIEW
        data = Uri.parse(authorizeUrl)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

/** 兜底打开：系统浏览器打不开授权页时，直接用 ACTION_VIEW 打开官方登录页。 */
fun buildAliyunFallbackIntent(officialUrl: String): Intent =
    Intent(Intent.ACTION_VIEW, Uri.parse(officialUrl)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

/** 判断当前是否有可处理该 Intent 的浏览器，供退集分支使用。 */
fun canHandleAliyunBrowser(context: Context, intent: Intent): Boolean =
    context.packageManager.resolveActivity(intent, 0) != null

object AliyunLoginRiskDetector {
    private val RISK_URL_MARKERS = listOf(
        "captcha", "risk", "punish", "sec.aliyun.com", "baxia", "nc.aliyun.com",
        "qrlogin", "qrcode/login"
    )
    private val RISK_TEXT_MARKERS = listOf(
        "扫码验证", "扫码登录", "安全验证", "滑动验证", "验证码", "风险", "请使用阿里云盘App扫码"
    )

    fun isRiskControlUrl(url: String?): Boolean {
        val lower = url?.lowercase().orEmpty()
        if (lower.isBlank()) return false
        return RISK_URL_MARKERS.any { lower.contains(it) }
    }

    fun isRiskControlPageText(text: String?): Boolean {
        val raw = text.orEmpty()
        if (raw.isBlank()) return false
        return RISK_TEXT_MARKERS.any { raw.contains(it) }
    }
}

/** 从 WebView localStorage / URL 中提取 refresh_token（不落日志、不落盘明文）。 */
object AliyunRefreshTokenExtractor {
    fun extractFromLocalStorageDump(raw: String?): CapturedAliyunTokens? {
        val text = unwrapWebViewJsString(raw)
        if (text.isBlank() || text == "{}" || text == "null") return null
        extractFromJson(text)?.let { return it }
        // 有时值是嵌套 JSON 字符串，整体再扫一次。
        val nested = Regex("\\\"refresh_token\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"")
            .find(text)?.groupValues?.getOrNull(1)
        if (!nested.isNullOrBlank()) {
            val access = Regex("\\\"access_token\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"")
                .find(text)?.groupValues?.getOrNull(1).orEmpty()
            return CapturedAliyunTokens(refreshToken = nested, accessToken = access)
        }
        return null
    }

    fun extractFromJson(text: String?): CapturedAliyunTokens? {
        val raw = text?.trim().orEmpty()
        if (raw.isBlank()) return null
        return runCatching {
            val obj = org.json.JSONObject(raw)
            // 先看顶层，再看常见嵌套键。
            directTokens(obj) ?: nestedTokens(obj)
        }.getOrNull()
    }

    fun extractFromUrl(url: String?): CapturedAliyunTokens? {
        val raw = url.orEmpty()
        if (raw.isBlank()) return null
        val refresh = queryParam(raw, "refresh_token") ?: return null
        if (refresh.isBlank()) return null
        return CapturedAliyunTokens(
            refreshToken = refresh,
            accessToken = queryParam(raw, "access_token").orEmpty(),
            expiresInSeconds = queryParam(raw, "expires_in")?.toLongOrNull() ?: 0L
        )
    }

    private fun directTokens(obj: org.json.JSONObject): CapturedAliyunTokens? {
        val refresh = obj.optString("refresh_token", "").ifBlank {
            obj.optString("refreshToken", "")
        }
        if (refresh.isBlank()) return null
        val access = obj.optString("access_token", "").ifBlank { obj.optString("accessToken", "") }
        val expires = obj.optLong("expires_in", obj.optLong("expiresIn", 0L))
        return CapturedAliyunTokens(refreshToken = refresh, accessToken = access, expiresInSeconds = expires)
    }

    private fun nestedTokens(obj: org.json.JSONObject): CapturedAliyunTokens? {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = obj.opt(key) ?: continue
            when (value) {
                is org.json.JSONObject -> directTokens(value)?.let { return it }
                is String -> {
                    val trimmed = value.trim()
                    if (trimmed.startsWith("{") && trimmed.contains("refresh_token")) {
                        extractFromJson(trimmed)?.let { return it }
                    }
                }
            }
        }
        return null
    }

    private fun queryParam(url: String, name: String): String? {
        val regex = Regex("[?&#]" + Regex.escape(name) + "=([^&#]+)")
        val encoded = regex.find(url)?.groupValues?.getOrNull(1) ?: return null
        return runCatching { java.net.URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded)
    }

    private fun unwrapWebViewJsString(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.length >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            return runCatching {
                org.json.JSONArray("[$text]").optString(0, text)
            }.getOrDefault(text.removeSurrounding("\""))
        }
        return text
    }
}
