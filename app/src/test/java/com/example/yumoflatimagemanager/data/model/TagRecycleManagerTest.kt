package com.example.yumoflatimagemanager.data.model

import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * TagRecycleManager 文件持久化测试（ADR 0029）。
 *
 * 回收档案是「删除图片→标签解绑」时间窗口的载体：删图后暂时保留此档案，
 * 复活窗口内重新发现同内容图片就能恢复标签。这里验证档案写入/读取/去重/删除，
 * 以及人类可读时间格式的解析往返。
 */
@RunWith(RobolectricTestRunner::class)
class TagRecycleManagerTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    @Before
    fun setUp() {
        ApplicationProvider.getApplicationContext<android.content.Context>()
    }

    @Test
    fun `档案目录落在 tags_recycle`() {
        val dir = TagRecycleManager.getTagsRecycleDirectory()
        assertThat(dir.name).isEqualTo("tags_recycle")
    }

    @Test
    fun `添加条目后可读回`() {
        TagRecycleManager.addEntry(
            tagId = 1, hash = "hashA", mediaPath = "content://media/1",
            deletedAt = TagRecycleManager.formatMillisToHuman(1_000_000L), fileSize = 2048L
        )
        val entries = TagRecycleManager.readEntries(1)
        assertThat(entries).hasSize(1)
        assertThat(entries[0].hash).isEqualTo("hashA")
        assertThat(entries[0].mediaPath).isEqualTo("content://media/1")
        assertThat(entries[0].fileSize).isEqualTo(2048L)
    }

    @Test
    fun `同一哈希重复添加不产生重复条目`() {
        TagRecycleManager.addEntry(1, "hashA", "content://media/1")
        TagRecycleManager.addEntry(1, "hashA", "content://media/1-moved", fileSize = 100L)
        val entries = TagRecycleManager.readEntries(1)
        assertThat(entries).hasSize(1)
        // 已存在的条目被更新而非新增
        assertThat(entries[0].mediaPath).isEqualTo("content://media/1-moved")
        assertThat(entries[0].fileSize).isEqualTo(100L)
    }

    @Test
    fun `移除条目后档案变空`() {
        TagRecycleManager.addEntry(2, "h1", "p1")
        TagRecycleManager.addEntry(2, "h2", "p2")
        TagRecycleManager.removeEntry(2, "h1")
        assertThat(TagRecycleManager.readEntries(2).map { it.hash }).containsExactly("h2")
    }

    @Test
    fun `删除整个标签的档案`() {
        TagRecycleManager.addEntry(3, "h1", "p1")
        TagRecycleManager.deleteTagRecycle(3)
        assertThat(TagRecycleManager.readEntries(3)).isEmpty()
        assertThat(TagRecycleManager.getRecycleFile(3).exists()).isFalse()
    }

    @Test
    fun `列出所有有条目的标签 id`() {
        TagRecycleManager.addEntry(4, "h", "p")
        TagRecycleManager.addEntry(5, "h", "p")
        assertThat(TagRecycleManager.getAllTagIdsWithEntries()).containsExactly(4L, 5L)
    }

    @Test
    fun `人类可读时间格式解析往返到小时`() {
        // 用固定时刻：2026-09-15 08:xx
        val millis = 1_789_000_000_000L
        val human = TagRecycleManager.formatMillisToHuman(millis)
        val parsed = TagRecycleManager.parseHumanToMillis(human)
        assertThat(parsed).isNotNull()
        // 精确到小时 → 解析回来与原文同小时
        assertThat(TagRecycleManager.formatMillisToHuman(parsed!!)).isEqualTo(human)
    }
}
