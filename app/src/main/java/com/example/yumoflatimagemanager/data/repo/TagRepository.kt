package com.example.yumoflatimagemanager.data.repo

import com.example.yumoflatimagemanager.data.local.MediaTagCrossRef
import com.example.yumoflatimagemanager.data.local.TagDao
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.data.local.TagStatistics
import com.example.yumoflatimagemanager.data.local.TagReferenceEntity
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.model.TagFileManager
import com.example.yumoflatimagemanager.data.cache.ImageHashCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.withContext
import java.util.ArrayDeque

/**
 * 标签及其引用关系排序值的数据?
 */
data class TagWithReferenceOrder(
    val tag: TagEntity,
    val referenceSortOrder: Int
)

interface TagRepository {
	fun observeRootTags(): Flow<List<TagWithChildren>>
	fun getAllTags(): Flow<List<TagEntity>>
	suspend fun getAllTagsList(): List<TagEntity>
	suspend fun createTag(name: String, parentId: Long? = null): Long
	suspend fun renameTag(id: Long, newName: String, parentId: Long? = null)
	suspend fun deleteTag(id: Long)
	suspend fun addTagToMedia(mediaPath: String, tagId: Long): Boolean
	suspend fun removeTagFromMedia(mediaPath: String, tagId: Long)
	suspend fun removeAllTagsFromMedia(mediaPath: String)
	
	/**
	 * 从所有标签中移除指定内容哈希（已知哈希的直接解绑，不重新计算）
	 * 用于标签回收站：删除档案超时且图片确认不存在时，按哈希将图片从各标签解绑
	 */
	suspend fun removeHashFromAllTags(hash: String)
	suspend fun updateMediaPath(oldPath: String, newPath: String)
	suspend fun isMediaTagged(mediaPath: String, tagId: Long): Boolean
	suspend fun areAllMediaTagged(mediaPaths: List<String>, tagId: Long): Boolean
	suspend fun getMediaPathsByAnyTag(tagIds: List<Long>): List<String>
	suspend fun updateTagParent(tagId: Long, newParentId: Long?)
	suspend fun updateTagSort(tagId: Long, sortOrder: Int)
	suspend fun updateReferencedGroupSortOrder(tagId: Long, sortOrder: Int)
	suspend fun updateNormalGroupSortOrder(tagId: Long, sortOrder: Int)
	suspend fun getDescendantTagIds(tagId: Long): List<Long>
	suspend fun getAllTaggedMediaPaths(): List<String>
	
	// === SHA-256 哈希匹配相关方法 ===
	/**
	 * 通过哈希值获取图片路?
	 * @param tagIds 标签 ID 列表
	 * @return 匹配的图片路径列?
	 */
	suspend fun getImagePathsByHashes(tagIds: List<Long>): List<String>
	
	/**
	 * 添加哈希到标?
	 * @param imageHash 图片 SHA-256 哈希?
	 * @param tagId 标签 ID
	 */
	suspend fun addHashToTag(imageHash: String, tagId: Long)
	
	/**
	 * 从标签移除哈?
	 * @param imageHash 图片 SHA-256 哈希?
	 * @param tagId 标签 ID
	 */
	suspend fun removeHashFromTag(imageHash: String, tagId: Long)
	
	/**
	 * 检查图片是否被标签（通过哈希?
	 * @param imageHash 图片 SHA-256 哈希?
	 * @param tagId 标签 ID
	 * @return 是否被标?
	 */
	suspend fun isImageTagged(imageHash: String, tagId: Long): Boolean
	
	// 新的标签功能
	suspend fun toggleTagExpanded(tagId: Long, isExpanded: Boolean)
	suspend fun addTagReference(parentTagId: Long, childTagId: Long): Boolean
	suspend fun removeTagReference(parentTagId: Long, childTagId: Long)
	suspend fun getTagReferences(parentTagId: Long): List<TagWithReferenceOrder>
	suspend fun getTagReferencesByChildId(childTagId: Long): List<TagReferenceEntity>
	suspend fun getTagStatistics(tagId: Long): TagStatistics
	suspend fun updateTagImageCount(tagId: Long)
	suspend fun getAllReferencedTagIds(tagId: Long): List<Long>
	suspend fun getTagById(tagId: Long): TagEntity?
	suspend fun getParentTagIds(tagId: Long): List<Long>
	suspend fun getTagsByParentId(parentId: Long): List<TagEntity>
	suspend fun updateTagReferenceSort(parentTagId: Long, childTagId: Long, sortOrder: Int)
	suspend fun checkAndFixSortOrderDuplicates(parentTagId: Long)
	suspend fun moveChildTag(parentTagId: Long, fromIndex: Int, toIndex: Int)
	suspend fun refreshTags()
}

/**
 * 基于数据库的TagRepository实现
 */
class TagRepositoryImpl(private val dao: TagDao) : TagRepository {
	override fun observeRootTags(): Flow<List<TagWithChildren>> = dao.observeRootTags()
	override fun getAllTags(): Flow<List<TagEntity>> = dao.getAllTags()
	override suspend fun getAllTagsList(): List<TagEntity> = dao.getAllTagsList()
	override suspend fun createTag(name: String, parentId: Long?): Long =
		dao.insertTag(TagEntity(name = name, parentId = parentId))
	override suspend fun renameTag(id: Long, newName: String, parentId: Long?) {
		// 先获取现有标签的完整信息，保持排序值不?
		val existingTag = dao.getTagById(id)
		if (existingTag != null) {
			dao.updateTag(existingTag.copy(name = newName, parentId = parentId))
		}
	}
	override suspend fun deleteTag(id: Long) {
		// 1. 删除标签与图片的所有关?
		dao.deleteAllMediaFromTag(id)
		
		// 2. 删除该标签的所有引用关系（作为父标签）
		val childReferences = dao.getTagReferencesByParentId(id)
		childReferences.forEach { ref ->
			dao.deleteTagReference(ref)
		}
		
		// 3. 删除该标签的所有被引用关系（作为引用标签）
		val parentReferences = dao.getTagReferencesByChildId(id)
		parentReferences.forEach { ref ->
			dao.deleteTagReference(ref)
		}
		
		// 4. 处理引用标签：将引用标签的父级设为null
		val childTags = dao.getTagsByParentId(id)
		childTags.forEach { childTag ->
			dao.updateParent(childTag.id, null)
		}
		
		// 5. 最后删除标签本?
		dao.deleteTagById(id)
	}
	override suspend fun addTagToMedia(mediaPath: String, tagId: Long): Boolean {
		if (dao.isMediaTagged(mediaPath, tagId)) return false
		dao.addMediaTagCrossRef(MediaTagCrossRef(mediaPath, tagId))
		return true
	}
	override suspend fun removeTagFromMedia(mediaPath: String, tagId: Long) =
		dao.removeMediaTag(mediaPath, tagId)
	override suspend fun removeAllTagsFromMedia(mediaPath: String) =
		dao.deleteAllTagsFromMedia(mediaPath)
	override suspend fun removeHashFromAllTags(hash: String) {
		// DB 版标签关联以路径为维度，无内容哈希概念；标签实体的权威数据在文件版，
		// 该实现为空操作（MainViewModel 实际使用 FileTagRepositoryImpl）
	}
	override suspend fun updateMediaPath(oldPath: String, newPath: String) =
		dao.updateMediaPath(oldPath, newPath)
	override suspend fun isMediaTagged(mediaPath: String, tagId: Long): Boolean =
		dao.isMediaTagged(mediaPath, tagId)
	override suspend fun areAllMediaTagged(mediaPaths: List<String>, tagId: Long): Boolean {
		if (mediaPaths.isEmpty()) return false
		val count = dao.countMediaWithTag(mediaPaths, tagId)
		return count == mediaPaths.size
	}

