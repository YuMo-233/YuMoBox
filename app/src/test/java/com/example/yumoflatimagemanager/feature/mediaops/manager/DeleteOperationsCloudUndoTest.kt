package com.example.yumoflatimagemanager.feature.mediaops.manager

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.MediaOperationStateManager
import com.example.yumoflatimagemanager.ui.SelectionManagerImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 纯云图删除纳入延迟真删（可撤回）。
 *
 * 回归目标：此前纯云图删除是**立即**发 Graph DELETE，用户点错了无法挽回；本地图却有撤回。
 * 现在两者共用同一个撤销窗口：窗口内点撤回 → 云端文件原封不动（一次 Graph DELETE 都不发）；
 * 窗口到期才真正提交。锁住这条路径，防止退化成"立即删"。
 *
 * 注意：被测代码内部用 `scope.launch(Dispatchers.Main)`（清理 Coil 缓存）。
 * Robolectric 下主线程即测试线程，若不放行 Main 会自锁（Sandbox.runOnMainThread 死等）。
 * 故用 setMain 把 Main 换成与 runTest 同一个 StandardTestDispatcher，一起走虚拟时间。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DeleteOperationsCloudUndoTest {

    private val dispatcher = StandardTestDispatcher()
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        // 提交协程可能在用例结束后的收尾排空阶段才把「已删除」提示推上全局总线，
        // 清一下避免污染其他测试类（dismiss 默认 PROGRAMMATIC，不登记抑制）。
        com.example.yumoflatimagemanager.ui.components.AppMessageBus.dismiss()
        Dispatchers.resetMain()
    }

    private fun cloud(id: String, remoteId: String) = ImageItem(
        id = "cloud_$remoteId",
        uri = CloudUri.of(remoteId),
        albumId = "旅行",
        name = "$id.jpg",
        remoteId = remoteId,
        cloudState = CloudState.CLOUD_ONLY,
    )

    private fun newOps(
        selection: SelectionManagerImpl,
        scope: CoroutineScope,
        onCloudDelete: (List<ImageItem>) -> Unit,
        onAddPendingIds: (Set<String>) -> Unit = {},
        onRemovePendingIds: (Set<String>) -> Unit = {},
        onArchive: suspend (List<ImageItem>) -> Unit = {},
        onFileDelete: suspend (List<ImageItem>) -> DeletionResult = { DeletionResult(success = true) },
    ) = DeleteOperations(
        context = context,
        scope = scope,
        selectionManager = selection,
        mediaOpState = MediaOperationStateManager(),
        imagesProvider = { selection.selectedImages },
        onImagesChanged = {},
        onArchiveDeletedImages = onArchive,
        onTriggerFilterUpdate = {},
        onRefreshMedia = {},
        onUpdateAllTagStatistics = {},
        mediaDeletion = MediaDeletion(
            archive = {},
            fileDeleter = onFileDelete,
            onDeleted = {},
        ),
        onDeleteCloudCounterparts = { images -> onCloudDelete(images) },
        onAddPendingOperationImageIds = onAddPendingIds,
        onRemovePendingOperationImageIds = onRemovePendingIds,
    )

    /**
     * 等待真实 IO 线程上的提交完成。
     *
     * commit 协程现在会 `withContext(Dispatchers.Main)` 回主线程写 pending id，而测试里的
     * Main 被 [setUp] 换成了 StandardTestDispatcher —— 只有测试线程推进调度器它才会执行。
     * 所以不能再像以前那样 `latch.await()` 干等：那样会把测试线程（= 唯一能推进调度器的线程）
     * 堵住，Main 块永远排不上，只能等到超时假失败。这里边等边推进虚拟时间。
     */
    private fun awaitWhilePumping(latch: java.util.concurrent.CountDownLatch, timeoutMs: Long = 5_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (latch.count > 0L && System.currentTimeMillis() < deadline) {
            dispatcher.scheduler.advanceUntilIdle()
            if (latch.count == 0L) break
            Thread.sleep(5)
        }
        return latch.count == 0L
    }

    /**
     * 同 [awaitWhilePumping]，但等待的是任意条件成立。
     *
     * 为什么需要它：pending-id 注销已挪到 commit 的 `finally`（CP-1：必须在文件真正删掉之后才注销，
     * 否则删文件期间的重扫会把已隐藏的行塞回网格）。而 `onCloudDelete` 在 `try` 内、**早于** finally，
     * 所以"云端删除回调到了"不再等价于"注销也做完了"。只等前者会让随后对 removeCalls 的断言偶发假红。
     */
    private fun awaitWhilePumpingUntil(timeoutMs: Long = 5_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            dispatcher.scheduler.advanceUntilIdle()
            if (condition()) break
            Thread.sleep(5)
        }
        return condition()
    }

    private fun localPhoto(id: String) = ImageItem(
        id = id,
        uri = android.net.Uri.parse("file:///sdcard/Pictures/$id.jpg"),
        albumId = "旅行",
        name = "$id.jpg",
    )

    @Test
    fun `纯云图删除进入撤销窗口_窗口内撤回不发云端删除`() = runTest(dispatcher) {
        val selection = SelectionManagerImpl().apply {
            selectedImages = listOf(cloud("a", "R1"), cloud("b", "R2"))
        }
        val cloudDeletes = mutableListOf<List<ImageItem>>()
        // 具名实参：newOps 末尾还有 onAddPendingIds/onRemovePendingIds 两个默认参，
        // 用尾随 lambda 会落到最后一个（Set<String>）上而不是 onCloudDelete（Kotlin 的尾随 lambda 规则）
        val ops = newOps(selection, this, onCloudDelete = { cloudDeletes.add(it) })

        ops.confirmDeleteSelectedImages()

        // 进入窗口：可撤销，且此刻绝不能已经删了云端（否则撤回是假的）
        runCurrent()
        assertTrue("纯云图删除后应可撤回", ops.canUndoPhotoDelete)
        assertEquals(2, ops.pendingDeleteCount)
        assertTrue("窗口未过时不应已发云端删除", cloudDeletes.isEmpty())

        // 撤回 → 即便时间推进过窗口，云端也一次都不该删（commit 里的 IO 线程需要真实等待）
        assertTrue(ops.undoDelete())
        advanceTimeBy(60_000L)
        advanceUntilIdle()
        Thread.sleep(300)
        assertTrue("撤回后不应再发云端删除", cloudDeletes.isEmpty())
    }

    @Test
    fun `纯云图删除_窗口到期才提交云端删除`() = runTest(dispatcher) {
        val selection = SelectionManagerImpl().apply {
            selectedImages = listOf(cloud("a", "R1"))
        }
        val cloudDeletes = mutableListOf<List<ImageItem>>()
        val removeCalls = mutableListOf<Set<String>>()
        // commit 内用 scope.launch(Dispatchers.IO)（真实线程池），虚拟时间管不到，
        // 用 latch 真实等待云端删除回调被触发一次。
        // 注销待删 id 已挪到 commit 的 finally（CP-1），晚于 onCloudDelete，所以要等两个都到。
        val latch = java.util.concurrent.CountDownLatch(1)
        val ops = newOps(
            selection,
            this,
            onCloudDelete = {
                cloudDeletes.add(it)
                latch.countDown()
            },
            onRemovePendingIds = { ids -> removeCalls.add(ids) },
        )

        ops.confirmDeleteSelectedImages()
        runCurrent()
        assertTrue("窗口未过时不应已发云端删除", cloudDeletes.isEmpty())

        advanceTimeBy(60_000L)
        advanceUntilIdle()
        assertTrue(
            "窗口到期后应提交云端删除",
            awaitWhilePumping(latch),
        )
        assertEquals("窗口到期后应恰好提交一次云端删除", 1, cloudDeletes.size)
        assertEquals("R1", cloudDeletes.first().first().remoteId)
        // finally 里的注销晚于云端删除，单独等一次，否则下面的断言会偶发假红。
        assertTrue(
            "窗口到期提交完成后应注销待删 id",
            awaitWhilePumpingUntil { removeCalls.isNotEmpty() },
        )
        assertEquals("提交完成后应恰好注销一次待删 id", 1, removeCalls.size)
        assertEquals("注销的 id 必须等于本批 id", setOf("cloud_R1"), removeCalls.single())
        assertTrue(!ops.canUndoPhotoDelete)
    }

    // ===== DF-1 守护：撤销窗口内登记/注销"待删 id" =====
    //
    // 这两条回调把待删 id 记进全局 pending 集合，让窗口内的"重读磁盘→整表写回"跳过这些行，
    // 否则已乐观隐藏的图会被整表覆盖塞回网格（删除后回闪）。把修复语句删掉，下面测试必须变红。

    @Test
    fun `删除进入撤销窗口_登记待删id`() = runTest(dispatcher) {
        val selection = SelectionManagerImpl().apply {
            selectedImages = listOf(cloud("a", "R1"), localPhoto("local_b"))
        }
        val addCalls = mutableListOf<Set<String>>()
        val addOnMainThread = mutableListOf<Boolean>()
        val ops = newOps(
            selection,
            this,
            onCloudDelete = {},
            onAddPendingIds = { ids ->
                addCalls.add(ids)
                addOnMainThread.add(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
            },
        )

        ops.confirmDeleteSelectedImages()
        runCurrent()

        assertEquals("进入撤销窗口应恰好登记一次待删 id", 1, addCalls.size)
        assertEquals(
            "登记的 id 必须精确等于选中图片的 id 集合",
            setOf("cloud_R1", "local_b"),
            addCalls.single(),
        )
        assertTrue("登记待删 id 必须在主线程执行（写的是 mutableStateOf）", addOnMainThread.single())
        // 收尾：别让这个用例把撤回转成的 remove 也留着，顺带验证撤销路径
        assertTrue(ops.undoDelete())
    }

    @Test
    fun `窗口到期提交_注销待删id`() = runTest(dispatcher) {
        val selection = SelectionManagerImpl().apply {
            selectedImages = listOf(cloud("a", "R1"))
        }
        val removeCalls = mutableListOf<Set<String>>()
        val removeOnMainThread = mutableListOf<Boolean>()
        val committed = java.util.concurrent.CountDownLatch(1)
        val ops = newOps(
            selection,
            this,
            onCloudDelete = { committed.countDown() },
            onRemovePendingIds = { ids ->
                removeCalls.add(ids)
                removeOnMainThread.add(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
            },
        )

        ops.confirmDeleteSelectedImages()
        runCurrent()
        assertTrue("窗口未过时不应注销待删 id", removeCalls.isEmpty())

        advanceTimeBy(60_000L)
        advanceUntilIdle()
        assertTrue("窗口到期后应完成提交", awaitWhilePumping(committed))
        // 注销已挪到 finally（CP-1），晚于 onCloudDelete：等它真的发生再断言。
        assertTrue(
            "窗口到期提交完成后应注销待删 id",
            awaitWhilePumpingUntil { removeCalls.isNotEmpty() },
        )

        assertEquals("窗口到期应恰好注销一次待删 id", 1, removeCalls.size)
        assertEquals("注销的 id 必须等于本批 id", setOf("cloud_R1"), removeCalls.single())
        assertTrue("注销待删 id 必须在主线程执行（与 CopyMove 的读改写互斥）", removeOnMainThread.single())
    }

    @Test
    fun `撤销_注销待删id`() = runTest(dispatcher) {
        val selection = SelectionManagerImpl().apply {
            selectedImages = listOf(cloud("a", "R1"), localPhoto("local_b"))
        }
        val removeCalls = mutableListOf<Set<String>>()
        val ops = newOps(
            selection,
            this,
            onCloudDelete = {},
            onRemovePendingIds = { ids -> removeCalls.add(ids) },
        )

        ops.confirmDeleteSelectedImages()
        runCurrent()
        assertTrue(ops.undoDelete())

        assertEquals("撤销应恰好注销一次待删 id", 1, removeCalls.size)
        assertEquals("撤销注销的 id 必须等于本批 id", setOf("cloud_R1", "local_b"), removeCalls.single())
    }

    // ===== 坑1 守护：归档必须先于删文件（顺序不变量）=====
    //
    // DeleteOperations 把归档改成后台协程（archiveJob）后，顺序全靠延迟真删块里的
    // `archiveJob?.join()` 保住。删掉那一行不会崩、也不会让任何既有用例变红，因为
    // 归档回调在旧用例里是空实现 `{}`——秒回，看起来永远"先归档"。
    // 所以这里故意让归档**卡住不返回**：只要 join 还在，删文件就必须一直等着；
    // 一旦去掉 join，删文件会抢在归档完成前发生，下面的断言立刻变红。

    @Test
    fun `本地图删除_归档未完成前不得删文件`() = runTest(dispatcher) {
        val selection = SelectionManagerImpl().apply {
            selectedImages = listOf(localPhoto("local_a"))
        }
        // 顺序记录：两个 lambda 各 append 一次，用 synchronized 包一层（两者跑在不同 IO 线程）
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        val archiveStarted = java.util.concurrent.CountDownLatch(1)
        val allowArchiveFinish = java.util.concurrent.CountDownLatch(1)

        val ops = newOps(
            selection,
            this,
            onCloudDelete = {},
            onArchive = {
                // 归档"开始"后不放行：模拟读像素算 SHA-256 的真实耗时
                archiveStarted.countDown()
                allowArchiveFinish.await(10, java.util.concurrent.TimeUnit.SECONDS)
                order.add("archive")
            },
            onFileDelete = {
                order.add("delete")
                DeletionResult(success = true)
            },
        )

        ops.confirmDeleteSelectedImages()
        runCurrent()
        assertTrue("撤销窗口内不应已删文件", order.isEmpty())

        // 推进过撤销窗口 → 提交；提交协程会先等在 archiveJob 上
        advanceTimeBy(60_000L)
        assertTrue("归档协程应当已启动", awaitWhilePumping(archiveStarted))

        // 归档此刻仍卡着（allowArchiveFinish 未放行）。join 在，删文件就绝不该发生。
        // 这里给删文件足够的时间窗口去"抢跑"：有 join 它会一直等 → 返回 false；
        // 去掉 join 它会立刻执行 → 返回 true，断言直接红。
        val deleteRanBeforeArchiveFinished = awaitWhilePumpingUntil(timeoutMs = 1_500L) {
            order.contains("delete")
        }
        assertFalse(
            "归档未完成就删了文件：archiveJob?.join() 的顺序保证失效（归档要读像素算哈希，文件删了就算不出来）",
            deleteRanBeforeArchiveFinished,
        )

        // 放行归档，之后才允许删文件
        allowArchiveFinish.countDown()
        assertTrue(
            "放行归档后应完成删文件",
            awaitWhilePumpingUntil(timeoutMs = 5_000L) { order.contains("delete") },
        )
        assertEquals("归档与删文件应各发生一次", listOf("archive", "delete"), order.toList())
    }

    // ===== 缺陷③：可观察快照按批次驱动撤回条（跨批次不串味）=====

    @Test
    fun `连续两批删除产生两个不同token的快照`() = runTest(dispatcher) {
        val selection = SelectionManagerImpl()
        val ops = newOps(selection, this, onCloudDelete = {})

        selection.selectedImages = listOf(cloud("a", "R1"))
        ops.confirmDeleteSelectedImages()
        runCurrent()
        val first = ops.pendingDeleteSnapshot.value
        assertTrue("第一批删除后必须给出快照（UI 据此弹撤回条）", first != null)
        assertEquals(1, first!!.count)

        // 窗口内再删第二批：快照必须换 token（UI 的 effect 键变化 → 第二批撤回条才会弹）
        selection.selectedImages = listOf(cloud("b", "R2"))
        ops.confirmDeleteSelectedImages()
        runCurrent()
        val second = ops.pendingDeleteSnapshot.value
        assertTrue("第二批删除后必须给出新快照", second != null)
        assertTrue(
            "两批删除的 token 必须不同，否则 UI 无法区分、第二批撤回条被吞（缺陷③）",
            first.opToken != second!!.opToken
        )
        assertEquals(1, second.count)

        // 收尾：撤掉第二批，避免它的到期提交在别的用例里往全局总线推提示；
        // 第一批已被 SUPERSEDED 立即提交（云端删除回调为空实现，无副作用）。
        assertTrue(ops.undoDelete())
        com.example.yumoflatimagemanager.ui.components.AppMessageBus.dismiss()
        com.example.yumoflatimagemanager.ui.components.AppMessageBus.clearSuppressionsForTest()
    }

    // ===== 文案口径：撤回提示条与完成提示用同一函数，避免同一批删除两种说法 =====

    @Test
    fun `整批纯云图文案说云图`() {
        val msg = DeleteOperations.deletedMessage(
            listOf(cloud("a", "R1"), cloud("b", "R2"))
        )
        assertEquals("已删除 2 张云图（含云端）", msg)
    }

    @Test
    fun `含本地图的批次文案说图片`() {
        // 混入一张本地图：整批就不再"纯云图"，文案须回落到"图片"
        val localItem = ImageItem(
            id = "local_a",
            uri = android.net.Uri.parse("file:///sdcard/Pictures/a.jpg"),
            albumId = "旅行",
            name = "a.jpg",
        )
        val msg = DeleteOperations.deletedMessage(listOf(localItem, cloud("b", "R2")))
        assertEquals("已删除2张图片", msg)
    }
}
