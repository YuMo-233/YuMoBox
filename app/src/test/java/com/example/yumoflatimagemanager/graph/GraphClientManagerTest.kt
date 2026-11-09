package com.example.yumoflatimagemanager.graph

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Graph 客户端的纯逻辑单测（不涉及网络）。
 *
 * 当前只覆盖 mtime → ISO8601 转换：这是 mtime 对表补丁的关键，时区或精度写错会让
 * "时间戳较新者覆盖"策略整体失效（云端时间不可比）。
 */
class GraphClientManagerTest {

    @Test
    fun `毫秒时间戳转 UTC ISO8601 秒精度`() {
        // 2026-11-09T07:00:00Z 的毫秒值
        val millis = 1_794_207_600_000L
        assertThat(GraphClientManager.mtimeMillisToIso(millis))
            .isEqualTo("2026-11-09T07:00:00Z")
    }

    @Test
    fun `亚秒部分被截断`() {
        val millis = 1_794_207_600_789L
        assertThat(GraphClientManager.mtimeMillisToIso(millis))
            .isEqualTo("2026-11-09T07:00:00Z")
    }

    @Test
    fun `转换结果以 Z 结尾且不含小数`() {
        val iso = GraphClientManager.mtimeMillisToIso(0L)
        assertThat(iso).isEqualTo("1970-01-01T00:00:00Z")
        assertThat(iso).endsWith("Z")
    }

    // ==================== 429 Retry-After 退避 ====================

    @Test
    fun `429 带 Retry-After 秒数按秒退避`() {
        assertThat(GraphClientManager.retryAfterMillis(429, "12")).isEqualTo(12_000L)
    }

    @Test
    fun `429 无 Retry-After 用默认`() {
        assertThat(GraphClientManager.retryAfterMillis(429, null, defaultMillis = 30_000L))
            .isEqualTo(30_000L)
    }

    @Test
    fun `非 429 一律用默认`() {
        assertThat(GraphClientManager.retryAfterMillis(500, "5", defaultMillis = 7_000L))
            .isEqualTo(7_000L)
    }

    @Test
    fun `Retry-After 被钳制在合理区间`() {
        // 过长（> 300s）钳到 300s；过短（< 1s）钳到 1s
        assertThat(GraphClientManager.retryAfterMillis(429, "9999")).isEqualTo(300_000L)
        assertThat(GraphClientManager.retryAfterMillis(429, "0")).isEqualTo(1_000L)
    }

    @Test
    fun `非数字 Retry-After 回退默认`() {
        assertThat(GraphClientManager.retryAfterMillis(429, "not-a-number", defaultMillis = 5_000L))
            .isEqualTo(5_000L)
    }

    // ==================== upload session 断点续传 ====================

    @Test
    fun `解析 nextExpectedRanges 起点`() {
        assertThat(GraphClientManager.parseNextOffset("""{"nextExpectedRanges":["5242880-"]}"""))
            .isEqualTo(5_242_880L)
        // 带结束值的区间取起点
        assertThat(GraphClientManager.parseNextOffset("""{"nextExpectedRanges":["10485760-15728639"]}"""))
            .isEqualTo(10_485_760L)
    }

    @Test
    fun `nextExpectedRanges 缺失或非法返回 null`() {
        assertThat(GraphClientManager.parseNextOffset("""{}""")).isNull()
        assertThat(GraphClientManager.parseNextOffset("""{"nextExpectedRanges":[]}""")).isNull()
        assertThat(GraphClientManager.parseNextOffset("not json")).isNull()
    }
}
