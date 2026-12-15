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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * item333 复现：云相册里「直接点下载」成功后，当前相册详情被清空（用户以为"下载不了"）。
 *
 * **本文件是故意红的复现用例**，不是回归护栏。根因分析与修复方案见
 * `docs/cloud-direct-download-rootcause.md`。修复落地前 `testDebugUnitTest` 会因本用例红；
 * 若不接受红分支，删除本文件即可——分析文档与结论不依赖它。
 *
 * 复现的真实链路（全部可在代码里核对）：
 * 1. 详情页按**云相册卡 id** 取图：
 *    `MediaCloudScanner.albumIdOf`（`sync/media/MediaCloudScanner.kt:34`）→
 *    `AlbumLoadManager.loadAlbumImages` 用 `album.id` 调 `getImagesByAlbumId`
 *    （`feature/album/manager/AlbumLoadManager.kt:329`）。
 * 2. 下载成功后文件落进 `Pictures/<相册名>`，被 MediaStore 扫成一条**本地**记录，
 *    其 `albumId` 是**相册名**（`旅行`，见 `MediaManager.loadImagesFromDevice` 用
 *    `BUCKET_DISPLAY_NAME` 作 albumId），不等于卡 id `cloud_F1`。
 * 3. `MediaCloudDownloader.downloadSelected` 随即逐张 `removeCloudImage`
 *    （`sync/media/MediaCloudDownloader.kt:138-142`），云占位消失。
 * 4. `MediaContentManager.filterForAlbum` 的 else 分支只按 `albumId == albumId` 匹配本地项
 *    （`media/MediaContentManager.kt:661`），`albumId = "cloud_F1"` 永远匹配不到本地
 *    `albumId = "旅行"` 的记录 → 详情页拿到空列表（`AlbumDetailLayout.kt:51` 判定为空相册）。
 *
 * 结论：只要用户还停在这个云相册详情页，下载完就"眼前一空"，必须退回首页再点进去才看得到
 * 已下载的文件——这正是"直接点下载下载不了"的体感。而首页「固定」走的是同名本地相册卡
 * （`MediaContentManager.scanAlbums` 在 `media/MediaContentManager.kt:584` 把同名云卡过滤掉、
 * 由本地卡吸收），所以固定不触发该现象。
 *
 * 本地记录用公开入口 `addImages` 注入（其注释即「文件操作后 MediaStore 已更新」），
 * 等价于下载完成后磁盘新文件已被媒体库扫描入列的真实状态。
 */
@RunWith(RobolectricTestRunner::class)
class CloudDirectDownloadDetailContractTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun cloudImage(id: String, album: String) = ImageItem(
        id = "cloud_$id",
        uri = CloudUri.of(id),
        albumId = album,
        cloudState = CloudState.CLOUD_ONLY,
        remoteId = id
    )

    @Test
    fun `下载完成后当前云相册详情不应清空`() {
        val mcm = MediaContentManager(context)
        // 详情页按云相册卡 id 取图（不是相册名）
        val albumId = "cloud_F1"
        val albumName = "旅行"
        mcm.setCloudContent(
            listOf(
                Album(
                    id = albumId, name = albumName, coverImage = 0, count = 1,
                    type = AlbumType.CLOUD, cloudDriveId = "F1"
                )
            ),
            mapOf(albumId to listOf(cloudImage("I1", albumName)))
        )
        // 前提：下载前该相册详情里能看到这张云图
        assertEquals(1, mcm.getImagesByAlbumId(albumId, SortConfig()).size)

        // 下载成功：文件落进 Pictures/旅行，被扫成一条本地记录（albumId = 相册名，不是 cardId）
        mcm.addImages(
            listOf(
                ImageItem(
                    id = "local_1",
                    uri = Uri.parse("content://media/external/images/media/1"),
                    albumId = albumName,
                    name = "I1.jpg"
                )
            )
        )
        // 下载成功后 MediaCloudDownloader 逐张移除云占位
        mcm.removeCloudImage("I1")

        // 契约：用户仍停在这个云相册详情页，刚下载的那张图必须还看得见。
        // 当前实现返回 0：云占位已删，且本地文件 albumId="旅行" 与 cardId "cloud_F1" 不相等。
        // 修复后应为 1（无论走"保留占位直到本地确认"还是"按相册名对称匹配本地项"）。
        assertEquals(
            "下载完成后当前云相册详情被清空（云占位已删、本地文件按相册名而非卡 id 归属）",
            1,
            mcm.getImagesByAlbumId(albumId, SortConfig()).size
        )
    }
}
