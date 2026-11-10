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
}
