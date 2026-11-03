package com.example.yumoflatimagemanager.sync

import com.example.yumoflatimagemanager.data.UploadedFileRecord
import com.example.yumoflatimagemanager.graph.DriveItemDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置云端镜像上传器的纯逻辑（ADR 0027）：跳过判定、列回比对、多目标合并、
 * 相对路径 key、4MB 预检、目标过滤。
 * 网络编排不在单测范围（依赖设备与真实账户）。
 */
class CloudUploaderTest {

    // ==================== shouldSkip（断点续传的核心） ====================

    @Test
    fun `无记录时不跳过`() {
        assertFalse(CloudUploader.shouldSkip(null, size = 100, lastModified = 1000))
    }

    @Test
    fun `大小与修改时间都一致才跳过`() {
        val rec = UploadedFileRecord(size = 100, lastModified = 1000)
        assertTrue(CloudUploader.shouldSkip(rec, size = 100, lastModified = 1000))
    }

    @Test
    fun `大小变了不跳过`() {
        val rec = UploadedFileRecord(size = 100, lastModified = 1000)
        assertFalse(CloudUploader.shouldSkip(rec, size = 101, lastModified = 1000))
    }

    @Test
    fun `修改时间变了不跳过`() {
        val rec = UploadedFileRecord(size = 100, lastModified = 1000)
        assertFalse(CloudUploader.shouldSkip(rec, size = 100, lastModified = 1001))
    }

    // ==================== diffRemote（列回自检） ====================

    private fun item(name: String?, size: Long?) = DriveItemDto(name = name, size = size)

    @Test
    fun `完全一致时三类问题都为空`() {
        val local = mapOf("tag_1.json" to 100L, "tag_2.json" to 200L)
        val remote = listOf(item("tag_1.json", 100), item("tag_2.json", 200))
        val r = CloudUploader.diffRemote(local, remote)
        assertEquals(2, r.localCount)
        assertEquals(2, r.remoteCount)
        assertTrue(r.missingOnRemote.isEmpty())
        assertTrue(r.extraOnRemote.isEmpty())
        assertTrue(r.sizeMismatch.isEmpty())
    }

    @Test
    fun `本地有云端无算缺失`() {
        val local = mapOf("tag_1.json" to 100L, "tag_2.json" to 200L)
        val remote = listOf(item("tag_1.json", 100))
        val r = CloudUploader.diffRemote(local, remote)
        assertEquals(listOf("tag_2.json"), r.missingOnRemote)
    }

    @Test
    fun `云端有本地无算多余`() {
        val local = mapOf("tag_1.json" to 100L)
        val remote = listOf(item("tag_1.json", 100), item("tag_9.json", 900))
        val r = CloudUploader.diffRemote(local, remote)
        assertEquals(listOf("tag_9.json"), r.extraOnRemote)
    }

    @Test
    fun `同名大小不同算不符`() {
        val local = mapOf("tag_1.json" to 100L)
        val remote = listOf(item("tag_1.json", 999))
        val r = CloudUploader.diffRemote(local, remote)
        assertEquals(listOf("tag_1.json"), r.sizeMismatch)
    }

    @Test
    fun `忽略 name 或 size 为空的云端条目`() {
        val local = mapOf("tag_1.json" to 100L)
        val remote = listOf(item("tag_1.json", 100), item(null, 5), item("weird", null))
        val r = CloudUploader.diffRemote(local, remote)
        // name=null 忽略；size=null 归一为 0，与本地 100 不符 → 计入 mismatch 但不进 remoteCount 冲突
        assertEquals(2, r.remoteCount)
        assertTrue(r.extraOnRemote.contains("weird"))
    }

    @Test
    fun `空本地空云端`() {
        val r = CloudUploader.diffRemote(emptyMap(), emptyList())
        assertEquals(0, r.localCount)
        assertEquals(0, r.remoteCount)
        assertTrue(r.missingOnRemote.isEmpty() && r.extraOnRemote.isEmpty() && r.sizeMismatch.isEmpty())
    }

    // ==================== recordKey / isOversize（ADR 0027 新增） ====================

    @Test
    fun `recordKey 生成相对路径`() {
        assertEquals("tags/tag_1.json", UploadTargets.recordKey("tags", "tag_1.json"))
        assertEquals("config/album.json", UploadTargets.recordKey("config", "album.json"))
    }

    @Test
    fun `isOversize 边界`() {
        assertFalse(UploadTargets.isOversize(0))
        assertFalse(UploadTargets.isOversize(UploadTargets.MAX_SIMPLE_UPLOAD_BYTES))
        assertTrue(UploadTargets.isOversize(UploadTargets.MAX_SIMPLE_UPLOAD_BYTES + 1))
    }

    // ==================== mergeSelfCheck（多目标合并） ====================

    @Test
    fun `合并多目标结果时名字加目录前缀且计数求和`() {
        val a = CloudUploader.SelfCheckResult(2, 2, listOf("x.json"), emptyList(), emptyList())
        val b = CloudUploader.SelfCheckResult(3, 1, emptyList(), listOf("y.json"), emptyList())
        val merged = CloudUploader.mergeSelfCheck(listOf("tags" to a, "config" to b))
        assertEquals(5, merged.localCount)
        assertEquals(3, merged.remoteCount)
        assertEquals(listOf("tags/x.json"), merged.missingOnRemote)
        assertEquals(listOf("config/y.json"), merged.extraOnRemote)
    }

    @Test
    fun `合并空列表得全零`() {
        val merged = CloudUploader.mergeSelfCheck(emptyList())
        assertEquals(0, merged.localCount)
        assertEquals(0, merged.remoteCount)
        assertTrue(merged.missingOnRemote.isEmpty())
    }

    // ==================== 目标过滤 ====================

