package com.example.yumoflatimagemanager

import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.RandomMode
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 设置二级页控件 → ViewModel 状态 → 落盘（Item 349 方案 B）。
 *
 * 一级页副标题、二级页控件、相册排序菜单三处共读同一个 ViewModel 状态，所以「切了开关但状态没变」
 * 会同时让一级页副标题和排序菜单停在旧值。这里断言两件事：状态本身变了、并且已经落盘
 * （新建 ViewModel 能读回同一值，说明不是只改内存）。
 */
@RunWith(RobolectricTestRunner::class)
class SettingsViewModelStateTest {

    @get:Rule
    val singletons = SingletonResetRule()

    @get:Rule
    val storage = TempExternalStorageRule()

    private fun newViewModel() = MainViewModel(ApplicationProvider.getApplicationContext(), false)

    @Test
    fun 随机排序开关切换后状态与落盘一致_核心回归() {
        val vm = newViewModel()
        assertTrue("默认应为开启", vm.randomConfig.enabled)

        vm.updateRandomConfig(vm.randomConfig.copy(enabled = false))
        assertFalse("关闭后 ViewModel 状态必须为关", vm.randomConfig.enabled)
        assertEquals(
            "关闭必须落盘（一级页副标题与排序菜单读的是同一处配置）",
            false,
            ConfigManager.readAlbumConfig().randomConfig?.enabled,
        )

        vm.updateRandomConfig(
            vm.randomConfig.copy(enabled = true, mode = RandomMode.RELEVANCE_RANDOM, timeWindowHours = 3)
        )
        assertTrue(vm.randomConfig.enabled)
        assertEquals(RandomMode.RELEVANCE_RANDOM, vm.randomConfig.mode)
        assertEquals(3, vm.randomConfig.timeWindowHours)

        // 落盘而不是只改内存：新建的 ViewModel 读到同一份状态
        assertEquals(vm.randomConfig, newViewModel().randomConfig)
    }

    @Test
    fun 标签回收站档位切换后状态与落盘一致_核心回归() {
        val vm = newViewModel()

        vm.updateTagRecycleConfig(
            vm.tagRecycleConfig.copy(deletionRecordTtlDays = 7, deletionRecordTtlDebugMinutes = 0)
        )
        assertEquals(7, vm.tagRecycleConfig.deletionRecordTtlDays)
        assertEquals("7 天档必须落盘", 7, ConfigManager.readTagConfig().deletionRecordTtlDays)
        assertEquals(0, ConfigManager.readTagConfig().deletionRecordTtlDebugMinutes)

        // 「立即」档：一级页副标题据此显示「立即解绑」
        vm.updateTagRecycleConfig(vm.tagRecycleConfig.copy(deletionRecordTtlDays = 0))
        assertEquals(0, vm.tagRecycleConfig.deletionRecordTtlDays)
        assertEquals(0, ConfigManager.readTagConfig().deletionRecordTtlDays)
    }
}