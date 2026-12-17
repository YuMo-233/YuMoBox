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
 * Item 356-C 验收探针：标签统计走进程内快照。
 *
 * 说明：快照在 master 上已经实现（TagFileManager 的 tagsSnapshot + writeTag 失效），
 * 这里补一条**守护测试**锁定它——连续两次 getTagStatistics 只扫盘一次，
 * writeTag 后计数更新、且触发一次新的扫描。老代码（每次全量读盘）在这里会红。
 */
@RunWith(RobolectricTestRunner::class)
class TagStatisticsSnapshotPerfTest {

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
    fun `连续两次统计只扫盘一次且写后更新`() = runBlocking<Unit> {
        val seed = TagData(id = 1, name = "统计").apply {
            addImageHash("h1")
            addImageHash("h2")
        }
        repo.writeTagData(seed)
        TagFileManager.resetForTest() // 清零计数器 + 清空快照

        val s1 = repo.getTagStatistics(1)
        val scansAfterFirst = TagFileManager.diskScanCount
        val s2 = repo.getTagStatistics(1)
        println("PERF-C stats diskScan=${TagFileManager.diskScanCount}")

        assertThat(s1.directImageCount).isEqualTo(2)
        // 两次统计同一份快照，只扫盘一次（老实现每次都会全量读盘）
        assertThat(scansAfterFirst).isEqualTo(1)
        assertThat(TagFileManager.diskScanCount).isEqualTo(1)
        assertThat(s2.directImageCount).isEqualTo(2)

        // 写后快照失效：下一次统计触发新扫描，且计数反映新内容
        val edited = TagFileManager.readTag(1)!!.apply {
            addImageHash("h3")
        }
        TagFileManager.writeTag(edited)
        val s3 = repo.getTagStatistics(1)

        assertThat(s3.directImageCount).isEqualTo(3)
        assertThat(TagFileManager.diskScanCount).isEqualTo(2)
    }

    @Test
    fun `删除后统计归零`() = runBlocking<Unit> {
        repo.writeTagData(TagData(id = 9, name = "待删").apply { addImageHash("x1") })
        TagFileManager.resetForTest()

        assertThat(repo.getTagStatistics(9).directImageCount).isEqualTo(1)
        assertThat(TagFileManager.diskScanCount).isEqualTo(1)
        // 第二次仍走快照
        repo.getTagStatistics(9)
        assertThat(TagFileManager.diskScanCount).isEqualTo(1)

        repo.deleteTag(9)
        val gone = repo.getTagStatistics(9)
        assertThat(gone.directImageCount).isEqualTo(0)
        assertThat(gone.totalImageCount).isEqualTo(0)
    }
}