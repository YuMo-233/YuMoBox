package com.example.yumoflatimagemanager.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.DeleteJournal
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
 * 标签仓库的**整对象读写**（ADR 0039）：业务层不越过仓库直连 TagFileManager，
 * 这里锁定新入口的行为——写整份对象、读回字段一致、读全部数量正确。
 */
@RunWith(RobolectricTestRunner::class)
class TagRepositoryDataTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    private lateinit var repo: FileTagRepositoryImpl

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        TagFileManager.createTagsDirectory()
        repo = FileTagRepositoryImpl(AppDatabase.get(ctx).tagDao(), ctx)
    }

    private fun tag(id: Long, name: String, parentId: Long? = null) =
        TagData(id = id, name = name, parentId = parentId)

    @Test
    fun `写整份对象后可读回字段一致`() = kotlinx.coroutines.runBlocking<Unit> {
        repo.writeTagData(tag(1, "旅行"))
        TagFileManager.clearTagCache(1)
        val loaded = repo.getTagData(1)
        assertThat(loaded).isNotNull()
        assertThat(loaded!!.name).isEqualTo("旅行")
        assertThat(loaded.id).isEqualTo(1)
    }

    @Test
    fun `读全部标签数量正确`() = kotlinx.coroutines.runBlocking<Unit> {
        repo.writeTagData(tag(1, "a"))
        repo.writeTagData(tag(2, "b"))
        TagFileManager.clearCache()
        val all = repo.getAllTagData()
        assertThat(all.map { it.id }.toSet()).containsAtLeast(1L, 2L)
    }

    @Test
    fun `同步快照与挂起读取一致`() = kotlinx.coroutines.runBlocking<Unit> {
        repo.writeTagData(tag(7, "snap"))
        TagFileManager.clearCache()
        val snapshot = repo.allTagDataSnapshot()
        val suspend = repo.getAllTagData()
        assertThat(snapshot.map { it.id }.toSet()).isEqualTo(suspend.map { it.id }.toSet())
    }

    @Test
    fun `读不存在的标签返回 null`() = kotlinx.coroutines.runBlocking<Unit> {
        assertThat(repo.getTagData(9999)).isNull()
    }

    // ==================== 撤回删除复用原 id（ADR 0044） ====================

    @Test
    fun `撤回时传 preferredId 会复用原 id`() = runBlocking<Unit> {
        // 真实撤回流程：标签已写好 → 被删（文件不在了）→ 撤回时按原 id 重建
        repo.writeTagData(tag(5, "旅行"))
        TagFileManager.clearCache()
        repo.deleteTag(5)

        val newId = repo.createTag("旅行", parentId = null, preferredId = 5L)

        assertThat(newId).isEqualTo(5L)
        assertThat(TagFileManager.getTagFile(5).exists()).isTrue()
    }

    @Test
    fun `preferredId 已被占用时退回自动发号 绝不覆盖`() = runBlocking<Unit> {
        repo.writeTagData(tag(5, "已存在"))
        TagFileManager.clearCache()

        val newId = repo.createTag("新的", parentId = null, preferredId = 5L)

        assertThat(newId).isNotEqualTo(5L)
        assertThat(repo.getTagData(5)!!.name).isEqualTo("已存在")
        assertThat(repo.getTagData(newId)!!.name).isEqualTo("新的")
    }

    @Test
    fun `复用原 id 时清掉该 id 的删除墓碑`() = runBlocking<Unit> {
        DeleteJournal.clearAll()
        repo.writeTagData(tag(5, "旅行"))
        TagFileManager.clearCache()
        repo.deleteTag(5) // 写墓碑 tags/tag_5.json
        assertThat(DeleteJournal.localTombs()).containsKey("tags/tag_5.json")

        repo.createTag("旅行", parentId = null, preferredId = 5L)

        // 文件"复活"，删除证据必须失效，否则下轮同步会凭残留证据删云端 tag_5
        assertThat(DeleteJournal.localTombs()).doesNotContainKey("tags/tag_5.json")
    }

    @Test
    fun `自动发号创建不触碰任何墓碑`() = runBlocking<Unit> {
        DeleteJournal.clearAll()
        repo.writeTagData(tag(5, "旧"))
        TagFileManager.clearCache()
        repo.deleteTag(5) // 墓碑 tags/tag_5.json 属于一次真实删除，必须保留

        repo.createTag("新标签", parentId = null, preferredId = null)

        assertThat(DeleteJournal.localTombs()).containsKey("tags/tag_5.json")
    }

    @Test
    fun `连续创建两个标签不会撞号`() = runBlocking<Unit> {
        TagFileManager.clearCache()

        val id1 = repo.createTag("甲")
        val id2 = repo.createTag("乙")

        assertThat(id1).isNotEqualTo(id2)
        assertThat(TagFileManager.getTagFile(id1).exists()).isTrue()
        assertThat(TagFileManager.getTagFile(id2).exists()).isTrue()
    }
}
