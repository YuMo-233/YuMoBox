package com.example.yumoflatimagemanager.feature.webdav

import okhttp3.Credentials
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = android.app.Application::class)
class OpenListDavTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var client: OpenListDav

    @Before fun start() {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        client = OpenListDav(DavConnection("http://127.0.0.1:${server.port}/dav", "reader", "demo"))
    }

    @After fun stop() = server.shutdown()

    private fun reply(vararg items: String) {
        val entries = items.joinToString("") { href ->
            val kind = if (href.endsWith("/")) "<D:collection/>" else ""
            "<D:response><D:href>$href</D:href><D:propstat><D:prop>" +
                "<D:resourcetype>$kind</D:resourcetype><D:getcontentlength>3</D:getcontentlength>" +
                "</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"
        }
        server.enqueue(MockResponse().setResponseCode(207).setBody(
            "<D:multistatus xmlns:D=\"DAV:\">$entries</D:multistatus>"
        ))
    }

    @Test fun readsOpenListDirectoryWithChineseAndEncodedNames() {
        reply("/dav/", "/dav/a+b%20%23.jpg", "/dav/相册/", "/dav/v.mp4", "/dav/folder/a.jpg",
            "/dav/a%2Fb.jpg", "https://others.example/dav/b.jpg", "/other/")
        val items = client.list(emptyList())
        assertEquals(listOf("相册", "a+b #.jpg", "v.mp4"), items.map { it.name })
        assertTrue(items.first().folder)
        assertTrue(items.last().video)
        val req = server.takeRequest()
        assertEquals("PROPFIND", req.method)
        assertEquals("/dav/", req.path)
        assertEquals("1", req.getHeader("Depth"))
        assertEquals(Credentials.basic("reader", "demo"), req.getHeader("Authorization"))
    }

    @Test fun uploadsAndDownloadsOriginalBytesInSubfolder() {
        val folder = listOf("相册")
        reply("/dav/相册/")
        server.enqueue(MockResponse().setResponseCode(201))
        val original = temp.newFile().apply { writeText("abc") }
        client.upload(folder, "a #.jpg", original)
        server.takeRequest()
        val put = server.takeRequest()
        assertEquals("PUT", put.method)
        assertEquals("*", put.getHeader("If-None-Match"))
        assertEquals("/dav/%E7%9B%B8%E5%86%8C/a%20%23.jpg", put.path)
        assertEquals("abc", put.body.readUtf8())
        server.enqueue(MockResponse().setBody("abc"))
        val file = temp.newFile()
        client.download(folder + "a #.jpg", file)
        assertEquals(put.path, server.takeRequest().path)
        assertArrayEquals(original.readBytes(), file.readBytes())
    }

    @Test fun disconnectedClientDoesNotStartPendingUploadsOrDownloads() {
        client.cancel()
        reply("/dav/")
        server.enqueue(MockResponse().setResponseCode(201))
        assertThrows(DavFailure::class.java) { client.upload(emptyList(), "a.jpg", temp.newFile()) }
        val file = temp.newFile()
        assertThrows(DavFailure::class.java) { client.download(listOf("a.jpg"), file) }
        assertFalse(file.exists())
        assertEquals(0, server.requestCount)
    }

    @Test fun forbiddenUploadExplainsBothRequiredPermissions() {
        reply("/dav/")
        server.enqueue(MockResponse().setResponseCode(403))
        val denied = assertThrows(DavFailure::class.java) {
            client.upload(emptyList(), "photo.jpg", temp.newFile())
        }
        assertTrue(denied.message.orEmpty().contains("WebDAV 管理权限"))
        assertTrue(denied.message.orEmpty().contains("目标目录的写入权限"))
        assertEquals(2, server.requestCount)
    }

    @Test fun refusesToOverwriteExistingPhotos() {
        reply("/dav/", "/dav/old.JPG")
        assertThrows(DavFailure::class.java) { client.upload(emptyList(), "old.jpg", temp.newFile()) }
        assertEquals(1, server.requestCount)
    }

    @Test fun rejectsUnsafeAddressesAndPaths() {
        for (url in listOf("http://192.168.1.8/dav/", "https://a:b@host/", "https://host/?password=x")) {
            assertThrows(DavFailure::class.java) { DavConnection(url, "a", "b") }
        }
        for (name in listOf("..", ".", "a/b", "a\\b")) {
            assertThrows(DavFailure::class.java) { client.list(listOf(name)) }
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun refusesInsecureRedirectAndCleansFailedDownload() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://example.org/"))
        val file = temp.newFile()
        assertThrows(DavFailure::class.java) { client.download(listOf("x.jpg"), file) }
        assertFalse(file.exists())
        assertEquals(1, server.requestCount)
    }

    @Test fun previewLimitAppliesEvenWithoutContentLength() {
        server.enqueue(MockResponse().setChunkedBody("abcdef", 2))
        val file = temp.newFile()
        assertThrows(DavFailure::class.java) { client.download(listOf("x.jpg"), file, limit = 4L) }
        assertFalse(file.exists())
    }

    @Test fun rejectsWrongPasswordAndHtmlInsteadOfListing() {
        for (code in listOf(401, 403, 404, 200)) {
            server.enqueue(MockResponse().setResponseCode(code).setBody("<html/>"))
            assertThrows(DavFailure::class.java) { client.list(emptyList()) }
        }
    }
}
