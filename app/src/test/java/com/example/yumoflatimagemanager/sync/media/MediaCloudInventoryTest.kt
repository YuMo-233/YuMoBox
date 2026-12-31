package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.MediaSyncStateFile
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudRef
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.media.LocalAlbumKey
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MediaCloudInventoryTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val a = CloudAccount("scope-a", CloudProvider.ONEDRIVE, "home-a")
    private val b = CloudAccount("scope-b", CloudProvider.ONEDRIVE, "home-b")
    private val folder = CloudDriveItem("drive", "旅行", true, childCount = 1)
    private val photo = CloudDriveItem("remote", "照片.jpg", false, eTag = "v1", parentId = folder.id)
    private val repository get() = MediaCloudRepository(context, MediaContentManager(context))

    @Before
    fun seedAccounts() {
        CloudStore(context).use { store ->
            assertThat(store.insertAccount(a)).isTrue()
            assertThat(store.insertAccount(b)).isTrue()
        }
    }

    private fun seed(account: CloudAccount, version: String = "v1") {
        val image = CachedCloudImage(photo.id, photo.name, eTag = version)
        val album = CachedCloudAlbum(folder.id, folder.name, 1, mutableListOf(image))
        val state = MediaSyncStateFile(
            albums = mutableMapOf(folder.id to album),
            downloadedLocations = mutableMapOf(photo.id to "file:///offline/照片.jpg"),
            deltaLink = "old", lastCloudScanAt = 101
        )
        assertThat(ConfigManager.writeMediaSyncState(state, account.id)).isTrue()
    }

    private suspend fun refresh(
        account: CloudAccount,
        list: (String?) -> CloudDriveResult<CloudDriveAlbumTree>
    ): Boolean = MediaCloudInventory.refresh(context, account.id) { provider, id ->
        assertThat(provider).isEqualTo(account.provider)
        assertThat(id).isEqualTo(account.id)
        object : CloudDriveClient by CloudDriveClients.forProvider(provider, id) {
            override suspend fun listAlbumTree(rootName: String, deltaCursor: String?) = list(deltaCursor)
        }
    }

    @Test
    fun `断网和失效续链后的缺页均不改变上次清单及本机副本`() = runBlocking<Unit> {
        seed(a)
        val original = ConfigManager.readMediaSyncState(a.id)
        assertThat(refresh(a) { CloudDriveResult.Err(CloudDriveError.Network("断网")) }).isFalse()
        assertThat(refresh(a) { CloudDriveResult.Ok(CloudDriveAlbumTree(listOf(photo.copy(deleted = true)))) }).isFalse()
        val requests = mutableListOf<String?>()
        val result = refresh(a) { cursor ->
            requests.add(cursor)
            if (cursor != null) CloudDriveResult.Err(CloudDriveError.Http(410, "过期", false))
            else CloudDriveResult.Ok(CloudDriveAlbumTree(listOf(folder), "incomplete"))
        }
        assertThat(requests).containsExactly("old", null).inOrder()
        assertThat(result).isFalse()
        assertThat(ConfigManager.readMediaSyncState(a.id)).isEqualTo(original)
    }

    @Test
    fun `刷新中有新上传或账号登出时旧响应不能覆盖分片`() = runBlocking<Unit> {
        seed(a)
        val stale = CloudDriveResult.Ok(CloudDriveAlbumTree(listOf(photo.copy(deleted = true)), "stale"))
        assertThat(refresh(a) {
            seed(a, "new")
            stale
        }).isFalse()
        assertThat(refresh(a) {
            CloudStore(context).use { it.updateAccountStatus(a.id, CloudAccountStatus.REMOVED) }
            stale
        }).isFalse()
        val state = ConfigManager.peekMediaSyncStateRoot().accounts.getValue("${a.provider.wire}:${a.providerAccountId}")
        assertThat(state.albums.getValue(folder.id).images.single().eTag).isEqualTo("new")
        assertThat(state.deltaLink).isEqualTo("old")
        assertThat(repository.prepareCachedForProbe().first).isEmpty()
    }

    @Test
    fun `同名同目录同文件的两账号独立出图且改名不排本机改名任务`() = runBlocking<Unit> {
        seed(a)
        seed(b, "v2")
        assertThat(refresh(a) { cursor ->
            assertThat(cursor).isEqualTo("old")
            CloudDriveResult.Ok(CloudDriveAlbumTree(listOf(folder.copy(name = "新名")), "new"))
        }).isTrue()
        val state = ConfigManager.readMediaSyncState(a.id)
        assertThat(state.pendingRenames).isEmpty()
        assertThat(state.deltaLink).isEqualTo("new")
        assertThat(ConfigManager.readMediaSyncState(b.id).deltaLink).isEqualTo("old")
        val (cards, images) = repository.prepareCachedForProbe()
        assertThat(cards.map { it.name }).containsExactly("新名", "旅行")
        val first = CloudRef(a.provider, a.id, photo.id)
        val second = first.copy(accountId = b.id)
        val items = images.values.map { it.single() }
        assertThat(items.map { CloudUri.parse(it.uri) }).containsExactly(first, second)
        assertThat(items.map { it.id }.distinct()).hasSize(2)
        for (card in cards) assertThat(images.getValue(card.id).single().albumId).isEqualTo(card.id)
        assertThat(CloudThumbIndex.eTagOf(first)).isEqualTo("v1")
        assertThat(CloudThumbIndex.eTagOf(second)).isEqualTo("v2")
        assertThat(CloudThumbCache.file(context, first, "")).isNotEqualTo(CloudThumbCache.file(context, second, ""))
        assertThat(CloudThumbCache.originalFile(context, first)).isNotEqualTo(CloudThumbCache.originalFile(context, second))
    }

    @Test
    fun `迟到清单不复活删除或解除接入的成员但同名新图可以显示`() = runBlocking<Unit> {
        seed(a)
        seed(b)
        assertThat(refresh(a) {
            assertThat(CloudRemovalLedger.requestDelete(a.id, folder.id, mapOf(photo.id to "v1"))).isTrue()
            assertThat(CloudRemovalLedger.confirmDeleted(a.id, folder.id, photo.id, "v1")).isTrue()
            CloudDriveResult.Ok(CloudDriveAlbumTree(listOf(photo, photo.copy(id = "new")), "next"))
        }).isTrue()
        assertThat(refresh(b) {
            assertThat(CloudAlbumBindings.detach(b.id, folder.id)).isTrue()
            CloudDriveResult.Ok(CloudDriveAlbumTree(listOf(photo), "next"))
        }).isTrue()
        val (cards, images) = repository.prepareCachedForProbe()
        assertThat(cards).hasSize(1)
        assertThat(images.values.single().single().remoteId).isEqualTo("new")
        assertThat(ConfigManager.readMediaSyncState(b.id).albums).isEmpty()
    }

    @Test
    fun `只剩文档不出卡且后续单文件增量仍能找到目录`() = runBlocking<Unit> {
        val document = photo.copy(name = "行程.pdf", id = "doc", mimeType = "application/pdf")
        assertThat(refresh(a) { CloudDriveResult.Ok(CloudDriveAlbumTree(listOf(folder, document), "first")) }).isTrue()
        assertThat(repository.prepareCachedForProbe().first).isEmpty()
        assertThat(refresh(a) { cursor ->
            assertThat(cursor).isEqualTo("first")
            CloudDriveResult.Ok(CloudDriveAlbumTree(listOf(photo), "second"))
        }).isTrue()
        val card = repository.prepareCachedForProbe().first.single()
        assertThat(card.count).isEqualTo(1)
        assertThat(card.cloudDriveId).isEqualTo(folder.id)
    }

    @Test
    fun `待重试删除保留操作入口但已确认删除的缓存立即消失`() = runBlocking<Unit> {
        seed(a)
        assertThat(CloudRemovalLedger.requestDelete(a.id, folder.id, mapOf(photo.id to "v1"))).isTrue()
        assertThat(CloudRemovalLedger.isDeleting(a.id, folder.id, photo.id)).isTrue()
        assertThat(repository.prepareCachedForProbe().second.values.single().single().remoteId).isEqualTo(photo.id)
        assertThat(CloudRemovalLedger.confirmDeleted(a.id, folder.id, photo.id, "v1")).isTrue()
        assertThat(repository.prepareCachedForProbe().first).isEmpty()
    }

    @Test
    fun `相同远端编号更换落点时不能拿上个账号的路径或同名文件去重`() = runBlocking<Unit> {
        val dir = File(context.filesDir, "另一目录").apply { mkdirs() }
        val file = File(dir, photo.name).apply { writeText("test") }
        val other = File(context.filesDir, photo.name)
        suspend fun live(location: File): Set<String> = DownloadLedgerCache.liveDownloadedRemoteIdsCached(
            context, mapOf(photo.id to Uri.fromFile(location).toString())
        ) { Uri.parse(it).path }
        assertThat(live(file)).containsExactly(photo.id)
        assertThat(live(other)).isEmpty()
        assertThat(live(file)).containsExactly(photo.id)
    }

    @Test
    fun `本机绑定和下载位置只影响同账号的占位并保留云卡元数据`() = runBlocking<Unit> {
        seed(a)
        seed(b)
        val directory = File(context.filesDir, "本机原名").apply { mkdirs() }
        val local = LocalAlbumKey.idFor(directory)
        assertThat(CloudAlbumBindings.bind(a.id, folder.id, local)).isTrue()
        val key = checkNotNull(CloudAlbumBindings.lookup(a.id, folder.id)).cloudAlbumId
        val initial = repository.prepareCachedForProbe()
        assertThat(initial.second.getValue(key).single().albumId).isEqualTo(local)
        val file = File(directory, photo.name).apply { writeText("test") }
        assertThat(ConfigManager.updateMediaSyncState(a.id) {
            it.downloadedLocations[photo.id] = Uri.fromFile(file).toString()
        }).isTrue()
        val (cards, images) = repository.prepareCachedForProbe()
        assertThat(cards).hasSize(2)
        assertThat(cards.single { it.id == key }.localAlbumId).isEqualTo(local)
        assertThat(images.getValue(key)).isEmpty()
        assertThat(CloudUri.parse(images.values.flatten().single().uri)?.accountId).isEqualTo(b.id)
    }
}
