package com.example.yumoflatimagemanager.media

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 已打开的云卡按绑定跟随首次下载，不允许名称相同的其他目录进入详情。 */
@RunWith(RobolectricTestRunner::class)
class CloudDirectDownloadDetailContractTest {

    @get:org.junit.Rule val storage = com.example.yumoflatimagemanager.testutil.TempExternalStorageRule()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun localId(name: String) = LocalAlbumKey.idFor(java.io.File(storage.folder.root, name))

    private fun cloudImage(id: String, album: String, name: String = "${id}.jpg") = ImageItem(
        id = "cloud_$id",
        uri = CloudUri.of(id),
        albumId = album,
        cloudState = CloudState.CLOUD_ONLY,
        remoteId = id,
        name = name
    )

    private fun localItem(id: String, album: String, name: String) = ImageItem(
        id = id,
        uri = Uri.parse("content://media/external/images/media/$id"),
        albumId = album,
        name = name
    )

    private fun cloudAlbum(cardId: String, name: String, count: Int) = Album(
        id = cardId, name = name, coverImage = 0, count = count,
        type = AlbumType.CLOUD, cloudDriveId = cardId.removePrefix("cloud_"), localAlbumId = localId(name)
    )

    // ==================== 核心契约：下载完详情不清空（item333） ====================

    @Test
    fun `下载完成后当前云相册详情不应清空`() {
        val mcm = MediaContentManager(context)
        val albumId = "cloud_F1"
        val albumName = "旅行"
        mcm.setCloudContent(
            listOf(cloudAlbum(albumId, albumName, 1)),
            mapOf(albumId to listOf(cloudImage("I1", albumName)))
        )
        // 前提：下载前该云相册详情里能看到这张云图
        assertEquals(1, mcm.getImagesByAlbumId(albumId, SortConfig()).size)

        // 首次下载时清单已包含本机绑定。
        mcm.addImages(listOf(localItem("local_1", localId(albumName), "I1.jpg")))
        // 下载成功后 MediaCloudDownloader 逐张移除云占位
        mcm.removeCloudImage("I1")

        // 即使原云卡已不再单独显示，详情也必须能读到落地文件。
        val after = mcm.getImagesByAlbumId(albumId, SortConfig())
        assertEquals(1, after.size)
        assertEquals("local_1", after.single().id)
        assertFalse("应是已下载的本地项，而非云占位", after.single().isCloudOnly)
    }

    @Test
    fun `下载后聚合所有相册仍含刚下载的图`() {
        val mcm = MediaContentManager(context)
        mcm.setCloudContent(
            listOf(cloudAlbum("cloud_F1", "旅行", 1)),
            mapOf("cloud_F1" to listOf(cloudImage("I1", "旅行")))
        )
        mcm.addImages(listOf(localItem("local_1", localId("旅行"), "I1.jpg")))
        mcm.removeCloudImage("I1")
        // 聚合「所有」必须含本地刚下载项，不得因卡 id/相册名错配而丢本地项
        val all = mcm.getImagesByAlbumId("all", SortConfig())
        assertTrue(all.any { it.id == "local_1" })
        assertTrue(all.none { it.isCloudOnly })
    }

    // ==================== 非回归：四类相册详情取图 ====================

    @Test
    fun `未下载时云相册详情只返回云图`() {
        val mcm = MediaContentManager(context)
        mcm.setCloudContent(
            listOf(cloudAlbum("cloud_F1", "旅行", 2)),
            mapOf("cloud_F1" to listOf(cloudImage("I1", "旅行"), cloudImage("I2", "旅行")))
        )
        val images = mcm.getImagesByAlbumId("cloud_F1", SortConfig())
        assertEquals(2, images.size)
        assertTrue(images.all { it.isCloudOnly })
    }

    @Test
    fun `本地相册详情不被跨卡匹配污染`() {
        val mcm = MediaContentManager(context)
        mcm.addImages(listOf(localItem("a1", "本地A", "a1.jpg")))
        mcm.setCloudContent(
            listOf(cloudAlbum("cloud_F2", "云B", 1)),
            mapOf("cloud_F2" to listOf(cloudImage("I9", "云B")))
        )
        val a = mcm.getImagesByAlbumId("本地A", SortConfig())
        assertEquals(1, a.size)
        assertEquals("a1", a.single().id)
        val b = mcm.getImagesByAlbumId("cloud_F2", SortConfig())
        assertEquals(1, b.size)
        assertTrue(b.single().isCloudOnly)
    }

    @Test
    fun `固定后本地卡详情同时可见云图与本地文件`() {
        val mcm = MediaContentManager(context)
        mcm.addImages(listOf(localItem("local_1", localId("旅行"), "I1.jpg")))
        mcm.setCloudContent(
            listOf(cloudAlbum("cloud_F1", "旅行", 2)),
            mapOf("cloud_F1" to listOf(cloudImage("I1", "旅行"), cloudImage("I2", "旅行")))
        )
        val images = mcm.getImagesByAlbumId(localId("旅行"), SortConfig())
        assertEquals(2, images.size)
        assertTrue(images.any { it.id == "local_1" })
        assertTrue(images.any { it.isCloudOnly && it.remoteId == "I2" })
        assertEquals("I1 的本地项应只有一份", 1, images.count { it.name == "I1.jpg" })
    }

    @Test
    fun `下载中暂态去重仍隐藏同名云占位`() {
        val mcm = MediaContentManager(context)
        mcm.setCloudContent(
            listOf(cloudAlbum("cloud_F1", "旅行", 2)),
            mapOf("cloud_F1" to listOf(
                cloudImage("I1", "旅行", "dup.jpg"),
                cloudImage("I2", "旅行", "uniq.jpg")
            ))
        )
        mcm.addImages(listOf(localItem("local_1", localId("旅行"), "dup.jpg")))
        val images = mcm.getImagesByAlbumId("cloud_F1", SortConfig())
        assertEquals(2, images.size)
        assertEquals("dup.jpg 应只出现一次", 1, images.count { it.name == "dup.jpg" })
        assertTrue(images.first { it.name == "dup.jpg" }.let { !it.isCloudOnly })
        assertTrue(images.any { it.name == "uniq.jpg" && it.isCloudOnly })
    }

    // ==================== 私密相册：同一谓词、同样按卡 id 对称匹配 ====================

    @Test
    fun `私密相册下载后详情仍可见按卡id对称匹配`() {
        val local = localId("旅行")
        val hidden = com.example.yumoflatimagemanager.secure.SecureModeManager.ensurePrivateAlbumDir(context, local)
        java.io.File(hidden, "I1.jpg").writeBytes(byteArrayOf(1, 2, 3))
        val mcm = MediaContentManager(context)
        mcm.loadPrivateContent(context, listOf(local))
        assertTrue("私密卡应已建立", mcm.privateAlbums.any { it.name == "旅行" })
        mcm.setCloudContent(
            listOf(cloudAlbum("cloud_F1", "旅行", 1)),
            mapOf("cloud_F1" to listOf(cloudImage("I1", local, "I1.jpg").copy(size = 3L)))
        )
        val images = mcm.getImagesByAlbumId("cloud_F1", SortConfig())
        assertEquals("应只剩一张已下载的私密本地项（同名云占位被暂态去重隐藏）", 1, images.size)
        assertFalse(images.single().isCloudOnly)
    }
}
