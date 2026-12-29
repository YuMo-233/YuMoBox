package com.example.yumoflatimagemanager.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语义化版本比较（Item 357 验收第 1 条：8 例以上，含 1.10 > 1.9 与预发布后缀）。
 * 特意不用字符串比较："1.10.0" 按字符串排会小于 "1.9.9"。
 */
class VersionTest {

    @Test
    fun `一点十点零高于一点九点九`() {
        assertTrue(Version.compare("1.10.0", "1.9.9") > 0)
        assertTrue(Version.isNewer("1.10.0", "1.9.9"))
    }

    @Test
    fun `主版本相同比次版本`() {
        assertTrue(Version.compare("1.2.0", "1.1.99") > 0)
    }

    @Test
    fun `完全相同返回零`() {
        assertEquals(0, Version.compare("2.0.0", "2.0.0"))
        assertFalse(Version.isNewer("1.1.7", "1.1.7"))
    }

    @Test
    fun `预发布低于同号正式版`() {
        assertTrue(Version.compare("1.0.0", "1.0.0-beta") > 0)
        assertTrue(Version.compare("1.0.0-beta", "1.0.0") < 0)
    }

    @Test
    fun `补丁号更高的预发布仍高于低号正式版`() {
        assertTrue(Version.compare("1.0.1-alpha", "1.0.0") > 0)
    }

    @Test
    fun `预发布数字标识按数值比较`() {
        assertTrue(Version.compare("1.0.0-alpha.2", "1.0.0-alpha.1") > 0)
    }

    @Test
    fun `允许 v 前缀与缺省段`() {
        assertEquals(0, Version.compare("v1.1.7", "1.1.7"))
        assertEquals(0, Version.compare("1.2", "1.2.0"))
    }

    @Test
    fun `构建元数据不参与比较`() {
        assertEquals(0, Version.compare("1.0.0+build.5", "1.0.0"))
    }

    @Test
    fun `大版本号单独决定高低`() {
        assertTrue(Version.compare("2.0.0", "1.0.0") > 0)
        assertTrue(Version.compare("1.0.0", "2.0.0") < 0)
        assertTrue(Version.isNewer("2.0.0", "1.0.0"))
        assertFalse(Version.isNewer("1.0.0", "2.0.0"))
    }

    @Test
    fun `预发布数字标识低于字母标识`() {
        assertTrue(Version.compare("1.0.0-alpha.1", "1.0.0-alpha.a") < 0)
        assertTrue(Version.compare("1.0.0-alpha.a", "1.0.0-alpha.1") > 0)
    }

    @Test
    fun `无法解析时降级为相等`() {
        assertEquals(0, Version.compare("abc", "1.0.0"))
        assertFalse(Version.isNewer("", "1.0.0"))
    }
}
