package com.example.yumoflatimagemanager.perf

import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.local.AppDatabase
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.model.TagFileManager
import com.example.yumoflatimagemanager.feature.secure.manager.AlbumPrivacyManager
import com.example.yumoflatimagemanager.media.AlbumPathManager
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.example.yumoflatimagemanager.ui.SelectionManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

/**
 * 数据层性能探针（Item 352）：10k 图片 / 10k 标签规模下的纯 JVM 度量。
 *
 * 覆盖：标签 JSON 文件写入放大、标签身份集合命中、纯逻辑（排序/分页/缓存键/文件名规范化）、
 * Room 查询是否走索引（EXPLAIN QUERY PLAN）、安全模式一次切换的文件系统调用次数。
 *
 * 每个用例独立 guard：任何一条炸了只记一行 note，不影响其余用例与工作流退出码。
 *
 * 诚实边界：GitHub runner 是 x86 Linux 虚拟机，无 Android GPU、无真机闪存、无真机 GC 与网络；
 * 这里的毫秒数是「同一 JVM 内相对量级」的对比，不能换算成手机上的体感毫秒。
 * 结论部分区分了「测得到」与「测不到」。
 */
@RunWith(RobolectricTestRunner::class)
class DataLayerPerfProbeTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    @get:Rule
    val singletons = SingletonResetRule()

    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before
    fun setUp() {
        ApplicationProvider.getApplicationContext<android.content.Context>()
        TagFileManager.createTagsDirectory()
    }

    companion object {
        @BeforeClass
        @JvmStatic
        fun requireExplicitRun() {
            assumeTrue("仅按需执行万条数据测量", !System.getenv("PERF_OUT").isNullOrBlank())
        }

        @AfterClass
        @JvmStatic
        fun dumpResults() {
            PerfProbe.dumpToLog()
        }
    }

    // ==================== 工具 ====================

    private fun hexHash(i: Long): String = String.format(Locale.US, "%064x", i)

    private fun heapUsed(): Long {
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    private fun timeCase(name: String, iters: Int, rounds: Int = 3, block: (Int) -> Unit) {
        val perIter = mutableListOf<Double>()
        var heapDelta = 0L
        for (r in 0 until rounds) {
            System.gc()
            val before = heapUsed()
            val t0 = System.nanoTime()
            for (i in 0 until iters) block(i)
            val elapsedMs = (System.nanoTime() - t0) / 1000000.0
            heapDelta = heapUsed() - before
            perIter.add(elapsedMs / iters)
        }
        PerfProbe.record(name, iters, rounds, perIter, heapDelta)
    }

    private fun guard(name: String, body: () -> Unit) {
        try {
            body()
        } catch (t: Throwable) {
            PerfProbe.note(name + "_FAILED", t.javaClass.simpleName + ": " + (t.message ?: ""))
        }
    }

    private fun explain(sqlite: androidx.sqlite.db.SupportSQLiteDatabase, sql: String): String {
        val sb = StringBuilder()
        val cursor = sqlite.query("EXPLAIN QUERY PLAN " + sql)
        try {
            while (cursor.moveToNext()) {
                for (i in 0 until cursor.columnCount) {
                    sb.append(cursor.getString(i) ?: "null")
                    sb.append(" | ")
                }
                sb.append(" ;; ")
            }
        } finally {
            cursor.close()
        }
        return sb.toString()
    }

    private fun buildTagData(n: Int, tagId: Long = 1L, base: Long = 0L): TagData {
        val t = TagData(id = tagId, name = "perf_tag_" + tagId)
        for (i in 0 until n) {
            val idx = base + i
            t.addImageHash(hexHash(idx), "/storage/emulated/0/DCIM/perf/img_" + idx + ".jpg", 1024L + idx)
        }
        return t
    }

    private fun cmpSort(): Comparator<TagEntity> = Comparator<TagEntity> { a, b ->
        val ka = if (a.referencedGroupSortOrder > 0) a.referencedGroupSortOrder else a.normalGroupSortOrder + 1000000
        val kb = if (b.referencedGroupSortOrder > 0) b.referencedGroupSortOrder else b.normalGroupSortOrder + 1000000
        if (ka != kb) ka.compareTo(kb) else a.name.compareTo(b.name)
    }

    // ==================== 1. 纯逻辑（1000 次循环） ====================

    @Test
    fun pure_logic_cases() {
        var sink = 0
        guard("cache_key_build") {
            val base = "content://media/external/images/media/1"
            timeCase("cache_key_build", 1000) { i ->
                sink += (base + "_" + i + "_thumb").length
                sink += (base + "_" + i + "_full_2048").length
            }
        }
        guard("filename_privacy_prefix") {
            timeCase("filename_privacy_prefix", 1000) { i ->
                val name = "album_" + i
                val priv = "." + name
                val conflict = priv.removePrefix(".") + "_20260101_120000.jpg"
                sink += name.length + priv.length + conflict.length
            }
        }
        guard("tag_sort_10k") {
            val tags = (0 until 10000).map {
                TagEntity(id = it.toLong(), name = "tag_" + it, referencedGroupSortOrder = it % 7, normalGroupSortOrder = it % 13)
            }
            val cmp = cmpSort()
            timeCase("tag_sort_10k", 20) {
                sink += tags.sortedWith(cmp).size
            }
        }
        guard("paging_slice_10k") {
            val all = (0 until 10000).toList()
            timeCase("paging_slice_10k", 1000) {
                var acc = 0
                var page = 0
                while (page * 80 < all.size) {
                    val from = page * 80
                    val to = min(from + 80, all.size)
                    acc += all.subList(from, to).size
                    page++
                }
                sink += acc
            }
        }
        guard("tag_identity_membership_10k") {
            val tagData = buildTagData(10000)
            val ids = (0 until 10000).map { hexHash(it.toLong()) }
            timeCase("tag_identity_membership_10k", 100) {
                var hit = 0
                for (id in ids) if (tagData.imageHashes.contains(id)) hit++
                sink += hit
            }
        }
        guard("filter_identity_scan_10k_images_x_50_tags") {
            val tags = (0 until 50).map { t -> buildTagData(200, tagId = (t + 1).toLong(), base = (t * 200).toLong()) }
            val imgs = (0 until 10000).map { hexHash(90000000L + it) }
            timeCase("filter_identity_scan_10k_images_x_50_tags", 20) {
                var matched = 0
                for (img in imgs) {
                    for (t in tags) if (t.imageHashes.contains(img)) matched++
                }
                sink += matched
            }
        }
        if (sink == -1) throw IllegalStateException("unreachable")
    }

    // ==================== 2. 标签 JSON 文件读写（真实文件） ====================

    @Test
    fun tag_file_io_cases() {
        val big = buildTagData(10000)

        guard("tag_write_10k_images") {
            TagFileManager.writeTag(big)
            val size = TagFileManager.getTagFile(1L).length()
            PerfProbe.note("tag_file_bytes_for_10k_images", "" + size)
            timeCase("tag_write_10k_images", 3, rounds = 3) {
                TagFileManager.writeTag(big)
            }
        }

        guard("tag_read_10k_cold") {
            TagFileManager.writeTag(big)
            timeCase("tag_read_10k_cold", 3, rounds = 3) {
                TagFileManager.clearTagCache(1L)
                TagFileManager.readTag(1L)
            }
        }

        guard("tag_add_100_incremental_on_10k_base") {
            TagFileManager.writeTag(big)
            val before = TagFileManager.getTagFile(1L).length()
            val bytes = AtomicLong(0L)
            val t0 = System.nanoTime()
            for (i in 0 until 100) {
                big.addImageHash(hexHash(20000L + i), "/storage/emulated/0/DCIM/perf/extra_" + i + ".jpg", 2048L)
                TagFileManager.writeTag(big)
                bytes.addAndGet(TagFileManager.getTagFile(1L).length())
            }
            val elapsed = (System.nanoTime() - t0) / 1000000.0
            val after = TagFileManager.getTagFile(1L).length()
            PerfProbe.recordOnce(
                "tag_add_100_incremental_on_10k_base", 100, elapsed, 0L,
                mapOf(
                    "json_bytes_before" to before,
                    "json_bytes_after" to after,
                    "bytes_rewritten_total" to bytes.get()
                )
            )
        }

        guard("tag_load_all_50tags_x_200") {
            for (id in 2L..51L) {
                TagFileManager.writeTag(buildTagData(200, tagId = id, base = id * 1000L))
            }
            TagFileManager.resetForTest()
            timeCase("tag_load_all_50tags_x_200", 5, rounds = 3) {
                TagFileManager.resetForTest()
                val all = TagFileManager.getAllTagsById()
                if (all.isEmpty()) throw IllegalStateException("empty")
            }
        }
    }

    // ==================== 3. Room：索引与查询 ====================

    @Test
    fun room_query_cases() {
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val sqlite = db.openHelper.writableDatabase
            val dao = db.tagDao()

            guard("room_insert_10k_crossref") {
                val t0 = System.nanoTime()
                sqlite.beginTransaction()
                try {
                    val stmt = sqlite.compileStatement("INSERT INTO media_tag_cross_ref(mediaPath, tagId) VALUES(?, ?)")
                    for (i in 0 until 10000) {
                        stmt.bindString(1, "img_" + i + ".jpg")
                        stmt.bindLong(2, 1L)
                        stmt.executeInsert()
                    }
                    sqlite.setTransactionSuccessful()
                } finally {
                    sqlite.endTransaction()
                }
                PerfProbe.recordOnce("room_insert_10k_crossref", 10000, (System.nanoTime() - t0) / 1000000.0, 0L, emptyMap())
            }

            guard("room_insert_3000_tags") {
                val t0 = System.nanoTime()
                runBlocking {
                    for (i in 0 until 3000) {
                        dao.insertTag(TagEntity(name = "t_" + i, parentId = 1L, sortOrder = i))
                    }
                }
                PerfProbe.recordOnce("room_insert_3000_tags", 3000, (System.nanoTime() - t0) / 1000000.0, 0L, emptyMap())
            }

            guard("room_query_media_paths_by_tag") {
                timeCase("room_query_media_paths_by_tag", 20) {
                    val rows = runBlocking { dao.getMediaPathsByTagId(1L) }
                    if (rows.isEmpty()) throw IllegalStateException("empty")
                }
            }

            guard("room_query_tags_by_parent_3000") {
                timeCase("room_query_tags_by_parent_3000", 20) {
                    val rows = runBlocking { dao.getTagsByParentId(1L) }
                    if (rows.isEmpty()) throw IllegalStateException("empty")
                }
            }

            guard("room_count_media_with_tag_10k_params") {
                val paths = (0 until 10000).map { "img_" + it + ".jpg" }
                val t0 = System.nanoTime()
                var outcome = -1L
                try {
                    outcome = runBlocking { dao.countMediaWithTag(paths, 1L) }.toLong()
                } catch (t: Throwable) {
                    PerfProbe.note("room_count_media_with_tag_10k_params_error", t.javaClass.simpleName + ": " + (t.message ?: ""))
                }
                PerfProbe.recordOnce(
                    "room_count_media_with_tag_10k_params", 1,
                    (System.nanoTime() - t0) / 1000000.0, 0L, mapOf("result_or_minus1" to outcome)
                )
            }

            guard("room_explain_plans") {
                PerfProbe.note("explain_crossref_by_tag", explain(sqlite, "SELECT * FROM media_tag_cross_ref WHERE tagId = ?"))
                PerfProbe.note("explain_crossref_by_media_path", explain(sqlite, "SELECT * FROM media_tag_cross_ref WHERE mediaPath = ?"))
                PerfProbe.note("explain_tags_by_parent", explain(sqlite, "SELECT id FROM tags WHERE parentId = ? ORDER BY sortOrder ASC, id ASC"))
                PerfProbe.note("explain_all_tagged_paths", explain(sqlite, "SELECT DISTINCT mediaPath FROM media_tag_cross_ref"))
            }
        } finally {
            db.close()
        }
    }

    // ==================== 4. 安全模式一次切换的文件系统调用次数 ====================

    @Test
    fun secure_mode_toggle_call_counts() {
        val albumCount = 3
        val pathsPerAlbum = 2000
        val allPathsCalls = AtomicInteger(0)
        val mediaCalls = AtomicInteger(0)
        val subCalls = AtomicInteger(0)
        val privCalls = AtomicInteger(0)
        val addCalls = AtomicInteger(0)

        val selection = mockk<SelectionManager>(relaxed = true)
        every { selection.selectedAlbums } returns List(albumCount) { i ->
            Album(id = "alb_$i", name = "相册$i", coverImage = 0, count = 10, type = AlbumType.CUSTOM)
        }
        every { selection.clearSelection() } returns Unit
        every { selection.toggleSelectionMode() } returns Unit
        val media = mockk<MediaContentManager>(relaxed = true)

        val done = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = AlbumPrivacyManager(
            context = ctx,
            scope = scope,
            selectionManager = selection,
            mediaContentManager = media,
            findAlbumRealPath = { null },
            onRequestSubfolderConfirm = { _, confirm, _ -> confirm() },
            onLoadAlbumData = { done.countDown() }
        )

        var mocked = false
        try {
            mockkObject(SecureModeManager)
            mockkObject(AlbumPathManager)
            mocked = true
            every { SecureModeManager.isSecureModeEnabled(any()) } returns true
            every { SecureModeManager.isAlbumPrivate(any(), any()) } returns false
            every { AlbumPathManager.getAllAlbumRealPaths(any(), any()) } answers {
                allPathsCalls.incrementAndGet(); List(pathsPerAlbum) { "/perf/$it" }
            }
            every { SecureModeManager.containsMediaFiles(any()) } answers { mediaCalls.incrementAndGet(); true }
            every { SecureModeManager.containsSubFolders(any()) } answers { subCalls.incrementAndGet(); false }
            coEvery { SecureModeManager.makeAlbumPrivate(any(), any()) } answers { privCalls.incrementAndGet(); true }
            every { SecureModeManager.addPrivateAlbum(any(), any()) } answers { addCalls.incrementAndGet() }

            val t0 = System.nanoTime()
            manager.toggleSelectedAlbumsPrivacy()
            val deadline = System.currentTimeMillis() + 30000
            while (!done.await(20, TimeUnit.MILLISECONDS) && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
            }
            val elapsed = (System.nanoTime() - t0) / 1000000.0
            val finished = done.count == 0L

            PerfProbe.note("secure_toggle_finished", "" + finished)
            PerfProbe.note("secure_toggle_albums", "" + albumCount)
            PerfProbe.note("secure_toggle_paths_per_album", "" + pathsPerAlbum)
            PerfProbe.note("secure_toggle_getAllAlbumRealPaths_calls", "" + allPathsCalls.get())
            PerfProbe.note("secure_toggle_containsMediaFiles_calls", "" + mediaCalls.get())
            PerfProbe.note("secure_toggle_containsSubFolders_calls", "" + subCalls.get())
            PerfProbe.note("secure_toggle_makeAlbumPrivate_calls", "" + privCalls.get())
            PerfProbe.note("secure_toggle_addPrivateAlbum_calls", "" + addCalls.get())
            PerfProbe.note("secure_toggle_elapsed_ms", String.format(Locale.US, "%.1f", elapsed))
            PerfProbe.note(
                "secure_toggle_fs_ops_estimate",
                "" + (allPathsCalls.get() * pathsPerAlbum + mediaCalls.get() * 2 + subCalls.get() * 2)
            )
        } catch (t: Throwable) {
            PerfProbe.note("secure_toggle_call_counts_FAILED", t.javaClass.simpleName + ": " + (t.message ?: ""))
        } finally {
            if (mocked) {
                try { unmockkObject(AlbumPathManager) } catch (e: Throwable) {}
                try { unmockkObject(SecureModeManager) } catch (e: Throwable) {}
            }
            scope.cancel()
        }
    }

    @Test
    fun secure_mode_real_fs_calls() {
        val root = storage.folder.root
        val dir = File(root, "perf_album_0")
        dir.mkdirs()
        val files = 2000
        for (i in 0 until files) File(dir, "img_$i.jpg").createNewFile()
        val paths = (0 until files).map { File(dir, "img_$it.jpg").absolutePath }
        PerfProbe.note("secure_real_files", "" + files)

        guard("secure_containsMediaFiles_2000_files") {
            val ok = SecureModeManager.containsMediaFiles(dir.absolutePath)
            if (!ok) throw IllegalStateException("expected media")
            timeCase("secure_containsMediaFiles_2000_files", 50) {
                SecureModeManager.containsMediaFiles(dir.absolutePath)
            }
        }

        guard("secure_containsSubFolders_2000_files") {
            timeCase("secure_containsSubFolders_2000_files", 50) {
                SecureModeManager.containsSubFolders(dir.absolutePath)
            }
        }

        guard("secure_stat_exists_2000_paths") {
            timeCase("secure_stat_exists_2000_paths", 50) {
                for (p in paths) File(p).exists()
            }
        }
    }
}
