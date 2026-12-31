package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.auth.CloudAuthSource
import com.example.yumoflatimagemanager.auth.CloudTokenSource
import com.example.yumoflatimagemanager.auth.TokenOutcome
import com.example.yumoflatimagemanager.auth.defaultCloudAuthSourceFor
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.utils.SyncRoot
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * 云盘内容哈希算法（ADR 0057 R1：不同算法不算同一层 L1，绝不跨算法冒充）。
 */
enum class CloudContentHashAlgorithm(val wire: String) {
    SHA1("sha1"),
    SHA256("sha256"),
    QUICK_XOR("quickXorHash"),
    UNKNOWN("unknown");

    companion object {
        fun parse(raw: String?): CloudContentHashAlgorithm? = when (raw?.trim()?.lowercase()) {
            null, "" -> null
            "sha1" -> SHA1
            "sha256" -> SHA256
            "quickxorhash" -> QUICK_XOR
            else -> UNKNOWN
        }
    }
}

/** 云盘条目（服务商无关视图）。 */
data class CloudDriveItem(
    val id: String,
    val name: String,
    val isFolder: Boolean,
    val sizeBytes: Long = 0L,
    val createdMillis: Long? = null,
    val modifiedMillis: Long? = null,
    /** 服务商在列目录/详情里给出时的内容哈希；不给就是 null（不假装有）。 */
    val contentHash: String? = null,
    val hashAlgorithm: CloudContentHashAlgorithm? = null,
    val eTag: String? = null,
    val parentId: String? = null,
    val mimeType: String? = null,
    val deleted: Boolean = false,
    val isVideo: Boolean = false,
    /** 目录子项数（服务商给出时）；不给出为 null。 */
    val childCount: Int? = null,
    /** 创建时间是否可信为拍摄时间（用于下载后是否写 EXIF 拍摄时间）。 */
    val captureTrusted: Boolean = false
)

/** 一页目录结果。[nextCursor] 只是分页游标（翻下一页用），不是 delta 续链。 */
data class CloudDrivePage(
    val items: List<CloudDriveItem>,
    val nextCursor: String? = null
)

data class CloudDriveQuota(val totalBytes: Long, val usedBytes: Long)

/** 按路径读到的小文本文件内容（UTF-8 解码）+ 远端定位信息。eTag 无则 null。 */
data class CloudDriveTextFile(
    val text: String,
    val remoteId: String,
    val eTag: String?
)

/** 相册树读取结果（OneDrive 可带 delta 续链；无 delta 服务商返回全量树且 deltaLink=null）。 */
data class CloudDriveAlbumTree(
    val items: List<CloudDriveItem>,
    val deltaLink: String? = null,
    val scopeRootId: String? = null
)

data class CloudDriveAccountInfo(
    val providerAccountId: String?,
    val displayName: String?,
    val avatarUrl: String?
)

/** 服务商能力声明：上层据此决定是否走 delta / 哈希 / 永久删除，不允许假设齐平。 */
data class CloudDriveCapabilities(
    val supportsDeltaSync: Boolean,
    val supportsContentHash: Boolean,
    val supportsVideoPreview: Boolean,
    val supportsPermanentDelete: Boolean,
    /** 是否有服务端缩略图接口；无则上层显式降级/不伪装有缩略图。 */
    val supportsThumbnail: Boolean,
    /** 是否支持回写云端文件的 created/modified 时间（OneDrive fileSystemInfo PATCH）。 */
    val supportsFileTimePatch: Boolean = true
)

/** 一次云端时间回写：两个字段都可为 null，null = 不动该字段。 */
data class CloudDriveTimePatch(
    val createdMillis: Long? = null,
    val modifiedMillis: Long? = null
) {
    fun isEmpty(): Boolean = createdMillis == null && modifiedMillis == null
}

/** 本地毫秒时间戳 → 云端 ISO8601 UTC 秒精度（与既有 OneDrive/Graph 口径一致）。 */
internal fun cloudMillisToIso(millis: Long): String =
    Instant.ofEpochMilli(millis).truncatedTo(ChronoUnit.SECONDS).toString()

