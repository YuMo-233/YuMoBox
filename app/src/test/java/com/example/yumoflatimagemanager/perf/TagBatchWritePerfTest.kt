package com.example.yumoflatimagemanager.perf

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.local.AppDatabase
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.model.TagFileManager
import com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Item 356-B 验收探针：批量加标签从 O(N²) 降到 O(N)。
 *
 * 判据：N=100 张图只 writeTag 一次、readTag 一次（老实现 N 次 writeTag，
 * 字节量随标签体积线性增长）。旧代码云端实测：100 张 = 133,693,495 B / 633 ms。
 */
@RunWith(RobolectricTestRunner::class)
class TagBatchWritePerfTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    @get:Rule
    val singletons = SingletonResetRule()

    private lateinit var repo: FileTagRepositoryImpl

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        TagFileManager.createTagsDirectory()
        repo = FileTagRepositoryImpl(AppDatabase.get(ctx).tagDao(), ctx)
    }

    @Test
    fun `一百张图批量加标签只写盘一次`() = runBlocking<Unit> {
        repo.writeTagData(TagData(id = 1, name = "批量写真"))
        // 清零计数器与内存态，从「磁盘上已有该标签」的干净状态开始量
        TagFileManager.resetForTest()

        val before = TagFileManager.getTagFile(1).length()
        val paths = (1..100).map { "/storage/emulated/0/DCIM/batch_$it.jpg" }

        val t0 = System.nanoTime()
        val results = repo.addTagToMediaBatch(paths, 1L)
        val ms = (System.nanoTime() - t0) / 1_000_000
        val after = TagFileManager.getTagFile(1).length()

        println("PERF-B n=100 readTag=${TagFileManager.readTagCount} writeTag=${TagFileManager.writeTagCount} bytesBefore=$before bytesAfter=$after elapsedMs=$ms")

        assertThat(results).hasSize(100)
        assertThat(results.all { it }).isTrue()
        // 核心判据：N=100 只落一次盘（老实现 100 次全量重写整个标签 JSON）
        assertThat(TagFileManager.readTagCount).isEqualTo(1)
        assertThat(TagFileManager.writeTagCount).isEqualTo(1)
        assertThat(after).isGreaterThan(before)
    }

    @Test
    fun `空列表零读写`() = runBlocking<Unit> {
        repo.writeTagData(TagData(id = 2, name = "空批"))
        TagFileManager.resetForTest()

        val results = repo.addTagToMediaBatch(emptyList(), 2L)

        assertThat(results).isEmpty()
        assertThat(TagFileManager.writeTagCount).isEqualTo(0)
        assertThat(TagFileManager.readTagCount).isEqualTo(0)
    }
}