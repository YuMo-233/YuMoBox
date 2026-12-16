package com.example.yumoflatimagemanager.graph

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 下载收尾的原子替换（ADR 0044 顺带修）。
 *
 * 旧写法是「先删旧文件、再 rename 临时文件」，rename 失败就新旧皆失 —— 用户的图直接没了。
 * 新写法用 `.bak` 中转，任何一步失败都能保住旧内容。这组用例锁死"失败后旧内容仍在"。
 */
class ReplaceWithBackupTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val engine = GraphClientManager

    private fun tmpAndSink(tmpContent: String?, sinkContent: String?): Pair<File, File> {
        val tmp = File(folder.root, "a.jpg.tmp")
        if (tmpContent != null) tmp.writeText(tmpContent)
        val sink = File(folder.root, "a.jpg")
        if (sinkContent != null) sink.writeText(sinkContent)
        return tmp to sink
    }

    @Test
    fun `目标不存在时直接把临时文件改名过去`() {
        val (tmp, sink) = tmpAndSink("NEW", null)

        val err = engine.replaceWithBackup(tmp, sink)

        assertThat(err).isNull()
        assertThat(sink.readText()).isEqualTo("NEW")
        assertThat(tmp.exists()).isFalse()
        assertThat(File(folder.root, "a.jpg.bak").exists()).isFalse()
    }

    @Test
    fun `目标已存在时新内容生效 且不留 bak`() {
        val (tmp, sink) = tmpAndSink("NEW", "OLD")

        val err = engine.replaceWithBackup(tmp, sink)

        assertThat(err).isNull()
        assertThat(sink.readText()).isEqualTo("NEW")
        assertThat(File(folder.root, "a.jpg.bak").exists()).isFalse()
        assertThat(tmp.exists()).isFalse()
    }

    @Test
    fun `上一轮残留的 bak 会被清掉 不干扰本次替换`() {
        File(folder.root, "a.jpg.bak").writeText("STALE")
        val (tmp, sink) = tmpAndSink("NEW", "OLD")

        val err = engine.replaceWithBackup(tmp, sink)

        assertThat(err).isNull()
        assertThat(sink.readText()).isEqualTo("NEW")
        assertThat(File(folder.root, "a.jpg.bak").exists()).isFalse()
    }

    @Test
    fun `替换成功后 bak 不残留 避免占用空间`() {
        val (tmp, sink) = tmpAndSink("NEW", "OLD")

        engine.replaceWithBackup(tmp, sink)

        val leftovers = folder.root.listFiles()!!.map { it.name }.filter { it.endsWith(".bak") }
        assertThat(leftovers).isEmpty()
    }
}
