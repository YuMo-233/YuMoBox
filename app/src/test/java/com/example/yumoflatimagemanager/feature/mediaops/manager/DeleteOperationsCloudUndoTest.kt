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
    ) = DeleteOperations(
        context = context,
        scope = scope,
        selectionManager = selection,
        mediaOpState = MediaOperationStateManager(),
        imagesProvider = { selection.selectedImages },
        onImagesChanged = {},
        onArchiveDeletedImages = {},
        onTriggerFilterUpdate = {},
        onRefreshMedia = {},
        onUpdateAllTagStatistics = {},
        mediaDeletion = MediaDeletion(
            archive = {},
            fileDeleter = { DeletionResult(success = true) },
            onDeleted = {},
        ),
        onDeleteCloudCounterparts = { images -> onCloudDelete(images) },
    )

    @Test
    fun `纯云图删除进入撤销窗口_窗口内撤回不发云端删除`() = runTest(dispatcher) {
        val selection = SelectionManagerImpl().apply {
            selectedImages = listOf(cloud("a", "R1"), cloud("b", "R2"))
        }
        val cloudDeletes = mutableListOf<List<ImageItem>>()
        val ops = newOps(selection, this) { cloudDeletes.add(it) }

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
        // commit 内用 scope.launch(Dispatchers.IO)（真实线程池），虚拟时间管不到，
        // 用 latch 真实等待云端删除回调被触发一次。
        val latch = java.util.concurrent.CountDownLatch(1)
        val ops = newOps(selection, this) {
            cloudDeletes.add(it)
            latch.countDown()
        }

        ops.confirmDeleteSelectedImages()
        runCurrent()
        assertTrue("窗口未过时不应已发云端删除", cloudDeletes.isEmpty())

        advanceTimeBy(60_000L)
        advanceUntilIdle()
        assertTrue(
            "窗口到期后应提交云端删除",
            latch.await(5, java.util.concurrent.TimeUnit.SECONDS),
        )
        assertEquals("窗口到期后应恰好提交一次云端删除", 1, cloudDeletes.size)
        assertEquals("R1", cloudDeletes.first().first().remoteId)
        assertTrue(!ops.canUndoPhotoDelete)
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
