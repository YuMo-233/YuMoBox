package com.example.yumoflatimagemanager.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 返回键优先级决策（ADR 0035，接线由 ADR 0037 收口）。
 *
 * 这是用户最易感知的行为之一：层级打开顺序与返回顺序必须相反，
 * 否则会"退回一个看不见的层"或直接退出应用。
 */
class NavStackTest {

    private fun resolve(
        isVirtualAlbumOpen: Boolean = false,
        isSubTagAlbumOpen: Boolean = false,
        isTagManagerOpen: Boolean = false,
        isCreateAlbumDialogVisible: Boolean = false,
        isSelectionMode: Boolean = false,
        isAtRootScreen: Boolean = true,
    ) = resolveBackAction(
        isVirtualAlbumOpen = isVirtualAlbumOpen,
        isSubTagAlbumOpen = isSubTagAlbumOpen,
        isTagManagerOpen = isTagManagerOpen,
        isCreateAlbumDialogVisible = isCreateAlbumDialogVisible,
        isSelectionMode = isSelectionMode,
        isAtRootScreen = isAtRootScreen,
    )

    @Test
    fun `虚拟相册优先于其它所有层`() {
        assertEquals(
            BackAction.CLOSE_VIRTUAL_ALBUM,
            resolve(
                isVirtualAlbumOpen = true,
                isSubTagAlbumOpen = true,
                isTagManagerOpen = true,
                isCreateAlbumDialogVisible = true,
                isSelectionMode = true,
                isAtRootScreen = false,
            )
        )
    }

    @Test
    fun `子标签相册优先于抽屉`() {
        assertEquals(
            BackAction.CLOSE_SUB_TAG_ALBUM,
            resolve(isSubTagAlbumOpen = true, isTagManagerOpen = true)
        )
    }

    @Test
    fun `抽屉优先于对话框与选择态`() {
        assertEquals(
            BackAction.CLOSE_TAG_MANAGER,
            resolve(
                isTagManagerOpen = true,
                isCreateAlbumDialogVisible = true,
                isSelectionMode = true,
                isAtRootScreen = false,
            )
        )
    }

    @Test
    fun `创建相册对话框优先于选择态`() {
        assertEquals(
            BackAction.CLOSE_CREATE_ALBUM_DIALOG,
            resolve(isCreateAlbumDialogVisible = true, isSelectionMode = true, isAtRootScreen = false)
        )
    }

    @Test
    fun `创建相册对话框优先于屏幕返回`() {
        assertEquals(
            BackAction.CLOSE_CREATE_ALBUM_DIALOG,
            resolve(isCreateAlbumDialogVisible = true, isAtRootScreen = false)
        )
    }

    @Test
    fun `选择态优先于屏幕返回`() {
        assertEquals(
            BackAction.EXIT_SELECTION,
            resolve(isSelectionMode = true, isAtRootScreen = false)
        )
    }

    @Test
    fun `相册详情且选择态时先退选择`() {
        // isInAlbumDetail 由宿主注入为「不在根屏」；此时选择态优先于屏幕返回。
        assertEquals(
            BackAction.EXIT_SELECTION,
            resolve(isSelectionMode = true, isAtRootScreen = false)
        )
    }

    @Test
    fun `无覆盖层且不在根屏则屏幕返回`() {
        assertEquals(BackAction.SCREEN_BACK, resolve(isAtRootScreen = false))
    }

    @Test
    fun `无覆盖层且在根屏则退后台`() {
        assertEquals(BackAction.EXIT_TO_BACKGROUND, resolve(isAtRootScreen = true))
    }
}