/** 云盘客户端显式错误（失败一律返回值表达，不静默空成功）。 */
sealed class CloudDriveError {
    /** 需要用户重新授权/登录（refresh 返回 NeedsReauth 或账号不存在）。 */
    data class NeedsReauth(val reason: String) : CloudDriveError()
    /** 取/刷新令牌暂时失败（可稍后重试），与 [NeedsReauth] 可区分。 */
    data class AuthTemporary(val reason: String) : CloudDriveError()
    /** 请求被服务端判定未授权（例如刷新后仍 401）。 */
    data class Unauthorized(val statusCode: Int, val message: String) : CloudDriveError()
    data class NotFound(val message: String) : CloudDriveError()
    data class Conflict(val message: String) : CloudDriveError()
    data class Http(val statusCode: Int, val message: String, val retryable: Boolean) : CloudDriveError()
    data class Network(val message: String) : CloudDriveError()
    data class InvalidResponse(val message: String) : CloudDriveError()
}

sealed class CloudDriveResult<out T> {
    data class Ok<T>(val value: T) : CloudDriveResult<T>()
    data class Err(val error: CloudDriveError) : CloudDriveResult<Nothing>()
}

/** 统一错误码视图（供既有 GraphResult.code 口径的调用点迁移用）。 */
fun CloudDriveError.httpCode(): Int = when (this) {
    is CloudDriveError.NeedsReauth -> 401
    is CloudDriveError.AuthTemporary -> 0
    is CloudDriveError.Unauthorized -> statusCode
    is CloudDriveError.NotFound -> 404
    is CloudDriveError.Conflict -> 409
    is CloudDriveError.Http -> statusCode
    is CloudDriveError.Network -> 0
    is CloudDriveError.InvalidResponse -> 0
}

/** 统一可读错误文案。 */
fun CloudDriveError.describe(): String = when (this) {
    is CloudDriveError.NeedsReauth -> reason
    is CloudDriveError.AuthTemporary -> reason
    is CloudDriveError.Unauthorized -> message
    is CloudDriveError.NotFound -> message
    is CloudDriveError.Conflict -> message
    is CloudDriveError.Http -> message
    is CloudDriveError.Network -> message
    is CloudDriveError.InvalidResponse -> message
}

/** 统一可重试视图：网络/临时鉴权/可重试 HTTP 才值得退避重试。 */
val CloudDriveError.retryable: Boolean
    get() = when (this) {
        is CloudDriveError.AuthTemporary -> true
        is CloudDriveError.Network -> true
        is CloudDriveError.Http -> retryable
        else -> false
    }

/**
 * 读取云盘令牌的桥接（复用既有 [CloudTokenSource] 与 [CloudAuthSource]）。
 *
 * 刷新与 refresh_token 轮换写回由现有 AliyunPanAuthSource + AliyunTokenEndpointPool 负责，
 * 本接口只做「取令牌 / 触发一次刷新」的适配，不另起令牌管理。
 */
interface CloudDriveTokenSource {
    suspend fun accessToken(accountId: String): TokenOutcome
    suspend fun refreshAccessToken(accountId: String, provider: CloudProvider): TokenOutcome
}

object DefaultCloudDriveTokenSource : CloudDriveTokenSource {
    override suspend fun accessToken(accountId: String): TokenOutcome =
        CloudTokenSource.tokenFor(accountId)

    override suspend fun refreshAccessToken(accountId: String, provider: CloudProvider): TokenOutcome {
        val source = defaultCloudAuthSourceFor(provider)
            ?: return TokenOutcome.TransientFailure("云盘服务商 ${provider.wire} 没有可用的认证源")
        return when (val result = source.refresh()) {
            is CloudAuthSource.RefreshResult.Success -> {
                CloudTokenSource.invalidate(accountId)
                TokenOutcome.Success(result.accessToken)
            }
            CloudAuthSource.RefreshResult.NeedsReauth -> TokenOutcome.NeedsReauth
            is CloudAuthSource.RefreshResult.TransientFailure ->
                TokenOutcome.TransientFailure(result.reason)
        }
    }
}

/**
 * 服务商无关的云盘客户端最小方法集（Item 377 阶段 4a）。
 *
 * 路径约定：[listChildren]、[ensureFolder]、[uploadFile] 的路径相对驱动器根（如 "YuMoBox/album/旅行"）；
 * [getDownloadUrl]、[rename]、[move]、[delete] 使用服务商远端 id。
 * 各服务商语义差异必须如实体现在 [capabilities] 与返回结果里，不假装能力齐平。
 */
interface CloudDriveClient {
    val provider: CloudProvider
    val capabilities: CloudDriveCapabilities

