package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.auth.TokenOutcome
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.utils.SyncRoot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Item 377 阶段 4c：写入链路经 CloudDriveClient 路由、能力缺口显式报错。 */
@RunWith(RobolectricTestRunner::class)
class CloudDriveWriteWiringTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private class RecordingClient(
        private val upload: CloudDriveResult<CloudDriveItem> = CloudDriveResult.Ok(ITEM),
        private val patch: CloudDriveResult<CloudDriveItem> = CloudDriveResult.Ok(ITEM),
        private val albumItems: List<CloudDriveItem> = emptyList()
    ) : CloudDriveClient {
        companion object {
            val ITEM = CloudDriveItem(id = "remote1", name = "a.jpg", isFolder = false, eTag = "new-etag")
        }

        override val provider: CloudProvider = CloudProvider.ONEDRIVE
        override val capabilities = CloudDriveCapabilities(
            supportsDeltaSync = true,
            supportsContentHash = false,
            supportsVideoPreview = true,
            supportsPermanentDelete = false,
            supportsThumbnail = true,
            supportsFileTimePatch = true
        )

        val uploadedPaths = mutableListOf<String>()
        val uploadedBytes = mutableListOf<ByteArray>()
        val uploadedIfMatches = mutableListOf<String?>()
        val timePatches = mutableListOf<Triple<String, Long?, Long?>>()
        val ensuredFolders = mutableListOf<Pair<String, String>>()

        override suspend fun listChildren(
            folderPath: String, cursor: String?, limit: Int
        ): CloudDriveResult<CloudDrivePage> = CloudDriveResult.Ok(CloudDrivePage(albumItems))

        override suspend fun listAlbumTree(
            rootName: String, deltaCursor: String?
        ): CloudDriveResult<CloudDriveAlbumTree> = CloudDriveResult.Ok(CloudDriveAlbumTree(emptyList()))

        override suspend fun downloadFile(fileId: String, sink: File): CloudDriveResult<Unit> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun readTextFile(remotePath: String): CloudDriveResult<CloudDriveTextFile?> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun downloadThumbnail(fileId: String, size: String, sink: File): CloudDriveResult<Unit> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun getDownloadUrl(fileId: String): CloudDriveResult<String> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun ensureFolder(parentPath: String, name: String): CloudDriveResult<Unit> {
            ensuredFolders.add(parentPath to name)
            return CloudDriveResult.Ok(Unit)
        }

        override suspend fun uploadFile(
            remotePath: String, bytes: ByteArray, mimeType: String?, ifMatch: String?
        ): CloudDriveResult<CloudDriveItem> {
            uploadedPaths.add(remotePath)
            uploadedBytes.add(bytes)
            uploadedIfMatches.add(ifMatch)
            return upload
        }

        override suspend fun uploadLargeFile(
            remotePath: String, file: File, ifMatch: String?
        ): CloudDriveResult<CloudDriveItem> {
            uploadedPaths.add(remotePath)
            uploadedBytes.add(file.readBytes())
            uploadedIfMatches.add(ifMatch)
            return upload
        }

        override suspend fun rename(fileId: String, newName: String): CloudDriveResult<CloudDriveItem> =
            CloudDriveResult.Ok(ITEM)

        override suspend fun move(
            fileId: String, targetFolderId: String, newName: String?
        ): CloudDriveResult<CloudDriveItem> = CloudDriveResult.Ok(ITEM)

        override suspend fun delete(fileId: String, permanent: Boolean): CloudDriveResult<Unit> =
            CloudDriveResult.Ok(Unit)

        override suspend fun patchFileTime(
            fileId: String, createdMillis: Long?, modifiedMillis: Long?
        ): CloudDriveResult<CloudDriveItem> {
            timePatches.add(Triple(fileId, createdMillis, modifiedMillis))
            return patch
        }

        override suspend fun quota(): CloudDriveResult<CloudDriveQuota> =
            CloudDriveResult.Ok(CloudDriveQuota(0, 0))

        override suspend fun accountInfo(): CloudDriveResult<CloudDriveAccountInfo> =
            CloudDriveResult.Ok(CloudDriveAccountInfo(null, null, null))
    }

    @Test
    fun `forAccount 按账号服务商路由且无账号时兜底 OneDrive`() {
        val db = CloudStore.DB_NAME
        context.deleteDatabase(db)
        val store = CloudStore(context, db)
        try {
            assertTrue(store.insertAccount(CloudAccount(id = "od_1", provider = CloudProvider.ONEDRIVE, providerAccountId = "home1")))
            assertTrue(store.insertAccount(CloudAccount(id = "ali_1", provider = CloudProvider.ALIYUN, providerAccountId = "ali1")))
            assertTrue(CloudDriveClients.forAccount("od_1", context) is OneDriveCloudDriveClient)
            assertTrue(CloudDriveClients.forAccount("ali_1", context) is AliyunCloudDriveClient)
            // 空账号且库里有 OneDrive 默认账号 → 落默认账号，不误走旧单账号。
            assertTrue(CloudDriveClients.forAccount(null, context) is OneDriveCloudDriveClient)
        } finally {
            store.close()
            context.deleteDatabase(db)
        }
    }

    @Test
    fun `阿里云盘时间回写显式报能力缺口且不伪造成功`() = runBlocking {
        val tokens = object : CloudDriveTokenSource {
            override suspend fun accessToken(accountId: String): TokenOutcome = TokenOutcome.Success("t")
            override suspend fun refreshAccessToken(accountId: String, provider: CloudProvider): TokenOutcome =
                TokenOutcome.Success("t")
        }
        val client = AliyunCloudDriveClient(
            accountId = "ali_1",
            tokenSource = tokens,
            baseUrl = "http://127.0.0.1:1"
        )
        assertFalse(client.capabilities.supportsFileTimePatch)
        val single = client.patchFileTime("file-1", createdMillis = 100, modifiedMillis = 200)
        assertTrue(single is CloudDriveResult.Err)
        val err = (single as CloudDriveResult.Err).error
        assertTrue(err is CloudDriveError.Http)
        val httpErr = err as CloudDriveError.Http
        assertTrue(httpErr.statusCode == 0)
        assertFalse(httpErr.retryable)
        assertTrue(httpErr.message.contains("能力缺口"))
        val batch = client.patchFileTimesBatch(mapOf("file-1" to CloudDriveTimePatch(createdMillis = 100)))
        assertTrue(batch is CloudDriveResult.Err)
    }

    @Test
    fun `上传核心经注入客户端上传并回写拍摄与修改时间`() = runBlocking {
        val client = RecordingClient()
        val file = File(context.cacheDir, "cloud_write_${System.nanoTime()}.jpg")
        file.writeBytes(byteArrayOf(1, 2, 3, 4))
        val img = ImageItem(
            id = "img1",
            uri = Uri.fromFile(file),
            albumId = "旅行",
            name = "a.jpg",
            captureTime = 1000L,
            modifyTime = 2000L
        )
        val id = CloudMediaUploadCore.uploadMediaItem(
            context = context,
            accountId = "acc_1",
            root = SyncRoot.ROOT_NAME,
            albumName = "旅行",
            img = img,
            ifMatch = "etag-old",
            clientFactory = { _, _ -> client }
        )
        assertEquals("remote1", id)
        assertEquals("${SyncRoot.ROOT_NAME}/album/旅行/a.jpg", client.uploadedPaths.single())
        assertTrue(client.uploadedBytes.single().contentEquals(byteArrayOf(1, 2, 3, 4)))
        assertEquals("etag-old", client.uploadedIfMatches.single())
        assertEquals(listOf(Triple("remote1", 1000L, 2000L)), client.timePatches)
    }

    @Test
    fun `上传 412 冲突按云端为准返回空且不回写时间`() = runBlocking {
        val client = RecordingClient(
            upload = CloudDriveResult.Err(CloudDriveError.Http(412, "precondition failed", false))
        )
        val file = File(context.cacheDir, "cloud_write_412_${System.nanoTime()}.jpg")
        file.writeBytes(byteArrayOf(9, 9))
        val img = ImageItem(
            id = "img2",
            uri = Uri.fromFile(file),
            albumId = "旅行",
            name = "b.jpg",
            captureTime = 1000L
        )
        val id = CloudMediaUploadCore.uploadMediaItem(
            context = context,
            accountId = "acc_1",
            root = SyncRoot.ROOT_NAME,
            albumName = "旅行",
            img = img,
            ifMatch = "etag-old",
            clientFactory = { _, _ -> client }
        )
        assertNull(id)
        assertTrue(client.timePatches.isEmpty())
    }

    @Test
    fun `时间回写失败仍返回已上传 remoteId`() = runBlocking {
        val client = RecordingClient(
            patch = CloudDriveResult.Err(CloudDriveError.Http(0, "能力缺口", false))
        )
        val file = File(context.cacheDir, "cloud_write_patch_${System.nanoTime()}.jpg")
        file.writeBytes(byteArrayOf(7))
        val img = ImageItem(
            id = "img3",
            uri = Uri.fromFile(file),
            albumId = "旅行",
            name = "c.jpg",
            captureTime = 1234L
        )
        val id = CloudMediaUploadCore.uploadMediaItem(
            context = context,
            accountId = "acc_1",
            root = SyncRoot.ROOT_NAME,
            albumName = "旅行",
            img = img,
            clientFactory = { _, _ -> client }
        )
        assertEquals("remote1", id)
        assertEquals(1, client.timePatches.size)
    }

    @Test
    fun `默认确保相册目录按三层创建并返回目录 id`() = runBlocking {
        val folder = CloudDriveItem(id = "folder-trip", name = "旅行", isFolder = true)
        val client = RecordingClient(albumItems = listOf(folder))
        val r = client.ensureAlbumFolderId("旅行")
        assertTrue(r is CloudDriveResult.Ok)
        assertEquals("folder-trip", (r as CloudDriveResult.Ok<*>).value)
        val root = SyncRoot.ROOT_NAME
        assertEquals(listOf("" to root, root to "album", "$root/album" to "旅行"), client.ensuredFolders)
    }

    @Test
    fun `默认批量时间回写遇不可重试能力缺口整批透传错误`() = runBlocking {
        val client = RecordingClient(
            patch = CloudDriveResult.Err(CloudDriveError.Http(0, "能力缺口", false))
        )
        val r = client.patchFileTimesBatch(mapOf("id1" to CloudDriveTimePatch(createdMillis = 1L)))
        assertTrue(r is CloudDriveResult.Err)
        assertNotNull((r as CloudDriveResult.Err).error)
    }
}
