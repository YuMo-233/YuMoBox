package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.cloud.CloudRef

/**
 * 查看器里缩略图本地 URI 到完整云端身份的登记表（进程内）。
 *
 * 为什么要它：查看器只拿得到 uri（缩略图本地文件），放大超档时需反查原图 remoteId 去下载。
 * 打开云图时由 [com.example.yumoflatimagemanager.MainViewModel.openCloudImage] 登记，
 * 查看器的放大触发解析器据此反查。仅当前进程有效，查看器复用足够。
 */
object CloudViewUriMap {

    // 相邻页也需要按预览反查原图，逐项登记时避免反复复制整张表。
    private val map = java.util.concurrent.ConcurrentHashMap<String, CloudRef>()

    /** 已知是视频的 uri（云端视频直链末段无扩展名，查看器靠它区分视频/图片）。 */
    @Volatile
    private var videoUris: Set<String> = emptySet()

    fun register(uri: String, ref: CloudRef) {
        map[uri] = ref
    }

    fun register(uri: String, remoteId: String) = register(uri, CloudUri.oneDriveRef(remoteId))

    fun refOf(uri: String): CloudRef? = map[uri]

    fun remoteIdOf(uri: String): String? = refOf(uri)?.remoteId

    fun registerVideo(uri: String) {
        videoUris = videoUris + uri
    }

    fun isVideo(uri: String): Boolean = uri in videoUris
}
