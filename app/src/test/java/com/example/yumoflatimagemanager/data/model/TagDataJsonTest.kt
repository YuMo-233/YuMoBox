package com.example.yumoflatimagemanager.data.model

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 磁盘格式往返（ADR 0025）：这是唯一能锁死"标签文件里长什么样"的测试。
 * 生产用 codegen 适配器；这里用反射工厂即可验证字段名与 null 省略行为一致。
 */
class TagDataJsonTest {

    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val adapter = moshi.adapter(TagData::class.java)

    @Test
    fun `序列化只产出 images 不产出四个旧键`() {
        val tag = TagData(id = 1, name = "抱枕").apply {
            addImageHash("hashA", "content://media/1", 100L)
            recordAddress("hashA", "/storage/a.jpg")
        }
        val json = adapter.toJson(tag)

        assertTrue(json.contains("\"images\""))
        assertTrue(json.contains("\"hashA\""))
        assertFalse(json.contains("\"imageHashes\""))
        assertFalse(json.contains("\"hashToPathMap\""))
        assertFalse(json.contains("\"hashToFilePathMap\""))
        assertFalse(json.contains("\"hashToFileSizeMap\""))
    }

    @Test
    fun `缺省字段被省略不进 JSON`() {
        val tag = TagData(id = 1, name = "t").apply {
            addImageHash("hashA", "content://media/1")
        }
        val json = adapter.toJson(tag)
        // 只有 uri 时不该写出 path/size
        assertFalse(json.contains("\"path\""))
        assertFalse(json.contains("\"size\""))
    }

    @Test
    fun `新格式反序列化得到等价身份卡`() {
        val json = """
            {"id":1,"name":"t","images":{"h1":{"uri":"content://m/1","size":100}}}
        """.trimIndent()
        val tag = adapter.fromJson(json)!!.normalizeAfterParse()
        assertEquals("content://m/1", tag.images["h1"]?.uri)
        assertEquals(100L, tag.images["h1"]?.size)
        assertTrue(tag.mediaPaths.isEmpty())
    }

    @Test
    fun `旧格式 JSON 经 mergeLegacy 得到等价 images`() {
        val legacyJson = """
            {"id":7,"name":"旧标签",
             "imageHashes":["h1","h2"],
             "hashToPathMap":{"h1":"content://m/1"},
             "hashToFilePathMap":{"h1":"/storage/a.jpg"},
             "hashToFileSizeMap":{"h1":100}}
        """.trimIndent()

        val tag = adapter.fromJson(legacyJson)!!.normalizeAfterParse()
        val legacy = moshi.adapter(LegacyTagIdentity::class.java).fromJson(legacyJson)!!

        // 新模型本身读不到旧键 -> images 为空
        assertTrue(tag.images.isEmpty())
        // 合并后等价
        assertTrue(tag.mergeLegacy(legacy))
        assertEquals(setOf("h1", "h2"), tag.imageHashes)
        assertEquals("content://m/1", tag.images["h1"]?.uri)
        assertEquals("/storage/a.jpg", tag.images["h1"]?.path)
        assertEquals(100L, tag.images["h1"]?.size)
    }
}