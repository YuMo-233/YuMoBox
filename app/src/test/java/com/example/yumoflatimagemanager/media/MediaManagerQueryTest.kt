package com.example.yumoflatimagemanager.media

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.data.SortType
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * MediaManager 测试（ADR 0029）。
 *
 * 分两块：
 * 1) `loadImagesFromDevice` 的 MediaStore 查询——Robolectric 4.17 给 MediaStore 注册了真实内存
 *    provider，用 insert 造数据、走生产查询路径，只断言稳定的部分（数量/名称/类型/大小），
 *    不对 provider 会改写的时间戳与推导出的 bucket 做精确断言。
 * 2) `loadImagesFromPrivateFolder` 与 `sortImages`——这两条完全可控、确定性强，重点覆盖。
 */
@RunWith(RobolectricTestRunner::class)
class MediaManagerQueryTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun insertImage(name: String, size: Long = 2048L, relativePath: String = "DCIM/Camera/"): Unit {
        context.contentResolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.DATE_ADDED, 1000L)
                put(MediaStore.Images.Media.DATE_MODIFIED, 1100L)
                put(MediaStore.Images.Media.DATE_TAKEN, 1050L)
                put(MediaStore.Images.Media.SIZE, size)
                put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            }
        )
    }

    private fun insertVideo(name: String, size: Long = 4096L): Unit {
        context.contentResolver.insert(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.DATE_ADDED, 5L)
                put(MediaStore.Video.Media.DATE_MODIFIED, 6L)
                put(MediaStore.Video.Media.SIZE, size)
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/")
            }
        )
    }

    // ==================== MediaStore 查询（稳定断言） ====================

    @Test
    fun `没有记录时返回空列表`() {
        assertThat(MediaManager.loadImagesFromDevice(context)).isEmpty()
    }

    @Test
    fun `插入的图片能被查询到且字段基本正确`() {
        insertImage("a.jpg", size = 2048L)
        val result = MediaManager.loadImagesFromDevice(context)
        assertThat(result).hasSize(1)
        val img = result.single()
        assertThat(img.name).isEqualTo("a.jpg")
        assertThat(img.isVideo).isFalse()
        assertThat(img.size).isEqualTo(2048L)
        assertThat(img.uri.toString()).contains("content://media")
    }

    @Test
    fun `多条图片全部加载`() {
        insertImage("a.jpg")
        insertImage("b.jpg")
        insertImage("c.jpg")
        assertThat(MediaManager.loadImagesFromDevice(context).map { it.name })
            .containsExactly("a.jpg", "b.jpg", "c.jpg")
    }

    // ==================== 私密文件夹扫描（完全可控） ====================

    @Test
    fun `私密文件夹按媒体后缀扫描出图片与视频`() {
        val folder = File(context.cacheDir, "private_album").apply { mkdirs() }
        File(folder, "photo1.jpg").writeText("x")
        File(folder, "photo2.png").writeText("x")
        File(folder, "clip.mp4").writeText("x")
        File(folder, "notes.txt").writeText("x") // 非媒体后缀，应被忽略

        val result = MediaManager.loadImagesFromPrivateFolder(context, folder.absolutePath, "priv")
        assertThat(result.map { it.name }).containsExactly("photo1.jpg", "photo2.png", "clip.mp4")
        assertThat(result.single { it.name == "clip.mp4" }.isVideo).isTrue()
        assertThat(result.single { it.name == "photo1.jpg" }.isVideo).isFalse()
        assertThat(result.all { it.albumId == "priv" }).isTrue()
    }

    @Test
    fun `私密文件夹用文件大小作为 size`() {
        val folder = File(context.cacheDir, "private_size").apply { mkdirs() }
        val file = File(folder, "a.jpg").apply { writeText("12345") }
        val img = MediaManager.loadImagesFromPrivateFolder(context, folder.absolutePath, "p").single()
        assertThat(img.size).isEqualTo(file.length())
    }

    @Test
    fun `私密文件夹读取元数据缓存提供的时间戳`() {
        val folder = File(context.cacheDir, "private_ts").apply { mkdirs() }
        File(folder, "a.jpg").writeText("x")
        // 写入与 SecureModeManager 约定一致的缓存：键=文件名，值含 ct/mt/crt
        File(folder, ".metadata_cache").writeText(
            """{"a.jpg":{"ct":111,"mt":222,"crt":333}}"""
        )
        val img = MediaManager.loadImagesFromPrivateFolder(context, folder.absolutePath, "p").single()
        assertThat(img.captureTime).isEqualTo(111L)
        assertThat(img.modifyTime).isEqualTo(222L)
        assertThat(img.createTime).isEqualTo(333L)
    }

    @Test
    fun `私密文件夹不存在时返回空列表`() {
        assertThat(
            MediaManager.loadImagesFromPrivateFolder(context, "/no/such/dir", "p")
        ).isEmpty()
    }

    // ==================== 排序（纯逻辑） ====================

    private fun item(name: String, capture: Long, size: Long) = ImageItem(
        id = name, uri = android.net.Uri.parse("content://x/$name"), albumId = "a",
        name = name, captureTime = capture, size = size
    )

    @Test
    fun `按拍摄时间升序与降序`() {
        val list = listOf(item("c", 3, 30), item("a", 1, 10), item("b", 2, 20))
        val asc = MediaManager.sortImages(list, SortConfig(SortType.CAPTURE_TIME, SortDirection.ASCENDING))
        assertThat(asc.map { it.name }).containsExactly("a", "b", "c").inOrder()
        val desc = MediaManager.sortImages(list, SortConfig(SortType.CAPTURE_TIME, SortDirection.DESCENDING))
        assertThat(desc.map { it.name }).containsExactly("c", "b", "a").inOrder()
    }

    @Test
    fun `拍摄时间并列时按文件名稳定排序且升降序都不反转`() {
        // 同秒/同毫秒并列：无论输入顺序如何，结果都按文件名字自然序（稳定次级键），
        // 且降序时也不反转——保证云端与本地两侧规则一致、下载前后顺序相同（ADR 0031）。
        val shuffled = listOf(item("b", 100, 1), item("a", 100, 1), item("c", 100, 1))
        val asc = MediaManager.sortImages(shuffled, SortConfig(SortType.CAPTURE_TIME, SortDirection.ASCENDING))
        assertThat(asc.map { it.name }).containsExactly("a", "b", "c").inOrder()
        val desc = MediaManager.sortImages(shuffled.reversed(), SortConfig(SortType.CAPTURE_TIME, SortDirection.DESCENDING))
        assertThat(desc.map { it.name }).containsExactly("a", "b", "c").inOrder()
    }

    @Test
    fun `按大小排序`() {
        val list = listOf(item("big", 1, 300), item("small", 1, 10), item("mid", 1, 100))
        val asc = MediaManager.sortImages(list, SortConfig(SortType.SIZE, SortDirection.ASCENDING))
        assertThat(asc.map { it.name }).containsExactly("small", "mid", "big").inOrder()
    }

    @Test
    fun `按名称自然排序`() {
        val list = listOf(item("img10", 1, 1), item("img2", 1, 1), item("img1", 1, 1))
        val asc = MediaManager.sortImages(list, SortConfig(SortType.NAME, SortDirection.ASCENDING))
        assertThat(asc.map { it.name }).containsExactly("img1", "img2", "img10").inOrder()
    }
}
