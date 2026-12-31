package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.MediaSyncStateFile
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.media.LocalAlbumKey
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class CloudTransferSafetyTest {
    @get:Rule val storage = TempExternalStorageRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    // 云端副本证据和删除意图保存在应用内部，按本例的账号区分。
    private val account by lazy {
        val key = storage.folder.root.name
        CloudAccount("transfer-$key", CloudProvider.ONEDRIVE, "home-$key")
    }
    private val image = CachedCloudImage("remote", "图 1.jpg", size = 4, eTag = "version-one")
    private val album = CachedCloudAlbum("drive", "旅行", 1, mutableListOf(image))
    private val photo = CloudDriveItem(image.remoteId, image.name, false, 4, eTag = image.eTag,
        parentId = album.cloudDriveId, mimeType = "image/jpeg")
    private val client get() = CloudDriveClients.forProvider(account.provider, account.id)
    private val original by lazy { storage.folder.newFolder("Pictures", "本机相册").absoluteFile }
    private val localId get() = LocalAlbumKey.idFor(original)

    @Before fun prepare() {
        ConfigManager.clearCache()
        ConfigManager.createConfigDirectory()
    }

    @After fun reset() {
        ConfigManager.clearCache()
    }

    private fun seed() {
        CloudStore(context).use { assertThat(it.insertAccount(account)).isTrue() }
        val state = MediaSyncStateFile(albums = mutableMapOf(album.cloudDriveId to album))
        assertThat(ConfigManager.writeMediaSyncState(state, account.id)).isTrue()
        assertThat(CloudAlbumBindings.bind(account.id, album.cloudDriveId, localId)).isTrue()
    }

    private suspend fun upload(afterSent: (File) -> Unit): BoundCloudUpload.Receipt? {
        seed()
        val source = File(original, image.name).apply { writeText("abcd") }
        val local = ImageItem("local", Uri.fromFile(source), albumId = localId, name = image.name, size = 4)
        var sent = 0
        val fake = object : CloudDriveClient by client {
            override suspend fun uploadIntoFolder(
                folderId: String, name: String, source: File
            ): CloudDriveResult<CloudDriveItem> {
                sent++
                assertThat(folderId).isEqualTo(album.cloudDriveId)
                assertThat(source.readText()).isEqualTo("abcd")
                assertThat(source.toPath().startsWith(original.toPath())).isFalse()
                return CloudDriveResult.Ok(photo)
            }
            override suspend fun itemById(fileId: String): CloudDriveResult<CloudDriveItem> {
                afterSent(source)
                return CloudDriveResult.Ok(photo)
            }
        }
        val receipt = BoundCloudUpload.send(
            context, fake, checkNotNull(CloudAlbumBindings.find(localId)), local, CloudTransferGuard.snapshot()
        )
        assertThat(sent).isEqualTo(1)
        return receipt
    }

    @Test
    fun `云端确认时本机刚隐藏则关联到移动后文件且只上传一次`() = runBlocking<Unit> {
        val receipt = upload { source ->
            assertThat(ConfigManager.updateSecurityConfig { it.copy(
                privateAlbumIds = listOf(localId), isSecureModeEnabled = true
            ) }).isTrue()
            val hidden = SecureModeManager.ensurePrivateAlbumDir(context, localId)
            Files.move(source.toPath(), File(hidden, source.name).toPath())
        }
        val file = checkNotNull(receipt).file
        assertThat(file.parentFile).isEqualTo(SecureModeManager.resolvePrivateAlbumDir(context, localId))
        assertThat(ConfigManager.readMediaSyncState(account.id).downloadedLocations[photo.id])
            .isEqualTo(Uri.fromFile(file).toString())
    }

    @Test
    fun `上传后源版本变化则不登记旧关联`() = runBlocking<Unit> {
        assertThat(upload { it.writeText("变更内容") }).isNull()
        assertThat(ConfigManager.readMediaSyncState(account.id).downloadedLocations).isEmpty()
    }

    @Test
    fun `上传后明确删源则用实际上传身份登记待删除项`() = runBlocking<Unit> {
        val receipt = upload { file ->
            val identity = checkNotNull(CloudRemovalLedger.fileIdentity(file))
            assertThat(CloudRemovalLedger.requestDelete(account.id, album.cloudDriveId, emptyMap(), setOf(identity))).isTrue()
            file.delete()
        }
        assertThat(receipt).isNull()
        assertThat(CloudRemovalLedger.pendingVersion(account.id, album.cloudDriveId, photo.id)).isEqualTo(photo.eTag)
        assertThat(ConfigManager.readMediaSyncState(account.id).downloadedLocations).isEmpty()
    }

    private suspend fun download(
        details: CloudDriveItem = photo, afterBytes: (File) -> Unit
    ): CloudMediaDownloadCore.Result = CloudMediaDownloadCore.downloadCached(
        context, "token", account.id, album, image, CloudMediaDownloadCore.DownloadPolicy.SKIP_IF_EXISTS,
        CloudTransferGuard.snapshot()
    ) { _, _ ->
        object : CloudDriveClient by client {
            override suspend fun downloadFile(fileId: String, sink: File): CloudDriveResult<Unit> {
                sink.writeText("abcd")
                afterBytes(sink)
                return CloudDriveResult.Ok(Unit)
            }
            override suspend fun itemById(fileId: String) = CloudDriveResult.Ok(details)
        }
    }

    @Test
    fun `临近落位开启私密只写隐藏位置并保留本机关联`() = runBlocking<Unit> {
        seed()
        val result = download { staged ->
            assertThat(staged.toPath().startsWith(original.toPath())).isFalse()
            assertThat(File(original, image.name).exists()).isFalse()
            assertThat(ConfigManager.updateSecurityConfig { it.copy(
                privateAlbumIds = listOf(localId), isSecureModeEnabled = true
            ) }).isTrue()
        }
        assertThat(result).isInstanceOf(CloudMediaDownloadCore.Result.Ok::class.java)
        val sink = (result as CloudMediaDownloadCore.Result.Ok).sink
        assertThat(sink.parentFile).isEqualTo(SecureModeManager.resolvePrivateAlbumDir(context, localId))
        assertThat(File(original, image.name).exists()).isFalse()
        assertThat(sink.readText()).isEqualTo("abcd")
        assertThat(CloudReplicaVersions.matches(account.id, album.cloudDriveId, image.remoteId, image.eTag, sink)).isTrue()
        assertThat(ConfigManager.readMediaSyncState(account.id).downloadedLocations[image.remoteId])
            .isEqualTo(Uri.fromFile(sink).toString())
    }

    @Test
    fun `释放使在途下载失效且不能删除同时出现的同名新图`() = runBlocking<Unit> {
        seed()
        var staged: File? = null
        val originalPhoto = File(original, image.name)
        val result = download { file ->
            staged = file
            originalPhoto.writeText("新图")
            CloudTransferGuard.invalidate(account.id, setOf(image.remoteId))
        }
        assertThat(result).isInstanceOf(CloudMediaDownloadCore.Result.Failed::class.java)
        assertThat(checkNotNull(staged).exists()).isFalse()
        assertThat(originalPhoto.readText()).isEqualTo("新图")
        assertThat(ConfigManager.readMediaSyncState(account.id).downloadedLocations).isEmpty()
    }

    @Test
    fun `变更版本或换父目录不能落地`() = runBlocking<Unit> {
        seed()
        val variants = listOf(photo.copy(eTag = "new"), photo.copy(parentId = "other"), photo.copy(deleted = true))
        for (item in variants) {
            var entered = false
            val result = download(item) { entered = true }
            assertThat(entered).isTrue()
            assertThat(result).isInstanceOf(CloudMediaDownloadCore.Result.Failed::class.java)
            assertThat(File(original, image.name).exists()).isFalse()
        }
    }

    @Test
    fun `同一远端文件号分账号失效且后续新请求可继续`() {
        val old = CloudTransferGuard.snapshot()
        CloudTransferGuard.invalidate("a", listOf("r"))
        assertThat(CloudTransferGuard.commit("a", "r", old) { "stale" }).isNull()
        assertThat(CloudTransferGuard.commit("b", "r", old) { "ok" }).isEqualTo("ok")
        assertThat(CloudTransferGuard.isCurrent("a", "next", old)).isTrue()
        assertThat(CloudTransferGuard.isCurrent("a", "r", CloudTransferGuard.snapshot())).isTrue()
    }

    @Test
    fun `同册分批移动和反转保留关联但不覆盖迟到的新地址`() {
        seed()
        val hidden = SecureModeManager.ensurePrivateAlbumDir(context, localId)
        val files = List(3) { i -> File(original, "$i.jpg").apply { writeText("picture-$i") } }
        files.forEachIndexed { index, file ->
            val id = "r$index"
            assertThat(CloudReplicaVersions.record(account.id, album.cloudDriveId, id, "ver", file,
                CloudReplicaVersions.digest(file))).isTrue()
            assertThat(CloudTagLinker.recordLocation(account.id, id, file)).isTrue()
        }
        val task = CloudTagLinker.AlbumRelocation(context, localId)
        fun move(file: File, dest: File) {
            Files.move(file.toPath(), dest.toPath())
            task.relocate(file.parentFile!!, dest.parentFile!!, mapOf(file.name to dest.name))
        }
        val first = File(hidden, "0 (1).jpg")
        val second = File(hidden, "1.jpg")
        val newer = File(original, "new.jpg")
        move(files[0], first)
        move(files[1], second)
        assertThat(CloudTagLinker.recordLocation(account.id, "r2", newer)).isTrue()
        move(files[2], File(hidden, "2.jpg"))
        move(first, files[0])
        val mapped = ConfigManager.readMediaSyncState(account.id).downloadedLocations
        assertThat(mapped["r0"]).isEqualTo(Uri.fromFile(files[0]).toString())
        assertThat(mapped["r1"]).isEqualTo(Uri.fromFile(second).toString())
        assertThat(mapped["r2"]).isEqualTo(Uri.fromFile(newer).toString())
    }

    @Test
    fun `路径变更仅限明确本层且不接受逃逸文件名`() {
        val from = File(context.cacheDir, "旅行")
        val to = File(context.cacheDir, ".旅行")
        val old = File(from, "a.jpg")
        assertThat(CloudTagLinker.relocatedFile(old, from, to, emptyMap())).isEqualTo(File(to, "a.jpg"))
        assertThat(CloudTagLinker.relocatedFile(old, from, to, mapOf("a.jpg" to "b.jpg"))).isEqualTo(File(to, "b.jpg"))
        assertThat(CloudTagLinker.relocatedFile(File(from, "北京/a.jpg"), from, to, emptyMap())).isNull()
        assertThat(CloudTagLinker.relocatedFile(old, from, to, mapOf("b.jpg" to "b.jpg"))).isNull()
        for (unsafe in listOf("../other.jpg", "a/b.jpg", ".nomedia", "x\\y.jpg", "")) {
            assertThat(CloudTagLinker.relocatedFile(old, from, to, mapOf("a.jpg" to unsafe))).isNull()
        }
    }

    @Test
    fun `同名相册只认新建目录返回的身份`() = runBlocking<Unit> {
        val names = mutableListOf<String>()
        val fake = object : CloudDriveClient by client {
            override suspend fun createAlbum(name: String): CloudDriveResult<String> {
                names.add(name)
                return if (name == "旅行") CloudDriveResult.Err(CloudDriveError.Conflict("已有"))
                    else CloudDriveResult.Ok("new-id")
            }
        }
        assertThat(createDistinctAlbum(fake, "旅行")).isEqualTo("new-id")
        assertThat(names).containsExactly("旅行", "旅行 (1)").inOrder()
    }

    @Test
    fun `隔离临时文件且拒绝替换零字节占位`() = runBlocking<Unit> {
        val cache = storage.folder.newFolder("cache")
        val existing = File(cache, "existing.jpg").apply { createNewFile() }
        var path: File? = null
        val error = runCatching {
            CloudMediaDownloadCore.withTemporaryFile(cache, "a.jpg") { temp ->
                path = temp
                temp.writeText("payload")
                CloudMediaDownloadCore.publish(temp, existing)
            }
        }.exceptionOrNull()
        assertThat(error).isInstanceOf(IOException::class.java)
        assertThat(existing.exists()).isTrue()
        assertThat(existing.length()).isEqualTo(0)
        assertThat(checkNotNull(path).parentFile!!.exists()).isFalse()
    }

    @Test
    fun `同卷改名保持版本证据但篡改内容即使时间大小相同也不能释放`() {
        val first = storage.folder.newFile("before.jpg").apply { writeText("abcd") }
        val moved = File(storage.folder.root, "after.jpg")
        val digest = CloudReplicaVersions.digest(first)
        assertThat(CloudReplicaVersions.record("a", "d", "r", "v1", first, digest)).isTrue()
        Files.move(first.toPath(), moved.toPath())
        assertThat(CloudReplicaVersions.matches("a", "d", "r", "v1", moved)).isTrue()
        assertThat(CloudReplicaVersions.matches("a", "d", "r", "v2", moved)).isFalse()
        assertThat(CloudReplicaVersions.matches("other", "d", "r", "v1", moved)).isFalse()
        assertThat(CloudReplicaVersions.matches("a", "d", "r", "", moved)).isFalse()
        val time = Files.getLastModifiedTime(moved.toPath())
        moved.writeText("dcba")
        Files.setLastModifiedTime(moved.toPath(), time)
        assertThat(CloudReplicaVersions.sameFile("a", "d", "r", moved)).isTrue()
        assertThat(CloudReplicaVersions.matches("a", "d", "r", "v1", moved)).isFalse()
    }
}
