package com.example.yumoflatimagemanager.secure

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.example.yumoflatimagemanager.media.LocalAlbumKey
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import kotlinx.coroutines.launch

/** 从主页面展示，菜单关闭、切换失败或稍后再试都不会丢掉待处理项。 */
@Composable
internal fun SecureReviewDialog(onRefresh: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pending by SecureModeManager.pendingReviews.collectAsState()
    val open by SecureModeManager.reviewOpen.collectAsState()
    val switching by SecureModeManager.processingState.collectAsState()
    var saving by remember { mutableStateOf(false) }
    val item = pending.firstOrNull() ?: return
    if (!open || switching) return
    val confirmable = item.remote || item.legacy != null || item.choices.isNotEmpty()
    var chosen by remember(item) { mutableStateOf<java.io.File?>(null) }
    AlertDialog(
        onDismissRequest = { if (!saving) SecureModeManager.dismissReview() },
        title = { Text("${pending.size} 本相册待处理") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (issue in pending) {
                    val dir = issue.legacy ?: LocalAlbumKey.directory(issue.id)
                    Text(dir?.path ?: if (issue.id.startsWith("cloud_")) "云相册" else issue.id)
                    Text(issue.reason)
                }
                if (item.choices.isNotEmpty()) {
                    for (path in item.choices) {
                        TextButton(enabled = !saving, onClick = { chosen = path }) {
                            Text(if (chosen == path) "已选择 ${path.path}" else path.path)
                        }
                    }
                } else if (confirmable) Text(if (item.remote) "确认后，第一本相册会在本机公开。"
                    else "继续只处理第一本相册的本层照片和视频。下级目录仍会留在原隐藏位置。")
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && (item.choices.isEmpty() || chosen != null), onClick = {
                saving = true
                AppMessageBus.showIndeterminate("正在核对相册位置…")
                fun finished(ok: Boolean) {
                    saving = false
                    AppMessageBus.show(if (ok) "已处理，系统图库更新中" else "尚未完成，请检查相册位置和存储权限")
                    onRefresh()
                }
                if (confirmable) scope.launch { finished(SecureModeManager.confirmReview(context, item, chosen)) }
                else SecureModeManager.toggleSecureModeAsync(context, SecureModeManager.isSecureModeEnabled(context), ::finished)
            }) { Text(when {
                saving -> "正在处理…"
                item.choices.isNotEmpty() -> "确认位置"
                item.remote -> "确认公开"
                item.legacy != null -> "只处理本层"
                else -> "重试"
            }) }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = { SecureModeManager.dismissReview() }) { Text("稍后处理") }
        },
    )
}
