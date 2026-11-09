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
}
