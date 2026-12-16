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

/**
 * item333 回归：云相册「直接点下载」成功后，用户仍停在该云相册详情页时，刚下载的文件必须看得见。
 *
 * 根因与方案见 docs/cloud-direct-download-rootcause.md（方向 A）：
 * - 详情页按**云相册卡 id**（cloud_<driveId>）取图；本地文件 albumId 是**相册名**，
 *   两者本就不等，而修复前 filterForAlbum 只按 albumId == albumId 匹配本地项，云图却按
 *   「卡 id 或相册名」双键匹配——不对称。下载完成 removeCloudImage 删掉云占位后详情被清空，
 *   用户误以为"下载不了"。
 * - 修复：filterForAlbum 在 albumId 是云卡 id 时，额外按该云卡的**相册名**匹配本地项
 *   （相册名从稳定的 driveId→相册名映射取，不猜不查云端）。见
 *   MediaContentManager.albumNameForCardId + filterForAlbum。
 * - 配套缺陷 B：CloudMediaOrchestrator.downloadSelectedCloudImages 收尾漏了
 *   refreshCloudAlbumState() + loadAlbumData()，详情网格不重载。抽出 reloadAfterCloudBatch()
 *   与 CloudMediaOrchestrator.pinAlbumToDevice 共用，防止再分叉。
 *
 * 本地记录用公开入口 addImages 注入（其注释即「文件操作后 MediaStore 已更新」），
 * 等价于下载完成后磁盘新文件已被媒体库扫描入列的真实状态；下载收尾用 removeCloudImage
 * 还原真实链路（MediaCloudDownloader 循环结束后逐张移除云占位）。
 */
@RunWith(RobolectricTestRunner::class)
class CloudDirectDownloadDetailContractTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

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
        type = AlbumType.CLOUD, cloudDriveId = cardId.removePrefix("cloud_")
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

        // 下载成功：文件落进 Pictures/旅行，被扫成一条本地记录（albumId = 相册名，不是 cardId）
        mcm.addImages(listOf(localItem("local_1", albumName, "I1.jpg")))
        // 下载成功后 MediaCloudDownloader 逐张移除云占位
        mcm.removeCloudImage("I1")

        // 契约：用户仍停在这个云相册详情页，刚下载的那张图必须还看得见。
        // 修复前返回 0（云占位已删、本地文件按相册名而非卡 id 归属）；修复后应为 1。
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
        mcm.addImages(listOf(localItem("local_1", "旅行", "I1.jpg")))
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
        mcm.addImages(listOf(localItem("local_1", "旅行", "I1.jpg")))
        mcm.setCloudContent(
            listOf(cloudAlbum("cloud_F1", "旅行", 2)),
            mapOf("cloud_F1" to listOf(cloudImage("I1", "旅行"), cloudImage("I2", "旅行")))
        )
        val images = mcm.getImagesByAlbumId("旅行", SortConfig())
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
        mcm.addImages(listOf(localItem("local_1", "旅行", "dup.jpg")))
        val images = mcm.getImagesByAlbumId("cloud_F1", SortConfig())
        assertEquals(2, images.size)
        assertEquals("dup.jpg 应只出现一次", 1, images.count { it.name == "dup.jpg" })
        assertTrue(images.first { it.name == "dup.jpg" }.let { !it.isCloudOnly })
        assertTrue(images.any { it.name == "uniq.jpg" && it.isCloudOnly })
    }

    // ==================== 私密相册：同一谓词、同样按卡 id 对称匹配 ====================

    @Test
    fun `私密相册下载后详情仍可见按卡id对称匹配`() {
        val base = com.example.yumoflatimagemanager.utils.StoragePathCompat
            .getExternalStorageDirectory(context).absolutePath
        java.io.File("$base/.旅行").mkdirs()
        java.io.File("$base/.旅行/I1.jpg").writeBytes(byteArrayOf(1, 2, 3))
        val mcm = MediaContentManager(context)
        mcm.loadPrivateContent(context, listOf("旅行"))
        assertTrue("私密卡应已建立", mcm.privateAlbums.any { it.name == "旅行" })
        mcm.setCloudContent(
            listOf(cloudAlbum("cloud_F1", "旅行", 1)),
            mapOf("cloud_F1" to listOf(cloudImage("I1", "旅行", "I1.jpg")))
        )
        // 私密本地文件 albumId="旅行"；按云卡 id 取图也要匹配到它（对称），且同名云占位被隐藏
        val images = mcm.getImagesByAlbumId("cloud_F1", SortConfig())
        assertEquals("应只剩一张已下载的私密本地项（同名云占位被暂态去重隐藏）", 1, images.size)
        assertFalse(images.single().isCloudOnly)
    }
}