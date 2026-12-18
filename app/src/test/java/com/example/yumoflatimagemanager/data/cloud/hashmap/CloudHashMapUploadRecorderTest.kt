package com.example.yumoflatimagemanager.data.cloud.hashmap

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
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
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CopyOnWriteArrayList

/** Item 404 阶段 2d：上传成功写哈希入表 Recorder 与批量异步入口。 */
@RunWith(RobolectricTestRunner::class)
class CloudHashMapUploadRecorderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun imageItem(id: String) = ImageItem(
        id = id,
        uri = Uri.parse("file:///tmp/$id.jpg"),
        albumId = "album-1",
        name = "$id.jpg"
    )

    private fun entry(hash: String, updatedAt: Long, sizeBytes: Long = 10L) = CloudHashMapEntry(
        hash = hash,
        hashKind = CLOUD_HASH_KIND_PIXEL_SHA256_V1,
        sizeBytes = sizeBytes,
        updatedAt = updatedAt
    )

    private class FakeCloudDriveClient : CloudDriveClient {
        val readQueue = mutableListOf<CloudDriveResult<CloudDriveTextFile?>>()
        val uploadQueue = mutableListOf<CloudDriveResult<CloudDriveItem>>()
        val readPaths = mutableListOf<String>()
        val uploadedPaths = mutableListOf<String>()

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
            if (readQueue.isEmpty()) {
                return CloudDriveResult.Err(CloudDriveError.InvalidResponse("no read queued"))
            }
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
            if (uploadQueue.isEmpty()) {
                return CloudDriveResult.Err(CloudDriveError.InvalidResponse("no upload queued"))
            }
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

    @Test
    fun `正常上传写入哈希条目并刷新同步表`(): Unit = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = CloudHashMapStore("acc-1", tempFolder.newFolder())
            val client = FakeCloudDriveClient()
            client.readQueue.add(CloudDriveResult.Ok(null))
            val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)

            val ok = CloudHashMapUploadRecorder.recordUpload(
                context = context,
                accountId = "acc-1",
                remoteId = "remote-1",
                img = imageItem("img-1"),
                syncProvider = { _, _ -> sync },
                hashProvider = { _, _ -> "hash-a" },
                sizeProvider = { _, _ -> 123L },
                defaultAccountProvider = { _ -> null },
                now = { 1000L }
            )

            assertTrue(ok)
            val saved = store.snapshot().entries.getValue("remote-1")
            assertThat(saved.hash).isEqualTo("hash-a")
            assertThat(saved.sizeBytes).isEqualTo(123L)
            assertThat(saved.updatedAt).isEqualTo(1000L)
            assertThat(saved.hashKind).isEqualTo(CLOUD_HASH_KIND_PIXEL_SHA256_V1)
            assertTrue(sync.lastRefreshOk)
            assertThat(client.readPaths).containsExactly(CLOUD_HASH_MAP_PATH)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun `remoteId 空白时拒绝且不写表`(): Unit = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = CloudHashMapStore("acc-1", tempFolder.newFolder())
            val client = FakeCloudDriveClient()
            val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)

            assertFalse(
                CloudHashMapUploadRecorder.recordUpload(
                    context = context, accountId = "acc-1", remoteId = "", img = imageItem("i1"),
                    syncProvider = { _, _ -> sync }, hashProvider = { _, _ -> "hash-a" },
                    sizeProvider = { _, _ -> 1L }, defaultAccountProvider = { _ -> null }, now = { 1000L }
                )
            )
            assertFalse(
                CloudHashMapUploadRecorder.recordUpload(
                    context = context, accountId = "acc-1", remoteId = "   ", img = imageItem("i2"),
                    syncProvider = { _, _ -> sync }, hashProvider = { _, _ -> "hash-a" },
                    sizeProvider = { _, _ -> 1L }, defaultAccountProvider = { _ -> null }, now = { 1000L }
                )
            )
            assertThat(store.snapshot().entries).isEmpty()
            assertThat(client.readPaths).isEmpty()
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun `无账号时拒绝而默认账号可用时入表`(): Unit = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = CloudHashMapStore("acc-default", tempFolder.newFolder())
            val client = FakeCloudDriveClient()
            client.readQueue.add(CloudDriveResult.Ok(null))
            val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)
            val seenAccounts = mutableListOf<String>()
            val provider: (Context, String) -> CloudHashMapSync? = { _, acct ->
                seenAccounts.add(acct)
                sync
            }

            assertFalse(
                CloudHashMapUploadRecorder.recordUpload(
                    context = context, accountId = null, remoteId = "remote-1", img = imageItem("i1"),
                    syncProvider = provider, hashProvider = { _, _ -> "hash-a" },
                    sizeProvider = { _, _ -> 1L }, defaultAccountProvider = { _ -> null }, now = { 1000L }
                )
            )
            assertTrue(
                CloudHashMapUploadRecorder.recordUpload(
                    context = context, accountId = null, remoteId = "remote-1", img = imageItem("i1"),
                    syncProvider = provider, hashProvider = { _, _ -> "hash-a" },
                    sizeProvider = { _, _ -> 1L }, defaultAccountProvider = { _ -> "acc-default" },
                    now = { 1000L }
                )
            )
            assertThat(seenAccounts).containsExactly("acc-default")
            assertThat(store.snapshot().entries).containsKey("remote-1")
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun `hash 为 null 或空白时拒绝`(): Unit = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = CloudHashMapStore("acc-1", tempFolder.newFolder())
            val client = FakeCloudDriveClient()
            val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)

            assertFalse(
                CloudHashMapUploadRecorder.recordUpload(
                    context = context, accountId = "acc-1", remoteId = "r1", img = imageItem("i1"),
                    syncProvider = { _, _ -> sync }, hashProvider = { _, _ -> null },
                    sizeProvider = { _, _ -> 1L }, defaultAccountProvider = { _ -> null }, now = { 1000L }
                )
            )
            assertFalse(
                CloudHashMapUploadRecorder.recordUpload(
                    context = context, accountId = "acc-1", remoteId = "r2", img = imageItem("i2"),
                    syncProvider = { _, _ -> sync }, hashProvider = { _, _ -> "   " },
                    sizeProvider = { _, _ -> 1L }, defaultAccountProvider = { _ -> null }, now = { 1000L }
                )
            )
            assertThat(store.snapshot().entries).isEmpty()
            assertThat(client.readPaths).isEmpty()
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun `refresh 失败仍入表且 lastRefreshOk 为 false`(): Unit = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = CloudHashMapStore("acc-1", tempFolder.newFolder())
            val client = FakeCloudDriveClient()
            client.readQueue.add(CloudDriveResult.Err(CloudDriveError.Network("offline")))
            val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)

            assertTrue(
                CloudHashMapUploadRecorder.recordUpload(
                    context = context, accountId = "acc-1", remoteId = "remote-1", img = imageItem("i1"),
                    syncProvider = { _, _ -> sync }, hashProvider = { _, _ -> "hash-a" },
                    sizeProvider = { _, _ -> 123L }, defaultAccountProvider = { _ -> null }, now = { 1000L }
                )
            )
            assertThat(store.snapshot().entries).containsKey("remote-1")
            assertFalse(sync.lastRefreshOk)
            assertThat(client.uploadedPaths).isEmpty()
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun `lastRefreshOk 四态分别更新`(): Unit = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = CloudHashMapStore("acc-1", tempFolder.newFolder())
            val client = FakeCloudDriveClient()
            val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)
            assertFalse(sync.lastRefreshOk)

            client.readQueue.add(CloudDriveResult.Ok(null))
            sync.refreshFromCloud()
            assertTrue(sync.lastRefreshOk)

            val remote = CloudHashMap(entries = mapOf("remote-1" to entry("remote-hash", 100L)))
            client.readQueue.add(CloudDriveResult.Ok(CloudDriveTextFile(remote.toJson(), "rid-1", "etag-1")))
            sync.refreshFromCloud()
            assertTrue(sync.lastRefreshOk)

            client.readQueue.add(CloudDriveResult.Ok(CloudDriveTextFile("{broken-json", "rid-2", "etag-bad")))
            sync.refreshFromCloud()
            assertFalse(sync.lastRefreshOk)

            client.readQueue.add(CloudDriveResult.Err(CloudDriveError.Network("offline")))
            sync.refreshFromCloud()
            assertFalse(sync.lastRefreshOk)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun `enqueueUploadBatch 顺序处理两条`(): Unit = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = CloudHashMapStore("acc-batch", tempFolder.newFolder())
            val client = FakeCloudDriveClient()
            client.readQueue.add(CloudDriveResult.Ok(null))
            val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)
            val seen = CopyOnWriteArrayList<String>()
            val entries = listOf(
                Triple<String?, String, ImageItem>("acc-batch", "r1", imageItem("img-1")),
                Triple<String?, String, ImageItem>("acc-batch", "r2", imageItem("img-2"))
            )

            CloudHashMapUploadRecorder.enqueueUploadBatch(
                context = context,
                entries = entries,
                syncProvider = { _, _ -> sync },
                hashProvider = { _, img -> seen.add(img.id); "hash-${img.id}" },
                sizeProvider = { _, _ -> 10L },
                defaultAccountProvider = { _ -> null },
                now = { 2000L }
            )

            withTimeout(2_000L) {
                while (store.snapshot().entries.size < 2) delay(100L)
            }
            assertThat(store.snapshot().entries.getValue("r1").hash).isEqualTo("hash-img-1")
            assertThat(store.snapshot().entries.getValue("r2").hash).isEqualTo("hash-img-2")
            assertThat(seen.toList()).containsExactly("img-1", "img-2").inOrder()
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun `recordFileHash 成功写入文件哈希与字节数`(): Unit = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = CloudHashMapStore("acc-file", tempFolder.newFolder())
            val client = FakeCloudDriveClient()
            client.readQueue.add(CloudDriveResult.Ok(null))
            val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)
            val file = tempFolder.newFile("downloaded.jpg")
            file.writeBytes(ByteArray(55))

            val ok = CloudHashMapUploadRecorder.recordFileHash(
                context = context,
                accountId = "acc-file",
                remoteId = "remote-f",
                file = file,
                hashProvider = { _, _ -> "hash-f" },
                syncProvider = { _, _ -> sync },
                defaultAccountProvider = { _ -> null },
                now = { 3000L }
            )

            assertTrue(ok)
            val saved = store.snapshot().entries.getValue("remote-f")
            assertThat(saved.hash).isEqualTo("hash-f")
            assertThat(saved.sizeBytes).isEqualTo(55L)
            assertThat(saved.updatedAt).isEqualTo(3000L)
            assertThat(saved.hashKind).isEqualTo(CLOUD_HASH_KIND_PIXEL_SHA256_V1)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun `recordFileHash 哈希为空时不写表`(): Unit = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = CloudHashMapStore("acc-file", tempFolder.newFolder())
            val client = FakeCloudDriveClient()
            val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)
            val file = tempFolder.newFile("empty.jpg")
            file.writeBytes(ByteArray(10))

            assertFalse(
                CloudHashMapUploadRecorder.recordFileHash(
                    context = context,
                    accountId = "acc-file",
                    remoteId = "remote-f",
                    file = file,
                    hashProvider = { _, _ -> null },
                    syncProvider = { _, _ -> sync },
                    defaultAccountProvider = { _ -> null },
                    now = { 3000L }
                )
            )
            assertThat(store.snapshot().entries).isEmpty()
            assertThat(client.readPaths).isEmpty()
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun `enqueueFileHash 无条目时后台补录`(): Unit = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = CloudHashMapStore("acc-enq", tempFolder.newFolder())
            val client = FakeCloudDriveClient()
            client.readQueue.add(CloudDriveResult.Ok(null))
            client.readQueue.add(CloudDriveResult.Ok(null))
            val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)
            val file = tempFolder.newFile("enq.jpg")
            file.writeBytes(ByteArray(7))
            val calls = AtomicInteger(0)

            CloudHashMapUploadRecorder.enqueueFileHash(
                context = context,
                accountId = "acc-enq",
                remoteId = "remote-enq",
                file = file,
                hashProvider = { _, _ -> calls.incrementAndGet(); "hash-enq" },
                syncProvider = { _, _ -> sync },
                defaultAccountProvider = { _ -> null },
                now = { 4000L }
            )

            withTimeout(2_000L) {
                while (!store.snapshot().entries.containsKey("remote-enq")) delay(100L)
            }
            assertThat(calls.get()).isEqualTo(1)
            assertThat(store.snapshot().entries.getValue("remote-enq").hash).isEqualTo("hash-enq")
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun `enqueueFileHash 已有像素哈希时不重算`(): Unit = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val context: Context = ApplicationProvider.getApplicationContext()
            val store = CloudHashMapStore("acc-enq", tempFolder.newFolder())
            store.recordUpload("remote-enq", "hash-old", 7L, updatedAt = 100L)
            val client = FakeCloudDriveClient()
            val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)
            val file = tempFolder.newFile("enq2.jpg")
            file.writeBytes(ByteArray(7))
            val calls = AtomicInteger(0)

            CloudHashMapUploadRecorder.enqueueFileHash(
                context = context,
                accountId = "acc-enq",
                remoteId = "remote-enq",
                file = file,
                hashProvider = { _, _ -> calls.incrementAndGet(); "hash-new" },
                syncProvider = { _, _ -> sync },
                defaultAccountProvider = { _ -> null },
                now = { 4000L }
            )

            delay(300L)
            assertThat(calls.get()).isEqualTo(0)
            assertThat(store.snapshot().entries.getValue("remote-enq").hash).isEqualTo("hash-old")
            assertThat(client.readPaths).isEmpty()
        } finally {
            testScope.cancel()
        }
    }
}
