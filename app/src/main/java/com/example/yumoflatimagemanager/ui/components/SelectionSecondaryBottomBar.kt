package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.MenuOrderLogic

/**
 * 多选「更多」抽屉区的条目构建器。
 *
 * 抽成独立 composable 是为了让「整理态」（用户 DIY 排序时）能拿到与正常态**完全相同**的条目列表，
 * 从而用同一份 id 顺序渲染、同一套 id 持久化。返回的列表**未排序**——调用方按
 * [com.example.yumoflatimagemanager.data.MenuOrderRepository] 里存的顺序自行排列。
 *
 * 条目只携带展示所需信息（id / icon / label / enabled / visible / onClick），
 * 需要「显示与否」的按钮（下载、释放空间、设为当前时间）用 `visible` 表达，
 * 而不是像改造前那样直接 `if (...) { ... }` 跳过——这样隐藏项仍保留它的排序位。
 *
 * @param onRequestSetTime 「设为当前时间」被点击时只弹确认框，不收起浮层（保持原行为）
 */
@Composable
fun rememberSelectionDrawerEntries(
    viewModel: MainViewModel,
    orderedImages: List<ImageItem>,
    onDismiss: () -> Unit,
    onRequestSetTime: () -> Unit,
    onShare: (() -> Unit)? = null
): List<MenuEntry> {
    // 保持当前网格顺序：以传入的显示顺序过滤出已选图片。
    // 用 isImageSelected（HA-2 后是 O(1) Set 判定）替代原先对 selectedImages 的 O(n·m) 双循环扫。
    val orderedSelected = orderedImages.filter { image ->
        viewModel.selectionManager.isImageSelected(image)
    }

    // 云图下载：仅当选中项里含未下载云图时显示；只对「选中项自身的下载目标」显示进度并禁用，
    // 别的相册在下载不影响这里（真机实测缺陷：此前全局单值导致跨相册污染）。
    val downloads by viewModel.cloudDownloads.collectAsState()
    val dlUi = com.example.yumoflatimagemanager.sync.media.downloadUiFor(
        downloads, orderedSelected.mapNotNull { it.remoteId }
    )
    // 释放空间（图片级）：选中项含「已下载的云关联图」时显示 —— 删本地、云端保留。
    // 判据：非纯云（本地有文件）且该图所属相册已接入云端（否则释放会真的删掉本地唯一副本）。
    val releasable = orderedSelected.filter { img ->
        !img.isCloudOnly && viewModel.mediaContentManager.isAlbumNameCloudLinked(img.albumId)
    }

    return remember(orderedSelected, dlUi, releasable, onShare) {
        buildList {
            add(
                MenuEntry(
                    id = MenuOrderLogic.ID_DOWNLOAD,
                    icon = Icons.Filled.Download,
                    label = if (dlUi.busy) "下载中 ${dlUi.done}/${dlUi.total}" else "下载",
                    enabled = dlUi.enabled,
                    visible = orderedSelected.any { it.isCloudOnly } || dlUi.busy,
                    onClick = {
                        onDismiss()
                        viewModel.downloadSelectedCloudImages(orderedSelected)
                    }
                )
            )
            add(
                MenuEntry(
                    id = MenuOrderLogic.ID_RELEASE_SPACE,
                    icon = Icons.Filled.CloudOff,
                    label = "释放空间",
                    visible = releasable.isNotEmpty(),
                    onClick = {
                        onDismiss()
                        viewModel.releaseSelectedImages(releasable)
                    }
                )
            )
            add(
                MenuEntry(
                    id = MenuOrderLogic.ID_SHARE,
                    icon = Icons.Filled.Share,
                    label = "分享",
                    onClick = {
                        onDismiss()
                        if (onShare != null) onShare() else viewModel.shareSelectedImages()
                    }
                )
            )
            add(
                MenuEntry(
                    id = MenuOrderLogic.ID_WATERMARK,
                    icon = Icons.Filled.Brush,
                    label = "添加水印",
                    onClick = {
                        onDismiss()
                        viewModel.showWatermarkDialog()
                    }
                )
            )
            add(
                MenuEntry(
                    id = MenuOrderLogic.ID_TEMP_SHOW,
                    icon = Icons.Filled.Visibility,
                    label = "临时展示",
                    onClick = {
                        onDismiss()
                        viewModel.temporaryExposeSelectedImages()
                    }
                )
            )
            add(
                MenuEntry(
                    id = MenuOrderLogic.ID_SET_TIME,
                    icon = Icons.Filled.DateRange,
                    label = "设为当前时间",
                    visible = orderedImages.isNotEmpty(),
                    onClick = onRequestSetTime
                )
            )
        }
    }
}

/**
 * 「设为当前时间」二次确认框。
 *
 * 单容器改造后抽屉内容由 [SelectionActionGrid] 直接渲染，本对话框改由调用方用状态控制：
 * `onRequestSetTime` 里置 true，取消/确认后置 false 并收起抽屉。
 *
 * @param visible 是否显示
 * @param viewModel 主视图模型
 * @param orderedImages 当前网格显示顺序（用于保持选中项先后，并统计选中张数）
 * @param onDismiss 关闭对话框（同时收起「更多」抽屉）
 */
@Composable
fun SelectionSetTimeConfirmDialog(
    visible: Boolean,
    viewModel: MainViewModel,
    orderedImages: List<ImageItem>,
    onDismiss: () -> Unit
) {
    if (!visible) return
    val orderedSelected = remember(orderedImages) {
        orderedImages.filter { viewModel.selectionManager.isImageSelected(it) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("更新图片时间") },
        text = {
            Text("将选中 ${orderedSelected.size} 张图片的修改时间与拍摄时间更新为当前时间，并保持它们当前的先后顺序。是否继续？")
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    viewModel.updateSelectedModifyTimeToNow(orderedSelected)
                }
            ) {
                Text("确定")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

/**
 * 按给定的 id 顺序重排条目；给定顺序里没有的条目保持相对次序追加在末尾。
 * 用于把「用户自定义顺序」套到「本次现场构建的条目」上。
 */
internal fun sortByIds(entries: List<MenuEntry>, orderedIds: List<String>): List<MenuEntry> {
    if (orderedIds.isEmpty()) return entries
    val byId = entries.associateBy { it.id }
    val result = ArrayList<MenuEntry>(entries.size)
    orderedIds.forEach { id -> byId[id]?.let { result.add(it) } }
    entries.forEach { entry -> if (result.none { it.id == entry.id }) result.add(entry) }
    return result
}
