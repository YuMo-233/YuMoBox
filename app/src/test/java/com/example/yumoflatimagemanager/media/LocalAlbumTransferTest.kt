package com.example.yumoflatimagemanager.media

import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalAlbumTransferTest {
    @get:Rule val temp = TemporaryFolder()

    private val source by lazy { temp.newFile("a.jpg").apply { writeText("selected") } }
    private val visible by lazy { temp.newFolder("trip") }
    private val hidden by lazy { temp.newFolder(".trip") }
    private fun location(hide: Boolean) = if (hide) AlbumWriteLocation(hidden, visible, true)
        else AlbumWriteLocation(visible, hidden, false)

    @Test fun `复制期间开启只落隐藏目录且保留旧图与公开子册`() {
        val child = File(visible, "beijing").apply { mkdir() }
        val childImage = File(child, "a.jpg").apply { writeText("child") }
        val old = File(visible, "a.jpg").apply { writeText("old") }
        val saved = File(hidden, "a(1).jpg").apply { writeText("older") }
        var hide = false
        val result = LocalAlbumTransfer.transfer(source, LocalFileVersion.read(source), "a.jpg",
            move = false, stagingParent = { temp.root },
            checkActive = { if (temp.root.listFiles()!!.any { it.name.endsWith(".pending") }) hide = true },
            commit = { publish -> publish(location(hide)) })
        assertTrue(result.hidden)
        assertFalse(result.renamed)
        assertEquals(File(hidden, "a(2).jpg"), result.file)
        assertEquals("selected", result.file.readText())
        assertEquals("selected", source.readText())
        assertEquals("child", childImage.readText())
        assertEquals("old", old.readText())
        assertEquals("older", saved.readText())
        assertFalse(File(visible, ".nomedia").exists())
        assertFalse(temp.root.listFiles()!!.any { it.name.endsWith(".pending") })
    }

    @Test fun `关闭后移动到原目录并避让待恢复旧图`() {
        val old = File(hidden, "a.jpg").apply { writeText("protected") }
        val result = LocalAlbumTransfer.transfer(source, LocalFileVersion.read(source), "a.jpg",
            move = true, stagingParent = { temp.root }, commit = { it(location(false)) })
        assertFalse(result.hidden)
        assertTrue(result.renamed)
        assertEquals(File(visible, "a(1).jpg"), result.file)
        assertEquals(result.version, LocalFileVersion.read(result.file))
        assertEquals("selected", result.file.readText())
        assertFalse(source.exists())
        assertEquals("protected", old.readText())
    }

    @Test fun `复制中换成同名新文件时保留新文件并只清理自己的临时文件`() {
        val unrelated = temp.newFile(".other.pending").apply { writeText("other") }
        assertThrows(IOException::class.java) {
            LocalAlbumTransfer.transfer(source, LocalFileVersion.read(source), "a.jpg",
                move = false, stagingParent = { temp.root }, commit = { publish ->
                    source.writeText("replacement")
                    publish(location(false))
                })
        }
        assertEquals("replacement", source.readText())
        assertEquals("other", unrelated.readText())
        assertTrue(visible.listFiles()!!.isEmpty())
        assertEquals(listOf(unrelated), temp.root.listFiles()!!.filter { it.name.endsWith(".pending") })
    }

    @Test fun `提交前另一侧出现同名文件时不再落位`() {
        val incoming = File(hidden, "a.jpg")
        assertThrows(IOException::class.java) {
            LocalAlbumTransfer.transfer(source, LocalFileVersion.read(source), "a.jpg",
                move = true, stagingParent = { temp.root }, commit = { it(location(false)) },
                beforePublish = { incoming.writeText("new") })
        }
        assertEquals("selected", source.readText())
        assertEquals("new", incoming.readText())
        assertTrue(visible.listFiles()!!.isEmpty())
    }

    @Test fun `隐私目录不可用时拒绝降级到公开目录`() {
        assertThrows(IOException::class.java) {
            LocalAlbumTransfer.transfer(source, LocalFileVersion.read(source), "a.jpg",
                move = true, stagingParent = { temp.root }, commit = { throw IOException("unavailable") })
        }
        assertEquals("selected", source.readText())
        assertTrue(visible.listFiles()!!.isEmpty())
    }

    @Test fun `取消不留临时照片也不动原件`() {
        assertThrows(CancellationException::class.java) {
            LocalAlbumTransfer.transfer(source, LocalFileVersion.read(source), "a.jpg",
                move = false, stagingParent = { temp.root }, commit = { it(location(false)) },
                checkActive = { throw CancellationException() })
        }
        assertEquals("selected", source.readText())
        assertFalse(temp.root.listFiles()!!.any { it.name.endsWith(".pending") })
    }

    @Test fun `拒绝路径越界目录伪装和另一侧同名改写`() {
        for (invalid in listOf("../a.jpg", "child/a.jpg", "child${92.toChar()}a.jpg", ".nomedia", "", "..")) {
            assertThrows(IOException::class.java) { location(false).destination(invalid) }
        }
        val directory = File(visible, "album.jpg").apply { mkdir() }
        assertThrows(IOException::class.java) { LocalFileVersion.read(directory) }
        File(hidden, "taken.jpg").writeText("old")
        assertThrows(IOException::class.java) { location(false).destination("taken.jpg", allowSuffix = false) }
    }
}
