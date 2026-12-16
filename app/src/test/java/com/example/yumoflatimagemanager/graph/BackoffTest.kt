package com.example.yumoflatimagemanager.graph

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 重试退避与 429 解析的纯逻辑回归。
 *
 * 这些是并发提速后的“安全阀”：并发越高越容易撞 429/5xx，退避序列错了会导致连撞限流或等待过久。
 */
class BackoffTest {

    @Test
    fun `指数退避序列 500 1000 2000 4000 8000 封顶`() {
        assertThat(GraphClientManager.backoffDelay(0)).isEqualTo(500)
        assertThat(GraphClientManager.backoffDelay(1)).isEqualTo(1000)
        assertThat(GraphClientManager.backoffDelay(2)).isEqualTo(2000)
        assertThat(GraphClientManager.backoffDelay(3)).isEqualTo(4000)
        assertThat(GraphClientManager.backoffDelay(4)).isEqualTo(8000)
        // 超过 cap 一律封顶，不再翻倍
        assertThat(GraphClientManager.backoffDelay(5)).isEqualTo(8000)
        assertThat(GraphClientManager.backoffDelay(100)).isEqualTo(8000)
    }

    @Test
    fun `负 attempt 视为 0`() {
        assertThat(GraphClientManager.backoffDelay(-3)).isEqualTo(500)
    }

    @Test
    fun `Retry-After 数字秒解析并夹取`() {
        // 正常：秒 → 毫秒
        assertThat(GraphClientManager.retryAfterMillis(429, "3")).isEqualTo(3_000)
        // 过小夹到 1s
        assertThat(GraphClientManager.retryAfterMillis(429, "0")).isEqualTo(1_000)
        // 过大夹到 300s
        assertThat(GraphClientManager.retryAfterMillis(429, "9999")).isEqualTo(300_000)
    }

    @Test
    fun `非 429 或缺头返回默认值`() {
        assertThat(GraphClientManager.retryAfterMillis(500, "3")).isEqualTo(30_000)
        assertThat(GraphClientManager.retryAfterMillis(429, null)).isEqualTo(30_000)
        assertThat(GraphClientManager.retryAfterMillis(429, "")).isEqualTo(30_000)
        // 非数字（HTTP-date）回落到默认
        assertThat(GraphClientManager.retryAfterMillis(429, "Wed, 21 Oct 2015 07:28:00 GMT")).isEqualTo(30_000)
    }

    @Test
    fun `分片大小满足 Graph 硬约束`() {
        // 320 KiB 的整数倍、单片 < 60 MiB（官方硬约束，错了末片会提交失败）
        val chunk = GraphClientManager.CHUNK_SIZE
        assertThat(chunk % (320 * 1024)).isEqualTo(0)
        assertThat(chunk).isLessThan(60 * 1024 * 1024)
        // 官方推荐 5–10 MiB；我们取 10 MiB 以减少往返
        assertThat(chunk).isEqualTo(10 * 1024 * 1024)
    }
}