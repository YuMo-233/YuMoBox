package com.example.yumoflatimagemanager.graph

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/**
 * Microsoft Graph 文件 API 的数据模型与结果类型。
 *
 * 全部走 Moshi codegen（@JsonClass）：与 ADR 0009 一致，且避免 R8 下"缺失字段留成 null"。
 * 字段全部可空——Graph 的响应并非每个字段都必带（例如文件夹没有 file 块）。
 */

/** 驱动器条目：文件或文件夹。只取同步需要的字段。 */
@JsonClass(generateAdapter = true)
data class DriveItemDto(
    @Json(name = "name") val name: String? = null,
    @Json(name = "size") val size: Long? = null,
    @Json(name = "eTag") val eTag: String? = null,
    /** 内容标签：仅内容变化时变；目录不返回。同步判定"内容是否真变"用它。 */
    @Json(name = "cTag") val cTag: String? = null,
    @Json(name = "lastModifiedDateTime") val lastModifiedDateTime: String? = null,
    @Json(name = "id") val id: String? = null,
    /** 存在即表示该项已被删除（delta 场景）。null 表示未删。 */
    @Json(name = "deleted") val deleted: DeletedFacet? = null,
    /** 文件 facet；文件夹为 null。 */
    @Json(name = "file") val file: FileFacet? = null,
    /** 文件夹 facet；文件为 null。 */
    @Json(name = "folder") val folder: FolderFacet? = null,
    /**
     * 客户端文件系统信息 facet。`createdDateTime` 是可读写的客户端创建时间，
     * 用于承载"照片原始拍摄时间"（保序方案，见 ADR 0031）。
     */
    @Json(name = "fileSystemInfo") val fileSystemInfo: FileSystemInfoDto? = null,
    /**
     * 缩略图集合（仅 `$expand=thumbnails` 时返回）。元素含若干命名尺寸，
     * 每个尺寸有 `url`（可直接长连拉取）与宽高。
     */
    @Json(name = "thumbnails") val thumbnails: List<ThumbnailSetDto>? = null,
    /** 父引用：含父项 `id`。delta 场景用它把"文件"归到所属相册目录。 */
    @Json(name = "parentReference") val parentReference: ParentReferenceDto? = null
)

/** 父引用（子集）：只需 `id`（父文件夹的 driveItem id）与 `name`（父目录名）。 */
@JsonClass(generateAdapter = true)
data class ParentReferenceDto(
    @Json(name = "id") val id: String? = null,
    @Json(name = "name") val name: String? = null,
    @Json(name = "path") val path: String? = null
)

/** 客户端文件系统信息（子集）：只需 createdDateTime 承载拍摄时间。 */
@JsonClass(generateAdapter = true)
data class FileSystemInfoDto(
    @Json(name = "createdDateTime") val createdDateTime: String? = null,
    @Json(name = "lastModifiedDateTime") val lastModifiedDateTime: String? = null
)

/** 缩略图尺寸集合：`id` 是缩略图集标识（通常 "0"），其余是各命名尺寸。 */
@JsonClass(generateAdapter = true)
data class ThumbnailSetDto(
    @Json(name = "id") val id: String? = null,
    @Json(name = "small") val small: ThumbnailDto? = null,
    @Json(name = "medium") val medium: ThumbnailDto? = null,
    @Json(name = "large") val large: ThumbnailDto? = null
)

/** 单个缩略图：`url` 是可直接 GET 的图片地址（带临时鉴权，约 1 小时过期）。 */
@JsonClass(generateAdapter = true)
data class ThumbnailDto(
    @Json(name = "url") val url: String? = null,
    @Json(name = "width") val width: Int? = null,
    @Json(name = "height") val height: Int? = null
)

/** 删除标记 facet（Graph 的 `deleted` 属性只有存在性有意义）。 */
@JsonClass(generateAdapter = true)
data class DeletedFacet(
    @Json(name = "state") val state: String? = null
)

/** 文件 facet。只取需要判断"是不是文件"的字段。 */
@JsonClass(generateAdapter = true)
data class FileFacet(
    @Json(name = "mimeType") val mimeType: String? = null
)

/** 文件夹 facet（空对象即代表文件夹）。 */
@JsonClass(generateAdapter = true)
data class FolderFacet(
    @Json(name = "childCount") val childCount: Int? = null
)

/**
 * PATCH 回写文件系统时间的请求体：`{ "fileSystemInfo": { ... } }`。
 * 字段可空 → 只序列化非 null 的那些（Moshi 默认跳过 null）。
 */
@JsonClass(generateAdapter = true)
data class PatchItemRequest(
    @Json(name = "fileSystemInfo") val fileSystemInfo: FileSystemInfo
)

