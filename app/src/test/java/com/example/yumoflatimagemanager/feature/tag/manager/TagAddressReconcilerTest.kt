package com.example.yumoflatimagemanager.feature.tag.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 媒体地址校准的**地址解析与存活判定**（ADR 0039：锁定"大小过门"侧纯逻辑）。
 *
 * 地址存活 = 该地址能在当前媒体列表里查到大小（含裸路径经 `_data` 反查媒体ID）。
 * 判错会让标签静默解绑或误认领，故逐分支锁定。
 */
class TagAddressReconcilerTest {

    private val noMediaId: (String) -> String? = { null }

    @Test
    fun `content 地址直接命中列表`() {
        val map = mapOf("content://media/external/images/media/1" to 100L)
        assertEquals(100L, TagAddressReconciler.sizeOf("content://media/external/images/media/1", map, noMediaId))
    }

    @Test
    fun `裸路径经 file 前缀命中`() {
        val map = mapOf("file:///storage/emulated/0/a.jpg" to 200L)
        assertEquals(200L, TagAddressReconciler.sizeOf("/storage/emulated/0/a.jpg", map, noMediaId))
    }

    @Test
    fun `裸路径经媒体ID反查命中`() {
        val map = mapOf("content://media/external/images/media/9" to 300L)
        val mediaIdOf: (String) -> String? = { "content://media/external/images/media/9" }
        assertEquals(300L, TagAddressReconciler.sizeOf("/storage/x.jpg", map, mediaIdOf))
    }

    @Test
    fun `都不命中返回 null`() {
        assertNull(TagAddressReconciler.sizeOf("/gone.jpg", emptyMap(), noMediaId))
    }

    @Test
    fun `存活判定与大小查询一致`() {
        val map = mapOf("file:///a.jpg" to 5L)
        assertTrue(TagAddressReconciler.isAlive("/a.jpg", map, noMediaId))
        assertFalse(TagAddressReconciler.isAlive("/b.jpg", map, noMediaId))
    }

    @Test
    fun `normalize 给裸路径补 file 前缀 已带前缀则原样`() {
        assertEquals("file:///a.jpg", TagAddressReconciler.normalize("/a.jpg"))
        assertEquals("file:///a.jpg", TagAddressReconciler.normalize("file:///a.jpg"))
        assertEquals("content://x/1", TagAddressReconciler.normalize("content://x/1"))
    }
}