    /**
     * 列目录一页。
     * - 阿里云盘：`openFile/get_by_path` 解析目录 id 后 `openFile/list`，[cursor] 传 `next_marker`。
     * - OneDrive：适配器复用 GraphClientManager（内部已跟随 nextLink 聚合所有页），[cursor]/[limit] 忽略，[CloudDrivePage.nextCursor] 为 null。
     */
    suspend fun listChildren(
        folderPath: String,
        cursor: String? = null,
        limit: Int = DEFAULT_PAGE_SIZE
    ): CloudDriveResult<CloudDrivePage>

    /**
     * 读取相册树。OneDrive 走 delta（[deltaCursor] 为空=首轮全量，返回新 deltaLink）；
     * 无 delta 服务商忽略 [deltaCursor]，返回当前全量树且 deltaLink=null（能力见 [capabilities]）。
     */
    suspend fun listAlbumTree(
        rootName: String,
        deltaCursor: String? = null
    ): CloudDriveResult<CloudDriveAlbumTree>

    /** 下载单文件到 [sink]（先写临时文件再原子替换，保持既有下载落盘语义）。 */
    suspend fun downloadFile(fileId: String, sink: File): CloudDriveResult<Unit>

    /**
     * 按路径读小文本文件（UTF-8，如云端哈希映射表 JSON）。
     * 路径口径同 [listChildren]/[uploadFile]（相对驱动器根，如 "YuMoBox/cloud-hash-map.json"）。
     * 文件不存在返回 `Ok(null)`（与网络/认证失败区分）；成功返回文本 + remoteId + eTag（服务商无 eTag 时为 null）。
     */
    suspend fun readTextFile(remotePath: String): CloudDriveResult<CloudDriveTextFile?>

    /** 查看大原图用：默认同 [downloadFile]，OneDrive 覆盖为既有 Range 并行实现。 */
    suspend fun downloadFileRanged(fileId: String, sink: File): CloudDriveResult<Unit> =
        downloadFile(fileId, sink)

    /** 取缩略图到 [sink]；能力不足的服务商显式报错，不伪造。 */
    suspend fun downloadThumbnail(fileId: String, size: String, sink: File): CloudDriveResult<Unit>

    /** 取可直链访问的下载 URL（现有视频预览也走它，不另设预览接口）。 */
    suspend fun getDownloadUrl(fileId: String): CloudDriveResult<String>

    /** 确保 [parentPath] 下存在名为 [name] 的目录（已存在视为就绪，对齐现有 OneDrive 409=Ok 语义）。 */
    suspend fun ensureFolder(parentPath: String, name: String): CloudDriveResult<Unit>

    /** 只向已核对的父目录 ID 新建，拒绝覆盖，与目录当前名称无关。 */
    suspend fun uploadIntoFolder(folderId: String, name: String, source: File): CloudDriveResult<CloudDriveItem> =
        CloudDriveResult.Err(CloudDriveError.InvalidResponse("服务商不支持按目录 ID 创建"))

    /** 只接受本次创建的相册目录，冲突时不可认领已有目录。 */
    suspend fun createAlbum(name: String): CloudDriveResult<String> =
        CloudDriveResult.Err(CloudDriveError.InvalidResponse("服务商不支持独占创建相册"))

    /** 按稳定 ID 核验版本和父目录。失败不代表远端已删除。 */
    suspend fun itemById(fileId: String): CloudDriveResult<CloudDriveItem> =
        CloudDriveResult.Err(CloudDriveError.InvalidResponse("服务商不支持按 ID 查询文件"))

    /** 上传小文件到完整远端路径 [remotePath]（文件名取路径末段）。[ifMatch] 用于让服务端拒绝覆盖已存在/已变条目。 */
    suspend fun uploadFile(
        remotePath: String,
        bytes: ByteArray,
        mimeType: String? = null,
        ifMatch: String? = null
    ): CloudDriveResult<CloudDriveItem>

    /** 上传本地大文件到 [remotePath]（分片/上传会话，语义对照既有 uploadLargeFile）。 */
    suspend fun uploadLargeFile(
        remotePath: String,
        file: File,
        ifMatch: String? = null
    ): CloudDriveResult<CloudDriveItem>

    /** 改名（保留 id 与内容）。 */
    suspend fun rename(fileId: String, newName: String): CloudDriveResult<CloudDriveItem>

    /** 移动到 [targetFolderId]，[newName] 非空时同时改名。 */
    suspend fun move(fileId: String, targetFolderId: String, newName: String? = null): CloudDriveResult<CloudDriveItem>

    /** 删除。[permanent] = false 对齐现有 OneDrive DELETE 语义（进回收站）；true 为永久删除（能力不足的服务商显式报错）。 */
    suspend fun delete(fileId: String, permanent: Boolean = false): CloudDriveResult<Unit>

