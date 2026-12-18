package com.example.yumoflatimagemanager.ui.cloud

import com.example.yumoflatimagemanager.auth.AliyunWebLoginController
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController.LoginState
import com.example.yumoflatimagemanager.auth.CapturedAliyunTokens

/**
 * 阿里云盘应用内登录页的流程编排（Item 388 第 4 步）。
 *
 * 纯 Kotlin 状态机（不依赖 Android / Compose）：风险告知 → 用户确认 → 官方网页登录 →
 * 拿到 refresh_token 落库 → 回到云盘中心。
 *
 * 硬规矩：
 * - 风险告知未确认前不加载官方网页、不响应网页回调；
 * - 默认走官方网页账号密码 / 手机验证码登录，不跳外部 App、不默认扫码；
 * - 风控命中只停在 [AliyunWebLoginController.LoginState.RiskControlFallbackQr] 兜底提示；
 * - 落库失败 / 被拦截都显式停在失败态（状态 + onError），不静默返回。
 */
class AliyunLoginFlow(
    /** 拿到 refresh_token 后落库并写账号行；成功返回账号行 id，失败返回 null。 */
    private val persistAccount: (CapturedAliyunTokens) -> String?,
    private val onStateChanged: (LoginState) -> Unit = {},
    private val onAccountLinked: (String) -> Unit = {},
    private val onError: (String) -> Unit = {},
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
        onError = { reason -> onError(reason) }
    )

    /** 用户在风险告知页点「继续」后才加载官方网页。 */
    fun confirmRisk(loadUrl: (String) -> Unit) {
        if (riskAcknowledged) return
        riskAcknowledged = true
        controller.startOfficialLogin(loadUrl)
    }

    /** 风控兜底 / 失败态点「重试网页登录」。 */
    fun retryOfficialLogin(loadUrl: (String) -> Unit) {
        if (!riskAcknowledged) return
        controller.startOfficialLogin(loadUrl)
    }

    fun onPageStarted(url: String?) {
        if (riskAcknowledged) controller.onPageStarted(url)
    }

    fun onPageFinished(url: String?, evaluateJavascript: (String, (String?) -> Unit) -> Unit) {
        if (riskAcknowledged) controller.onPageFinished(url, evaluateJavascript)
    }

    fun onRequestUrl(url: String?) {
        if (riskAcknowledged) controller.onRequestUrl(url)
    }

    fun onLocalStorageProbeResult(raw: String?) {
        if (riskAcknowledged) controller.onLocalStorageProbeResult(raw)
    }

    fun onVisibleTextSnapshot(text: String?) {
        if (riskAcknowledged) controller.onVisibleTextSnapshot(text)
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
