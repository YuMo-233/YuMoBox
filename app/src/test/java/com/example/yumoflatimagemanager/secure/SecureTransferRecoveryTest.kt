package com.example.yumoflatimagemanager.secure

import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SecureTransferRecoveryTest {
    @get:Rule val storage = TempExternalStorageRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val locations get() = SecureLocations(app)
    private fun execute(item: SecureLocations.Location, hide: Boolean, current: () -> Boolean = { true }) {
        DirectMediaTransfer(app, item, current) { _, _ -> }.run(hide)
    }

    @Test fun interruptedMoveRestoresOnlyTheActualDifference() {
        val album = storage.folder.newFolder("mixed")
        val child = File(album, "sub.jpg").apply { mkdir() }
        val keep = File(child, "a.jpg").apply { writeText("keep") }
        val record = locations.reserve(album)
        locations.ensureHidden(album)
        val pending = JSONArray().put("in").put("a.jpg").put("a.jpg").put("b.jpg").put("b.jpg")
        locations.prefs.edit().putString("moving:${album.path}", pending.toString()).commit()
        File(record.hidden, "a.jpg").writeText("a")
        File(album, "b.jpg").writeText("b")
        execute(record, false)
        assertEquals("a", File(album, "a.jpg").readText())
        assertEquals("b", File(album, "b.jpg").readText())
        assertEquals("keep", keep.readText())
        assertFalse(locations.prefs.contains("moving:${album.path}"))
    }

    @Test fun twoCopiesOrNoCopiesAreNotGuessedAwayAfterCrash() {
        for (count in listOf(0, 2)) {
            val album = storage.folder.newFolder("ambiguous$count")
            val record = locations.reserve(album)
            locations.ensureHidden(album)
            val journal = "moving:${album.path}"
            locations.prefs.edit().putString(journal, JSONArray().put("out").put("x.jpg").put("x.jpg").toString()).commit()
            val sides = listOf(album, record.hidden).map { File(it, "x.jpg") }
            sides.take(count).forEachIndexed { n, file -> file.writeText("$n") }
            assertThrows(IOException::class.java) { execute(record, false) }
            assertTrue(locations.prefs.contains(journal))
            assertEquals(count, sides.count { it.exists() })
            sides.take(count).forEachIndexed { n, file -> assertEquals("$n", file.readText()) }
        }
    }

    @Test fun restartNeverReconcilesAChildDirectoryAsAnAbsentPhoto() {
        val album = storage.folder.newFolder("interrupted")
        val record = locations.reserve(album)
        locations.ensureHidden(album)
        val child = File(album, "new.jpg").apply { mkdir() }
        val keep = File(child, "note.txt").apply { writeText("safe") }
        val source = File(record.hidden, "new.jpg").apply { writeText("original") }
        val key = "moving:${album.path}"
        locations.prefs.edit().putString(key, JSONArray().put("out").put("new.jpg").put("new.jpg").toString()).commit()
        assertThrows(IOException::class.java) { execute(record, false) }
        assertTrue(locations.prefs.contains(key))
        assertEquals("safe", keep.readText())
        assertEquals("original", source.readText())
    }

    @Test fun reverseAfterFirstBatchOnlyRestoresWhatAlreadyMoved() {
        val album = storage.folder.newFolder("rapid")
        val record = locations.reserve(album)
        val files = List(270) { File(album, "$it.jpg").apply { writeText("image-$it") } }
        var current = true
        DirectMediaTransfer(app, record, { current }) { completed, _ ->
            if (completed >= 128) current = false
        }.run(true)
        assertEquals(128, record.hidden.listFiles()!!.count(DirectMedia::eligible))
        assertEquals(142, files.count { it.exists() })
        var restored = 0
        DirectMediaTransfer(app, record, { true }) { completed, _ -> restored = completed }.run(false)
        assertEquals(128, restored)
        files.forEachIndexed { index, file -> assertEquals("image-$index", file.readText()) }
    }

    @Test fun replacingAnUnmovedPhotoDuringTheFirstBatchStopsItsMove() {
        val album = storage.folder.newFolder("external")
        val record = locations.reserve(album)
        val originals = List(149) { File(album, "$it.jpg").apply { writeText("before") } }
        var replaced: File? = null
        val task = DirectMediaTransfer(app, record, { true }) { completed, _ ->
            if (completed >= 128 && replaced == null) {
                replaced = originals.first { it.exists() }.apply { writeText("a different photo") }
            }
        }
        assertThrows(IOException::class.java) { task.run(true) }
        val incoming = checkNotNull(replaced)
        assertEquals("a different photo", incoming.readText())
        assertFalse(File(record.hidden, incoming.name).exists())
        assertEquals(originals.size, originals.count { it.exists() } + record.hidden.listFiles()!!.count(DirectMedia::eligible))
    }

    @Test fun unexpectedHiddenFolderSurvivesAnEntireRoundTrip() {
        val public = storage.folder.newFolder("Book")
        val other = storage.folder.newFolder(".Book")
        val original = File(public, "1.jpg").apply { writeText("public") }
        val thirdParty = File(other, "1.jpg").apply { writeText("different") }
        val flag = File(other, ".nomedia").apply { createNewFile() }
        val record = locations.reserve(public)
        assertNotEquals(other, record.hidden)
        execute(record, true)
        assertTrue(File(record.hidden, original.name).isFile)
        execute(record, false)
        assertEquals("public", original.readText())
        assertEquals("different", thirdParty.readText())
        assertTrue(flag.isFile)
    }

    @Test fun cancellingAtTheLastDirectoryCheckLeavesNoMarkersAndAllowsRetry() {
        val dir = storage.folder.newFolder("cancel")
        locations.markManaged(dir)
        val item = locations.reserve(dir)
        val photo = File(dir, "1.jpg").apply { writeText("one") }
        var current = true
        execute(item, true) {
            if (File(dir, item.marker.name).exists()) current = false
            current
        }
        assertFalse(current)
        assertEquals(listOf(photo), dir.listFiles()!!.toList())
        assertFalse(item.hidden.exists())
        assertFalse(locations.prefs.contains("moving:${dir.path}"))
        execute(item, true)
        assertEquals("one", File(item.hidden, photo.name).readText())
        execute(item, false)
        assertEquals("one", photo.readText())
    }

    @Test fun newChildDuringJournalWriteCancelsWholeDirectoryRename() {
        val dir = storage.folder.newFolder("late")
        locations.markManaged(dir)
        val item = locations.reserve(dir)
        val photo = File(dir, "1.jpg").apply { writeText("one") }
        val child = File(dir, "child")
        val nested = File(child, "2.jpg")
        assertThrows(IOException::class.java) {
            execute(item, true) {
                if (File(dir, item.marker.name).exists() && child.mkdir()) nested.writeText("two")
                true
            }
        }
        assertEquals("one", photo.readText())
        assertEquals("two", nested.readText())
        assertFalse(item.hidden.exists())
        assertFalse(File(dir, item.marker.name).exists())
        execute(item, true)
        assertEquals("two", nested.readText())
        assertEquals("one", File(item.hidden, "1.jpg").readText())
    }

    @Test fun directoryAtCacheNameRemainsHiddenOnRestore() {
        val dir = storage.folder.newFolder("managed")
        locations.markManaged(dir)
        val item = locations.reserve(dir)
        val photo = File(dir, "1.jpg").apply { writeText("one") }
        execute(item, true)
        val child = SecureMediaTimes(item).file.apply { assertTrue(mkdir()) }
        val nested = File(child, "private.jpg").apply { writeText("keep hidden") }
        execute(item, false)
        assertEquals("one", photo.readText())
        assertTrue(item.ready())
        assertEquals("keep hidden", nested.readText())
        assertFalse(File(dir, child.name).exists())
    }

    @Test fun folderRecreatedDuringFastHideIsNeverRemoved() {
        val original = storage.folder.newFolder("new")
        val picture = File(original, "1.jpg").apply { writeText("old") }
        locations.markManaged(original)
        val record = locations.reserve(original)
        execute(record, true)
        assertFalse(original.exists())
        val nested = File(original, "B/C").apply { mkdirs() }
        val keep = File(nested, "1.jpg").apply { writeText("public") }
        val note = File(original, ".memo").apply { writeText("other") }
        execute(record, false)
        assertEquals("public", keep.readText())
        assertEquals("old", picture.readText())
        assertEquals("other", note.readText())
        assertFalse(locations.managed(original))
    }
}
