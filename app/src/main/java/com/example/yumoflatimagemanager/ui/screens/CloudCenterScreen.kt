package com.example.yumoflatimagemanager.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.auth.AuthPromptAction
import com.example.yumoflatimagemanager.auth.AliyunPanAuthSource
import com.example.yumoflatimagemanager.auth.AliyunWebScan
import com.example.yumoflatimagemanager.auth.AuthSourceHealth
import com.example.yumoflatimagemanager.auth.AliyunCredential
import com.example.yumoflatimagemanager.auth.CloudAuthPrompt
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_ADD_ALIYUN_LABEL
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_ALIYUN_PROMPT_EXPIRED
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_ALIYUN_PROMPT_SOURCE_UNAVAILABLE
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_PRIVACY_HINT
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_ADD_ONEDRIVE_LABEL
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_ALIYUN_ACTION_AUTO
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_ALIYUN_ACTION_MANUAL
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_ALIYUN_ACTION_WAIT
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_ALIYUN_RESCAN_HINT
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_CENTER_EMPTY_NOTE
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_CENTER_EMPTY_TITLE
import com.example.yumoflatimagemanager.ui.cloud.CloudAccountUi
import com.example.yumoflatimagemanager.ui.cloud.CloudProviderGroup
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.ui.cloud.cloudAccountUi
import com.example.yumoflatimagemanager.ui.cloud.cloudProviderGroups
import com.example.yumoflatimagemanager.ui.components.CloudAccountCard

/**
 * 云盘中心（ADR 0057 阶段 3 · 方案 A）：按服务商分组列账号卡，卡上三个操作 + 「添加账号」。
 *
 * 账号维度归这里；相册维度（删除云端备份等）仍在「云媒体」二级页，本页底部给一句跳转说明。
 */
@Composable
fun SettingsCloudCenterScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val accounts by viewModel.cloudAccounts.collectAsState()
    var pendingDelete by remember { mutableStateOf<CloudAccountUi?>(null) }
    var showAliyunPrivacy by remember { mutableStateOf(false) }
    var showAliyunScan by remember { mutableStateOf(false) }

    // Item 388：阿里云盘账号的源级健康状态 → 显式提示（不静默失效）。未授权则无提示。
    val aliyunPrompt: CloudAuthPrompt? = remember(accounts) {
        val aliyun = accounts.firstOrNull { it.provider == CloudProvider.ALIYUN } ?: return@remember null
        val health = runCatching {
            AliyunPanAuthSource.Default.health(aliyun.id, System.currentTimeMillis())
        }.getOrDefault(AuthSourceHealth.Available)
        when (health) {
            is AuthSourceHealth.CoolingDown -> CloudAuthPrompt.NeedsAction(
                title = "阿里云盘授权源不可用",
                message = CLOUD_ALIYUN_PROMPT_SOURCE_UNAVAILABLE,
                actions = listOf(AuthPromptAction.MANUAL_REFRESH, AuthPromptAction.AUTO_REFRESH, AuthPromptAction.WAIT_RETRY),
            )
            AuthSourceHealth.NeedsRescan -> CloudAuthPrompt.NeedsAction(
                title = "阿里云盘登录已过期",
                message = CLOUD_ALIYUN_PROMPT_EXPIRED,
                actions = listOf(AuthPromptAction.MANUAL_REFRESH, AuthPromptAction.AUTO_REFRESH, AuthPromptAction.WAIT_RETRY),
            )
            else -> null
        }
    }

    LaunchedEffect(Unit) { viewModel.refreshCloudAccounts() }

    SettingsSubPage(
        title = SettingsEntry.CLOUD_CENTER.title,
        onBack = { viewModel.navigateToSettings() },
        modifier = modifier,
    ) {
        CloudCenterContent(
            groups = cloudProviderGroups(accounts.map { cloudAccountUi(it) }),
            onReauth = { accountId ->
                val account = accounts.firstOrNull { it.id == accountId }
                val activity = findActivity(context)
                if (account != null && activity != null) {
                    // 重新授权 / 重新登录都走 MSAL 交互登录，成功后由 CloudAccountLinker 落库。
                    MsalAuthManager.signIn(activity)
                    viewModel.refreshCloudAccounts()
                }
            },
            onSignOut = { accountId -> viewModel.cloudSignOut(accountId) },
            onDeleteLogin = { accountId ->
                pendingDelete = accounts.firstOrNull { it.id == accountId }?.let { cloudAccountUi(it) }
            },
            onAddOneDrive = {
                val activity = findActivity(context)
                if (activity != null) {
                    MsalAuthManager.signIn(activity)
                    viewModel.refreshCloudAccounts()
                }
            },
            onAddAliyun = { showAliyunPrivacy = true },
            aliyunPrompt = aliyunPrompt,
            onAliyunAction = { action ->
                // 手动刷新 / 自动刷新都重新走一遍令牌获取；等待重试交给后台自动重试。
                if (action != AuthPromptAction.WAIT_RETRY) viewModel.refreshCloudAccounts()
            },
            onOpenCloudMedia = { viewModel.navigateToSettingsEntry(SettingsEntry.CLOUD_MEDIA) },
            modifier = Modifier.fillMaxWidth(),
        )
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除登录") },
            text = {
                Text(
                    "将删除「" + target.displayName + "」的登录和它的云端相册落点（不动云端文件）。确定？"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        viewModel.cloudDeleteLogin(target.id)
                    },
                    modifier = Modifier.testTag("cloudcenter_delete_confirm"),
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDelete = null },
                    modifier = Modifier.testTag("cloudcenter_delete_cancel"),
                ) { Text("取消") }
            },
        )
    }

    if (showAliyunPrivacy) {
        CloudAliyunPrivacyDialog(
            onConfirm = { showAliyunPrivacy = false; showAliyunScan = true },
            onDismiss = { showAliyunPrivacy = false },
        )
    }

    if (showAliyunScan) {
        val onAliyunCredential: (AliyunCredential) -> Unit = { credential ->
            val accountId = credential.userId ?: ""
            if (accountId.isNotBlank()) {
                viewModel.addAliyunAccount(accountId, "阿里云盘 " + accountId)
            }
            showAliyunScan = false
        }
        CloudAliyunScanDialog(
            onCredential = onAliyunCredential,
            onClose = { showAliyunScan = false },
            webViewSlot = {
                AliyunScanWebView(
                    onCredential = onAliyunCredential,
                    onClose = { showAliyunScan = false },
                )
            },
        )
    }
}