	override suspend fun getMediaPathsByAnyTag(tagIds: List<Long>): List<String> =
		if (tagIds.isEmpty()) emptyList() else dao.getMediaPathsByAnyTag(tagIds)

	override suspend fun updateTagParent(tagId: Long, newParentId: Long?) = dao.updateParent(tagId, newParentId)

	override suspend fun updateTagSort(tagId: Long, sortOrder: Int) = dao.updateSortOrder(tagId, sortOrder)
	
	override suspend fun updateReferencedGroupSortOrder(tagId: Long, sortOrder: Int) =
		dao.updateReferencedGroupSortOrder(tagId, sortOrder)
	
	override suspend fun updateNormalGroupSortOrder(tagId: Long, sortOrder: Int) =
		dao.updateNormalGroupSortOrder(tagId, sortOrder)

	// 递归获取所有子孙标签id（包括引用的标签?
	override suspend fun getDescendantTagIds(tagId: Long): List<Long> {
		val result = mutableSetOf<Long>()
		val visited = mutableSetOf<Long>()
		val queue = ArrayDeque<Long>()
		
		queue.add(tagId)
		visited.add(tagId)
		result.add(tagId)
		
		while (queue.isNotEmpty() && result.size < 1000) {
			val current = queue.removeFirst()
			
			// 获取子标签（通过parentId?
			val children = dao.getChildrenIds(current)
			for (child in children) {
				if (child !in visited) {
					result.add(child)
					visited.add(child)
					queue.add(child)
				}
			}
			
			// 获取引用标签（通过tag_references?
			val references = dao.getTagReferencesByParentId(current)
			for (ref in references) {
				if (ref.childTagId !in visited) {
					result.add(ref.childTagId)
					visited.add(ref.childTagId)
					queue.add(ref.childTagId)
				}
			}
		}
		
		return result.toList()
	}
	
	// 获取所有被引用的标签ID（使用应用层循环检测）
	override suspend fun getAllReferencedTagIds(tagId: Long): List<Long> {
		val result = mutableSetOf<Long>()
		val visited = mutableSetOf<Long>()
		val queue = ArrayDeque<Long>()
		
		queue.add(tagId)
		visited.add(tagId)
		
		while (queue.isNotEmpty() && result.size < 1000) {
			val current = queue.removeFirst()
			
			// 获取子标签（通过parentId?
			val children = dao.getChildrenIds(current)
			for (child in children) {
				if (child !in visited) {
					result.add(child)
					visited.add(child)
					queue.add(child)
				}
			}
			
			// 获取引用标签（通过tag_references?
			val references = dao.getTagReferencesByParentId(current)
			for (ref in references) {
				if (ref.childTagId !in visited) {
					result.add(ref.childTagId)
					visited.add(ref.childTagId)
					queue.add(ref.childTagId)
				}
			}
		}
		
		// 返回包括原始标签在内的所有相关标签ID
		return if (result.isEmpty()) {
			listOf(tagId) // 如果没有引用关系，至少返回原始标签本?
		} else {
			result.toList()
		}
	}

	// 获取所有已打标签的媒体路径，用于计算未分类图片
	override suspend fun getAllTaggedMediaPaths(): List<String> {
		return dao.getAllTaggedMediaPaths()
	}
	
	// 切换标签展开状?
	override suspend fun toggleTagExpanded(tagId: Long, isExpanded: Boolean) {
		dao.updateTagExpandedState(tagId, isExpanded)
	}
	
	// 添加标签引用（支持多对多关系?
	override suspend fun addTagReference(parentTagId: Long, childTagId: Long): Boolean {
		// 检查是否已存在
		val existing = dao.getTagReferencesByParentId(parentTagId)
		if (existing.any { it.childTagId == childTagId }) {
			return true // 已存在，返回成功
		}
		
		dao.insertTagReference(TagReferenceEntity(parentTagId, childTagId))
		return true
	}
	
	// 移除标签引用
	override suspend fun removeTagReference(parentTagId: Long, childTagId: Long) {
		dao.deleteTagReferenceByIds(parentTagId, childTagId)
	}
	
	// 获取标签的引用标签（包含引用关系的排序值）
	override suspend fun getTagReferences(parentTagId: Long): List<TagWithReferenceOrder> {
		val references = dao.getTagReferencesByParentId(parentTagId)
		return references.mapNotNull { ref ->
			dao.getTagById(ref.childTagId)?.let { tag ->
				TagWithReferenceOrder(tag, ref.sortOrder)
			}
		}
	}
	
	// 获取某个标签的所有父引用
	override suspend fun getTagReferencesByChildId(childTagId: Long): List<TagReferenceEntity> {
		return dao.getTagReferencesByChildId(childTagId)
	}
	
