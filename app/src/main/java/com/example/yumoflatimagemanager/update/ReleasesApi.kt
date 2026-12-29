package com.example.yumoflatimagemanager.update

/** 网络层统一结果：失败带着可重试标记回去，上层据此决定静默/重试。 */
sealed class ReleasesResult {
    data class Ok(val releases: List<ReleaseInfo>, val notModified: Boolean = false) : ReleasesResult()
    data class Err(val code: Int, val message: String, val retryable: Boolean) : ReleasesResult()
}

/** GitHub Releases 数据源抽象（测试用假实现替换）。 */
interface ReleasesApi {
    /** 拉取发行版列表（新→旧）。limit 为请求条数上限。 */
    suspend fun fetch(limit: Int, etag: String? = null): ReleasesResult
}
