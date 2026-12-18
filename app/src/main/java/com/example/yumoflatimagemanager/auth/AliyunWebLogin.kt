package com.example.yumoflatimagemanager.auth

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * 阿里云盘网页登录（Item 388 第 2 步）：**应用内** WebView 打开官方网页登录页，用户在应用内输入账号/密码
 * （或手机号验证码）。**不跳外部应用、不截图、不默认扫码**。
 *
 * 登录成功后，网页登录态会落在 WebView 的 localStorage / 会话里；本控制器在页面加载完成后主动读取
 * localStorage，并同时拦截带 token 的请求 URL，从中提取 refresh_token 回调给 [AliyunPanAuthSource]。
 *
 * **风控兜底**：仅当检测到官方风控/验证码强制页（滑块/扫码验证）时，才把状态切到 [LoginState.RiskControlFallbackQr]，
 * 界面需明确提示“需用官方阿里云盘 App 扫码”；默认路径绝不是扫码。
 *
 * 安全红线：不记录、不回传明文令牌到日志/仓库；凭据只交给 [onTokenCaptured]。
 */
class AliyunWebLoginController(
    private val onStateChanged: (LoginState) -> Unit,
    private val onTokenCaptured: (CapturedAliyunTokens) -> Unit,
    private val onError: (String) -> Unit
) {
    sealed class LoginState {
        /** 已展示封号/隐私风险告知，等待用户确认后再进入网页登录。 */
        object RiskWarning : LoginState()
        /** 正在加载官方网页登录页，用户可在应用内输入账号/密码或手机号验证码。 */
        object LoadingOfficialLogin : LoginState()
        /** 官方登录页已就绪，等待用户在应用内完成登录。 */
        object AwaitingUserLogin : LoginState()
        /** 已在应用内拿到 refresh_token，正在收尾。 */
        object TokenCaptured : LoginState()
        /**
         * 兜底：官方风控强制要求扫码。**不是默认路径**。
         * 界面必须明确提示“需用官方阿里云盘 App 扫码”，并提示用户可稍后重试网页登录。
         */
        object RiskControlFallbackQr : LoginState()
        /** 网页登录被风控拦截或无法取得 refresh_token：已停下，不硬绕。 */
        data class Blocked(val reason: String) : LoginState()
    }

    @Volatile
    private var captured = false

    /** 用户确认风险告知后调用，开始加载官方网页登录页。 */
    fun startOfficialLogin(loadUrl: (String) -> Unit) {
        captured = false
        onStateChanged(LoginState.LoadingOfficialLogin)
        loadUrl(OFFICIAL_LOGIN_ENTRY_URL)
    }

    /** WebView 每次页面开始加载时调用：识别风控页。 */
    fun onPageStarted(url: String?) {
        val safeUrl = url.orEmpty()
        if (safeUrl.isBlank()) return
        if (AliyunLoginRiskDetector.isRiskControlUrl(safeUrl)) {
            // 风控页：不硬绕，切到扫码兜底提示（仅兜底）。
            onStateChanged(LoginState.RiskControlFallbackQr)
        }
    }

    /** WebView 页面加载完成时调用：尝试从 localStorage 提取 refresh_token。 */
    fun onPageFinished(url: String?, evaluateJavascript: (String, (String?) -> Unit) -> Unit) {
        val safeUrl = url.orEmpty()
        if (safeUrl.isBlank()) return
        if (AliyunLoginRiskDetector.isRiskControlUrl(safeUrl)) {
            onStateChanged(LoginState.RiskControlFallbackQr)
            return
        }
        if (safeUrl.startsWith(OFFICIAL_WEB_ORIGIN) || safeUrl.startsWith(OFFICIAL_LOGIN_ORIGIN)) {
            if (!captured) onStateChanged(LoginState.AwaitingUserLogin)
            probeLocalStorage(evaluateJavascript)
        }
    }

    /** WebView 拦截到请求时调用：部分网页登录会把 token 带在回跳 URL/请求参数里。 */
    fun onRequestUrl(url: String?) {
        if (captured) return
        val hit = AliyunRefreshTokenExtractor.extractFromUrl(url) ?: return
        accept(hit)
    }

    /** JS 读取 localStorage 的回调结果（可为 JSON 字符串或被 WebView 再次引号包裹的字符串）。 */
    fun onLocalStorageProbeResult(raw: String?) {
        if (captured) return
        val hit = AliyunRefreshTokenExtractor.extractFromLocalStorageDump(raw) ?: return
        accept(hit)
    }

    /** 风控页人工可见文本探测（可选）：命中时切换到扫码兜底提示。 */
    fun onVisibleTextSnapshot(text: String?) {
        if (captured) return
        if (AliyunLoginRiskDetector.isRiskControlPageText(text)) {
            onStateChanged(LoginState.RiskControlFallbackQr)
        }
    }

    /** 明确失败并停下（例如拿不到 refresh_token / 页面不可用）。 */
    fun block(reason: String) {
        onStateChanged(LoginState.Blocked(reason))
        onError(reason)
    }

    private fun probeLocalStorage(evaluateJavascript: (String, (String?) -> Unit) -> Unit) {
        // 只读取本地会话存储中的 token 字段；不把结果写日志。
        evaluateJavascript(LOCAL_STORAGE_PROBE_JS) { value -> onLocalStorageProbeResult(value) }
    }

    private fun accept(tokens: CapturedAliyunTokens) {
        if (captured) return
        if (tokens.refreshToken.isBlank()) return
        captured = true
        onStateChanged(LoginState.TokenCaptured)
        onTokenCaptured(tokens)
    }

    companion object {
        /** 官方网页入口（主站），不是硬编码 passport 跳转链接；登录/风控由官方页面自行决定。 */
        const val OFFICIAL_LOGIN_ENTRY_URL = "https://www.alipan.com/"
        const val OFFICIAL_WEB_ORIGIN = "https://www.alipan.com"
        const val OFFICIAL_LOGIN_ORIGIN = "https://passport.alipan.com"

        /**
         * 读取 localStorage 中可能承载登录态的键。第三方 aliyunpan 工具从网页 localStorage 取 refresh_token，
         * 这里做只读探测：取固定键 + 扫描所有键值，返回 JSON 字符串供本地提取器解析。
         */
        const val LOCAL_STORAGE_PROBE_JS = """
            (function() {
              try {
                var keys = [];
                for (var i = 0; i < localStorage.length; i++) { keys.push(localStorage.key(i)); }
                var pick = {};
                var wanted = ['token','refresh_token','loginBiz','aliyun_drive_token','token_info'];
                for (var j = 0; j < wanted.length; j++) {
                  var k = wanted[j];
                  var v = localStorage.getItem(k);
                  if (v) { pick[k] = v; }
                }
                for (var m = 0; m < keys.length; m++) {
                  var kk = keys[m];
                  if (!kk) continue;
                  if (pick[kk]) continue;
                  var vv = localStorage.getItem(kk);
                  if (vv && vv.indexOf('refresh_token') >= 0) { pick[kk] = vv; }
                }
                return JSON.stringify(pick);
              } catch (e) {
                return "{}";
              }
            })();
        """.trimIndent()

        /** 接入前必须展示的风险告知（封号/隐私）。 */
        const val RISK_WARNING_MESSAGE =
            "风险提示：阿里云盘网页登录接入使用第三方/逆向登录方式，可能违反平台规则，存在账号被限制或封禁风险；" +
                "你的登录凭据仅在应用内用于获取云盘访问令牌，令牌会加密保存在本机，但仍建议使用小号/备用盘。继续即表示你已知悉并自愿承担风险。"

        /** 风控兜底提示：仅在官方强制扫码时展示。 */
        const val QR_FALLBACK_MESSAGE =
            "官方网页登录触发了风控验证，当前无法在应用内完成账号密码登录。" +
                "仅在这种情况下可改用官方阿里云盘 App 扫码兜底（需用官方阿里云盘 App 扫码）；也可稍后重试网页登录。"
    }
}

/** 配置承载阿里云盘网页登录的 WebView：启用 JS/DOM 存储，不暴露明文令牌。 */
@SuppressLint("SetJavaScriptEnabled")
fun WebView.configureForAliyunOfficialLogin(controller: AliyunWebLoginController) {
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.databaseEnabled = true
    CookieManager.getInstance().setAcceptCookie(true)
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
    webViewClient = object : WebViewClient() {
        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
            controller.onPageStarted(url)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            controller.onPageFinished(url) { js, cb ->
                val target = view ?: return@onPageFinished cb(null)
                // evaluateJavascript 必须在主线程。
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    target.evaluateJavascript(js, cb)
                } else {
                    Handler(Looper.getMainLooper()).post { target.evaluateJavascript(js, cb) }
                }
            }
        }

        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            controller.onRequestUrl(request?.url?.toString())
            return false
        }
    }
}

/** 识别阿里云盘官方风控/强制验证页面。 */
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
