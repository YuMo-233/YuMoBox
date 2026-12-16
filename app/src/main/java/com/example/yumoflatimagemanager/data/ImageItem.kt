package com.example.yumoflatimagemanager.data

import android.net.Uri
import java.io.Serializable

/**
 * 图片/视频项目数据模型
 *
 * 云同步维度（阶段二，仅图片）：[cloudState] 标识本地/云端关系；[CLOUD_ONLY][CloudState.CLOUD_ONLY]
 * 的条目本机无文件，其 [uri] 是合成协议 `yumocloud://<remoteId>`。凡"必须真实文件"的访问
 * （读字节、EXIF、分享、复制、水印等）必须先经 [requireLocalUri] 拦下，不得直接使用 [uri]。
 */
data class ImageItem(
    val id: String,
    val uri: Uri,
    val isVideo: Boolean = false,
    val albumId: String,
    val name: String? = null,
    // 添加排序相关的字段
    val captureTime: Long = 0L,       // 拍摄时间
    val modifyTime: Long = 0L,        // 修改时间
    val createTime: Long = 0L,        // 创建时间
    val size: Long = 0L,              // 文件大小（字节）
    // 云同步维度
    val cloudState: CloudState = CloudState.LOCAL,
    /** 云端 Graph driveItem id（云图身份；本地项为 null）。 */
    val remoteId: String? = null
) : Serializable {

    /** 是否"纯云"（本机无文件，uri 为合成协议）。 */
    val isCloudOnly: Boolean get() = cloudState == CloudState.CLOUD_ONLY

    /**
     * 取"必须真实文件"场景下的可用 Uri。
     *
     * 云图（[isCloudOnly]）没有本地文件，调用方本就是错的——直接抛错让它**暴露**，而不是
     * 返回一个会静默失败（openInputStream 返回 null）的假 Uri。这样"漏加守卫"会在开发期
     * 立即被发现，而不是悄悄产出错误结果。
     *
     * 用途：所有读字节/EXIF/分享/复制/水印/改时间的入口先调它，或先用 [isCloudOnly] 分支
     * "先下载"。前者用于"根本不该走到这"的路径，后者用于"云图应支持"的路径。
     */
    fun requireLocalUri(): Uri {
        check(!isCloudOnly) {
            "云图无本地文件，不能直接当作真实 Uri 使用（id=$id remoteId=$remoteId）。" +
                "请先用 isCloudOnly 分支：需要真实文件的操对应先下载，或明确跳过云图。"
        }
        return uri
    }

    // 创建一个用于缓存的版本，不包含Uri
    fun toCacheable(): ImageItemCacheable {
        return ImageItemCacheable(
            id = id,
            uriString = uri.toString(),
            isVideo = isVideo,
            albumId = albumId,
            name = name,
            captureTime = captureTime,
            modifyTime = modifyTime,
            createTime = createTime,
            size = size,
            cloudState = cloudState,
            remoteId = remoteId
        )
    }

    companion object {
        fun fromCacheable(cacheable: ImageItemCacheable): ImageItem {
            return ImageItem(
                id = cacheable.id,
                uri = Uri.parse(cacheable.uriString),
                isVideo = cacheable.isVideo,
                albumId = cacheable.albumId,
                name = cacheable.name,
                captureTime = cacheable.captureTime,
                modifyTime = cacheable.modifyTime,
                createTime = cacheable.createTime,
                size = cacheable.size,
                cloudState = cacheable.cloudState,
                remoteId = cacheable.remoteId
            )
        }
    }
}

// 用于缓存的图片数据类，不包含Uri对象
data class ImageItemCacheable(
    val id: String,
    val uriString: String,
    val isVideo: Boolean = false,
    val albumId: String,
    val name: String? = null,
    val captureTime: Long = 0L,
    val modifyTime: Long = 0L,
    val createTime: Long = 0L,
    val size: Long = 0L,
    val cloudState: CloudState = CloudState.LOCAL,
    val remoteId: String? = null
) : Serializable
