package com.example.yumoflatimagemanager.sync.media

import android.net.Uri
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.ImageItem
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 按需下载的目标解析：只认 `remoteId`，**不列云端目录**（旧实现按相册名列目录反查，任何偏差就整批判失败）。
 */
@RunWith(RobolectricTestRunner::class)
class CloudDownloadPlanTest {

    private fun cloudItem(
        remoteId: String = "R1",
        name: String? = "IMG_1.jpg",
        album: String = "相册A",
        captureTime: Long = 111L,
        modifyTime: Long = 222L,
        isVideo: Boolean = false
    ) = ImageItem(
        id = "cloud_$remoteId",
        uri = Uri.parse("yumocloud://$remoteId"),
        isVideo = isVideo,
        albumId = album,
        name = name,
        captureTime = captureTime,
        modifyTime = modifyTime,
        createTime = captureTime,
        cloudState = CloudState.CLOUD_ONLY,
        remoteId = remoteId
    )

    private fun cached(
        remoteId: String,
        name: String,
        captureMillis: Long,
        captureTrusted: Boolean,
        lastModifiedMillis: Long,
        isVideo: Boolean = false
    ) = CachedCloudImage(
        remoteId = remoteId, name = name, captureMillis = captureMillis,
        captureTrusted = captureTrusted, lastModifiedMillis = lastModifiedMillis
    ).apply { this.isVideo = isVideo }

    // ── 无缓存条目：只靠条目自带的 remoteId / name / 时间即可解析（旧实现这里要先列目录） ──

    @Test
    fun `无缓存条目时 只靠条目自带字段解析出下载计划`() {
        val item = cloudItem(remoteId = "R9", name = "IMG_9.jpg", album = "相册B", captureTime = 1000, modifyTime = 2000)
        val plan = CloudDownloadPlan.of(item, "R9", cached = null)
        assertThat(plan.remoteId).isEqualTo("R9")
        assertThat(plan.albumName).isEqualTo("相册B")
        assertThat(plan.fileName).isEqualTo("IMG_9.jpg")
        assertThat(plan.hint.takenMillis).isEqualTo(1000)
        assertThat(plan.hint.modifiedMillis).isEqualTo(2000)
        assertThat(plan.hint.isVideo).isFalse()
    }

    @Test
    fun `条目没有名字时 文件名退回 cloud_remoteId`() {
        val item = cloudItem(remoteId = "R9", name = null)
        assertThat(CloudDownloadPlan.of(item, "R9", null).fileName).isEqualTo("cloud_R9")
    }

    @Test
    fun `无缓存时 可信标记保守取 false 不写 EXIF`() {
        val item = cloudItem(remoteId = "R9", name = "a.jpg", captureTime = 12345)
        assertThat(CloudDownloadPlan.of(item, "R9", null).hint.takenTrusted).isFalse()
    }

    // ── 有缓存条目：时间/相册名/文件名都吃缓存清单（reconcile / pin 同款口径） ──

    @Test
    fun `有缓存条目时 用缓存里的相册真名 与 可信拍摄时间`() {
        // 条目上的 albumId 是缓存里的**相册名**，但云端可能已把它移走/改名：缓存清单才是权威。
        val item = cloudItem(remoteId = "R9", name = "旧名.jpg", album = "旧相册", captureTime = 0)
        val entry = cached("R9", "真实名.jpg", 1700000000000L, true, 1700000009000L, isVideo = true)
        val plan = CloudDownloadPlan.of(item, "R9", "真实相册" to entry)
        assertThat(plan.albumName).isEqualTo("真实相册")
        assertThat(plan.fileName).isEqualTo("真实名.jpg")
        assertThat(plan.hint.takenMillis).isEqualTo(1700000000000L)
        assertThat(plan.hint.takenTrusted).isTrue()
        assertThat(plan.hint.modifiedMillis).isEqualTo(1700000009000L)
        assertThat(plan.hint.isVideo).isTrue()
        assertThat(plan.remoteId).isEqualTo("R9")
    }

    @Test
    fun `缓存条目没名字时 退回条目名`() {
        val item = cloudItem(remoteId = "R9", name = "占位名.jpg")
        val entry = cached("R9", "", 0L, false, 0L)
        assertThat(CloudDownloadPlan.of(item, "R9", "相册A" to entry).fileName).isEqualTo("占位名.jpg")
    }

    @Test
    fun `缓存相册名为空时 退回条目 albumId`() {
        val item = cloudItem(remoteId = "R9", album = "条目相册")
        val entry = cached("R9", "a.jpg", 0L, false, 0L)
        assertThat(CloudDownloadPlan.of(item, "R9", "" to entry).albumName).isEqualTo("条目相册")
    }

    // ── index：缓存清单 → remoteId 索引（跨相册） ──

    @Test
    fun `index 跨相册按 remoteId 建索引`() {
        val albums = mapOf(
            "drive_A" to CachedCloudAlbum(
                cloudDriveId = "drive_A", name = "相册A",
                images = mutableListOf(cached("R1", "a.jpg", 1L, true, 2L))
            ),
            "drive_B" to CachedCloudAlbum(
                cloudDriveId = "drive_B", name = "相册B",
                images = mutableListOf(cached("R2", "b.jpg", 3L, true, 4L))
            )
        )
        val index = CloudDownloadPlan.index(albums)
        assertThat(index.keys).containsExactly("R1", "R2")
        assertThat(index["R1"]?.first).isEqualTo("相册A")
        assertThat(index["R2"]?.first).isEqualTo("相册B")
    }

    @Test
    fun `index 不索引空 remoteId`() {
        val albums = mapOf(
            "d" to CachedCloudAlbum(
                name = "相册A",
                images = mutableListOf(cached("", "x.jpg", 1L, true, 2L))
            )
        )
        assertThat(CloudDownloadPlan.index(albums)).isEmpty()
    }

    @Test
    fun `缓存清单里没有的图 也能按 remoteId 解析`() {
        // 回归断言：解析只依赖条目与缓存清单，remoteId 原样透传给下载（旧实现会按相册名拼出
        // `{ROOT}/album/<名>` 再列目录，见 CloudDownloadPlan 类注释）。
        val item = cloudItem(remoteId = "R7", name = "c.jpg", album = "相册C")
        val index = CloudDownloadPlan.index(
            mapOf(
                "d" to CachedCloudAlbum(
                    name = "别的相册",
                    images = mutableListOf(cached("R1", "a.jpg", 1L, true, 2L))
                )
            )
        )
        val plan = CloudDownloadPlan.of(item, "R7", index["R7"])
        assertThat(plan.remoteId).isEqualTo("R7")
        assertThat(plan.albumName).isEqualTo("相册C")
        assertThat(plan.fileName).isEqualTo("c.jpg")
    }

}
