package com.example.yumoflatimagemanager.media

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 云相册并入主页列表：setCloudContent 后主页相册列表含云相册，相册详情可取其云图。
 * 对应 ADR 0031 的"主页相册列表 = 本地相册 ∪ 云端 album/ 目录"。
 */
@RunWith(RobolectricTestRunner::class)
class CloudAlbumMergeTest {

    @get:org.junit.Rule val storage = com.example.yumoflatimagemanager.testutil.TempExternalStorageRule()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun localId(name: String) = LocalAlbumKey.idFor(java.io.File(storage.folder.root, name))

    private fun cloudImage(id: String, album: String) = ImageItem(
        id = "cloud_$id",
        uri = CloudUri.of(id),
        albumId = album,
        cloudState = CloudState.CLOUD_ONLY,
        remoteId = id
    )

    @Test
    fun `setCloudContent 把云相册并入 albums`() {
        val mcm = MediaContentManager(context)
        val albumId = "cloud_F1"
        val album = Album(
            id = albumId, name = "旅行", coverImage = 0, count = 2,
            type = AlbumType.CLOUD, cloudDriveId = "F1"
        )
        mcm.setCloudContent(listOf(album), mapOf(albumId to listOf(cloudImage("I1", "旅行"))))

        assertTrue(mcm.cloudAlbums.any { it.id == albumId })
        assertTrue(mcm.albums.any { it.id == albumId && it.type == AlbumType.CLOUD })
    }

    @Test
    fun `getImagesByAlbumId 返回云图`() {
        val mcm = MediaContentManager(context)
        val albumId = "cloud_F1"
        val album = Album(
            id = albumId, name = "旅行", coverImage = 0, count = 2,
            type = AlbumType.CLOUD, cloudDriveId = "F1"
        )
        mcm.setCloudContent(
            listOf(album),
            mapOf(albumId to listOf(cloudImage("I1", "旅行"), cloudImage("I2", "旅行")))
        )

        val images = mcm.getImagesByAlbumId(albumId, SortConfig())
        assertEquals(2, images.size)
        assertTrue(images.all { it.isCloudOnly })
    }

    @Test
    fun `clearCloudContent 移除云相册`() {
        val mcm = MediaContentManager(context)
        val albumId = "cloud_F1"
        mcm.setCloudContent(
            listOf(Album(id = albumId, name = "旅行", coverImage = 0, count = 1, type = AlbumType.CLOUD, cloudDriveId = "F1")),
            mapOf(albumId to listOf(cloudImage("I1", "旅行")))
        )
        mcm.clearCloudContent()
        assertTrue(mcm.cloudAlbums.isEmpty())
        assertTrue(mcm.albums.none { it.type == AlbumType.CLOUD })
    }

    // ==================== 聚合视图含云图（阶段二 T2） ====================

    @Test
    fun `allCloudImages 扁平化全部云图`() {
        val mcm = MediaContentManager(context)
        mcm.setCloudContent(
            listOf(
                Album(id = "cloud_F1", name = "旅行", coverImage = 0, count = 1, type = AlbumType.CLOUD, cloudDriveId = "F1"),
                Album(id = "cloud_F2", name = "家人", coverImage = 0, count = 1, type = AlbumType.CLOUD, cloudDriveId = "F2")
            ),
            mapOf(
                "cloud_F1" to listOf(cloudImage("I1", "旅行")),
                "cloud_F2" to listOf(cloudImage("I2", "家人"))
            )
        )
        assertEquals(2, mcm.allCloudImages.size)
    }

    @Test
    fun `所有聚合相册含云图`() {
        val mcm = MediaContentManager(context)
        mcm.setCloudContent(
            listOf(Album(id = "cloud_F1", name = "旅行", coverImage = 0, count = 1, type = AlbumType.CLOUD, cloudDriveId = "F1")),
            mapOf("cloud_F1" to listOf(cloudImage("I1", "旅行")))
        )
        val all = mcm.getImagesByAlbumId("all", SortConfig())
        assertTrue(all.any { it.isCloudOnly && it.remoteId == "I1" })
    }

    @Test
    fun `媒体uri集合含云图`() {
        val mcm = MediaContentManager(context)
        mcm.setCloudContent(
            listOf(Album(id = "cloud_F1", name = "旅行", coverImage = 0, count = 1, type = AlbumType.CLOUD, cloudDriveId = "F1")),
            mapOf("cloud_F1" to listOf(cloudImage("I1", "旅行")))
        )
        assertTrue(mcm.mediaUriSet.contains(CloudUri.of("I1").toString()))
    }

    @Test
    fun `removeCloudImage 同步减少 allCloudImages 与所有计数`() {
        val mcm = MediaContentManager(context)
        mcm.setCloudContent(
            listOf(Album(id = "cloud_F1", name = "旅行", coverImage = 0, count = 2, type = AlbumType.CLOUD, cloudDriveId = "F1")),
            mapOf("cloud_F1" to listOf(cloudImage("I1", "旅行"), cloudImage("I2", "旅行")))
        )
        mcm.removeCloudImage("I1")
        assertEquals(1, mcm.allCloudImages.size)
        assertTrue(mcm.allCloudImages.none { it.remoteId == "I1" })
    }

