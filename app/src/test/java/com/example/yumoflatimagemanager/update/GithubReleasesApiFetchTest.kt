package com.example.yumoflatimagemanager.update

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 启动路径门禁（Item 458）：更新检查的网络路径（后台闲时检查与设置页「检查更新」共用
 * [GithubReleasesApi.fetch]）在真实 HTTP 形态下不崩、降级正确。
 *
 * 用拦截器把请求改写到本地 MockWebServer（生产 URL 固定 api.github.com，不在测试里打真网）。
 * 覆盖：200 解析归一、304 无更新、坏响应体降级、404 不重试、429 按 Retry-After 重试、网络异常可重试。
 */
@RunWith(RobolectricTestRunner::class)
class GithubReleasesApiFetchTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    /** 生产 URL 主机写死 api.github.com：用拦截器把同一请求改写到本地 MockWebServer。 */
    private fun clientPointingToMockServer(): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val query = req.url.encodedQuery?.let { "?$it" } ?: ""
                chain.proceed(req.newBuilder().url(server.url(req.url.encodedPath + query)).build())
            }
            .build()

    private fun api() = GithubReleasesApi(clientPointingToMockServer())

    private val releasesJson = """
[
  {
    "tag_name": "v1.2.0",
    "name": "YuMoBox 1.2.0",
    "body": "修复若干问题",
    "published_at": "2026-12-01T00:00:00Z",
    "prerelease": false,
    "draft": false,
    "html_url": "https://github.com/YuMo-233/YuMoBox/releases/tag/v1.2.0",
    "assets": [
      {
        "name": "YuMoBox-1.2.0.apk",
        "browser_download_url": "https://example.com/YuMoBox-1.2.0.apk",
        "size": 12345678,
        "content_type": "application/vnd.android.package-archive"
      }
    ]
  }
]
""".trimIndent()

    @Test
    fun `拉取成功解析GitHub发行版并归一`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(releasesJson))

        val result = api().fetch(limit = 1)

        assertTrue("应成功: $result", result is ReleasesResult.Ok)
        val ok = result as ReleasesResult.Ok
        assertFalse(ok.notModified)
        assertEquals(1, ok.releases.size)
        val release = ok.releases[0]
        assertEquals("1.2.0", release.version)
        assertEquals("https://example.com/YuMoBox-1.2.0.apk", release.apkUrl)
        assertEquals(12345678L, release.apkSizeBytes)

        // 后台闲时检查 per_page=1（BACKGROUND_PAGE_SIZE），请求路径与参数正确
        val recorded = server.takeRequest()
        assertTrue(recorded.path!!.contains("/repos/YuMo-233/YuMoBox/releases"))
        assertTrue("后台闲时检查 per_page=1: ${recorded.path}", recorded.path!!.contains("per_page=1"))
    }

    @Test
    fun `304返回无更新`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(304))

        val result = api().fetch(limit = 1, etag = "W/abc")

        assertTrue("304 应返回无更新: $result", result is ReleasesResult.Ok)
        val ok = result as ReleasesResult.Ok
        assertTrue(ok.notModified)
        assertTrue(ok.releases.isEmpty())
        assertEquals("W/abc", server.takeRequest().getHeader("If-None-Match"))
    }

    @Test
    fun `坏响应体降级为不可重试错误`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("这不是JSON"))

        val result = api().fetch(limit = 1)

        assertTrue("坏响应体应降级为 Err: $result", result is ReleasesResult.Err)
        val err = result as ReleasesResult.Err
        assertTrue("错误信息应说明无法解析: ${err.message}", err.message.contains("无法解析"))
        assertFalse("格式错误重试无意义，必须不可重试", err.retryable)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `404为不可重试错误`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))

        val result = api().fetch(limit = 1)

        assertTrue("404 应返回 Err: $result", result is ReleasesResult.Err)
        val err = result as ReleasesResult.Err
        assertEquals(404, err.code)
        assertFalse(err.retryable)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `429按RetryAfter重试后返回可重试错误`() = runBlocking {
        repeat(3) {
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "1"))
        }

        val result = api().fetch(limit = 1)

        assertTrue("重试耗尽后应返回 Err: $result", result is ReleasesResult.Err)
        val err = result as ReleasesResult.Err
        assertEquals(429, err.code)
        assertTrue("429 限流必须可重试（下次后台检查再试）", err.retryable)
        assertEquals("默认 3 次尝试（HttpRetry.DEFAULT_MAX_ATTEMPTS）", 3, server.requestCount)
    }

    @Test
    fun `网络异常归类为可重试错误`() = runBlocking {
        // 指向一个没人监听的端口：连接被拒 → 网络异常路径
        val dead = MockWebServer()
        dead.start()
        val deadUrl = "http://127.0.0.1:${dead.port}"
        dead.shutdown()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().url(deadUrl + "/repos").build())
            }
            .build()

        val result = GithubReleasesApi(client).fetch(limit = 1)

        assertTrue("网络异常应返回 Err: $result", result is ReleasesResult.Err)
        val err = result as ReleasesResult.Err
        assertTrue("错误信息应说明网络异常: ${err.message}", err.message.contains("网络异常"))
        assertTrue("网络异常必须可重试", err.retryable)
    }
}