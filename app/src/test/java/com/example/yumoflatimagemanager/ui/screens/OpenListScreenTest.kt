package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.yumoflatimagemanager.ui.components.PhotoViewerActivity
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class OpenListScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun waitFor(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun mediaClicksDownloadThenLaunchViewer() {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val names = listOf("海边.jpg", "日落.mp4")
            val entries = names.joinToString("") { name ->
                "<response><href>/dav/$name</href><propstat><prop><resourcetype/></prop>" +
                    "<status>HTTP/1.1 200 OK</status></propstat></response>"
            }
            server.enqueue(MockResponse().setResponseCode(207).setBody(
                "<multistatus xmlns='DAV:'>$entries</multistatus>"
            ))
            compose.setContent { OpenListScreen(onExit = {}) }
            waitFor("连接并浏览")
            compose.onNodeWithTag("dav_address").performTextReplacement("http://127.0.0.1:${server.port}/dav/")
            compose.onNodeWithTag("dav_user").performTextInput("reader")
            compose.onNodeWithTag("dav_password").performTextInput("demo")
            compose.onNodeWithTag("dav_connect").performScrollTo().performClick()
            waitFor(names.first())
            val app = RuntimeEnvironment.getApplication()
            val events = shadowOf(app)
            for (name in names) {
                server.enqueue(MockResponse().setBody("content-$name"))
                compose.onNodeWithText(name).performClick()
                compose.waitUntil(10_000) { events.peekNextStartedActivity() != null }
                assertEquals(PhotoViewerActivity::class.java.name, events.nextStartedActivity.component?.className)
                val cached = app.cacheDir.walkTopDown().single {
                    it.parentFile?.name?.startsWith("dav-") == true && it.name.startsWith("view")
                }
                assertEquals(name.substringAfterLast('.'), cached.extension)
                assertEquals("content-$name", cached.readText())
            }
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun passwordLoginRetryFolderAndDisconnect() {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            fun directory(href: String, type: String) {
                server.enqueue(MockResponse().setResponseCode(207).setBody(
                    "<multistatus xmlns=\"DAV:\"><response><href>$href</href><propstat><prop>" +
                        "<resourcetype>$type</resourcetype></prop><status>HTTP/1.1 200 OK</status>" +
                        "</propstat></response></multistatus>"
                ))
            }
            server.enqueue(MockResponse().setResponseCode(401))
            directory("/dav/照片/", "<collection/>")
            directory("/dav/照片/海边.jpg", "")
            compose.setContent { OpenListScreen(onExit = {}) }
            waitFor("连接并浏览")
            compose.onNodeWithTag("dav_connect").assertIsNotEnabled()
            compose.onNodeWithTag("dav_address").performTextReplacement("http://127.0.0.1:${server.port}/dav/")
            compose.onNodeWithTag("dav_user").performTextInput("test")
            compose.onNodeWithTag("dav_password").performTextInput("incorrect")
            compose.onNodeWithTag("dav_connect").performScrollTo().performClick()
            waitFor("WebDAV 用户名或密码错误，请使用 OpenList 账号")
            compose.onNodeWithTag("dav_password").performTextReplacement("correct")
            compose.onNodeWithTag("dav_connect").performScrollTo().performClick()
            waitFor("照片")
            compose.onNodeWithText("照片").performClick()
            waitFor("海边.jpg")
            compose.onNodeWithTag("dav_backup").assertIsEnabled()
            directory("/dav/照片/", "<collection/>")
            compose.onNodeWithContentDescription("返回").performClick()
            waitFor("照片")
            compose.onNodeWithText("断开").performClick()
            waitFor("连接并浏览")
            compose.onNodeWithTag("dav_connect").assertIsNotEnabled()
            assertEquals(4, server.requestCount)
        }
    }
}
