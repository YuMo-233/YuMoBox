package com.example.yumoflatimagemanager.update

import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 启动路径门禁（Item 458）：更新检查 DTO 不得在发布（R8/混淆）形态下崩溃。
 *
 * 背景：v1.1.9~1.1.11 连续出现「release 首帧后崩溃」——ReleaseDto / ReleaseAssetDto /
 * ReleaseCachePayload / ReleaseInfo 在 R8 下走 Moshi 反射适配器（字段被混淆、kotlin-reflect
 * 不可用），更新检查一解析就崩；v1.1.11 改 Moshi codegen 修掉（7f11244）。
 * 本测试把「codegen 生效」钉成硬契约，防止同类问题再溜到投产之后：
 * - 四个 DTO 必须带 @JsonClass(generateAdapter = true)；
 * - 与生产同款 builder（仍注册反射工厂）必须解析到 codegen 适配器而非反射适配器；
 * - GitHub 真实形态 JSON 能往返归一成 ReleaseInfo；坏 JSON 按 fetch 的约定降级不崩。
 *
 * 将来谁删了注解或拆了 codegen 处理器，反射适配器接管 → 本测试先红，红在投产之前。
 */
class UpdateDtoReleaseFormTest {

    /** 与 GithubReleasesApi / UpdateCache 完全同款的构建方式（生产保留了反射工厂，codegen 必须压过它）。 */
    private fun productionMoshi(): Moshi =
        Moshi.Builder().add(KotlinJsonAdapterFactory()).build()

    private fun assertAdapterShape(adapter: JsonAdapter<*>, label: String) {
        val name = adapter.javaClass.name
        assertTrue("$label 应解析到 codegen 适配器，实际: $name", name.endsWith("JsonAdapter"))
        assertFalse("$label 回落到反射适配器（R8 下会崩）: $name", name.contains("KotlinJsonAdapter"))
        assertFalse("$label 回落到反射适配器（R8 下会崩）: $name", name.contains("ClassJsonAdapter"))
    }

    @Test
    fun `更新DTO四件套都带Moshi代码生成注解`() {
        val dtos = listOf(
            ReleaseDto::class.java,
            ReleaseAssetDto::class.java,
            ReleaseInfo::class.java,
            ReleaseCachePayload::class.java
        )
        for (clazz in dtos) {
            val anno = clazz.getAnnotation(JsonClass::class.java)
            assertNotNull("${clazz.simpleName} 缺 @JsonClass，R8 下反射适配器会崩", anno)
            assertTrue("${clazz.simpleName} 必须 generateAdapter = true", anno!!.generateAdapter)
        }
    }

    @Test
    fun `生产同款Moshi解析到代码生成适配器而非反射`() {
        val moshi = productionMoshi()
        assertAdapterShape(moshi.adapter(ReleaseDto::class.java), "ReleaseDto")
        assertAdapterShape(moshi.adapter(ReleaseAssetDto::class.java), "ReleaseAssetDto")
        assertAdapterShape(moshi.adapter(ReleaseInfo::class.java), "ReleaseInfo")
        assertAdapterShape(moshi.adapter(ReleaseCachePayload::class.java), "ReleaseCachePayload")
        val listType = Types.newParameterizedType(List::class.java, ReleaseDto::class.java)
        assertAdapterShape(moshi.adapter<List<ReleaseDto>>(listType), "List<ReleaseDto>")
    }

    private val githubJson = """
[
  {
    "tag_name": "v1.2.0",
    "name": "YuMoBox 1.2.0",
    "body": "## 修复",
    "published_at": "2026-12-01T00:00:00Z",
    "prerelease": false,
    "draft": false,
    "html_url": "https://github.com/YuMo-233/YuMoBox/releases/tag/v1.2.0",
    "assets": [
      {
        "name": "source.zip",
        "browser_download_url": "https://example.com/source.zip",
        "size": 1,
        "content_type": ""
      },
      {
        "name": "YuMoBox-1.2.0.apk",
        "browser_download_url": "https://example.com/YuMoBox-1.2.0.apk",
        "size": 12345678,
        "content_type": "application/vnd.android.package-archive"
      }
    ]
  },
  {
    "tag_name": "v1.1.12",
    "name": null,
    "body": null,
    "published_at": "2026-12-10T00:00:00Z",
    "prerelease": false,
    "draft": false,
    "html_url": "https://github.com/YuMo-233/YuMoBox/releases/tag/v1.1.12",
    "assets": []
  }
]
""".trimIndent()

    private fun listAdapter(): com.squareup.moshi.JsonAdapter<List<ReleaseDto>> {
        val listType = Types.newParameterizedType(List::class.java, ReleaseDto::class.java)
        return productionMoshi().adapter(listType)
    }

    @Test
    fun `GitHub真实形态JSON往返并归一成ReleaseInfo`() {
        val dtos = listAdapter().fromJson(githubJson)
        assertNotNull("GitHub 形态 JSON 应能解析", dtos)
        val infos = dtos!!.mapNotNull { it.toReleaseInfo() }
        assertEquals(2, infos.size)

        val first = infos[0]
        assertEquals("1.2.0", first.version) // tag v1.2.0 归一化去 v
        assertEquals("v1.2.0", first.tag)
        assertEquals("YuMoBox 1.2.0", first.title)
        // assets 里混着 zip 与 apk：只认 .apk
        assertEquals("https://example.com/YuMoBox-1.2.0.apk", first.apkUrl)
        assertEquals("YuMoBox-1.2.0.apk", first.apkName)
        assertEquals(12345678L, first.apkSizeBytes)

        val second = infos[1]
        assertEquals("1.1.12", second.version)
        assertEquals("v1.1.12", second.title) // name 为 null 回落 tag
        assertNull(second.apkUrl) // 空 assets → 无 apk
        assertEquals(0L, second.apkSizeBytes)
    }

    @Test
    fun `缺tag条目被丢弃_坏JSON降级为null不崩`() {
        // 缺 tag_name 的条目：toReleaseInfo 返回 null（fetch 里 mapNotNull 丢弃）
        val dtos = listAdapter().fromJson("""[{"name": "没有tag的版本"}]""")
        assertNotNull(dtos)
        assertNull("缺 tag 的条目必须被丢弃", dtos!!.first().toReleaseInfo())

        // 坏 JSON：与 GithubReleasesApi.fetch 同款降级（runCatching → null → Err）
        assertNull("坏 JSON 必须降级为 null 而不是抛异常", runCatching { listAdapter().fromJson("这不是JSON") }.getOrNull())
        assertNull("空串必须降级为 null", runCatching { listAdapter().fromJson("") }.getOrNull())
    }

    @Test
    fun `缓存负载序列化往返字段无损`() {
        val adapter = productionMoshi().adapter(ReleaseCachePayload::class.java)
        val info = listAdapter().fromJson(githubJson)!!.mapNotNull { it.toReleaseInfo() }.first()
        val payload = ReleaseCachePayload(savedAt = 1734567890000L, entries = listOf(info))
        val text = adapter.toJson(payload)
        val back = adapter.fromJson(text)
        assertNotNull("缓存负载应能读回", back)
        assertEquals(payload, back)
    }
}