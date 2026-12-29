package com.example.yumoflatimagemanager.ui.cloud

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.example.yumoflatimagemanager.data.cloud.dedup.DuplicateMember
import com.example.yumoflatimagemanager.data.cloud.dedup.DuplicateSuggestion

/**
 * Item 406 阶段 B：去重提示弹窗。
 * - 首次提示：有重复且没提示过才弹一次，关闭即置持久化标记；只提示不自动删。
 * - 重复组列表：展示每组置信度与成员，点成员走删除确认（D9）。
 */
@Composable
fun DuplicateFirstHintDialog(groupCount: Int, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("发现云端重复照片") },
        text = { Text(DuplicateUiLogic.firstHintMessage(groupCount)) },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("知道了") }
        },
    )
}

/** 重复组列表（只读展示 + 进入删除确认，不自动删）。 */
@Composable
fun DuplicateGroupsDialog(
    suggestions: List<DuplicateSuggestion>,
    onDismiss: () -> Unit,
    onDeleteMembers: (List<DuplicateMember>) -> Unit,
) {
    val pendingGroup = remember { mutableStateOf<DuplicateSuggestion?>(null) }
    val pendingMember = remember { mutableStateOf<DuplicateMember?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重复照片（" + suggestions.size + " 组）") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                suggestions.forEach { suggestion ->
                    Text(
                        text = suggestion.confidence.wire + " · " + suggestion.scope.wire + " · 共 " + suggestion.members.size + " 份",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    suggestion.members.forEach { member ->
                        TextButton(onClick = {
                            pendingGroup.value = suggestion
                            pendingMember.value = member
                        }) {
                            Text("删除 " + member.albumName.ifBlank { member.name })
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
    val group = pendingGroup.value
    val member = pendingMember.value
    if (group != null && member != null) {
        DuplicateDeleteConfirmDialog(
            group = group,
            member = member,
            onOnlyThis = {
                pendingGroup.value = null
                pendingMember.value = null
                onDeleteMembers(listOf(member))
            },
            onBoth = {
                pendingGroup.value = null
                pendingMember.value = null
                onDeleteMembers(group.members)
            },
            onDismiss = {
                pendingGroup.value = null
                pendingMember.value = null
            },
        )
    }
}

/**
 * D9 删除确认：写明「另一份在 <相册/账号>」；默认「只删这一份」；
 * 只有 CONFIRMED 才给「都删」，HINT / SUSPECT 不给。
 */
@Composable
fun DuplicateDeleteConfirmDialog(
    group: DuplicateSuggestion,
    member: DuplicateMember,
    onOnlyThis: () -> Unit,
    onBoth: () -> Unit,
    onDismiss: () -> Unit,
) {
    val options = DuplicateUiLogic.deleteScopeOptions(group.confidence)
    val allowBoth = options.contains(DuplicateDeleteChoice.BOTH)
    val defaultChoice = DuplicateUiLogic.defaultDeleteChoice()
    val note = DuplicateUiLogic.partnerText(member, group.members) ?: "另一份在云端"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除这一份？") },
        text = { Text(note + "。只删这一份会保留另一份，不自动删全部。") },
        confirmButton = {
            if (allowBoth && defaultChoice == DuplicateDeleteChoice.BOTH) {
                TextButton(onClick = onBoth) { Text("都删") }
            } else {
                TextButton(onClick = onOnlyThis) { Text("只删这一份") }
            }
        },
        dismissButton = {
            if (allowBoth) {
                TextButton(onClick = onBoth) { Text("都删") }
            } else {
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}

