package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.graph.DriveItemDto
import com.example.yumoflatimagemanager.graph.FileFacet
import com.example.yumoflatimagemanager.graph.FileSystemInfoDto
import com.example.yumoflatimagemanager.graph.FolderFacet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 云媒体扫描映射的纯逻辑：目录/子项 → 缓存模型与云图 ImageItem。
 * 保序的关键——captureMillis 取自客户端 createdDateTime（见 ADR 0031）。
 */
class MediaCloudScannerTest {

    private fun folder(id: String, name: String, childCount: Int? = null) = DriveItemDto(
        id = id, name = name, folder = FolderFacet(childCount = childCount)
    )

    private fun image(
        id: String, name: String, size: Long = 100,
        created: String? = null, modified: String? = "2026-11-09T07:00:00Z"
    ) = DriveItemDto(
        id = id, name = name, size = size, eTag = "etag-$id",
        lastModifiedDateTime = modified,
        file = FileFacet(mimeType = "image/jpeg"),
        fileSystemInfo = created?.let { FileSystemInfoDto(createdDateTime = it) }
    )

    @Test
    fun `相册 id 与 driveId 互转且可判空`() {
        assertEquals("cloud_ABC", MediaCloudScanner.albumIdOf("ABC"))
        assertEquals("ABC", MediaCloudScanner.cloudDriveIdOf("cloud_ABC"))
        // 本地相册名（无前缀）不解析成云 id
        assertNull(MediaCloudScanner.cloudDriveIdOf("相机"))
        assertNull(MediaCloudScanner.cloudDriveIdOf("cloud_"))
    }

    @Test
    fun `toCachedAlbum 取 id 名 子项数`() {
        val a = MediaCloudScanner.toCachedAlbum(folder("F1", "旅行", 5))!!
        assertEquals("F1", a.cloudDriveId)
        assertEquals("旅行", a.name)
        assertEquals(5, a.childCount)
    }

    @Test
    fun `toCachedAlbum 缺 id 或名返回 null`() {
        assertNull(MediaCloudScanner.toCachedAlbum(DriveItemDto(name = "x", folder = FolderFacet())))
        assertNull(MediaCloudScanner.toCachedAlbum(DriveItemDto(id = "F1", folder = FolderFacet())))
    }

    @Test
    fun `buildAlbumImages 只收文件 跳过子目录`() {
        val items = listOf(
            image("I1", "a.jpg"),
            folder("F2", "子目录"),
            image("I2", "b.jpg")
        )
        val imgs = MediaCloudScanner.buildAlbumImages(items)
        assertEquals(listOf("I1", "I2"), imgs.map { it.remoteId })
    }

    @Test
    fun `captureMillis 优先客户端 createdDateTime`() {
        // 拍摄时间（created）与服务端 modified 不同：必须取 created，否则下载后顺序会错
        val item = image("I1", "a.jpg", created = "2020-01-02T03:04:05Z", modified = "2026-11-09T07:00:00Z")
        assertEquals(
            java.time.Instant.parse("2020-01-02T03:04:05Z").toEpochMilli(),
            MediaCloudScanner.captureMillisOf(item)
        )
    }

    @Test
    fun `captureMillis 无 created 时回退 modified`() {
        val item = image("I1", "a.jpg", created = null, modified = "2026-11-09T07:00:00Z")
        assertEquals(
            java.time.Instant.parse("2026-11-09T07:00:00Z").toEpochMilli(),
            MediaCloudScanner.captureMillisOf(item)
        )
    }

    @Test
    fun `captureMillis 都缺失或非法返回 0`() {
        assertEquals(0, MediaCloudScanner.captureMillisOf(image("I1", "a.jpg", created = null, modified = null)))
        assertEquals(0, MediaCloudScanner.captureMillisOf(image("I2", "b.jpg", created = "不是时间", modified = null)))
    }

    @Test
    fun `buildAlbumImages 保留 created 与 size 供上层映射`() {
        val cached = MediaCloudScanner.buildAlbumImages(
            listOf(image("I1", "a.jpg", size = 42, created = "2020-01-02T03:04:05Z"))
        ).first()
        assertEquals("I1", cached.remoteId)
        assertEquals(42L, cached.size)
        assertEquals(
            java.time.Instant.parse("2020-01-02T03:04:05Z").toEpochMilli(),
            cached.captureMillis
        )
    }

    @Test
    fun `lastModifiedMillis 优先客户端 fileSystemInfo 的 lastModifiedDateTime`() {
        // created 与 modified 不同：lastModifiedMillis 必须取 fileSystemInfo 里的 modified
        val item = DriveItemDto(
            id = "I1", name = "a.jpg", eTag = "e",
            lastModifiedDateTime = "2026-11-09T07:00:00Z",
            file = FileFacet(mimeType = "image/jpeg"),
            fileSystemInfo = FileSystemInfoDto(
                createdDateTime = "2020-01-02T03:04:05Z",
                lastModifiedDateTime = "2019-05-05T05:05:05Z"
            )
        )
        assertEquals(
            java.time.Instant.parse("2019-05-05T05:05:05Z").toEpochMilli(),
            MediaCloudScanner.lastModifiedMillisOf(item)
        )
    }

    @Test
    fun `lastModifiedMillis 退顶层 modified，非法返回 0`() {
        val noFs = DriveItemDto(id = "I1", name = "a.jpg", lastModifiedDateTime = "2019-05-05T05:05:05Z")
        assertEquals(
            java.time.Instant.parse("2019-05-05T05:05:05Z").toEpochMilli(),
            MediaCloudScanner.lastModifiedMillisOf(noFs)
        )
        assertEquals(0, MediaCloudScanner.lastModifiedMillisOf(DriveItemDto(id = "I2", name = "b.jpg")))
    }

    @Test
    fun `lastModifiedMillis 填充进缓存条目`() {
        val cached = MediaCloudScanner.buildAlbumImages(
            listOf(
                DriveItemDto(
                    id = "I1", name = "a.jpg", eTag = "e",
                    lastModifiedDateTime = "2026-11-09T07:00:00Z",
                    file = FileFacet(mimeType = "image/jpeg"),
                    fileSystemInfo = FileSystemInfoDto(
                        createdDateTime = "2020-01-02T03:04:05Z",
                        lastModifiedDateTime = "2019-05-05T05:05:05Z"
                    )
                )
            )
        ).first()
        assertEquals(
            java.time.Instant.parse("2019-05-05T05:05:05Z").toEpochMilli(),
            cached.lastModifiedMillis
        )
    }
}
