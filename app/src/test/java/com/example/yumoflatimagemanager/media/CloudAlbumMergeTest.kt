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

    private val context: Context get() = ApplicationProvider.getApplicationContext()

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
}
