package com.example.yumoflatimagemanager.data.cloud.hashmap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Item 404 阶段 1：云端哈希映射表纯逻辑（编解码/合并/对账/compact）。 */
@RunWith(RobolectricTestRunner::class)
class CloudHashMapTest {

    private fun entry(hash: String, updatedAt: Long, sizeBytes: Long = 100L) =
        CloudHashMapEntry(hash = hash, hashKind = CLOUD_HASH_KIND_PIXEL_SHA256_V1, sizeBytes = sizeBytes, updatedAt = updatedAt)

    @Test
    fun `编解码往返相等`() {
        val map = CloudHashMap(
            entries = mapOf(
                "id-b" to entry("bbbb", 2000L, 222L),
                "id-a" to entry("aaaa", 1000L, 111L)
            ),
            tombstones = mapOf("id-c" to CloudHashMapTombstone(deletedAt = 3000L))
        )
        val json = map.toJson()
        assertEquals(map, parseCloudHashMap(json))
        assertTrue(json.contains("\"hashKind\":\"pixel-sha256-v1\""))
        assertTrue(json.contains("\"version\":1"))
    }

    @Test
    fun `编码 key 排序确定性`() {
        val a = CloudHashMap(
            entries = mapOf("k3" to entry("h3", 1L), "k1" to entry("h1", 1L), "k2" to entry("h2", 1L)),
            tombstones = mapOf("t2" to CloudHashMapTombstone(2L), "t1" to CloudHashMapTombstone(1L))
        )
        val json = a.toJson()
        val firstEntry = json.indexOf("\"k1\"")
        val secondEntry = json.indexOf("\"k2\"")
        val thirdEntry = json.indexOf("\"k3\"")
        assertTrue(firstEntry in 0 until secondEntry)
        assertTrue(secondEntry in 0 until thirdEntry)
        assertTrue(json.indexOf("\"t1\"") < json.indexOf("\"t2\""))
        // 同内容不同插入顺序 → 编码逐字一致
        val b = CloudHashMap(
            entries = mapOf("k1" to entry("h1", 1L), "k2" to entry("h2", 1L), "k3" to entry("h3", 1L)),
            tombstones = mapOf("t1" to CloudHashMapTombstone(1L), "t2" to CloudHashMapTombstone(2L))
        )
        assertEquals(json, b.toJson())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `version 不符抛 IllegalArgumentException`() {
        parseCloudHashMap("{\"version\":2,\"entries\":{},\"tombstones\":{}}")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `坏 JSON 抛 IllegalArgumentException`() {
        parseCloudHashMap("not a json")
    }

    @Test
    fun `recordEntry 覆盖并清墓碑`() {
        val start = CloudHashMap(
            entries = mapOf("keep" to entry("kkkk", 100L)),
            tombstones = mapOf("id-1" to CloudHashMapTombstone(deletedAt = 500L))
        )
        val written = start.recordEntry("id-1", entry("ffff", 600L))
        assertEquals(entry("ffff", 600L), written.entries["id-1"])
        assertFalse(written.tombstones.containsKey("id-1"))
        assertEquals(entry("kkkk", 100L), written.entries["keep"])
        // 后写覆盖同 id
        val overwritten = written.recordEntry("id-1", entry("gggg", 700L))
        assertEquals(entry("gggg", 700L), overwritten.entries["id-1"])
        // 入参不变
        assertTrue(start.tombstones.containsKey("id-1"))
    }

    @Test
    fun `markDeleted 删 entry 写墓碑`() {
        val start = CloudHashMap(entries = mapOf("id-1" to entry("ffff", 600L), "keep" to entry("kkkk", 100L)))
        val deleted = start.markDeleted("id-1", 900L)
        assertFalse(deleted.entries.containsKey("id-1"))
        assertEquals(CloudHashMapTombstone(deletedAt = 900L), deleted.tombstones["id-1"])
        assertEquals(entry("kkkk", 100L), deleted.entries["keep"])
        assertTrue(start.entries.containsKey("id-1"))
        assertTrue(start.tombstones.isEmpty())
    }

    @Test
    fun `merge 新 entry 胜旧 entry`() {
        val old = CloudHashMap(entries = mapOf("id" to entry("aaaa", 100L)))
        val new = CloudHashMap(entries = mapOf("id" to entry("bbbb", 200L)))
        assertEquals(new, mergeCloudHashMaps(old, new))
        assertEquals(new, mergeCloudHashMaps(new, old))
    }

    @Test
    fun `merge 新墓碑胜旧 entry`() {
        val withEntry = CloudHashMap(entries = mapOf("id" to entry("aaaa", 100L)))
        val withTomb = CloudHashMap(tombstones = mapOf("id" to CloudHashMapTombstone(deletedAt = 200L)))
        assertEquals(withTomb, mergeCloudHashMaps(withEntry, withTomb))
        assertEquals(withTomb, mergeCloudHashMaps(withTomb, withEntry))
    }

    @Test
    fun `merge 新 entry 胜旧墓碑`() {
        val withTomb = CloudHashMap(tombstones = mapOf("id" to CloudHashMapTombstone(deletedAt = 100L)))
        val withEntry = CloudHashMap(entries = mapOf("id" to entry("aaaa", 200L)))
        assertEquals(withEntry, mergeCloudHashMaps(withTomb, withEntry))
        assertEquals(withEntry, mergeCloudHashMaps(withEntry, withTomb))
    }

    @Test
    fun `merge 同时间 entry 胜墓碑且可交换`() {
        val withEntry = CloudHashMap(entries = mapOf("id" to entry("aaaa", 100L)))
        val withTomb = CloudHashMap(tombstones = mapOf("id" to CloudHashMapTombstone(deletedAt = 100L)))
        assertEquals(withEntry, mergeCloudHashMaps(withEntry, withTomb))
        assertEquals(withEntry, mergeCloudHashMaps(withTomb, withEntry))
        assertEquals(mergeCloudHashMaps(withEntry, withTomb), mergeCloudHashMaps(withTomb, withEntry))
    }

    @Test
    fun `merge 同时间 entry 对 entry 取 hash 字典序大者`() {
        val smaller = CloudHashMap(entries = mapOf("id" to entry("aaaa", 100L)))
        val larger = CloudHashMap(entries = mapOf("id" to entry("zzzz", 100L)))
        assertTrue(mergeCloudHashMaps(smaller, larger).entries.getValue("id").hash == "zzzz")
        assertTrue(mergeCloudHashMaps(larger, smaller).entries.getValue("id").hash == "zzzz")
        assertEquals(mergeCloudHashMaps(smaller, larger), mergeCloudHashMaps(larger, smaller))
    }

    @Test
    fun `merge 同时间墓碑对墓碑结果相同`() {
        val a = CloudHashMap(tombstones = mapOf("id" to CloudHashMapTombstone(deletedAt = 100L)), entries = mapOf("keep" to entry("h", 50L)))
        val b = CloudHashMap(tombstones = mapOf("id" to CloudHashMapTombstone(deletedAt = 100L)), entries = mapOf("other" to entry("o", 60L)))
        val merged = mergeCloudHashMaps(a, b)
        assertEquals(merged, mergeCloudHashMaps(b, a))
        assertEquals(CloudHashMapTombstone(100L), merged.tombstones["id"])
        assertTrue(merged.entries.containsKey("keep"))
        assertTrue(merged.entries.containsKey("other"))
    }

    @Test
    fun `merge 并集带双方独有条目`() {
        val a = CloudHashMap(entries = mapOf("only-a" to entry("aa", 10L)))
        val b = CloudHashMap(tombstones = mapOf("only-b" to CloudHashMapTombstone(20L)))
        val merged = mergeCloudHashMaps(a, b)
        assertTrue(merged.entries.containsKey("only-a"))
        assertEquals(CloudHashMapTombstone(20L), merged.tombstones["only-b"])
        assertEquals(merged, mergeCloudHashMaps(b, a))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `merge 两版本不等抛 IllegalArgumentException`() {
        val a = CloudHashMap(version = 1)
        val b = CloudHashMap(version = 2)
        mergeCloudHashMaps(a, b)
    }

    @Test
    fun `reconcile 只删缺失条目且不补未知 id`() {
        val start = CloudHashMap(
            entries = mapOf("present" to entry("pp", 10L), "gone" to entry("gg", 20L)),
            tombstones = mapOf("old-tomb" to CloudHashMapTombstone(deletedAt = 5L))
        )
        val reconciled = start.reconcileWithListing(setOf("present", "unknown-cloud-id"), now = 1000L)
        assertEquals(setOf("present"), reconciled.entries.keys)
        assertEquals(entry("pp", 10L), reconciled.entries["present"])
        assertEquals(CloudHashMapTombstone(deletedAt = 1000L), reconciled.tombstones["gone"])
        assertEquals(CloudHashMapTombstone(deletedAt = 5L), reconciled.tombstones["old-tomb"])
        assertFalse(reconciled.entries.containsKey("unknown-cloud-id"))
        assertFalse(reconciled.tombstones.containsKey("unknown-cloud-id"))
        // 入参不变
        assertTrue(start.entries.containsKey("gone"))
        assertNull(start.tombstones["gone"])
    }

    @Test
    fun `reconcile 全部存在时不变`() {
        val start = CloudHashMap(entries = mapOf("id" to entry("hh", 10L)))
        val reconciled = start.reconcileWithListing(setOf("id"), now = 1000L)
        assertEquals(start, reconciled)
    }

    @Test
    fun `compact 边界 刚到期删未到期留且 entries 不动`() {
        val day = 24L * 60 * 60 * 1000
        val now = 100L * day
        val start = CloudHashMap(
            entries = mapOf("keep-entry" to entry("ee", 1L)),
            tombstones = mapOf(
                "exact" to CloudHashMapTombstone(deletedAt = now - 30 * day),
                "young" to CloudHashMapTombstone(deletedAt = now - 30 * day + 1)
            )
        )
        val compacted = start.compact(now)
        assertFalse(compacted.tombstones.containsKey("exact"))
        assertTrue(compacted.tombstones.containsKey("young"))
        assertEquals(start.entries, compacted.entries)
    }

    @Test
    fun `compact 自定义保留期边界`() {
        val start = CloudHashMap(tombstones = mapOf("old" to CloudHashMapTombstone(deletedAt = 100L), "new" to CloudHashMapTombstone(deletedAt = 101L)))
        val compacted = start.compact(now = 200L, retentionMillis = 100L)
        assertFalse(compacted.tombstones.containsKey("old"))
        assertTrue(compacted.tombstones.containsKey("new"))
    }
}
