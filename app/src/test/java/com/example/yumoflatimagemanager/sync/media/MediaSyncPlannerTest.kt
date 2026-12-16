package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.CachedCloudImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动双向 reconcile 的纯逻辑：上/下/冲突时间新者赢/意图层（RELEASED）。
 * 对应 ADR 0031 的"跨设备自动同步"与"释放空间不回拉"。
 */
class MediaSyncPlannerTest {

    private fun cached(name: String, capture: Long) =
        CachedCloudImage(remoteId = "id_$name", name = name, size = 10, eTag = "e", captureMillis = capture)

    @Test
    fun `仅本地有则上传`() {
        val plan = MediaSyncPlanner.plan(
            local = mapOf("a.jpg" to 100L),
            remote = emptyMap(),
            albumReleased = false,
            autoDownloadCloudOnly = false
        )
        assertEquals(1, plan.size)
        assertTrue(plan[0] is MediaSyncPlanner.Plan.Upload)
        assertEquals("a.jpg", (plan[0] as MediaSyncPlanner.Plan.Upload).name)
    }

    @Test
    fun `仅云端有且自动下载则下拉`() {
        val plan = MediaSyncPlanner.plan(
            local = emptyMap(),
            remote = mapOf("b.jpg" to cached("b.jpg", 200L)),
            albumReleased = false,
            autoDownloadCloudOnly = true
        )
        assertEquals(1, plan.size)
        assertTrue(plan[0] is MediaSyncPlanner.Plan.Download)
    }

    @Test
    fun `命中删除墓碑的仅云端图绝不回拉`() {
        // 真机缺陷"删了又回来"：用户删过、云端那份还没同步删掉时，reconcile 不得把它当"云端独有"下载。
        val plan = MediaSyncPlanner.plan(
            local = emptyMap(),
            remote = mapOf("b.jpg" to cached("b.jpg", 200L)),
            albumReleased = false,
            autoDownloadCloudOnly = true,
            tombstonedNames = setOf("b.jpg")
        )
        assertTrue("墓碑命中的图不得下载", plan.isEmpty())
    }

    @Test
    fun `仅云端有但未开启自动下载则不动`() {
        val plan = MediaSyncPlanner.plan(
            local = emptyMap(),
            remote = mapOf("b.jpg" to cached("b.jpg", 200L)),
            albumReleased = false,
            autoDownloadCloudOnly = false
        )
        assertTrue(plan.isEmpty())
    }

    @Test
    fun `释放过的相册云端独有图不回拉`() {
        val plan = MediaSyncPlanner.plan(
            local = emptyMap(),
            remote = mapOf("b.jpg" to cached("b.jpg", 200L)),
            albumReleased = true,
            autoDownloadCloudOnly = true // 即使开了自动下载，释放态也不回拉
        )
        assertTrue("释放后不应自动回拉", plan.isEmpty())
    }

    @Test
    fun `释放后本地新增图仍上传`() {
        val plan = MediaSyncPlanner.plan(
            local = mapOf("new.jpg" to 300L),
            remote = emptyMap(),
            albumReleased = true,
            autoDownloadCloudOnly = false
        )
        assertEquals(1, plan.size)
        assertTrue(plan[0] is MediaSyncPlanner.Plan.Upload)
    }

    @Test
    fun `冲突本地较新则上传`() {
        val plan = MediaSyncPlanner.plan(
            local = mapOf("c.jpg" to 500L),
            remote = mapOf("c.jpg" to cached("c.jpg", 400L)),
            albumReleased = false,
            autoDownloadCloudOnly = false
        )
        assertEquals(1, plan.size)
        assertTrue(plan[0] is MediaSyncPlanner.Plan.Upload)
    }

    @Test
    fun `冲突云端较新也绝不下拉覆盖本地（本地优先）`() {
        // 真机 bug：云端时间常是错误的上传时间，按"时间新者赢"会覆盖本地好图 → 改成本地优先。
        val plan = MediaSyncPlanner.plan(
            local = mapOf("c.jpg" to 300L),
            remote = mapOf("c.jpg" to cached("c.jpg", 400L)),
            albumReleased = false,
            autoDownloadCloudOnly = false
        )
        assertTrue("两边都有时绝不下拉覆盖本地", plan.none { it is MediaSyncPlanner.Plan.Download })
        assertTrue(plan.isEmpty())
    }

