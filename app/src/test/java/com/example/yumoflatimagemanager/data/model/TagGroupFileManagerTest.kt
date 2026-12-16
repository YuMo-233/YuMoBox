package com.example.yumoflatimagemanager.data.model

import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * TagGroupFileManager 文件持久化测试（ADR 0029）。
 *
 * 覆盖标签组文件的写读往返、标签加入/移出、缓存一致性。
 * 注意 init 会创建一个默认「未分组」组（id=1），断言时按名称而非绝对数量更稳。
 */
@RunWith(RobolectricTestRunner::class)
class TagGroupFileManagerTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    @get:Rule
    val singletons = SingletonResetRule()

    @Before
    fun setUp() {
        ApplicationProvider.getApplicationContext<android.content.Context>()
        TagGroupFileManager.createTagGroupsDirectory()
        // object 的 init 只在 JVM 首次加载时跑一次，跨临时目录不会重建默认组；
        // 每个用例显式初始化，保证「未分组」存在。
        TagGroupFileManager.initializeDefaultTagGroup()
    }

    @Test
    fun `写入后可读回标签组`() {
        val group = TagGroupData(id = 10, name = "旅行组", sortOrder = 1)
        assertThat(TagGroupFileManager.writeTagGroup(group)).isTrue()

        TagGroupFileManager.clearTagGroupCache(10)
        val loaded = TagGroupFileManager.readTagGroup(10)!!
        assertThat(loaded.name).isEqualTo("旅行组")
    }

    @Test
    fun `标签组文件落在 tags_groups 目录`() {
        TagGroupFileManager.writeTagGroup(TagGroupData(id = 11, name = "x"))
        assertThat(TagGroupFileManager.getTagGroupFile(11).exists()).isTrue()
    }

    @Test
    fun `不存在的标签组返回 null`() {
        assertThat(TagGroupFileManager.readTagGroup(999)).isNull()
    }

    @Test
    fun `按名称查找标签组`() {
        TagGroupFileManager.writeTagGroup(TagGroupData(id = 20, name = "唯一组"))
        assertThat(TagGroupFileManager.findTagGroupByName("唯一组")?.id).isEqualTo(20)
    }

    @Test
    fun `删除标签组后读不到`() {
        TagGroupFileManager.writeTagGroup(TagGroupData(id = 30, name = "待删"))
        assertThat(TagGroupFileManager.deleteTagGroup(30)).isTrue()
        assertThat(TagGroupFileManager.readTagGroup(30, forceRefresh = true)).isNull()
    }

    @Test
    fun `加入标签后可读出该标签所属组`() {
        TagGroupFileManager.writeTagGroup(TagGroupData(id = 40, name = "组"))
        assertThat(TagGroupFileManager.addTagToTagGroup(tagId = 501, groupId = 40)).isTrue()
        assertThat(TagGroupFileManager.getTagGroupsByTagId(501).map { it.id }).contains(40L)
    }

    @Test
    fun `移出标签后不再归属该组`() {
        TagGroupFileManager.writeTagGroup(TagGroupData(id = 41, name = "组"))
        TagGroupFileManager.addTagToTagGroup(tagId = 502, groupId = 41)
        assertThat(TagGroupFileManager.removeTagFromTagGroup(tagId = 502, groupId = 41)).isTrue()
        assertThat(TagGroupFileManager.getTagGroupsByTagId(502)).isEmpty()
    }

    @Test
    fun `getAllTagGroups 至少包含默认未分组`() {
        // init 会创建默认组（id=1，名称"未分组"）
        assertThat(TagGroupFileManager.getAllTagGroups().map { it.name }).contains("未分组")
    }

    @Test
    fun `deleteAllTagGroups 后清空`() {
        TagGroupFileManager.writeTagGroup(TagGroupData(id = 50, name = "A"))
        TagGroupFileManager.deleteAllTagGroups()
        assertThat(TagGroupFileManager.getAllTagGroups()).isEmpty()
    }
}