	// 获取标签的所有父标签和祖宗标签（使用应用层循环检测）
	override suspend fun getParentTagIds(tagId: Long): List<Long> {
		val result = mutableListOf<Long>()
		val visited = mutableSetOf<Long>()
		val queue = ArrayDeque<Long>()
		
		queue.add(tagId)
		visited.add(tagId)
		
		while (queue.isNotEmpty() && result.size < 1000) {
			val current = queue.removeFirst()
			
			// 获取直接引用当前标签的父标签
			val parentReferences = dao.getTagReferencesByChildId(current)
			for (ref in parentReferences) {
				if (ref.parentTagId !in visited) {
					result.add(ref.parentTagId)
					visited.add(ref.parentTagId)
					queue.add(ref.parentTagId)
				}
			}
			
			// 获取通过层级关系（parentId）的父标?
			val tag = dao.getTagById(current)
			if (tag?.parentId != null && tag.parentId !in visited) {
				result.add(tag.parentId)
				visited.add(tag.parentId)
				queue.add(tag.parentId)
			}
		}
		
		return result.distinct()
	}
	
	// 获取标签统计信息
	override suspend fun getTagStatistics(tagId: Long): TagStatistics {
		val directCount = dao.getDirectImageCount(tagId)
		val referencedCount = dao.getTagReferencedCount(tagId)
		val descendantIds = getDescendantTagIds(tagId)
		
		// 计算总图片数量（去重? 包括标签自身和所有后?
		val allMediaPaths = mutableSetOf<String>()
		
		// 添加所有相关标签的媒体路径（包括原始标签和后代?
		for (tagIdToProcess in descendantIds) {
			val mediaPaths = dao.getMediaPathsByTagId(tagIdToProcess).map { it.mediaPath }
			allMediaPaths.addAll(mediaPaths)
		}
		
		return TagStatistics(
			tagId = tagId,
			directImageCount = directCount,
			totalImageCount = allMediaPaths.size,
			referencedCount = referencedCount
		)
	}
	
	// 更新标签图片计数
	override suspend fun updateTagImageCount(tagId: Long) {
		val statistics = getTagStatistics(tagId)
		dao.updateTagImageCount(tagId, statistics.totalImageCount)
	}
	
	// 根据ID获取标签
	override suspend fun getTagById(tagId: Long): TagEntity? {
		return dao.getTagById(tagId)
	}
	
	// 根据父标签ID获取引用标签列表
	override suspend fun getTagsByParentId(parentId: Long): List<TagEntity> {
		return dao.getTagsByParentId(parentId)
	}
	
	override suspend fun updateTagReferenceSort(parentTagId: Long, childTagId: Long, sortOrder: Int) {
		println("DEBUG [TagRepository]: 更新引用关系排序 - 父标签ID=$parentTagId, 子标签ID=$childTagId, 新排序?$sortOrder")
		dao.updateTagReferenceSort(parentTagId, childTagId, sortOrder)
		println("DEBUG [TagRepository]: 引用关系排序更新完成")
	}
	
	override suspend fun checkAndFixSortOrderDuplicates(parentTagId: Long) {
		val referencedTags = dao.getTagReferencesByParentId(parentTagId).sortedBy { it.sortOrder }
		
		// 检查是否有重复的排序?
		val sortOrders = referencedTags.map { it.sortOrder }
		val hasDuplicates = sortOrders.size != sortOrders.distinct().size
		
		if (hasDuplicates) {
			println("DEBUG: 发现排序值重复，开始修?..")
			// 重新分配排序?
			referencedTags.forEachIndexed { index, refTag ->
				val newSortOrder = (index + 1) * 1000
				dao.updateTagReferenceSort(parentTagId, refTag.childTagId, newSortOrder)
				println("DEBUG: 修复引用标签排序值为 $newSortOrder")
			}
		}
	}
	
	override suspend fun moveChildTag(parentTagId: Long, fromIndex: Int, toIndex: Int) {
		val references = dao.getTagReferencesByParentId(parentTagId).sortedBy { it.sortOrder }
		if (fromIndex < 0 || fromIndex >= references.size || toIndex < 0 || toIndex >= references.size) {
			return
		}
		
		// 重新排列引用关系
		val mutableRefs = references.toMutableList()
		val movedRef = mutableRefs.removeAt(fromIndex)
		mutableRefs.add(toIndex, movedRef)
		
		// 更新排序?
		mutableRefs.forEachIndexed { index, ref ->
			val newSortOrder = (index + 1) * 1000
			dao.updateTagReferenceSort(parentTagId, ref.childTagId, newSortOrder)
		}
	}
	
	override suspend fun refreshTags() {
		// 刷新标签数据，可以在这里添加缓存清理等逻辑
		println("DEBUG: 刷新标签数据")
	}
	
	// ==================== SHA-256 哈希匹配相关方法实现 ====================
	
	override suspend fun getImagePathsByHashes(tagIds: List<Long>): List<String> {
		// 基于数据库的实现暂不支持哈希匹配，返回空列表
		return emptyList()
	}
	
	override suspend fun addHashToTag(imageHash: String, tagId: Long) {
		// 基于数据库的实现暂不支持哈希匹配
	}
	
	override suspend fun removeHashFromTag(imageHash: String, tagId: Long) {
		// 基于数据库的实现暂不支持哈希匹配
	}
	
	override suspend fun isImageTagged(imageHash: String, tagId: Long): Boolean {
		// 基于数据库的实现暂不支持哈希匹配
		return false
	}
}

/**
 * 基于文件存储的TagRepository实现
 */
