package com.example.yumoflatimagemanager.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 候选源配置：随包 JSON 解析 + 运行时合并更新。 */
class AuthSourceConfigTest {

    @Test
    fun parseReadsJsonArrayWithDefaults() {
        val json = """
            [
              {"sourceId":"aliyun-web","endpoint":"https://www.alipan.com/","priority":10},
              {"sourceId":"aliyun-openlist","endpoint":"https://api.oplist.org","priority":50,"enabled":false}
            ]
        """.trimIndent()
        val candidates = AuthSourceConfig.parse(json)
        assertEquals(2, candidates.size)
        assertEquals("aliyun-web", candidates[0].sourceId)
        assertEquals("https://www.alipan.com/", candidates[0].endpoint)
        assertEquals(10, candidates[0].priority)
        assertTrue(candidates[0].enabled)
        assertEquals("aliyun-openlist", candidates[1].sourceId)
        assertEquals(false, candidates[1].enabled)
    }

    @Test
    fun parseBlankOrInvalidReturnsEmpty() {
        assertEquals(0, AuthSourceConfig.parse("").size)
        assertEquals(0, AuthSourceConfig.parse("   ").size)
        assertEquals(0, AuthSourceConfig.parse("not json at all").size)
        assertEquals(0, AuthSourceConfig.parse("{ nope }").size)
    }

    @Test
    fun mergeCandidatesKeepsUntouchedBaseOverridesAndSorts() {
        val base = listOf(
            AuthSourceCandidate("s-z", "https://z", 90),
            AuthSourceCandidate("s-a", "https://a", 10),
        )
        val update = listOf(
            AuthSourceCandidate("s-a", "https://a-new", 20),
            AuthSourceCandidate("s-b", "https://b", 15),
        )
        val merged = AuthSourceConfig.mergeCandidates(base, update)

        // 按 priority 升序、sourceId 升序
        assertEquals(listOf("s-b", "s-a", "s-z"), merged.map { it.sourceId })
        assertEquals("https://a-new", merged.first { it.sourceId == "s-a" }.endpoint)
        assertEquals(20, merged.first { it.sourceId == "s-a" }.priority)
        assertEquals("https://z", merged.first { it.sourceId == "s-z" }.endpoint)
    }
}
