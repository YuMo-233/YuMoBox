package com.example.yumoflatimagemanager.feature.tag.manager

import com.example.yumoflatimagemanager.data.local.TagReferenceEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.data.repo.TagRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * 标签结构缓存（"秒开标签网格"）。
 *
 * 内存态结构缓存：key=tagId -> TagWithChildren。量级=标签数，有界且不随图片数增长。
 * 失效由 tagsFlow(Drop后)流驱动：任何标签增删改/引用/移动/refresh 都会让 DB 发新数据 → 自动失效，避免脏读。
 */
class TagStructureCache(
    private val tagRepo: TagRepository
) {
    private val cache = mutableMapOf<Long, TagWithChildren?>()

    /** 失效结构缓存（结构变化时整体失效，保持简单） */
    fun invalidate() {
        cache.clear()
    }

    /**
     * 为 UI 加载任意标签的 TagWithChildren（含直接引用标签与直接引用）。
     * 已做内存缓存 + 内部并行：避免每次打开网格都串行 N 次 DB 查询。
     */
    suspend fun getTagWithChildrenForUi(tagId: Long): TagWithChildren? {
        if (cache.containsKey(tagId)) {
            return cache[tagId]
        }
        val result = withContext(Dispatchers.IO) {
            coroutineScope {
                // 三个数据源并行取，显著降低单个标签的串行延迟
                val tagDeferred = async { tagRepo.getTagById(tagId) }
                val childrenDeferred = async { tagRepo.getTagsByParentId(tagId) }
                val refsDeferred = async { tagRepo.getTagReferences(tagId) }
                val tag = tagDeferred.await() ?: return@coroutineScope null
                TagWithChildren(
                    tag,
                    childrenDeferred.await(),
                    refsDeferred.await().map { ref ->
                        TagReferenceEntity(
                            parentTagId = tagId,
                            childTagId = ref.tag.id,
                            sortOrder = ref.referenceSortOrder
                        )
                    }
                )
            }
        }
        cache[tagId] = result
        return result
    }

    /**
     * 获取某父标签下「子标签网格」需要的全部卡片数据（直接子标签 + 引用标签合并去重，并补齐每个子标签的完整结构）。
     * 逐卡片交由 getTagWithChildrenForUi 的内存缓存兜底，整体用 coroutineScope 并行，标签再多也不再串行等待。
     */
    suspend fun getTagGridChildren(parentTagId: Long): List<TagWithChildren> =
        withContext(Dispatchers.IO) {
            val parent = getTagWithChildrenForUi(parentTagId) ?: return@withContext emptyList()
            val refChildren = parent.referencedTags.mapNotNull { ref ->
                getTagWithChildrenForUi(ref.childTagId)?.tag
            }
            val allChildren = (parent.children + refChildren).distinctBy { it.id }
            coroutineScope {
                allChildren.map { child ->
                    async {
                        getTagWithChildrenForUi(child.id) ?: TagWithChildren(
                            tag = child,
                            children = emptyList(),
                            referencedTags = emptyList()
                        )
                    }
                }.map { it.await() }
            }
        }
}
