package com.example.yumoflatimagemanager.data.model

import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.DeleteJournal
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * TagFileManager 文件持久化测试（ADR 0029）。
 *
 * 标签的真实存储是 JSON 文件（不是 Room）。这里锁定：写读往返、缓存、按父索引、
 * 以及**旧格式懒迁移**（旧四字段文件读进来要合并成 images 并写回）。
 *
 * 隔离：外部存储指到临时目录；object 缓存用 SingletonResetRule 清。
 */
@RunWith(RobolectricTestRunner::class)
class TagFileManagerTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    @get:Rule
    val singletons = SingletonResetRule()

    @Before
    fun setUp() {
        ApplicationProvider.getApplicationContext<android.content.Context>()
        TagFileManager.createTagsDirectory()
    }

    private fun tag(id: Long, name: String, parentId: Long? = null) =
        TagData(id = id, name = name, parentId = parentId)

    // ==================== 写读往返 ====================

    @Test
    fun `写入后可读回相同标签`() {
        val original = tag(1, "旅行")
        assertThat(TagFileManager.writeTag(original)).isTrue()

        TagFileManager.clearTagCache(1)
        val loaded = TagFileManager.readTag(1)!!
        assertThat(loaded.name).isEqualTo("旅行")
        assertThat(loaded.id).isEqualTo(1)
    }

    @Test
    fun `标签文件落在 tags 目录`() {
        TagFileManager.writeTag(tag(42, "x"))
        val file = TagFileManager.getTagFile(42)
        assertThat(file.exists()).isTrue()
        assertThat(file.parentFile?.name).isEqualTo("tags")
    }

    @Test
    fun `不存在的标签返回 null`() {
        assertThat(TagFileManager.readTag(999)).isNull()
    }

    @Test
    fun `删除后读不到`() {
        TagFileManager.writeTag(tag(5, "待删"))
        assertThat(TagFileManager.deleteTag(5)).isTrue()
        assertThat(TagFileManager.readTag(5, forceRefresh = true)).isNull()
    }

    @Test
    fun `更新已有标签覆盖旧内容`() {
        TagFileManager.writeTag(tag(1, "旧名"))
        TagFileManager.writeTag(tag(1, "新名"))
        assertThat(TagFileManager.readTag(1, forceRefresh = true)?.name).isEqualTo("新名")
    }

    // ==================== 缓存 ====================

    @Test
    fun `读一次后命中内存缓存`() {
        TagFileManager.writeTag(tag(1, "缓存内"))
        val first = TagFileManager.readTag(1)
        // 直接删掉磁盘文件，若不强制刷新仍应从缓存读到
        TagFileManager.getTagFile(1).delete()
        val fromCache = TagFileManager.readTag(1, forceRefresh = false)
        assertThat(fromCache?.name).isEqualTo(first?.name)
    }

    @Test
    fun `forceRefresh 绕过缓存重新读盘`() {
        TagFileManager.writeTag(tag(1, "原名"))
        TagFileManager.readTag(1) // 填充缓存
        TagFileManager.getTagFile(1).delete()
        assertThat(TagFileManager.readTag(1, forceRefresh = true)).isNull()
    }

    // ==================== 列表与索引 ====================

    @Test
    fun `getAllTags 返回全部标签`() {
        TagFileManager.writeTag(tag(1, "A"))
        TagFileManager.writeTag(tag(2, "B"))
        assertThat(TagFileManager.getAllTags().map { it.name }).containsExactly("A", "B")
    }

    @Test
    fun `getAllTagsById 以 id 为键`() {
        TagFileManager.writeTag(tag(1, "A"))
        TagFileManager.writeTag(tag(2, "B"))
        val map = TagFileManager.getAllTagsById()
        assertThat(map.keys).containsExactly(1L, 2L)
        assertThat(map[2L]?.name).isEqualTo("B")
    }

    /**
     * 全量快照只由「内容版本」驱动：**绕过 API 直接改磁盘不会刷新快照**，必须 clearCache。
     *
     * 这是 SyncEngine 下载配置后要调 clearCache 的原因（否则拉回的标签要重启才「看到」）。
     * 锁住它，防止有人删掉那行 clearCache 却以为快照会自己过期。
     */
    @Test
    fun `直接改盘后快照仍陈旧 需要 clearCache 才刷新`() {
        TagFileManager.writeTag(tag(1, "A"))
        assertThat(TagFileManager.getAllTags().map { it.name }).containsExactly("A")

        // 绕过 API 直接改磁盘（模拟双向同步下载覆盖本地文件）
        TagFileManager.getTagFile(1).writeText(
            TagFileManager.getTagFile(1).readText().replace("\"A\"", "\"从云端拉回\"")
        )
        // 快照未失效 → 仍是旧值（证明"直接写盘不生效"）
        assertThat(TagFileManager.getAllTags().map { it.name }).containsExactly("A")

        // clearCache 后重新从磁盘加载 → 看到新值
        TagFileManager.clearCache()
        assertThat(TagFileManager.getAllTags().map { it.name }).containsExactly("从云端拉回")
    }

    @Test
    fun `getTagsByParentIndex 按父聚合`() {
        TagFileManager.writeTag(tag(1, "根"))
        TagFileManager.writeTag(tag(2, "子1", parentId = 1))
        TagFileManager.writeTag(tag(3, "子2", parentId = 1))
        val byParent = TagFileManager.getTagsByParentIndex()
        assertThat(byParent[1L]?.map { it.name }).containsExactly("子1", "子2")
    }

    @Test
    fun `getRootTagsOnly 只返回根标签`() {
        TagFileManager.writeTag(tag(1, "根"))
        TagFileManager.writeTag(tag(2, "子", parentId = 1))
        assertThat(TagFileManager.getRootTagsOnly().map { it.name }).containsExactly("根")
    }

    @Test
    fun `findTagByName 命中`() {
        TagFileManager.writeTag(tag(1, "找得到"))
        assertThat(TagFileManager.findTagByName("找得到")?.id).isEqualTo(1)
        assertThat(TagFileManager.findTagByName("找不到")).isNull()
    }

    // ==================== 并发删除竞态（删标签闪退回归）====================

    /**
     * 回归：删标签协程删掉 tag_N.json 的同时，_tagChanges 触发的重列正从 listFiles 快照
     * 逐个 open 这些文件。文件在 open 前被删 → 旧实现抛 FileNotFoundException 冒泡击穿协程导致闪退。
     *
     * 复现方式：把 tag_2.json 换成一个**同名目录**——它会出现在 listFiles 结果里（名字匹配），
     * 但 FileInputStream 打不开它（抛 FileNotFoundException），精确还原"列得到、打不开"的窗口。
     * 期望：getAllTags / getRootTagsOnly 容错跳过，不抛异常。锁住 try-catch 不被删。
     */
    @Test
    fun `列标签时文件打不开不抛异常`() {
        TagFileManager.writeTag(tag(1, "A"))
        TagFileManager.writeTag(tag(2, "B"))
        // 清缓存与快照，让下一次 getAllTags 真正遍历目录并逐个 open
        TagFileManager.clearCache()
        // 把 2 的 json 换成同名目录：listFiles 仍能列出，但 open 会失败
        val f2 = TagFileManager.getTagFile(2)
        f2.delete()
        assertThat(f2.mkdirs()).isTrue()

        // 不应抛异常；2 打不开 → 跳过 → 只剩 A
        val all = TagFileManager.getAllTags()
        assertThat(all.map { it.name }).contains("A")
        assertThat(all.map { it.name }).doesNotContain("B")

        TagFileManager.clearCache()
        val roots = TagFileManager.getRootTagsOnly()
        assertThat(roots.map { it.name }).contains("A")
        assertThat(roots.map { it.name }).doesNotContain("B")
    }

    @Test
    fun `deleteAllTags 清空目录`() {
        TagFileManager.writeTag(tag(1, "A"))
        TagFileManager.writeTag(tag(2, "B"))
        assertThat(TagFileManager.deleteAllTags()).isTrue()
        assertThat(TagFileManager.getAllTags()).isEmpty()
    }

    // ==================== 旧格式懒迁移 ====================

    @Test
    fun `旧四字段文件读取时合并进 images 并写回`() {
        // 手工造一个旧格式文件：含 imageHashes / hashToPathMap，不含 images
        TagFileManager.createTagsDirectory()
        val legacyJson = """
            {
              "id": 7,
              "name": "旧格式",
              "imageHashes": ["hashA", "hashB"],
              "hashToPathMap": {"hashA": "content://media/1", "hashB": "content://media/2"},
              "hashToFilePathMap": {"hashA": "/storage/a.jpg"},
              "hashToFileSizeMap": {"hashA": 1234}
            }
        """.trimIndent()
        TagFileManager.getTagFile(7).writeText(legacyJson)

        // 读取触发放懒迁移
        val migrated = TagFileManager.readTag(7, forceRefresh = true)!!
        assertThat(migrated.images.keys).containsExactly("hashA", "hashB")
        assertThat(migrated.images["hashA"]?.uri).isEqualTo("content://media/1")
        assertThat(migrated.images["hashA"]?.path).isEqualTo("/storage/a.jpg")
        assertThat(migrated.images["hashA"]?.size).isEqualTo(1234L)
        assertThat(migrated.images["hashB"]?.uri).isEqualTo("content://media/2")

        // 写回后磁盘上应是新格式（不再含旧键）
        val diskJson = TagFileManager.getTagFile(7).readText()
        assertThat(diskJson).contains("images")
        assertThat(diskJson).doesNotContain("\"imageHashes\"")
    }

    // ==================== 删除证据（ADR 0043） ====================

    @Test
    fun `删除标签后写一条本地删除证据`() {
        DeleteJournal.clearAll()
        TagFileManager.writeTag(tag(42, "待删"))

        assertThat(TagFileManager.deleteTag(42)).isTrue()

        assertThat(DeleteJournal.localTombs()).containsKey("tags/tag_42.json")
    }

    @Test
    fun `删除不存在的标签不写证据`() {
        DeleteJournal.clearAll()

        TagFileManager.deleteTag(9999)

        assertThat(DeleteJournal.localTombs()).isEmpty()
    }

    @Test
    fun `写盘后不留 tmp 文件`() {
        TagFileManager.writeTag(tag(1, "旅行"))

        val tmp = File(TagFileManager.getTagsRootDirectory(), "tag_1.json.tmp")
        assertThat(tmp.exists()).isFalse()
    }
}
