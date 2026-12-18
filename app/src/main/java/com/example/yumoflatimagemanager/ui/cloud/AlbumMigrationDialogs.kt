package com.example.yumoflatimagemanager.ui.cloud

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.data.cloud.migration.MigrationState
import com.example.yumoflatimagemanager.ui.components.AppDialog
import com.example.yumoflatimagemanager.ui.components.CloudAccountSelectionList

/** 整本相册迁移的三段弹窗（Item 407 阶段 B）：目标账号选择 → 确认 → 进度/失败重试。 */

/** 目标账号选择弹窗：只列 [eligibleTargets] 的同服务商其他可用账号，空则提示无账号。 */
@Composable
fun AlbumMigrationTargetDialog(
    album: MigratableAlbumUi,
    targets: List<CloudAccountUi>,
    onConfirm: (CloudAccountUi) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selected = targets.firstOrNull { it.id == selectedId }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("迁移到另一账号") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text("相册：" + album.albumName, style = MaterialTheme.typography.bodyMedium)
                Text("源账号：" + album.sourceAccountLabel, style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.height(8.dp))
                if (targets.isEmpty()) {
                    Text(
                        text = ALBUM_MIGRATION_NO_TARGET,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("albummigration_picker_empty"),
                    )
                } else {
                    CloudAccountSelectionList(
                        items = buildCloudPickItems(targets, privateAlbum = false),
                        selectedId = selectedId,
                        onSelect = { selectedId = it.accountId },
                        testTagPrefix = "albummigration_picker",
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = ALBUM_MIGRATION_CROSS_PROVIDER_NOTE,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("albummigration_cross_note"),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { selected?.let(onConfirm) },
                enabled = selected != null,
                modifier = Modifier.testTag("albummigration_picker_next"),
            ) { Text("下一步") }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("albummigration_picker_cancel"),
            ) { Text("取消") }
        },
    )
}

/** 确认弹窗：源账号 → 目标账号、相册名、图片数、删源说明；阿里云盘目标显著提示风险。 */
@Composable
fun AlbumMigrationConfirmDialog(
    album: MigratableAlbumUi,
    target: CloudAccountUi,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val warning = riskWarning(target.provider)
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("确认迁移") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text("源账号 → 目标账号", style = MaterialTheme.typography.labelMedium)
                Text(
                    text = album.sourceAccountLabel + " → " + target.providerLabel + " · " + target.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("albummigration_confirm_route"),
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text("相册：" + album.albumName, style = MaterialTheme.typography.bodyMedium)
                Text("图片数：" + album.imageCount + " 张", style = MaterialTheme.typography.bodyMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = ALBUM_MIGRATION_CONFIRM_NOTE,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("albummigration_confirm_note"),
                )
                if (warning != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = warning,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.testTag("albummigration_confirm_risk"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag("albummigration_confirm_start"),
            ) { Text("开始迁移") }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("albummigration_confirm_cancel"),
            ) { Text("取消") }
        },
    )
}

/** 进度弹窗：状态中文标签 + copied/total；DONE 提示完成；FAILED 显示错误并可重试（仅 FAILED）。 */
@Composable
fun AlbumMigrationProgressDialog(
    state: AlbumMigrationUiState,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    AppDialog(
        onDismissRequest = { if (!state.running) onDismiss() },
        title = { Text("迁移到另一账号") },
        text = {
            Column {
                Text("相册：" + state.albumName, style = MaterialTheme.typography.bodyMedium)
                Text("目标账号：" + state.targetAccountLabel, style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stateLabel(state.state) + " " + state.copiedCount + "/" + state.totalCount,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("albummigration_progress"),
                )
                if (state.state == MigrationState.FAILED && !state.error.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = state.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("albummigration_error"),
                    )
                }
            }
        },
        confirmButton = {
            when {
                state.running -> {}
                state.state == MigrationState.FAILED && canRecover(state.state) && state.migrationId != null ->
                    TextButton(
                        onClick = onRetry,
                        modifier = Modifier.testTag("albummigration_retry"),
                    ) { Text("重试") }
                else ->
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("albummigration_done"),
                    ) { Text("完成") }
            }
        },
        dismissButton = {
            if (!state.running && state.state != MigrationState.DONE) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("albummigration_progress_close"),
                ) { Text("关闭") }
            }
        },
    )
}
