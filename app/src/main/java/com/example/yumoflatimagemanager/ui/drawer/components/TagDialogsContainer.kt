package com.example.yumoflatimagemanager.ui.drawer.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.ui.components.DeleteTagDialog
import com.example.yumoflatimagemanager.ui.components.RenameTagDialog
import com.example.yumoflatimagemanager.ui.dialog.ReferenceTagSortDialog

/**
 * 标签管理相关对话框容器组件
 */
@Composable
fun TagDialogsContainer(
    viewModel: MainViewModel,
    showResetDialog: Boolean = false, // 修改为可选参数
    onResetDismiss: () -> Unit = {}, // 修改为可选参数
    onResetConfirm: () -> Unit = {}, // 修改为可选参数
    onClose: () -> Unit,
    showAlbumResetDialog: Boolean = false, // 新增：是否显示相册详情页的重置对话框
    onAlbumResetDismiss: () -> Unit = {} // 新增：相册详情页重置对话框的关闭回调
) {
    // 重命名标签对话框
    if (viewModel.tagViewModel.showRenameTagDialog && viewModel.tagViewModel.tagToRename != null) {
        RenameTagDialog(
            tag = viewModel.tagViewModel.tagToRename!!,
            onDismiss = { viewModel.tagViewModel.hideRenameTagDialog() },
            onConfirm = { newName ->
                viewModel.tagViewModel.renameTag(newName)
            }
        )
    }
    
    // 删除标签确认对话框
    if (viewModel.tagViewModel.showDeleteTagDialog && viewModel.tagViewModel.tagToDelete != null) {
        DeleteTagDialog(
            tag = viewModel.tagViewModel.tagToDelete!!,
            onDismiss = { viewModel.tagViewModel.hideDeleteTagDialog() },
            onConfirm = {
                viewModel.deleteTag()
            },
            viewModel = viewModel
        )
    }

    // 添加引用对话框
    if (viewModel.tagViewModel.showAddTagReferenceDialog) {
        AddTagReferenceDialog(
            available = viewModel.tagViewModel.availableTagsForReference,
            onDismiss = { viewModel.tagViewModel.hideAddTagReferenceDialog() },
            onSelect = { tag -> viewModel.tagViewModel.addTagReferenceFromDialog(tag.id) },
            viewModel = viewModel
        )
    }

    // 引用标签排序对话框
    if (viewModel.tagViewModel.showReferenceTagSortDialog && viewModel.tagViewModel.parentTagForReferenceSort != null) {
        ReferenceTagSortDialog(
            parentTag = viewModel.tagViewModel.parentTagForReferenceSort!!,
            viewModel = viewModel,
            onDismiss = { viewModel.tagViewModel.hideReferenceTagSortDialog() }
        )
    }
    
    // 重置确认对话框
    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = onResetDismiss,
            title = { Text("重置标签状态") },
            text = { Text("要重置你的标签树展开和选择吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.tagViewModel.clearAllTagFilters()
                        onResetDismiss()
                        onClose()
                    }
                ) {
                    Text("重置")
                }
            },
            dismissButton = {
                TextButton(onClick = onResetDismiss) {
                    Text("取消")
                }
            }
        )
    }
    
    // 相册详情页的重置确认对话框
    if (showAlbumResetDialog) {
        AlertDialog(
            onDismissRequest = onAlbumResetDismiss,
            title = { Text("重置标签状态") },
            text = { Text("要重置你的标签树展开和选择吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.tagViewModel.clearAllTagFilters()
                        onAlbumResetDismiss()
                    }
                ) {
                    Text("重置")
                }
            },
            dismissButton = {
                TextButton(onClick = onAlbumResetDismiss) {
                    Text("取消")
                }
            }
        )
    }
    
    // 来自相册详情页的重置确认对话框
    if (viewModel.tagViewModel.showResetConfirmationDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.tagViewModel.hideResetConfirmationDialog() },
            title = { Text("重置标签状态") },
            text = { Text("要重置你的标签树展开和选择吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.tagViewModel.clearAllTagFilters()
                        viewModel.tagViewModel.hideResetConfirmationDialog()
                        onClose()
                    }
                ) {
                    Text("重置")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.tagViewModel.hideResetConfirmationDialog() }) {
                    Text("取消")
                }
            }
        )
    }
    
}

