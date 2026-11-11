package com.example.yumoflatimagemanager.ui.components

import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.sync.media.MediaCloudActions
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 云状态角标判定（阶段二）：口径见 docs/cloud-media-icon-standard.md §4。
 */
@RunWith(RobolectricTestRunner::class)
class CloudStatusBadgeTest {

    private fun cloudImage() = ImageItem(
        id = "cloud_1", uri = CloudUri.of("R1"), albumId = "A",
        cloudState = CloudState.CLOUD_ONLY, remoteId = "R1"
    )

    private fun localImage(remoteId: String? = null) = ImageItem(
        id = "local_1", uri = android.net.Uri.parse("content://media/1"), albumId = "A",
        cloudState = CloudState.LOCAL, remoteId = remoteId
    )

    // ==================== 图片级 ====================

    @Test
    fun `纯云图显示仅联机`() {
        assertThat(badgeForImage(cloudImage())).isEqualTo(MediaCloudBadge.CLOUD_ONLY)
    }

    @Test
    fun `已下载的云图显示本地可用`() {
        assertThat(badgeForImage(localImage(remoteId = "R1"))).isEqualTo(MediaCloudBadge.LOCAL_AVAILABLE)
    }

    @Test
    fun `纯本地图无角标`() {
        assertThat(badgeForImage(localImage(remoteId = null))).isNull()
    }

    @Test
    fun `本地图经落点表确认云端也有时显示本地可用`() {
        // 真机回归：本地图不带 remoteId，旧实现永远拿不到对钩。改由调用方用落点表反查后传入。
        assertThat(
            badgeForImage(localImage(remoteId = null), isCloudLinkedLocal = true)
        ).isEqualTo(MediaCloudBadge.LOCAL_AVAILABLE)
    }

    @Test
    fun `本地图未被确认为云端有则不画角标`() {
        assertThat(
            badgeForImage(localImage(remoteId = null), isCloudLinkedLocal = false)
        ).isNull()
    }

    @Test
    fun `固定相册内的本地图显示 Pinned`() {
        assertThat(
            badgeForImage(localImage(remoteId = "R1"), cloudStateOfAlbum = MediaCloudActions.STATE_PINNED)
        ).isEqualTo(MediaCloudBadge.PINNED)
    }

    @Test
    fun `传输态优先`() {
        assertThat(badgeForImage(cloudImage(), syncing = true)).isEqualTo(MediaCloudBadge.SYNCING)
        assertThat(badgeForImage(cloudImage(), failed = true)).isEqualTo(MediaCloudBadge.ERROR)
    }

    // ==================== 相册级 ====================

    @Test
    fun `纯云相册显示仅联机`() {
        val album = Album(id = "cloud_F1", name = "旅行", coverImage = 0, count = 1,
            type = AlbumType.CLOUD, cloudDriveId = "F1")
        assertThat(badgeForAlbum(album, localCount = 0, cloudCount = 1))
            .isEqualTo(MediaCloudBadge.CLOUD_ONLY)
    }

    @Test
    fun `未接入的本地相册无角标`() {
        val album = Album(id = "a", name = "本地", coverImage = 0, count = 1, type = AlbumType.CUSTOM)
        assertThat(badgeForAlbum(album, localCount = 5, cloudCount = 0)).isNull()
    }

    @Test
    fun `已接入且本地云端都有显示混合`() {
        val album = Album(id = "a", name = "旅行", coverImage = 0, count = 1,
            type = AlbumType.CUSTOM, cloudDriveId = "F1")
        assertThat(badgeForAlbum(album, localCount = 3, cloudCount = 2))
            .isEqualTo(MediaCloudBadge.MIXED)
    }

    @Test
    fun `已接入且全本地显示本地可用`() {
        val album = Album(id = "a", name = "旅行", coverImage = 0, count = 1,
            type = AlbumType.CUSTOM, cloudDriveId = "F1")
        assertThat(badgeForAlbum(album, localCount = 5, cloudCount = 0))
            .isEqualTo(MediaCloudBadge.LOCAL_AVAILABLE)
    }

    @Test
    fun `固定的已接入相册显示 Pinned`() {
        val album = Album(id = "a", name = "旅行", coverImage = 0, count = 1,
            type = AlbumType.CUSTOM, cloudDriveId = "F1")
        assertThat(
            badgeForAlbum(album, localCount = 3, cloudCount = 0, cloudStateOfAlbum = MediaCloudActions.STATE_PINNED)
        ).isEqualTo(MediaCloudBadge.PINNED)
    }
}
