package com.example.yumoflatimagemanager.net

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 公共下载组件（[StreamDownloader]）：进度、取消、长度校验、重试。
 * 云图 [com.example.yumoflatimagemanager.graph.GraphClientManager.downloadFile] 与 APK 下载共用它，
 * 所以这里钉住「失败/取消绝不留半截成果」这条底线（Item 357 验收第 1 条异常路径）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StreamDownloaderTest {

    private lateinit var dir: File

    private class FakeBody(
        private val data: String,
        private val declaredLength: Long
    ) : ResponseBody() {
        override fun contentType() = "application/octet-stream".toMediaType()
        override fun contentLength(): Long = declaredLength
        override fun source(): BufferedSource = Buffer().writeUtf8(data)
    }

    private fun response(request: Request, code: Int, body: ResponseBody): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("OK")
            .body(body)
            .build()

    private fun client(handler: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { chain -> handler(chain.request()) }.build()

    private fun requestBuilder(): () -> Request = {
        Request.Builder().url("https://example.com/app.apk").build()
    }

    private fun leftovers(): List<String> = dir.listFiles().orEmpty().map { it.name }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        dir = File(context.cacheDir, "stream-downloader-test")
        dir.deleteRecursively()
        dir.mkdirs()
    }

    @Test
    fun `正常下载落盘且不留 tmp`() = runBlocking {
        val sink = File(dir, "ok.apk")
        val result = StreamDownloader.download(
            client = client { request -> response(request, 200, FakeBody("hello", 5L)) },
            requestBuilder = requestBuilder(),
            sink = sink,
            op = "测试下载",
            maxAttempts = 1
        )

        assertTrue(result is StreamDownloader.Result.Ok)
        assertEquals(5L, (result as StreamDownloader.Result.Ok).bytes)
        assertEquals("hello", sink.readText())
        assertEquals(listOf("ok.apk"), leftovers())
    }

    @Test
    fun `长度不符判失败且不留半截文件`() = runBlocking {
        val sink = File(dir, "broken.apk")
        val result = StreamDownloader.download(
            client = client { request -> response(request, 200, FakeBody("hello", 100L)) },
            requestBuilder = requestBuilder(),
            sink = sink,
            op = "测试下载",
            maxAttempts = 1
        )

        assertTrue(result is StreamDownloader.Result.Failed)
        val failed = result as StreamDownloader.Result.Failed
        assertTrue(failed.retryable)
        assertFalse(sink.exists())
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun `取消不留半截文件`() = runBlocking {
        val sink = File(dir, "cancelled.apk")
        val control = StreamDownloader.DownloadControl().apply { cancelled = true }
        val result = StreamDownloader.download(
            client = client { request -> response(request, 200, FakeBody("hello", 5L)) },
            requestBuilder = requestBuilder(),
            sink = sink,
            op = "测试下载",
            maxAttempts = 1,
            control = control
        )

        assertTrue(result is StreamDownloader.Result.Failed)
        assertEquals(StreamDownloader.CODE_CANCELLED, (result as StreamDownloader.Result.Failed).code)
        assertFalse(sink.exists())
        assertTrue(leftovers().isEmpty())
    }

    @Test
    fun `服务端错误会重试一次`() = runBlocking {
        var calls = 0
        val sink = File(dir, "retry.apk")
        val result = StreamDownloader.download(
            client = client { request ->
                calls++
                if (calls == 1) {
                    response(request, 500, FakeBody("boom", 4L))
                } else {
                    response(request, 200, FakeBody("hello", 5L))
                }
            },
            requestBuilder = requestBuilder(),
            sink = sink,
            op = "测试下载",
            maxAttempts = 2
        )

        assertEquals(2, calls)
        assertTrue(result is StreamDownloader.Result.Ok)
        assertEquals("hello", sink.readText())
    }
}
