package com.example.yumoflatimagemanager.feature.tag.manager

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.example.yumoflatimagemanager.common.DebounceHelper
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.ui.components.NoticeDurations
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagReferenceEntity
import com.example.yumoflatimagemanager.data.model.TagGroupFileManager
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.feature.tag.model.DeletedTagCache
import com.example.yumoflatimagemanager.feature.tag.model.DeletedTagReferenceCache
import com.example.yumoflatimagemanager.feature.tag.state.TagDialogState
import com.example.yumoflatimagemanager.feature.tag.state.TagState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 标签 CRUD 操作管理器
 * 负责标签的创建、重命名、删除、撤回删除、引用管理等操作
 */
class TagCrudManager(
    private val context: Context,
    private val tagRepo: TagRepository,
    private val tagState: TagState,
    private val dialogState: TagDialogState,
    private val scope: CoroutineScope
) {
    private var undoDeleteJob: Job? = null
    private var undoDeleteReferenceJob: Job? = null
    private val debounceHelper = DebounceHelper(scope)
    
    // ==================== 标签 CRUD ====================
    
    /**
     * 验证标签名称是否合法
     * @param name 标签名称
     * @return 合法返回null，否则返回错误信息
     */
    private fun validateTagName(name: String): String? {
        if (name.isBlank()) {
            return "标签名称不能为空"
        }
        if (name.any { it.isWhitespace() }) {
            return "标签名称不能包含空格"
        }
        
        return null
    }
    
    /**
     * 添加新标签（带防抖，用于普通创建场景）
     */
    fun addTag(name: String, onSuccess: ((Long) -> Unit)? = null) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) return
        
        // 验证标签名称
        val validationError = validateTagName(trimmedName)
        if (validationError != null) {
            scope.launch(Dispatchers.Main) {
                AppMessageBus.show(validationError)
            }
            return
        }
        
        // 使用防抖，防止频繁创建标签
        debounceHelper.debounce("add_tag_${trimmedName}", 500) {
            try {
                val tagId = tagRepo.createTag(trimmedName, parentId = null)
                println("DEBUG: 成功创建标签: $trimmedName, ID: $tagId")
                withContext(Dispatchers.Main) {
                    onSuccess?.invoke(tagId)
                }
            } catch (e: Exception) {
                println("ERROR: 创建标签失败: ${e.message}")
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("创建标签失败: ${e.message}")
                }
            }
        }
    }
    
    /**
     * 添加新标签（无防抖，用于引用对话框快速创建）
     * @return 创建成功后通过回调返回tagId，失败则Toast提示
     */
    fun addTagImmediate(name: String, onSuccess: (Long) -> Unit, onError: (String) -> Unit) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) {
            onError("标签名称不能为空")
            return
        }
        
        val validationError = validateTagName(trimmedName)
        if (validationError != null) {
            onError(validationError)
            return
        }
        
        scope.launch {
            try {
                val tagId = tagRepo.createTag(trimmedName, parentId = null)
                println("DEBUG: 成功创建标签(即时): $trimmedName, ID: $tagId")
                withContext(Dispatchers.Main) {
                    onSuccess(tagId)
                }
            } catch (e: Exception) {
                println("ERROR: 创建标签失败: ${e.message}")
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    onError("创建标签失败: ${e.message}")
                }
            }
        }
    }
    
    /**
     * 重命名标签
     */
    fun renameTag(tag: TagEntity, newName: String) {
        val trimmedNewName = newName.trim()
        if (trimmedNewName.isBlank()) return
        
        // 验证标签名称
        val validationError = validateTagName(trimmedNewName)
        if (validationError != null) {
            scope.launch(Dispatchers.Main) {
                AppMessageBus.show(validationError)
            }
            return
        }
        
        // 使用防抖，防止频繁重命名标签
        debounceHelper.debounce("rename_tag_${tag.id}_${trimmedNewName}", 500) {
            try {
                tagRepo.renameTag(tag.id, trimmedNewName, tag.parentId)
            } catch (e: Exception) {
                println("ERROR: 重命名标签失败: ${e.message}")
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("重命名失败: ${e.message}")
                }
            }
        }
    }
    
    /**
     * 删除标签
     */
    fun deleteTag(tag: TagEntity, onStatisticsUpdate: (Long) -> Unit) {
        // 使用防抖，防止频繁删除标签
        debounceHelper.debounce("delete_tag_${tag.id}", 500) {
            try {
                // 从激活的标签过滤中移除该标签
                if (tagState.activeTagFilterIds.contains(tag.id)) {
                    tagState.removeActiveTagFilterId(tag.id)
                }
                
                // 从所有标签组中移除该标签引用
                TagGroupFileManager.removeTagFromAllTagGroups(tag.id)
                
                // 删除标签（包含清理所有关联数据）
                tagRepo.deleteTag(tag.id)
                
                // 连带删除该标签的回收站档案
                com.example.yumoflatimagemanager.data.model.TagRecycleManager.deleteTagRecycle(tag.id)
                
                // 更新相关标签的统计信息
                onStatisticsUpdate(tag.id)
                if (tag.parentId != null) {
                    onStatisticsUpdate(tag.parentId)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("删除失败: ${e.message}")
                }
            }
        }
    }
    
    /**
     * 左滑删除标签（带撤回功能）
     */
    fun deleteTagWithUndo(
        tag: TagEntity,
        onStatisticsUpdate: (Long) -> Unit
    ) {
        // 取消之前的撤回任务
        undoDeleteJob?.cancel()
        
        // 从激活的标签过滤中移除该标签
        if (tagState.activeTagFilterIds.contains(tag.id)) {
            tagState.removeActiveTagFilterId(tag.id)
        }
        
        // 先缓存标签的所有关联数据
        scope.launch(Dispatchers.IO) {
            try {
                // 获取标签关联的所有图片路径
                val mediaPaths = tagRepo.getMediaPathsByAnyTag(listOf(tag.id))
                
                // 获取标签的引用关系
                val childReferences = tagRepo.getTagReferences(tag.id)
                    .map { ref -> TagReferenceEntity(tag.id, ref.tag.id) }
                val parentReferences = tagRepo.getTagReferencesByChildId(tag.id)
                
                // 获取引用标签
                val childTags = tagRepo.getTagsByParentId(tag.id)
                
                // 缓存该标签的回收站档案：删除标签时连带删除，撤回时一并恢复
                val recycleEntries = com.example.yumoflatimagemanager.data.model.TagRecycleManager.readEntries(tag.id)
                
                // 创建缓存对象
                val deletedTagCache = DeletedTagCache(
                    tag = TagEntity(
                        id = tag.id,
                        parentId = tag.parentId,
                        name = tag.name,
                        sortOrder = tag.sortOrder,
                        isExpanded = tag.isExpanded,
                        imageCount = tag.imageCount
                    ),
                    associatedMediaPaths = mediaPaths,
                    childReferences = childReferences,
                    parentReferences = parentReferences,
                    childTags = childTags,
                    recycleEntries = recycleEntries
                )
                
                // 从所有标签组中移除该标签引用
                TagGroupFileManager.removeTagFromAllTagGroups(tag.id)
                
                // 立即删除标签
                tagRepo.deleteTag(tag.id)
                
                // 连带删除该标签的回收站档案
                com.example.yumoflatimagemanager.data.model.TagRecycleManager.deleteTagRecycle(tag.id)
                
                // 更新相关标签的统计信息
                onStatisticsUpdate(tag.id)
                if (tag.parentId != null) {
                    onStatisticsUpdate(tag.parentId)
                }
                
                // 保存删除的标签缓存信息（切换到主线程）
                withContext(Dispatchers.Main) {
                    dialogState.setDeletedTagCache(deletedTagCache)
                }
                
            } catch (e: Exception) {
                e.printStackTrace()
                // 如果缓存失败，仍然删除标签但不提供撤回功能
                // 从所有标签组中移除该标签引用
                TagGroupFileManager.removeTagFromAllTagGroups(tag.id)
                tagRepo.deleteTag(tag.id)
                // 连带删除该标签的回收站档案
                com.example.yumoflatimagemanager.data.model.TagRecycleManager.deleteTagRecycle(tag.id)
                onStatisticsUpdate(tag.id)
                if (tag.parentId != null) {
                    onStatisticsUpdate(tag.parentId)
                }
                
                withContext(Dispatchers.Main) {
                    dialogState.clearDeletedTagCache()
                }
            }
        }
        
        // 窗口到期自动隐藏撤回消息：时长与提示条存活一致（NoticeDurations），
        // 保证"提示条还在 = 撤回还有效"，避免提示已消失但撤回仍在/已失效的错位。
        undoDeleteJob = scope.launch {
            delay(NoticeDurations.countdownMillis)
            dialogState.hideUndoDeleteMessage()
            dialogState.clearDeletedTagCache()
        }
    }
    
    /**
     * 撤回删除操作
     */
    fun undoDeleteTag(onStatisticsUpdate: (Long) -> Unit) {
        undoDeleteJob?.cancel()
        
        val cache = dialogState.recentlyDeletedTag ?: return
        
        scope.launch(Dispatchers.IO) {
            try {
                // 重新创建标签：优先复用原 id。否则会"删 tag_5 → 重建出 tag_6"，
                // 云端 tag_5 变成孤儿，而下轮同步还可能凭残留墓碑把云端 tag_5 删掉。
                val newTagId = tagRepo.createTag(
                    cache.tag.name,
                    cache.tag.parentId,
                    preferredId = cache.tag.id
                )
                
                // 恢复标签关联的图片
                cache.associatedMediaPaths.forEach { mediaPath ->
                    try {
                        tagRepo.addTagToMedia(mediaPath, newTagId)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
                
                // 恢复标签引用关系
                cache.childReferences.forEach { ref ->
                    try {
                        tagRepo.addTagReference(newTagId, ref.childTagId)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
                
                cache.parentReferences.forEach { ref ->
                    try {
                        tagRepo.addTagReference(ref.parentTagId, newTagId)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
                
                // 恢复该标签的回收站档案（随标签撤回一并还原；deletedAt 为人类可读字符串，原样还原）
                cache.recycleEntries.forEach { entry ->
                    try {
                        com.example.yumoflatimagemanager.data.model.TagRecycleManager.addEntry(
                            tagId = newTagId,
                            hash = entry.hash,
                            mediaPath = entry.mediaPath,
                            deletedAt = entry.deletedAt
                                ?: com.example.yumoflatimagemanager.data.model.TagRecycleManager.formatMillisToHuman(System.currentTimeMillis())
                        )
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
                
                // 更新相关标签的统计信息
                onStatisticsUpdate(newTagId)
                if (cache.tag.parentId != null) {
                    onStatisticsUpdate(cache.tag.parentId)
                }
                
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("已恢复标签 ${cache.tag.name}")
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("恢复标签失败: ${e.message}")
                }
            }
        }
        
        dialogState.clearDeletedTagCache()
    }
    
    /**
     * 清理删除缓存（在应用退出时调用）
     */
    fun clearDeletedTagCache() {
        dialogState.clearDeletedTagCache()
        undoDeleteJob?.cancel()
    }
    
    // ==================== 标签引用管理 ====================
    
    /**
     * 添加标签引用
     */
    suspend fun addTagReference(parentTagId: Long, childTagId: Long): Boolean {
        return try {
            val success = tagRepo.addTagReference(parentTagId, childTagId)
            if (!success) {
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("添加引用失败：检测到自循环/祖先-子孙循环")
                }
            } else {
                tagState.triggerTagReferenceRefresh()
            }
            success
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
    
    /**
     * 移除标签引用
     */
    suspend fun removeTagReference(parentTagId: Long, childTagId: Long) {
        try {
            tagRepo.removeTagReference(parentTagId, childTagId)
            tagState.triggerTagReferenceRefresh()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * 移除标签引用（带撤回，Item 461 / I6）。
     * 先快照后删除：无快照（引用不存在）时按普通删除处理，不提供撤回。
     */
    suspend fun removeTagReferenceWithUndo(
        parentTagId: Long,
        childTagId: Long,
        onStatisticsUpdate: (Long) -> Unit
    ) {
        undoDeleteReferenceJob?.cancel()

        try {
            // 先快照后删除：引用本来就不存在时按普通删除处理，不弹撤回条
            val snapshot = tagRepo.snapshotTagReference(parentTagId, childTagId)
                ?: return

            tagRepo.removeTagReference(parentTagId, childTagId)
            tagState.triggerTagReferenceRefresh()
            onStatisticsUpdate(parentTagId)
            onStatisticsUpdate(childTagId)

            withContext(Dispatchers.Main) {
                dialogState.setDeletedReferenceCache(
                    DeletedTagReferenceCache(
                        snapshot = snapshot,
                        parentTagName = snapshot.parentTagName,
                        childTagName = snapshot.childTagName
                    )
                )
            }

            // 窗口到期自动隐藏撤回消息：时长与提示条存活一致（同 deleteTagWithUndo）。
            undoDeleteReferenceJob = scope.launch {
                delay(NoticeDurations.countdownMillis)
                dialogState.hideUndoDeleteReferenceMessage()
                dialogState.clearDeletedReferenceCache()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /** 撤回移除引用（Item 461 / I6）：按快照原样恢复。 */
    fun undoDeleteTagReference(onStatisticsUpdate: (Long) -> Unit) {
        undoDeleteReferenceJob?.cancel()

        val cache = dialogState.recentlyDeletedTagReference ?: return

        scope.launch(Dispatchers.IO) {
            try {
                tagRepo.restoreTagReference(cache.snapshot)
                tagState.triggerTagReferenceRefresh()
                onStatisticsUpdate(cache.snapshot.parentTagId)
                onStatisticsUpdate(cache.snapshot.childTagId)

                withContext(Dispatchers.Main) {
                    AppMessageBus.show("已恢复引用 " + cache.childTagName)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("恢复引用失败: " + e.message)
                }
            }
        }

        dialogState.clearDeletedReferenceCache()
    }
    
    /**
     * 获取可用于添加引用的标签列表
     */
    suspend fun getAvailableTagsForReference(parentTagId: Long): List<TagEntity> {
        return try {
            val allTags = tagRepo.getAllTagsList()
            val existingReferences = tagRepo.getTagReferences(parentTagId)
            val parentTagIds = tagRepo.getParentTagIds(parentTagId)
            allTags.filter { tag ->
                tag.id != parentTagId &&
                existingReferences.none { refTag -> refTag.tag.id == tag.id } &&
                tag.id !in parentTagIds
            }
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }
}

