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
    fun `冲突云端较新则下拉`() {
        val plan = MediaSyncPlanner.plan(
            local = mapOf("c.jpg" to 300L),
            remote = mapOf("c.jpg" to cached("c.jpg", 400L)),
            albumReleased = false,
            autoDownloadCloudOnly = false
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
}