@Composable
internal fun CloudCenterContent(
    groups: List<CloudProviderGroup>,
    onReauth: (String) -> Unit,
    onSignOut: (String) -> Unit,
    onDeleteLogin: (String) -> Unit,
    onAddOneDrive: () -> Unit,
    onAddAliyun: () -> Unit,
    aliyunPrompt: CloudAuthPrompt? = null,
    onAliyunAction: (AuthPromptAction) -> Unit = {},
    onOpenCloudMedia: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val total = groups.sumOf { it.accounts.size }
    Column(modifier = modifier.padding(horizontal = 16.dp)) {
        Spacer(modifier = Modifier.height(16.dp))
        if (total == 0) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloudcenter_empty"),
            ) {
                Text(
                    text = CLOUD_CENTER_EMPTY_TITLE,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = CLOUD_CENTER_EMPTY_NOTE,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
        groups.forEach { group ->
            Text(
                text = group.providerLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .padding(bottom = 8.dp)
                    .testTag("cloudcenter_group_" + group.provider.name),
            )
            if (group.accounts.isEmpty()) {
                Text(
                    text = "还没有接入 " + group.providerLabel + " 账号",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            group.accounts.forEach { account ->
                CloudAccountCard(
                    account = account,
                    onReauth = { onReauth(account.id) },
                    onSignOut = { onSignOut(account.id) },
                    onDeleteLogin = { onDeleteLogin(account.id) },
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        Text(
            text = "添加账号",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Button(
            onClick = onAddOneDrive,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("cloudcenter_add_onedrive"),
        ) { Text(CLOUD_ADD_ONEDRIVE_LABEL) }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = onAddAliyun,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("cloudcenter_add_aliyun"),
        ) { Text(CLOUD_ADD_ALIYUN_LABEL) }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = CLOUD_PRIVACY_HINT,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("cloudcenter_add_aliyun_privacy_hint"),
        )
        aliyunPrompt?.let { prompt ->
            CloudAliyunPromptPanel(
                prompt = prompt,
                onAction = onAliyunAction,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloudcenter_aliyun_prompt_panel"),
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        Spacer(modifier = Modifier.height(24.dp))
        Text(
            text = "相册维度的云端管理（删除云端备份等）仍在「云媒体」。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(
            onClick = onOpenCloudMedia,
            modifier = Modifier.testTag("cloudcenter_open_cloud_media"),
        ) { Text("去云媒体") }
        Spacer(modifier = Modifier.height(32.dp))
    }
}

private fun findActivity(context: Context): Activity? {
    var current: Context? = context
    while (current != null) {
        if (current is Activity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}

/**
 * 阿里云盘「不静默失效」提示面板（Item 388）。
 * 显式给出三条处置：用户手动刷新 / App 自动刷新 / 等待重试，绝不默默不能用。
 */
@Composable
fun CloudAliyunPromptPanel(
    prompt: CloudAuthPrompt.NeedsAction,
    onAction: (AuthPromptAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            text = prompt.message,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("cloudcenter_aliyun_prompt"),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalAlignment = Alignment.End) {
            TextButton(
                onClick = { onAction(AuthPromptAction.MANUAL_REFRESH) },
                modifier = Modifier.testTag("cloudcenter_aliyun_manual"),
            ) { Text(CLOUD_ALIYUN_ACTION_MANUAL) }
            Spacer(Modifier.width(8.dp))
            TextButton(
                onClick = { onAction(AuthPromptAction.AUTO_REFRESH) },
                modifier = Modifier.testTag("cloudcenter_aliyun_auto"),
            ) { Text(CLOUD_ALIYUN_ACTION_AUTO) }
            Spacer(Modifier.width(8.dp))
            TextButton(
                onClick = { onAction(AuthPromptAction.WAIT_RETRY) },
                modifier = Modifier.testTag("cloudcenter_aliyun_wait"),
            ) { Text(CLOUD_ALIYUN_ACTION_WAIT) }
        }
    }
}

/** 接入阿里云盘前的封号/隐私提示（Item 388：必须弹）。 */
@Composable
fun CloudAliyunPrivacyDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AlertDialog(
        onDismissRequest = { onDismiss() },
        title = { Text("阿里云盘使用须知") },
        text = {
            Column {
                Text(CLOUD_PRIVACY_HINT, style = MaterialTheme.typography.bodyMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = CLOUD_ALIYUN_RESCAN_HINT,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.testTag("cloudcenter_aliyun_privacy_confirm"),
            ) { Text("仍要添加") }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("cloudcenter_aliyun_privacy_dismiss"),
            ) { Text("取消") }
        },
        modifier = modifier,
    )
}

/**
 * 阿里云盘扫码弹窗（Item 388）。
 * [webViewSlot] 由生产环境传入真实 WebView（加载 alipan 登录入口并回传凭证）；
 * 截图基线时可传空 lambda，得到确定性的弹窗外壳（提示 + 二维码占位 + 取消）。
 */
@Composable
fun CloudAliyunScanDialog(
    onCredential: (AliyunCredential) -> Unit,
    onClose: () -> Unit,
    webViewSlot: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    AlertDialog(
        onDismissRequest = { onClose() },
        title = { Text("阿里云盘扫码登录") },
        text = {
            Column {
                Text(CLOUD_ALIYUN_RESCAN_HINT, style = MaterialTheme.typography.bodyMedium)
                Spacer(modifier = Modifier.height(8.dp))
                webViewSlot()
            }
        },
        confirmButton = {
            TextButton(
                onClick = onClose,
                modifier = Modifier.testTag("cloudcenter_aliyun_scan_cancel"),
            ) { Text("取消") }
        },
        modifier = modifier,
    )
}

/** 生产扫码入口：用 [AliyunWebScan] 开一个 WebView，扫码授权后回调凭证。 */
@Composable
private fun AliyunScanWebView(
    onCredential: (AliyunCredential) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    AndroidView(
        modifier = modifier
            .fillMaxWidth()
            .height(260.dp)
            .clip(RoundedCornerShape(8.dp)),
        factory = { c ->
            val webView = WebView(c)
            val scan = AliyunWebScan(webView)
            scan.start()
            scan.startPolling(onCredential = onCredential, onFailure = { onClose() })
            webView
        },
        update = { },
    )
}
