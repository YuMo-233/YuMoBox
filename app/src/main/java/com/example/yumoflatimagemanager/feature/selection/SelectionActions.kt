package com.example.yumoflatimagemanager.feature.selection

import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.ImageItem

/**
 * 选择与屏幕导航对外契约：图片/相册的点击、长按、拖选，全选，以及四个页面跳转。
 *
 * 由 MainViewModel 以 Kotlin 接口委托（`by`）持有；实现见
 * [com.example.yumoflatimagemanager.feature.selection.manager.SelectionActionsImpl]。
 *
 * 注意（ADR 0023）：这里的方法大多是薄转发到 [com.example.yumoflatimagemanager.ui.SelectionManager]
 * 与 ScreenManager。之所以仍然抽出，是为了让 MainViewModel 收敛到 500~800 行的健康区间、
 * 并把这批 UI 意图集中成一处置放点；代价是每次点击多一层虚调用。
 */
interface SelectionActions {

    // ── 图片交互 ────────────────────────────────────────────────────
    fun onImageClick(image: ImageItem)
    fun onImageLongClick(image: ImageItem): Boolean
    fun onImageDragSelect(imagesToSelect: List<ImageItem>)
    fun isImageSelected(image: ImageItem): Boolean
    fun selectAllImages()
    fun toggleSelectionMode()

    // ── 相册交互 ────────────────────────────────────────────────────
    fun onAlbumClick(album: Album)
    fun onAlbumSelect(album: Album)
    fun onAlbumLongClick(album: Album): Boolean
    fun isAlbumSelected(album: Album): Boolean
    fun getSelectedAlbumsList(): List<Album>
    fun selectAllAlbums()

    // ── 屏幕导航 ────────────────────────────────────────────────────
    fun navigateToAlbums()
    fun navigateToSettings()
    fun navigateToAbout()
    fun navigateToUpdate()
    fun navigateToAlbumEdit()
}
