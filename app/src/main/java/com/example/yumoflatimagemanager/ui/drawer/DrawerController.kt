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

    // 虚拟相册（tag_）叠加层
    var isVirtualAlbumOpen by mutableStateOf(false)
        private set

    var virtualAlbumTagId by mutableStateOf<Long?>(null)
        private set

    var virtualAlbumTagName by mutableStateOf<String?>(null)
        private set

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
    }

    fun openVirtualAlbum(tagId: Long, tagName: String) {
        virtualAlbumTagId = tagId
        virtualAlbumTagName = tagName
        isVirtualAlbumOpen = true
    }

    fun closeVirtualAlbum() {
        isVirtualAlbumOpen = false
    }
}
