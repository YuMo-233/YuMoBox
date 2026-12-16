package com.example.yumoflatimagemanager.feature.tag.manager

import com.example.yumoflatimagemanager.data.model.TagData
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 删除建档的地址命中预筛（ADR 0005 的三种地址形态）。
 *
 * 这个预筛的唯一职责：判断"这张图是否可能属于某个标签"——是才值得花整图解码算哈希。
 * 三种形态漏一种，就会白丢一次建档（标签关联保留在档案外、事后无法回收）；
 * 反之放宽过头则每次删除都对无标签图片做昂贵解码。
 */
class TagRecycleArchiverTest {

    private fun tag(
        id: Long = 1,
        mediaIdPath: String? = null,
        filePath: String? = null,
        legacyPath: String? = null
    ) = TagData(id = id, name = "t$id").apply {
        if (mediaIdPath != null || filePath != null) {
            images["h$id"] = TagData.ImageIdentity(uri = mediaIdPath, path = filePath)
        }
        @Suppress("DEPRECATION")
        legacyPath?.let { mediaPaths.add(it) }
    }

    private val target = "content://media/external/images/media/1234"

    @Test
    fun `媒体ID槽命中`() {
        assertTrue(TagRecycleArchiver.addressHitsAnyTag(target, listOf(tag(mediaIdPath = target))))
    }

    @Test
    fun `文件路径槽命中`() {
        assertTrue(TagRecycleArchiver.addressHitsAnyTag(target, listOf(tag(filePath = target))))
    }

    @Test
    fun `同一标签内两槽不同哈希互不影响`() {
        val t = TagData(id = 1, name = "t1").apply {
            images["h1"] = TagData.ImageIdentity(uri = target)
            images["h2"] = TagData.ImageIdentity(path = "/sdcard/Pictures/other.jpg")
        }
        assertTrue(TagRecycleArchiver.addressHitsAnyTag(target, listOf(t)))
        assertFalse(TagRecycleArchiver.addressHitsAnyTag("/sdcard/Pictures/other.jpg2", listOf(t)))
    }

    @Test
    fun `遗留 mediaPaths 命中`() {
        assertTrue(TagRecycleArchiver.addressHitsAnyTag(target, listOf(tag(legacyPath = target))))
    }

    @Test
    fun `同一张身份卡里 uri 与 path 并存时都能命中`() {
        val both = tag(mediaIdPath = "content://media/external/images/media/999", filePath = target)
        assertTrue(TagRecycleArchiver.addressHitsAnyTag(target, listOf(both)))
        assertTrue(TagRecycleArchiver.addressHitsAnyTag("content://media/external/images/media/999", listOf(both)))
    }

    @Test
    fun `任一标签命中即为真`() {
        val tags = listOf(
            tag(1, mediaIdPath = "content://media/external/images/media/999"),
            tag(2, filePath = target)
        )
        assertTrue(TagRecycleArchiver.addressHitsAnyTag(target, tags))
    }

    @Test
    fun `全部未命中为假`() {
        val tags = listOf(
            tag(1, mediaIdPath = "content://media/external/images/media/999"),
            tag(2, filePath = "/sdcard/Pictures/other.jpg")
        )
        assertFalse(TagRecycleArchiver.addressHitsAnyTag(target, tags))
    }

    @Test
    fun `没有标签时为假`() {
        assertFalse(TagRecycleArchiver.addressHitsAnyTag(target, emptyList()))
    }
}