    /** 仅按已绑定的目录 ID 列出本层全部成员。服务商不能保证范围时拒绝清理。 */
    suspend fun listMembers(folderId: String): CloudDriveResult<List<CloudDriveItem>> =
        CloudDriveResult.Err(CloudDriveError.InvalidResponse("无法按目录身份核对成员"))

    /** 条件删除，服务商必须在执行删除时再次核对版本。 */
    suspend fun deleteVersion(fileId: String, eTag: String): CloudDriveResult<Unit> =
        CloudDriveResult.Err(CloudDriveError.InvalidResponse("云盘不支持按版本删除"))

    /**
     * 按相册名只查 `{ROOT}/album/<name>` 的目录 id（不创建）。
     * 不存在返回 `Ok(null)`；网络/认证失败返回 `Err`，调用方据此区分“没这个目录”和“没查成功”。
     */
    suspend fun findAlbumFolderId(albumName: String): CloudDriveResult<String?> {
        val parent = "${SyncRoot.ROOT_NAME}/album"
        return when (val page = listChildren(parent)) {
            is CloudDriveResult.Ok -> CloudDriveResult.Ok(
                page.value.items.firstOrNull { it.isFolder && it.name == albumName }
                    ?.id?.takeIf { it.isNotBlank() }
            )
            is CloudDriveResult.Err -> CloudDriveResult.Err(page.error)
        }
    }

    /** 确保 `{ROOT}/album/<albumName>` 目录存在并返回目录 id（幂等：已存在视为就绪）。 */
    suspend fun ensureAlbumFolderId(albumName: String): CloudDriveResult<String> {
        val root = SyncRoot.ROOT_NAME
        val steps = listOf("" to root, root to "album", "$root/album" to albumName)
        for ((parent, name) in steps) {
            when (val r = ensureFolder(parent, name)) {
                is CloudDriveResult.Err -> return CloudDriveResult.Err(r.error)
                is CloudDriveResult.Ok -> Unit
            }
        }
        return when (val found = findAlbumFolderId(albumName)) {
            is CloudDriveResult.Ok -> found.value?.let { CloudDriveResult.Ok(it) }
                ?: CloudDriveResult.Err(CloudDriveError.InvalidResponse("云端相册目录缺少 id: $albumName"))
            is CloudDriveResult.Err -> found
        }
    }

    /** 上传后的时间回写不能覆盖已被其他用户更新的版本。 */
    suspend fun patchUploadedTime(
        fileId: String, version: String, createdMillis: Long?, modifiedMillis: Long?
    ): CloudDriveResult<CloudDriveItem> =
        CloudDriveResult.Err(CloudDriveError.InvalidResponse("服务商不支持按版本修改时间"))

    /** 回写单个文件时间；不支持的服务商必须返回明确错误，不许静默成功。 */
    suspend fun patchFileTime(
        fileId: String,
        createdMillis: Long? = null,
        modifiedMillis: Long? = null
    ): CloudDriveResult<CloudDriveItem>

    /**
     * 批量回写文件时间，返回 id → 是否成功。
     * 默认逐条调用 [patchFileTime]；支持批量接口的服务商覆盖为一次 `$batch`。
     */
    suspend fun patchFileTimesBatch(
        items: Map<String, CloudDriveTimePatch>
    ): CloudDriveResult<Map<String, Boolean>> {
        val entries = items.filterValues { !it.isEmpty() }
        if (entries.isEmpty()) return CloudDriveResult.Ok(emptyMap())
        val result = LinkedHashMap<String, Boolean>(entries.size)
        for ((id, patch) in entries) {
            val r = patchFileTime(id, patch.createdMillis, patch.modifiedMillis)
            if (r is CloudDriveResult.Err) {
                val err = r.error
                if (err is CloudDriveError.Http && err.httpCode() == 0 && !err.retryable) {
                    // 能力缺口/不可重试的显式失败整批透传，避免调用方误以为只是个别文件失败。
                    return CloudDriveResult.Err(err)
                }
            }
            result[id] = r is CloudDriveResult.Ok
        }
        return CloudDriveResult.Ok(result)
    }

    /** 配额（总容量/已用）。 */
    suspend fun quota(): CloudDriveResult<CloudDriveQuota>

    /** 账号信息（展示名/头像/远端账号 id，可用时）。 */
    suspend fun accountInfo(): CloudDriveResult<CloudDriveAccountInfo>

    companion object {
        const val DEFAULT_PAGE_SIZE = 200
    }
}
