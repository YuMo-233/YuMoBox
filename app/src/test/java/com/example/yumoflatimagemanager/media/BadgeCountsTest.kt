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
 * 首页云角标计数缓存 [MediaContentManager.badgeCountsFor] 必须与网格取图
 * [MediaContentManager.getImagesByAlbumId] 的计数**完全一致**（去排序后）。
 *
 * 这是阶段4 数据流优化的正确性锁：角标改为读缓存 map（媒体变化时算一次），
 * 若两者语义分叉，首页角标会与相册实际条目数不符。
 */
@RunWith(RobolectricTestRunner::class)
class BadgeCountsTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun localImage(id: String, album: String, video: Boolean = false) = ImageItem(
        id = id,
        uri = Uri.parse("content://media/external/images/media/$id"),
        albumId = album,
        isVideo = video,
    )

    private fun cloudImage(id: String, album: String) = ImageItem(
        id = "cloud_$id",
        uri = CloudUri.of(id),
        albumId = album,
        cloudState = CloudState.CLOUD_ONLY,
        remoteId = id,
    )

    private fun assertCountsMatch(mcm: MediaContentManager, albumId: String) {
        val items = mcm.getImagesByAlbumId(albumId, SortConfig())
        val expectedCloud = items.count { it.isCloudOnly }
        val expectedLocal = items.size - expectedCloud
        val counts = mcm.badgeCountsFor(albumId)
        assertEquals(
            "album=$albumId 计数应与 getImagesByAlbumId 一致",
            expectedLocal to expectedCloud,
            counts,
        )
    }

    @Test
    fun `本地相册计数与网格一致`() {
        val mcm = MediaContentManager(context)
        mcm.addImages(listOf(localImage("1", "A"), localImage("2", "A"), localImage("3", "A", video = true)))
        assertCountsMatch(mcm, "A")
        // A 相册含 2 张图 + 1 个视频 = 3 项（getImagesByAlbumId 同时收 allImages+allVideos）
        assertEquals(3 to 0, mcm.badgeCountsFor("A"))
    }

    @Test
    fun `混合相册本地与云图计数正确`() {
        val mcm = MediaContentManager(context)
        val albumId = "cloud_F1"
        val album = Album(id = albumId, name = "旅行", coverImage = 0, count = 0, type = AlbumType.CLOUD, cloudDriveId = "F1")
        mcm.setCloudContent(listOf(album), mapOf(albumId to listOf(cloudImage("I1", "旅行"), cloudImage("I2", "旅行"))))
        mcm.addImages(listOf(localImage("L1", "旅行")))

        // 相册详情按本地 albumId/名取云图；此处用云相册 id 校验云卡路径。
        // item333 方向 A 之后，云卡 id 会**对称**按相册名匹配本地项，因此本卡角标与网格一致：
        // 1 张本地 + 2 张云图。角标与网格同源，两者必须相等（这正是本用例的不变量）。
        assertCountsMatch(mcm, albumId)
        assertEquals(1 to 2, mcm.badgeCountsFor(albumId))
    }

    @Test
    fun `所有聚合相册计数与网格一致`() {
        val mcm = MediaContentManager(context)
        mcm.addImages(listOf(localImage("1", "A"), localImage("2", "B"), localImage("3", "A", video = true)))
        assertCountsMatch(mcm, "all")
    }

    @Test
    fun `video 聚合相册计数与网格一致`() {
        val mcm = MediaContentManager(context)
        mcm.addImages(listOf(localImage("1", "A"), localImage("2", "A", video = true), localImage("3", "B", video = true)))
        assertCountsMatch(mcm, "video")
    }
}