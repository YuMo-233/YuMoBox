package com.example.yumoflatimagemanager.ui

import com.example.yumoflatimagemanager.ui.screens.Screen
import com.example.yumoflatimagemanager.ui.screens.SettingsEntry
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 转场方向：ScreenTransitions 的偏移符号 + ScreenManagerImpl 对每次导航的方向归类。
 * 方向约定：Forward = 新页从右入（+）/ 旧页向左出（-）；Back = 新页从左入（-）/ 旧页向右出（+）。
 */
class ScreenTransitionsTest {

    @Test
    fun `前进方向 新页从右入 旧页向左出`() {
        assertEquals(1080, ScreenTransitions.enterOffsetX(NavDirection.Forward, 1080))
        assertEquals(-1080, ScreenTransitions.exitOffsetX(NavDirection.Forward, 1080))
    }

    @Test
    fun `返回方向 新页从左入 旧页向右出`() {
        assertEquals(-1080, ScreenTransitions.enterOffsetX(NavDirection.Back, 1080))
        assertEquals(1080, ScreenTransitions.exitOffsetX(NavDirection.Back, 1080))
    }

    @Test
    fun `初始为相册列表且方向为前进`() {
        val sm = ScreenManagerImpl()
        assertEquals(Screen.Albums, sm.currentScreen)
        assertEquals(NavDirection.Forward, sm.navDirection)
    }

    @Test
    fun `相册详情前进进入 返回后退`() {
        val sm = ScreenManagerImpl()
        sm.navigateToAlbumDetail()
        assertEquals(Screen.AlbumDetail, sm.currentScreen)
        assertEquals(NavDirection.Forward, sm.navDirection)
        sm.handleBackPress()
        assertEquals(Screen.Albums, sm.currentScreen)
        assertEquals(NavDirection.Back, sm.navDirection)
    }

    @Test
    fun `设置一级页前进进入 返回后退`() {
        val sm = ScreenManagerImpl()
        sm.navigateToSettings()
        assertEquals(Screen.Settings, sm.currentScreen)
        assertEquals(NavDirection.Forward, sm.navDirection)
        sm.handleBackPress()
        assertEquals(Screen.Albums, sm.currentScreen)
        assertEquals(NavDirection.Back, sm.navDirection)
    }

    @Test
    fun `六个设置二级页进入前进 返回一级页后退`() {
        SettingsEntry.entries.forEach { entry ->
            val sm = ScreenManagerImpl()
            sm.navigateToSettings()
            sm.navigateToSettingsEntry(entry)
            assertEquals("入口 " + entry.title + " 应前进进入", NavDirection.Forward, sm.navDirection)
            sm.handleBackPress()
            assertEquals("入口 " + entry.title + " 返回应回一级页", Screen.Settings, sm.currentScreen)
            assertEquals("入口 " + entry.title + " 返回应为后退", NavDirection.Back, sm.navDirection)
        }
    }

    @Test
    fun `关于到更新前进 更新返回关于后退`() {
        val sm = ScreenManagerImpl()
        sm.navigateToAbout()
        assertEquals(Screen.About, sm.currentScreen)
        assertEquals(NavDirection.Forward, sm.navDirection)
        sm.navigateToUpdate()
        assertEquals(Screen.Update, sm.currentScreen)
        assertEquals(NavDirection.Forward, sm.navDirection)
        sm.handleBackPress()
        assertEquals(Screen.About, sm.currentScreen)
        assertEquals(NavDirection.Back, sm.navDirection)
    }

    @Test
    fun `更新页到设置属于返回后退`() {
        val sm = ScreenManagerImpl()
        sm.navigateToAbout()
        sm.navigateToUpdate()
        sm.navigateToSettings()
        assertEquals(Screen.Settings, sm.currentScreen)
        assertEquals(NavDirection.Back, sm.navDirection)
    }

    @Test
    fun `关于返回相册列表为后退`() {
        val sm = ScreenManagerImpl()
        sm.navigateToAbout()
        sm.navigateToAlbums()
        assertEquals(Screen.Albums, sm.currentScreen)
        assertEquals(NavDirection.Back, sm.navDirection)
    }

    @Test
    fun `分类相册编辑前进进入 返回后退`() {
        val sm = ScreenManagerImpl()
        sm.navigateToAlbumEdit()
        assertEquals(Screen.AlbumEdit, sm.currentScreen)
        assertEquals(NavDirection.Forward, sm.navDirection)
        sm.handleBackPress()
        assertEquals(Screen.Albums, sm.currentScreen)
        assertEquals(NavDirection.Back, sm.navDirection)
    }
}
