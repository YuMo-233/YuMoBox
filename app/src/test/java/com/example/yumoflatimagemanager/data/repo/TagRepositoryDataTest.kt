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
}
