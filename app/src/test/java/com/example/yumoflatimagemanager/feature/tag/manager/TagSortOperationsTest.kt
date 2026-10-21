package com.example.yumoflatimagemanager.feature.tag.manager

import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.data.repo.TagWithReferenceOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 标签排序纯计算的行为锁定（ADR 0022 Q3：排序属于"算错一行就静默错图"的高危纯逻辑）。
 * 这些数值一旦有意调整，必须同步修改本测试与 ADR。
 */
class TagSortOperationsTest {

    private fun tag(
        id: Long,
        name: String = "t$id",
        normal: Int = 0,
        referenced: Int = 0
    ) = TagEntity(id = id, name = name, normalGroupSortOrder = normal, referencedGroupSortOrder = referenced)

    private fun item(normal: Int) = TagWithChildren(
        tag = tag(normal.toLong(), normal = normal),
        children = emptyList(),
        referencedTags = emptyList()
    )

    private fun refItem(order: Int) = TagWithReferenceOrder(
        tag = tag(order.toLong()),
        referenceSortOrder = order
    )

    // ==================== computeGroupedNewSortOrder ====================

    @Test
    fun `移到第一位取首元素排序值减步长`() {
        val visible = listOf(item(1000), item(2000), item(3000))
        assertEquals(0, TagSortOperations.computeGroupedNewSortOrder(visible, 0, false))
    }

    @Test
    fun `移到末位取末元素排序值加步长`() {
        val visible = listOf(item(1000), item(2000), item(3000))
        assertEquals(4000, TagSortOperations.computeGroupedNewSortOrder(visible, 2, false))
    }

    @Test
    fun `中间插入间隔足够时取中值`() {
        // 4 元素、toIndex=2 才落在"中间插入"分支（size-1=3 > 2）
        val visible = listOf(item(1000), item(2000), item(5000), item(9000))
        // prev=2000, next=5000, gap=3000 > 2 → (2000+5000)/2
        assertEquals(3500, TagSortOperations.computeGroupedNewSortOrder(visible, 2, false))
    }

    @Test
    fun `中间插入间隔过小时退回固定 500 步长`() {
        val visible = listOf(item(1000), item(2000), item(2001), item(9000))
        // prev=2000, next=2001, gap=1 <= 2 → prev + 500
        assertEquals(2500, TagSortOperations.computeGroupedNewSortOrder(visible, 2, false))
    }

    @Test
    fun `引用组使用 referencedGroupSortOrder 而非普通组字段`() {
        val visible = listOf(
            TagWithChildren(tag = tag(1, normal = 90000, referenced = 1000), children = emptyList(), referencedTags = emptyList()),
            TagWithChildren(tag = tag(2, normal = 90000, referenced = 3000), children = emptyList(), referencedTags = emptyList())
        )
        assertEquals(4000, TagSortOperations.computeGroupedNewSortOrder(visible, 1, isWithReferences = true))
    }

    // ==================== computeChildNewSortOrder ====================

    @Test
    fun `子标签移到首位减步长`() {
        val refs = listOf(refItem(1000), refItem(2000))
        assertEquals(0, TagSortOperations.computeChildNewSortOrder(refs, fromIndex = 1, toIndex = 0))
    }

    @Test
    fun `子标签移到末位加步长`() {
        val refs = listOf(refItem(1000), refItem(2000))
        assertEquals(3000, TagSortOperations.computeChildNewSortOrder(refs, fromIndex = 0, toIndex = 1))
    }

    @Test
    fun `子标签向前插入取前一位与目标位中值`() {
        val refs = listOf(refItem(1000), refItem(2000), refItem(4000), refItem(8000))
        // from=3, to=2：向前，prev=refs[1]=2000, target=refs[2]=4000 → 3000
        assertEquals(3000, TagSortOperations.computeChildNewSortOrder(refs, fromIndex = 3, toIndex = 2))
    }

    @Test
    fun `子标签向后插入取目标位与后一位中值`() {
        val refs = listOf(refItem(1000), refItem(2000), refItem(4000), refItem(8000))
        // from=0, to=2：向后，target=4000, next=8000 → 6000
        assertEquals(6000, TagSortOperations.computeChildNewSortOrder(refs, fromIndex = 0, toIndex = 2))
    }

    // ==================== needsReferenceSortOrderRedistribution ====================

    @Test
    fun `间隔充足时不重排`() {
        val refs = listOf(refItem(1000), refItem(2000), refItem(3000))
        assertFalse(TagSortOperations.needsReferenceSortOrderRedistribution(refs))
    }

    @Test
    fun `相邻间隔小于 10 时触发重排`() {
        val refs = listOf(refItem(1000), refItem(1005), refItem(3000))
        assertTrue(TagSortOperations.needsReferenceSortOrderRedistribution(refs))
    }

    @Test
    fun `空列表与单元素不触发重排`() {
        assertFalse(TagSortOperations.needsReferenceSortOrderRedistribution(emptyList()))
        assertFalse(TagSortOperations.needsReferenceSortOrderRedistribution(listOf(refItem(1000))))
    }

    // ==================== computeNewPositionInGroup ====================

    @Test
    fun `组内为空时取默认步长`() {
        assertEquals(1000, TagSortOperations.computeNewPositionInGroup(emptyList()))
    }

    @Test
    fun `组内取最小排序值减步长`() {
        assertEquals(2000, TagSortOperations.computeNewPositionInGroup(listOf(5000, 3000, 4000)))
    }

    @Test
    fun `最小排序值为 0 时退回默认步长`() {
        assertEquals(1000, TagSortOperations.computeNewPositionInGroup(listOf(0, 2000)))
    }
}
