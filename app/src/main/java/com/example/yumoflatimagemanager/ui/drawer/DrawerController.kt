package com.example.yumoflatimagemanager.ui.drawer

import android.app.Activity
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yumoflatimagemanager.ui.NavDirection

class DrawerController {
    var isTagManagerOpen by mutableStateOf(false)
        private set

    var isSubTagAlbumOpen by mutableStateOf(false)
        private set

    /** 子标签相册叠加层本次开/关方向：打开 = 前进（右入），关闭 = 返回（右出） */
    var subTagAlbumNavDirection by mutableStateOf(NavDirection.Forward)
        private set

    var subTagAlbumParentId by mutableStateOf<Long?>(null)
        private set

    var subTagAlbumParentName by mutableStateOf<String?>(null)
        private set

    var isVirtualAlbumOpen by mutableStateOf(false)
        private set

    /** 虚拟相册叠加层本次开/关方向：打开 = 前进（右入），关闭 = 返回（右出） */
    var virtualAlbumNavDirection by mutableStateOf(NavDirection.Forward)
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

    fun openSubTagAlbum(parentTagId: Long, parentTagName: String) {
        subTagAlbumParentId = parentTagId
        subTagAlbumParentName = parentTagName
        subTagAlbumNavDirection = NavDirection.Forward
        isSubTagAlbumOpen = true
    }

    fun closeSubTagAlbum() {
        subTagAlbumNavDirection = NavDirection.Back
        isSubTagAlbumOpen = false
    }

    fun openVirtualAlbum(tagId: Long, tagName: String) {
        virtualAlbumTagId = tagId
        virtualAlbumTagName = tagName
        virtualAlbumNavDirection = NavDirection.Forward
        isVirtualAlbumOpen = true
    }

    fun closeVirtualAlbum() {
        virtualAlbumNavDirection = NavDirection.Back
        isVirtualAlbumOpen = false
    }

    private fun setAdjustNothing() {
        val act = activity ?: return
        if (savedSoftInputMode == null) {
            savedSoftInputMode = act.window?.attributes?.softInputMode
        }
        act.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    private fun restoreSoftInputMode() {
        val act = activity ?: return
        val mode = savedSoftInputMode ?: return
        savedSoftInputMode = null
        act.window?.setSoftInputMode(mode)
    }
}
