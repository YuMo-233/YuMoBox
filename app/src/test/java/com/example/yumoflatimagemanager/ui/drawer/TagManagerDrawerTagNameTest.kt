package com.example.yumoflatimagemanager.ui.drawer

import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagReferenceEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * findTagNameRecursive 取名链路测试。
 *
 * 重点覆盖引用标签分支：引用节点只存 childTagId，名称必须通过查询取回，
 * 而不是直接返回 null 让上层掉到「标签相册」兜底。
 */
class TagManagerDrawerTagNameTest {

    private fun rootTag(id: Long, name: String) = TagEntity(id = id, name = name)

    private fun childTag(id: Long, name: String) =
        TagEntity(id = id, name = name, parentId = 1)

    private fun referencedTag(parentId: Long, childTagId: Long) =
        TagReferenceEntity(parentTagId = parentId, childTagId = childTagId)

    @Test
    fun `命中根标签节点时直接返回名称且不查库`() = runTest {
        val tags = listOf(TagWithChildren(rootTag(1, "旅行"), emptyList(), emptyList()))
        var lookupCalled = false
        val name = findTagNameRecursive(tags, 1) { lookupCalled = true; null }
        assertThat(name).isEqualTo("旅行")
        assertThat(lookupCalled).isFalse()
    }

    @Test
    fun `命中子标签节点时直接返回名称且不查库`() = runTest {
        val tags = listOf(
            TagWithChildren(rootTag(1, "父"), listOf(childTag(2, "子")), emptyList())
        )
        var lookupCalled = false
        val name = findTagNameRecursive(tags, 2) { lookupCalled = true; null }
        assertThat(name).isEqualTo("子")
        assertThat(lookupCalled).isFalse()
    }

    @Test
    fun `命中引用标签时通过查询取回标签名`() = runTest {
        val tags = listOf(
            TagWithChildren(rootTag(1, "父"), emptyList(), listOf(referencedTag(1, 99)))
        )
        val name = findTagNameRecursive(tags, 99) { "被引用标签" }
        assertThat(name).isEqualTo("被引用标签")
    }

    @Test
    fun `命中引用标签但查询不到时回退为空`() = runTest {
        val tags = listOf(
            TagWithChildren(rootTag(1, "父"), emptyList(), listOf(referencedTag(1, 99)))
        )
        val name = findTagNameRecursive(tags, 99) { null }
        assertThat(name).isNull()
    }
}
