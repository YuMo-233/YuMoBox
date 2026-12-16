package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/**
 * 全应用统一对话框外壳（唯一来源）。
 *
 * 收口此前四套不一致：
 * - 圆角：默认 12 / 显式 16 / shapes.medium / shapes.large → **统一 16dp**
 * - 宽度：默认 / fillMaxWidth / widthIn(320) / width(300) / requiredWidth(350) → **统一 widthIn(max 400)**
 * - 按钮：实心 Button 与 TextButton 混用 → **取消用 TextButton、确认用 TextButton**
 * - 遮罩：平台默认（不自定义 scrimColor，与抽屉遮罩议题对齐时再统一）
 *
 * 刻意不做的事：
 * - 不强制按钮顺序（部分对话框有「移除/取消/确定」三段，需保留原顺序）
 * - 不改文案与业务逻辑
 */
@Composable
fun AppDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
    text: (@Composable () -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier.widthIn(max = 400.dp),
        title = title,
        text = text,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
        shape = MaterialTheme.shapes.large, // 16dp（M3 large）
        properties = properties,
    )
}

/**
 * 通用「确认/取消」对话框：用于结构性重复的确认框（如重置状态）。
 * 文案、确认动作由调用方给出，避免逐处复制同一段 AlertDialog。
 */
@Composable
fun ConfirmActionDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "取消",
) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismissLabel) } },
    )
}
