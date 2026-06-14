package com.example.yumoflatimagemanager.ui.drawer

import android.app.Activity
import android.view.WindowManager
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

    var isVirtualAlbumOpen by mutableStateOf(false)
        private set

    var virtualAlbumTagId by mutableStateOf<Long?>(null)
        private set

    var virtualAlbumTagName by mutableStateOf<String?>(null)
        private set

    private var savedSoftInputMode: Int? = null
    private var activity: Activity? = null

    fun attach(activity: Activity) {
        this.activity = activity
    }

    fun detach() {
        restoreSoftInputMode()
        this.activity = null
    }

    fun openTagManager() {
        isTagManagerOpen = true
        setAdjustNothing()
    }

    fun closeTagManager() {
        isTagManagerOpen = false
        restoreSoftInputMode()
    }

    fun toggleTagManager() {
        isTagManagerOpen = !isTagManagerOpen
        if (isTagManagerOpen) setAdjustNothing() else restoreSoftInputMode()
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

    private fun setAdjustNothing() {
        val act = activity ?: return
        if (savedSoftInputMode == null) {
            savedSoftInputMode = act.window?.attributes?.softInputMode
        }
        act.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
    }

    private fun restoreSoftInputMode() {
        val act = activity ?: return
        val mode = savedSoftInputMode ?: return
        savedSoftInputMode = null
        act.window?.setSoftInputMode(mode)
    }
}
