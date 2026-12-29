package com.example.yumoflatimagemanager.net

import android.util.Log
import kotlinx.coroutines.delay

/**
 * HTTP 重试策略（全应用共用一套，不许各起并行实现）。
 *
 * 抽自 GraphClientManager 的 Graph 重试循环：上传 429/5xx、云图小文件下载一直用它，
 * 应用内更新检查与 APK 下载复用同一套（Item 357）。云图侧的 [com.example.yumoflatimagemanager.graph.GraphClientManager]
 * 同名函数全部保留为薄转发，既有单测（BackoffTest / GraphClientManagerTest）照旧覆盖。
 */
object HttpRetry {

    private const val TAG = "HttpRetry"

    /** 一次「可重试失败」的最小判定面（云图侧从 [com.example.yumoflatimagemanager.graph.GraphResult.Err] 提取）。 */
    data class Failure(val code: Int, val retryable: Boolean)

    /** 默认最多尝试次数。 */
    const val DEFAULT_MAX_ATTEMPTS = 3

    /** 默认 429 限流窗口（毫秒）。 */
    const val DEFAULT_RETRY_AFTER_MILLIS = 30_000L

    /** 网络异常（无响应码）按可重试处理。 */
    fun isRetryable(code: Int): Boolean = code == 0 || code == 429 || code >= 500

    /** 解析 429 的 Retry-After（秒）→ 毫秒，夹在 [1s, 300s]；非 429/缺头/非数字走默认窗口。 */
    fun retryAfterMillis(responseCode: Int, retryAfterHeader: String?, defaultMillis: Long = DEFAULT_RETRY_AFTER_MILLIS): Long {
        if (responseCode != 429 || retryAfterHeader.isNullOrBlank()) return defaultMillis
        retryAfterHeader.trim().toLongOrNull()?.let { seconds ->
            return (seconds * 1000L).coerceIn(1_000L, 300_000L)
        }
        return defaultMillis
    }

    /** 指数退避：2^attempt * base，封顶 cap。 */
    fun backoffDelay(attempt: Int, baseMillis: Long = 500L, capMillis: Long = 8_000L): Long {
        val delay = baseMillis shl attempt.coerceIn(0, 12)
        return minOf(capMillis, delay)
    }

    /** 抖动：base 的 50%~100%，避免批量同时重试。 */
    fun jitter(baseMillis: Long): Long {
        if (baseMillis <= 0) return 0
        return (baseMillis / 2) + (Math.random() * baseMillis / 2).toLong().coerceAtLeast(1L)
    }

    /**
     * 通用重试循环：网络/5xx/429 重试、尊重 Retry-After、带抖动退避。
     * 可复用性靠 [failureOf]——调用方从自己的结果类型里提取「这次算不算可重试失败」，
     * 循环本身不认识任何业务结果类型（云图 GraphResult 与应用内更新结果各走各的适配器）。
     *
     * @param op 日志前缀
     * @param maxAttempts 最多尝试次数（含首次）
     * @param retryAfterOf 返回本次重试的等待时长（null 时走 [jitter]）
     * @param failureOf 从结果判定是否失败；返回 null 表示成功、不再重试
     */
    suspend fun <T> retrying(
        op: String,
        maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
        retryAfterOf: () -> Long? = { null },
        failureOf: (T) -> Failure?,
        body: suspend () -> T
    ): T {
        val attempts = maxAttempts.coerceAtLeast(1)
        var attempt = 0
        while (true) {
            val result = body()
            val failure = failureOf(result)
            if (failure == null || !failure.retryable || attempt >= attempts - 1) return result
            val wait = retryAfterOf() ?: jitter(backoffDelay(attempt))
            Log.w(TAG, "$op 可重试失败(${failure.code})，${wait}ms 后重试（第 ${attempt + 1}/${attempts - 1} 次）")
            delay(wait)
            attempt++
        }
    }
}
