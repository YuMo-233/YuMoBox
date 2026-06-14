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

    // 钻取时保留子标签相册内容不被销毁
    var subTagAlbumKeepAlive by mutableStateOf(false)
        private set

    // 子标签相册钻取状态：从子标签相册点击卡片进入相册详情时记录
    var subTagAlbumDrilldownActive by mutableStateOf(false)
        private set
    var subTagAlbumReturnedFromDrilldown by mutableStateOf(false)
        private set
    private var drilldownSavedParentId: Long? = null
    private var drilldownSavedParentName: String? = null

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
        subTagAlbumKeepAlive = false
    }

    fun setSubTagAlbumDrilldown() {
        subTagAlbumDrilldownActive = true
        subTagAlbumReturnedFromDrilldown = false
        drilldownSavedParentId = subTagAlbumParentId
        drilldownSavedParentName = subTagAlbumParentName
    }

    fun clearSubTagAlbumDrilldown() {
        subTagAlbumDrilldownActive = false
        drilldownSavedParentId = null
        drilldownSavedParentName = null
    }

    /**
     * 钻取进入相册详情，隐藏但不销毁子标签相册内容
     */
    fun hideSubTagAlbumForDrilldown() {
        subTagAlbumKeepAlive = true
        isSubTagAlbumOpen = false
        subTagAlbumReturnedFromDrilldown = true
        subTagAlbumDrilldownActive = false
    }

    /**
     * 从钻取返回，重新显示子标签相册
     */
    fun showSubTagAlbumFromDrilldown() {
        subTagAlbumKeepAlive = false
        isSubTagAlbumOpen = true
    }

    fun clearReturnedFromDrilldown() {
        subTagAlbumReturnedFromDrilldown = false
    }
}