class FileTagRepositoryImpl(
    private val dao: TagDao,
    private val context: android.content.Context
) : TagRepository {
    
    // 计数器，用于生成新标签ID
    private var tagIdCounter: Long = 0L
    
    override fun observeRootTags(): Flow<List<TagWithChildren>> = flow {
        // 初始获取一次标签数?
        emit(getRootTagsWithChildren())
        
        // 监听标签变化通知，每次变化时重新获取数据
        TagFileManager.tagChanges.collect {
            emit(getRootTagsWithChildren())
        }
    }.flowOn(Dispatchers.IO)
    
    /**
     * 获取根标签及其子标签数据
     */
    private fun getRootTagsWithChildren(): List<TagWithChildren> {
        val allTags = TagFileManager.getAllTags()
        
        // 创建标签ID到标签数据的映射，用于快速查?
        val tagMap = allTags.associateBy { it.id }
        
        // 筛选根标签并按排序字段排序（与DAO查询逻辑一致）
        val rootTags = allTags.filter { it.parentId == null }
            .sortedWith(compareBy(
                // 首先按排序值排序：有引用组排序值优先，否则使用普通组排序?1000000
                { tagData ->
                    if (tagData.referencedGroupSortOrder > 0) {
                        tagData.referencedGroupSortOrder
                    } else {
                        tagData.normalGroupSortOrder + 1000000
                    }
                },
                // 然后按名称排?
                { tagData -> tagData.name }
            ))
        
        // 将文件存储的TagData转换为数据库模型的TagWithChildren
        return rootTags.mapNotNull { tagData ->
            val tagEntity = tagData.toTagEntity()
            
            // 使用标签映射快速查找子标签
            val children = allTags.filter { it.parentId == tagData.id }
                .map { it.toTagEntity() }
            
            // 创建引用标签实体
            val referencedTags = tagData.referencedTags.map { ref ->
                TagReferenceEntity(
                    parentTagId = tagData.id,
                    childTagId = ref.childTagId,
                    sortOrder = ref.sortOrder
                )
            }
            
            TagWithChildren(tagEntity, children, referencedTags)
        }
    }
    
    override fun getAllTags(): Flow<List<TagEntity>> = flow {
        // 初始获取一次标签数?
        emit(getAllTagsList())
        
        // 监听标签变化通知，每次变化时重新获取数据
        TagFileManager.tagChanges.collect {
            emit(getAllTagsList())
        }
    }.flowOn(Dispatchers.IO)
    
    override suspend fun getAllTagsList(): List<TagEntity> = withContext(Dispatchers.IO) {
        TagFileManager.getAllTags().map { it.toTagEntity() }
    }
    
    override suspend fun createTag(name: String, parentId: Long?): Long = withContext(Dispatchers.IO) {
        // 获取所有标签，找到最大ID
        val allTags = TagFileManager.getAllTags()
        tagIdCounter = allTags.maxByOrNull { it.id }?.id?.plus(1) ?: 1L
        
        val newTagData = TagData(
            id = tagIdCounter,
            name = name,
            parentId = parentId
        )
        
        TagFileManager.writeTag(newTagData)
        tagIdCounter
    }
    
    override suspend fun renameTag(id: Long, newName: String, parentId: Long?) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(id)
        if (tagData != null) {
            tagData.name = newName
            tagData.parentId = parentId
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun deleteTag(id: Long) {
        withContext(Dispatchers.IO) {
            // 1. 获取所有标?
            val allTags = TagFileManager.getAllTags()
            
            // 2. 遍历所有标签，更新引用关系
            for (tagData in allTags) {
                var isModified = false
                
                // 2.1 删除该标签的所有引用关系（作为父标签）
                val initialReferencedTagsSize = tagData.referencedTags.size
                tagData.referencedTags.removeIf { it.childTagId == id }
                if (tagData.referencedTags.size != initialReferencedTagsSize) {
                    isModified = true
                }
                
                // 2.2 删除该标签的所有被引用关系（作为引用标签）
                val initialParentReferencesSize = tagData.parentReferences.size
                tagData.parentReferences.removeIf { it.parentTagId == id }
                if (tagData.parentReferences.size != initialParentReferencesSize) {
                    isModified = true
                }
                
                // 2.3 处理子标签：将子标签的父级设为null
                if (tagData.parentId == id) {
                    tagData.parentId = null
                    isModified = true
                }
                
                // 2.4 只有在标签数据发生变化时才更新文?
                if (isModified) {
                    TagFileManager.writeTag(tagData)
                }
            }
            
            // 3. 最后删除标签本?
            TagFileManager.deleteTag(id)
        }
    }
    
    override suspend fun addTagToMedia(mediaPath: String, tagId: Long): Boolean = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData == null) return@withContext false
        var added = false
        
        // 新逻辑：使用哈希匹配而不是路?
        try {
            // 1. 计算图片?SHA-256 哈希?
        // 将 mediaPath 解析为 Uri
        val uri = try {
            android.net.Uri.parse(mediaPath)
        } catch (e: Exception) {
            android.util.Log.e("TagRepository", "解析 URI 失败：$mediaPath", e)
            return@withContext false
        }
        
            var hash = ImageHashCache.getOrComputeHash(context, uri)
            if (hash == null) {
                // 视频算不出像素哈希：改用"封面帧 dHash"作为内容身份（见 ADR 0006）
                hash = com.example.yumoflatimagemanager.utils.VideoIdentityUtils.computeFrameDHash(context, uri)
            }
            
            if (hash != null) {
                // 2. 添加哈希到标?
                if (!tagData.imageHashes.contains(hash)) {
                    // 记录身份 + 地址（按形态入槽）+ 文件大小；大小用于日后地址校验与按大小找回
                    val size = com.example.yumoflatimagemanager.utils.MediaAddressUtils.fileSizeOf(context, uri)
                    tagData.addImageHash(hash, mediaPath, if (size > 0) size else null)
                    // 双地址写入：公开态下顺手记下文件路径槽，进安全模式后可零成本命中
                    com.example.yumoflatimagemanager.utils.MediaAddressUtils.resolveFilePath(context, uri)
                        ?.let { tagData.recordAddress(hash, it) }
                    TagFileManager.writeTag(tagData)
                    added = true
                    android.util.Log.d("TagRepository", "成功添加哈希到标签：tagId=$tagId, hash=${hash.take(16)}...")
                } else {
                    android.util.Log.d("TagRepository", "哈希已存在于标签：tagId=$tagId")
                }
            } else {
                // 哈希计算失败，回退到旧方法（向后兼容）
                android.util.Log.w("TagRepository", "哈希计算失败，回退到路径匹配：mediaPath=$mediaPath")
                @Suppress("DEPRECATION", "kotlin:S1874")
                if (!tagData.mediaPaths.contains(mediaPath)) {
                    tagData.mediaPaths.add(mediaPath)
                    tagData.directImageCount = tagData.mediaPaths.size
                    TagFileManager.writeTag(tagData)
                    added = true
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("TagRepository", "添加标签失败：mediaPath=$mediaPath, tagId=$tagId", e)
            // 异常情况下回退到旧方法
            @Suppress("DEPRECATION", "kotlin:S1874")
            if (!tagData.mediaPaths.contains(mediaPath)) {
                tagData.mediaPaths.add(mediaPath)
                tagData.directImageCount = tagData.mediaPaths.size
                TagFileManager.writeTag(tagData)
                added = true
            }
        }
        return@withContext added
    }
    
    override suspend fun removeTagFromMedia(mediaPath: String, tagId: Long) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData == null) return@withContext
        
        // 新逻辑：使用哈希匹配而不是路?
        try {
            // 1. 计算图片?SHA-256 哈希?
        // 将 mediaPath 解析为 Uri
        val uri = try {
            android.net.Uri.parse(mediaPath)
        } catch (e: Exception) {
            android.util.Log.e("TagRepository", "解析 URI 失败：$mediaPath", e)
            return@withContext
        }
        
            var hash = ImageHashCache.getOrComputeHash(context, uri)
            if (hash == null) {
                // 视频等算不出像素哈希：改用封面帧身份，否则解绑会漏掉身份、留下残留（见 ADR 0006）
                hash = com.example.yumoflatimagemanager.utils.VideoIdentityUtils.computeFrameDHash(context, uri)
            }
            
            if (hash != null) {
                // 2. 从标签移除哈?
                if (tagData.imageHashes.contains(hash)) {
                    tagData.removeImageHash(hash)
                    TagFileManager.writeTag(tagData)
                    android.util.Log.d("TagRepository", "成功从标签移除哈希：tagId=$tagId, hash=${hash.take(16)}...")
                } else {
                    android.util.Log.d("TagRepository", "哈希不存在于标签：tagId=$tagId")
                }
            } else {
                // 哈希计算失败，回退到旧方法（向后兼容）
                android.util.Log.w("TagRepository", "哈希计算失败，回退到路径匹配：mediaPath=$mediaPath")
                @Suppress("DEPRECATION", "kotlin:S1874")
                if (tagData.mediaPaths.contains(mediaPath)) {
                    tagData.mediaPaths.remove(mediaPath)
                    tagData.directImageCount = tagData.mediaPaths.size
                    TagFileManager.writeTag(tagData)
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("TagRepository", "移除标签失败：mediaPath=$mediaPath, tagId=$tagId", e)
            // 异常情况下回退到旧方法
            @Suppress("DEPRECATION", "kotlin:S1874")
            if (tagData.mediaPaths.contains(mediaPath)) {
                tagData.mediaPaths.remove(mediaPath)
                tagData.directImageCount = tagData.mediaPaths.size
                TagFileManager.writeTag(tagData)
            }
        }
    }
    
    override suspend fun removeAllTagsFromMedia(mediaPath: String) = withContext(Dispatchers.IO) {
        val allTags = TagFileManager.getAllTags()
        
        // 计算哈希?
        var hash: String? = null
        try {
            hash = ImageHashCache.getOrComputeHash(mediaPath)
            if (hash == null) {
                // 视频等算不出像素哈希：改用封面帧身份，否则解绑会漏掉身份、留下残留（见 ADR 0006）
                hash = com.example.yumoflatimagemanager.utils.VideoIdentityUtils
                    .computeFrameDHash(context, android.net.Uri.parse(mediaPath))
            }
        } catch (e: Exception) {
            android.util.Log.e("TagRepository", "计算哈希失败：mediaPath=$mediaPath", e)
        }
        
        for (tagData in allTags) {
            var isModified = false
            
            // 优先使用哈希匹配移除
            if (hash != null && tagData.imageHashes.contains(hash)) {
                tagData.imageHashes.remove(hash)
                tagData.hashToPathMap.remove(hash)
                isModified = true
            }
            
            // 同时保留旧方法作为补充（向后兼容?
            @Suppress("DEPRECATION", "kotlin:S1874")
            if (tagData.mediaPaths.contains(mediaPath)) {
                tagData.mediaPaths.remove(mediaPath)
                isModified = true
            }
            
            // 重新计算 directImageCount
            if (isModified) {
                @Suppress("DEPRECATION", "kotlin:S1874")
                tagData.directImageCount = tagData.mediaPaths.size + tagData.imageHashes.size
                TagFileManager.writeTag(tagData)
            }
        }
    }
    
    override suspend fun removeHashFromAllTags(hash: String) = withContext(Dispatchers.IO) {
        val allTags = TagFileManager.getAllTags()
        
        for (tagData in allTags) {
            if (tagData.imageHashes.contains(hash)) {
                tagData.removeImageHash(hash)
                @Suppress("DEPRECATION", "kotlin:S1874")
                tagData.directImageCount = tagData.mediaPaths.size + tagData.imageHashes.size
                TagFileManager.writeTag(tagData)
            }
        }
    }
    
    override suspend fun updateMediaPath(oldPath: String, newPath: String) = withContext(Dispatchers.IO) {
        val allTags = TagFileManager.getAllTags()
        
        // 计算新旧路径的哈希?
        var oldHash: String? = null
        var newHash: String? = null
        try {
            oldHash = ImageHashCache.getOrComputeHash(oldPath)
            newHash = ImageHashCache.getOrComputeHash(newPath)
        } catch (e: Exception) {
            android.util.Log.e("TagRepository", "计算哈希失败：oldPath=$oldPath, newPath=$newPath", e)
        }
        
        for (tagData in allTags) {
            var isModified = false
            
            // 优先使用哈希匹配更新
            if (oldHash != null && tagData.imageHashes.contains(oldHash)) {
                // 移除旧哈?
                tagData.imageHashes.remove(oldHash)
                tagData.hashToPathMap.remove(oldHash)
                
                // 添加新哈?
                if (newHash != null) {
                    val newSize = com.example.yumoflatimagemanager.utils.MediaAddressUtils
                        .fileSizeOf(context, android.net.Uri.parse(newPath))
                    tagData.addImageHash(newHash, newPath, if (newSize > 0) newSize else null)
                }
                
                isModified = true
            }
            
            // 同时保留旧方法作为补充（向后兼容?
            @Suppress("DEPRECATION", "kotlin:S1874")
            if (tagData.mediaPaths.contains(oldPath)) {
                tagData.mediaPaths.remove(oldPath)
                tagData.mediaPaths.add(newPath)
                isModified = true
            }
            
            if (isModified) {
                TagFileManager.writeTag(tagData)
            }
        }
    }
    
    override suspend fun isMediaTagged(mediaPath: String, tagId: Long): Boolean = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData == null) return@withContext false
        
        // 新逻辑：优先检查哈希匹?
        try {
            val uri = android.net.Uri.parse(mediaPath)
            var hash = ImageHashCache.getOrComputeHash(context, uri)
            if (hash == null) {
                // 视频算不出像素哈希：改用封面帧身份（见 ADR 0006）
                hash = com.example.yumoflatimagemanager.utils.VideoIdentityUtils.computeFrameDHash(context, uri)
            }
            if (hash != null) {
                return@withContext tagData.imageHashes.contains(hash)
            }
        } catch (e: Exception) {
            android.util.Log.e("TagRepository", "检查标签状态失败：mediaPath=$mediaPath, tagId=$tagId", e)
        }
        
        // 回退到旧方法（向后兼容）
        @Suppress("DEPRECATION", "kotlin:S1874")
        return@withContext tagData.mediaPaths.contains(mediaPath)
    }
    
    override suspend fun areAllMediaTagged(mediaPaths: List<String>, tagId: Long): Boolean = withContext(Dispatchers.IO) {
        if (mediaPaths.isEmpty()) return@withContext false
        
        val tagData = TagFileManager.readTag(tagId)
        if (tagData == null) return@withContext false
        
        // 新逻辑：使用哈希匹?
        try {
            var allHashesMatch = true
            for (path in mediaPaths) {
                val pathUri = try {
                    android.net.Uri.parse(path)
                } catch (e: Exception) {
                    allHashesMatch = false
                    break
                }
                var hash = ImageHashCache.getOrComputeHash(context, pathUri)
                if (hash == null) {
                    // 视频算不出像素哈希：改用封面帧身份（见 ADR 0006）
                    hash = com.example.yumoflatimagemanager.utils.VideoIdentityUtils.computeFrameDHash(context, pathUri)
                }
                if (hash == null || !tagData.imageHashes.contains(hash)) {
                    allHashesMatch = false
                    break
                }
            }
            
            if (allHashesMatch) {
                return@withContext true
            }
        } catch (e: Exception) {
            android.util.Log.e("TagRepository", "检查所有媒体标签失败：tagId=$tagId", e)
        }
        
        // 回退到旧方法（向后兼容）
        @Suppress("DEPRECATION", "kotlin:S1874")
        return@withContext tagData.mediaPaths.let { tagMediaPaths ->
            mediaPaths.all { tagMediaPaths.contains(it) }
        }
    }
    
    override suspend fun getMediaPathsByAnyTag(tagIds: List<Long>): List<String> = withContext(Dispatchers.IO) {
        if (tagIds.isEmpty()) return@withContext emptyList()
        
        val allMediaPaths = mutableSetOf<String>()
        val allTags = TagFileManager.getAllTags()
        
        for (tagId in tagIds) {
            val tagData = allTags.find { it.id == tagId }
            if (tagData != null) {
                // 地址有两个槽（媒体ID / 文件路径），取址时两者都要算上
                allMediaPaths.addAll(tagData.hashToPathMap.values)
                allMediaPaths.addAll(tagData.hashToFilePathMap.values)
                
                // 同时保留旧方法作为补充（向后兼容?
                @Suppress("DEPRECATION", "kotlin:S1874")
                allMediaPaths.addAll(tagData.mediaPaths)
            }
        }
        
        allMediaPaths.toList()
    }
    
    override suspend fun updateTagParent(tagId: Long, newParentId: Long?) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            tagData.parentId = newParentId
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun updateTagSort(tagId: Long, sortOrder: Int) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            tagData.sortOrder = sortOrder
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun updateReferencedGroupSortOrder(tagId: Long, sortOrder: Int) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            tagData.referencedGroupSortOrder = sortOrder
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun updateNormalGroupSortOrder(tagId: Long, sortOrder: Int) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            tagData.normalGroupSortOrder = sortOrder
            TagFileManager.writeTag(tagData)
        }
    }
    
    // 递归获取所有子孙标签id（包括引用的标签?
    override suspend fun getDescendantTagIds(tagId: Long): List<Long> = withContext(Dispatchers.IO) {
        val result = mutableSetOf<Long>()
        val visited = mutableSetOf<Long>()
        val queue = ArrayDeque<Long>()
        
        queue.add(tagId)
        visited.add(tagId)
        result.add(tagId)
        
        val allTags = TagFileManager.getAllTags()
        
        while (queue.isNotEmpty() && result.size < 1000) {
            val current = queue.removeFirst()
            
            // 获取子标签（通过parentId?
            val children = allTags.filter { it.parentId == current }.map { it.id }
            for (child in children) {
                if (child !in visited) {
                    result.add(child)
                    visited.add(child)
                    queue.add(child)
                }
            }
            
            // 获取引用标签（通过tag_references?
            val tagData = allTags.find { it.id == current }
            val references = tagData?.referencedTags?.map { it.childTagId } ?: emptyList()
            for (refId in references) {
                if (refId !in visited) {
                    result.add(refId)
                    visited.add(refId)
                    queue.add(refId)
                }
            }
        }
        
        result.toList()
    }
    
    // 获取所有被引用的标签ID（使用应用层循环检测）
    override suspend fun getAllReferencedTagIds(tagId: Long): List<Long> = withContext(Dispatchers.IO) {
        val result = mutableSetOf<Long>()
        val visited = mutableSetOf<Long>()
        val queue = ArrayDeque<Long>()
        
        queue.add(tagId)
        visited.add(tagId)
        
        val allTags = TagFileManager.getAllTags()
        
        while (queue.isNotEmpty() && result.size < 1000) {
            val current = queue.removeFirst()
            
            // 获取子标签（通过parentId?
            val children = allTags.filter { it.parentId == current }.map { it.id }
            for (child in children) {
                if (child !in visited) {
                    result.add(child)
                    visited.add(child)
                    queue.add(child)
                }
            }
            
            // 获取引用标签（通过referencedTags?
            val tagData = allTags.find { it.id == current }
            val references = tagData?.referencedTags?.map { it.childTagId } ?: emptyList()
            for (refId in references) {
                if (refId !in visited) {
                    result.add(refId)
                    visited.add(refId)
                    queue.add(refId)
                }
            }
        }
        
        // 返回包括原始标签在内的所有相关标签ID
        return@withContext if (result.isEmpty()) {
            listOf(tagId) // 如果没有引用关系，至少返回原始标签本?
        } else {
            result.toList()
        }
    }
    
    // 获取所有已打标签的媒体路径，用于计算未分类图片
    override suspend fun getAllTaggedMediaPaths(): List<String> = withContext(Dispatchers.IO) {
        val allTags = TagFileManager.getAllTags()
        val allMediaPaths = mutableSetOf<String>()
        
        for (tagData in allTags) {
            // 地址有两个槽（媒体ID / 文件路径），取址时两者都要算上
            allMediaPaths.addAll(tagData.hashToPathMap.values)
            allMediaPaths.addAll(tagData.hashToFilePathMap.values)
            // 同时保留旧方法作为补?
            @Suppress("DEPRECATION", "kotlin:S1874")
            allMediaPaths.addAll(tagData.mediaPaths)
        }
        
        allMediaPaths.toList()
    }
    
    // 切换标签展开状?
    override suspend fun toggleTagExpanded(tagId: Long, isExpanded: Boolean) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            tagData.isExpanded = isExpanded
            TagFileManager.writeTag(tagData)
        }
    }
    
    // 添加标签引用（支持多对多关系?
    override suspend fun addTagReference(parentTagId: Long, childTagId: Long): Boolean = withContext(Dispatchers.IO) {
        val parentTagData = TagFileManager.readTag(parentTagId)
        val childTagData = TagFileManager.readTag(childTagId)
        
        if (parentTagData == null || childTagData == null) {
            return@withContext false
        }
        
        // 检查是否已存在
        if (parentTagData.referencedTags.any { it.childTagId == childTagId }) {
            return@withContext true // 已存在，返回成功
        }
        
        // 检查是否存在循环引?
        if (isCyclicReference(parentTagId, childTagId)) {
            return@withContext false // 存在循环引用，拒绝添?
        }
        
        // 添加引用关系到父标签
        parentTagData.referencedTags.add(TagData.ReferencedTag(childTagId, parentTagData.referencedTags.size * 1000))
        
        // 添加父引用关系到子标?
        childTagData.parentReferences.add(TagData.ParentReference(parentTagId, childTagData.parentReferences.size * 1000))
        
        // 写入文件
        TagFileManager.writeTag(parentTagData)
        TagFileManager.writeTag(childTagData)
        
        return@withContext true
    }
    
    /**
     * 检测是否存在循环引?
     * @param parentTagId 父标签ID
     * @param childTagId 子标签ID（被引用标签?
     * @return 如果存在循环引用则返回true，否则返回false
     */
    private suspend fun isCyclicReference(parentTagId: Long, childTagId: Long): Boolean = withContext(Dispatchers.IO) {
        // 1. 自循环检测：父标签不能引用自?
        if (parentTagId == childTagId) {
            return@withContext true
        }
        
        // 2. 祖先-子孙循环检测：检查子标签是否是父标签的祖?
        val allTags = TagFileManager.getAllTags()
        val visited = mutableSetOf<Long>()
        val queue = ArrayDeque<Long>()
        
        queue.add(childTagId)
        visited.add(childTagId)
        
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            
            // 检查当前标签是否是父标?
            if (current == parentTagId) {
                return@withContext true // 检测到循环引用
            }
            
            // 获取当前标签的所有父引用
            val tagData = allTags.find { it.id == current }
            
            // 检查直接父标签（通过parentId?
            val parentId = tagData?.parentId
            if (parentId != null && parentId !in visited) {
                visited.add(parentId)
                queue.add(parentId)
            }
            
            // 检查引用父标签（通过parentReferences?
            val parentReferences = tagData?.parentReferences?.map { it.parentTagId } ?: emptyList()
            for (refParentId in parentReferences) {
                if (refParentId !in visited) {
                    visited.add(refParentId)
                    queue.add(refParentId)
                }
            }
        }
        
        return@withContext false // 未检测到循环引用
    }
    
    // 移除标签引用
    override suspend fun removeTagReference(parentTagId: Long, childTagId: Long) = withContext(Dispatchers.IO) {
        val parentTagData = TagFileManager.readTag(parentTagId)
        val childTagData = TagFileManager.readTag(childTagId)
        
        if (parentTagData != null && childTagData != null) {
            // 从父标签移除引用关系
            parentTagData.referencedTags.removeIf { it.childTagId == childTagId }
            
            // 从子标签移除父引用关?
            childTagData.parentReferences.removeIf { it.parentTagId == parentTagId }
            
            // 写入文件
            TagFileManager.writeTag(parentTagData)
            TagFileManager.writeTag(childTagData)
        }
    }
    
    // 获取标签的引用标签（包含引用关系的排序值）
    override suspend fun getTagReferences(parentTagId: Long): List<TagWithReferenceOrder> = withContext(Dispatchers.IO) {
        val allTags = TagFileManager.getAllTags()
        val parentTagData = allTags.find { it.id == parentTagId }
        
        parentTagData?.let { tagData ->
            tagData.referencedTags.mapNotNull { ref ->
                val childTagData = allTags.find { it.id == ref.childTagId }
                childTagData?.let { childTag ->
                    TagWithReferenceOrder(childTag.toTagEntity(), ref.sortOrder)
                }
            }
        } ?: emptyList()
    }
    
    // 获取某个标签的所有父引用
    override suspend fun getTagReferencesByChildId(childTagId: Long): List<TagReferenceEntity> = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(childTagId)
        
        tagData?.let { tag ->
            tag.parentReferences.map { parentRef ->
                TagReferenceEntity(
                    parentTagId = parentRef.parentTagId,
                    childTagId = childTagId,
                    sortOrder = parentRef.sortOrder
                )
            }
        } ?: emptyList()
    }
    
    // 获取标签的所有父标签和祖宗标签（使用应用层循环检测）
    override suspend fun getParentTagIds(tagId: Long): List<Long> = withContext(Dispatchers.IO) {
        val result = mutableListOf<Long>()
        val visited = mutableSetOf<Long>()
        val queue = ArrayDeque<Long>()
        
        queue.add(tagId)
        visited.add(tagId)
        
        val allTags = TagFileManager.getAllTags()
        
        while (queue.isNotEmpty() && result.size < 1000) {
            val current = queue.removeFirst()
            
            val tagData = allTags.find { it.id == current }
            
            // 获取直接引用当前标签的父标签
            tagData?.parentReferences?.forEach { parentRef ->
                if (parentRef.parentTagId !in visited) {
                    result.add(parentRef.parentTagId)
                    visited.add(parentRef.parentTagId)
                    queue.add(parentRef.parentTagId)
                }
            }
            
            // 获取通过层级关系（parentId）的父标?
            val parentId = tagData?.parentId
            if (parentId != null && parentId !in visited) {
                result.add(parentId)
                visited.add(parentId)
                queue.add(parentId)
            }
        }
        
        result.distinct()
    }
    
    // 获取标签统计信息
    override suspend fun getTagStatistics(tagId: Long): TagStatistics = withContext(Dispatchers.IO) {
        val allTags = TagFileManager.getAllTags()
        val tagData = allTags.find { it.id == tagId }
        
        tagData?.let { tag ->
            // 计算直接图片数量（使用哈希值数量）
            @Suppress("DEPRECATION", "kotlin:S1874")
            val directCount = tag.imageHashes.size + tag.mediaPaths.size
            
            // 计算被引用次?
            val referencedCount = tag.parentReferences.size
            
            // 计算总图片数量（去重? 包括标签自身和所有后?
            val descendantIds = getDescendantTagIds(tagId)
            val allMediaPaths = mutableSetOf<String>()
            
            for (tagIdToProcess in descendantIds) {
                val descendantTagData = allTags.find { it.id == tagIdToProcess }
                if (descendantTagData != null) {
                    // 优先使用 hashToPathMap
                    allMediaPaths.addAll(descendantTagData.hashToPathMap.values)
                    allMediaPaths.addAll(descendantTagData.hashToFilePathMap.values)
                    // 同时保留旧方法作为补?
                    @Suppress("DEPRECATION", "kotlin:S1874")
                    allMediaPaths.addAll(descendantTagData.mediaPaths)
                }
            }
            
            TagStatistics(
                tagId = tagId,
                directImageCount = directCount,
                totalImageCount = allMediaPaths.size,
                referencedCount = referencedCount
            )
        } ?: TagStatistics(tagId = tagId, directImageCount = 0, totalImageCount = 0, referencedCount = 0)
    }
    
    // 更新标签图片计数
    override suspend fun updateTagImageCount(tagId: Long) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            val statistics = getTagStatistics(tagId)
            tagData.imageCount = statistics.totalImageCount
            tagData.directImageCount = statistics.directImageCount
            TagFileManager.writeTag(tagData)
        }
    }
    
    // 根据ID获取标签
    override suspend fun getTagById(tagId: Long): TagEntity? = withContext(Dispatchers.IO) {
        TagFileManager.readTag(tagId)?.toTagEntity()
    }
    
    // 根据父标签ID获取引用标签列表
    override suspend fun getTagsByParentId(parentId: Long): List<TagEntity> = withContext(Dispatchers.IO) {
        TagFileManager.getAllTags()
            .filter { it.parentId == parentId }
            .map { it.toTagEntity() }
    }
    
    override suspend fun updateTagReferenceSort(parentTagId: Long, childTagId: Long, sortOrder: Int) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(parentTagId)
        if (tagData != null) {
            val referencedTag = tagData.referencedTags.find { it.childTagId == childTagId }
            referencedTag?.sortOrder = sortOrder
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun checkAndFixSortOrderDuplicates(parentTagId: Long) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(parentTagId)
        if (tagData != null) {
            val referencedTags = tagData.referencedTags.sortedBy { it.sortOrder }
            
            // 检查是否有重复的排序?
            val sortOrders = referencedTags.map { it.sortOrder }
            val hasDuplicates = sortOrders.size != sortOrders.distinct().size
            
            if (hasDuplicates) {
                // 重新分配排序?
                referencedTags.forEachIndexed { index, refTag ->
                    refTag.sortOrder = (index + 1) * 1000
                }
                TagFileManager.writeTag(tagData)
            }
        }
    }
    
    override suspend fun moveChildTag(parentTagId: Long, fromIndex: Int, toIndex: Int) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(parentTagId)
        if (tagData != null) {
            val referencedTags = tagData.referencedTags.sortedBy { it.sortOrder }.toMutableList()
            if (fromIndex < 0 || fromIndex >= referencedTags.size || toIndex < 0 || toIndex >= referencedTags.size) {
                return@withContext
            }
            
            // 重新排列引用关系
            val movedRef = referencedTags.removeAt(fromIndex)
            referencedTags.add(toIndex, movedRef)
            
            // 更新排序?
            referencedTags.forEachIndexed { index, ref ->
                ref.sortOrder = (index + 1) * 1000
            }
            
            tagData.referencedTags = referencedTags
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun refreshTags() = withContext(Dispatchers.IO) {
        // 刷新标签数据，清理缓?
        TagFileManager.clearCache()
    }
    
    // ==================== SHA-256 哈希匹配相关方法实现 ====================
    
    override suspend fun getImagePathsByHashes(tagIds: List<Long>): List<String> = withContext(Dispatchers.IO) {
        if (tagIds.isEmpty()) return@withContext emptyList()
        
        val allImagePaths = mutableSetOf<String>()
        val allTags = TagFileManager.getAllTags()
        val allHashes = mutableSetOf<String>()
        
        // 1. 收集所有标签的哈希值（包括子孙标签?
        for (tagId in tagIds) {
            val descendantIds = getDescendantTagIds(tagId)
            
            for (descendantId in descendantIds) {
                val tagData = allTags.find { it.id == descendantId }
                tagData?.imageHashes?.let { allHashes.addAll(it) }
            }
        }
        
        // 2. 如果没有哈希值，返回空列?
        if (allHashes.isEmpty()) {
            // 向后兼容：如果标签使用旧?mediaPaths，则使用旧方?
            return@withContext getMediaPathsByAnyTag(tagIds)
        }
        
        // 3. 注意：这里不直接遍历所有图片匹配哈希（性能考虑?
        // 而是返回标签中存储的 hashToPathMap 中的路径
        // 真正的哈希匹配在图片加载时进?
        for (tagId in tagIds) {
            val tagData = allTags.find { it.id == tagId }
            tagData?.hashToPathMap?.values?.let { allImagePaths.addAll(it) }
            tagData?.hashToFilePathMap?.values?.let { allImagePaths.addAll(it) }
        }
        
        allImagePaths.toList()
    }
    
    override suspend fun addHashToTag(imageHash: String, tagId: Long) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            tagData.addImageHash(imageHash)
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun removeHashFromTag(imageHash: String, tagId: Long) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            tagData.removeImageHash(imageHash)
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun isImageTagged(imageHash: String, tagId: Long): Boolean = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        return@withContext tagData?.imageHashes?.contains(imageHash) == true
    }
    
    /**
     * 将文件存储的 TagData 转换为数据库模型?TagEntity
     */
    private fun TagData.toTagEntity(): TagEntity {
        return TagEntity(
            id = this.id,
            parentId = this.parentId,
            name = this.name,
            sortOrder = this.sortOrder,
            referencedGroupSortOrder = this.referencedGroupSortOrder,
            normalGroupSortOrder = this.normalGroupSortOrder,
            isExpanded = this.isExpanded,
            imageCount = this.imageCount
        )
    }
}


