package com.example.yumoflatimagemanager.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 图片身份四合一（ADR 0025）的纯逻辑：合并语义、地址分派、旧格式懒迁移。
 */
class TagDataTest {

    private fun tag(id: Long = 1) = TagData(id = id, name = "t$id")

    // ==================== 云图地址槽（阶段二） ====================

    @Test
    fun `云图地址写入 cloudId 槽而非 uri path`() {
        val tag = tag()
        tag.recordAddress("h1", "yumocloud://ABC123")
        assertNull(tag.images["h1"]?.uri)
        assertNull(tag.images["h1"]?.path)
        assertEquals("yumocloud://ABC123", tag.images["h1"]?.cloudId)
    }

    @Test
    fun `addressesOf 含云图槽且原样返回`() {
        val tag = tag()
        tag.recordAddress("h1", "content://media/1")
        tag.recordAddress("h1", "yumocloud://ABC123")
        // 云图槽原样返回（不带 file:// 前缀），与 ImageItem.uri 的 yumocloud:// 形态逐字一致
        assertEquals(
            listOf("content://media/1", "yumocloud://ABC123"),
            tag.addressesOf("h1")
        )
    }

    @Test
    fun `allAddresses 扁平化含云图槽`() {
        val tag = tag()
        tag.recordAddress("h1", "/storage/a.jpg")
        tag.recordAddress("h2", "yumocloud://XYZ")
        assertEquals(setOf("/storage/a.jpg", "yumocloud://XYZ"), tag.allAddresses().toSet())
    }

    @Test
    fun `三个槽互不覆盖`() {
        val tag = tag()
        tag.recordAddress("h1", "content://media/1")
        tag.recordAddress("h1", "/storage/a.jpg")
        tag.recordAddress("h1", "yumocloud://ABC")
        val id = tag.images["h1"]!!
        assertEquals("content://media/1", id.uri)
        assertEquals("/storage/a.jpg", id.path)
        assertEquals("yumocloud://ABC", id.cloudId)
    }


    // ==================== addImageHash / recordAddress ====================

    @Test
    fun `新哈希建卡且只带地址`() {
        val tag = tag()
        tag.addImageHash("h1", "content://media/1")
        assertEquals(setOf("h1"), tag.imageHashes)
        assertEquals("content://media/1", tag.images["h1"]?.uri)
        assertNull(tag.images["h1"]?.path)
        assertNull(tag.images["h1"]?.size)
    }

    @Test
    fun `同一哈希再补地址不新建卡`() {
        val tag = tag()
        tag.addImageHash("h1", "content://media/1")
        tag.recordAddress("h1", "/storage/a.jpg")
        assertEquals(1, tag.images.size)
        assertEquals("content://media/1", tag.images["h1"]?.uri)
        assertEquals("/storage/a.jpg", tag.images["h1"]?.path)
    }

    @Test
    fun `content 前缀进 uri 槽其余进 path 槽`() {
        val tag = tag()
        tag.recordAddress("h1", "content://media/1")
        tag.recordAddress("h2", "/storage/b.jpg")
        tag.recordAddress("h3", "file:///storage/c.jpg")
        assertEquals("content://media/1", tag.images["h1"]?.uri)
        assertNull(tag.images["h1"]?.path)
        assertEquals("/storage/b.jpg", tag.images["h2"]?.path)
        assertEquals("file:///storage/c.jpg", tag.images["h3"]?.path)
    }

    @Test
    fun `size 非正数落 null`() {
        val tag = tag()
        tag.addImageHash("h1", null, 0L)
        tag.addImageHash("h2", null, -5L)
        tag.addImageHash("h3", null, 100L)
        assertNull(tag.images["h1"]?.size)
        assertNull(tag.images["h2"]?.size)
        assertEquals(100L, tag.images["h3"]?.size)
    }

    // ==================== addressesOf / allAddresses / removeImageHash ====================

    @Test
    fun `addressesOf 返回卡内两个槽`() {
        val tag = tag()
        tag.addImageHash("h1", "content://media/1", 10L)
        tag.recordAddress("h1", "/storage/a.jpg")
        assertEquals(listOf("content://media/1", "/storage/a.jpg"), tag.addressesOf("h1"))
    }

    @Test
    fun `addressesOf 未知哈希返回空表`() {
        assertTrue(tag().addressesOf("nope").isEmpty())
    }

