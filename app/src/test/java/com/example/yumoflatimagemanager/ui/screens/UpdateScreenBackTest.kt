package com.example.yumoflatimagemanager.ui.screens

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.example.yumoflatimagemanager.update.ReleasesApi
import com.example.yumoflatimagemanager.update.ReleasesResult
import com.example.yumoflatimagemanager.update.UpdateManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Item 505：更新页返回必须回「关于页」（入口在「关于」页），不是设置页。
 *
 * 更新页的两条返回链路都要钉住：
 * - 系统返回键走 UpdateScreen 注册的 BackHandler（后注册优先命中，绕过 ScreenManager.handleBackPress）；
 * - 顶栏返回按钮走 UpdateScreenContent 的 onBack。
 * 两条都必须落到 Screen.About，与 ScreenManager.handleBackPress 的 Screen.Update 分支一致。
 *
 * 更新页挂载会触发 UpdateManager.loadReleaseDetails 拉更新日志，用测试替身掐断网络，
 * 与 UpdateManagerTest 的 FakeApi 同一做法。
 */
@RunWith(RobolectricTestRunner::class)
class UpdateScreenBackTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val singletons = SingletonResetRule()

    @get:Rule
    val storage = TempExternalStorageRule()

    private class FakeApi : ReleasesApi {
        override suspend fun fetch(limit: Int, etag: String?): ReleasesResult =
            ReleasesResult.Ok(emptyList())
    }

    @Before
    fun setUp() {
        UpdateManager.resetForTest()
        UpdateManager.api = FakeApi()
    }

    @After
    fun tearDown() {
        UpdateManager.resetForTest()
    }

    private fun mountedUpdateViewModel(): MainViewModel {
        val vm = MainViewModel(ApplicationProvider.getApplicationContext(), false)
        // 与真实入口一致：从关于页进入更新页
        vm.navigateToAbout()
        vm.navigateToUpdate()
        assertEquals(Screen.Update, vm.currentScreen)
        return vm
    }

    @Test
    fun `更新页系统返回键回到关于页`() {
        val vm = mountedUpdateViewModel()

        compose.setContent { UpdateScreen(viewModel = vm) }
        compose.waitForIdle()

        compose.activity.onBackPressedDispatcher.onBackPressed()
        compose.waitForIdle()

        assertEquals("更新页返回应回关于页（入口在「关于」页），不是设置页", Screen.About, vm.currentScreen)
    }

    @Test
    fun `更新页顶栏返回按钮回到关于页`() {
        val vm = mountedUpdateViewModel()

        compose.setContent { UpdateScreen(viewModel = vm) }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("返回").performClick()
        compose.waitForIdle()

        assertEquals("顶栏返回应回关于页（入口在「关于」页），不是设置页", Screen.About, vm.currentScreen)
    }
}
