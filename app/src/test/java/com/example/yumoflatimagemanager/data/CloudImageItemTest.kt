package com.example.yumoflatimagemanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 云图地基：合成 uri（[CloudUri]）与 [ImageItem] 云字段往返（Robolectric 需要 Android 的 Uri）。
 * 对应 ADR 0031 表示方案 A 的地基。
 */
@RunWith(RobolectricTestRunner::class)
class CloudImageItemTest {

    @Test
    fun `CloudUri 可解析出 remoteId`() {
        val uri = CloudUri.of("ABC!123")
        assertEquals("yumocloud", uri.scheme)
        assertEquals("ABC!123", CloudUri.remoteIdOf(uri))
        assertTrue(CloudUri.isCloud(uri))
    }

    @Test
    fun `普通 uri 不被当作云图`() {
        val uri = CloudUri.of("x") // 造一个非云 scheme
        assertFalse(CloudUri.isCloud(android.net.Uri.parse("content://media/1")))
        assertNull(CloudUri.remoteIdOf(android.net.Uri.parse("content://media/1")))
        assertEquals("x", CloudUri.remoteIdOf(uri))
    }

    @Test
    fun `云图的 uri toString 与标签云图槽逐字一致`() {
        // 关键不变量：ImageItem.uri.toString() 必须与 TagData.ImageIdentity.cloudId 存储的
        // 字符串完全一致，否则 FilterEngine 的 uriSet 匹配会落空、云图被静默丢。
        val id = "01ABC!s123"
        val image = cloudImage(id)
        assertEquals("yumocloud://ONEDRIVE/od_default/$id", image.uri.toString())

        val tag = com.example.yumoflatimagemanager.data.model.TagData(id = 1, name = "t")
        tag.recordAddress("h1", image.uri.toString())
        assertTrue(image.uri.toString() in tag.addressesOf("h1"))
    }

    @Test
    fun `isCloudOnly 与 requireLocalUri`() {
        val cloud = cloudImage("id1")
        assertTrue(cloud.isCloudOnly)
        assertThrows(IllegalStateException::class.java) { cloud.requireLocalUri() }

        val local = ImageItem(id = "1", uri = android.net.Uri.parse("content://media/1"), albumId = "a")
        assertFalse(local.isCloudOnly)
        assertEquals(local.uri, local.requireLocalUri())
    }

    @Test
    fun `toCacheable fromCacheable 保留云字段`() {
        val cloud = cloudImage("id9")
        val back = ImageItem.fromCacheable(cloud.toCacheable())
        assertEquals(CloudState.CLOUD_ONLY, back.cloudState)
        assertEquals("id9", back.remoteId)
        assertEquals(cloud.uri, back.uri)

        val local = ImageItem(id = "1", uri = android.net.Uri.parse("file:///a.jpg"), albumId = "a")
        val localBack = ImageItem.fromCacheable(local.toCacheable())
        assertEquals(CloudState.LOCAL, localBack.cloudState)
        assertNull(localBack.remoteId)
    }

    @Test
    fun `Album 云字段往返`() {
        val album = Album(
            id = "cloud_XYZ", name = "旅行", coverImage = 0, count = 3,
            type = AlbumType.CLOUD, cloudDriveId = "XYZ"
        )
        assertTrue(album.isCloudOnly)
        val back = Album.fromCacheable(album.toCacheable())
        assertEquals("XYZ", back.cloudDriveId)
        assertEquals(AlbumType.CLOUD, back.type)
    }

    @Test
    fun `MediaCloudScanner toImageItem 生成纯云态与合成 uri`() {
        val cached = com.example.yumoflatimagemanager.data.CachedCloudImage(
            remoteId = "I1", name = "a.jpg", size = 42, eTag = "e",
            captureMillis = 1577934245000L
        )
        val item = com.example.yumoflatimagemanager.sync.media.MediaCloudScanner
            .toImageItem(cached, albumName = "旅行")
        assertTrue(item.isCloudOnly)
        assertEquals(CloudState.CLOUD_ONLY, item.cloudState)
        assertEquals("I1", item.remoteId)
        assertEquals("旅行", item.albumId)
        assertEquals(42L, item.size)
        assertEquals(1577934245000L, item.captureTime)
        assertEquals("yumocloud://ONEDRIVE/od_default/I1", item.uri.toString())
    }

    @Test
    fun `MediaCloudScanner toImageItem modifyTime 用 lastModifiedMillis`() {
        val cached = CachedCloudImage(
            remoteId = "I1", name = "a.jpg", size = 42, eTag = "e",
            captureMillis = 1577934245000L, lastModifiedMillis = 1548000000000L
        )
        val item = com.example.yumoflatimagemanager.sync.media.MediaCloudScanner
            .toImageItem(cached, albumName = "旅行")
        assertEquals(1548000000000L, item.modifyTime)
        assertEquals(1577934245000L, item.captureTime)
    }

    private fun cloudImage(remoteId: String) = ImageItem(
        id = "cloud_$remoteId",
        uri = CloudUri.of(remoteId),
        albumId = "旅行",
        cloudState = CloudState.CLOUD_ONLY,
        remoteId = remoteId
    )
}
