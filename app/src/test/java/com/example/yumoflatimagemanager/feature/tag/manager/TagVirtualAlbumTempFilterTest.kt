package com.example.yumoflatimagemanager.feature.tag.manager

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.feature.filter.manager.FilterEngine
import com.example.yumoflatimagemanager.feature.tag.state.TagState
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
 * 标签虚拟相册内的**临时标签选择**：抽屉里的勾选/排除只改内存里的临时集合，退出即清空，
 * 既不写外部 activeTagFilterIds/excludedTagIds，也不落盘。真正驱动过滤的那条读路径
 * （TagAlbumProvider.getTagAlbumImages 取「临时集合 ∪ 相册自身 tagId」的交集）一起锁住。
 *
 * 覆盖两件事：
 * 1. 虚拟相册内启用标签**真的过滤**（走 provider 的交集取图，不是只测集合数据结构）；
 * 2. 临时集合与外部集合**互不影响**（打开复制一份、中途改动不回流、退出清空只清临时）。
 */
@RunWith(RobolectricTestRunner::class)
class TagVirtualAlbumTempFilterTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    // 相册自身的标签
    private val albumTagId = 7L
    // 临时选择里会额外启用的标签
    private val extraTagId = 8L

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
        uri = android.net.Uri.parse("content://media/" + id),
        albumId = "相册",
        name = id + ".jpg",
        modifyTime = modifyTime,
        size = size
    )

    /** 标签 7 覆盖三张图，标签 8 只覆盖 1、2 → 交集口径下「7 ∩ 8」= 1、2。 */
    private fun archive(): List<TagData> = listOf(
        TagData(id = albumTagId, name = "标签7").apply {
            images = mutableMapOf(
                "a".repeat(64) to TagData.ImageIdentity(uri = "content://media/1", size = 100L),
                "b".repeat(64) to TagData.ImageIdentity(uri = "content://media/2", size = 200L),
                "c".repeat(64) to TagData.ImageIdentity(uri = "content://media/3", size = 300L)
            )
        },
        TagData(id = extraTagId, name = "标签8").apply {
            images = mutableMapOf(
                "d".repeat(64) to TagData.ImageIdentity(uri = "content://media/1", size = 100L),
                "e".repeat(64) to TagData.ImageIdentity(uri = "content://media/2", size = 200L)
            )
        }
    )

    private fun buildFilterEngine(tags: List<TagData>): FilterEngine {
        val repo = Proxy.newProxyInstance(
            TagRepository::class.java.classLoader,
            arrayOf(TagRepository::class.java)
        ) { _, method, args ->
            when (method.name) {
                "allTagDataSnapshot" -> tags
                "getAllTagData" -> tags
                "getDescendantTagIds" -> emptyList<Long>()
                "getMediaPathsByAnyTag" -> {
                    // 关键：按传入的 tag id 集合只返回这些标签的路径（否则交集退化成全量）
                    val ids = (args?.getOrNull(0) as? List<Long>) ?: emptyList()
                    tags.filter { it.id in ids }.flatMap { it.allAddresses() }
                }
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
     * 构造 provider：真 FilterEngine + 真 MediaContentManager（灌入三张图）；
     * 虚拟相册临时集合用可变闭包现场读取，模拟抽屉里勾选/取消。
     */
    private fun buildProvider(
        pending: () -> Set<String> = { emptySet() },
        virtualActive: () -> Set<Long> = { emptySet() },
        virtualExcluded: () -> Set<Long> = { emptySet() }
    ): TagAlbumProvider {
        val tags = archive()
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
        ) { _, method, args ->
            when (method.name) {
                "allTagDataSnapshot" -> tags
                "getAllTagData" -> tags
                "getDescendantTagIds" -> emptyList<Long>()
                "getMediaPathsByAnyTag" -> {
                    val ids = (args?.getOrNull(0) as? List<Long>) ?: emptyList()
                    tags.filter { it.id in ids }.flatMap { it.allAddresses() }
                }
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
            onImagesChanged = {},
            onUpdateGridColumnCount = {},
            pendingOperationImageIdsProvider = pending,
            virtualAlbumActiveTagIdsProvider = virtualActive,
            virtualAlbumExcludedTagIdsProvider = virtualExcluded
        )
    }

    // ==================== ① 虚拟相册内启用标签真的过滤（走 provider 交集取图） ====================

    @Test
    fun `虚拟相册内启用标签后按交集取图`() = runBlocking {
        // 相册自身 7 → 全量 3 张
        val base = buildProvider().getTagAlbumImages(albumTagId)
        assertThat(base.map { it.id }).isEqualTo(listOf("3", "2", "1"))

        // 再启用标签 8 → 交集 7∩8 = 1、2
        val filtered = buildProvider(
            virtualActive = { setOf(extraTagId) }
        ).getTagAlbumImages(albumTagId)
        assertThat(filtered.map { it.id }).containsExactly("2", "1")
    }

    @Test
    fun `临时集合变化后再次取图反映最新选择`() = runBlocking {
        var virtualActive: Set<Long> = setOf(extraTagId)
        val provider = buildProvider(virtualActive = { virtualActive })

        // 临时启用 8 → 1、2
        assertThat(provider.getTagAlbumImages(albumTagId).map { it.id }).containsExactly("2", "1")

        // 临时清空 → 退化为只看相册自身 7，恢复全量
        virtualActive = emptySet()
        assertThat(provider.getTagAlbumImages(albumTagId).map { it.id })
            .containsExactly("3", "2", "1")

        // 临时再加 7 自己 → 仍是全量（7 ∩ 7 = 7）
        virtualActive = setOf(albumTagId)
        assertThat(provider.getTagAlbumImages(albumTagId).map { it.id })
            .containsExactly("3", "2", "1")
    }

    // ==================== ② 临时集合与外部集合互不影响（清空/不回写） ====================

    private fun newState(): TagState = TagState()

    @Test
    fun `打开虚拟相册时临时集合复制一份外部当前选择`() {
        val state = newState()
        state.addActiveTagFilterId(albumTagId)

        state.beginVirtualAlbumTagSelection()

        assertThat(state.virtualAlbumActiveTagFilterIds).containsExactly(albumTagId)
        assertThat(state.virtualAlbumExcludedTagIds).isEmpty()
        assertThat(state.activeTagFilterIds).containsExactly(albumTagId) // 外部原样
    }

    @Test
    fun `虚拟相册内勾选只改临时集合不回写外部`() {
        val state = newState()
        state.addActiveTagFilterId(albumTagId)
        state.beginVirtualAlbumTagSelection()

        state.toggleVirtualAlbumTagFilter(extraTagId)

        assertThat(state.virtualAlbumActiveTagFilterIds).containsExactly(albumTagId, extraTagId)
        assertThat(state.activeTagFilterIds).containsExactly(albumTagId) // 外部仍是 7，没被带进 8
    }

    @Test
    fun `退出虚拟相册清空临时集合外部集合不动`() {
        val state = newState()
        state.addActiveTagFilterId(albumTagId)
        state.beginVirtualAlbumTagSelection()
        state.toggleVirtualAlbumTagFilter(extraTagId)

        state.clearVirtualAlbumTagSelection()

        assertThat(state.virtualAlbumActiveTagFilterIds).isEmpty()
        assertThat(state.virtualAlbumExcludedTagIds).isEmpty()
        assertThat(state.activeTagFilterIds).containsExactly(albumTagId) // 外部选择完好保留
    }

    @Test
    fun `抽屉重置只清临时集合不动外部`() {
        val state = newState()
        state.addActiveTagFilterId(albumTagId)
        state.beginVirtualAlbumTagSelection()
        state.toggleVirtualAlbumTagFilter(extraTagId)

        state.clearVirtualAlbumTagFilters()

        assertThat(state.virtualAlbumActiveTagFilterIds).isEmpty()
        assertThat(state.activeTagFilterIds).containsExactly(albumTagId)
    }

    @Test
    fun `虚拟相册内排除某标签优先于激活且只改临时集合`() {
        val state = newState()
        state.addActiveTagFilterId(albumTagId)
        state.beginVirtualAlbumTagSelection()

        state.toggleVirtualAlbumTagExclusion(albumTagId)

        assertThat(state.virtualAlbumExcludedTagIds).containsExactly(albumTagId)
        assertThat(state.virtualAlbumActiveTagFilterIds).isEmpty() // 排除即取消激活
        assertThat(state.activeTagFilterIds).containsExactly(albumTagId) // 外部不受影响
    }
}