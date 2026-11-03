package com.example.yumoflatimagemanager.media

import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.ImageItem
import java.io.File

/**
 * 移动后的相册归属判定。
 *
 * 为什么需要：跨相册移动时界面会把图片从当前视图移除（乐观更新），以便用户立刻感知到
 * "它已经走了"。但"所有""视频"、包含目标相册的分类相册在移动后**仍然包含**这张图，
 * 移除只会让它凭空消失一段时间再回来。是否移除必须由"移动后是否仍属于当前相册"决定，
 * 而不是一律移除。
 *
 * 规则依据：
 * - 扫描相册的 `Album.id` 等于 `ImageItem.albumId`（MediaStore 的 BUCKET_DISPLAY_NAME）。
 * - 私密相册的 id 与 albumId 都不带 `.` 前缀，因此目标目录 basename 要先去点。
 * - 标签虚拟相册按图片地址（路径/uri）匹配，移动会换地址，故必然离开。
 */
object AlbumMembership {

    /**
     * 目标相册目录的归一化名：用于与 [ImageItem.albumId] 比较。
     * 私密目录以 `.` 开头，而 albumId 不带点，故去前缀。
     */
    fun folderNameOf(targetAlbumPath: String): String =
        File(targetAlbumPath).name.removePrefix(".")

    /**
     * 移动后该图片是否仍属于 [currentAlbum]。
     *
     * @param imageAlbumId 图片所属文件夹名（[ImageItem.albumId]）
     * @param targetFolderName [folderNameOf] 的结果
     * @param groupedChildIds 分类相册包含的子相册 id（等于文件夹名）
     */
    /**
     * 该图片（按所属文件夹名）是否属于 [album]。
     * 用于把"移动中"的旧条目补回列表时确认它确实属于当前相册，避免切换相册时串图。
     */
    fun belongsTo(
        album: Album,
        imageAlbumId: String,
        groupedChildIds: List<String>
    ): Boolean = when {
        album.id == "all" -> true
        album.id == "video" -> true
        album.id == "grouped" -> imageAlbumId in groupedChildIds
        album.id.startsWith("tag_") -> false
        album.id == "screenshots" -> AlbumProjection.isScreenshotFolder(imageAlbumId)
        album.id == "screen_recordings" -> AlbumProjection.isScreenRecordingFolder(imageAlbumId)
        else -> imageAlbumId == album.id
    }

    fun staysInAlbum(
        currentAlbum: Album,
        imageAlbumId: String,
        targetFolderName: String,
        groupedChildIds: List<String>
    ): Boolean = when {
        currentAlbum.id == "all" -> true
        currentAlbum.id == "video" -> true
        currentAlbum.id == "grouped" -> targetFolderName in groupedChildIds
        currentAlbum.id.startsWith("tag_") -> false
        currentAlbum.id == "screenshots" -> AlbumProjection.isScreenshotFolder(targetFolderName)
        currentAlbum.id == "screen_recordings" -> AlbumProjection.isScreenRecordingFolder(targetFolderName)
        else -> imageAlbumId == targetFolderName
    }
}
