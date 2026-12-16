package com.example.yumoflatimagemanager

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.PreferencesManager
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * item348：设置页「编辑标签自动聚焦搜索」开关的持久化。
 *
 * 走设置页同一对入口 [MainViewModel.changeTagSelectionAutoFocus] / `tagSelectionAutoFocus`，
 * 再核 SharedPreferences 里的真值；默认必须为关（老用户无感）。
 */
@RunWith(RobolectricTestRunner::class)
class TagSelectionAutoFocusSettingTest {

    @get:Rule
    val singletons = SingletonResetRule()

    @get:Rule
    val storage = TempExternalStorageRule()

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `设置页开关切换后持久化值正确`() {
        val vm = MainViewModel(context(), false)
        val prefs = PreferencesManager.getInstance(context())

        // 默认关
        assertThat(vm.tagSelectionAutoFocus).isFalse()
        assertThat(prefs.isTagSelectionAutoFocusEnabled()).isFalse()

        // 设置页点开：Switch.onCheckedChange 走的就是这一对
        vm.changeTagSelectionAutoFocus(true)
        assertThat(vm.tagSelectionAutoFocus).isTrue()
        assertThat(prefs.isTagSelectionAutoFocusEnabled()).isTrue()

        // 再关回去，落盘同步跟随
        vm.changeTagSelectionAutoFocus(false)
        assertThat(vm.tagSelectionAutoFocus).isFalse()
        assertThat(prefs.isTagSelectionAutoFocusEnabled()).isFalse()
    }
}
