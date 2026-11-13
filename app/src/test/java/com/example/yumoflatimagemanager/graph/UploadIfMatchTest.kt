package com.example.yumoflatimagemanager.graph

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference

/**
 * If-Match 乐观锁（审查 P0-8）：uploadSmallFile / renameItem 传 ifMatch 时必须把
 * `If-Match` 头发出去；不传时不该有该头。本地 ServerSocket 假冒 Graph，捕获请求头。
 */
@RunWith(RobolectricTestRunner::class)
class UploadIfMatchTest {

    /** 起一个单次响应的假 Graph，跑 action，返回捕获的请求头文本。 */
    private suspend fun captureHeaders(status: String, body: String, action: suspend (String) -> Unit): String {
        val captured = AtomicReference("")
        ServerSocket(0).use { server ->
            val port = server.localPort
            Thread {
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    val sb = StringBuilder()
                    var line: String?
                    do {
                        line = reader.readLine() ?: break
                        sb.append(line).append('\n')
                    } while (line.isNotEmpty())
                    captured.set(sb.toString())
                    val out = sock.getOutputStream()
                    out.write(
                        ("HTTP/1.1 $status\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: ${body.toByteArray().size}\r\n" +
                            "Connection: close\r\n\r\n$body").toByteArray()
                    )
                    out.flush()
                }
            }.apply { isDaemon = true; start() }
            action("http://127.0.0.1:$port")
        }
        return captured.get()
    }

    @Test
    fun `上传带 ifMatch 时发出 If-Match 头`() = runBlocking {
        val headers = captureHeaders("200 OK", """{"id":"i1","name":"a.jpg","size":3}""") { baseUrl ->
            GraphClientManager.uploadSmallFile(
                token = "t", remotePath = "a/b.jpg", bytes = byteArrayOf(1, 2, 3),
                ifMatch = "\"etag-123\"", baseUrl = baseUrl
            )
        }
        assertThat(headers.lowercase()).contains("if-match: \"etag-123\"")
    }

    @Test
    fun `上传不传 ifMatch 时无 If-Match 头`() = runBlocking {
        val headers = captureHeaders("200 OK", """{"id":"i1","name":"a.jpg","size":3}""") { baseUrl ->
            GraphClientManager.uploadSmallFile(
                token = "t", remotePath = "a/b.jpg", bytes = byteArrayOf(1, 2, 3), baseUrl = baseUrl
            )
        }
        assertThat(headers.lowercase()).doesNotContain("if-match")
    }

    @Test
    fun `412 被当作冲突返回 Err`() = runBlocking {
        var result: GraphResult<*>? = null
        captureHeaders("412 Precondition Failed", "") { baseUrl ->
            result = GraphClientManager.uploadSmallFile(
                token = "t", remotePath = "a/b.jpg", bytes = byteArrayOf(1, 2, 3),
                ifMatch = "\"stale\"", baseUrl = baseUrl
            )
        }
        assertThat(result).isInstanceOf(GraphResult.Err::class.java)
        assertThat((result as GraphResult.Err).code).isEqualTo(412)
    }
}
