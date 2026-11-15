package com.example.yumoflatimagemanager.feature.filter.manager

import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ImageItem
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 疑似云图判定（阶段二 T6）：大小命中标签候选尺寸、但因无 cloudId 且算不出哈希而无法确认的云图。
 * 依赖 android.net.Uri（CloudUri），故走 Robolectric。
 */
@RunWith(RobolectricTestRunner::class)
class CloudSuspectedTest {

    private fun cloudItem(id: String, size: Long) = ImageItem(
        id = "cloud_$id",
        uri = CloudUri.of(id),
        albumId = "相册",
        size = size,
        cloudState = CloudState.CLOUD_ONLY,
        remoteId = id
    )

    private fun localItem(id: String, size: Long) = ImageItem(
        id = "local_$id",
        uri = android.net.Uri.parse("content://media/$id"),
        albumId = "相册",
        size = size,
        cloudState = CloudState.LOCAL
    )

    @Test
    fun `疑似只收大小命中候选的云图`() {
        val clouds = listOf(cloudItem("a", 100L), cloudItem("b", 999L))
        val suspected = FilterEngine.suspectedCloudOf(clouds, setOf(100L, 200L))
        assertThat(suspected.map { it.remoteId }).containsExactly("a")
    }

    @Test
    fun `本地图永不进疑似`() {
        val items = listOf(localItem("x", 100L))
        assertThat(FilterEngine.suspectedCloudOf(items, setOf(100L))).isEmpty()
    }

    @Test
    fun `大小未知的云图不判疑似`() {
        val clouds = listOf(cloudItem("a", 0L))
        assertThat(FilterEngine.suspectedCloudOf(clouds, setOf(0L, 100L))).isEmpty()
    }

    @Test
    fun `候选尺寸为空时不判疑似`() {
        val clouds = listOf(cloudItem("a", 100L))
        assertThat(FilterEngine.suspectedCloudOf(clouds, emptySet())).isEmpty()
    }

    @Test
    fun `云图识别为纯云态`() {
        // 回归背景：FilterEngine.identityOrNull 对云图提前短路返回 null（不调 identityOf）。
        // 因为云图合成 uri 无 provider，identityOf 内部 openInputStream 必抛；若不短路，
        // 混入云图的相册一点标签过滤就崩（"所有"聚合含云图后必现）。
        val cloud = cloudItem("a", 100L)
        assertThat(cloud.isCloudOnly).isTrue()
        assertThat(cloud.uri.toString()).startsWith("yumocloud://")
    }

    // ==================== addressHitVerdict：云图跳过大小复核 ====================
    // 真机回归：档案 size 来自本地（写 EXIF 后 550），云图 size 来自云端（267），
    // 地址命中却因大小不符被丢 → 必须在 cloudId 命中时直接放行。

    @Test
    fun `云图地址命中即使大小不符也放行`() {
        val cloud = cloudItem("a", 267L)
        val cloudUri = cloud.uri.toString()
        val verdict = FilterEngine.addressHitVerdictPure(
            image = cloud,
            uriSet = setOf(cloudUri),
            addressToSize = mapOf(cloudUri to 550L) // 档案记的是写 EXIF 后的 550
        )
        assertThat(verdict).isEqualTo(FilterEngine.AddressVerdict.CLOUD_CONFIRMED)
    }

    @Test
    fun `本地图地址命中但大小不符需复核`() {
        val local = localItem("x", 267L)
        val uri = local.uri.toString()
        val verdict = FilterEngine.addressHitVerdictPure(
            image = local,
            uriSet = setOf(uri),
            addressToSize = mapOf(uri to 550L)
        )
        assertThat(verdict).isEqualTo(FilterEngine.AddressVerdict.SIZE_MISMATCH)
    }

    @Test
    fun `本地图地址命中且大小一致则通过`() {
        val local = localItem("y", 550L)
        val uri = local.uri.toString()
        assertThat(
            FilterEngine.addressHitVerdictPure(local, setOf(uri), mapOf(uri to 550L))
        ).isEqualTo(FilterEngine.AddressVerdict.CONFIRMED)
    }

    @Test
    fun `地址命中但档案无大小走NO_SIZE`() {
        // 老数据：地址命中、档案没记大小 → 仍是成员，但标记出来后要当场算哈希回填
        val local = localItem("n", 123L)
        val uri = local.uri.toString()
        assertThat(
            FilterEngine.addressHitVerdictPure(local, setOf(uri), emptyMap())
        ).isEqualTo(FilterEngine.AddressVerdict.NO_SIZE)
    }

    @Test
    fun `地址未命中返回MISS`() {
        val local = localItem("z", 100L)
        assertThat(
            FilterEngine.addressHitVerdictPure(local, setOf("other"), emptyMap())
        ).isEqualTo(FilterEngine.AddressVerdict.MISS)
    }
}
