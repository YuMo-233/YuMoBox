package com.example.yumoflatimagemanager.feature.tag.manager

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.feature.filter.manager.FilterEngine
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.example.yumoflatimagemanager.ui.AlbumManager
import com.example.yumoflatimagemanager.ui.ScreenManager
import com.example.yumoflatimagemanager.ui.SelectionManager
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy

/**
 * 标签虚拟相册的**进行中图片剔除**（DF-1 的读路径守护）。
 *
 * 处于「进行中移动/复制」的图片必须立刻从标签相册视图里消失，否则删/移后回闪会从
 * 标签虚拟相册这两个读入口漏回来。两条读路径都要锁住：
 * - [TagAlbumProvider.loadTagAlbumImages]（切相册走 `onImagesChanged` 回调，:98）
 * - [TagAlbumProvider.getTagAlbumImages]（无副作用查询，:138）
 *
 * 口径取自 pendingOperationImageIdsProvider()，**每次调用现场读取**——所以集合变化后
 * 再取必须反映最新集合（不是构造时快照）。
 */
@RunWith(RobolectricTestRunner::class)
class TagAlbumProviderPendingFilterTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val tagId = 7L
    private val album = Album(
        id = "tag_$tagId",
        name = "标签7",
        coverImage = 0,
        count = 0,
        type = AlbumType.CUSTOM
    )

    @Before
    fun setUp() {
        ConfigManager.deleteAllConfigFiles()
        ConfigManager.clearCache()
        ConfigManager.createConfigDirectory()
    }

    @After
    fun tearDown() {
        ConfigManager.clearCache()
    }

    // ==================== 夹具 ====================

    /** 三张图 size 100/200/300，modifyTime 100/200/300 → MODIFY_TIME 倒序为 3,2,1。 */
    private fun images(): List<ImageItem> = listOf(
        image("1", size = 100L, modifyTime = 100L),
        image("2", size = 200L, modifyTime = 200L),
        image("3", size = 300L, modifyTime = 300L)
    )

    private fun image(id: String, size: Long, modifyTime: Long) = ImageItem(
        id = id,
        uri = android.net.Uri.parse("content://media/$id"),
        albumId = "相册",
        name = "$id.jpg",
        modifyTime = modifyTime,
        size = size
    )

    /** 标签档案：三张图都已记 uri + size → 地址+大小命中走 CONFIRMED 快车道（不触发哈希）。 */
    private fun taggedArchive(): List<TagData> = listOf(
        TagData(id = tagId, name = "标签7").apply {
            images = mutableMapOf(
                "a".repeat(64) to TagData.ImageIdentity(uri = "content://media/1", size = 100L),
                "b".repeat(64) to TagData.ImageIdentity(uri = "content://media/2", size = 200L),
                "c".repeat(64) to TagData.ImageIdentity(uri = "content://media/3", size = 300L)
            )
        }
    )

    /** 真 FilterEngine + 手搓 TagRepository 替身（只答筛选真正用到的方法）。 */
    private fun buildFilterEngine(tags: List<TagData>): FilterEngine {
        val repo = Proxy.newProxyInstance(
            TagRepository::class.java.classLoader,
            arrayOf(TagRepository::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "allTagDataSnapshot" -> tags
                "getAllTagData" -> tags
                "getDescendantTagIds" -> emptyList<Long>()
                "getMediaPathsByAnyTag" -> tags.flatMap { it.allAddresses() }
                "getAllTaggedMediaPaths" -> tags.flatMap { it.allAddresses() }
                else -> null
            }
        } as TagRepository

        val selection = Proxy.newProxyInstance(
            SelectionManager::class.java.classLoader,
            arrayOf(SelectionManager::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "isSelectionMode" -> false
                else -> null
            }
        } as SelectionManager

        return FilterEngine(
            context = context,
            scope = CoroutineScope(Dispatchers.Unconfined),
            tagRepo = repo,
            selectionManager = selection,
            imagesProvider = { emptyList() },
            activeFilterIdsProvider = { emptySet() },
            excludedIdsProvider = { emptySet() },
            reconcilerMediaProvider = { emptyList() },
            currentResultProvider = { emptyList() },
            onResult = {},
            onFilteringChanged = {},
            identityProvider = { null },
            identityPeek = { null }
        )
    }

    /**
     * 构造 provider：标签仓库 / 相册管理 / 屏幕管理均用 Proxy 替身（只用得到"查不到就 null"），
     * 媒体内容用**真** MediaContentManager 灌入三张图，pending 集合用可变闭包现场读取。
     */
    private fun buildProvider(
        onImagesChanged: (List<ImageItem>) -> Unit = {},
        pending: () -> Set<String>
    ): TagAlbumProvider {
        val tags = taggedArchive()
        val engine = buildFilterEngine(tags)

        val mediaContentManager = MediaContentManager(context).apply {
            addImages(images())
        }

        val albumManager = Proxy.newProxyInstance(
            AlbumManager::class.java.classLoader,
            arrayOf(AlbumManager::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getSelectedAlbum" -> null
                else -> null
            }
        } as AlbumManager

        val screenManager = Proxy.newProxyInstance(
            ScreenManager::class.java.classLoader,
            arrayOf(ScreenManager::class.java)
        ) { _, _, _ -> null } as ScreenManager

        val repo = Proxy.newProxyInstance(
            TagRepository::class.java.classLoader,
            arrayOf(TagRepository::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "allTagDataSnapshot" -> tags
                "getAllTagData" -> tags
                "getDescendantTagIds" -> emptyList<Long>()
                "getMediaPathsByAnyTag" -> tags.flatMap { it.allAddresses() }
                "getAllTaggedMediaPaths" -> tags.flatMap { it.allAddresses() }
                else -> null
            }
        } as TagRepository

        return TagAlbumProvider(
            context = context,
            scope = CoroutineScope(Dispatchers.Unconfined),
            tagRepo = repo,
            mediaContentManager = mediaContentManager,
            albumManager = albumManager,
            screenManager = screenManager,
            filterEngine = engine,
            clearAllTagFilters = {},
            imagesProvider = { emptyList() },
            onImagesChanged = onImagesChanged,
            onUpdateGridColumnCount = {},
            pendingOperationImageIdsProvider = pending
        )
    }

    /** 用回调捕获 `loadTagAlbumImages` 的输出（Unconfined scope 同步完成）。 */
    private fun awaitLoad(pending: () -> Set<String>): List<ImageItem> {
        var captured: List<ImageItem>? = null
        val provider = buildProvider(onImagesChanged = { captured = it }, pending = pending)
        provider.loadTagAlbumImages(album)
        return requireNotNull(captured) { "loadTagAlbumImages 未回调 onImagesChanged（协程未同步完成）" }
    }

    // ==================== ① 无 pending → 全量 ====================

    @Test
    fun `无 pending 时两条读路径都返回全量`() = runBlocking {
        val expected = listOf("3", "2", "1") // MODIFY_TIME 倒序

        val loaded = awaitLoad { emptySet() }
        assertThat(loaded.map { it.id }).isEqualTo(expected)

        val queried = buildProvider { emptySet() }.getTagAlbumImages(tagId)
        assertThat(queried.map { it.id }).isEqualTo(expected)
    }

    // ==================== ② pending 命中 → 被剔除（两条读路径） ====================

    @Test
    fun `pending 命中时两条读路径都剔除进行中图片`() = runBlocking {
        val pending = setOf("2")

        // 读路径 A：loadTagAlbumImages → onImagesChanged
        val loaded = awaitLoad { pending }
        assertThat(loaded.map { it.id }).containsExactly("3", "1").inOrder()

        // 读路径 B：getTagAlbumImages
        val queried = buildProvider { pending }.getTagAlbumImages(tagId)
        assertThat(queried.map { it.id }).containsExactly("3", "1").inOrder()

        // 关键：不是"整批丢失"，只剔了 pending 那张
        assertThat(loaded).hasSize(2)
        assertThat(queried).hasSize(2)
    }

    // ==================== ③ pending 集合变化 → 反映最新集合 ====================

    @Test
    fun `pending 集合变化后再次调用反映最新集合`() = runBlocking {
        var pending: Set<String> = emptySet()
        val provider = buildProvider { pending }

        val first = provider.getTagAlbumImages(tagId)
        assertThat(first.map { it.id }).isEqualTo(listOf("3", "2", "1"))

        // 集合扩大 → 立刻按新集合剔除
        pending = setOf("2", "3")
        val second = provider.getTagAlbumImages(tagId)
        assertThat(second.map { it.id }).isEqualTo(listOf("1"))

        // 集合清空 → 立刻恢复全量（不是构造时快照，也不是单向累积）
        pending = emptySet()
        val third = provider.getTagAlbumImages(tagId)
        assertThat(third.map { it.id }).isEqualTo(listOf("3", "2", "1"))
    }
}
