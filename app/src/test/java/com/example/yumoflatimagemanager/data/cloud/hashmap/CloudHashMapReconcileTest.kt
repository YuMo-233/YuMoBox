package com.example.yumoflatimagemanager.data.cloud.hashmap

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.MediaSyncStateFile
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.sync.media.CloudDriveAccountInfo
import com.example.yumoflatimagemanager.sync.media.CloudDriveAlbumTree
import com.example.yumoflatimagemanager.sync.media.CloudDriveCapabilities
import com.example.yumoflatimagemanager.sync.media.CloudDriveClient
import com.example.yumoflatimagemanager.sync.media.CloudDriveError
import com.example.yumoflatimagemanager.sync.media.CloudDriveItem
import com.example.yumoflatimagemanager.sync.media.CloudDrivePage
import com.example.yumoflatimagemanager.sync.media.CloudDriveQuota
import com.example.yumoflatimagemanager.sync.media.CloudDriveResult
import com.example.yumoflatimagemanager.sync.media.CloudDriveTextFile
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Item 404 阶段 2h：哈希映射表对账、过期墓碑清理与后台刷新。 */
@RunWith(RobolectricTestRunner::class)
class CloudHashMapReconcileTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val storage = TempExternalStorageRule()

    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        context()
        ConfigManager.createConfigDirectory()
        CloudHashMapSyncRegistry.clearForTest()
    }

    @After
    fun tearDown() {
        testScope.cancel()
        CloudHashMapSyncRegistry.clearForTest()
    }

    private data class Fixture(
        val store: CloudHashMapStore,
        val client: FakeCloudDriveClient,
        val sync: CloudHashMapSync
    )
    private class FakeCloudDriveClient : CloudDriveClient {
        val readQueue = mutableListOf<CloudDriveResult<CloudDriveTextFile?>>()
        val uploadQueue = mutableListOf<CloudDriveResult<CloudDriveItem>>()
        val readPaths = mutableListOf<String>()
        val uploadedPaths = mutableListOf<String>()
        val uploadedBytes = mutableListOf<ByteArray>()

        override val provider: CloudProvider = CloudProvider.ONEDRIVE
        override val capabilities = CloudDriveCapabilities(
            supportsDeltaSync = false,
            supportsContentHash = false,
            supportsVideoPreview = false,
            supportsPermanentDelete = false,
            supportsThumbnail = false,
            supportsFileTimePatch = false
        )

        override suspend fun listChildren(
            folderPath: String, cursor: String?, limit: Int
        ): CloudDriveResult<CloudDrivePage> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun listAlbumTree(
            rootName: String, deltaCursor: String?
        ): CloudDriveResult<CloudDriveAlbumTree> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun downloadFile(fileId: String, sink: File): CloudDriveResult<Unit> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun readTextFile(remotePath: String): CloudDriveResult<CloudDriveTextFile?> {
            readPaths.add(remotePath)
            if (readQueue.isEmpty()) return CloudDriveResult.Err(CloudDriveError.InvalidResponse("no read queued"))
            return readQueue.removeAt(0)
        }

        override suspend fun downloadThumbnail(fileId: String, size: String, sink: File): CloudDriveResult<Unit> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun getDownloadUrl(fileId: String): CloudDriveResult<String> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun ensureFolder(parentPath: String, name: String): CloudDriveResult<Unit> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun uploadFile(
            remotePath: String, bytes: ByteArray, mimeType: String?, ifMatch: String?
        ): CloudDriveResult<CloudDriveItem> {
            uploadedPaths.add(remotePath)
            uploadedBytes.add(bytes)
            if (uploadQueue.isEmpty()) return CloudDriveResult.Err(CloudDriveError.InvalidResponse("no upload queued"))
            return uploadQueue.removeAt(0)
        }

        override suspend fun uploadLargeFile(
            remotePath: String, file: File, ifMatch: String?
        ): CloudDriveResult<CloudDriveItem> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun rename(fileId: String, newName: String): CloudDriveResult<CloudDriveItem> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun move(
            fileId: String, targetFolderId: String, newName: String?
        ): CloudDriveResult<CloudDriveItem> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun delete(fileId: String, permanent: Boolean): CloudDriveResult<Unit> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun patchFileTime(
            fileId: String, createdMillis: Long?, modifiedMillis: Long?
        ): CloudDriveResult<CloudDriveItem> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun quota(): CloudDriveResult<CloudDriveQuota> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun accountInfo(): CloudDriveResult<CloudDriveAccountInfo> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))
    }
    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun newFixture(accountId: String): Fixture {
        val store = CloudHashMapStore(accountId, tempFolder.newFolder())
        val client = FakeCloudDriveClient()
        val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)
        return Fixture(store, client, sync)
    }

    private fun seedAccount(accountId: String, homeId: String) {
        val cloudStore = CloudStore(context())
        try {
            assertThat(
                cloudStore.insertAccount(
                    CloudAccount(
                        id = accountId,
                        provider = CloudProvider.ONEDRIVE,
                        providerAccountId = homeId
                    )
                )
            ).isTrue()
        } finally {
            cloudStore.close()
        }
    }

    private fun writeListing(accountId: String, vararg images: CachedCloudImage) {
        val state = MediaSyncStateFile(
            albums = mutableMapOf(
                "A1" to CachedCloudAlbum(
                    cloudDriveId = "A1",
                    name = "相册1",
                    childCount = images.size,
                    images = images.toMutableList()
                )
            )
        )
        assertThat(ConfigManager.writeMediaSyncState(state, accountId)).isTrue()
    }

    private fun img(remoteId: String, name: String = "$remoteId.jpg", video: Boolean = false) =
        CachedCloudImage(remoteId = remoteId, name = name).apply { isVideo = video }

    @Test
    fun `refreshAll 对账保留清单内条目把清单外条目变墓碑且跳过视频`() = runBlocking<Unit> {
        val acct = "acc-recon-1"
        seedAccount(acct, "home-1")
        writeListing(acct, img("rid-A"), img("rid-V", video = true))
        val fixture = newFixture(acct)
        fixture.store.recordUpload("rid-A", "hash-a", 10L)
        fixture.store.recordUpload("rid-B", "hash-b", 10L)
        fixture.store.recordUpload("rid-V", "hash-v", 10L)
        fixture.client.readQueue.add(CloudDriveResult.Ok(null))

        val handled = CloudHashMapReconcile.refreshAll(
            context = context(),
            accountIdsProvider = { listOf(acct) },
            syncProvider = { _, a -> if (a == acct) fixture.sync else null }
        )

        assertThat(handled).isEqualTo(1)
        val snap = fixture.sync.snapshot()
        assertThat(snap.entries).containsKey("rid-A")
        assertThat(snap.entries).doesNotContainKey("rid-B")
        assertThat(snap.entries).doesNotContainKey("rid-V")
        assertThat(snap.tombstones).containsKey("rid-B")
        assertThat(snap.tombstones).containsKey("rid-V")
        assertThat(fixture.client.readPaths).containsExactly(CLOUD_HASH_MAP_PATH)
    }

    @Test
    fun `refreshAll 清掉超过 30 天的旧墓碑并保留 30 天内的墓碑`() = runBlocking<Unit> {
        val acct = "acc-recon-2"
        seedAccount(acct, "home-2")
        val now = System.currentTimeMillis()
        writeListing(acct, img("rid-keep"))
        val fixture = newFixture(acct)
        fixture.store.recordUpload("rid-keep", "hash-keep", 10L)
        fixture.store.markDeleted("rid-old", deletedAt = now - 31L * 24 * 3600 * 1000)
        fixture.store.markDeleted("rid-new", deletedAt = now - 5L * 24 * 3600 * 1000)
        fixture.client.readQueue.add(CloudDriveResult.Ok(null))

        CloudHashMapReconcile.refreshAll(
            context = context(),
            accountIdsProvider = { listOf(acct) },
            syncProvider = { _, a -> if (a == acct) fixture.sync else null }
        )

        val snap = fixture.sync.snapshot()
        assertThat(snap.tombstones).doesNotContainKey("rid-old")
        assertThat(snap.tombstones).containsKey("rid-new")
        assertThat(snap.entries).containsKey("rid-keep")
    }

    @Test
    fun `refreshAll 清单为空时跳过 reconcile 不把本地条目写成墓碑`() = runBlocking<Unit> {
        val acct = "acc-recon-3"
        seedAccount(acct, "home-3")
        val fixture = newFixture(acct)
        fixture.store.recordUpload("rid-local", "hash-local", 10L)
        fixture.client.readQueue.add(CloudDriveResult.Ok(null))

        val handled = CloudHashMapReconcile.refreshAll(
            context = context(),
            accountIdsProvider = { listOf(acct) },
            syncProvider = { _, a -> if (a == acct) fixture.sync else null }
        )

        assertThat(handled).isEqualTo(1)
        val snap = fixture.sync.snapshot()
        assertThat(snap.entries.getValue("rid-local").hash).isEqualTo("hash-local")
        assertThat(snap.tombstones).isEmpty()
    }

    @Test
    fun `refreshAll 合并云端条目后对账并最终 flush 上传`() = runBlocking<Unit> {
        val acct = "acc-recon-4"
        seedAccount(acct, "home-4")
        writeListing(acct, img("rid-C"))
        val fixture = newFixture(acct)
        fixture.store.recordUpload("rid-stale", "hash-stale", 10L)
        val remote = CloudHashMap(
            entries = mapOf(
                "rid-C" to CloudHashMapEntry(
                    hash = "hash-c",
                    hashKind = CLOUD_HASH_KIND_PIXEL_SHA256_V1,
                    sizeBytes = 20L,
                    updatedAt = 1000L
                )
            )
        )
        fixture.client.readQueue.add(
            CloudDriveResult.Ok(
                CloudDriveTextFile(text = remote.toJson(), remoteId = "fid", eTag = "etag-1")
            )
        )
        fixture.client.uploadQueue.add(
            CloudDriveResult.Ok(
                CloudDriveItem(id = "fid", name = "cloud-hash-map.json", isFolder = false, eTag = "etag-2")
            )
        )

        CloudHashMapReconcile.refreshAll(
            context = context(),
            accountIdsProvider = { listOf(acct) },
            syncProvider = { _, a -> if (a == acct) fixture.sync else null }
        )
        assertTrue(fixture.sync.flush())

        val snap = fixture.sync.snapshot()
        assertThat(snap.entries.getValue("rid-C").hash).isEqualTo("hash-c")
        assertThat(snap.entries).doesNotContainKey("rid-stale")
        assertThat(snap.tombstones).containsKey("rid-stale")
        assertThat(fixture.client.uploadedPaths).containsExactly(CLOUD_HASH_MAP_PATH)
        val uploaded = parseCloudHashMap(String(fixture.client.uploadedBytes.single(), Charsets.UTF_8))
        assertThat(uploaded.entries.getValue("rid-C").hash).isEqualTo("hash-c")
        assertThat(uploaded.tombstones).containsKey("rid-stale")
    }

    @Test
    fun `refreshAll 读云失败时不抛异常仍按本地清单对账`() = runBlocking<Unit> {
        val acct = "acc-recon-5"
        seedAccount(acct, "home-5")
        writeListing(acct, img("rid-a"))
        val fixture = newFixture(acct)
        fixture.store.recordUpload("rid-a", "hash-a", 10L)
        fixture.store.recordUpload("rid-gone", "hash-gone", 10L)
        fixture.client.readQueue.add(CloudDriveResult.Err(CloudDriveError.Network("offline")))

        val handled = CloudHashMapReconcile.refreshAll(
            context = context(),
            accountIdsProvider = { listOf(acct) },
            syncProvider = { _, a -> if (a == acct) fixture.sync else null }
        )

        assertThat(handled).isEqualTo(1)
        assertThat(fixture.sync.lastRefreshOk).isFalse()
        val snap = fixture.sync.snapshot()
        assertThat(snap.entries).containsKey("rid-a")
        assertThat(snap.entries).doesNotContainKey("rid-gone")
        assertThat(snap.tombstones).containsKey("rid-gone")
    }
}