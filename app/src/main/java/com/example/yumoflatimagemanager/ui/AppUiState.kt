package com.example.yumoflatimagemanager.ui

import com.example.yumoflatimagemanager.data.Album

data class AppUiState(
    // from UiStateManager
    val isNearTop: Boolean = true,
    val isMoveDialogVisible: Boolean = false,
    val isCreateAlbumDialogVisible: Boolean = false,
    val isGridColumnDialogVisible: Boolean = false,
    // from RefreshManager
    val refreshKey: Int = 0,
    // from MediaOperationStateManager
    val showDeleteConfirmDialog: Boolean = false,
    val deleteConfirmMessage: String = "",
    val showAlbumSelectionScreen: Boolean = false,
    val showMoveCopyDialog: Boolean = false,
    val selectedTargetAlbum: Album? = null,
    val showProgressDialog: Boolean = false,
    val operationProgress: Int = 0,
    val operationTotal: Int = 0,
    val currentOperationFileName: String = ""
)
