package com.example.yumoflatimagemanager.ui.screens.components

import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectedTagBarLogicTest {

    private fun root(id: Long, name: String) = TagWithChildren(
        tag = TagEntity(id = id, name = name, normalGroupSortOrder = id.toInt()),
        children = emptyList(),
        referencedTags = emptyList()
    )

    private fun rootWithChildren(id: Long, name: String, children: List<TagEntity>) = TagWithChildren(
        tag = TagEntity(id = id, name = name, normalGroupSortOrder = id.toInt()),
        children = children,
        referencedTags = emptyList()
    )

    @Test
    fun `空选择返回空列表`() {
        val tags = listOf(root(1, "风景"), root(2, "旅行"))
        assertTrue(buildSelectedChips(tags, emptySet()).isEmpty())
    }

    @Test
    fun `根与子标签按 tags 顺序输出且名称正确`() {
        val tags = listOf(
            rootWithChildren(
                1, "风景",
                listOf(
                    TagEntity(id = 11, name = "山", parentId = 1),
                    TagEntity(id = 12, name = "海", parentId = 1)
                )
            ),
            root(2, "旅行"),
            root(3, "人像")
        )
        val chips = buildSelectedChips(tags, setOf(12L, 3L, 1L, 2L, 11L))
        assertEquals(
            listOf("风景" to 1L, "山" to 11L, "海" to 12L, "旅行" to 2L, "人像" to 3L),
            chips.map { it.name to it.id }
        )
    }

    @Test
    fun `长名原样返回由 UI 单行省略`() {
        val longName = "这是一个非常非常非常非常长的标签名称用于验证省略号展示"
        val chips = buildSelectedChips(listOf(root(1, longName)), setOf(1L))
        assertEquals(1, chips.size)
        assertEquals(longName, chips[0].name)
    }

    @Test
    fun `未知 id 用 resolvedNames 补名并排在已知之后`() {
        val tags = listOf(root(1, "风景"), root(2, "旅行"))
        val chips = buildSelectedChips(
            tags = tags,
            selectedIds = setOf(2L, 99L, 1L, 50L),
            resolvedNames = mapOf(50L to "美食", 99L to "被引用的标签")
        )
        assertEquals(
            listOf("风景" to 1L, "旅行" to 2L, "美食" to 50L, "被引用的标签" to 99L),
            chips.map { it.name to it.id }
        )
    }

    @Test
    fun `未知 id 无补名时用标签井号 id 兜底并按 id 升序`() {
        val tags = listOf(root(1, "风景"))
        val chips = buildSelectedChips(tags, setOf(99L, 50L, 1L))
        assertEquals(
            listOf("风景" to 1L, "标签#50" to 50L, "标签#99" to 99L),
            chips.map { it.name to it.id }
        )
    }

    @Test
    fun `选中集合插入顺序不影响输出顺序`() {
        val tags = listOf(root(1, "风景"), root(2, "旅行"), root(3, "人像"))
        val a = buildSelectedChips(tags, linkedSetOf(3L, 1L, 2L))
        val b = buildSelectedChips(tags, linkedSetOf(2L, 3L, 1L))
        assertEquals(a, b)
        assertEquals(listOf(1L, 2L, 3L), a.map { it.id })
    }

    @Test
    fun `missingSelectedTagIds 返回树外 id 升序且覆盖子标签`() {
        val tags = listOf(
            rootWithChildren(1, "风景", listOf(TagEntity(id = 11, name = "山", parentId = 1))),
            root(2, "旅行")
        )
        assertEquals(listOf(50L, 99L), missingSelectedTagIds(tags, setOf(1L, 11L, 99L, 50L)))
        assertEquals(emptyList<Long>(), missingSelectedTagIds(tags, setOf(1L, 11L, 2L)))
    }
}
