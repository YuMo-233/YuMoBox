package com.example.yumoflatimagemanager.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.local.AppDatabase
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.model.TagFileManager
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 标签引用删除的撤回（Item 461 / I6）。
 *
 * 锁定「加引用 → 带快照删除 → 撤回 → 引用恢复且 sortOrder 不变」这条链路：
 * 引用关系是双向落盘的（父侧 referencedTags + 子侧 parentReferences），撤回时两侧
 * 都必须按删除前的 sortOrder 写回，否则重新 addTagReference 会把引用排到队尾。
 */
@RunWith(RobolectricTestRunner::class)
class TagReferenceUndoTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    private lateinit var repo: FileTagRepositoryImpl

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        TagFileManager.createTagsDirectory()
        repo = FileTagRepositoryImpl(AppDatabase.get(ctx).tagDao(), ctx)
    }

    private fun tag(id: Long, name: String) = TagData(id = id, name = name)

    private suspend fun referencedIds(parentId: Long): List<Long> =
        repo.getTagReferences(parentId).map { it.tag.id }

    @Test
    fun `加引用后带快照删除 撤回能恢复两侧关系`() = runBlocking<Unit> {
        repo.writeTagData(tag(1, "父标签"))
        repo.writeTagData(tag(2, "子标签"))
        TagFileManager.clearCache()

        // 建立引用，并给父侧排到 sortOrder = 3
        assertThat(repo.addTagReference(1, 2)).isTrue()
        repo.updateTagReferenceSort(1, 2, 3)
        TagFileManager.clearCache()
        assertThat(referencedIds(1)).containsExactly(2L)

        // 删除前快照
        val snapshot = repo.snapshotTagReference(1, 2)
        assertThat(snapshot).isNotNull()
        val snap = snapshot!!
        assertThat(snap.parentTagId).isEqualTo(1L)
        assertThat(snap.childTagId).isEqualTo(2L)
        assertThat(snap.parentTagName).isEqualTo("父标签")
        assertThat(snap.childTagName).isEqualTo("子标签")
        assertThat(snap.parentSortOrder).isEqualTo(3)

        // 删除引用
        repo.removeTagReference(1, 2)
        TagFileManager.clearCache()
        assertThat(referencedIds(1)).isEmpty()
        assertThat(repo.getTagReferencesByChildId(2)).isEmpty()

        // 撤回：按快照恢复
        repo.restoreTagReference(snap)
        TagFileManager.clearCache()

        assertThat(referencedIds(1)).containsExactly(2L)
        assertThat(repo.getTagReferencesByChildId(2).map { it.parentTagId }).containsExactly(1L)
        assertThat(repo.getTagReferences(1).first().referenceSortOrder).isEqualTo(3)
    }

    @Test
    fun `引用不存在时快照返回 null`() = runBlocking<Unit> {
        repo.writeTagData(tag(1, "父标签"))
        repo.writeTagData(tag(2, "子标签"))
        TagFileManager.clearCache()

        assertThat(repo.snapshotTagReference(1, 2)).isNull()
    }

    @Test
    fun `恢复引用是幂等的 重复撤回不产生重复条目`() = runBlocking<Unit> {
        repo.writeTagData(tag(1, "父标签"))
        repo.writeTagData(tag(2, "子标签"))
        repo.addTagReference(1, 2)
        val snapshot = repo.snapshotTagReference(1, 2)!!
        repo.removeTagReference(1, 2)
        TagFileManager.clearCache()

        repo.restoreTagReference(snapshot)
        repo.restoreTagReference(snapshot)
        TagFileManager.clearCache()

        assertThat(referencedIds(1)).containsExactly(2L)
        assertThat(repo.getTagReferencesByChildId(2)).hasSize(1)
    }

    @Test
    fun `快照保留两侧排序 撤回后不丢顺序`() = runBlocking<Unit> {
        repo.writeTagData(tag(1, "父标签"))
        repo.writeTagData(tag(2, "子标签"))
        repo.addTagReference(1, 2)
        repo.updateTagReferenceSort(1, 2, 7)
        TagFileManager.clearCache()

        // 删除前先记下两侧真实的排序值（父侧由排序编辑改过，子侧沿用建引用时的值）
        val childSortBefore = repo.getTagReferencesByChildId(2).first().sortOrder
        val snapshot = repo.snapshotTagReference(1, 2)!!

        repo.removeTagReference(1, 2)
        repo.restoreTagReference(snapshot)
        TagFileManager.clearCache()

        assertThat(snapshot.parentSortOrder).isEqualTo(7)
        assertThat(snapshot.childSortOrder).isEqualTo(childSortBefore)
        assertThat(repo.getTagReferences(1).first().referenceSortOrder).isEqualTo(7)
        assertThat(repo.getTagReferencesByChildId(2).first().sortOrder).isEqualTo(childSortBefore)
    }
}