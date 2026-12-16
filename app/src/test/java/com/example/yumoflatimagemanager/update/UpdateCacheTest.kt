package com.example.yumoflatimagemanager.update

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 更新日志缓存（Item 357 验收第 1 条）：内存/磁盘都有上限，超限淘汰最旧；损坏文件丢弃重拉。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class UpdateCacheTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        dir = File(context.cacheDir, "update-cache-test")
        dir.deleteRecursively()
        dir.mkdirs()
    }

    private fun release(version: String, notes: String = "日志"): ReleaseInfo = ReleaseInfo(
        version = version,
        tag = "v" + version,
        title = version,
        notes = notes,
        publishedAt = "2025-01-01T00:00:00Z",
        prerelease = false,
        htmlUrl = "https://example.com/" + version,
        apkUrl = "https://example.com/app-" + version + ".apk",
        apkName = "app-release.apk",
        apkSizeBytes = 1024L
    )

    @Test
    fun `超过条数上限淘汰最旧`() {
        val cache = UpdateCache(dir, maxEntries = 3, maxBytes = 1024 * 1024)
        listOf("1.0.0", "1.1.0", "1.2.0", "1.3.0").forEach { cache.put(release(it)) }

        assertEquals(3, cache.size())
        assertNull(cache.get("1.0.0"))
        assertEquals(listOf("1.1.0", "1.2.0", "1.3.0"), cache.entries().map { it.version })
    }

    @Test
    fun `超过字节上限淘汰最旧`() {
        val cache = UpdateCache(dir, maxEntries = 10, maxBytes = 1500)
        val bigNotes = "x".repeat(700)
        cache.put(release("1.0.0", bigNotes))
        cache.put(release("1.1.0", bigNotes))
        cache.put(release("1.2.0", bigNotes))

        assertEquals(1, cache.size())
        assertEquals("1.2.0", cache.entries().first().version)
    }

    @Test
    fun `落盘后可重新读出`() {
        UpdateCache(dir, maxEntries = 5, maxBytes = 1024 * 1024).apply {
            put(release("1.2.0"))
            put(release("1.3.0"))
            flush()
        }

        val reloaded = UpdateCache(dir)
        reloaded.load()
        assertEquals(2, reloaded.size())
        assertEquals("1.3.0", reloaded.get("1.3.0")?.version)
    }

    @Test
    fun `缓存文件损坏时丢弃而不是崩溃`() {
        val cache = UpdateCache(dir)
        cache.put(release("1.2.0"))
        cache.flush()
        File(dir, UpdateCache.FILE_NAME).writeText("{ 这不是 json")

        val reloaded = UpdateCache(dir)
        reloaded.load()
        assertEquals(0, reloaded.size())
        assertTrue(reloaded.entries().isEmpty())
    }
}
