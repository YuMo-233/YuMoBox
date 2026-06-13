package com.example.yumoflatimagemanager.ui.drawer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class DrawerController {
    var isTagManagerOpen by mutableStateOf(false)
        private set

    var isDeletedImagesOverlayOpen by mutableStateOf(false)
        private set

    var isSubTagAlbumOpen by mutableStateOf(false)
        private set

    var subTagAlbumParentId by mutableStateOf<Long?>(null)
        private set

    var subTagAlbumParentName by mutableStateOf<String?>(null)
        private set

    // 子标签相册钻取状态：从子标签相册点击卡片进入相册详情时记录
    // 返回时用于恢复子标签相册
    var subTagAlbumDrilldownActive by mutableStateOf(false)
        private set
    var subTagAlbumReturnedFromDrilldown by mutableStateOf(false)
        private set
    var drilldownRestoreNavStack by mutableStateOf<List<Long>?>(null)
    private var drilldownSavedParentId: Long? = null
    private var drilldownSavedParentName: String? = null
    private var drilldownSavedNavStack: List<Long>? = null

    fun openTagManager() {
        isTagManagerOpen = true
    }

    fun closeTagManager() {
        isTagManagerOpen = false
    }

    fun toggleTagManager() {
        isTagManagerOpen = !isTagManagerOpen
    }

    fun openDeletedImagesOverlay() {
        isDeletedImagesOverlayOpen = true
    }

    fun closeDeletedImagesOverlay() {
        isDeletedImagesOverlayOpen = false
    }

    fun openSubTagAlbum(parentTagId: Long, parentTagName: String) {
        subTagAlbumParentId = parentTagId
        subTagAlbumParentName = parentTagName
        isSubTagAlbumOpen = true
    }

    fun closeSubTagAlbum() {
        isSubTagAlbumOpen = false
        // 不清空 parentId — AnimatedVisibility 退出动画期间需要内容
    }

    fun setSubTagAlbumDrilldown(currentNavStack: List<Long> = emptyList()) {
        subTagAlbumDrilldownActive = true
        subTagAlbumReturnedFromDrilldown = false
        drilldownSavedParentId = subTagAlbumParentId
        drilldownSavedParentName = subTagAlbumParentName
        drilldownSavedNavStack = currentNavStack
    }

    fun clearSubTagAlbumDrilldown() {
        subTagAlbumDrilldownActive = false
        drilldownSavedParentId = null
        drilldownSavedParentName = null
        drilldownSavedNavStack = null
    }

    fun reopenSubTagAlbumFromDrilldown(): List<Long>? {
        subTagAlbumDrilldownActive = false
        val id = drilldownSavedParentId ?: return null
        val name = drilldownSavedParentName ?: ""
        val navStack = drilldownSavedNavStack
        drilldownSavedParentId = null
        drilldownSavedParentName = null
        drilldownSavedNavStack = null
        if (id != subTagAlbumParentId || !isSubTagAlbumOpen) {
            openSubTagAlbum(id, name)
        }
        drilldownRestoreNavStack = navStack
        subTagAlbumReturnedFromDrilldown = true
        return navStack
    }

    fun clearReturnedFromDrilldown() {
        subTagAlbumReturnedFromDrilldown = false
    }
}
