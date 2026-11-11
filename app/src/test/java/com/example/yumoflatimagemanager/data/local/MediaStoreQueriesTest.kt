package com.example.yumoflatimagemanager.data.local

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.utils.SyncRoot
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.fakes.RoboCursor

/**
 * MediaStore 查询接缝（ADR 0039）：selection 构造的 Build 分支与 cursor→id 解析。
 */
@RunWith(RobolectricTestRunner::class)
class MediaStoreQueriesTest {

    // ==================== selection 构造（纯字符串） ====================

    @Test
    fun `Q+ 按路径用 RELATIVE_PATH 与 DISPLAY_NAME`() {
        val (sel, args) = MediaStoreQueries.selectionFor(
            Build.VERSION_CODES.Q, "/storage/emulated/0/YuMoBox/A/p.jpg", "p.jpg"
        )
        assertThat(sel).contains(MediaStore.MediaColumns.RELATIVE_PATH)
        assertThat(sel).contains(MediaStore.MediaColumns.DISPLAY_NAME)
        assertThat(sel).doesNotContain(MediaStore.MediaColumns.DATA)
        assertThat(args.toList()).containsExactly("YuMoBox/A/", "p.jpg")
    }

    @Test
    fun `旧版本按路径用 DATA`() {
        val (sel, args) = MediaStoreQueries.selectionFor(
            Build.VERSION_CODES.P, "/storage/emulated/0/YuMoBox/A/p.jpg", "p.jpg"
        )
        assertThat(sel).isEqualTo("${MediaStore.MediaColumns.DATA} = ?")
        assertThat(args.toList()).containsExactly("/storage/emulated/0/YuMoBox/A/p.jpg")
    }

    @Test
    fun `relativePathOf 去前缀并补尾斜杠`() {
        assertThat(MediaStoreQueries.relativePathOf("/storage/emulated/0/YuMoBox/A/p.jpg"))
            .isEqualTo("YuMoBox/A/")
        // 根目录返回空串
        assertThat(MediaStoreQueries.relativePathOf("/storage/emulated/0/p.jpg")).isEqualTo("")
    }

    @Test
    fun `Q+ 临时目录用 RELATIVE_PATH LIKE 不含 _DATA`() {
        val (sel, args) = MediaStoreQueries.temporarySelection(Build.VERSION_CODES.Q, SyncRoot.ROOT_NAME)
        assertThat(sel).contains(MediaStore.MediaColumns.RELATIVE_PATH)
        assertThat(sel).doesNotContain(MediaStore.MediaColumns.DATA)
        assertThat(args.toList()).containsExactly("%${SyncRoot.ROOT_NAME}/temporary/%")
    }

    @Test
    fun `旧版本临时目录用 DATA LIKE`() {
        val (sel, _) = MediaStoreQueries.temporarySelection(Build.VERSION_CODES.P, SyncRoot.ROOT_NAME)
        assertThat(sel).contains(MediaStore.MediaColumns.DATA)
    }

    // ==================== cursor → id 解析（MatrixCursor） ====================

    @Test
    fun `queryIds 解析游标返回全部 id`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val uri = Uri.parse("content://test.media/images")
        val cursor = RoboCursor().apply {
            setColumnNames(listOf(MediaStore.MediaColumns._ID))
            setResults(arrayOf(arrayOf<Any?>(11L), arrayOf<Any?>(22L)))
        }
        shadowOf(ctx.contentResolver).setCursor(uri, cursor)

        val ids = MediaStoreQueries.queryIds(
            ctx, uri, "${MediaStore.MediaColumns.DATA} LIKE ?", arrayOf("%x%")
        )
        assertThat(ids.toList()).containsExactly(11L, 22L)
    }

    @Test
    fun `queryMediaIdByPath 命中首条`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val uri = Uri.parse("content://test.media/images")
        val cursor = RoboCursor().apply {
            setColumnNames(listOf(MediaStore.MediaColumns._ID))
            setResults(arrayOf(arrayOf<Any?>(42L)))
        }
        shadowOf(ctx.contentResolver).setCursor(uri, cursor)

        val id = MediaStoreQueries.queryMediaIdByPath(ctx, uri, "/storage/emulated/0/YuMoBox/A/p.jpg")
        assertThat(id).isEqualTo(42L)
    }
}
