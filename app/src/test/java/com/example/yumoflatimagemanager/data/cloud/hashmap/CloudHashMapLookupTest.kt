package com.example.yumoflatimagemanager.data.cloud.hashmap

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.CloudUri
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
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Item 404 阶段 2e：云图标签路径只读本地哈希映射表取哈希。 */
@RunWith(RobolectricTestRunner::class)
class CloudHashMapLookupTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        testScope.cancel()
    }

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private class FakeCloudDriveClient : CloudDriveClient {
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
            return CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))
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
            return CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))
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
    fun `旧格式 URI 归默认账号命中 hash`() {
        val dir = tempFolder.newFolder()
        val client = FakeCloudDriveClient()
        val store = CloudHashMapStore(CloudUri.DEFAULT_ONEDRIVE_ACCOUNT_ID, dir)
        store.recordUpload("rid1", "hash-1", 10L)
        val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)

        val hash = CloudHashMapLookup.pixelHashForCloudUri(
            context = context(),
            mediaPath = "yumocloud://rid1",
            syncProvider = { _, acct -> if (acct == CloudUri.DEFAULT_ONEDRIVE_ACCOUNT_ID) sync else null }
        )

        assertThat(hash).isEqualTo("hash-1")
        assertThat(client.readPaths).isEmpty()
        assertThat(client.uploadedPaths).isEmpty()
    }

    @Test
    fun `新格式 URI 命中对应账号 hash`() {
        val dir = tempFolder.newFolder()
        val client = FakeCloudDriveClient()
        val store = CloudHashMapStore("accA", dir)
        store.recordUpload("rid2", "hash-2", 20L)
        val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)

        val hash = CloudHashMapLookup.pixelHashForCloudUri(
            context = context(),
            mediaPath = "yumocloud://onedrive/accA/rid2",
            syncProvider = { _, acct -> if (acct == "accA") sync else null }
        )

        assertThat(hash).isEqualTo("hash-2")
        assertThat(client.readPaths).isEmpty()
        assertThat(client.uploadedPaths).isEmpty()
    }

    @Test
    fun `hashKind 非 pixel-sha256-v1 返回 null`() {
        val dir = tempFolder.newFolder()
        val json = CloudHashMap(
            entries = mapOf(
                "rid3" to CloudHashMapEntry(
                    hash = "hash-3",
                    hashKind = "file-md5",
                    sizeBytes = 30L,
                    updatedAt = 1L
                )
            )
        ).toJson()
        File(dir, "accA.json").writeText(json)
        val client = FakeCloudDriveClient()
        val store = CloudHashMapStore("accA", dir)
        val sync = CloudHashMapSync(store, client, testScope, debounceMillis = 60_000L)

        val hash = CloudHashMapLookup.pixelHashForCloudUri(
            context = context(),
            mediaPath = "yumocloud://onedrive/accA/rid3",
            syncProvider = { _, acct -> if (acct == "accA") sync else null }
        )

        assertThat(hash).isNull()
        assertThat(client.readPaths).isEmpty()
    }

    @Test
    fun `映射表无该 remoteId 返回 null`() {
        val dir = tempFolder.newFolder()
        val store = CloudHashMapStore(CloudUri.DEFAULT_ONEDRIVE_ACCOUNT_ID, dir)
        store.recordUpload("rid1", "hash-1", 10L)
        val sync = CloudHashMapSync(store, FakeCloudDriveClient(), testScope, debounceMillis = 60_000L)

        val hash = CloudHashMapLookup.pixelHashForCloudUri(
            context = context(),
            mediaPath = "yumocloud://missing",
            syncProvider = { _, _ -> sync }
        )

        assertThat(hash).isNull()
    }

    @Test
    fun `非云图 URI 返回 null 且不查表`() {
        var called = false
        val provider: (Context, String) -> CloudHashMapSync? = { _, _ ->
            called = true
            null
        }

        assertThat(CloudHashMapLookup.pixelHashForCloudUri(context(), "file:///tmp/a.jpg", provider)).isNull()
        assertThat(CloudHashMapLookup.pixelHashForCloudUri(context(), "content://media/external/images/media/1", provider)).isNull()
        assertThat(called).isFalse()
    }

    @Test
    fun `syncProvider 返回 null 返回 null`() {
        val hash = CloudHashMapLookup.pixelHashForCloudUri(
            context = context(),
            mediaPath = "yumocloud://rid1",
            syncProvider = { _, _ -> null }
        )

        assertThat(hash).isNull()
    }

    @Test
    fun `entry hash 空白返回 null`() {
        val dir = tempFolder.newFolder()
        val store = CloudHashMapStore(CloudUri.DEFAULT_ONEDRIVE_ACCOUNT_ID, dir)
        store.recordUpload("rid4", "   ", 10L)
        val sync = CloudHashMapSync(store, FakeCloudDriveClient(), testScope, debounceMillis = 60_000L)

        val hash = CloudHashMapLookup.pixelHashForCloudUri(
            context = context(),
            mediaPath = "yumocloud://rid4",
            syncProvider = { _, _ -> sync }
        )

        assertThat(hash).isNull()
    }
}
