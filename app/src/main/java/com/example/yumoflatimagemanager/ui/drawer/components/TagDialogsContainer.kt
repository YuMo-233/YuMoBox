package com.example.yumoflatimagemanager.ui.drawer.components

import androidx.compose.runtime.Composable
import com.example.yumoflatimagemanager.ui.components.ConfirmActionDialog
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
    // CompositionLocal 必须在 composable 作用域读取；onConfirm 回调里只能用这个值
    val virtualAlbumScope = LocalVirtualAlbumTagFilterScope.current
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
                viewModel.tagViewModel.tagToDelete?.let { viewModel.deleteTagWithUndo(it) }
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
    
    // 重置确认对话框（三处重复统一为 ConfirmActionDialog）
    if (showResetDialog) {
        ConfirmActionDialog(
            title = "重置标签状态",
            message = "要重置你的标签树展开和选择吗？",
            confirmLabel = "重置",
            onConfirm = {
                // 虚拟相册抽屉里只清临时集合，外部走全局清除
                virtualAlbumScope?.onClearAll?.invoke()
                    ?: viewModel.tagViewModel.clearAllTagFilters()
                onResetDismiss()
                onClose()
            },
            onDismiss = onResetDismiss,
        )
    }

    // 相册详情页的重置确认对话框
    if (showAlbumResetDialog) {
        ConfirmActionDialog(
            title = "重置标签状态",
            message = "要重置你的标签树展开和选择吗？",
            confirmLabel = "重置",
            onConfirm = {
                // 虚拟相册抽屉里只清临时集合，外部走全局清除
                virtualAlbumScope?.onClearAll?.invoke()
                    ?: viewModel.tagViewModel.clearAllTagFilters()
                onAlbumResetDismiss()
            },
            onDismiss = onAlbumResetDismiss,
        )
    }

    // 来自相册详情页的重置确认对话框
    if (viewModel.tagViewModel.showResetConfirmationDialog) {
        ConfirmActionDialog(
            title = "重置标签状态",
            message = "要重置你的标签树展开和选择吗？",
            confirmLabel = "重置",
            onConfirm = {
                // 虚拟相册抽屉里只清临时集合，外部走全局清除
                virtualAlbumScope?.onClearAll?.invoke()
                    ?: viewModel.tagViewModel.clearAllTagFilters()
                viewModel.tagViewModel.hideResetConfirmationDialog()
                onClose()
            },
            onDismiss = { viewModel.tagViewModel.hideResetConfirmationDialog() },
        )
    }
}

