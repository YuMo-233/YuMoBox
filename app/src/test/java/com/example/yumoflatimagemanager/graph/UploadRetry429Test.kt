package com.example.yumoflatimagemanager.graph

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

/**
 * 真实 429 + Retry-After 退避的端到端验证（本地 ServerSocket 假冒 Graph）：
 * 第一次请求返回 429 + `Retry-After: 1`，第二次返回 200 + 合法 driveItem。
 * 断言 [GraphClientManager.uploadSmallFile] 会**退避后重试并成功**。
 *
 * 用本地 socket 而非 MockWebServer：项目未引 MockWebServer，且这能真实走 OkHttp 的
 * 请求/响应与我们的重试循环（含读取 Retry-After 头）。
 */
@RunWith(RobolectricTestRunner::class)
class UploadRetry429Test {

    @Test
    fun `429 后按 Retry-After 重试并最终成功`() = runBlocking {
        val hits = AtomicInteger(0)
        ServerSocket(0).use { server ->
            val port = server.localPort
            val worker = Thread {
                repeat(2) {
                    server.accept().use { sock ->
                        // 读取请求头（读到空行为止）
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        var line: String?
                        do { line = reader.readLine() } while (!line.isNullOrEmpty())
                        val n = hits.incrementAndGet()
                        val out = sock.getOutputStream()
                        if (n == 1) {
                            val body = ""
                            out.write(
                                ("HTTP/1.1 429 Too Many Requests\r\n" +
                                    "Retry-After: 1\r\n" +
                                    "Content-Length: ${body.length}\r\n" +
                                    "Connection: close\r\n\r\n$body").toByteArray()
                            )
                        } else {
                            val body = """{"id":"item1","name":"x.jpg","size":3}"""
                            out.write(
                                ("HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: application/json\r\n" +
                                    "Content-Length: ${body.toByteArray().size}\r\n" +
                                    "Connection: close\r\n\r\n$body").toByteArray()
                            )
                        }
                        out.flush()
                    }
                }
            }.apply { isDaemon = true; start() }

            val started = System.currentTimeMillis()
            val result = GraphClientManager.uploadSmallFile(
                token = "t",
                remotePath = "a/b.jpg",
                bytes = byteArrayOf(1, 2, 3),
                baseUrl = "http://127.0.0.1:$port"
            )
            val elapsed = System.currentTimeMillis() - started
            worker.join(3000)

            assertThat(result).isInstanceOf(GraphResult.Ok::class.java)
            assertThat((result as GraphResult.Ok).value.id).isEqualTo("item1")
            assertThat(hits.get()).isEqualTo(2)             // 真实重试了一次
            assertThat(elapsed).isAtLeast(900L)             // 确实按 Retry-After: 1s 退避了
        }
    }
}
