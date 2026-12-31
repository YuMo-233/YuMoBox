package com.example.yumoflatimagemanager.secure

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PublicAlbumScanTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun noDirectoryReadUntilBackgroundTaskRuns() = runBlocking {
        val folder = File(tmp.root, "测试相册")
        val submitted = mutableListOf<String>()
        var checks = 0
        // runBlocking 的子任务要到调用方挂起后才运行。排队时目录还不存在。
        val job = schedulePublicAlbumScan(folder, { checks++; true }) { submitted.addAll(it) }
        assertEquals(0, checks)
        assertTrue(folder.mkdir())
        val image = File(folder, "原图.jpg").apply { createNewFile() }
        job.join()
        assertEquals(listOf(image.absolutePath), submitted)
    }

    @Test fun scanInBoundedBatchesSkipsHiddenFilesAndSubdirectories() = runBlocking {
        val folder = tmp.newFolder("照片")
        val pictures = List(401) { File(folder, "$it.jpg").apply { createNewFile() }.absolutePath }
        File(folder, ".metadata_cache").createNewFile()
        File(folder, "sub.jpg").mkdir()
        val batches = mutableListOf<List<String>>()
        schedulePublicAlbumScan(folder, { true }) { batches.add(it.toList()) }.join()
        assertEquals(listOf(200, 200, 1), batches.map { it.size })
        assertEquals(pictures.toSet(), batches.flatten().toSet())
    }

    @Test fun switchingBackStopsPendingBatches() = runBlocking {
        val folder = tmp.newFolder("public")
        repeat(404) { File(folder, "$it.jpg").createNewFile() }
        var current = true
        var sent = 0
        schedulePublicAlbumScan(folder, { current }) { paths ->
            sent += paths.size
            current = false
        }.join()
        assertEquals(200, sent)
    }

    @Test fun onlyChangedPathsIncludingMissingPhotosAreReported() = runBlocking {
        val folder = tmp.newFolder("mixed")
        val moved = File(folder, "moved.jpg")
        val restored = File(folder, "restored.jpg").apply { createNewFile() }
        File(folder, "untouched.jpg").createNewFile()
        File(folder, "nested.jpg").mkdir()
        val changed = listOf(moved.name, restored.name, "nested.jpg", "nested.jpg/child.jpg", "keep.pdf")
        val paths = mutableListOf<String>()
        schedulePublicAlbumScan(folder, { true }, changed) { paths.addAll(it) }.join()
        assertEquals(listOf(moved.path, restored.path), paths)
    }

    @Test fun reversalCancelsQueuedExactPaths() = runBlocking {
        val folder = tmp.newFolder("album")
        var current = true
        var count = 0
        schedulePublicAlbumScan(folder, { current }, List(403) { "$it.jpg" }) { batch ->
            count += batch.size
            current = false
        }.join()
        assertEquals(200, count)
    }

    @Test fun neverSubmitsHiddenMarkedOrObsoleteAlbums() = runBlocking {
        val hidden = tmp.newFolder(".private")
        val marked = tmp.newFolder("marked")
        val old = tmp.newFolder("stale")
        File(marked, ".nomedia").createNewFile()
        var sent = 0
        for (folder in listOf(hidden, marked, old)) {
            File(folder, "pic.jpg").createNewFile()
            schedulePublicAlbumScan(folder, { folder != old }) { sent += it.size }.join()
        }
        assertEquals(0, sent)
    }
}
