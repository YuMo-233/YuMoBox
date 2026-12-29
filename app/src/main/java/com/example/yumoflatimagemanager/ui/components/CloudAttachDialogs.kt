package com.example.yumoflatimagemanager.ui.components

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.example.yumoflatimagemanager.ui.cloud.CloudPickItem
import com.example.yumoflatimagemanager.ui.cloud.cloudPickRiskHint

/** 接入云盘时的账号选择弹层：>=2 个可用账号才弹，确认后把选中的 accountId 交给接入链路。 */
@Composable
fun CloudAttachPickerDialog(
    items: List<CloudPickItem>,
    hint: String?,
    onConfirm: (CloudPickItem) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedId by remember(items) { mutableStateOf(items.firstOrNull { it.enabled }?.accountId) }
    val selected = items.firstOrNull { it.accountId == selectedId && it.enabled }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择云盘账号") },
        text = {
            CloudAccountSelectionList(
                items = items,
                selectedId = selectedId,
                onSelect = { selectedId = it.accountId },
                hint = hint,
                testTagPrefix = "cloudattach_picker",
            )
        },
        confirmButton = {
            TextButton(
                onClick = { selected?.let { onConfirm(it) } },
                enabled = selected != null,
                modifier = Modifier.testTag("cloudattach_picker_confirm"),
            ) { Text("接入") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** 没有可用云盘账号时的提示：给直达云盘中心的按钮，不静默失败。 */
@Composable
fun CloudAttachNoAccountDialog(
    onGoCloudCenter: () -> Unit,
    onDismiss: () -> Unit,
) {
    ConfirmActionDialog(
        title = "还没有可用的云盘账号",
        message = "请先到云盘中心接入云盘账号，或重新授权已失效的账号后再接入。",
        confirmLabel = "去云盘中心",
        onConfirm = onGoCloudCenter,
        onDismiss = onDismiss,
    )
}

/** 私密相册选到阿里云盘时的风险确认（单账号自动选中同样要过这一步，不能省掉提示）。 */
@Composable
fun CloudAttachRiskConfirmDialog(
    hint: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    ConfirmActionDialog(
        title = "隐私提示",
        message = hint,
        confirmLabel = "仍要接入",
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

/** 选中账号若为私密相册 + 阿里云盘返回提示文案，否则 null。 */
fun attachRiskHintFor(item: CloudPickItem, privateAlbum: Boolean): String? =
    cloudPickRiskHint(item.provider, privateAlbum)
