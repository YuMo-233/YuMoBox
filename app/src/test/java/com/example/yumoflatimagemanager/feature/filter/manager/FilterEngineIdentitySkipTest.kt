package com.example.yumoflatimagemanager.feature.filter.manager

import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.ui.SelectionManager
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation

/**
 * 过滤性能的核心不变量：**预筛命中时，绝不进入昂贵的身份计算（哈希）**。
 *
 * 用计数替身钉死这一点——这正是"标签过滤特别慢"的根因（预筛作废 → 全库逐张算 SHA-256）。
 * 依赖 android.net.Uri，故走 Robolectric。
 */
@RunWith(RobolectricTestRunner::class)
class FilterEngineIdentitySkipTest {

    private val tagId = 1L
    private val h1 = "a".repeat(64)

    /** 标签：两张图，大小 100 / 200（身份带 size，预筛可用） */
    private fun taggedArchive(): List<TagData> = listOf(
        TagData(id = tagId, name = "t").apply {
            images = mutableMapOf(
                h1 to TagData.ImageIdentity(uri = "content://media/1", size = 100L),
                "b".repeat(64) to TagData.ImageIdentity(uri = "content://media/2", size = 200L)
            )
        }
    )

    private fun image(id: String, size: Long, cloud: Boolean = false) = ImageItem(
        id = id,
        uri = if (cloud) com.example.yumoflatimagemanager.data.CloudUri.of(id)
        else android.net.Uri.parse("content://media/$id"),
        albumId = "相册",
        size = size,
        cloudState = if (cloud) CloudState.CLOUD_ONLY else CloudState.LOCAL,
        remoteId = if (cloud) id else null
    )

    /**
     * 构造 FilterEngine：仓库用 Proxy 只回答过滤真正用到的方法（allTagDataSnapshot /
     * getDescendantTagIds / getMediaPathsByAnyTag / getAllTaggedMediaPaths / writeTagData），
     * 其余返回默认值；identityProvider 注入计数替身。
     */
    private fun buildEngine(
        tags: List<TagData>,
        identityCalls: AtomicInteger,
        onWrite: (TagData) -> Unit = {},
        peek: (ImageItem) -> String? = { null }
    ): FilterEngine {
        val repo = Proxy.newProxyInstance(
            TagRepository::class.java.classLoader,
            arrayOf(TagRepository::class.java)
        ) { _, method, args ->
            when (method.name) {
                "allTagDataSnapshot" -> tags
                "getAllTagData" -> tags
                "getDescendantTagIds" -> emptyList<Long>()
                "getMediaPathsByAnyTag" -> tags.flatMap { it.allAddresses() }
                "getAllTaggedMediaPaths" -> tags.flatMap { it.allAddresses() }
                "writeTagData" -> { onWrite(args!![0] as TagData); Unit }
                else -> defaultValue(method.returnType, method.name)
            }
        } as TagRepository

        val selection = Proxy.newProxyInstance(
            SelectionManager::class.java.classLoader,
            arrayOf(SelectionManager::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "isSelectionMode" -> false
                else -> defaultValue(method.returnType, method.name)
            }
        } as SelectionManager

        return FilterEngine(
            context = org.robolectric.RuntimeEnvironment.getApplication(),
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            tagRepo = repo,
            selectionManager = selection,
            imagesProvider = { emptyList() },
            activeFilterIdsProvider = { emptySet() },
            excludedIdsProvider = { emptySet() },
            reconcilerMediaProvider = { emptyList() },
            currentResultProvider = { emptyList() },
            onResult = {},
            onFilteringChanged = {},
            identityProvider = { image ->
                identityCalls.incrementAndGet()
                null // 计数替身：真正算哈希在测试里不重要
            },
            identityPeek = peek
        )
    }

    @Test
    fun `预筛命中非成员时不触发任何身份计算`() = runTest {
        val calls = AtomicInteger(0)
        val engine = buildEngine(taggedArchive(), calls)
        // 100 张成员之外的图，大小都不在候选集（100/200）里
        val outsiders = (0 until 100).map { image("x$it", 1000L + it) }
        val (result, stats) = engine.computeForTest(outsiders, filters = setOf(tagId))

        assertThat(result).isEmpty()
        assertThat(stats.prefilterSkipped).isEqualTo(100)
        // 关键断言：一次哈希都不算
        assertThat(calls.get()).isEqualTo(0)
        assertThat(stats.identityComputed).isEqualTo(0)
    }

    @Test
    fun `档案大小坏掉但缓存已知哈希的成员不被预筛误踢`() = runTest {
        val calls = AtomicInteger(0)
        // 档案记 h1 大小=100，但实际文件大小=999（被改写）；地址在档案里
        // 地址未命中由 size 不同触发 → SIZE_MISMATCH 走身份；此处构造"地址失配 + 大小坏"由 peek 兜住
        val tags = taggedArchive()
        val engine = buildEngine(tags, calls, peek = { im -> if (im.id == "member") h1 else null })
        // 该图地址不在档案、大小 999 不在候选集（100/200）→ 本会被预筛踢掉
        val member = image("member", 999L)
        val (_, stats) = engine.computeForTest(listOf(member), filters = setOf(tagId))

        // peek 命中 h1 → 不预筛，进身份计算（计数替身返回 null → 判否，但没被预筛误踢）
        assertThat(stats.prefilterSkipped).isEqualTo(0)
        assertThat(calls.get()).isEqualTo(1)
    }

    @Test
    fun `数据完整时二次过滤零回填`() = runTest {
        val calls = AtomicInteger(0)
        val writes = mutableListOf<TagData>()
        val tags = taggedArchive()
        val engine = buildEngine(tags, calls, onWrite = { writes.add(it) })
        // 成员图：地址命中 + 大小一致 → CONFIRMED 快车道，不算哈希、不改档案
        val member = image("1", 100L) // uri content://media/1 与档案逐字一致
        val (result, stats) = engine.computeForTest(listOf(member), filters = setOf(tagId))

        assertThat(result.map { it.id }).containsExactly("1")
        assertThat(calls.get()).isEqualTo(0)     // 地址+大小命中，零哈希
        assertThat(stats.backfilled).isEqualTo(0) // 数据完整，零回填
        assertThat(writes).isEmpty()              // 零写盘
    }

    private fun defaultValue(type: Class<*>, name: String): Any? = when {
        type == Boolean::class.javaPrimitiveType -> false
        type == Int::class.javaPrimitiveType -> 0
        type == Long::class.javaPrimitiveType -> 0L
        type == java.io.File::class.java -> java.io.File("/tmp/$name")
        kotlinx.coroutines.flow.SharedFlow::class.java.isAssignableFrom(type) ->
            kotlinx.coroutines.flow.emptyFlow<Unit>()
        kotlinx.coroutines.flow.Flow::class.java.isAssignableFrom(type) ->
            kotlinx.coroutines.flow.emptyFlow<Unit>()
        type == List::class.java || type == java.util.List::class.java -> emptyList<Any>()
        type == Set::class.java -> emptySet<Any>()
        else -> null
    }
}
