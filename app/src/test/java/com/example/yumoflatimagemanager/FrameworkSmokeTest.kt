package com.example.yumoflatimagemanager

import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.testutil.AppDispatchersRule
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 框架冒烟（ADR 0029）：验证 Robolectric 能起、TestApplication 生效、appContext 已注入。
 * 这是整套 Robolectric 测试的「灯亮了没有」检查，后续所有用例都依赖这些前置条件。
 *
 * sdk 与 application 由 app/src/test/resources/robolectric.properties 全局指定。
 */
@RunWith(RobolectricTestRunner::class)
class FrameworkSmokeTest {

    @get:Rule
    val dispatchers = AppDispatchersRule()

    @Test
    fun `Robolectric 跑在 SDK 36`() {
        assertThat(android.os.Build.VERSION.SDK_INT).isEqualTo(36)
    }

    @Test
    fun `使用测试 Application 而非 AppApplication`() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        // 不继承 AppApplication → 不会启动前台初始化服务与 WorkManager
        assertThat(app).isInstanceOf(TestApplication::class.java)
        assertThat(app).isNotInstanceOf(AppApplication::class.java)
    }

    @Test
    fun `全局 appContext 已由测试 Application 注入`() {
        assertThat(AppApplication.appContext).isNotNull()
        assertThat(AppApplication.appContext)
            .isSameInstanceAs(ApplicationProvider.getApplicationContext<android.content.Context>())
    }
}