    @Test
    fun `磁盘有但MediaStore未收录则既不下拉也不上传`() {
        // 刚下载/私密/改名相册里的图，MediaStore 快照看不到；靠磁盘真值抑制误下载。
        val plan = MediaSyncPlanner.plan(
            local = emptyMap(),
            remote = mapOf("x.jpg" to cached("x.jpg", 900L)),
            albumReleased = false,
            autoDownloadCloudOnly = true, // 即使开了自动下载
            localOnDiskNames = setOf("x.jpg")
        )
        assertTrue("磁盘已有 → 不下载", plan.none { it is MediaSyncPlanner.Plan.Download })
        assertTrue("也不上传（避免重复）", plan.none { it is MediaSyncPlanner.Plan.Upload })
    }

    @Test
    fun `仅云端有且磁盘也没有才下载`() {
        val plan = MediaSyncPlanner.plan(
            local = emptyMap(),
            remote = mapOf("y.jpg" to cached("y.jpg", 900L)),
            albumReleased = false,
            autoDownloadCloudOnly = true,
            localOnDiskNames = emptySet()
        )
        assertEquals(1, plan.size)
        assertTrue(plan[0] is MediaSyncPlanner.Plan.Download)
    }

    @Test
    fun `时间相等视为已同步不动`() {
        val plan = MediaSyncPlanner.plan(
            local = mapOf("c.jpg" to 400L),
            remote = mapOf("c.jpg" to cached("c.jpg", 400L)),
            albumReleased = false,
            autoDownloadCloudOnly = false
        )
        assertTrue(plan.isEmpty())
    }

    @Test
    fun `多文件混合`() {
        val plan = MediaSyncPlanner.plan(
            local = mapOf("only_local.jpg" to 1L, "conflict.jpg" to 900L),
            remote = mapOf(
                "conflict.jpg" to cached("conflict.jpg", 100L),
                "cloud_new.jpg" to cached("cloud_new.jpg", 50L)
            ),
            albumReleased = false,
            autoDownloadCloudOnly = true
        )
        // only_local → 上传；conflict 本地新 → 上传；cloud_new → 下拉
        assertEquals(3, plan.size)
        assertEquals(2, plan.count { it is MediaSyncPlanner.Plan.Upload })
        assertEquals(1, plan.count { it is MediaSyncPlanner.Plan.Download })
    }

    // ==================== 云端为准：外部删除本地跟随（审查 P0-5） ====================

    @Test
    fun `本地有且曾上云但云端没有则删本地`() {
        val plan = MediaSyncPlanner.plan(
            local = mapOf("gone.jpg" to 100L),
            remote = emptyMap(),
            albumReleased = false,
            autoDownloadCloudOnly = false,
            localRemoteIds = mapOf("gone.jpg" to "rid_gone"),
            remoteAuthoritative = true
        )
        assertEquals(1, plan.size)
        assertTrue(plan[0] is MediaSyncPlanner.Plan.DeleteLocal)
        assertEquals("rid_gone", (plan[0] as MediaSyncPlanner.Plan.DeleteLocal).remoteId)
    }

    @Test
    fun `本地有且曾上云但清单不权威则不动`() {
        // 权威性不足（如 delta 回退失败）→ 不能删本地，也不该盲目重传（保留待下轮）
        val plan = MediaSyncPlanner.plan(
            local = mapOf("gone.jpg" to 100L),
            remote = emptyMap(),
            albumReleased = false,
            autoDownloadCloudOnly = false,
            localRemoteIds = mapOf("gone.jpg" to "rid_gone"),
            remoteAuthoritative = false
        )
        assertTrue("清单不权威时不应删本地", plan.none { it is MediaSyncPlanner.Plan.DeleteLocal })
        assertTrue("也不应重传（会被当新增）", plan.none { it is MediaSyncPlanner.Plan.Upload })
    }

    @Test
    fun `本地新增图（无 remoteId）仍上传`() {
        val plan = MediaSyncPlanner.plan(
            local = mapOf("brand_new.jpg" to 100L),
            remote = emptyMap(),
            albumReleased = false,
            autoDownloadCloudOnly = false,
            localRemoteIds = emptyMap(),
            remoteAuthoritative = true
        )
        assertEquals(1, plan.size)
        assertTrue(plan[0] is MediaSyncPlanner.Plan.Upload)
    }
}
