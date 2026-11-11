package com.example.yumoflatimagemanager.feature.album.manager

import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 相册删除守卫（纯函数）：仅自定义相册 + 云相册可删。
 *
 * 红线：主相册（所有/视频/相机/截图/录屏）每次媒体重扫无条件重建，删了必复活；
 * 分类相册是虚拟聚合、磁盘无目录。两者都不允许删（按钮置灰）。
 */
class AlbumDeleteGuardTest {

    private fun album(name: String, type: AlbumType, driveId: String? = null) =
        Album(id = name, name = name, coverImage = 0, count = 1, type = type, cloudDriveId = driveId)

    @Test
    fun `自定义相册可删`() {
        assertThat(AlbumMetadataManager.canDeleteAlbums(listOf(album("旅行", AlbumType.CUSTOM)))).isTrue()
    }

    @Test
    fun `云相册可删`() {
        assertThat(AlbumMetadataManager.canDeleteAlbums(listOf(album("云相册", AlbumType.CLOUD, "drive1")))).isTrue()
    }

    @Test
    fun `主相册不可删`() {
        listOf("所有", "视频", "相机", "截图", "录屏").forEach { name ->
            assertThat(AlbumMetadataManager.canDeleteAlbums(listOf(album(name, AlbumType.MAIN))))
                .isFalse()
        }
    }

    @Test
    fun `分类相册不可删`() {
        assertThat(AlbumMetadataManager.canDeleteAlbums(listOf(album("分类相册", AlbumType.GROUPED)))).isFalse()
    }

    @Test
    fun `混选含主相册则整体不可删`() {
        val mixed = listOf(album("旅行", AlbumType.CUSTOM), album("所有", AlbumType.MAIN))
        assertThat(AlbumMetadataManager.canDeleteAlbums(mixed)).isFalse()
    }

    @Test
    fun `空选不可删`() {
        assertThat(AlbumMetadataManager.canDeleteAlbums(emptyList())).isFalse()
    }

    @Test
    fun `多选全为自定义或云则可删`() {
        val all = listOf(
            album("旅行", AlbumType.CUSTOM),
            album("云相册", AlbumType.CLOUD, "drive1")
        )
        assertThat(AlbumMetadataManager.canDeleteAlbums(all)).isTrue()
    }
}
