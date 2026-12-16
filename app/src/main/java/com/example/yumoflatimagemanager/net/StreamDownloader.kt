package com.example.yumoflatimagemanager.net

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * 流式下载组件（进度 / 暂停 / 取消 / 长度校验 / 原子落盘）。全应用唯一实现：云图小文件下载与
 * 「应用内更新」APK 下载共用（Item 357），不允许另起并行实现。
 * GraphClientManager.downloadFile 委派到此处，云图行为不变（无进度/不可暂停、落盘走 [AtomicReplace]）。
 *
 * 稳定性边界：网络失败/超时/429/半截下载一律返回 [Result.Failed]；下载到一半取消或被杀 → tmp 删除，
 * 不落半截文件；长度与 Content-Length 不符 → 按失败处理并删除。
 */
object StreamDownloader {

    private const val TAG = "StreamDownloader"

    /** 用户主动取消（与网络异常区分，不触发重试）。 */
    const val CODE_CANCELLED = -2

    sealed class Result {
        data class Ok(val bytes: Long) : Result()
        data class Failed(val code: Int, val message: String, val retryable: Boolean) : Result()
    }

    data class Progress(val bytes: Long, val total: Long)

    /** 暂停/取消开关（线程安全：UI 线程置位，下载协程轮询）。 */
    class DownloadControl {
        @Volatile var paused: Boolean = false
        @Volatile var cancelled: Boolean = false
    }

    private val DEFAULT_ERROR_BODY: (Response) -> String = { response ->
        runCatching { response.body?.string() }.getOrNull().orEmpty().take(300)
    }

    private sealed interface Copy {
        data class Done(val bytes: Long) : Copy
        object Cancelled : Copy
    }

    /**
     * @param requestBuilder 每次尝试都重新构造 [Request]（OkHttp Call 一次性使用）
     * @param sink 目标文件（先写 `sink.tmp`，校验后原子替换）
     * @param control 暂停/取消；null = 不可暂停不可取消
     * @param onProgress 进度回调（约 1% 或 64KB 节流，避免 UI 刷爆）
     * @param errorBody 错误体文本提取（默认截断 300 字符）
     * @param replace 落盘语义；默认 [AtomicReplace]（旧文件备份成 .bak）
     */
    suspend fun download(
        client: OkHttpClient,
        requestBuilder: () -> Request,
        sink: File,
        op: String = "下载文件",
        maxAttempts: Int = HttpRetry.DEFAULT_MAX_ATTEMPTS,
        control: DownloadControl? = null,
        onProgress: ((Progress) -> Unit)? = null,
        errorBody: (Response) -> String = DEFAULT_ERROR_BODY,
        replace: (File, File) -> String? = { tmp, target -> AtomicReplace.replaceWithBackup(tmp, target) }
    ): Result = withContext(Dispatchers.IO) {
        var retryAfter: Long? = null
        HttpRetry.retrying(
            op = op,
            maxAttempts = maxAttempts,
            retryAfterOf = { retryAfter },
            failureOf = { result -> if (result is Result.Failed) HttpRetry.Failure(result.code, result.retryable) else null }
        ) {
            retryAfter = null
            downloadOnce(client, requestBuilder, sink, op, control, onProgress, errorBody, replace) { millis -> retryAfter = millis }
        }
    }

    private suspend fun downloadOnce(
        client: OkHttpClient,
        requestBuilder: () -> Request,
        sink: File,
        op: String,
        control: DownloadControl?,
        onProgress: ((Progress) -> Unit)?,
        errorBody: (Response) -> String,
        replace: (File, File) -> String?,
        onRetryAfter: (Long) -> Unit
    ): Result {
        val tmp = File(sink.parentFile, sink.name + ".tmp")
        sink.parentFile?.mkdirs()
        return client.newCall(requestBuilder().build()).execute().use { response ->
            if (!response.isSuccessful) {
                if (response.code == 429) onRetryAfter(HttpRetry.retryAfterMillis(429, response.header("Retry-After")))
                return@use Result.Failed(
                    code = response.code,
                    message = "$op 失败 ${response.code}: ${errorBody(response)}",
                    retryable = HttpRetry.isRetryable(response.code)
                )
            }
            val body = response.body
            if (body == null) {
                return@use Result.Failed(0, "$op 响应为空", false)
            }
            val total = body.contentLength()
            var copied = 0L
            var cancelled = false
            tmp.outputStream().use { output ->
                body.byteStream().use { input ->
                    when (val copy = copyWithControl(input, output, total, control, onProgress)) {
                        is Copy.Cancelled -> {
                            cancelled = true
                        }
                        is Copy.Done -> {
                            copied = copy.bytes
                        }
                    }
                }
            }
            if (cancelled) {
                tmp.delete()
                return@use Result.Failed(CODE_CANCELLED, "已取消", false)
            }
            if (total > 0 && copied != total) {
                tmp.delete()
                return@use Result.Failed(0, "$op 不完整：$copied/$total 字节", true)
            }
            val replaceError = replace(tmp, sink)
            if (replaceError != null) {
                return@use Result.Failed(0, "$op 落盘失败：$replaceError", false)
            }
            Result.Ok(copied)
        }
    }

    private suspend fun copyWithControl(
        input: InputStream,
        output: OutputStream,
        total: Long,
        control: DownloadControl?,
        onProgress: ((Progress) -> Unit)?
    ): Copy {
        val threshold = if (total > 0) (total / 100).coerceAtLeast(64 * 1024) else 256 * 1024
        val buffer = ByteArray(64 * 1024)
        var copied = 0L
        var lastReported = -threshold
        while (true) {
            if (control?.cancelled == true) return Copy.Cancelled
            if (control?.paused == true) {
                delay(50)
                continue
            }
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            copied += read
            if (onProgress != null && copied - lastReported >= threshold) {
                lastReported = copied
                onProgress(Progress(copied, total))
            }
        }
        return Copy.Done(copied)
    }
}