    @Test
    fun `同批次多册占位移除后重算聚合计数和封面`() {
        val mcm = MediaContentManager(context)
        val first = album()
        val second = first.copy(id = "cloud_F2", cloudDriveId = "F2")
        val keep = cloudImage("keep", first.id)
        val one = cloudImage("1", first.id)
        val two = cloudImage("2", second.id)
        mcm.setCloudContent(listOf(first, second), mapOf(first.id to listOf(one, keep), second.id to listOf(two)))
        mcm.removeCloudImages(listOf(one, two, one))
        assertEquals(keep.uri, mcm.cloudAlbums.single().coverUri)
        assertEquals(1, mcm.albums.single { it.id == "all" }.count)
        assertEquals(keep.uri, mcm.albums.single { it.id == "all" }.coverUri)
    }

    private fun makePrivateDir(name: String): java.io.File {
        val id = localId(name)
        val dir = com.example.yumoflatimagemanager.secure.SecureModeManager.ensurePrivateAlbumDir(context, id)
        java.io.File(dir, "a.jpg").writeBytes(byteArrayOf(1, 2, 3))
        return dir
    }

    private fun album(local: String? = null, name: String = "私房") = Album(
        id = "cloud_F1", name = name, coverImage = 0, count = 1, type = AlbumType.CLOUD,
        cloudDriveId = "F1", localAlbumId = local
    )

    @Test
    fun `同名私密相册和纯云卡各自保留图和位置`() {
        makePrivateDir("私房")
        val local = localId("私房")
        val mcm = MediaContentManager(context)
        mcm.loadPrivateContent(context, listOf(local))
        val cloud = album()
        mcm.setCloudContent(listOf(cloud), mapOf(cloud.id to listOf(cloudImage("I1", cloud.id))))
        val cards = (mcm.privateAlbums + mcm.albums).filter { it.name == "私房" }
        assertEquals(2, cards.size)
        assertEquals(2, cards.mapNotNull { it.locationLabel }.distinct().size)
        assertEquals(null, mcm.privateAlbums.single().cloudDriveId)
        assertEquals("a.jpg", mcm.getImagesByAlbumId(local, SortConfig()).single().name)
        assertEquals("I1", mcm.getImagesByAlbumId(cloud.id, SortConfig()).single().remoteId)
        assertTrue(mcm.getImagesByAlbumId("私房", SortConfig()).isEmpty())
    }

    @Test
    fun `绑定私密册在云端改名后仍为一张卡并共享封面计数和原目录`() {
        makePrivateDir("私房")
        val local = localId("私房")
        val mcm = MediaContentManager(context)
        mcm.loadPrivateContent(context, listOf(local))
        val cloud = album(local, "新名称")
        val image = cloudImage("I1", local).copy(name = "b.jpg", modifyTime = Long.MAX_VALUE)
        mcm.setCloudContent(listOf(cloud), mapOf(cloud.id to listOf(image)))
        val merged = mcm.privateAlbums.single()
        assertEquals(local, merged.id)
        assertEquals("新名称", merged.name)
        assertEquals("F1", merged.cloudDriveId)
        assertEquals(2, merged.count)
        assertEquals(image.uri, merged.coverUri)
        assertEquals(1 to 1, mcm.badgeCountsFor(local))
        assertTrue(mcm.cloudAlbums.isEmpty())
        assertEquals(mcm.getImagesByAlbumId(local, SortConfig()), mcm.getImagesByAlbumId(cloud.id, SortConfig()))
    }

    @Test
    fun `下载过渡仅在绑定目录匹配时临时隐藏相应占位`() {
        makePrivateDir("私房")
        val local = localId("私房")
        val mcm = MediaContentManager(context)
        mcm.loadPrivateContent(context, listOf(local))
        val cloud = album(local)
        mcm.setCloudContent(listOf(cloud), mapOf(cloud.id to listOf(
            cloudImage("I1", local).copy(name = "a.jpg", size = 3L),
            cloudImage("I2", local).copy(name = "b.jpg")
        )))
        val images = mcm.getImagesByAlbumId(local, SortConfig())
        assertEquals(2, images.size)
        assertTrue(!images.single { it.name == "a.jpg" }.isCloudOnly)
        assertTrue(images.single { it.name == "b.jpg" }.isCloudOnly)
        assertEquals(2, mcm.privateAlbums.single().count)
    }

    @Test
    fun `跨账号同名同远端编号移除时必须指定目标册`() {
        val mcm = MediaContentManager(context)
        val first = album()
        val second = first.copy(id = "cloud_F2")
        mcm.setCloudContent(listOf(first, second), listOf(first, second).associate {
            it.id to listOf(cloudImage("same", it.id))
        })
        mcm.removeCloudImage("same")
        assertEquals(2, mcm.allCloudImages.size)
        mcm.removeCloudImage("same", second.id)
        assertEquals(first.id, mcm.allCloudImages.single().albumId)
        assertEquals(first.id, mcm.cloudAlbums.single().id)
        assertEquals(null, mcm.cloudAlbums.single().locationLabel)
    }
}
