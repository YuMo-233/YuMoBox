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
 * 1) 同一相册 1 万行记录只探测一次其目录，另探测一次根目录兼容位置。
 * 2) 每个不同目录只探测一次。
 * 3) 同名多目录时单条查询必须拒绝猜测。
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
                MediaStore.Files.FileColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.VOLUME_NAME
            )
        )
        setResults(rows.map { arrayOf<Any?>(1L, "album", it, "external_primary") }.toTypedArray())
    }

    @Test
    fun `单相册一万文件只探测来源和旧根目录各一次`() {
        val ext = StoragePathCompat.getExternalStorageDirectory(ctx).absolutePath
        val target = File(ext, "DCIM/Cam").absolutePath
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
        assertThat(probes).isEqualTo(2)
    }

    @Test
    fun `同目录一万行去重后只探测两次`() {
        val ext = StoragePathCompat.getExternalStorageDirectory(ctx).absolutePath
        val target = File(ext, "DCIM/Cam").absolutePath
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
        val existing = setOf("$ext/DCIM/A", "$ext/Pictures/A", "$ext/Download/A").mapTo(mutableSetOf(), ::File)
        var probes = 0
        AlbumPathManager.directoryProbe = { f ->
            probes++
            f in existing
        }
        // 900 行散在 3 个同名目录。
        val rows = List(400) { "DCIM/A" } + List(300) { "Pictures/A" } + List(200) { "Download/A" }
        AlbumPathManager.queryRunner = { _, _, _, _, _, _ -> cursorFor(rows) }

        val paths = AlbumPathManager.getAllAlbumRealPaths(ctx, "A")

        assertThat(paths).containsExactlyElementsIn(existing.map { it.absolutePath }).inOrder()
        // 3 个不同目录 + 1 次兜底探测（"A" 不在 existing 中，返回 null）
        assertThat(probes).isEqualTo(4)
    }

    @Test
    fun `同名多目录时拒绝取第一项`() {
        val ext = StoragePathCompat.getExternalStorageDirectory(ctx).absolutePath
        val dirs = listOf("DCIM/A", "Pictures/A", "DCIM/A")
        val existing = setOf("$ext/DCIM/A", "$ext/Pictures/A").mapTo(mutableSetOf(), ::File)
        AlbumPathManager.directoryProbe = { f -> f in existing }
        AlbumPathManager.queryRunner = { _, _, _, _, _, _ -> cursorFor(dirs) }

        val all = AlbumPathManager.getAllAlbumRealPaths(ctx, "A")
        val single = AlbumPathManager.getAlbumRealPath(ctx, "A")

        assertThat(all).containsExactlyElementsIn(existing.map { it.absolutePath }).inOrder()
        assertThat(single).isNull()
    }
}
