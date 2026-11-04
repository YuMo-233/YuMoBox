package com.example.yumoflatimagemanager.data.local

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * TagDao 行为测试（ADR 0029）。
 *
 * 用内存库自建实例，绕开 `AppDatabase.get()` 的进程级单例 + 固定文件名，
 * 天然隔离、不写 yumo_box.db、无需 reset。
 *
 * 覆盖：增删改查、排序、父子关系、引用关系、跨表统计。
 */
@RunWith(RobolectricTestRunner::class)
class TagDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: TagDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = db.tagDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun tag(name: String, sort: Int = 0, parentId: Long? = null) =
        TagEntity(name = name, sortOrder = sort, parentId = parentId)

    // ==================== 基本增删改查 ====================

    @Test
    fun `插入返回自增主键且可按 id 读回`() = runTest {
        val id = dao.insertTag(tag("旅行"))
        assertThat(id).isGreaterThan(0L)
        assertThat(dao.getTagById(id)?.name).isEqualTo("旅行")
    }

    @Test
    fun `更新后读到新值`() = runTest {
        val id = dao.insertTag(tag("旧名"))
        dao.updateTag(dao.getTagById(id)!!.copy(name = "新名"))
        assertThat(dao.getTagById(id)?.name).isEqualTo("新名")
    }

    @Test
    fun `按 id 删除后读不到`() = runTest {
        val id = dao.insertTag(tag("待删"))
        dao.deleteTagById(id)
        assertThat(dao.getTagById(id)).isNull()
    }

    @Test
    fun `按名称查找命中唯一标签`() = runTest {
        dao.insertTag(tag("唯一"))
        assertThat(dao.getByName("唯一")?.name).isEqualTo("唯一")
        assertThat(dao.getByName("不存在")).isNull()
    }

    // ==================== 排序与层级 ====================

    @Test
    fun `getAllTagsList 按 sortOrder 再按 name 排序`() = runTest {
        dao.insertTag(tag("b", sort = 2))
        dao.insertTag(tag("a", sort = 1))
        dao.insertTag(tag("c", sort = 1))
        val names = dao.getAllTagsList().map { it.name }
        assertThat(names).containsExactly("a", "c", "b").inOrder()
    }

    @Test
    fun `getRootTags 只返回无父标签且按序`() = runTest {
        val root = dao.insertTag(tag("根", sort = 1))
        dao.insertTag(tag("子", parentId = root))
        val roots = dao.getRootTags()
        assertThat(roots.map { it.name }).containsExactly("根")
    }

    @Test
    fun `getTagsByParentId 只返回指定父的子标签`() = runTest {
        val p = dao.insertTag(tag("父"))
        dao.insertTag(tag("子1", parentId = p))
        dao.insertTag(tag("子2", parentId = p))
        dao.insertTag(tag("别的根"))
        assertThat(dao.getTagsByParentId(p).map { it.name }).containsExactly("子1", "子2")
    }

    @Test
    fun `getChildrenIds 按 sortOrder 返回直接子 id`() = runTest {
        val p = dao.insertTag(tag("父"))
        val c2 = dao.insertTag(tag("子2", sort = 2, parentId = p))
        val c1 = dao.insertTag(tag("子1", sort = 1, parentId = p))
        assertThat(dao.getChildrenIds(p)).containsExactly(c1, c2).inOrder()
    }

    // ==================== 图片标签关联 ====================

    @Test
    fun `媒体路径与标签关联可增可查可删`() = runTest {
        val t = dao.insertTag(tag("风景"))
        dao.addMediaTagCrossRef(MediaTagCrossRef(mediaPath = "/a.jpg", tagId = t))
        dao.addMediaTagCrossRef(MediaTagCrossRef(mediaPath = "/b.jpg", tagId = t))

        assertThat(dao.isMediaTagged("/a.jpg", t)).isTrue()
        assertThat(dao.getMediaPathsByTagId(t).map { it.mediaPath }).containsExactly("/a.jpg", "/b.jpg")

        dao.removeMediaTag("/a.jpg", t)
        assertThat(dao.isMediaTagged("/a.jpg", t)).isFalse()
    }

    @Test
    fun `重复插入同一媒体标签关联不产生重复行`() = runTest {
        val t = dao.insertTag(tag("X"))
        dao.addMediaTagCrossRef(MediaTagCrossRef("/a.jpg", t))
        dao.addMediaTagCrossRef(MediaTagCrossRef("/a.jpg", t)) // IGNORE
        assertThat(dao.getMediaPathsByTagId(t)).hasSize(1)
    }

    @Test
    fun `移动后媒体路径批量改写`() = runTest {
        val t = dao.insertTag(tag("X"))
        dao.addMediaTagCrossRef(MediaTagCrossRef("/old/a.jpg", t))
        dao.updateMediaPath("/old/a.jpg", "/new/a.jpg")
        assertThat(dao.isMediaTagged("/new/a.jpg", t)).isTrue()
        assertThat(dao.isMediaTagged("/old/a.jpg", t)).isFalse()
    }

    @Test
    fun `统计图片数只数不同媒体路径`() = runTest {
        val t = dao.insertTag(tag("X"))
        dao.addMediaTagCrossRef(MediaTagCrossRef("/a.jpg", t))
        dao.addMediaTagCrossRef(MediaTagCrossRef("/b.jpg", t))
        assertThat(dao.getDirectImageCount(t)).isEqualTo(2)
        assertThat(dao.countMediaWithTag(listOf("/a.jpg", "/b.jpg", "/c.jpg"), t)).isEqualTo(2)
    }

    // ==================== 引用关系 ====================

    @Test
    fun `引用关系可增可查并按 sortOrder`() = runTest {
        val parent = dao.insertTag(tag("父"))
        val child1 = dao.insertTag(tag("引来1"))
        val child2 = dao.insertTag(tag("引来2"))
        dao.insertTagReference(TagReferenceEntity(parent, child2, sortOrder = 2))
        dao.insertTagReference(TagReferenceEntity(parent, child1, sortOrder = 1))

        assertThat(dao.getTagReferencesByParentId(parent).map { it.childTagId })
            .containsExactly(child1, child2).inOrder()
        assertThat(dao.getTagReferencesByChildId(child1).map { it.parentTagId })
            .containsExactly(parent)
        assertThat(dao.getTagReferencedCount(child1)).isEqualTo(1)
    }

    @Test
    fun `删除引用关系后不再被引用`() = runTest {
        val parent = dao.insertTag(tag("父"))
        val child = dao.insertTag(tag("子"))
        dao.insertTagReference(TagReferenceEntity(parent, child))
        dao.deleteTagReferenceByIds(parent, child)
        assertThat(dao.getTagReferencedCount(child)).isEqualTo(0)
    }

    @Test
    fun `稳定的引用不构成循环`() = runTest {
        val a = dao.insertTag(tag("A"))
        val b = dao.insertTag(tag("B"))
        dao.insertTagReference(TagReferenceEntity(a, b))
        // B 没有引用 A → 不构成环
        assertThat(dao.checkCircularReference(parentTagId = b, childTagId = a)).isEqualTo(0)
    }

    @Test
    fun `已有的反向引用被识别为循环`() = runTest {
        val a = dao.insertTag(tag("A"))
        val b = dao.insertTag(tag("B"))
        dao.insertTagReference(TagReferenceEntity(a, b))
        // 再插入 B→A 前检查：从 child=A 沿 parent 链能否到达 parent=B
        assertThat(dao.checkCircularReference(parentTagId = b, childTagId = a)).isEqualTo(0)
        dao.insertTagReference(TagReferenceEntity(b, a))
        // 现在 A→B 与 B→A 互引，从 child=B 回溯可达 parent=A
        assertThat(dao.checkCircularReference(parentTagId = a, childTagId = b)).isGreaterThan(0)
    }

    // ==================== Flow 发射 ====================

    @Test
    fun `getAllTags 的 Flow 在插入后重新发射`() = runTest {
        dao.getAllTags().test {
            assertThat(awaitItem()).isEmpty()
            dao.insertTag(tag("新标签"))
            assertThat(awaitItem().map { it.name }).containsExactly("新标签")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `observeRootTags 返回根标签及其子`() = runTest {
        val root = dao.insertTag(tag("根"))
        dao.insertTag(tag("子", parentId = root))
        dao.observeRootTags().test {
            val first = awaitItem()
            assertThat(first).hasSize(1)
            assertThat(first[0].tag.name).isEqualTo("根")
            assertThat(first[0].children.map { it.name }).containsExactly("子")
            cancelAndIgnoreRemainingEvents()
        }
    }

    // ==================== 快照查询 ====================

    @Test
    fun `getTagWithChildren 返回标签及其子与引用`() = runTest {
        val parent = dao.insertTag(tag("父"))
        dao.insertTag(tag("子", parentId = parent))
        val ref = dao.insertTag(tag("被引"))
        dao.insertTagReference(TagReferenceEntity(parent, ref))

        val snapshot = dao.getTagWithChildren(parent)!!
        assertThat(snapshot.tag.name).isEqualTo("父")
        assertThat(snapshot.children.map { it.name }).containsExactly("子")
        assertThat(snapshot.referencedTags.map { it.childTagId }).containsExactly(ref)
    }

    @Test
    fun `getAllDescendantTagIds 同时收集子标签与引用标签`() = runTest {
        val root = dao.insertTag(tag("根"))
        val child = dao.insertTag(tag("子", parentId = root))
        val ref = dao.insertTag(tag("引用"))
        dao.insertTagReference(TagReferenceEntity(root, ref))

        val descendants = dao.getAllDescendantTagIds(root)
        assertThat(descendants).containsExactly(root, child, ref)
    }

    @Test
    fun `updateTagExpandedState 与 imageCount 生效`() = runTest {
        val id = dao.insertTag(tag("X"))
        dao.updateTagExpandedState(id, false)
        dao.updateTagImageCount(id, 42)
        val loaded = dao.getTagById(id)!!
        assertThat(loaded.isExpanded).isFalse()
        assertThat(loaded.imageCount).isEqualTo(42)
    }

    @Test
    fun `两套排序字段互不干扰`() = runTest {
        val id = dao.insertTag(tag("X"))
        dao.updateReferencedGroupSortOrder(id, 1000)
        dao.updateNormalGroupSortOrder(id, 2000)
        val loaded = dao.getTagById(id)!!
        assertThat(loaded.referencedGroupSortOrder).isEqualTo(1000)
        assertThat(loaded.normalGroupSortOrder).isEqualTo(2000)
    }

    @Test
    fun `updateParent 可移动到新父并置空`() = runTest {
        val p1 = dao.insertTag(tag("P1"))
        val p2 = dao.insertTag(tag("P2"))
        val c = dao.insertTag(tag("C", parentId = p1))
        dao.updateParent(c, p2)
        assertThat(dao.getTagById(c)?.parentId).isEqualTo(p2)
        dao.updateParent(c, null)
        assertThat(dao.getTagById(c)?.parentId).isNull()
    }
}
