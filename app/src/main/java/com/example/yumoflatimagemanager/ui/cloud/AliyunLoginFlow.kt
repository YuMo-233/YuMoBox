package com.example.yumoflatimagemanager.ui.cloud

import com.example.yumoflatimagemanager.auth.CapturedAliyunTokens
import com.example.yumoflatimagemanager.auth.HttpAliyunCodeTokenEndpoint
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController.LoginState

/**
 * 阿里云盘系统浏览器登录页的流程编排（Item 469 任务一 / 二，对齐 OneDrive）。
 *
 * 纯 Kotlin 状态机（不依赖 Android / Compose）：勾选协议 → 系统浏览器打开官方授权页 →
 * 自定义 scheme 回跳 → 用授权码换 refresh_token 落库 → 回到云盘中心。
 *
 * 硬规矩：
 * - 协议未勾选同意前不打开系统浏览器、不响应回跳；
 * - 默认走系统浏览器（Custom Tab / ACTION_VIEW）官方授权，不应用内 WebView、不默认扫码；
 * - 浏览器授权页打不开走系统浏览器官方登录页退集；风控只停在 [LoginState.RiskControlFallbackQr] 二级退集；
 * - 回跳 / 换码失败都显式停在失败态（状态 + onError），不静默返回。
 */
class AliyunLoginFlow(
    /** 拿到 refresh_token 后落库并写账号行；成功返回账号行 id，失败返回 null。 */
    private val persistAccount: (CapturedAliyunTokens) -> String?,
    private val onStateChanged: (LoginState) -> Unit = {},
    private val onAccountLinked: (String) -> Unit = {},
    private val onError: (String) -> Unit = {},
    private val codeExchange: suspend (code: String, redirectUri: String) -> CapturedAliyunTokens? =
        { code, redirectUri -> HttpAliyunCodeTokenEndpoint.exchange(code, redirectUri) },
) {
    var state: LoginState = LoginState.RiskWarning
        private set

    private var riskAcknowledged = false

    val controller: AliyunWebLoginController = AliyunWebLoginController(
        onStateChanged = { next ->
            state = next
            onStateChanged(next)
        },
        onTokenCaptured = { tokens -> handleTokenCaptured(tokens) },
        onError = { reason -> onError(reason) },
        codeExchange = codeExchange,
    )

    /** 用户勾选协议同意后调用：用系统浏览器打开官方授权页。 */
    fun confirmRisk(launchBrowser: (String) -> Unit) {
        if (riskAcknowledged) return
        riskAcknowledged = true
        controller.startSystemBrowserLogin(launchBrowser)
    }

    /** 退集失败后重试：再次用系统浏览器打开官方授权页。 */
    fun retryAuthorizeBrowser(launchBrowser: (String) -> Unit) {
        if (!riskAcknowledged) return
        controller.startSystemBrowserLogin(launchBrowser)
    }

    /** 系统浏览器授权页打不开 / 加载失败：切到系统浏览器打开官方登录页的退集。 */
    fun onAuthorizeFailed(reason: String) {
        controller.onBrowserLaunchFailed(reason)
    }

    /** 官方按自定义 scheme 回跳后调用：解析授权码并换发令牌。 */
    suspend fun onRedirect(redirectUrl: String?) {
        if (!riskAcknowledged) return
        controller.handleRedirect(redirectUrl)
    }

    /** 二级退集：用户改用官方 App 扫码登录。 */
    fun onQrFallback() {
        controller.requestQrFallback()
    }

    fun block(reason: String) = controller.block(reason)

    private fun handleTokenCaptured(tokens: CapturedAliyunTokens) {
        val accountId = runCatching { persistAccount(tokens) }.getOrNull()
        if (accountId.isNullOrBlank()) {
            controller.block(SAVE_FAILED_MESSAGE)
        } else {
            onAccountLinked(accountId)
        }
    }

    companion object {
        const val SAVE_FAILED_MESSAGE = "阿里云盘登录凭据保存失败，请重试。"
    }
}
