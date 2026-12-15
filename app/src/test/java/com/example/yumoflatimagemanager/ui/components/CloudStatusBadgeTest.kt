package com.example.yumoflatimagemanager.ui.components

import com.example.yumoflatimagemanager.data.Album
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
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
 * 云状态角标判定（阶段二）。
 *
 * **图片级口径于 2026-11-12 统一**：本地有文件的图一律不画角标（"本地+云"是常态）。
 * 此前只有"经本 App 下载过"的图（落点表有记录）画勾、上传上去的不画，同一状态两种表现，
 * 用户反馈"不统一"。现只标"纯云未下载"与传输态。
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
    fun `本地有文件的图一律不画角标`() {
        // 统一口径：下载来的（带 remoteId）与上传上去的（无 remoteId）表现一致——都不画。
        assertThat(badgeForImage(localImage(remoteId = "R1"))).isNull()
        assertThat(badgeForImage(localImage(remoteId = null))).isNull()
    }

    @Test
    fun `本地图不再因固定态画角标`() {
        // 固定到本机也是"本地有文件"，与其它本地图统一为不画。
        assertThat(badgeForImage(localImage(remoteId = "R1"))).isNull()
    }

    @Test
    fun `传输态优先且为临时态`() {
        // 下载进行中临时显示"同步中"；失败显示错误。下完变本地后角标消失。
        assertThat(badgeForImage(cloudImage(), syncing = true)).isEqualTo(MediaCloudBadge.SYNCING)
        assertThat(badgeForImage(cloudImage(), failed = true)).isEqualTo(MediaCloudBadge.ERROR)
    }

    @Test
    fun `只有下载目标才显示同步中`() {
        val img = cloudImage() // remoteId = R1
        assertThat(isSyncingTarget(img, downloadInProgress = true, targetRemoteIds = setOf("R1"))).isTrue()
        // 同页其它未下载云图（非本次目标）→ 不显示：否则整页云图都会变"下载中"（真机 bug）
        assertThat(isSyncingTarget(img, downloadInProgress = true, targetRemoteIds = setOf("R9"))).isFalse()
        // 没在下载 / 本地图（无 remoteId）→ 不显示
        assertThat(isSyncingTarget(img, downloadInProgress = false, targetRemoteIds = setOf("R1"))).isFalse()
        assertThat(isSyncingTarget(localImage(), downloadInProgress = true, targetRemoteIds = setOf("R1"))).isFalse()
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

    // ==================== 渲染层颜色映射（badgeTintColor，纯函数） ====================

    @Test
    fun `错误角标用错误色`() {
        // 变异体 `MediaCloudBadge.ERROR -> scheme.primary` 靠这条钉死：错误态必须取主题的错误色，不是主色。
        val light = lightColorScheme()
        assertThat(badgeTintColor(MediaCloudBadge.ERROR, light)).isEqualTo(light.error)
        assertThat(badgeTintColor(MediaCloudBadge.ERROR, light)).isNotEqualTo(light.primary)
        // 深色主题同样取当前主题的错误色，不是写死的某个红。
        val dark = darkColorScheme()
        assertThat(badgeTintColor(MediaCloudBadge.ERROR, dark)).isEqualTo(dark.error)
    }

    @Test
    fun `本地可用与已固定用主题色`() {
        val scheme = lightColorScheme()
        assertThat(badgeTintColor(MediaCloudBadge.LOCAL_AVAILABLE, scheme)).isEqualTo(scheme.primary)
        assertThat(badgeTintColor(MediaCloudBadge.PINNED, scheme)).isEqualTo(scheme.primary)
    }

    @Test
    fun `仅联机混合同步用固定蓝`() {
        // OneDrive「仅联机」固定蓝，不随主题色走；仅联机 / 混合 / 同步中三种状态共用。
        val scheme = lightColorScheme()
        val fixedBlue = Color(0xFF2B7CD3)
        assertThat(badgeTintColor(MediaCloudBadge.CLOUD_ONLY, scheme)).isEqualTo(fixedBlue)
        assertThat(badgeTintColor(MediaCloudBadge.MIXED, scheme)).isEqualTo(fixedBlue)
        assertThat(badgeTintColor(MediaCloudBadge.SYNCING, scheme)).isEqualTo(fixedBlue)
    }

    @Test
    fun `六种角标状态颜色映射全覆盖`() {
        // 逐条钉死，并校验映射表覆盖全部枚举值（新增状态若掉进 else 分支，这里会先报「漏一条」）。
        val scheme = darkColorScheme()
        val fixedBlue = Color(0xFF2B7CD3)
        val expected = mapOf(
            MediaCloudBadge.CLOUD_ONLY to fixedBlue,
            MediaCloudBadge.MIXED to fixedBlue,
            MediaCloudBadge.SYNCING to fixedBlue,
            MediaCloudBadge.ERROR to scheme.error,
            MediaCloudBadge.LOCAL_AVAILABLE to scheme.primary,
            MediaCloudBadge.PINNED to scheme.primary
        )
        assertThat(expected.keys).containsExactlyElementsIn(MediaCloudBadge.values().toList())
        expected.forEach { (badge, color) ->
            assertThat(badgeTintColor(badge, scheme)).isEqualTo(color)
        }
    }
}
