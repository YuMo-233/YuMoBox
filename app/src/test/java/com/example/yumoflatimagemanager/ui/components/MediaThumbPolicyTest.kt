package com.example.yumoflatimagemanager.ui.components

import android.net.Uri
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.ImageItem
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 缩略图取图来源策略（真机缺陷回归）。
 *
 * 覆盖三类真实故障：
 * - 本地视频格透明（"空气"）→ 必须判 [ThumbSource.LOCAL_VIDEO_FRAME] 抽首帧；
 * - 云端视频格透明 → 必须判 [ThumbSource.CLOUD_THUMB] 走 Graph 缩略图（**不能**误判成本地抽帧）；
 * - 云端图片"跳过" → 云图必须走 [ThumbSource.CLOUD_THUMB]。
 *
 * 走 Robolectric 仅为构造 Uri/ImageItem 环境一致；逻辑本身是纯函数。
 */
@RunWith(RobolectricTestRunner::class)
class MediaThumbPolicyTest {

    private fun image(
        isVideo: Boolean = false,
        cloudOnly: Boolean = false,
    ) = ImageItem(
        id = "id",
        uri = if (cloudOnly) Uri.parse("yumocloud://rid") else Uri.parse("content://x/name"),
        isVideo = isVideo,
        albumId = "a",
        name = "name",
        cloudState = if (cloudOnly) CloudState.CLOUD_ONLY else CloudState.LOCAL,
        remoteId = if (cloudOnly) "rid" else null,
    )

    @Test
    fun `本地图片 走本地图片解码`() {
        assertThat(MediaThumbPolicy.of(image(isVideo = false, cloudOnly = false)))
            .isEqualTo(ThumbSource.LOCAL_IMAGE)
    }

    @Test
    fun `本地视频 抽首帧`() {
        // 真机缺陷：拼图选到本地视频曾显示透明空块
        assertThat(MediaThumbPolicy.of(image(isVideo = true, cloudOnly = false)))
            .isEqualTo(ThumbSource.LOCAL_VIDEO_FRAME)
    }

    @Test
    fun `云端图片 走云端缩略图`() {
        assertThat(MediaThumbPolicy.of(image(isVideo = false, cloudOnly = true)))
            .isEqualTo(ThumbSource.CLOUD_THUMB)
    }

    @Test
    fun `云端视频 走云端缩略图而非本地抽帧`() {
        // 真机缺陷：云端视频格透明。本机无文件，若判成本地抽帧必失败 → 必须落 CLOUD_THUMB
        assertThat(MediaThumbPolicy.of(image(isVideo = true, cloudOnly = true)))
            .isEqualTo(ThumbSource.CLOUD_THUMB)
    }
}
