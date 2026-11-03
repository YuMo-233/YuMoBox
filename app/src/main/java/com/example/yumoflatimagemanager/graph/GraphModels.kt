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
    @Json(name = "lastModifiedDateTime") val lastModifiedDateTime: String? = null,
    @Json(name = "id") val id: String? = null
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
