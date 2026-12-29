package com.example.yumoflatimagemanager.perf

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.media.AlbumPathManager
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.fakes.RoboCursor
import java.io.File

/**
 * Item 356-A 验收探针：相册目录枚举从 O(文件数) 降到 O(不同目录数)。
 *
 * 判据：
 * 1) 单个相册 1 万行同一个 RELATIVE_PATH，`getAlbumRealPath` 只 stat 一次目录（老实现每行一次）；
 * 2) 同一目录多行去重后，每个不同目录只 stat 一次；
 * 3) 返回路径与「全量枚举取首项」逐条一致（含顺序）。
 */
@RunWith(RobolectricTestRunner::class)
class AlbumPathEnumerationPerfTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    private lateinit var ctx: Context
    private var origProbe: ((File) -> Boolean)? = null
    private var origQuery: ((Context, Uri, Array<String>, String?, Array<String>?, String?) -> Cursor?)? = null

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        origProbe = AlbumPathManager.directoryProbe
        origQuery = AlbumPathManager.queryRunner
    }

    @After
    fun tearDown() {
        origProbe?.let { AlbumPathManager.directoryProbe = it }
        origQuery?.let { AlbumPathManager.queryRunner = it }
    }

    private fun cursorFor(rows: List<String>): RoboCursor = RoboCursor().apply {
        setColumnNames(
            listOf(
                MediaStore.Files.FileColumns.BUCKET_ID,
                MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME,
                MediaStore.Files.FileColumns.RELATIVE_PATH
            )
        )
        setResults(rows.map { arrayOf<Any?>(1L, "album", it) }.toTypedArray())
    }

    @Test
    fun `单相册一万文件只探测一次目录`() {
        val ext = StoragePathCompat.getExternalStorageDirectory(ctx).absolutePath
        val target = "$ext/DCIM/Cam"
        var probes = 0
        AlbumPathManager.directoryProbe = { f ->
            probes++
            f == File(target)
        }
        AlbumPathManager.queryRunner = { _, _, _, _, _, _ -> cursorFor(List(10_000) { "DCIM/Cam" }) }

        val t0 = System.nanoTime()
        val path = AlbumPathManager.getAlbumRealPath(ctx, "Cam")
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("PERF-A getAlbumRealPath rows=10000 existsProbes=$probes elapsedMs=$ms")

        assertThat(path).isEqualTo(target)
        assertThat(probes).isEqualTo(1)
    }

    @Test
    fun `同目录一万行去重后只探测两次`() {
        val ext = StoragePathCompat.getExternalStorageDirectory(ctx).absolutePath
        val target = "$ext/DCIM/Cam"
        var probes = 0
        AlbumPathManager.directoryProbe = { f ->
            probes++
            f == File(target)
        }
        AlbumPathManager.queryRunner = { _, _, _, _, _, _ -> cursorFor(List(10_000) { "DCIM/Cam" }) }

        val paths = AlbumPathManager.getAllAlbumRealPaths(ctx, "Cam")
        println("PERF-A getAllAlbumRealPaths rows=10000 existsProbes=$probes")

        // 1 个不同目录 + 1 次兜底探测（albumId 本身）；老实现是 10000 次
        assertThat(paths).containsExactly(target).inOrder()
        assertThat(probes).isEqualTo(2)
    }

    @Test
    fun `多目录只按不同目录探测`() {
        val ext = StoragePathCompat.getExternalStorageDirectory(ctx).absolutePath
        val existing = setOf("$ext/DCIM/A", "$ext/Pictures/B", "$ext/DCIM/C").mapTo(mutableSetOf(), ::File)
        var probes = 0
        AlbumPathManager.directoryProbe = { f ->
            probes++
            f in existing
        }
        // 900 行散在 3 个目录：DCIM/A 400、Pictures/B 300、DCIM/C 200
        val rows = List(400) { "DCIM/A" } + List(300) { "Pictures/B" } + List(200) { "DCIM/C" }
        AlbumPathManager.queryRunner = { _, _, _, _, _, _ -> cursorFor(rows) }

        val paths = AlbumPathManager.getAllAlbumRealPaths(ctx, "A")

        assertThat(paths).containsExactly("$ext/DCIM/A", "$ext/Pictures/B", "$ext/DCIM/C").inOrder()
        // 3 个不同目录 + 1 次兜底探测（"A" 不在 existing 中，返回 null）
        assertThat(probes).isEqualTo(4)
    }

    @Test
    fun `单条路径与全量枚举首项一致`() {
        val ext = StoragePathCompat.getExternalStorageDirectory(ctx).absolutePath
        val dirs = listOf("DCIM/A", "Pictures/B", "DCIM/A")
        val existing = setOf("$ext/DCIM/A", "$ext/Pictures/B").mapTo(mutableSetOf(), ::File)
        AlbumPathManager.directoryProbe = { f -> f in existing }
        AlbumPathManager.queryRunner = { _, _, _, _, _, _ -> cursorFor(dirs) }

        val all = AlbumPathManager.getAllAlbumRealPaths(ctx, "A")
        val single = AlbumPathManager.getAlbumRealPath(ctx, "A")

        assertThat(all).containsExactly("$ext/DCIM/A", "$ext/Pictures/B").inOrder()
        assertThat(single).isEqualTo(all.firstOrNull())
    }
}
