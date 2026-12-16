package com.example.yumoflatimagemanager.utils

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * AtomicFile 语义（ADR 0044 的写盘完整性基础）。
 *
 * 核心承诺：写成功则内容完整、目标位置有且仅有一个完整文件；失败则旧内容原样保留，
 * **绝不出现半截文件**。这是"标签写到一半被杀 → 标签消失"的根治点。
 */
@RunWith(RobolectricTestRunner::class)
class AtomicFileTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `新建文件写入后内容完整 且不留 tmp`() {
        val target = File(folder.root, "a.json")

        val ok = AtomicFile.writeText(target, """{"v":1}""")

        assertThat(ok).isTrue()
        assertThat(target.readText()).isEqualTo("""{"v":1}""")
        assertThat(File(folder.root, "a.json.tmp").exists()).isFalse()
    }

    @Test
    fun `覆盖已有文件后是新内容 且不留 tmp`() {
        val target = File(folder.root, "a.json")
        target.writeText("old")

        assertThat(AtomicFile.writeText(target, "new")).isTrue()

        assertThat(target.readText()).isEqualTo("new")
        assertThat(File(folder.root, "a.json.tmp").exists()).isFalse()
    }

    @Test
    fun `父目录不存在时自动创建`() {
        val target = File(File(folder.root, "nested/deep"), "a.json")

        assertThat(AtomicFile.writeText(target, "x")).isTrue()

        assertThat(target.readText()).isEqualTo("x")
    }

    @Test
    fun `中文内容按 UTF-8 原样写回`() {
        val target = File(folder.root, "标签.json")

        assertThat(AtomicFile.writeText(target, """{"name":"南梁"}""")).isTrue()

        assertThat(target.readText()).isEqualTo("""{"name":"南梁"}""")
    }
}