@JsonClass(generateAdapter = true)
data class FileSystemInfo(
    @Json(name = "createdDateTime") val createdDateTime: String? = null,
    @Json(name = "lastModifiedDateTime") val lastModifiedDateTime: String? = null
)

/** upload session 创建响应：含分片上传用的绝对 URL（带临时鉴权，会上传前有效）。 */
@JsonClass(generateAdapter = true)
data class UploadSessionDto(
    @Json(name = "uploadUrl") val uploadUrl: String? = null,
    @Json(name = "expirationDateTime") val expirationDateTime: String? = null
)

/** 上传会话状态：GET uploadUrl 返回已接收/待接收的字节区间，用于断点续传。 */
@JsonClass(generateAdapter = true)
data class UploadSessionStatusDto(
    @Json(name = "nextExpectedRanges") val nextExpectedRanges: List<String>? = null,
    @Json(name = "expirationDateTime") val expirationDateTime: String? = null
)

/** 取直链响应：`@microsoft.graph.downloadUrl` 是可直接 GET/Range 的临时地址（约 1h 过期）。 */
@JsonClass(generateAdapter = true)
data class DownloadUrlDto(
    @Json(name = "id") val id: String? = null,
    @Json(name = "@microsoft.graph.downloadUrl") val downloadUrl: String? = null
)

/** PATCH 改名的请求体：`{ "name": "新名" }`（driveItem 改名接口，不删+建）。 */
@JsonClass(generateAdapter = true)
data class RenameItemRequest(
    @Json(name = "name") val name: String
)

/**
 * PATCH 移动（改父目录）的请求体：`{ "parentReference": { "id": "<目标目录 id>" } }`。
 * 可选带 `name` 以在目标目录重名时改名（同名冲突时 move 会 409）。
 */
@JsonClass(generateAdapter = true)
data class MoveItemRequest(
    @Json(name = "parentReference") val parentReference: MoveParentReference,
    @Json(name = "name") val name: String? = null
)

@JsonClass(generateAdapter = true)
data class MoveParentReference(
    @Json(name = "id") val id: String
)

/** 子项列表响应，带分页链接与 delta 续链。 */
@JsonClass(generateAdapter = true)
data class DriveChildrenDto(
    @Json(name = "value") val value: List<DriveItemDto>? = null,
    @Json(name = "@odata.nextLink") val nextLink: String? = null,
    /** delta 查询专用：本轮结束后的续链地址，下次带上它只拿变更。 */
    @Json(name = "@odata.deltaLink") val deltaLink: String? = null
)

/** 建目录请求体。 */
@JsonClass(generateAdapter = true)
data class CreateFolderRequest(
    @Json(name = "name") val name: String,
    @Json(name = "folder") val folder: Map<String, String> = emptyMap(),
    @Json(name = "@microsoft.graph.conflictBehavior") val conflictBehavior: String = "fail"
)

/**
 * 轻量结果类型：避免用异常传递"网络/HTTP 失败"这类可预期结果。
 * @property retryable 是否值得重试（429/5xx/网络异常），4xx 业务错误则不重试。
 */
sealed class GraphResult<out T> {
    data class Ok<T>(val value: T) : GraphResult<T>()
    data class Err(
        val code: Int,
        val message: String,
        val retryable: Boolean
    ) : GraphResult<Nothing>()
}

// ---- JSON $batch 批量请求模型（元数据请求打包；字节流不能进 batch） ----

/** 一个 batch 子请求。url 用**相对**路径（如 `/me/drive/items/{id}`）。 */
@JsonClass(generateAdapter = true)
data class BatchRequestDto(
    @Json(name = "id") val id: String,
    @Json(name = "method") val method: String,
    @Json(name = "url") val url: String,
    @Json(name = "headers") val headers: Map<String, String>? = null,
    @Json(name = "body") val body: Map<String, Any?>? = null
)

/** POST $batch 的请求体：`{ "requests": [...] }`。 */
@JsonClass(generateAdapter = true)
data class BatchRequestEnvelope(
    @Json(name = "requests") val requests: List<BatchRequestDto>
)

/** 单个子响应。**响应顺序与请求不一定一致**，必须按 [id] 关联。 */
@JsonClass(generateAdapter = true)
data class BatchSubResponseDto(
    @Json(name = "id") val id: String? = null,
    @Json(name = "status") val status: Int? = null,
    @Json(name = "headers") val headers: Map<String, String>? = null,
    @Json(name = "body") val body: Map<String, Any?>? = null
)

/** POST $batch 的响应体：`{ "responses": [...] }`。 */
@JsonClass(generateAdapter = true)
data class BatchResponseEnvelope(
    @Json(name = "responses") val responses: List<BatchSubResponseDto>? = null
)
