package com.example.yumoflatimagemanager.data.cloud.hashmap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Item 404 阶段 2b：CloudHashMapStore 本地缓存落盘/重载/原子写与路径安全。 */
@RunWith(RobolectricTestRunner::class)
class CloudHashMapStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun entry(hash: String, updatedAt: Long, sizeBytes: Long = 10L) = CloudHashMapEntry(
        hash = hash,
        hashKind = CLOUD_HASH_KIND_PIXEL_SHA256_V1,
        sizeBytes = sizeBytes,
        updatedAt = updatedAt
    )

    @Test
    fun `空目录返回空表`() {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        assertEquals(CloudHashMap(), store.snapshot())
        assertTrue(store.snapshot().entries.isEmpty())
        assertTrue(store.snapshot().tombstones.isEmpty())
    }

    @Test
    fun `recordUpload 落盘且新 store 重载得到同一条目`() {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc-1", cacheDir, clock = { 1000L })
        val result = store.recordUpload("remote-1", "hash-a", 42L)
        val saved = result.entries.getValue("remote-1")
        assertEquals("hash-a", saved.hash)
        assertEquals(CLOUD_HASH_KIND_PIXEL_SHA256_V1, saved.hashKind)
        assertEquals(42L, saved.sizeBytes)
        assertEquals(1000L, saved.updatedAt)
        val reloaded = CloudHashMapStore("acc-1", cacheDir)
        assertEquals(result, reloaded.snapshot())
        val file = File(cacheDir, "acc-1.json")
        assertTrue(file.exists())
        assertEquals(result, parseCloudHashMap(file.readText(Charsets.UTF_8)))
    }

    @Test
    fun `markDeleted 落盘重载有墓碑`() {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir, clock = { 2000L })
        store.recordUpload("r1", "h1", 10L, updatedAt = 500L)
        val deleted = store.markDeleted("r1")
        assertFalse(deleted.entries.containsKey("r1"))
        assertEquals(2000L, deleted.tombstones.getValue("r1").deletedAt)
        val reloaded = CloudHashMapStore("acc", cacheDir)
        assertEquals(deleted, reloaded.snapshot())
        assertEquals(2000L, reloaded.snapshot().tombstones.getValue("r1").deletedAt)
    }

    @Test
    fun `mergeRemote LWW 合并并落盘`() {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        store.recordUpload("keep", "local-hash", 10L, updatedAt = 100L)
        store.recordUpload("conflict", "old-hash", 10L, updatedAt = 100L)
        val remote = CloudHashMap(
            entries = mapOf(
                "conflict" to entry("remote-new-hash", 200L, 20L),
                "remote-only" to entry("remote-only-hash", 150L, 30L)
            ),
            tombstones = mapOf("keep" to CloudHashMapTombstone(deletedAt = 50L))
        )
        val merged = store.mergeRemote(remote)
        assertEquals("remote-new-hash", merged.entries.getValue("conflict").hash)
        assertEquals(200L, merged.entries.getValue("conflict").updatedAt)
        assertEquals("remote-only-hash", merged.entries.getValue("remote-only").hash)
        assertEquals("local-hash", merged.entries.getValue("keep").hash)
        val reloaded = CloudHashMapStore("acc", cacheDir)
        assertEquals(merged, reloaded.snapshot())
        assertEquals(merged, store.mergeRemote(merged))
    }

    @Test
    fun `reconcile 缺失转墓碑并落盘`() {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        store.recordUpload("known", "h-known", 1L, updatedAt = 100L)
        store.recordUpload("gone", "h-gone", 2L, updatedAt = 100L)
        val next = store.reconcile(setOf("known", "unknown-remote"), now = 500L)
        assertTrue(next.entries.containsKey("known"))
        assertFalse(next.entries.containsKey("gone"))
        assertFalse(next.entries.containsKey("unknown-remote"))
        assertEquals(500L, next.tombstones.getValue("gone").deletedAt)
        val reloaded = CloudHashMapStore("acc", cacheDir)
        assertEquals(next, reloaded.snapshot())
    }

    @Test
    fun `compact 删过期墓碑并落盘`() {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        store.recordUpload("live", "h-live", 5L, updatedAt = 100L)
        store.markDeleted("old", deletedAt = 1000L)
        store.markDeleted("fresh", deletedAt = 5001L)
        val next = store.compact(now = 6000L, retentionMillis = 1000L)
        assertFalse(next.tombstones.containsKey("old"))
        assertTrue(next.tombstones.containsKey("fresh"))
        assertTrue(next.entries.containsKey("live"))
        val reloaded = CloudHashMapStore("acc", cacheDir)
        assertEquals(next, reloaded.snapshot())
    }

    @Test
    fun `坏 JSON 文件返回空表不抛且后续写入产出合法 JSON`() {
        val cacheDir = tempFolder.newFolder()
        val file = File(cacheDir, "acc.json")
        file.writeText("{ not json !!!", Charsets.UTF_8)
        val store = CloudHashMapStore("acc", cacheDir)
        assertEquals(CloudHashMap(), store.snapshot())
        val result = store.recordUpload("r1", "h1", 7L, updatedAt = 123L)
        val reloaded = CloudHashMapStore("acc", cacheDir)
        assertEquals(result, reloaded.snapshot())
        assertEquals(result, parseCloudHashMap(file.readText(Charsets.UTF_8)))
    }

    @Test
    fun `deleteLocal 删文件并重置内存表`() {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc-del", cacheDir)
        store.recordUpload("r1", "h1", 1L, updatedAt = 1L)
        val file = File(cacheDir, "acc-del.json")
        assertTrue(file.exists())

        assertTrue(store.deleteLocal())
        assertFalse(file.exists())
        assertTrue(store.snapshot().entries.isEmpty())
    }

    @Test
    fun `deleteLocal 文件不存在返回 true`() {
        val store = CloudHashMapStore("acc-none", tempFolder.newFolder())
        assertTrue(store.deleteLocal())
        assertTrue(store.snapshot().entries.isEmpty())
    }

    @Test
    fun `accountId 含斜杠与点点时不越出 cacheDir`() {
        val root = tempFolder.root
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val traversal = CloudHashMapStore("../escape", cacheDir)
        traversal.recordUpload("r1", "h1", 3L, updatedAt = 10L)
        assertTrue(File(cacheDir, ".._escape.json").exists())
        assertFalse(File(root, "escape.json").exists())
        assertEquals(setOf(".._escape.json"), cacheDir.listFiles()!!.map { it.name }.toSet())
        val slash = CloudHashMapStore("team/user", cacheDir)
        slash.recordUpload("r2", "h2", 4L, updatedAt = 11L)
        assertTrue(File(cacheDir, "team_user.json").exists())
        assertFalse(File(cacheDir, "team").exists())
        assertTrue(cacheDir.listFiles()!!.all { it.isFile })
        assertEquals(setOf(".._escape.json", "team_user.json"), cacheDir.listFiles()!!.map { it.name }.toSet())
    }
}
