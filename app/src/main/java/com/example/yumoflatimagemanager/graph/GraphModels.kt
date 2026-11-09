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
    @Json(name = "folder") val folder: FolderFacet? = null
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

/** PATCH 回写修改时间的请求体：`{ "fileSystemInfo": { "lastModifiedDateTime": "..." } }`。 */
@JsonClass(generateAdapter = true)
data class PatchItemRequest(
    @Json(name = "fileSystemInfo") val fileSystemInfo: FileSystemInfo
)

@JsonClass(generateAdapter = true)
data class FileSystemInfo(
    @Json(name = "lastModifiedDateTime") val lastModifiedDateTime: String
)

/** 子项列表响应，带分页链接。 */
@JsonClass(generateAdapter = true)
data class DriveChildrenDto(
    @Json(name = "value") val value: List<DriveItemDto>? = null,
    @Json(name = "@odata.nextLink") val nextLink: String? = null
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
