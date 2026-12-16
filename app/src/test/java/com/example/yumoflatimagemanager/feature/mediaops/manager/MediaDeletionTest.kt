package com.example.yumoflatimagemanager.feature.mediaops.manager

import android.net.Uri
import com.example.yumoflatimagemanager.data.ImageItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 删除的**顺序不变量**：归档必须早于删文件，删完才刷新。
 *
 * 归档依赖图片地址仍可解析（算内容哈希要读像素），一旦落到删文件之后，读取失败 → 标签关联丢失，
 * 复活窗口也就无从兜住。本测试用记录调用序的假 lambda 锁死这条顺序。
 */
@RunWith(RobolectricTestRunner::class)
class MediaDeletionTest {

    private fun image(id: String) = ImageItem(
        id = id,
        uri = Uri.parse("content://media/external/images/media/$id"),
        albumId = "A",
    )

    /** 记录调用顺序，便于断言「谁先谁后」。 */
    private class Recorder {
        val calls = mutableListOf<String>()
        var lastDeleted: DeletionResult? = null

        fun deletion(onDeleted: (DeletionResult) -> Unit = { calls.add("onDeleted") }) = MediaDeletion(
            archive = { calls.add("archive") },
            fileDeleter = {
                calls.add("delete")
                DeletionResult(success = true, message = "ok")
            },
            onDeleted = { result ->
                lastDeleted = result
                onDeleted(result)
            }
        )
    }

    @Test
    fun `删除图片按 归档 删文件 刷新 顺序执行`() = runTest {
        val rec = Recorder()
        rec.deletion().deleteImages(listOf(image("1")))
        assertEquals(listOf("archive", "delete", "onDeleted"), rec.calls)
    }

    @Test
    fun `归档严格早于删文件`() = runTest {
        val rec = Recorder()
        rec.deletion().deleteImages(listOf(image("1")))
        assertTrue(
            "archive 必须在 delete 之前，实际=${rec.calls}",
            rec.calls.indexOf("archive") < rec.calls.indexOf("delete")
        )
    }

    @Test
    fun `deleteFilesOnly 只归档与删文件 不触发刷新`() = runTest {
        val rec = Recorder()
        val result = rec.deletion().deleteFilesOnly(listOf(image("1")))
        assertTrue(result.success)
        assertEquals(listOf("archive", "delete"), rec.calls)
    }

    @Test
    fun `deleteFilesArchived 不再归档 只删文件`() = runTest {
        val rec = Recorder()
        rec.deletion().deleteFilesArchived(listOf(image("1")))
        assertEquals(listOf("delete"), rec.calls)
    }

    @Test
    fun `刷新回调携带删除结果`() = runTest {
        val rec = Recorder()
        rec.deletion { rec.lastDeleted = it }.deleteImages(listOf(image("1")))
        assertEquals(true, rec.lastDeleted?.success)
    }
}
