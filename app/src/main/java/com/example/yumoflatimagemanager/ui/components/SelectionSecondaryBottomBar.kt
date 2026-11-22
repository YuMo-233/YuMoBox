package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ImageItem

/**
 * 多选“更多”二级操作卡片（内容部分）。
 * 动画与遮罩由 [SelectionMoreOverlay] 宿主统一驱动，本组件负责浮层内的操作按钮与确认弹窗。
 *
 * @param viewModel 主视图模型
 * @param orderedImages 当前网格中的显示顺序，用于保持选中项的先后顺序
 * @param onDismiss 请求收起浮层
 * @param modifier 由宿主传入的浮层定位修饰（含底部间距），需应用到 Surface 上
 */
@Composable
fun SelectionSecondaryBottomBar(
    viewModel: MainViewModel,
    orderedImages: List<ImageItem>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    // 分享从主栏收进"更多"（多选栏 5→4）。默认走 viewModel 的分享，保持与原来一致。
    onShare: (() -> Unit)? = null
) {
    var showSetTimeConfirm by remember { mutableStateOf(false) }
    // 保持当前网格顺序：以传入的显示顺序过滤出已选图片。
    // 用 isImageSelected（HA-2 后是 O(1) Set 判定）替代原先对 selectedImages 的 O(n·m) 双循环扫。
    // viewModel 自身不实现 SelectionManager，但公开持有 selectionManager，故走 viewModel.selectionManager。
    val orderedSelected = orderedImages.filter { image ->
        viewModel.selectionManager.isImageSelected(image)
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 8.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // 最小值而非固定高度：按钮内容(图标40+文字)恰好 64dp，写死会把文字底裁出"切割感"
                .heightIn(min = 64.dp)
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // ── 云相关按钮靠左 ──
            // 云图下载：仅当选中项里含未下载云图时显示；只对「选中项自身的下载目标」显示进度并禁用，
            // 别的相册在下载不影响这里（真机实测缺陷：此前全局单值导致跨相册污染）。
            val downloads by viewModel.cloudDownloads.collectAsState()
            val dlUi = com.example.yumoflatimagemanager.sync.media.downloadUiFor(
                downloads, orderedSelected.mapNotNull { it.remoteId }
            )
            if (orderedSelected.any { it.isCloudOnly } || dlUi.busy) {
                SelectionActionButton(
                    icon = Icons.Filled.Download,
                    label = if (dlUi.busy) "下载中 ${dlUi.done}/${dlUi.total}" else "下载",
                    enabled = dlUi.enabled,
                    onClick = {
                        onDismiss()
                        viewModel.downloadSelectedCloudImages(orderedSelected)
                    }
                )
            }
            // 释放空间（图片级）：选中项含"已下载的云关联图"时显示 —— 删本地、云端保留。
            // 判据：非纯云（本地有文件）且该图所属相册已接入云端（否则释放会真的删掉本地唯一副本）。
            val releasable = orderedSelected.filter { img ->
                !img.isCloudOnly && viewModel.mediaContentManager.isAlbumNameCloudLinked(img.albumId)
            }
            if (releasable.isNotEmpty()) {
                SelectionActionButton(
                    icon = Icons.Filled.CloudOff,
                    label = "释放空间",
                    onClick = {
                        onDismiss()
                        viewModel.releaseSelectedImages(releasable)
                    }
                )
            }
            // ── 其余按钮靠右 ──
            // 分享（从主栏收进来的高频但非最高频动作）
            SelectionActionButton(
                icon = androidx.compose.material.icons.Icons.Filled.Share,
                label = "分享",
                onClick = {
                    onDismiss()
                    if (onShare != null) onShare() else viewModel.shareSelectedImages()
                }
            )
            // 添加水印按钮
            SelectionActionButton(
                icon = Icons.Filled.Brush,
                label = "添加水印",
                onClick = {
                    onDismiss()
                    viewModel.showWatermarkDialog()
                }
            )
            // 临时展示按钮
            SelectionActionButton(
                icon = Icons.Filled.Visibility,
                label = "临时展示",
                onClick = {
                    onDismiss()
                    viewModel.temporaryExposeSelectedImages()
                }
            )
            // 设为当前修改时间按钮（仅在存在图片多选上下文时显示）
            if (orderedImages.isNotEmpty()) {
                SelectionActionButton(
                    icon = Icons.Filled.DateRange,
                    label = "设为当前时间",
                    onClick = {
                        showSetTimeConfirm = true
                    }
                )
            }
        }
    }

    if (showSetTimeConfirm) {
        AlertDialog(
            onDismissRequest = { showSetTimeConfirm = false },
            title = { Text("更新图片时间") },
            text = {
                Text("将选中 ${orderedSelected.size} 张图片的修改时间与拍摄时间更新为当前时间，并保持它们当前的先后顺序。是否继续？")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSetTimeConfirm = false
                        onDismiss()
                        viewModel.updateSelectedModifyTimeToNow(orderedSelected)
                    }
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSetTimeConfirm = false }) {
                    Text("取消")
                }
            }
        )
    }
}
