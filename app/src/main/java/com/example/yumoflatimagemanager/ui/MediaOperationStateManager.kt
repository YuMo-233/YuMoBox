package com.example.yumoflatimagemanager.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yumoflatimagemanager.data.Album

/**
 * 媒体操作状态管理器
 * 管理删除/移动/复制/水印等操作的 UI 状态和对话框开关
 * 实际执行逻辑仍在 MainViewModel 中
 */
class MediaOperationStateManager {

    // ==================== 删除 ====================
    var showDeleteConfirmDialog by mutableStateOf(false)
    var deleteConfirmMessage by mutableStateOf("")

    fun showDeleteConfirm(selectedCount: Int) {
        deleteConfirmMessage = "确定要删除选中的 $selectedCount 个文件吗？\n\n删除的文件将移动到回收站，可以在系统相册的\"最近删除\"中恢复。"
        showDeleteConfirmDialog = true
    }

    fun hideDeleteConfirm() {
        showDeleteConfirmDialog = false
    }

    // ==================== 相册删除 ====================
    // 与图片删除**分开**两个状态：文案与确认回调不同，共用会互相串。
    var showDeleteAlbumConfirmDialog by mutableStateOf(false)
    var deleteAlbumConfirmMessage by mutableStateOf("")

    fun showDeleteAlbumConfirm(message: String) {
        deleteAlbumConfirmMessage = message
        showDeleteAlbumConfirmDialog = true
    }

    fun hideDeleteAlbumConfirm() {
        showDeleteAlbumConfirmDialog = false
    }

    // ==================== 选择目标相册 ====================
    var showAlbumSelectionScreen by mutableStateOf(false)
    var showMoveCopyDialog by mutableStateOf(false)
    var selectedTargetAlbum by mutableStateOf<Album?>(null)

    var showProgressDialog by mutableStateOf(false)
    var operationProgress by mutableStateOf(0)
    var operationTotal by mutableStateOf(0)
    var currentOperationFileName by mutableStateOf("")

    fun startProgress(total: Int) {
        showProgressDialog = true
        operationProgress = 0
        operationTotal = total
        currentOperationFileName = ""
    }

    fun updateProgress(current: Int, total: Int, fileName: String) {
        operationProgress = current
        operationTotal = total
        currentOperationFileName = fileName
    }

    fun finishProgress() {
        showProgressDialog = false
        operationProgress = 0
        operationTotal = 0
        currentOperationFileName = ""
    }

    // 重置所有状态（如取消当前操作）
    fun resetAll() {
        showDeleteConfirmDialog = false
        showDeleteAlbumConfirmDialog = false
        showAlbumSelectionScreen = false
        showMoveCopyDialog = false
        selectedTargetAlbum = null
        finishProgress()
    }
}
