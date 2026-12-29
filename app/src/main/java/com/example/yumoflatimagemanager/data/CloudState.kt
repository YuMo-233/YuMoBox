package com.example.yumoflatimagemanager.data

import android.net.Uri
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudRef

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

    /** 默认 OneDrive 账号的本地 id：旧格式 URI 解析与旧档迁移的承接账号（ADR 0057）。 */
    const val DEFAULT_ONEDRIVE_ACCOUNT_ID = "od_default"

    /**
     * 生成新格式 URI 串：`yumocloud://<provider>/<accountShortId>/<remoteId>`。
     * **唯一写口**——`ImageItem.uri` 与标签档案 `TagData.cloudId` 都必须走它，保证两处逐字一致。
     */
    fun format(ref: CloudRef): String =
        "$SCHEME://${ref.provider.wire}/${ref.accountId}/${ref.remoteId}"

    /** 新格式合成 Uri（云图占位用）。 */
    fun of(ref: CloudRef): Uri = Uri.parse(format(ref))

    /** 默认 OneDrive 账号的快捷构造（既有调用点用）；等价于 [of] + [oneDriveRef]。 */
    fun of(remoteId: String): Uri = Uri.parse(format(oneDriveRef(remoteId)))

    /** 默认 OneDrive 账号下的云图引用（一期单账号语境：旧格式与迁移落点都归它）。 */
    fun oneDriveRef(remoteId: String, accountId: String = DEFAULT_ONEDRIVE_ACCOUNT_ID): CloudRef =
        CloudRef(CloudProvider.ONEDRIVE, accountId, remoteId)

    /**
     * 解析合成 Uri：新格式 → 三元组；旧单段格式 `yumocloud://<remoteId>` 只读兼容，
     * 解析到默认 OneDrive 账号（provider=ONEDRIVE, accountId=od_default）。
     */
    fun parse(uri: Uri): CloudRef? {
        if (uri.scheme != SCHEME) return null
        val segments = uri.pathSegments
        if (segments != null && segments.size >= 2) {
            val provider = CloudProvider.parse(uri.authority) ?: return null
            val accountId = segments[0]
            val remoteId = segments[1]
            if (accountId.isBlank() || remoteId.isBlank()) return null
            return CloudRef(provider, accountId, remoteId)
        }
        val remoteId = uri.authority?.takeIf { it.isNotBlank() } ?: return null
        return oneDriveRef(remoteId)
    }

    fun parse(s: String): CloudRef? = runCatching { parse(Uri.parse(s)) }.getOrNull()

    /** 同一张云图的新旧两种字面归一成同一串（读路径比对用；不改写旧串本身）。 */
    fun canonical(s: String): String? = parse(s)?.let { format(it) }

    /** 取出 Uri 里的云端 id（新旧格式都认）；非云图 Uri 返回 null。 */
    fun remoteIdOf(uri: Uri): String? = parse(uri)?.remoteId

    /** 是否云图合成 Uri。 */
    fun isCloud(uri: Uri): Boolean = uri.scheme == SCHEME
}
