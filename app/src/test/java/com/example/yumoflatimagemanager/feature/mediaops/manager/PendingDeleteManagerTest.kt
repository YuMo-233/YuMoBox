package com.example.yumoflatimagemanager.feature.mediaops.manager

import android.net.Uri
import com.example.yumoflatimagemanager.data.ImageItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 照片"延迟真删"状态机（undo-delete 议题）。
 *
 * 三条关键路径，任一退化成"立刻删"或"永不删"都是用户数据事故：
 * 1. 窗口内撤销 → 不落盘，返回被恢复的图片
 * 2. 窗口到期 → 落盘一次
 * 3. 窗口内再次删除 → 上一批立即落盘（否则被覆盖后永远不删 = 泄漏）
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PendingDeleteManagerTest {

    private fun image(id: String) = ImageItem(
        id = id,
        uri = Uri.parse("content://media/external/images/media/$id"),
        albumId = "A",
    )

    @Test
    fun `窗口内撤销不落盘并返回被恢复的图片`() = runTest {
        val committed = mutableListOf<List<ImageItem>>()
        val mgr = PendingDeleteManager(scope = this, windowMillis = 5_000L)
        val batch = listOf(image("1"), image("2"))

        mgr.schedule(batch) { committed.add(it) }
        assertTrue(mgr.canUndo)
        assertEquals(2, mgr.pendingCount)

        // 关键：刚安排后（窗口未过）绝不能已落盘，否则撤销是假的（文件已被删）。
        // advanceUntilIdle 会执行所有"当前可运行"的任务（含 delay(0) 的退化实现），
        // 但不会推进虚拟时间越过 5s 窗口 → 正常实现此时仍未落盘。
        runCurrent()
        assertTrue("安排后、窗口未过时不应已落盘", committed.isEmpty())

        // 窗口内撤销
        val restored = mgr.undo()
        assertEquals(batch, restored)
        assertFalse(mgr.canUndo)
        assertEquals(0, mgr.pendingCount)

        // 时间推进过窗口，也不应落盘
        advanceTimeBy(10_000L)
        advanceUntilIdle()
        assertTrue("撤销后不应落盘", committed.isEmpty())
    }

    @Test
    fun `窗口到期落盘一次`() = runTest {
        val committed = mutableListOf<List<ImageItem>>()
        val mgr = PendingDeleteManager(scope = this, windowMillis = 5_000L)
        val batch = listOf(image("1"))

        mgr.schedule(batch) { committed.add(it) }
        advanceTimeBy(5_001L)
        advanceUntilIdle()

        assertEquals(1, committed.size)
        assertEquals(batch, committed.first())
        assertFalse(mgr.canUndo)
        assertEquals(0, mgr.pendingCount)
    }

    @Test
    fun `窗口内再次删除时上一批立即落盘不泄漏`() = runTest {
        val committed = mutableListOf<List<ImageItem>>()
        val mgr = PendingDeleteManager(scope = this, windowMillis = 5_000L)
        val first = listOf(image("1"))
        val second = listOf(image("2"), image("3"))

        mgr.schedule(first) { committed.add(it) }
        // 未到期就再删一批
        mgr.schedule(second) { committed.add(it) }

        // 第一批应立即落盘，第二批仍在窗口内
        assertEquals(1, committed.size)
        assertEquals(first, committed.first())
        assertEquals(2, mgr.pendingCount)
        assertTrue(mgr.canUndo)

        advanceTimeBy(5_001L)
        advanceUntilIdle()
        // 第二批到期落盘
        assertEquals(2, committed.size)
        assertEquals(second, committed.last())
    }

    @Test
    fun `无待删批次时撤销返回 null`() = runTest {
        val mgr = PendingDeleteManager(scope = this, windowMillis = 5_000L)
        assertNull(mgr.undo())
        assertFalse(mgr.canUndo)
    }

    @Test
    fun `落盘后不能再撤销`() = runTest {
        val committed = mutableListOf<List<ImageItem>>()
        val mgr = PendingDeleteManager(scope = this, windowMillis = 5_000L)
        mgr.schedule(listOf(image("1"))) { committed.add(it) }

        advanceTimeBy(5_001L)
        advanceUntilIdle()

        assertNull(mgr.undo())
        assertEquals(1, committed.size)
    }

    @Test
    fun `schedule携带opToken期间可读 落盘后清空`() = runTest {
        val mgr = PendingDeleteManager(scope = this, windowMillis = 5_000L)
        mgr.schedule(listOf(image("1")), opToken = "del-photos:abc") { }

        assertEquals("del-photos:abc", mgr.pendingOpToken)

        advanceTimeBy(5_001L)
        advanceUntilIdle()

        // 落盘后（clear()）token 应被清空，避免泄漏到下一次删除
        assertNull(mgr.pendingOpToken)
    }

    // ===== 缺陷③：可观察快照 + 提交原因（批次各弹一次撤回条的前提）=====

    @Test
    fun `连续两批删除产生两个不同token的快照`() = runTest {
        val mgr = PendingDeleteManager(scope = this, windowMillis = 5_000L)
        mgr.schedule(listOf(image("1")), opToken = "del-photos:a", message = "已删除1张图片") { }
        val first = mgr.snapshot.value
        assertEquals("del-photos:a", first?.opToken)
        assertEquals(1, first?.count)
        assertEquals("已删除1张图片", first?.message)

        // 窗口内再删一批：快照应换成第二批的 token（键变化 → UI effect 重启 → 撤回条重弹）
        mgr.schedule(listOf(image("2")), opToken = "del-photos:b", message = "已删除1张图片") { }
        val second = mgr.snapshot.value
        assertEquals("del-photos:b", second?.opToken)
        assertTrue("两批删除必须给出不同 token，否则 UI 无法区分、第二批撤回条被吞", first?.opToken != second?.opToken)
    }

    @Test
    fun `撤销后快照置空`() = runTest {
        val mgr = PendingDeleteManager(scope = this, windowMillis = 5_000L)
        mgr.schedule(listOf(image("1")), opToken = "del-photos:a") { }
        assertTrue(mgr.snapshot.value != null)

        mgr.undo()
        assertNull("撤销后不得残留快照，否则下次组合又弹一次", mgr.snapshot.value)
    }

    @Test
    fun `撤销后重删同一张图 仍产生新的批次序号`() = runTest {
        val mgr = PendingDeleteManager(scope = this, windowMillis = 5_000L)
        mgr.schedule(listOf(image("1")), opToken = "del-photos:same") { }
        val firstBatchId = mgr.snapshot.value!!.batchId
        mgr.undo()

        // 再删同一张：opToken 与上次完全相同（stable 哈希），只有 batchId 能区分
        mgr.schedule(listOf(image("1")), opToken = "del-photos:same") { }
        val second = mgr.snapshot.value!!
        assertEquals("del-photos:same", second.opToken)
        assertTrue(
            "撤销后重删同一张图，批次序号必须变化，否则 UI 的 effect 不重启、撤回条不弹",
            second.batchId != firstBatchId
        )
    }

    @Test
    fun `被下一批顶掉时快照换成新批 提交的是旧批`() = runTest {
        val committed = mutableListOf<List<ImageItem>>()
        val mgr = PendingDeleteManager(scope = this, windowMillis = 5_000L)
        mgr.schedule(listOf(image("1")), opToken = "del-photos:a") { committed.add(it) }
        mgr.schedule(listOf(image("2")), opToken = "del-photos:b") { committed.add(it) }

        // 旧批（a）立即落盘；快照此刻必须是新批（b）——UI 靠它弹新撤回条
        assertEquals(listOf(listOf(image("1"))), committed)
        assertEquals("del-photos:b", mgr.snapshot.value?.opToken)

        advanceTimeBy(5_001L)
        advanceUntilIdle()
        assertEquals(2, committed.size)
        // 新批落盘后快照清空，避免残留导致 UI 再弹一条已失效的撤回
        assertNull(mgr.snapshot.value)
    }

    @Test
    fun `同一批图片不同顺序得到同一opToken`() {
        val a = DeleteOperations.stableBatchToken(listOf(image("1"), image("2")))
        val b = DeleteOperations.stableBatchToken(listOf(image("2"), image("1")))
        assertEquals(a, b)
    }

    @Test
    fun `不同批次得到不同opToken`() {
        val a = DeleteOperations.stableBatchToken(listOf(image("1")))
        val b = DeleteOperations.stableBatchToken(listOf(image("2")))
        assertTrue(a != b)
    }
}