    @Test
    fun `allAddresses 扁平化全部卡`() {
        val tag = tag()
        tag.addImageHash("h1", "content://media/1")
        tag.addImageHash("h2", "/storage/b.jpg")
        assertEquals(setOf("content://media/1", "/storage/b.jpg"), tag.allAddresses().toSet())
    }

    @Test
    fun `removeImageHash 整卡删除`() {
        val tag = tag()
        tag.addImageHash("h1", "content://media/1", 10L)
        tag.removeImageHash("h1")
        assertFalse(tag.imageHashes.contains("h1"))
        assertNull(tag.images["h1"])
        assertTrue(tag.addressesOf("h1").isEmpty())
    }

    // ==================== mergeLegacy（旧格式懒迁移） ====================

    @Test
    fun `四源并集成卡`() {
        val tag = tag()
        val changed = tag.mergeLegacy(
            LegacyTagIdentity(
                imageHashes = listOf("h1", "h2"),
                hashToPathMap = mapOf("h1" to "content://media/1"),
                hashToFilePathMap = mapOf("h1" to "/storage/a.jpg"),
                hashToFileSizeMap = mapOf("h1" to 100L)
            )
        )
        assertTrue(changed)
        assertEquals(setOf("h1", "h2"), tag.imageHashes)
        assertEquals("content://media/1", tag.images["h1"]?.uri)
        assertEquals("/storage/a.jpg", tag.images["h1"]?.path)
        assertEquals(100L, tag.images["h1"]?.size)
        assertNull(tag.images["h2"]?.uri)
    }

    @Test
    fun `只有 imageHashes 的旧文件也能迁移`() {
        val tag = tag()
        assertTrue(tag.mergeLegacy(LegacyTagIdentity(imageHashes = listOf("h1"))))
        assertEquals(setOf("h1"), tag.imageHashes)
    }

    @Test
    fun `map 里存在但 imageHashes 缺失的键也被收进`() {
        val tag = tag()
        assertTrue(tag.mergeLegacy(LegacyTagIdentity(hashToPathMap = mapOf("solo" to "content://x"))))
        assertTrue(tag.imageHashes.contains("solo"))
    }

    @Test
    fun `磁盘 size 非正数迁移时落 null`() {
        val tag = tag()
        tag.mergeLegacy(LegacyTagIdentity(imageHashes = listOf("h1"), hashToFileSizeMap = mapOf("h1" to 0L)))
        assertNull(tag.images["h1"]?.size)
    }

    @Test
    fun `迁移幂等 二次调用不报变化`() {
        val legacy = LegacyTagIdentity(
            imageHashes = listOf("h1"),
            hashToPathMap = mapOf("h1" to "content://media/1")
        )
        val tag = tag()
        assertTrue(tag.mergeLegacy(legacy))
        assertFalse(tag.mergeLegacy(legacy))
    }

    @Test
    fun `已有卡的字段不被旧值覆盖`() {
        val tag = tag()
        tag.addImageHash("h1", "/storage/new.jpg", 200L)
        tag.mergeLegacy(
            LegacyTagIdentity(
                imageHashes = listOf("h1"),
                hashToFilePathMap = mapOf("h1" to "/storage/old.jpg"),
                hashToFileSizeMap = mapOf("h1" to 100L)
            )
        )
        assertEquals("/storage/new.jpg", tag.images["h1"]?.path)
        assertEquals(200L, tag.images["h1"]?.size)
    }

    @Test
    fun `null 旧数据不产生变化`() {
        assertFalse(tag().mergeLegacy(null))
    }

    // ==================== normalizeAfterParse（ADR 0009 兜底） ====================

    @Test
    fun `images 被反射置 null 时归一成空表`() {
        // 模拟 release(R8) 下 Moshi 遇到缺失字段把非空 Map 留成 null 的情形
        val tag = TagData(id = 1, name = "t")
        val field = TagData::class.java.getDeclaredField("images")
        field.isAccessible = true
        field.set(tag, null)
        tag.normalizeAfterParse()
        assertTrue(tag.images.isEmpty())
    }

    @Test
    fun `mediaPaths 被反射置 null 时归一成空表`() {
        val tag = TagData(id = 1, name = "t")
        val field = TagData::class.java.getDeclaredField("mediaPaths")
        field.isAccessible = true
        field.set(tag, null)
        tag.normalizeAfterParse()
        @Suppress("DEPRECATION")
        assertTrue(tag.mediaPaths.isEmpty())
    }
}
