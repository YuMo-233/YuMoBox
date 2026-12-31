package com.example.yumoflatimagemanager.feature.cloud.manager

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.sync.media.CloudThumbCache
import com.example.yumoflatimagemanager.sync.media.CloudViewUriMap
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.sync.media.MediaCloudActions
import com.example.yumoflatimagemanager.sync.media.MediaCloudDownloader
import com.example.yumoflatimagemanager.sync.media.MediaCloudUploader
import com.example.yumoflatimagemanager.ui.SelectionManagerImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * 云编排的两条时序不变量（ADR 0038）：
 * 1. 取消接入：先删完云端，**再**退出选择态（删除未完成就清选择会让用户以为已生效）。
 * 2. 接入无可接入相册时只提示，不做清单刷新。
 *
 * 用跟踪 lambda 记录调用顺序；真实网络/存储一律不进。编排器内部用 Dispatchers.IO/Main，
 * 故用轮询 + 驱动主线程 looper 等待异步段完成。
 */
@RunWith(RobolectricTestRunner::class)
class CloudMediaOrchestratorTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Test fun `云图预览等比限边并隔离旧裁切缓存`() {
        val remote = "cloud-preview-portrait"
        val item = ImageItem("1", CloudUri.of(remote), albumId = "test",
            cloudState = CloudState.CLOUD_ONLY, remoteId = remote)
        val manager = build(emptyList(), Tracker())
        val old = CloudThumbCache.file(app, remote, "", "c300x300_crop")
        val fresh = CloudThumbCache.file(app, remote, "")
        assertEquals("c300x300", CloudThumbCache.SIZE_GRID)
        old.parentFile!!.mkdirs()
        try {
            old.writeText("旧方图")
            assertEquals(null, manager.cachedCloudThumbUri(item))
            fresh.writeText("等比预览")
            val cached = checkNotNull(manager.cachedCloudThumbUri(item))
            assertEquals(android.net.Uri.fromFile(fresh), cached)
            assertEquals(remote, CloudViewUriMap.remoteIdOf(cached.toString()))
            var delivered: android.net.Uri? = null
            manager.openCloudImage(item, onThumb = { delivered = it })
            awaitUntil { delivered != null }
            assertEquals(cached, delivered)
        } finally {
            old.delete()
            fresh.delete()
        }
    }

    private class Tracker {
        val calls = mutableListOf<String>()
        var attachAccountId: String? = null
        var detachSuccessful = true
    }

    private fun album(name: String, type: AlbumType = AlbumType.CUSTOM, driveId: String? = null) =
        Album(
            id = "id-$name",
            name = name,
            coverImage = 0,
            count = 0,
            type = type,
            cloudDriveId = driveId,
        )

    private fun build(selected: List<Album>, tracker: Tracker): CloudMediaOrchestrator {
        val mcm = MediaContentManager(app)
        val tagRepo = com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl(
            com.example.yumoflatimagemanager.data.local.AppDatabase.get(app).tagDao(), app
        )
        return CloudMediaOrchestrator(
            context = app,
            scope = scope,
            mediaContentManager = mcm,
            selectionManager = SelectionManagerImpl(),
            mediaCloudDownloader = MediaCloudDownloader(app, scope, mcm),
            mediaCloudUploader = MediaCloudUploader(app, scope, tagRepo),
            mediaCloudActions = MediaCloudActions(app, scope, mcm, tagRepo),
            selectedAlbumsProvider = { selected },
            refreshMedia = {},
            loadAlbumData = {},
            notify = { tracker.calls.add("notify") },
            notifyOp = { _, _ -> tracker.calls.add("notify") },
            attachRunner = { _, accountId, onDone ->
                tracker.calls.add("attach")
                tracker.attachAccountId = accountId
                onDone()
            },
            cloudInventorySync = suspend { tracker.calls.add("inventory"); Unit },
            detachAlbumRunner = { a: Album ->
                tracker.calls.add("detach:${a.name}")
                tracker.detachSuccessful
            },
            exitSelectionAfterDetach = { tracker.calls.add("exitSelection") },
            cancelAttachRunner = { names ->
                tracker.calls.add("cancel:${names.sorted()}")
                emptyList()
            },
            deleteBackupRunner = { a, _, onDone ->
                tracker.calls.add("deleteBackup:${a.name}")
                onDone()
            },
        )
    }

    /** 轮询直到条件满足或超时，期间反复驱动 Robolectric 主线程。 */
    private fun awaitUntil(cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (cond()) return
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `取消接入先删云端再退出选择`() = runBlocking {
        val t = Tracker()
        val orch = build(listOf(album("A", driveId = "d1")), t)
        orch.detachSelectedAlbumsFromCloud()
        awaitUntil { t.calls.contains("exitSelection") }
        assertTrue("实际顺序=${t.calls}", t.calls.indexOf("detach:A") < t.calls.indexOf("exitSelection"))
        assertTrue("应刷新云端清单，实际=${t.calls}", t.calls.contains("inventory"))
    }

    @Test
    fun `取消接入空选集只提示 不删除`() {
        val t = Tracker()
        build(emptyList(), t).detachSelectedAlbumsFromCloud()
        awaitUntil { t.calls.isNotEmpty() }
        assertEquals(listOf("notify"), t.calls)
    }

    @Test
    fun `接入完成后必须刷新云端清单`() {
        val t = Tracker()
        // 一个可接入的自定义相册
        build(listOf(album("A", AlbumType.CUSTOM)), t).attachSelectedAlbumsToCloud()
        awaitUntil { t.calls.contains("inventory") }
        assertTrue("接入完成后应刷新库存，实际=${t.calls}", t.calls.contains("inventory"))
        assertEquals("attach", t.calls.first())
    }

    @Test
    fun `接入无可用相册只提示 不刷清单`() {
        val t = Tracker()
        // 只有主相册：不可接入
        build(listOf(album("所有", AlbumType.MAIN)), t).attachSelectedAlbumsToCloud()
        awaitUntil { t.calls.isNotEmpty() }
        assertEquals(listOf("notify"), t.calls)
    }

    @Test
    fun `选中账号 accountId 透传到接入链路`() {
        val t = Tracker()
        build(listOf(album("A", AlbumType.CUSTOM)), t).attachSelectedAlbumsToCloud("acc-9")
        awaitUntil { t.calls.contains("inventory") }
        assertEquals("acc-9", t.attachAccountId)
    }

    @Test
    fun `取消接入立即进入取消中并提示 收尾后清除`() = runBlocking {
        val t = Tracker()
        val orch = build(listOf(album("A")), t)
        orch.cancelSelectedAlbumsAttach()
        // 点下即：cancellingAlbums 置入 + 立即 notify（不等 joinAll）——这是"点了有反应"的核心。
        assertTrue("应立即置取消中", orch.cancellingAlbums.value.contains("id-A"))
        assertTrue("应立即发提示", t.calls.contains("notify"))
        awaitUntil { !orch.cancellingAlbums.value.contains("id-A") }
        assertTrue("收尾应清掉取消中", !orch.cancellingAlbums.value.contains("id-A"))
        assertTrue("应刷新清单", t.calls.contains("inventory"))
    }

    @Test
    fun `删除云端备份成功后必须重建云清单`() = runBlocking {
        val t = Tracker()
        val first = album("A", driveId = "d1")
        val second = first.copy(id = "second", cloudDriveId = "d2")
        val orch = build(listOf(first, second), t)
        orch.deleteCloudBackup(first)
        assertTrue("仅禁用操作中的相册", orch.deletingBackups.value == setOf(first.id))
        awaitUntil { !orch.deletingBackups.value.contains(first.id) }
        assertTrue("删除完成后必须重建云清单（否则设置页重启才消失）", t.calls.contains("inventory"))
        assertTrue("删除动作应被调用", t.calls.any { it.startsWith("deleteBackup:") })
    }

    @Test fun `取消接入未完成时保留选择供重试`() {
        val tracker = Tracker().apply { detachSuccessful = false }
        val item = album("A", driveId = "d1")
        val controller = build(listOf(item), tracker)
        controller.detachSelectedAlbumsFromCloud()
        awaitUntil { item.id !in controller.cancellingAlbums.value }
        assertTrue("已清除进行中状态", controller.cancellingAlbums.value.isEmpty())
        assertTrue("需要重试的批次不能退出选择", "exitSelection" !in tracker.calls)
        assertTrue("必须先恢复清单", "inventory" in tracker.calls)
    }
}
