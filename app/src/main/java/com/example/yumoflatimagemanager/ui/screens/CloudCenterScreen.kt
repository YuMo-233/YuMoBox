package com.example.yumoflatimagemanager.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_ADD_ALIYUN_LABEL
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_ADD_ONEDRIVE_LABEL
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_CENTER_EMPTY_NOTE
import com.example.yumoflatimagemanager.ui.cloud.CLOUD_CENTER_EMPTY_TITLE
import com.example.yumoflatimagemanager.ui.cloud.AlbumMigrationConfirmDialog
import com.example.yumoflatimagemanager.ui.cloud.AlbumMigrationProgressDialog
import com.example.yumoflatimagemanager.ui.cloud.AlbumMigrationTargetDialog
import com.example.yumoflatimagemanager.ui.cloud.CloudAccountUi
import com.example.yumoflatimagemanager.ui.cloud.MigratableAlbumUi
import com.example.yumoflatimagemanager.ui.cloud.eligibleTargets
import com.example.yumoflatimagemanager.ui.cloud.CloudProviderGroup
import com.example.yumoflatimagemanager.ui.cloud.cloudAccountUi
import com.example.yumoflatimagemanager.ui.cloud.cloudProviderGroups
import com.example.yumoflatimagemanager.ui.cloud.cloudProviderPool
import com.example.yumoflatimagemanager.ui.components.CloudAccountCard
import kotlinx.coroutines.launch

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
    val duplicateSuggestions by viewModel.duplicateSuggestions.collectAsState()
    var showDuplicates by remember { mutableStateOf(false) }
    val migratableAlbums by viewModel.migratableAlbums.collectAsState()
    val migrationRun by viewModel.albumMigrationUi.collectAsState()
    var pickingAlbum by remember { mutableStateOf<MigratableAlbumUi?>(null) }
    var confirmingPair by remember { mutableStateOf<Pair<MigratableAlbumUi, CloudAccountUi>?>(null) }

    LaunchedEffect(Unit) {
        viewModel.refreshCloudAccounts()
        viewModel.refreshMigratableAlbums()
        // ADR 0060 D4：MSAL 登录成功（含小号「添加账号」）后统一刷新账号列表；
        // 旧写法在 signIn 后立刻 refresh，登录还是异步的，几乎总是刷到旧列表。
        launch {
            MsalAuthManager.authResultFlow.collect { result ->
                if (result is MsalAuthManager.AuthResultWrapper.Success) {
                    viewModel.refreshCloudAccounts()
                }
            }
        }
    }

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
                    // 重新授权 / 重新登录都走 MSAL 交互登录，成功后由 CloudAccountLinker 落库，
                    // 列表刷新统一由上面的 authResultFlow 驱动（ADR 0060 D4）。
                    MsalAuthManager.signIn(activity)
                }
            },
            onSignOut = { accountId -> viewModel.cloudSignOut(accountId) },
            onDeleteLogin = { accountId ->
                pendingDelete = accounts.firstOrNull { it.id == accountId }?.let { cloudAccountUi(it) }
            },
            onSetPrimary = { accountId -> viewModel.cloudSetPrimaryAccount(accountId) },
            onAddOneDrive = {
                val activity = findActivity(context)
                if (activity != null) {
                    // 小号登录入口（ADR 0060 D4）：与主账号同一套 MSAL，成功后成为该服务商下第二个账号。
                    MsalAuthManager.signIn(activity)
                }
            },
            onAddAliyun = { viewModel.navigateToAliyunLogin() },
            onOpenCloudMedia = { viewModel.navigateToSettingsEntry(SettingsEntry.CLOUD_MEDIA) },
            duplicateCount = duplicateSuggestions.size,
            onOpenDuplicates = { showDuplicates = true },
            migratableAlbums = migratableAlbums,
            onMigrateAlbum = { pickingAlbum = it },
            migratingAlbumName = migrationRun?.takeIf { it.running }?.albumName,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    if (showDuplicates) {
        com.example.yumoflatimagemanager.ui.cloud.DuplicateGroupsDialog(
            suggestions = duplicateSuggestions,
            onDismiss = { showDuplicates = false },
            onDeleteMembers = { members ->
                showDuplicates = false
                viewModel.deleteDuplicateMembers(members)
            },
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

    pickingAlbum?.let { album ->
        val targets = eligibleTargets(
            album.sourceAccountId,
            album.sourceProvider,
            accounts.map { cloudAccountUi(it) },
        )
        AlbumMigrationTargetDialog(
            album = album,
            targets = targets,
            onConfirm = { target ->
                pickingAlbum = null
                confirmingPair = album to target
            },
            onDismiss = { pickingAlbum = null },
        )
    }

    confirmingPair?.let { (album, target) ->
        AlbumMigrationConfirmDialog(
            album = album,
            target = target,
            onConfirm = {
                confirmingPair = null
                viewModel.startAlbumMigration(album, target)
            },
            onDismiss = { confirmingPair = null },
        )
    }

    migrationRun?.let { run ->
        AlbumMigrationProgressDialog(
            state = run,
            onRetry = { viewModel.retryAlbumMigration() },
            onDismiss = { viewModel.dismissAlbumMigrationUi() },
        )
    }
}

@Composable
internal fun CloudCenterContent(
    groups: List<CloudProviderGroup>,
    onReauth: (String) -> Unit,
    onSignOut: (String) -> Unit,
    onDeleteLogin: (String) -> Unit,
    onSetPrimary: (String) -> Unit = {},
    onAddOneDrive: () -> Unit,
    onAddAliyun: () -> Unit,
    onOpenCloudMedia: () -> Unit,
    duplicateCount: Int = 0,
    onOpenDuplicates: () -> Unit = {},
    migratableAlbums: List<MigratableAlbumUi> = emptyList(),
    onMigrateAlbum: (MigratableAlbumUi) -> Unit = {},
    migratingAlbumName: String? = null,
    modifier: Modifier = Modifier,
) {
    val total = groups.sumOf { it.accounts.size }
    Column(modifier = modifier.padding(horizontal = 16.dp)) {
        Spacer(modifier = Modifier.height(16.dp))
        if (duplicateCount > 0) {
            TextButton(
                onClick = onOpenDuplicates,
                modifier = Modifier.testTag("cloudcenter_duplicates"),
            ) { Text("发现 " + duplicateCount + " 组重复照片") }
        }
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
            if (group.accounts.isNotEmpty()) {
                // ADR 0060 D5/D6：按服务商分池——各服务商算各自剩余空间，不跨服务商求和；
                // 容量池与账号明细并存（池下面是逐账号卡）。
                val pool = cloudProviderPool(group.provider, group.accounts)
                Text(
                    text = "容量池 · " + pool.remainingLabel + " · " + pool.accountCount + " 个账号",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .testTag("cloudcenter_pool_" + group.provider.name),
                )
            }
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
                    onSetPrimary = { onSetPrimary(account.id) },
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
            // ADR 0060 D4/D7：「添加账号」入口放进各服务商分组（微软组即小号登录入口）；
            // 两个服务商同一样式（同形状同色），不随云盘数量/服务商变化。
            val addLabel = if (group.provider == CloudProvider.ONEDRIVE) {
                CLOUD_ADD_ONEDRIVE_LABEL
            } else {
                CLOUD_ADD_ALIYUN_LABEL
            }
            val addTag = if (group.provider == CloudProvider.ONEDRIVE) {
                "cloudcenter_add_onedrive"
            } else {
                "cloudcenter_add_aliyun"
            }
            Button(
                onClick = if (group.provider == CloudProvider.ONEDRIVE) onAddOneDrive else onAddAliyun,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(addTag),
            ) { Text(addLabel) }
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (migratableAlbums.isNotEmpty()) {
            Text(
                text = "整本相册迁移",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            migratableAlbums.forEach { album ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .testTag("cloudcenter_migrate_row_" + album.albumName),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = album.albumName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "源账号：" + album.sourceAccountLabel + " · 图片 " + album.imageCount + " 张",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = { onMigrateAlbum(album) },
                        enabled = migratingAlbumName != album.albumName,
                        modifier = Modifier.testTag("cloudcenter_migrate_" + album.albumName),
                    ) { Text("迁移到另一账号") }
                }
            }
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
