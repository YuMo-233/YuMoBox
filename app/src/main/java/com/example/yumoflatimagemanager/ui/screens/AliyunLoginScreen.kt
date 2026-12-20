package com.example.yumoflatimagemanager.ui.screens

import android.content.ActivityNotFoundException
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.auth.AliyunLoginRedirectBus
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController
import com.example.yumoflatimagemanager.auth.AliyunWebLoginController.LoginState
import com.example.yumoflatimagemanager.auth.buildAliyunFallbackIntent
import com.example.yumoflatimagemanager.auth.buildAliyunSystemBrowserIntent
import com.example.yumoflatimagemanager.ui.cloud.AliyunLoginFlow
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_ADD_ALIYUN_LABEL
import com.example.yumoflatimagemanager.ui.components.AppMessageBus

/** 协议同意复选框的测试标签。 */
const val ALIYUN_LOGIN_AGREE_CHECKBOX_TAG = "aliyun_login_agree_checkbox"

/** 协议书名号标题（可点展开详情）的测试标签。 */
const val ALIYUN_LOGIN_AGREEMENT_TITLE_TAG = "aliyun_login_agreement_title"

/** 阿里云盘登录页（Item 469 任务一 / 二，对齐 OneDrive）。
 *
 * 入口只渲染 [AliyunLoginFlow] 的状态：默认**系统浏览器**打开官方 OAuth 授权页，
 * 不应用内 WebView、默认不是扫码；协议勾选后才打开系统浏览器；
 * 授权页打不开走系统浏览器打开官方登录页的退集，风控只停在扫码兜底；失败显式停在 [LoginState.Blocked]。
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

    /** 用系统浏览器打开授权页；没有可用浏览器就走退集。 */
    val launchBrowser: (String) -> Unit = { url ->
        try {
            context.startActivity(buildAliyunSystemBrowserIntent(url))
        } catch (e: ActivityNotFoundException) {
            flow.onAuthorizeFailed("系统浏览器无法打开阿里云盘授权页。")
        }
    }

    /** 订阅官方自定义 scheme 回跳，交给流程换授权码。 */
    LaunchedEffect(Unit) {
        AliyunLoginRedirectBus.observe().collect { url ->
            flow.onRedirect(url)
        }
    }

    val backToCloudCenter: () -> Unit = {
        viewModel.navigateToSettingsEntry(SettingsEntry.CLOUD_CENTER)
    }

    val openOfficialPage: () -> Unit = {
        try {
            context.startActivity(
                buildAliyunFallbackIntent(AliyunWebLoginController.OFFICIAL_LOGIN_ENTRY_URL)
            )
        } catch (e: ActivityNotFoundException) {
            AppMessageBus.show("系统浏览器无法打开，请改用官方 App 扫码登录。", kind = AppMessageBus.NoticeKind.ERROR)
        }
    }

    SettingsSubPage(
        title = CLOUD_ADD_ALIYUN_LABEL,
        onBack = backToCloudCenter,
        modifier = modifier,
    ) {
        AliyunLoginContent(
            state = state,
            onConfirmRisk = { flow.confirmRisk(launchBrowser) },
            onRetryAuthorizeBrowser = { flow.retryAuthorizeBrowser(launchBrowser) },
            onOpenOfficialPage = openOfficialPage,
            onQrFallback = { flow.onQrFallback() },
            onBack = backToCloudCenter,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 页面内容（纯状态渲染，便于 Compose 测试与 Roborazzi 截图基线）。 */
@Composable
internal fun AliyunLoginContent(
    state: LoginState,
    onConfirmRisk: () -> Unit,
    onRetryAuthorizeBrowser: () -> Unit,
    onOpenOfficialPage: () -> Unit,
    onQrFallback: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .padding(horizontal = 16.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        Spacer(modifier = Modifier.height(16.dp))
        when (state) {
            is LoginState.RiskWarning -> RiskWarningContent(
                onConfirmRisk = onConfirmRisk,
                modifier = Modifier.fillMaxWidth(),
            )

            is LoginState.OpeningSystemBrowserLogin -> {
                Text(
                    text = "正在用系统浏览器打开阿里云盘官方登录页",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.W500,
                )
                Spacer(modifier = Modifier.size(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.size(12.dp))
                    Text(
                        text = "请在系统浏览器中完成阿里云盘登录，完成后会自动返回本页",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            is LoginState.SystemBrowserFallback -> {
                Text(
                    text = "系统浏览器授权页暂时打不开",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.W500,
                )
                Spacer(modifier = Modifier.size(12.dp))
                Text(
                    text = "可以尝试用系统浏览器打开官方登录页，或改用官方 App 扫码登录。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                    text = "原因：" + (state as LoginState.SystemBrowserFallback).reason,
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(modifier = Modifier.size(16.dp))
                Button(onClick = onOpenOfficialPage, modifier = Modifier.fillMaxWidth()) {
                    Text("用系统浏览器打开官方登录页")
                }
                Spacer(modifier = Modifier.size(8.dp))
                TextButton(onClick = onQrFallback, modifier = Modifier.fillMaxWidth()) {
                    Text("改用官方 App 扫码登录")
                }
            }

            is LoginState.RiskControlFallbackQr -> {
                Text(
                    text = "阿里云盘登录",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.W500,
                )
                Spacer(modifier = Modifier.size(12.dp))
                Text(
                    text = AliyunWebLoginController.QR_FALLBACK_MESSAGE,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.size(16.dp))
                Button(onClick = onRetryAuthorizeBrowser, modifier = Modifier.fillMaxWidth()) {
                    Text("重试系统浏览器登录")
                }
                Spacer(modifier = Modifier.size(8.dp))
                TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                    Text("返回云盘中心")
                }
            }

            is LoginState.TokenCaptured -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.size(12.dp))
                    Text(
                        text = "正在保存阿里云盘登录凭据…",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            is LoginState.Blocked -> {
                Text(
                    text = "无法完成阿里云盘登录",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.W500,
                )
                Spacer(modifier = Modifier.size(12.dp))
                Text(
                    text = (state as LoginState.Blocked).reason,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.size(16.dp))
                Button(onClick = onRetryAuthorizeBrowser, modifier = Modifier.fillMaxWidth()) {
                    Text("重试系统浏览器登录")
                }
                Spacer(modifier = Modifier.size(8.dp))
                TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                    Text("返回云盘中心")
                }
            }
        }
    }
}

/**
 * 协议 / 风险告知区（Item 469 任务二）：默认只显示一条勾选框 + 折叠的协议详情。
 * 勾选同意前「开始登录」不可用，不勾选不打开系统浏览器。
 */
@Composable
private fun RiskWarningContent(
    onConfirmRisk: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var agreed by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }

    Text(
        text = "接入前请阅读风险提示",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.W500,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(modifier = Modifier.size(12.dp))
    Text(
        text = "接入阿里云盘用官方开放接口，登录凭据只保存在本机。开始前请先勾选同意协议。",
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(modifier = Modifier.size(12.dp))

    if (expanded) {
        Text(
            text = AliyunWebLoginController.AGREEMENT_TEXT,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.size(12.dp))
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = agreed,
            onCheckedChange = { agreed = it },
            modifier = Modifier.testTag(ALIYUN_LOGIN_AGREE_CHECKBOX_TAG),
        )
        Text(
            text = AliyunWebLoginController.AGREEMENT_PREFIX,
            style = MaterialTheme.typography.bodyMedium,
        )
        // 书名号这一段本身就是可点入口：点了展开 / 收起协议详情，不再单独占用一行按钮。
        Text(
            text = AliyunWebLoginController.AGREEMENT_TITLE,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clickable { expanded = !expanded }
                .testTag(ALIYUN_LOGIN_AGREEMENT_TITLE_TAG),
        )
    }
    Spacer(modifier = Modifier.size(16.dp))

    Button(
        onClick = { if (agreed) onConfirmRisk() },
        enabled = agreed,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("开始登录")
    }
}
