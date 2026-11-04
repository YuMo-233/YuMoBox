package com.example.yumoflatimagemanager.utils

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.fakes.RoboCursor

/**
 * MediaStoreCompat 测试（ADR 0029）。
 *
 * 验证 content:// → 文件路径解析：Android Q+ 走 RELATIVE_PATH + DISPLAY_NAME 拼路径，
 * 低版本走 DATA 列；查询失败返回 null 不抛。
 *
 * 为什么用假 authority 而不是真实 MediaStore URI：Robolectric 4.17 给真实 MediaStore
 * 注册了内存 SQLite provider，`ShadowContentResolver.setCursor` 对它会失效（查询走真实 provider）。
 * MediaStoreCompat 只是把 uri 透传给 contentResolver，不校验 authority，所以用自定义 authority
 * 就能让 setCursor 生效、精确控制查询返回。
 */
@RunWith(RobolectricTestRunner::class)
class MediaStoreCompatTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun fakeUri(id: Long) = Uri.parse("content://test.media/images/$id")

    private fun installCursor(uri: Uri, columnNames: List<String>, rows: Array<Array<Any?>>) {
        val cursor = RoboCursor().apply {
            setColumnNames(columnNames)
            setResults(rows)
        }
        shadowOf(context.contentResolver).setCursor(uri, cursor)
    }

    @Test
    fun `Q 及以上用 relativePath 与文件名拼出绝对路径`() {
        val uri = fakeUri(1)
        installCursor(
            uri,
            listOf(
                MediaStore.Images.Media.RELATIVE_PATH,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.DATA
            ),
            arrayOf(arrayOf<Any?>("DCIM/Camera", "a.jpg", "/legacy/a.jpg"))
        )

        val path = MediaStoreCompat.getFilePath(context, uri)
        assertThat(path).isNotNull()
        assertThat(path).endsWith("DCIM/Camera/a.jpg")
        assertThat(path).startsWith(
            StoragePathCompat.getExternalStorageDirectory(context).absolutePath
        )
    }

    @Test
    fun `查询无结果时返回 null`() {
        val uri = fakeUri(2)
        installCursor(uri, listOf(MediaStore.Images.Media.DATA), emptyArray())
        assertThat(MediaStoreCompat.getFilePath(context, uri)).isNull()
    }

    @Test
    fun `getMediaStorePath 优先返回 DATA 列`() {
        val uri = fakeUri(3)
        installCursor(
            uri,
            listOf(MediaStore.Images.Media.DATA),
            arrayOf(arrayOf<Any?>("/storage/emulated/0/Pictures/real.jpg"))
        )
        assertThat(MediaStoreCompat.getMediaStorePath(context, uri))
            .isEqualTo("/storage/emulated/0/Pictures/real.jpg")
    }
}
