package com.example.yumoflatimagemanager.auth

import android.webkit.WebView

/**
 * 网页版扫码直连（Item 388）：用 WebView 加载阿里云盘主站登录入口，
 * 用户在阿里云盘官方 App 里「扫一扫」确认授权后，从 WebView 里取回登录凭证。
 *
 * **不硬拼裸链接 https://passport.alipan.com/**（该子域对命令行/非浏览器客户端 TLS 握手失败），
 * 一律先加载主站 www.alipan.com（HTTP 200），点登录自动出二维码。
 */
class AliyunWebScan(private val webView: WebView) {

    /** 暴露底层 WebView，供 Compose 通过 AndroidView 复用。 */
    val web: WebView get() = webView

    private val bridge = SyncJavascriptBridge(webView)

    fun start() {
        webView.settings.javaScriptEnabled = true
        webView.loadUrl(ALIYUN_WEB_LOGIN_URL)
    }

    /**
     * 从 WebView 里读取登录态并解析成凭证。
     * 用户用官方 App 扫码确认后调用本方法取回 refresh_token / access_token。
     */
    fun extractCredential(): AliyunCredential? {
        val raw = bridge.evaluateJavascriptSync(JS_READ_LOCAL_STORAGE) ?: return null
        // evaluateJavascript 返回值可能是带外层引号的 JSON 字符串字面量，先还原再解析。
        val payload = unquoteJsonStringLiteral(raw) ?: raw
        return parseAliyunLoginPayload(payload)
    }

    /**
     * 后台轮询取凭证：用户扫码确认后 localStorage 出现 token，取到即回调；超时回调失败。
     * 不在主线程阻塞——evaluateJavascript 由 webView.post 收敛到主线程执行。
     */
    fun startPolling(
        onCredential: (AliyunCredential) -> Unit,
        onFailure: () -> Unit,
        timeoutMillis: Long = 5 * 60 * 1000L,
        pollIntervalMillis: Long = 1_000L,
    ) {
        Thread {
            val started = System.currentTimeMillis()
            while (System.currentTimeMillis() - started < timeoutMillis) {
                val credential = runCatching { extractCredential() }.getOrNull()
                if (credential != null) {
                    runCatching { onCredential(credential) }
                    return@Thread
                }
                runCatching { Thread.sleep(pollIntervalMillis) }
            }
            runCatching { onFailure() }
        }.start()
    }

    fun stop() {
        runCatching { webView.stopLoading() }
        runCatching { webView.destroy() }
    }

    companion object {
        const val ALIYUN_WEB_LOGIN_URL = "https://www.alipan.com/"
        const val LOCAL_STORAGE_TOKEN_KEY = "token"

        private const val JS_READ_LOCAL_STORAGE =
            "JSON.stringify(localStorage.getItem('" + LOCAL_STORAGE_TOKEN_KEY + "') || '')"
    }
}
