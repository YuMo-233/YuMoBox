package com.example.yumoflatimagemanager.auth

/**
 * 用户处置动作（Item 388「不能静默失效」）。界面显式提示并给出三种处置：
 * 手动刷新 / App 自动刷新 / 等待重试。
 */
enum class AuthPromptAction {
    /** 用户手动点刷新。 */
    MANUAL_REFRESH,

    /** 交给 App 后台自动刷新。 */
    AUTO_REFRESH,

    /** 暂时等待自动重试。 */
    WAIT_RETRY,

    /** 引导用户重新扫码授权。 */
    RESCAN,
}

/**
 * 显式提示：界面据此展示标题 + 文案 + 可选动作。绝不默默不可用。
 */
sealed class CloudAuthPrompt {
    object Authorized : CloudAuthPrompt()
    object Silent : CloudAuthPrompt()

    data class NeedsAction(
        val title: String,
        val message: String,
        val actions: List<AuthPromptAction>,
    ) : CloudAuthPrompt()
}

/**
 * 把令牌结果 + 源状态映射成显式提示。
 * 成功 → [CloudAuthPrompt.Authorized]；任何失败/全源不可用 → [CloudAuthPrompt.NeedsAction]。
 */
fun buildCloudAuthPrompt(
    outcome: AuthTokenOutcome,
    allSourcesUnavailable: Boolean,
): CloudAuthPrompt = when (outcome) {
    is AuthTokenOutcome.Success -> CloudAuthPrompt.Authorized
    AuthTokenOutcome.NeedsReauth, AuthTokenOutcome.NotAuthorized -> CloudAuthPrompt.NeedsAction(
        title = "需要阿里云盘重新授权",
        message = "凭证已过期或撤销，请重新扫码登录。",
        actions = listOf(AuthPromptAction.RESCAN, AuthPromptAction.WAIT_RETRY),
    )
    is AuthTokenOutcome.TransientFailure -> CloudAuthPrompt.NeedsAction(
        title = "暂时拿不到令牌",
        message = if (allSourcesUnavailable) {
            "全部授权源暂时不可用，请稍后重试或重新扫码。"
        } else {
            "授权源暂时不可用，正在自动重试。"
        },
        actions = listOf(AuthPromptAction.AUTO_REFRESH, AuthPromptAction.MANUAL_REFRESH, AuthPromptAction.WAIT_RETRY),
    )
}
