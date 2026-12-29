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

/** Item 404 阶段 2f：缺哈希云图懒补队列（一次一张下载算哈希写回）与 pendingItems。 */
@RunWith(RobolectricTestRunner::class)
class CloudHashMapBackfillTest {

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
        backfillTempDir().deleteRecursively()
        CloudHashMapSyncRegistry.clearForTest()
    }

    @After
    fun tearDown() {
        testScope.cancel()
        backfillTempDir().deleteRecursively()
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
        val downloadedIds = mutableListOf<String>()
        val downloadResults = mutableListOf<CloudDriveResult<Unit>>()
        var downloadBytes = 123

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

        override suspend fun downloadFile(fileId: String, sink: File): CloudDriveResult<Unit> {
            downloadedIds.add(fileId)
            val result = if (downloadResults.isEmpty()) {
                CloudDriveResult.Err(CloudDriveError.InvalidResponse("no download queued"))
            } else {
                downloadResults.removeAt(0)
            }
            if (result is CloudDriveResult.Ok) sink.writeBytes(ByteArray(downloadBytes))
            return result
        }

        override suspend fun readTextFile(remotePath: String): CloudDriveResult<CloudDriveTextFile?> {
            readPaths.add(remotePath)
            return if (readQueue.isEmpty()) {
                CloudDriveResult.Err(CloudDriveError.InvalidResponse("no read queued"))
            } else {
                readQueue.removeAt(0)
            }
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
            return if (uploadQueue.isEmpty()) {
                CloudDriveResult.Err(CloudDriveError.InvalidResponse("no upload queued"))
            } else {
                uploadQueue.removeAt(0)
            }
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

    private fun backfillTempDir(): File = File(context().cacheDir, "hash_backfill")

    private fun assertBackfillTempEmpty() {
        val files = backfillTempDir().listFiles()
        assertThat(files == null || files.isEmpty()).isTrue()
    }

    private fun newFixture(accountId: String = "acc-1"): Fixture {
        val store = CloudHashMapStore(accountId, tempFolder.newFolder())
        val client = FakeCloudDriveClient()
        val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)
        return Fixture(store, client, sync)
    }

    @Test
    fun `正常懒补下载算哈希写回并清理临时文件`() = runBlocking<Unit> {
        val fixture = newFixture("acc-1")
        fixture.client.readQueue.add(CloudDriveResult.Ok(null))
        fixture.client.downloadResults.add(CloudDriveResult.Ok(Unit))
        val provider: (Context, String) -> CloudHashMapSync? = { _, _ -> fixture.sync }

        val ok = CloudHashMapBackfill.backfillOne(
            context = context(),
            accountId = "acc-1",
            remoteId = "rid-1",
            fileName = "pic.jpg",
            syncProvider = provider,
            downloader = { _, _, rid, sink -> fixture.client.downloadFile(rid, sink) is CloudDriveResult.Ok },
            hashProvider = { _, _ -> "hash-x" },
            recorder = { ctx, acct, rid, hash, size ->
                CloudHashMapUploadRecorder.recordHash(
                    context = ctx,
                    accountId = acct,
                    remoteId = rid,
                    hash = hash,
                    sizeBytes = size,
                    syncProvider = provider,
                    now = { 1000L }
                )
            }
        )

        assertThat(ok).isTrue()
        val entry = fixture.store.snapshot().entries.getValue("rid-1")
        assertThat(entry.hash).isEqualTo("hash-x")
        assertThat(entry.hashKind).isEqualTo(CLOUD_HASH_KIND_PIXEL_SHA256_V1)
        assertThat(entry.sizeBytes).isEqualTo(123L)
        assertThat(entry.updatedAt).isEqualTo(1000L)
        assertThat(fixture.client.downloadedIds).containsExactly("rid-1")
        assertThat(fixture.client.readPaths).containsExactly(CLOUD_HASH_MAP_PATH)
        assertBackfillTempEmpty()
    }

    @Test
    fun `映射表已有像素哈希时不再下载`() = runBlocking<Unit> {
        val fixture = newFixture("acc-1")
        fixture.store.recordUpload("rid-2", "existing-hash", 42L)
        var downloadCount = 0

        val ok = CloudHashMapBackfill.backfillOne(
            context = context(),
            accountId = "acc-1",
            remoteId = "rid-2",
            fileName = "pic2.jpg",
            syncProvider = { _, _ -> fixture.sync },
            downloader = { _, _, _, sink -> downloadCount++; sink.writeBytes(ByteArray(123)); true },
            hashProvider = { _, _ -> "should-not-be-used" },
            recorder = { _, _, _, _, _ -> true }
        )

        assertThat(ok).isTrue()
        assertThat(downloadCount).isEqualTo(0)
        assertThat(fixture.client.readPaths).isEmpty()
        assertThat(fixture.store.snapshot().entries.getValue("rid-2").hash).isEqualTo("existing-hash")
    }

    @Test
    fun `下载失败时不写表并清理临时文件`() = runBlocking<Unit> {
        val fixture = newFixture("acc-1")
        fixture.client.readQueue.add(CloudDriveResult.Ok(null))
        var hashCalled = false
        var recorderCalled = false

        val ok = CloudHashMapBackfill.backfillOne(
            context = context(),
            accountId = "acc-1",
            remoteId = "rid-3",
            fileName = "pic3.jpg",
            syncProvider = { _, _ -> fixture.sync },
            downloader = { _, _, _, sink ->
                sink.parentFile?.mkdirs()
                sink.writeBytes(ByteArray(7) { 1 })
                false
            },
            hashProvider = { _, _ -> hashCalled = true; "hash-y" },
            recorder = { _, _, _, _, _ -> recorderCalled = true; true }
        )

        assertThat(ok).isFalse()
        assertThat(hashCalled).isFalse()
        assertThat(recorderCalled).isFalse()
        assertThat(fixture.store.snapshot().entries).isEmpty()
        assertBackfillTempEmpty()
    }

    @Test
    fun `hashProvider 为空时不写表并清理临时文件`() = runBlocking<Unit> {
        val fixture = newFixture("acc-1")
        fixture.client.readQueue.add(CloudDriveResult.Ok(null))
        fixture.client.downloadResults.add(CloudDriveResult.Ok(Unit))

        val ok = CloudHashMapBackfill.backfillOne(
            context = context(),
            accountId = "acc-1",
            remoteId = "rid-4",
            fileName = "pic4.jpg",
            syncProvider = { _, _ -> fixture.sync },
            downloader = { _, _, rid, sink -> fixture.client.downloadFile(rid, sink) is CloudDriveResult.Ok },
            hashProvider = { _, _ -> null },
            recorder = { _, _, _, _, _ -> true }
        )

        assertThat(ok).isFalse()
        assertThat(fixture.store.snapshot().entries).isEmpty()
        assertThat(fixture.client.downloadedIds).containsExactly("rid-4")
        assertBackfillTempEmpty()
    }

    @Test
    fun `refresh 失败但下载与哈希成功仍写本地表`() = runBlocking<Unit> {
        val fixture = newFixture("acc-1")
        fixture.client.readQueue.add(CloudDriveResult.Err(CloudDriveError.Network("offline")))
        fixture.client.downloadResults.add(CloudDriveResult.Ok(Unit))
        val provider: (Context, String) -> CloudHashMapSync? = { _, _ -> fixture.sync }

        val ok = CloudHashMapBackfill.backfillOne(
            context = context(),
            accountId = "acc-1",
            remoteId = "rid-5",
            fileName = "pic5.jpg",
            syncProvider = provider,
            downloader = { _, _, rid, sink -> fixture.client.downloadFile(rid, sink) is CloudDriveResult.Ok },
            hashProvider = { _, _ -> "hash-offline" },
            recorder = { ctx, acct, rid, hash, size ->
                CloudHashMapUploadRecorder.recordHash(
                    context = ctx,
                    accountId = acct,
                    remoteId = rid,
                    hash = hash,
                    sizeBytes = size,
                    syncProvider = provider,
                    now = { 2000L }
                )
            }
        )

        assertThat(ok).isTrue()
        val entry = fixture.store.snapshot().entries.getValue("rid-5")
        assertThat(entry.hash).isEqualTo("hash-offline")
        assertThat(entry.hashKind).isEqualTo(CLOUD_HASH_KIND_PIXEL_SHA256_V1)
        assertThat(entry.sizeBytes).isEqualTo(123L)
        assertThat(fixture.sync.lastRefreshOk).isFalse()
        assertThat(fixture.client.uploadedPaths).isEmpty()
    }

    @Test
    fun `pendingItems 跳过视频与已有哈希并按账号去重`() = runBlocking<Unit> {
        val cloudStore = CloudStore(context())
        try {
            assertThat(
                cloudStore.insertAccount(
                    CloudAccount(
                        id = "acc-backfill",
                        provider = CloudProvider.ONEDRIVE,
                        providerAccountId = "home-1"
                    )
                )
            ).isTrue()
        } finally {
            cloudStore.close()
        }
        ConfigManager.createConfigDirectory()
        assertThat(ConfigManager.writeMediaSyncState(pendingState(), "acc-backfill")).isTrue()
        val fixture = newFixture("acc-backfill")
        fixture.store.recordUpload("rid-existing", "existing-hash", 10L)

        val items = CloudHashMapBackfill.pendingItems(
            context = context(),
            accountIdsProvider = { listOf("acc-backfill") },
            syncProvider = { _, acct -> if (acct == "acc-backfill") fixture.sync else null }
        )

        assertThat(items).containsExactly(
            CloudHashMapBackfill.Item("acc-backfill", "rid-missing", "missing.jpg"),
            CloudHashMapBackfill.Item("acc-backfill", "rid-missing-2", "missing-2.jpg")
        ).inOrder()
        assertThat(fixture.client.readPaths).isEmpty()
    }

    private fun pendingState(): MediaSyncStateFile {
        fun img(remoteId: String, name: String, video: Boolean = false) =
            CachedCloudImage(remoteId = remoteId, name = name).apply { isVideo = video }
        return MediaSyncStateFile(
            albums = mutableMapOf(
                "A1" to CachedCloudAlbum(
                    cloudDriveId = "A1",
                    name = "相册1",
                    childCount = 5,
                    images = mutableListOf(
                        img("rid-missing", "missing.jpg"),
                        img("rid-existing", "existing.jpg"),
                        img("rid-video", "video.mp4", video = true),
                        img("rid-missing", "dup.jpg")
                    )
                ),
                "A2" to CachedCloudAlbum(
                    cloudDriveId = "A2",
                    name = "相册2",
                    childCount = 3,
                    images = mutableListOf(
                        img("rid-missing", "dup-cross.jpg"),
                        img("rid-missing-2", "missing-2.jpg")
                    )
                )
            )
        )
    }
}
