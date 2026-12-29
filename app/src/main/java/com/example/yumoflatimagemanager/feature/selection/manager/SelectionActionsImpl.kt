package com.example.yumoflatimagemanager.feature.selection.manager

import android.content.Context
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.feature.selection.SelectionActions
import com.example.yumoflatimagemanager.ui.AlbumManager
import com.example.yumoflatimagemanager.ui.RefreshManager
import com.example.yumoflatimagemanager.ui.ScreenManager
import com.example.yumoflatimagemanager.ui.SelectionManagerImpl

/**
 * [SelectionActions] 的实现：把 UI 意图（点击/长按/拖选/全选/页面跳转）派发到
 * SelectionManager / ScreenManager / AlbumManager，并在进入相册时触发图片加载。
 *
 * 依赖以 provider lambda 传入（同 TagActionsImpl / MediaActionsImpl），
 * 避免 feature 包反向依赖 ViewModel。
 */
class SelectionActionsImpl(
    private val contextProvider: () -> Context,
    private val selectionManagerProvider: () -> SelectionManagerImpl,
    private val screenManagerProvider: () -> ScreenManager,
    private val refreshManagerProvider: () -> RefreshManager,
    private val albumManagerProvider: () -> AlbumManager,
    private val isSelectionModeProvider: () -> Boolean,
    private val filteredImagesProvider: () -> List<ImageItem>,
    private val mergedAlbumsProvider: () -> List<Album>,
    private val selectedAlbumsProvider: () -> List<Album>,
    private val onLoadAlbumImages: (Album) -> Unit,
    private val onClearMovedImages: () -> Unit
) : SelectionActions {

    private val selection get() = selectionManagerProvider()
    private val screen get() = screenManagerProvider()
    private val refresh get() = refreshManagerProvider()

    // ── 图片交互 ────────────────────────────────────────────────────

    override fun onImageClick(image: ImageItem) {
        if (isSelectionModeProvider()) {
            // 选择模式下，点击图片切换选择状态
            selection.selectImage(image)
        }
        // 非选择模式下，图片查看由 UI 层处理
    }

    override fun onImageLongClick(image: ImageItem): Boolean {
        if (!isSelectionModeProvider()) {
            // 非选择模式下，长按图片进入选择模式并选中当前项
            selection.toggleSelectionMode()
            // 立即选中当前项，作为锚点
            selection.selectImage(image)
        }
        return true
    }

    override fun onImageDragSelect(imagesToSelect: List<ImageItem>) {
        // 直接同步选中列表到 SelectionManager，避免走 selectImages 的复杂条件判断，
        // 否则单击结果会被拖选的判定干扰
        if (isSelectionModeProvider()) {
            val currentSelected = selection.selectedImages.toMutableList()
            currentSelected.clear()
            currentSelected.addAll(imagesToSelect)
            selection.selectedImages = currentSelected
        }
    }

    override fun isImageSelected(image: ImageItem): Boolean {
        return selection.isImageSelected(image)
    }

    override fun selectAllImages() {
        selection.selectAllImages(filteredImagesProvider())
    }

    override fun toggleSelectionMode() {
        selection.toggleSelectionMode()
    }

    // ── 相册交互 ────────────────────────────────────────────────────

    override fun onAlbumClick(album: Album) {
        // 分类相册：首次无配置时进入编辑页
        if (album.type == AlbumType.GROUPED) {
            val childIds = ConfigManager.readAlbumConfig().groupedAlbumChildIds
            if (childIds.isEmpty()) {
                screen.navigateToAlbumEdit()
                return
            }
        }

        // 只刷新选择模式状态，不刷新所有UI状态
        refresh.refreshSelectionMode()

        // 切换到相册详情屏幕
        screen.navigateToAlbumDetail()

        // 选中该相册
        albumManagerProvider().switchToAlbum(album)

        // 加载该相册的图片
        onLoadAlbumImages(album)
    }

    override fun onAlbumSelect(album: Album) {
        if (isSelectionModeProvider()) {
            // 选择模式下，点击相册切换选择状态
            selection.selectAlbum(album)
        }
    }

    override fun onAlbumLongClick(album: Album): Boolean {
        if (!isSelectionModeProvider()) {
            // 非选择模式下，长按相册进入选择模式
            selection.toggleSelectionMode()
            selection.selectAlbum(album)
        }
        return true
    }

    override fun isAlbumSelected(album: Album): Boolean {
        return selection.isAlbumSelected(album)
    }

    override fun getSelectedAlbumsList(): List<Album> {
        return selectedAlbumsProvider()
    }

    override fun selectAllAlbums() {
        selection.selectAllAlbums(mergedAlbumsProvider())
    }

    // ── 屏幕导航 ────────────────────────────────────────────────────

    override fun navigateToAlbums() {
        // 清空移动图片标记
        onClearMovedImages()
        // 只刷新选择模式状态，不刷新所有UI状态
        refresh.refreshSelectionMode()
        screen.navigateToAlbums()
        // 同化检查（返回主页面时触发）
        com.example.yumoflatimagemanager.secure.SecureModeManager.requestAssimilation(contextProvider())
    }

    override fun navigateToSettings() {
        // 进入设置时也刷新选择模式状态
        refresh.refreshSelectionMode()
        screen.navigateToSettings()
    }

    override fun navigateToAbout() {
        // 进入关于页时也刷新选择模式状态
        refresh.refreshSelectionMode()
        screen.navigateToAbout()
    }

    override fun navigateToUpdate() {
        screen.navigateToUpdate()
    }

    override fun navigateToAlbumEdit() {
        refresh.refreshSelectionMode()
        screen.navigateToAlbumEdit()
    }
}
