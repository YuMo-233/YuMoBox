package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReleaseAndAttachGuardTest {
    private val photo = CloudDriveItem("id", "a.jpg", false, 99L, eTag = "v", parentId = "drive", mimeType = "image/jpeg")

    @Test fun `同名同大小甚至已有远端 ID 也不能直接释放`() {
        assertThat(MediaCloudActions.canRelease("drive", "id", photo, verified = false)).isFalse()
        assertThat(MediaCloudActions.canRelease("drive", "other", photo, verified = true)).isFalse()
        assertThat(MediaCloudActions.canRelease("other", "id", photo, verified = true)).isFalse()
        assertThat(MediaCloudActions.canRelease("drive", "id", photo.copy(eTag = null), true)).isFalse()
        assertThat(MediaCloudActions.canRelease("drive", "id", photo.copy(deleted = true), true)).isFalse()
        assertThat(MediaCloudActions.canRelease("drive", "id", photo.copy(isFolder = true), true)).isFalse()
    }

    @Test fun `只允许释放确认版本且仍属于本册的副本`() {
        assertThat(MediaCloudActions.canRelease("drive", "id", photo, true)).isTrue()
        assertThat(MediaCloudActions.canRelease("drive", "id", photo.copy(name = "新名字.jpg"), true)).isTrue()
        assertThat(MediaCloudActions.canRelease("drive", "id", photo.copy(name = "行程.pdf"), true)).isFalse()
    }


    // ==================== isAttachable / hasAttachable ====================
    private fun album(name: String, type: AlbumType = AlbumType.CUSTOM, cloudDriveId: String? = null) =
        Album(id = "id-$name", name = name, coverImage = 0, count = 0, type = type, cloudDriveId = cloudDriveId)

    @Test
    fun `自定义相册可接入`() {
        assertThat(isAttachable(album("我的相册"))).isTrue()
    }

    @Test
    fun `主相册不可接入`() {
        assertThat(isAttachable(album("所有", AlbumType.MAIN))).isFalse()
        assertThat(isAttachable(album("视频", AlbumType.MAIN))).isFalse()
    }

    @Test
    fun `系统虚拟相册不可接入`() {
        assertThat(isAttachable(album("相机"))).isFalse()
        assertThat(isAttachable(album("Screenshots"))).isFalse()
        assertThat(isAttachable(album("屏幕录制"))).isFalse()
    }

    @Test
    fun `纯云相册不可接入`() {
        assertThat(isAttachable(album("云端相册", AlbumType.CLOUD, cloudDriveId = "d1"))).isFalse()
    }

    @Test
    fun `混选时有一个可接入就可点`() {
        val mix = listOf(album("所有", AlbumType.MAIN), album("我的相册"))
        assertThat(hasAttachable(mix)).isTrue()
    }

    @Test
    fun `全是不可接入的则按钮置灰`() {
        val all = listOf(album("所有", AlbumType.MAIN), album("相机"))
        assertThat(hasAttachable(all)).isFalse()
        assertThat(hasAttachable(emptyList())).isFalse()
    }
}
