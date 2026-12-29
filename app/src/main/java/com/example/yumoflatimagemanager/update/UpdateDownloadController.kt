package com.example.yumoflatimagemanager.update

import android.content.Context
import com.example.yumoflatimagemanager.net.StreamDownloader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 更新包下载控制：进度 / 暂停 / 取消 / 重试，全部复用 [StreamDownloader]（云图与更新共用同一套）。
 *
 * 稳定性：写 `update-版本.apk.tmp`，长度校验通过才原子改名；取消/中断即删 tmp，
 * 绝不会留下半截 APK 被系统当成安装包。
 */
class UpdateDownloadController(private val context: Context) {

    sealed class State {
        data object Idle : State()
        data class Downloading(val bytes: Long, val total: Long) : State()
        data class Paused(val bytes: Long = 0L, val total: Long = 0L) : State()
        data class Done(val file: File, val bytes: Long) : State()
        data object Cancelled : State()
        data class Failed(val message: String) : State()

        val fraction: Float
            get() = when (this) {
                is Downloading -> if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f
                is Paused -> if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f
                else -> 0f
            }
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private val control = StreamDownloader.DownloadControl()
    private var job: Job? = null
    private var current: ReleaseInfo? = null
    private var lastBytes: Long = 0L
    private var lastTotal: Long = 0L

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** 开始下载；已有下载在进行时直接返回 false（不叠第二条）。 */
    fun start(release: ReleaseInfo, scope: CoroutineScope): Boolean {
        val url = release.apkUrl ?: return false
        if (job?.isActive == true) return false
        current = release
        lastBytes = 0L
        lastTotal = release.apkSizeBytes
        control.cancelled = false
        control.paused = false
        val targetFile = File(downloadDir(), "YuMoBox-${release.version}.apk")
        job = scope.launch(Dispatchers.IO) {
            _state.value = State.Downloading(0L, release.apkSizeBytes)
            val result = StreamDownloader.download(
                client = client,
                requestBuilder = { Request.Builder().url(url).header("User-Agent", "YuMoBox-UpdateDownload").get().build() },
                sink = targetFile,
                op = "下载更新包",
                control = control,
                onProgress = { progress ->
                    lastBytes = progress.bytes
                    lastTotal = progress.total
                    _state.value = State.Downloading(progress.bytes, progress.total)
                }
            )
            _state.value = when (result) {
                is StreamDownloader.Result.Ok -> State.Done(targetFile, result.bytes)
                is StreamDownloader.Result.Failed -> if (result.code == StreamDownloader.CODE_CANCELLED) {
                    State.Cancelled
                } else {
                    State.Failed(result.message)
                }
            }
        }
        return true
    }

    fun pause() {
        control.paused = true
        if (job?.isActive == true) _state.value = State.Paused(lastBytes, lastTotal)
    }

    fun resume(scope: CoroutineScope) {
        control.paused = false
        if (job?.isActive == true) {
            val snapshot = _state.value
            _state.value = if (snapshot is State.Downloading) snapshot else State.Downloading(0L, 0L)
        }
    }

    fun cancel() {
        control.cancelled = true // 下载协程下一轮自检即退出并删除 tmp，不取消协程以保留清理语义
    }

    fun reset() {
        job?.cancel()
        job = null
        current = null
        control.cancelled = false
        control.paused = false
        _state.value = State.Idle
    }

    private fun downloadDir(): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        return File(dir, "updates").apply { mkdirs() }
    }
}