    private fun target(dirName: String) = UploadTargets.all.first { it.dirName == dirName }

    private fun file(name: String) = java.io.File(name) // 只测 filter 谓词，不碰磁盘

    @Test
    fun `tags 目标只收 tag_ x json`() {
        val f = target("tags").filter
        assertTrue(f(file("tag_1.json")))
        assertFalse(f(file("group_1.json")))
        assertFalse(f(file("tag_1_recycle.json")))
    }

    @Test
    fun `tag_groups 目标只收 group_ x json`() {
        val f = target("tag_groups").filter
        assertTrue(f(file("group_1.json")))
        assertFalse(f(file("tag_1.json")))
    }

    @Test
    fun `tags_recycle 目标只收 recycle 后缀`() {
        val f = target("tags_recycle").filter
        assertTrue(f(file("tag_1_recycle.json")))
        assertFalse(f(file("tag_1.json")))
    }

    @Test
    fun `watermarks 目标只收 yumowm`() {
        val f = target("watermarks").filter
        assertTrue(f(file("郁墨水印.yumowm")))
        assertFalse(f(file("preset.json")))
    }

    @Test
    fun `config 白名单只放行四个真实设置`() {
        val f = target("config").filter
        assertTrue(f(file("album.json")))
        assertTrue(f(file("tag.json")))
        assertTrue(f(file("theme.json")))
        assertTrue(f(file("security.json")))
        // 不该传的：进度文件、迁移标记、历史残留、死配置
        assertFalse(f(file("tag_cloud_sync.json")))
        assertFalse(f(file("migration.json")))
        assertFalse(f(file("collection.json")))
        assertFalse(f(file("watermark.json")))
        assertFalse(f(file("unknown_new_file.json")))
    }

    // ==================== lookupRecord（向后兼容，断点续传核心） ====================

    private fun configWith(vararg entries: Pair<String, UploadedFileRecord>) =
        com.example.yumoflatimagemanager.data.CloudSyncConfig(
            uploadedFiles = entries.toMap().toMutableMap()
        )

    @Test
    fun `tags 命中新 key 优先`() {
        val rec = UploadedFileRecord(size = 5, lastModified = 9)
        val cfg = configWith("tags/tag_1.json" to UploadedFileRecord(size = 1, lastModified = 1))
        val got = CloudUploader.lookupRecord(cfg, target("tags"), file("tag_1.json"))
        assertEquals(1L, got?.size)
        // 新 key 存在时不会回退到旧 key
        val cfg2 = configWith("tag_1.json" to rec, "tags/tag_1.json" to UploadedFileRecord(size = 1, lastModified = 1))
        assertEquals(1L, CloudUploader.lookupRecord(cfg2, target("tags"), file("tag_1.json"))?.size)
    }

    @Test
    fun `tags 新 key 未命中时回退旧纯文件名 key`() {
        val rec = UploadedFileRecord(size = 7, lastModified = 8)
        val cfg = configWith("tag_1.json" to rec)
        assertEquals(rec, CloudUploader.lookupRecord(cfg, target("tags"), file("tag_1.json")))
    }

    @Test
    fun `非 tags 目标不回退旧 key`() {
        val cfg = configWith("group_1.json" to UploadedFileRecord(size = 1, lastModified = 1))
        assertNull(CloudUploader.lookupRecord(cfg, target("tag_groups"), file("group_1.json")))
    }

    @Test
    fun `非 tags 目标命中新 key`() {
        val rec = UploadedFileRecord(size = 3, lastModified = 4)
        val cfg = configWith("config/album.json" to rec)
        assertEquals(rec, CloudUploader.lookupRecord(cfg, target("config"), file("album.json")))
    }

    @Test
    fun `无记录返回 null`() {
        assertNull(CloudUploader.lookupRecord(configWith(), target("tags"), file("tag_1.json")))
    }

    // ==================== migrateLegacyRecord（跳过时自愈到新 key） ====================

    @Test
    fun `跳过命中旧 key 时迁移到新 key 并删旧`() {
        val rec = UploadedFileRecord(size = 7, lastModified = 8)
        val cfg = configWith("tag_1.json" to rec)
        CloudUploader.migrateLegacyRecord(cfg, target("tags"), file("tag_1.json"))
        assertTrue(cfg.uploadedFiles.containsKey("tags/tag_1.json"))
        assertFalse(cfg.uploadedFiles.containsKey("tag_1.json"))
        assertEquals(rec, cfg.uploadedFiles["tags/tag_1.json"])
    }

    @Test
    fun `新 key 已存在时不迁移不误删`() {
        val newRec = UploadedFileRecord(size = 1, lastModified = 1)
        val cfg = configWith("tags/tag_1.json" to newRec, "tag_1.json" to UploadedFileRecord(size = 9, lastModified = 9))
        CloudUploader.migrateLegacyRecord(cfg, target("tags"), file("tag_1.json"))
        // 新 key 保持原值，旧 key 不被这次迁移删除（交回退逻辑继续用）
        assertEquals(newRec, cfg.uploadedFiles["tags/tag_1.json"])
    }

    @Test
    fun `非 tags 目标不迁移`() {
        val cfg = configWith("group_1.json" to UploadedFileRecord(size = 1, lastModified = 1))
        CloudUploader.migrateLegacyRecord(cfg, target("tag_groups"), file("group_1.json"))
        assertTrue(cfg.uploadedFiles.containsKey("group_1.json"))
    }

    @Test
    fun `无旧 key 时迁移是空操作`() {
        val cfg = configWith("tags/tag_1.json" to UploadedFileRecord(size = 1, lastModified = 1))
        CloudUploader.migrateLegacyRecord(cfg, target("tags"), file("tag_1.json"))
        assertEquals(1, cfg.uploadedFiles.size)
    }
}
