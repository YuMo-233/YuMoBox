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

    // ==================== 云相册与隐私相册合并（审查 P0-2） ====================

    /** 造一个真实的私密目录（`.名`）让 loadPrivateContent 认它为私密相册。 */
    private fun makePrivateDir(name: String) {
        val base = com.example.yumoflatimagemanager.utils.StoragePathCompat
            .getExternalStorageDirectory(context).absolutePath
        java.io.File("$base/.$name").mkdirs()
    }

    @Test
    fun `私密相册与同名云相册合并为单卡并带上 driveId`() {
        makePrivateDir("私房")
        val mcm = MediaContentManager(context)
        mcm.loadPrivateContent(context, listOf("私房"))
        assertTrue("私密卡应已建立", mcm.privateAlbums.any { it.name == "私房" })

        // 云端有同名目录「私房」
        mcm.setCloudContent(
            listOf(Album(id = "cloud_F1", name = "私房", coverImage = 0, count = 1, type = AlbumType.CLOUD, cloudDriveId = "F1")),
            mapOf("cloud_F1" to listOf(cloudImage("I1", "私房")))
        )

        // 断言：私密卡吸收云信息（带上 driveId），且**不新增**同名云卡
        assertTrue("私密卡应带上云端 driveId", mcm.privateAlbums.first { it.name == "私房" }.cloudDriveId == "F1")
        assertTrue("不应新增同名云卡", mcm.cloudAlbums.none { it.name == "私房" })
        assertTrue("albums 里不应出现同名 CLOUD 卡", mcm.albums.none { it.name == "私房" && it.type == AlbumType.CLOUD })
        // 主页最终视图（loadAlbumData 的合并口径）里「私房」只有一张卡
        val privateNames = mcm.privateAlbums.map { it.name }.toSet()
        val pageView = mcm.privateAlbums + mcm.albums.filterNot { it.name in privateNames }
        assertEquals("同名私密+云应只有一张卡", 1, pageView.count { it.name == "私房" })
    }

    @Test
    fun `私密相册按裸名取到其云图`() {
        makePrivateDir("私房")
        val mcm = MediaContentManager(context)
        mcm.loadPrivateContent(context, listOf("私房"))
        mcm.setCloudContent(
            listOf(Album(id = "cloud_F1", name = "私房", coverImage = 0, count = 1, type = AlbumType.CLOUD, cloudDriveId = "F1")),
            mapOf("cloud_F1" to listOf(cloudImage("I1", "私房")))
        )
        // 按私密卡 id（=裸名）取图应含云图（混合态）
        val images = mcm.getImagesByAlbumId("私房", SortConfig())
        assertTrue(images.any { it.isCloudOnly && it.remoteId == "I1" })
    }

    @Test
    fun `下载中暂态去重：本地已有同名文件时不再显示同名云占位`() {
        // 场景：私密相册某张图刚下载落盘（本地有 a.jpg），云端同名占位还在（同批 removeCloudImage 未执行）
        makePrivateDir("私房")
        val base = com.example.yumoflatimagemanager.utils.StoragePathCompat
            .getExternalStorageDirectory(context).absolutePath
        java.io.File("$base/.私房/a.jpg").writeBytes(byteArrayOf(1, 2, 3)) // 本地真文件（同名）
        val mcm = MediaContentManager(context)
        mcm.loadPrivateContent(context, listOf("私房"))
        mcm.setCloudContent(
            listOf(Album(id = "cloud_F1", name = "私房", coverImage = 0, count = 2, type = AlbumType.CLOUD, cloudDriveId = "F1")),
            mapOf("cloud_F1" to listOf(
                cloudImage("I1", "私房").copy(name = "a.jpg"), // 与本地同名
                cloudImage("I2", "私房").copy(name = "b.jpg")  // 本地没有
            ))
        )
        val images = mcm.getImagesByAlbumId("私房", SortConfig())
        // a.jpg 应只出现一次（本地项），其云占位被隐藏；b.jpg 仍以云占位出现
        assertEquals(1, images.count { it.name == "a.jpg" })
        assertTrue("a.jpg 应显示为本地项而非云占位", images.first { it.name == "a.jpg" }.let { !it.isCloudOnly })
        assertTrue("b.jpg 应仍为云占位", images.any { it.name == "b.jpg" && it.isCloudOnly })
    }
}
