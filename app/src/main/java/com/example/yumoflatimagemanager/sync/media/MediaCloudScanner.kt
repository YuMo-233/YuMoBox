package com.example.yumoflatimagemanager.sync.media

import android.net.Uri
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.graph.DriveItemDto
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * 把 Graph 的 `{ROOT}/album/` 响应映射成缓存模型与 [ImageItem]（云图）。纯函数，便于单测。
 *
 * 云图身份 = Graph `driveItem.id`（不可变）。界面用的相册 id 前缀 `cloud_` 与之拼接，
 * 避免与本地相册（bucket 名）撞车。
 */
object MediaCloudScanner {

    /** 云相册在界面层的 id 前缀，与本地相册名区分开。 */
    const val CLOUD_ALBUM_ID_PREFIX = "cloud_"

    /** 相册 id（界面层）→ 云端 driveItem id。 */
    fun cloudDriveIdOf(albumId: String): String? =
        albumId.removePrefix(CLOUD_ALBUM_ID_PREFIX)
            .takeIf { it != albumId && it.isNotEmpty() }

    /** 云端 driveItem id → 相册 id（界面层）。 */
    fun albumIdOf(cloudDriveId: String): String = "$CLOUD_ALBUM_ID_PREFIX$cloudDriveId"

    /**
     * 相册文件夹项 → [CachedCloudAlbum]（images 留空，由 [buildAlbumImages] 填）。
     * @param item 必须是 folder 项。
     */
    fun toCachedAlbum(item: DriveItemDto): CachedCloudAlbum? {
        val id = item.id ?: return null
        val name = item.name ?: return null
        return CachedCloudAlbum(
            cloudDriveId = id,
            name = name,
            childCount = item.folder?.childCount ?: 0
        )
    }

    /**
     * 某个相册下的子项（图片文件）→ 缓存条目列表。
     * 只收"文件"项（有 `file` facet、无 `folder`）；跳过子目录（P0 不支持嵌套相册）。
     */
    fun buildAlbumImages(items: List<DriveItemDto>): List<CachedCloudImage> =
        items.filter { it.folder == null && it.file != null }
            .mapNotNull { item ->
                val id = item.id ?: return@mapNotNull null
                CachedCloudImage(
                    remoteId = id,
                    name = item.name ?: id,
                    size = item.size ?: 0,
                    eTag = item.eTag ?: "",
                    captureMillis = captureMillisOf(item)
                ).apply {
                    isVideo = item.file?.mimeType?.startsWith("video/") == true
                }
            }

    /**
     * 云图基准时间（毫秒）：优先客户端 `fileSystemInfo.createdDateTime`（上传写入的拍摄时间），
     * 缺失则退到服务端 `lastModifiedDateTime`。两者都解析失败返回 0（排序靠后，与本地一致处理）。
     */
    fun captureMillisOf(item: DriveItemDto): Long {
        val iso = item.fileSystemInfo?.createdDateTime ?: item.lastModifiedDateTime ?: return 0
        return try {
            Instant.parse(iso).toEpochMilli()
        } catch (e: DateTimeParseException) {
            0
        }
    }

    /**
     * 缓存条目 → [ImageItem]（纯云态）。`uri` 是合成协议 `yumocloud://<remoteId>`。
     * @param albumName 所属相册名（写入 `albumId`，供相册页按名归属）。
     */
    fun toImageItem(cached: CachedCloudImage, albumName: String): ImageItem = ImageItem(
        id = "cloud_${cached.remoteId}",
        uri = CloudUri.of(cached.remoteId),
        isVideo = cached.isVideo,
        albumId = albumName,
        name = cached.name,
        captureTime = cached.captureMillis,
        modifyTime = cached.captureMillis,
        createTime = cached.captureMillis,
        size = cached.size,
        cloudState = CloudState.CLOUD_ONLY,
        remoteId = cached.remoteId
    )

    /** 从合成 uri 取云端 id（供封面/详情按 id 拉缩略图）。 */
    fun remoteIdOfUri(uri: Uri): String? = CloudUri.remoteIdOf(uri)
}
