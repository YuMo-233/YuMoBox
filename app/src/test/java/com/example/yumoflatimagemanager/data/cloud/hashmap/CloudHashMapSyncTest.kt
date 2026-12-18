package com.example.yumoflatimagemanager.data.cloud.hashmap

import com.example.yumoflatimagemanager.sync.media.CloudDriveCapabilities
import com.example.yumoflatimagemanager.sync.media.CloudDriveClient
import com.example.yumoflatimagemanager.sync.media.CloudDriveError
import com.example.yumoflatimagemanager.sync.media.CloudDriveItem
import com.example.yumoflatimagemanager.sync.media.CloudDrivePage
import com.example.yumoflatimagemanager.sync.media.CloudDriveResult
import com.example.yumoflatimagemanager.sync.media.CloudDriveTextFile
import com.example.yumoflatimagemanager.sync.media.CloudDriveAlbumTree
import com.example.yumoflatimagemanager.sync.media.CloudDriveAccountInfo
import com.example.yumoflatimagemanager.sync.media.CloudDriveQuota
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.utils.SyncRoot
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Item 404 阶段 2c：CloudHashMapSync 读云合并、If-Match 上传、冲突重试与防抖 flush。 */
@RunWith(RobolectricTestRunner::class)
class CloudHashMapSyncTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun entry(hash: String, updatedAt: Long, sizeBytes: Long = 10L) = CloudHashMapEntry(
        hash = hash,
        hashKind = CLOUD_HASH_KIND_PIXEL_SHA256_V1,
        sizeBytes = sizeBytes,
        updatedAt = updatedAt
    )

    private fun remoteFile(map: CloudHashMap, eTag: String?) = CloudDriveTextFile(
        text = map.toJson(),
        remoteId = "remote-file-id",
        eTag = eTag
    )

    private fun okItem(eTag: String?) = CloudDriveResult.Ok(
        CloudDriveItem(
            id = "remote-file-id",
            name = "cloud-hash-map.json",
            isFolder = false,
            eTag = eTag
        )
    )

    private class FakeCloudDriveClient : CloudDriveClient {
        val readQueue = mutableListOf<CloudDriveResult<CloudDriveTextFile?>>()
        val uploadQueue = mutableListOf<CloudDriveResult<CloudDriveItem>>()
        val readPaths = mutableListOf<String>()
        val uploadedPaths = mutableListOf<String>()
        val uploadedBytes = mutableListOf<ByteArray>()
        val uploadedMimeTypes = mutableListOf<String?>()
        val uploadedIfMatches = mutableListOf<String?>()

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
            uploadedBytes.add(bytes)
            uploadedMimeTypes.add(mimeType)
            uploadedIfMatches.add(ifMatch)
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
    fun `refreshFromCloud 合并云端更新并记住 eTag 供 flush 带 If-Match`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        store.recordUpload("shared", "local-old", 10L, updatedAt = 100L)
        store.recordUpload("local-only", "local-only-hash", 11L, updatedAt = 50L)
        val client = FakeCloudDriveClient()
        val sync = CloudHashMapSync(store, client, this, debounceMillis = 20L)
        val remote = CloudHashMap(
            entries = mapOf(
                "shared" to entry("remote-new", 200L, 20L),
                "remote-only" to entry("remote-only-hash", 150L, 30L)
            )
        )
        client.readQueue.add(CloudDriveResult.Ok(remoteFile(remote, "etag-remote-1")))
        client.uploadQueue.add(okItem("etag-upload-1"))

        val merged = sync.refreshFromCloud()

        assertThat(merged.entries.getValue("shared").hash).isEqualTo("remote-new")
        assertThat(merged.entries).containsKey("local-only")
        assertThat(merged.entries).containsKey("remote-only")
        assertThat(CloudHashMapStore("acc", cacheDir).snapshot()).isEqualTo(merged)

        assertTrue(sync.flush())
        assertThat(client.uploadedPaths).containsExactly(CLOUD_HASH_MAP_PATH)
        assertThat(client.uploadedMimeTypes.single()).isEqualTo("application/json")
        assertThat(client.uploadedIfMatches.single()).isEqualTo("etag-remote-1")
        val uploaded = parseCloudHashMap(String(client.uploadedBytes.single(), Charsets.UTF_8))
        assertThat(uploaded).isEqualTo(merged)
    }

    @Test
    fun `refreshFromCloud 云上无索引 Ok(null) 时保持本地`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        store.recordUpload("local-1", "local-hash", 10L, updatedAt = 100L)
        val client = FakeCloudDriveClient()
        val sync = CloudHashMapSync(store, client, this, debounceMillis = 20L)
        client.readQueue.add(CloudDriveResult.Ok(null))

        val result = sync.refreshFromCloud()

        assertThat(result).isEqualTo(store.snapshot())
        assertThat(result.entries.getValue("local-1").hash).isEqualTo("local-hash")
        assertThat(client.readPaths).containsExactly(CLOUD_HASH_MAP_PATH)
        assertThat(client.uploadedPaths).isEmpty()
        assertTrue(sync.flush())
        assertThat(client.uploadedPaths).isEmpty()
    }

    @Test
    fun `refreshFromCloud 坏 JSON 或未知 version 时不合并也不推送`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        store.recordUpload("local-1", "local-hash", 10L, updatedAt = 100L)
        val client = FakeCloudDriveClient()
        val sync = CloudHashMapSync(store, client, this, debounceMillis = 20L)
        client.readQueue.add(
            CloudDriveResult.Ok(CloudDriveTextFile("{broken-json", "rid-1", "etag-bad"))
        )
        client.readQueue.add(
            CloudDriveResult.Ok(CloudDriveTextFile(CloudHashMap(version = 999).toJson(), "rid-2", "etag-v999"))
        )

        repeat(2) {
            val result = sync.refreshFromCloud()
            assertThat(result).isEqualTo(store.snapshot())
            assertThat(result.entries.getValue("local-1").hash).isEqualTo("local-hash")
        }
        assertThat(client.readPaths).hasSize(2)
        assertThat(client.uploadedPaths).isEmpty()
        assertThat(client.uploadedBytes).isEmpty()
        assertTrue(sync.flush())
        assertThat(client.uploadedPaths).isEmpty()
        assertThat(store.snapshot().entries.getValue("local-1").hash).isEqualTo("local-hash")
    }

    @Test
    fun `refreshFromCloud 云上 Err 时不抛且保持本地`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        store.recordUpload("local-1", "local-hash", 10L, updatedAt = 100L)
        val client = FakeCloudDriveClient()
        val sync = CloudHashMapSync(store, client, this, debounceMillis = 20L)
        val before = store.snapshot()
        client.readQueue.add(CloudDriveResult.Err(CloudDriveError.Network("offline")))

        val result = sync.refreshFromCloud()

        assertThat(result).isEqualTo(before)
        assertThat(store.snapshot()).isEqualTo(before)
        assertThat(client.uploadedPaths).isEmpty()
        assertTrue(sync.flush())
        assertThat(client.uploadedPaths).isEmpty()
    }

    @Test
    fun `recordUpload 后 flush 上传完整 JSON 且再 flush 不发请求`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        val client = FakeCloudDriveClient()
        val sync = CloudHashMapSync(store, client, this, debounceMillis = 20L, clock = { 900L })
        client.uploadQueue.add(okItem("etag-upload-1"))

        val recorded = sync.recordUpload("remote-1", "pixel-hash", 42L, updatedAt = 777L)
        assertThat(recorded.entries.getValue("remote-1").hash).isEqualTo("pixel-hash")
        assertThat(client.uploadedPaths).isEmpty()

        assertTrue(sync.flush())
        assertThat(client.uploadedPaths).containsExactly("${SyncRoot.ROOT_NAME}/cloud-hash-map.json")
        assertThat(CLOUD_HASH_MAP_PATH).isEqualTo("${SyncRoot.ROOT_NAME}/cloud-hash-map.json")
        assertThat(CLOUD_HASH_MAP_PATH).endsWith("/cloud-hash-map.json")
        assertThat(client.uploadedMimeTypes.single()).isEqualTo("application/json")
        assertThat(client.uploadedIfMatches.single()).isNull()
        val uploaded = parseCloudHashMap(String(client.uploadedBytes.single(), Charsets.UTF_8))
        assertThat(uploaded).isEqualTo(recorded)
        assertThat(uploaded.entries.getValue("remote-1").hashKind)
            .isEqualTo(CLOUD_HASH_KIND_PIXEL_SHA256_V1)
        assertThat(uploaded.entries.getValue("remote-1").sizeBytes).isEqualTo(42L)
        assertThat(uploaded.entries.getValue("remote-1").updatedAt).isEqualTo(777L)

        assertTrue(sync.flush())
        assertThat(client.uploadedPaths).hasSize(1)
        assertThat(client.uploadedBytes).hasSize(1)
    }

    @Test
    fun `markDeleted 置 dirty 并在 flush 时上传墓碑`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        store.recordUpload("remote-1", "hash-1", 10L, updatedAt = 100L)
        val client = FakeCloudDriveClient()
        val sync = CloudHashMapSync(store, client, this, debounceMillis = 20L)
        client.uploadQueue.add(okItem("etag-upload-delete"))

        val deleted = sync.markDeleted("remote-1", deletedAt = 500L)
        assertThat(deleted.entries).isEmpty()
        assertThat(deleted.tombstones.getValue("remote-1").deletedAt).isEqualTo(500L)
        assertThat(client.uploadedPaths).isEmpty()

        assertTrue(sync.flush())
        val uploaded = parseCloudHashMap(String(client.uploadedBytes.single(), Charsets.UTF_8))
        assertThat(uploaded).isEqualTo(deleted)
        assertThat(uploaded.tombstones.getValue("remote-1").deletedAt).isEqualTo(500L)
    }

    @Test
    fun `冲突时重读远端合并并用新 eTag 重试一次`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        val client = FakeCloudDriveClient()
        val sync = CloudHashMapSync(store, client, this, debounceMillis = 20L)
        sync.recordUpload("local-only", "local-only-hash", 11L, updatedAt = 50L)
        sync.recordUpload("shared", "local-old", 12L, updatedAt = 100L)
        val remote = CloudHashMap(
            entries = mapOf(
                "shared" to entry("remote-new", 200L, 20L),
                "remote-only" to entry("remote-only-hash", 150L, 30L)
            )
        )
        client.uploadQueue.add(CloudDriveResult.Err(CloudDriveError.Conflict("precondition")))
        client.uploadQueue.add(okItem("etag-upload-2"))
        client.readQueue.add(CloudDriveResult.Ok(remoteFile(remote, "etag-remote-2")))

        assertTrue(sync.flush())

        assertThat(client.uploadedPaths).hasSize(2)
        assertThat(client.readPaths).containsExactly(CLOUD_HASH_MAP_PATH)
        assertThat(client.uploadedIfMatches[0]).isNull()
        assertThat(client.uploadedIfMatches[1]).isEqualTo("etag-remote-2")
        val firstUpload = parseCloudHashMap(String(client.uploadedBytes[0], Charsets.UTF_8))
        assertThat(firstUpload.entries).containsKey("local-only")
        assertThat(firstUpload.entries.getValue("shared").hash).isEqualTo("local-old")
        val secondUpload = parseCloudHashMap(String(client.uploadedBytes[1], Charsets.UTF_8))
        assertThat(secondUpload.entries.getValue("shared").hash).isEqualTo("remote-new")
        assertThat(secondUpload.entries).containsKey("local-only")
        assertThat(secondUpload.entries).containsKey("remote-only")
        assertThat(store.snapshot()).isEqualTo(secondUpload)
        assertThat(CloudHashMapStore("acc", cacheDir).snapshot()).isEqualTo(secondUpload)

        assertTrue(sync.flush())
        assertThat(client.uploadedPaths).hasSize(2)
        assertThat(client.readPaths).hasSize(1)
    }

    @Test
    fun `冲突重试仍失败时返回 false 且保持 dirty 下次继续尝试`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        val client = FakeCloudDriveClient()
        val sync = CloudHashMapSync(store, client, this, debounceMillis = 20L)
        sync.recordUpload("local-1", "local-hash", 10L, updatedAt = 100L)
        val remote = CloudHashMap(entries = mapOf("remote-1" to entry("remote-hash", 200L, 20L)))
        client.uploadQueue.add(CloudDriveResult.Err(CloudDriveError.Conflict("conflict")))
        client.uploadQueue.add(CloudDriveResult.Err(CloudDriveError.Network("still down")))
        client.uploadQueue.add(okItem("etag-upload-3"))
        client.readQueue.add(CloudDriveResult.Ok(remoteFile(remote, "etag-remote-3")))

        assertFalse(sync.flush())

        assertThat(client.uploadedPaths).hasSize(2)
        assertThat(client.readPaths).hasSize(1)
        assertThat(client.uploadedIfMatches[1]).isEqualTo("etag-remote-3")
        val merged = store.snapshot()
        assertThat(merged.entries).containsKey("local-1")
        assertThat(merged.entries).containsKey("remote-1")

        assertTrue(sync.flush())
        assertThat(client.uploadedPaths).hasSize(3)
        assertThat(client.readPaths).hasSize(1)
        val secondAttempt = parseCloudHashMap(String(client.uploadedBytes[2], Charsets.UTF_8))
        assertThat(secondAttempt.entries).containsKey("local-1")
        assertThat(secondAttempt.entries).containsKey("remote-1")
    }

    @Test
    fun `冲突后重读解析失败返回 false 保持 dirty 且不二次上传`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        val client = FakeCloudDriveClient()
        val sync = CloudHashMapSync(store, client, this, debounceMillis = 20L)
        sync.recordUpload("local-1", "local-hash", 10L, updatedAt = 100L)
        client.uploadQueue.add(CloudDriveResult.Err(CloudDriveError.Conflict("conflict")))
        client.readQueue.add(
            CloudDriveResult.Ok(CloudDriveTextFile("{broken", "rid", "etag-bad"))
        )
        client.uploadQueue.add(okItem("etag-upload-4"))

        assertFalse(sync.flush())

        assertThat(client.uploadedPaths).hasSize(1)
        assertThat(client.readPaths).hasSize(1)
        assertTrue(sync.flush())
        assertThat(client.uploadedPaths).hasSize(2)
    }

    @Test
    fun `Http 409 与 412 视为冲突重试而 500 不重试`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        val client = FakeCloudDriveClient()
        val sync = CloudHashMapSync(store, client, this, debounceMillis = 20L)
        sync.recordUpload("local-1", "local-hash", 10L, updatedAt = 100L)
        val remote = CloudHashMap(entries = mapOf("remote-1" to entry("remote-hash", 200L, 20L)))
        client.uploadQueue.add(CloudDriveResult.Err(CloudDriveError.Http(409, "conflict", false)))
        client.readQueue.add(CloudDriveResult.Ok(remoteFile(remote, "etag-remote-409")))
        client.uploadQueue.add(okItem("etag-upload-409"))

        assertTrue(sync.flush())
        assertThat(client.uploadedPaths).hasSize(2)
        assertThat(client.readPaths).hasSize(1)
        assertThat(client.uploadedIfMatches[1]).isEqualTo("etag-remote-409")

        sync.recordUpload("local-2", "local-hash-2", 11L, updatedAt = 150L)
        client.uploadQueue.add(CloudDriveResult.Err(CloudDriveError.Http(412, "precondition", false)))
        client.readQueue.add(CloudDriveResult.Ok(remoteFile(remote, "etag-remote-412")))
        client.uploadQueue.add(okItem("etag-upload-412"))
        assertTrue(sync.flush())
        assertThat(client.uploadedPaths).hasSize(4)
        assertThat(client.uploadedIfMatches[3]).isEqualTo("etag-remote-412")

        sync.recordUpload("local-3", "local-hash-3", 12L, updatedAt = 250L)
        client.uploadQueue.add(CloudDriveResult.Err(CloudDriveError.Http(500, "server", true)))
        assertFalse(sync.flush())
        assertThat(client.uploadedPaths).hasSize(5)
        assertThat(client.readPaths).hasSize(2)
    }

    @Test
    fun `scheduleFlush 防抖窗口内返回同一 Job 且只上传一次`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        val client = FakeCloudDriveClient()
        client.uploadQueue.add(okItem("etag-upload-scheduled"))
        val sync = CloudHashMapSync(store, client, this, debounceMillis = 20L)
        sync.recordUpload("a", "hash-a", 1L, updatedAt = 10L)

        val first = sync.scheduleFlush()
        sync.recordUpload("b", "hash-b", 2L, updatedAt = 20L)
        val second = sync.scheduleFlush()

        assertSame(first, second)
        first.join()
        assertThat(client.uploadedPaths).hasSize(1)
        val uploaded = parseCloudHashMap(String(client.uploadedBytes.single(), Charsets.UTF_8))
        assertThat(uploaded.entries.keys).containsExactly("a", "b")
        assertThat(client.uploadedIfMatches.single()).isNull()

        val third = sync.scheduleFlush()
        assertNotSame(first, third)
        third.join()
        assertThat(client.uploadedPaths).hasSize(1)
    }

    @Test
    fun `reconcile 清单内的条目保留、清单外的变墓碑且返回变化 true`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        val client = FakeCloudDriveClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val sync = CloudHashMapSync(store, client, scope, debounceMillis = 60_000L)
        store.recordUpload("in", "h-in", 1L, updatedAt = 1L)
        store.recordUpload("out", "h-out", 2L, updatedAt = 2L)

        val changed = sync.reconcile(setOf("in"), now = 5_000L)

        assertThat(changed).isTrue()
        val snap = sync.snapshot()
        assertThat(snap.entries).containsKey("in")
        assertThat(snap.entries).doesNotContainKey("out")
        assertThat(snap.tombstones).containsKey("out")
        assertThat(snap.tombstones.getValue("out").deletedAt).isEqualTo(5_000L)
        // 已变墓碑不再重复写（reconcileWithListing 的幂等语义）
        assertFalse(sync.reconcile(setOf("in"), now = 6_000L))
        scope.cancel()
    }

    @Test
    fun `reconcile 清单与本地完全一致时返回 false 不触发上传`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        val client = FakeCloudDriveClient()
        val sync = CloudHashMapSync(store, client, this, debounceMillis = 60_000L)
        store.recordUpload("a", "h-a", 1L, updatedAt = 1L)

        val changed = sync.reconcile(setOf("a"), now = 1_000L)

        assertThat(changed).isFalse()
        assertThat(client.uploadedPaths).isEmpty()
    }

    @Test
    fun `compact 清掉超过保留期的墓碑并返回变化 true`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        val client = FakeCloudDriveClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val sync = CloudHashMapSync(store, client, scope, debounceMillis = 60_000L)
        val now = 1_000_000L
        store.markDeleted("old", deletedAt = now - 31L * 24 * 3600 * 1000)
        store.markDeleted("fresh", deletedAt = now - 5L * 24 * 3600 * 1000)
        store.recordUpload("keep", "h-keep", 1L, updatedAt = now)

        val changed = sync.compact(now = now)

        assertThat(changed).isTrue()
        val snap = sync.snapshot()
        assertThat(snap.tombstones).containsKey("fresh")
        assertThat(snap.tombstones).doesNotContainKey("old")
        assertThat(snap.entries).containsKey("keep")
        scope.cancel()
    }

    @Test
    fun `compact 没有过期墓碑时返回 false`(): Unit = runBlocking {
        val cacheDir = tempFolder.newFolder()
        val store = CloudHashMapStore("acc", cacheDir)
        val client = FakeCloudDriveClient()
        val sync = CloudHashMapSync(store, client, this, debounceMillis = 60_000L)
        store.recordUpload("a", "h-a", 1L, updatedAt = 1L)

        assertThat(sync.compact(now = 5_000L)).isFalse()
        assertThat(client.uploadedPaths).isEmpty()
    }
}