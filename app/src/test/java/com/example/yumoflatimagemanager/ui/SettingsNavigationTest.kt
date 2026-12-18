package com.example.yumoflatimagemanager.ui

import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.feature.nav.NavigationCoordinator
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.example.yumoflatimagemanager.ui.screens.Screen
import com.example.yumoflatimagemanager.ui.screens.SettingsEntry
import com.example.yumoflatimagemanager.ui.screens.isSettingsSubPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 设置域导航（Item 349 方案 B）：一级页 = 进入设置的落地页，6 个二级页返回一级页。
 *
 * 走真实链路：系统返回键 → `MainActivity` 的 OnBackPressedCallback →
 * `MainViewModel.handleBackPress` → `NavigationCoordinator`（决策）→ `ScreenManagerImpl.handleBackPress`
 * （屏幕返回）。所以这里直接调 `vm.handleBackPress(...)` 就等于按了系统返回键，断言的落点
 * 与真机一致；顶部栏返回按钮的接线另有 `SettingsSubPageTest`（点按钮 → onBack）。
 *
 * 全 false 的 BackLayerState = 抽屉/子抽屉/标签管理都关着，且不在根屏（相册列表），
 * 于是决策滑到最低一级：屏幕返回。
 */
@RunWith(RobolectricTestRunner::class)
class SettingsNavigationTest {

    @get:Rule
    val singletons = SingletonResetRule()

    @get:Rule
    val storage = TempExternalStorageRule()

    private fun vm() = MainViewModel(ApplicationProvider.getApplicationContext(), false)

    private fun pressSystemBack(vm: MainViewModel): BackAction {
        val atRoot = vm.currentScreen is Screen.Albums
        return vm.handleBackPress(
            NavigationCoordinator.BackLayerState(
                isVirtualAlbumOpen = false,
                isSubTagAlbumOpen = false,
                isTagManagerOpen = false,
                isAtRootScreen = atRoot,
            )
        )
    }

    @Test
    fun 进入设置默认落地一级页() {
        val vm = vm()
        vm.navigateToSettings()
        assertEquals(Screen.Settings, vm.currentScreen)
    }

    @Test
    fun 七个入口分别进入对应二级页() {
        val vm = vm()
        val expected = mapOf(
            SettingsEntry.ACCOUNT to Screen.SettingsAccounts,
            SettingsEntry.CLOUD_CENTER to Screen.SettingsCloudCenter,
            SettingsEntry.CLOUD_MEDIA to Screen.SettingsCloudMedia,
            SettingsEntry.RANDOM_SORT to Screen.SettingsRandomSort,
            SettingsEntry.TAG_RECYCLE to Screen.SettingsTagRecycle,
            SettingsEntry.PIXEL_ART to Screen.SettingsPixelArt,
            SettingsEntry.APPEARANCE to Screen.SettingsAppearance,
        )
        expected.forEach { (entry, screen) ->
            vm.navigateToSettingsEntry(entry)
            assertEquals("入口 " + entry.title + " 应进入自己的二级页", screen, vm.currentScreen)
            assertTrue("二级页 " + entry.title + " 必须被识别为设置子页", vm.currentScreen.isSettingsSubPage)
        }
    }

    @Test
    fun 七个二级页按系统返回键都回到一级页() {
        val vm = vm()
        SettingsEntry.entries.forEach { entry ->
            vm.navigateToSettingsEntry(entry)
            val action = pressSystemBack(vm)
            assertEquals(
                "二级页 " + entry.title + " 的返回应交给屏幕返回处理",
                BackAction.SCREEN_BACK,
                action,
            )
            assertEquals(
                "二级页 " + entry.title + " 按返回键应回一级页",
                Screen.Settings,
                vm.currentScreen,
            )
        }
    }

    @Test
    fun 一级页按返回键回到相册列表() {
        val vm = vm()
        vm.navigateToSettings()
        pressSystemBack(vm)
        assertEquals(Screen.Albums, vm.currentScreen)
    }

    @Test
    fun 阿里云盘登录页返回键回云盘中心() {
        val vm = vm()
        vm.navigateToSettingsEntry(SettingsEntry.CLOUD_CENTER)
        vm.navigateToAliyunLogin()
        assertEquals(Screen.SettingsAliyunLogin, vm.currentScreen)
        assertTrue(vm.currentScreen.isSettingsSubPage)
        val action = pressSystemBack(vm)
        assertEquals(BackAction.SCREEN_BACK, action)
        assertEquals(Screen.SettingsCloudCenter, vm.currentScreen)
    }
}
