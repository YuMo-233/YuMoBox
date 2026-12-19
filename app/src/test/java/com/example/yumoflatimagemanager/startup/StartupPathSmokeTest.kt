package com.example.yumoflatimagemanager.startup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.MainActivity
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.example.yumoflatimagemanager.ui.screens.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/**
 * 启动路径门禁（Item 458）：用户一打开就会走的主路径冒烟——冷启动、热启动、首屏快照、
 * 启动缓存、启动打点。目标是拦住「一打开就闪退」这类问题在投产前复发。
 *
 * 与现有测试同一套前置（SingletonResetRule 清 AppDatabase 等进程级单例、
 * TempExternalStorageRule 隔离外部存储），断言只查「不崩 + 首屏状态正确」，
 * 不碰媒体库真实数据。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StartupPathSmokeTest {

    @get:Rule
    val singletons = SingletonResetRule()

    @get:Rule
    val storage = TempExternalStorageRule()

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `冷启动入口ViewModel构建后首屏为相册页且主题已读取`() {
        // MainActivity.onCreate 走的就是这条：MainViewModel(app, savedInstanceState == null) → start()。
        // 这里不调 start()（与既有 MainViewModel 测试同一口径），只钉「构建不崩 + 首屏状态」：
        // 首屏必须是相册页（Screen.Albums），主题配置（theme.json）必须读得出预设。
        val vm = MainViewModel(context(), true)
        assertEquals(Screen.Albums, vm.currentScreen)
        assertTrue("主题预设应已从配置读出", vm.selectedThemePresetId.isNotBlank())
    }

    @Test
    fun `热启动入口ViewModel构建不崩`() {
        // 进程被杀后重启 / 后台拉活：isColdStart = false 的入口同样不能崩。
        val vm = MainViewModel(context(), false)
        assertEquals(Screen.Albums, vm.currentScreen)
        assertTrue(vm.selectedThemePresetId.isNotBlank())
    }

    @Test
    fun `MainActivity冷启动创建不崩溃`() {
        // 真 Activity 走一遍 onCreate（边到边、快照初始化、ViewModel start、setContent）。
        // 只断言「创建过程不抛异常、内容视图就绪」；首帧组合之后的崩溃由 DTO 形态门禁
        // （UpdateDtoReleaseFormTest）与云端 release 构建兜住。
        // 类上的 @GraphicsMode(NATIVE)：Robolectric 默认图形栈下 Compose 绘制会拿到空
        // Bitmap，与仓库渲染类截图测试同一口径。
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val activity = controller.setup().get()
        assertNotNull(activity)
        assertNotNull(activity.findViewById(android.R.id.content))
        controller.pause().stop().destroy()
    }

    @Test
    fun `启动缓存管理器保存后能读回清空后读不到`() {
        // 「缓存先行显示」是冷启动首帧的第一数据源：存进去的相册必须能原样读回。
        StartupCacheManager.initialize(context())
        val album = Album(
            id = "startup-cache-a1",
            name = "启动缓存相册",
            coverImage = 0,
            count = 3,
            type = AlbumType.MAIN
        )
        runBlocking {
            StartupCacheManager.saveAlbumsCache(listOf(album))
            val loaded = StartupCacheManager.loadAlbumsCache()
            assertNotNull("保存后的相册缓存应能读回", loaded)
            assertEquals(1, loaded!!.size)
            assertEquals("startup-cache-a1", loaded[0].id)
            assertEquals("启动缓存相册", loaded[0].name)
            assertEquals(3, loaded[0].count)
            StartupCacheManager.clearAllCache()
            assertNull("清空后应读不到", StartupCacheManager.loadAlbumsCache())
        }
    }

    @Test
    fun `首屏快照缺失时安全降级`() {
        // 热启动/重启后靠快照防白闪：快照不存在时必须安静降级，绝不崩。
        HomeScreenSnapshotManager.initialize(context())
        HomeScreenSnapshotManager.deleteSnapshot()
        assertFalse(HomeScreenSnapshotManager.hasSnapshot())
        assertNull(HomeScreenSnapshotManager.loadSnapshot())
        assertNull(HomeScreenSnapshotManager.getWindowBackgroundDrawable(context()))
    }

    @Test
    fun `启动打点全链路记录不抛异常`() {
        // MainActivity.onCreate 的打点链：startStage → endStage → logTotalStartupTime。
        StartupPerformanceMonitor.startStage("单测阶段")
        StartupPerformanceMonitor.endStage("单测阶段")
        StartupPerformanceMonitor.logTotalStartupTime()
        StartupPerformanceMonitor.logPerformanceMetrics()
    }
}