package com.example.yumoflatimagemanager.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 返回键优先级决策（ADR 0035）。
 *
 * 这是用户最易感知的行为之一：层级打开顺序与返回顺序必须相反，
 * 否则会"退回一个看不见的层"或直接退出应用。
 */
class NavStackTest {

    @Test
    fun `虚拟相册优先于其它所有层`() {
        assertEquals(
            BackAction.CLOSE_VIRTUAL_ALBUM,
            resolveBackAction(
                isVirtualAlbumOpen = true,
                isSubTagAlbumOpen = true,
                isTagManagerOpen = true,
                isAtRootScreen = false,
            )
        )
    }

    @Test
    fun `子标签相册优先于抽屉`() {
        assertEquals(
            BackAction.CLOSE_SUB_TAG_ALBUM,
            resolveBackAction(
                isVirtualAlbumOpen = false,
                isSubTagAlbumOpen = true,
                isTagManagerOpen = true,
                isAtRootScreen = true,
            )
        )
    }

    @Test
    fun `抽屉优先于屏幕返回`() {
        assertEquals(
            BackAction.CLOSE_TAG_MANAGER,
            resolveBackAction(
                isVirtualAlbumOpen = false,
                isSubTagAlbumOpen = false,
                isTagManagerOpen = true,
                isAtRootScreen = false,
            )
        )
    }

    @Test
    fun `无覆盖层且不在根屏则屏幕返回`() {
        assertEquals(
            BackAction.SCREEN_BACK,
            resolveBackAction(
                isVirtualAlbumOpen = false,
                isSubTagAlbumOpen = false,
                isTagManagerOpen = false,
                isAtRootScreen = false,
            )
        )
    }

    @Test
    fun `无覆盖层且在根屏则退后台`() {
        assertEquals(
            BackAction.EXIT_TO_BACKGROUND,
            resolveBackAction(
                isVirtualAlbumOpen = false,
                isSubTagAlbumOpen = false,
                isTagManagerOpen = false,
                isAtRootScreen = true,
            )
        )
    }
}
