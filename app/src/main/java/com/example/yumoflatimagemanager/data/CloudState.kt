package com.example.yumoflatimagemanager.data

import android.net.Uri

/**
 * 云同步维度：一条媒体在"本地 ↔ 云端"关系里的状态（阶段二，仅图片）。
 *
 * 与 [ImageItem.uri] 的关系：只有 [CLOUD_ONLY] 的条目本机没有文件，其 `uri` 是**合成协议**
 * （`yumocloud://<remoteId>`，见 [CloudUri]），任何"必须真实文件"的访问都要先拦下。
 */
enum class CloudState {
    /** 纯本地：仅本机有，未上云（未接入，或接入前的状态）。 */
    LOCAL,

    /** 本地有、云端也有：已备份（接入后已上传）。 */
    BACKED_UP,

    /** 纯云：仅云上有，本机无文件（未下载的云图）。`uri` 是合成协议。 */
    CLOUD_ONLY
}

/**
 * 云图的合成 Uri。用独立 scheme 把"云图 id"编码进 Uri，使它像普通 Uri 一样在标签匹配
 * （按 uri 字符串比对）等既有链路里流动——但**不指向任何真实文件**。
 *
 * 为什么做成 Uri：本项目已把"地址"建模为"只是线索、不是身份"（CONTEXT「图片地址」）。
 * 云图 id 作为**第三个地址槽**（与媒体ID、文件路径并列）顺应这个模型，改动最小。
 */
object CloudUri {

    /** 合成 scheme；不会与 `content://` / `file://` 冲突。 */
    const val SCHEME = "yumocloud"

    /** 由云端 Graph item id 构造合成 Uri。 */
    fun of(remoteId: String): Uri = Uri.parse("$SCHEME://$remoteId")

    /** 取出 Uri 里的云端 id；非云图 Uri 返回 null。 */
    fun remoteIdOf(uri: Uri): String? =
        if (uri.scheme == SCHEME) uri.authority else null

    /** 是否云图合成 Uri。 */
    fun isCloud(uri: Uri): Boolean = uri.scheme == SCHEME
}
