package com.example.yumoflatimagemanager.update

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 后台检查与提示节流（Item 357 验收第 1 条）：
 * 同版本只弹一次；检查失败静默降级、不抛到主流程。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class UpdateManagerTest {

    private lateinit var context: Context

    private class FakeApi(
        private val releases: List<ReleaseInfo> = emptyList(),
        private val error: Throwable? = null
    ) : ReleasesApi {
        var calls = 0
            private set

        override suspend fun fetch(limit: Int, etag: String?): ReleasesResult {
            calls++
            error?.let { throw it }
            return ReleasesResult.Ok(releases)
        }
    }

    private fun release(version: String): ReleaseInfo = ReleaseInfo(
        version = version,
        tag = "v" + version,
        title = version,
        notes = "修复若干问题",
        publishedAt = "2025-01-01T00:00:00Z",
        prerelease = false,
        htmlUrl = "https://example.com/" + version,
        apkUrl = "https://example.com/app.apk",
        apkName = "app-release.apk",
        apkSizeBytes = 2048L
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(UpdateState.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        UpdateManager.resetForTest()
        UpdateManager.currentVersion = { "1.1.7" }
        UpdateManager.clock = { 1_000_000L }
    }

    @After
    fun tearDown() {
        UpdateManager.resetForTest()
        context.getSharedPreferences(UpdateState.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun `检到新版本后同一版本只弹一次`() = runBlocking {
        UpdateManager.api = FakeApi(listOf(release("1.2.0")))

        val first = UpdateManager.manualCheck(context)
        assertTrue(first is UpdateManager.ManualResult.NewVersion)
        assertNotNull(UpdateManager.pending)

        assertTrue(UpdateManager.presentPending(context) {})
        // 弹过就记下版本号：同版本不再弹
        assertEquals("1.2.0", UpdateState.of(context).dismissedVersion)
        assertFalse(UpdateManager.presentPending(context) {})

        // 再查一次同一版本：pending 不再挂起，仍然不弹
        UpdateManager.manualCheck(context)
        assertNull(UpdateManager.pending)
        assertFalse(UpdateManager.presentPending(context) {})
    }

    @Test
    fun `更新的版本号会再次弹`() = runBlocking {
        UpdateManager.api = FakeApi(listOf(release("1.2.0")))
        UpdateManager.manualCheck(context)
        assertTrue(UpdateManager.presentPending(context) {})

        UpdateManager.api = FakeApi(listOf(release("1.3.0")))
        UpdateManager.manualCheck(context)
        assertTrue(UpdateManager.presentPending(context) {})
        assertEquals("1.3.0", UpdateState.of(context).dismissedVersion)
    }

    @Test
    fun `已是最新版本时不弹提示`() = runBlocking {
        UpdateManager.api = FakeApi(listOf(release("1.1.7")))

        val result = UpdateManager.manualCheck(context)
        assertTrue(result is UpdateManager.ManualResult.Latest)
        assertNull(UpdateManager.pending)
        assertFalse(UpdateManager.presentPending(context) {})
    }

    @Test
    fun `后台检查抛异常不影响主流程也不挂起提示`() = runBlocking {
        UpdateManager.api = FakeApi(error = IllegalStateException("网络炸了"))

        // 后台路径：异常被吞掉，不抛到调用方
        UpdateManager.checkInBackground(context, CoroutineScope(Dispatchers.Unconfined))
        delay(300)
        assertNull(UpdateManager.pending)
        assertEquals(0L, UpdateState.of(context).lastCheckAt)

        // 手动路径：异常转成可展示的错误结果
        val manual = UpdateManager.manualCheck(context)
        assertTrue(manual is UpdateManager.ManualResult.Error)
    }
}
