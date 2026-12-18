package com.example.yumoflatimagemanager.ui.screens

import android.webkit.WebView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController.LoginState
import com.example.yumoflatimagemanager.auth.configureForAliyunOfficialLogin
import com.example.yumoflatimagemanager.ui.cloud.AliyunLoginFlow
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_ADD_ALIYUN_LABEL
import com.example.yumoflatimagemanager.ui.components.AppMessageBus

/**
 * 阿里云盘应用内登录页（Item 388 第 4 步）：风险告知 → 确认后加载官方网页登录 → 拿 token 落库。
 *
 * 页面只渲染 [AliyunLoginFlow] 的状态：入口不再置灰、不跳外部 App、默认不是扫码；
 * 风控命中停在兜底提示，落库/保存失败停在 [LoginState.Blocked] 并显示原因，不静默返回。
 */
@Composable
fun SettingsAliyunLoginScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var state by remember { mutableStateOf<LoginState>(LoginState.RiskWarning) }
    val flow = remember(viewModel) {
        AliyunLoginFlow(
            persistAccount = { tokens -> viewModel.cloudCompleteAliyunLogin(tokens) },
            onStateChanged = { state = it },
            onAccountLinked = {
                AppMessageBus.show("已接入阿里云盘账号")
                viewModel.refreshCloudAccounts()
                viewModel.navigateToSettingsEntry(SettingsEntry.CLOUD_CENTER)
            },
            onError = { reason ->
                AppMessageBus.show(reason, kind = AppMessageBus.NoticeKind.ERROR)
            },
        )
    }
    val webView = remember {
        WebView(context).apply { configureForAliyunOfficialLogin(flow.controller) }
    }
    DisposableEffect(Unit) {
        onDispose { webView.destroy() }
    }

    val backToCloudCenter: () -> Unit = {
        viewModel.navigateToSettingsEntry(SettingsEntry.CLOUD_CENTER)
    }

    SettingsSubPage(
        title = CLOUD_ADD_ALIYUN_LABEL,
        onBack = backToCloudCenter,
        modifier = modifier,
    ) {
        AliyunLoginContent(
            state = state,
            onConfirmRisk = { flow.confirmRisk { url -> webView.loadUrl(url) } },
            onRetryOfficialLogin = { flow.retryOfficialLogin { url -> webView.loadUrl(url) } },
            onBack = backToCloudCenter,
            modifier = Modifier.fillMaxWidth(),
            webViewSlot = {
                AndroidView(
                    factory = { webView },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(520.dp),
                )
            },
        )
    }
}

/** 页面内容（纯状态渲染，便于 Compose 测试与 Roborazzi 截图基线）。 */
@Composable
internal fun AliyunLoginContent(
    state: LoginState,
    onConfirmRisk: () -> Unit,
    onRetryOfficialLogin: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    webViewSlot: @Composable () -> Unit = {},
) {
    Column(modifier = modifier.padding(horizontal = 16.dp)) {
        Spacer(modifier = Modifier.height(16.dp))
        when (state) {
            is LoginState.RiskWarning -> {
                Text(
                    text = "接入前请阅读风险提示",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = AliyunWebLoginController.RISK_WARNING_MESSAGE,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("aliyun_login_risk_warning"),
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onConfirmRisk,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("aliyun_login_confirm"),
                ) { Text("我已了解，继续") }
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("aliyun_login_cancel"),
                ) { Text("取消") }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "继续后会在应用内打开阿里云盘官方网页，使用账号密码或手机验证码登录（不跳外部 App、不默认扫码）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            is LoginState.LoadingOfficialLogin -> {
                Text(
                    text = "正在打开阿里云盘官方登录页…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("aliyun_login_loading"),
                )
                Spacer(modifier = Modifier.height(8.dp))
                webViewSlot()
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("aliyun_login_back"),
                ) { Text("返回云盘中心") }
            }

            is LoginState.AwaitingUserLogin -> {
                Text(
                    text = "请在下方官方页面完成登录（账号密码或手机验证码）。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("aliyun_login_awaiting"),
                )
                Spacer(modifier = Modifier.height(8.dp))
                webViewSlot()
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("aliyun_login_back"),
                ) { Text("返回云盘中心") }
            }

            is LoginState.TokenCaptured -> {
                Text(
                    text = "已拿到登录凭据，正在保存…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("aliyun_login_saving"),
                )
            }

            is LoginState.RiskControlFallbackQr -> {
                Text(
                    text = "安全验证",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = AliyunWebLoginController.QR_FALLBACK_MESSAGE,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("aliyun_login_qr_fallback"),
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onRetryOfficialLogin,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("aliyun_login_retry"),
                ) { Text("重试网页登录") }
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("aliyun_login_back"),
                ) { Text("返回云盘中心") }
            }

            is LoginState.Blocked -> {
                Text(
                    text = "登录未完成",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = state.reason,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("aliyun_login_blocked_reason"),
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onRetryOfficialLogin,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("aliyun_login_retry"),
                ) { Text("重试网页登录") }
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("aliyun_login_back"),
                ) { Text("返回云盘中心") }
            }
        }
        Spacer(modifier = Modifier.height(32.dp))
    }
}
