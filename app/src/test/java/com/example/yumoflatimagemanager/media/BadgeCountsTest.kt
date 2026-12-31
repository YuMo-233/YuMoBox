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
        val local = LocalAlbumKey.idFor(java.io.File(context.filesDir, "旅行"))
        val album = Album(id = albumId, name = "旅行", coverImage = 0, count = 0, type = AlbumType.CLOUD,
            cloudDriveId = "F1", localAlbumId = local)
        mcm.setCloudContent(listOf(album), mapOf(albumId to listOf(cloudImage("I1", local), cloudImage("I2", local))))
        mcm.addImages(listOf(localImage("L1", local)))
        assertCountsMatch(mcm, local)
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
