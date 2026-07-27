package com.example.yumoflatimagemanager.feature.tag

import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.yumoflatimagemanager.common.DebounceHelper
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagReferenceEntity
import com.example.yumoflatimagemanager.data.local.TagStatistics
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.data.model.TagGroupData
import com.example.yumoflatimagemanager.data.model.TagGroupFileManager
import com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl
import com.example.yumoflatimagemanager.domain.usecase.ObserveTagsUseCase
import com.example.yumoflatimagemanager.feature.tag.model.BatchResult
import com.example.yumoflatimagemanager.feature.tag.model.DeletedTagCache
import com.example.yumoflatimagemanager.feature.tag.model.DeletedTagGroupCache
import com.example.yumoflatimagemanager.feature.tag.state.TagDialogState
import com.example.yumoflatimagemanager.feature.tag.state.TagState
import com.example.yumoflatimagemanager.media.MediaContentManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * 标签 ViewModel
 * 合并了 TagCrudManager / TagFilterManager / TagPersistenceManager / TagSortManager / TagStatisticsManager
 */
class TagViewModelNew(
    private val context: Context,
    private val mediaContentManager: MediaContentManager
) : ViewModel() {

    // 数据库和仓库
    private val db by lazy { com.example.yumoflatimagemanager.data.local.AppDatabase.get(context) }
    private val tagRepo by lazy { FileTagRepositoryImpl(db.tagDao(), context) }

    // 状态管理
    val tagState = TagState()
    val dialogState = TagDialogState()

    // ==================== 内联: TagCrudManager fields ====================
    private var undoDeleteJob: Job? = null
    private val debounceHelper = DebounceHelper(viewModelScope)

    // ==================== 内联: TagFilterManager fields ====================
    private var filteredImagesCache: List<ImageItem>? = null
    private var lastFilterState: String = ""

    // ==================== 内联: TagStatisticsManager fields ====================
    private val tagStatisticsCache = mutableMapOf<Long, TagStatistics>()
    private val statisticsUpdateJobs = mutableMapOf<Long, Job>()

    private var undoDeleteTagGroupJob: Job? = null

    // 标签流
    val tagsFlow: Flow<List<TagWithChildren>> = ObserveTagsUseCase(tagRepo).invoke()

    // 标签组流 - 从文件系统获取
    val tagGroupsFlow: Flow<List<TagGroupData>> = flow {
        emit(getAllTagGroupsFromFiles())
        TagGroupFileManager.tagGroupChanges.collect {
            emit(getAllTagGroupsFromFiles())
        }
    }

    // 用于生成标签组ID的原子计数器
    private val tagGroupIdCounter = AtomicLong(1000L)

    // 初始化标签组ID计数器
    init {
        viewModelScope.launch(Dispatchers.IO) {
            val allTagGroups = TagGroupFileManager.getAllTagGroups()
            if (allTagGroups.isNotEmpty()) {
                val maxId = allTagGroups.maxByOrNull { it.id }?.id ?: 1000L
                tagGroupIdCounter.set(maxId + 1)
            }

            // 恢复上次选中的标签组
            val savedGroupId = getSavedTagGroupId()
            val targetGroupId = when {
                savedGroupId != null && allTagGroups.any { it.id == savedGroupId } -> savedGroupId
                savedGroupId == null -> null
                allTagGroups.any { it.isDefault } -> allTagGroups.first { it.isDefault }.id
                else -> allTagGroups.firstOrNull()?.id
            }
            withContext(Dispatchers.Main) {
                tagState.setTagGroupSelection(targetGroupId)
            }
        }
    }

    // ==================== 标签组状态访问器（代理到 tagState） ====================

    val selectedTagGroupId: Long? get() = tagState.selectedTagGroupId
    val isTagGroupDragMode: Boolean get() = tagState.isTagGroupDragMode
    val isTagGroupManagementVisible: Boolean get() = tagState.isTagGroupManagementVisible

    // ==================== 状态访问器（代理到 tagState） ====================

    val activeTagFilterIds: Set<Long> get() = tagState.activeTagFilterIds
    val excludedTagIds: Set<Long> get() = tagState.excludedTagIds
    val expandedTagIds: Set<Long> get() = tagState.expandedTagIds
    val expandedReferencedTagIds: Set<Long> get() = tagState.expandedReferencedTagIds
    val tagDrawerScrollIndex: Int get() = tagState.tagDrawerScrollIndex
    val tagStatistics: Map<Long, TagStatistics> get() = tagState.tagStatistics
    val tagReferenceRefreshTrigger: Long get() = tagState.tagReferenceRefreshTrigger

    // ==================== 对话框状态访问器（代理到 dialogState） ====================

    val showCreateTagDialog: Boolean get() = dialogState.showCreateTagDialog
    val showRenameTagDialog: Boolean get() = dialogState.showRenameTagDialog
    val showDeleteTagDialog: Boolean get() = dialogState.showDeleteTagDialog
    val showTagSelectionDialog: Boolean get() = dialogState.showTagSelectionDialog
    val showAddTagReferenceDialog: Boolean get() = dialogState.showAddTagReferenceDialog
    val tagToRename: TagEntity? get() = dialogState.tagToRename
    val tagToDelete: TagEntity? get() = dialogState.tagToDelete
    val selectedTagForReference: Long? get() = dialogState.selectedTagForReference
    val availableTagsForReference: List<TagEntity> get() = dialogState.availableTagsForReference
    val recentlyDeletedTag get() = dialogState.recentlyDeletedTag
    val showUndoDeleteMessage: Boolean get() = dialogState.showUndoDeleteMessage
    val deletedTagName: String get() = dialogState.deletedTagName
    val recentlyDeletedTagGroup get() = dialogState.recentlyDeletedTagGroup
    val showUndoDeleteTagGroupMessage: Boolean get() = dialogState.showUndoDeleteTagGroupMessage
    val deletedTagGroupName: String get() = dialogState.deletedTagGroupName
    val showTagReferenceMessage: Boolean get() = dialogState.showTagReferenceMessage
    val tagReferenceMessage: String get() = dialogState.tagReferenceMessage
    val showResetConfirmationDialog: Boolean get() = dialogState.showResetConfirmationDialog
    val selectedTagIdsForOperation: Set<Long> get() = dialogState.selectedTagIdsForOperation
    val parentTagForReferenceSort: TagWithChildren? get() = dialogState.parentTagForReferenceSort
    val showReferenceTagSortDialog: Boolean get() = dialogState.showReferenceTagSortDialog

    // ==================== CRUD 操作（内联 TagCrudManager） ====================

    fun addTag(name: String, onSuccess: ((Long) -> Unit)? = null) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) return

        val validationError = validateTagName(trimmedName)
        if (validationError != null) {
            viewModelScope.launch(Dispatchers.Main) {
                Toast.makeText(context, validationError, Toast.LENGTH_SHORT).show()
            }
            return
        }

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
                    Toast.makeText(context, "创建标签失败: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun showCreateTagDialog() = dialogState.showCreateDialog()
    fun hideCreateTagDialog() = dialogState.hideCreateDialog()

    fun showRenameTagDialog(tag: TagEntity) = dialogState.showRenameDialog(tag)
    fun showRenameTagDialog() = dialogState.showRenameDialog()
    fun showRenameTagDialog(tagId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val tag = tagRepo.getTagById(tagId)
            if (tag != null) {
                withContext(Dispatchers.Main) {
                    dialogState.showRenameDialog(tag)
                }
            }
        }
    }
    fun hideRenameTagDialog() = dialogState.hideRenameDialog()

    fun renameTag(newName: String) {
        dialogState.tagToRename?.let { tag ->
            renameTagInternal(tag, newName)
        }
        hideRenameTagDialog()
    }

    fun showDeleteTagDialog(tag: TagEntity) = dialogState.showDeleteDialog(tag)
    fun showDeleteTagDialog() = dialogState.showDeleteDialog()
    fun hideDeleteTagDialog() = dialogState.hideDeleteDialog()

    fun deleteTag() {
        dialogState.tagToDelete?.let { tag ->
            deleteTagInternal(tag) { tagId ->
                updateTagStatistics(tagId)
            }
        }
        hideDeleteTagDialog()
    }

    fun deleteTagWithUndo(tag: TagEntity) {
        deleteTagWithUndoInternal(tag) { tagId ->
            updateTagStatistics(tagId)
        }
    }

    fun undoDeleteTag() {
        undoDeleteTagInternal { tagId ->
            updateTagStatistics(tagId)
        }
    }

    fun hideUndoDeleteMessage() = dialogState.hideUndoDeleteMessage()
    fun clearDeletedTagCache() {
        dialogState.clearDeletedTagCache()
        undoDeleteJob?.cancel()
    }

    // ==================== 过滤操作（内联 TagFilterManager） ====================

    fun toggleTagFilter(tagId: Long) {
        if (tagState.excludedTagIds.contains(tagId)) {
            tagState.removeExcludedTagId(tagId)
            clearFilterCache()
            saveExcludedTags()
            return
        }
        if (tagState.activeTagFilterIds.contains(tagId)) {
            tagState.removeActiveTagFilterId(tagId)
        } else {
            tagState.addActiveTagFilterId(tagId)
        }
        clearFilterCache()
        saveActiveTagFilters()
        saveExcludedTags()
        if (tagId == -1L) {
            updateTagStatistics(-1L)
        }
    }

    fun toggleTagExclusion(tagId: Long) {
        if (tagState.excludedTagIds.contains(tagId)) {
            tagState.removeExcludedTagId(tagId)
        } else {
            tagState.addExcludedTagId(tagId)
        }
        if (tagState.excludedTagIds.contains(tagId)) {
            tagState.removeActiveTagFilterId(tagId)
        }
        clearFilterCache()
        saveExcludedTags()
    }

    fun clearTagExclusions() {
        tagState.updateExcludedTagIds(emptySet())
    }

    fun clearTagFilters() {
        tagState.clearAllFilters()
    }

    fun clearFilterCache() {
        filteredImagesCache = null
        lastFilterState = ""
    }

    suspend fun computeFilteredImages(
        currentImages: List<ImageItem>,
        filters: Set<Long> = activeTagFilterIds,
        excludes: Set<Long> = excludedTagIds
    ): List<ImageItem> = withContext(Dispatchers.IO) {
        try {
            kotlinx.coroutines.withTimeout(10000L) {
                var result = currentImages
                if (filters.isNotEmpty() || excludes.isNotEmpty()) {
                    if (filters.isNotEmpty() && excludes.isEmpty()) {
                        result = applyActiveFilters(result, filters)
                    } else if (filters.isEmpty() && excludes.isNotEmpty()) {
                        result = applyExcludeFilters(result, excludes)
                    } else if (filters.isNotEmpty() && excludes.isNotEmpty()) {
                        result = applyActiveFilters(result, filters)
                        result = applyExcludeFilters(result, excludes)
                    }
                }
                result
            }
        } catch (e: SecurityException) {
            Log.e("TagFilterManager", "权限错误，无法访问标签数据: ${e.message}", e)
            currentImages
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            Log.e("TagFilterManager", "过滤超时: ${e.message}", e)
            currentImages
        } catch (e: Exception) {
            Log.e("TagFilterManager", "过滤失败: ${e.message}", e)
            currentImages
        }
    }

    fun getFilteredImages(currentImages: List<ImageItem>): List<ImageItem> {
        return kotlinx.coroutines.runBlocking {
            val filters = tagState.activeTagFilterIds
            val excludes = tagState.excludedTagIds
            if (filters.isEmpty() && excludes.isEmpty()) {
                filteredImagesCache = currentImages
                return@runBlocking currentImages
            }
            val currentFilterState = "${filters.sorted()}_${excludes.sorted()}_${currentImages.size}"
            if (filteredImagesCache != null && lastFilterState == currentFilterState) {
                return@runBlocking filteredImagesCache!!
            }
            val result = computeFilteredImages(currentImages, filters, excludes)
            filteredImagesCache = result
            lastFilterState = currentFilterState
            result
        }
    }

    fun getTagMediaPaths(tagId: Long): List<String> {
        return kotlinx.coroutines.runBlocking {
            val descendantIds = tagRepo.getDescendantTagIds(tagId)
            val allTagIds = listOf(tagId) + descendantIds
            tagRepo.getMediaPathsByAnyTag(allTagIds)
        }
    }

    // ==================== 展开状态（代理到 tagState 和内联持久化） ====================

    fun toggleTagExpanded(tagId: Long) {
        viewModelScope.launch {
            val isExpanded = tagState.expandedTagIds.contains(tagId)
            tagState.toggleExpandedTagId(tagId)
            tagRepo.toggleTagExpanded(tagId, !isExpanded)
            saveExpandedTags()
        }
    }

    fun toggleReferencedTagExpanded(tagId: Long) {
        viewModelScope.launch {
            tagState.toggleExpandedReferencedTagId(tagId)
            saveExpandedReferencedTags()
        }
    }

    // ==================== 标签引用管理（内联 TagCrudManager） ====================

    fun addTagReference(parentTagId: Long, childTagId: Long, messagePrefix: String = "已引用") {
        viewModelScope.launch {
            val tagName = try {
                tagRepo.getTagById(childTagId)?.name ?: "未知标签"
            } catch (e: Exception) {
                "标签"
            }
            val success = addTagReferenceInternal(parentTagId, childTagId)
            if (!success) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        context,
                        "添加引用失败：检测到自循环/祖先-子孙循环",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } else {
                updateTagStatistics(parentTagId)
                updateTagStatistics(childTagId)
                withContext(Dispatchers.Main) {
                    dialogState.showTagReferenceSnackbar("$messagePrefix $tagName")
                }
            }
        }
    }

    fun createTagAndReferenceImmediate(parentTagId: Long, tagName: String, onDismiss: () -> Unit) {
        val trimmedName = tagName.trim()
        if (trimmedName.isBlank()) return

        val tempPendingTag = TagEntity(id = -System.currentTimeMillis(), name = trimmedName)
        tagState.addPendingReference(parentTagId, tempPendingTag)

        hideAddTagReferenceDialog()

        addTagImmediate(
            name = trimmedName,
            onSuccess = { tagId ->
                tagState.removePendingReference(parentTagId, tempPendingTag.id)
                addTagReference(parentTagId, tagId, messagePrefix = "创建并引用")
            },
            onError = { errorMsg ->
                tagState.removePendingReference(parentTagId, tempPendingTag.id)
                Toast.makeText(context, errorMsg, Toast.LENGTH_SHORT).show()
            }
        )
    }

    fun removeTagReference(parentTagId: Long, childTagId: Long) {
        viewModelScope.launch {
            removeTagReferenceInternal(parentTagId, childTagId)
            updateTagStatistics(parentTagId)
            updateTagStatistics(childTagId)
        }
    }

    fun showAddTagReferenceDialog(parentTagId: Long) {
        viewModelScope.launch {
            val availableTags = getAvailableTagsForReference(parentTagId)
            withContext(Dispatchers.Main) {
                dialogState.showAddReferenceDialog(parentTagId, availableTags)
            }
        }
    }

    fun hideAddTagReferenceDialog() = dialogState.hideAddReferenceDialog()

    fun hideTagReferenceMessage() = dialogState.hideTagReferenceMessage()

    fun addTagReferenceFromDialog(childTagId: Long) {
        dialogState.selectedTagForReference?.let { parentTagId ->
            addTagReference(parentTagId, childTagId)
        }
        hideAddTagReferenceDialog()
    }

    // ==================== 标签与图片关联 ====================

    fun addTagToSelected(targets: List<ImageItem>, tagId: Long) {
        if (targets.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val tagName = try {
                tagRepo.getTagById(tagId)?.name ?: "未知标签"
            } catch (e: Exception) {
                "标签"
            }

            val result = batchAddTagToMedia(targets, tagId)

            if (result.successCount > 0) {
                clearTagStatisticsCacheForTag(tagId)
                clearTagStatisticsCacheForTag(-1L)
            }

            withContext(Dispatchers.Main) {
                val message = if (result.failureCount > 0) {
                    if (result.successCount > 0) {
                        "已添加${result.successCount}张图片到${tagName}，${result.failureCount}张失败"
                    } else {
                        "添加失败：${tagName}标签添加失败"
                    }
                } else {
                    "已添加${result.successCount}张图片到${tagName}"
                }

                Toast.makeText(
                    context,
                    message,
                    if (result.failureCount > 0) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun removeTagFromSelected(targets: List<ImageItem>, tagId: Long) {
        if (targets.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val tagName = try {
                tagRepo.getTagById(tagId)?.name ?: "未知标签"
            } catch (e: Exception) {
                "标签"
            }

            val result = batchRemoveTagFromMedia(targets, tagId)

            if (result.successCount > 0) {
                clearTagStatisticsCacheForTag(tagId)
                clearTagStatisticsCacheForTag(-1L)
            }

            withContext(Dispatchers.Main) {
                val message = if (result.failureCount > 0) {
                    if (result.successCount > 0) {
                        "已从${result.successCount}张图片移除${tagName}，${result.failureCount}张失败"
                    } else {
                        "移除失败：${tagName}标签移除失败"
                    }
                } else {
                    "已从${result.successCount}张图片移除${tagName}"
                }

                Toast.makeText(
                    context,
                    message,
                    if (result.failureCount > 0) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private suspend fun batchAddTagToMedia(images: List<ImageItem>, tagId: Long): BatchResult {
        var successCount = 0
        var failureCount = 0
        val batchSize = 20
        val batches = images.chunked(batchSize)

        for (batch in batches) {
            for (image in batch) {
                try {
                    tagRepo.addTagToMedia(image.uri.toString(), tagId)
                    successCount++
                } catch (e: Exception) {
                    failureCount++
                    println("ERROR: 添加标签失败 - 图片: ${image.uri}, 标签ID: $tagId, 错误: ${e.message}")
                }
            }
        }

        return BatchResult(successCount, failureCount)
    }

    private suspend fun batchRemoveTagFromMedia(images: List<ImageItem>, tagId: Long): BatchResult {
        var successCount = 0
        var failureCount = 0
        val batchSize = 20
        val batches = images.chunked(batchSize)

        for (batch in batches) {
            for (image in batch) {
                try {
                    tagRepo.removeTagFromMedia(image.uri.toString(), tagId)
                    successCount++
                } catch (e: Exception) {
                    failureCount++
                    println("ERROR: 移除标签失败 - 图片: ${image.uri}, 标签ID: $tagId, 错误: ${e.message}")
                }
            }
        }

        return BatchResult(successCount, failureCount)
    }

    fun showTagSelectionDialog() = dialogState.showTagSelection()
    fun hideTagSelectionDialog() = dialogState.hideTagSelection()

    fun addTagToSelectedImages(targets: List<ImageItem>, tagId: Long) {
        addTagToSelected(targets, tagId)
        hideTagSelectionDialog()
    }

    fun removeTagFromSelectedImages(targets: List<ImageItem>, tagId: Long) {
        removeTagFromSelected(targets, tagId)
        hideTagSelectionDialog()
    }

    // ==================== 统计信息（内联 TagStatisticsManager） ====================

    fun updateTagStatistics(tagId: Long) {
        statisticsUpdateJobs[tagId]?.cancel()

        val cachedStats = tagStatisticsCache[tagId]
        if (cachedStats != null) {
            tagState.updateTagStatistic(tagId, cachedStats)
            return
        }

        if (tagId == -1L) {
            mediaContentManager.loadAllMedia()
        }

        val job = viewModelScope.launch(Dispatchers.IO) {
            try {
                val statistics = if (tagId == -1L) {
                    calculateUntaggedStatistics()
                } else {
                    tagRepo.getTagStatistics(tagId)
                }

                tagStatisticsCache[tagId] = statistics

                withContext(Dispatchers.Main) {
                    tagState.updateTagStatistic(tagId, statistics)
                }
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    Log.e("TagStatisticsManager", "更新标签统计信息失败：$tagId", e)
                }
            } finally {
                statisticsUpdateJobs.remove(tagId)
            }
        }

        statisticsUpdateJobs[tagId] = job
    }

    fun updateTagStatistic(tagId: Long, statistic: TagStatistics) = tagState.updateTagStatistic(tagId, statistic)

    fun updateTagStatisticsBatch(tagIds: List<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            val batchSize = 5
            tagIds.chunked(batchSize).forEach { batch ->
                batch.forEach { tagId ->
                    updateTagStatistics(tagId)
                }
                delay(100)
            }
        }
    }

    fun updateTagStatisticsBatchIfNeeded(tagIds: List<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            val uncachedTagIds = tagIds.filter { tagId ->
                !tagStatisticsCache.containsKey(tagId) && !statisticsUpdateJobs.containsKey(tagId)
            }

            if (uncachedTagIds.isNotEmpty()) {
                Log.d("TagStatisticsManager", "需要更新 ${uncachedTagIds.size} 个标签的统计信息")
                updateTagStatisticsBatch(uncachedTagIds)
            } else {
                Log.d("TagStatisticsManager", "所有标签统计信息已缓存，跳过更新")
            }
        }
    }

    fun updateAllTagStatistics() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val allTags = tagRepo.getAllTags().first()
                val allTagIds = allTags.map { it.id } + listOf(-1L)
                updateTagStatisticsBatch(allTagIds)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun clearTagStatisticsCache() {
        tagStatisticsCache.clear()
        statisticsUpdateJobs.values.forEach { it.cancel() }
        statisticsUpdateJobs.clear()
    }

    // ==================== 排序管理（内联 TagSortManager） ====================

    fun moveTag(fromIndex: Int, toIndex: Int, tags: List<TagWithChildren>) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (fromIndex < 0 || fromIndex >= tags.size ||
                    toIndex < 0 || toIndex >= tags.size ||
                    fromIndex == toIndex
                ) {
                    return@launch
                }
                insertTagAtPosition(tags, fromIndex, toIndex)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun moveTagInGroup(
        fromIndex: Int,
        toIndex: Int,
        groupTags: List<TagWithChildren>,
        isWithReferences: Boolean
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (fromIndex < 0 || fromIndex >= groupTags.size ||
                    toIndex < 0 || toIndex >= groupTags.size ||
                    fromIndex == toIndex
                ) {
                    return@launch
                }
                insertTagAtPositionInGroup(groupTags, fromIndex, toIndex, isWithReferences)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun moveChildTag(parentTagId: Long, fromIndex: Int, toIndex: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                tagRepo.moveChildTag(parentTagId, fromIndex, toIndex)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun checkAndFixAllSortOrders() {
        viewModelScope.launch(Dispatchers.IO) {
            redistributeAllTagSortOrders()
        }
    }

    // ==================== 标签组管理 ====================

    private fun getAllTagGroupsFromFiles(): List<TagGroupData> {
        return TagGroupFileManager.getAllTagGroups()
    }

    fun selectTagGroup(groupId: Long) {
        tagState.selectTagGroup(groupId)
        saveTagGroupSelection(tagState.selectedTagGroupId)
    }

    fun setTagGroupSelection(groupId: Long?) {
        tagState.setTagGroupSelection(groupId)
        saveTagGroupSelection(groupId)
    }

    fun toggleTagGroupDragMode() {
        tagState.isTagGroupDragMode = !tagState.isTagGroupDragMode
    }

    fun toggleTagGroupManagement() {
        tagState.toggleTagGroupManagement()
    }

    fun setTagGroupManagementVisible(visible: Boolean) {
        tagState.isTagGroupManagementVisible = visible
    }

    fun createTagGroup(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val allTagGroups = TagGroupFileManager.getAllTagGroups()
                val maxSortOrder = allTagGroups.maxByOrNull { it.sortOrder }?.sortOrder ?: 0
                val newTagGroup = TagGroupData(
                    id = tagGroupIdCounter.getAndIncrement(),
                    name = name,
                    sortOrder = maxSortOrder + 1000,
                    isDefault = false,
                    tagIds = emptyList()
                )
                TagGroupFileManager.writeTagGroup(newTagGroup)
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "创建标签组失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun renameTagGroup(tagGroup: TagGroupData, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val tagGroupData = TagGroupFileManager.readTagGroup(tagGroup.id)
                if (tagGroupData != null) {
                    val updatedTagGroupData = tagGroupData.copy(name = newName)
                    TagGroupFileManager.writeTagGroup(updatedTagGroupData)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "重命名标签组失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun deleteTagGroup(tagGroup: TagGroupData) {
        if (tagGroup.isDefault) return

        viewModelScope.launch(Dispatchers.IO) {
            try {
                TagGroupFileManager.deleteTagGroup(tagGroup.id)
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "删除标签组失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun deleteTagGroupWithUndo(tagGroup: TagGroupData) {
        if (tagGroup.isDefault) return

        undoDeleteTagGroupJob?.cancel()

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val tagGroupData = TagGroupFileManager.readTagGroup(tagGroup.id)
                if (tagGroupData == null) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "未找到标签组数据，删除失败", Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }

                val allTagGroups = TagGroupFileManager.getAllTagGroups()
                val remainingGroups = allTagGroups.filter { it.id != tagGroup.id }
                val fallbackGroupId = remainingGroups.firstOrNull { it.isDefault }?.id
                    ?: remainingGroups.firstOrNull()?.id
                val previousSelected = tagState.selectedTagGroupId

                val deleted = TagGroupFileManager.deleteTagGroup(tagGroup.id)
                if (deleted) {
                    if (previousSelected == tagGroup.id) {
                        withContext(Dispatchers.Main) {
                            setTagGroupSelection(fallbackGroupId)
                        }
                    }

                    withContext(Dispatchers.Main) {
                        dialogState.setDeletedTagGroupCache(
                            DeletedTagGroupCache(
                                tagGroupData = tagGroupData,
                                previousSelectedGroupId = previousSelected
                            )
                        )
                    }

                    undoDeleteTagGroupJob = viewModelScope.launch {
                        delay(5000)
                        dialogState.hideUndoDeleteTagGroupMessage()
                        dialogState.clearDeletedTagGroupCache()
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "删除标签组失败", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "删除标签组失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun undoDeleteTagGroup() {
        undoDeleteTagGroupJob?.cancel()

        val cache = dialogState.recentlyDeletedTagGroup ?: return

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val restored = TagGroupFileManager.writeTagGroup(cache.tagGroupData)
                if (restored && cache.previousSelectedGroupId == cache.tagGroupData.id) {
                    withContext(Dispatchers.Main) {
                        setTagGroupSelection(cache.tagGroupData.id)
                    }
                }

                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "已恢复标签组 ${cache.tagGroupData.name}", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "恢复标签组失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                withContext(Dispatchers.Main) {
                    dialogState.clearDeletedTagGroupCache()
                }
            }
        }
    }

    fun hideUndoDeleteTagGroupMessage() = dialogState.hideUndoDeleteTagGroupMessage()
    fun clearDeletedTagGroupCache() = dialogState.clearDeletedTagGroupCache()

    fun addTagToTagGroup(tagId: Long, tagGroupId: Long) {
        viewModelScope.launch {
            try {
                TagGroupFileManager.addTagToTagGroup(tagId, tagGroupId)
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "添加标签到标签组失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun removeTagFromTagGroup(tagId: Long, tagGroupId: Long) {
        viewModelScope.launch {
            try {
                TagGroupFileManager.removeTagFromTagGroup(tagId, tagGroupId)
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "从标签组移除标签失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun updateTagGroupSortOrder(tagGroupId: Long, sortOrder: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val tagGroupData = TagGroupFileManager.readTagGroup(tagGroupId)
                if (tagGroupData != null) {
                    val updatedTagGroupData = tagGroupData.copy(sortOrder = sortOrder)
                    TagGroupFileManager.writeTagGroup(updatedTagGroupData)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "更新标签组排序失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun reorderTagGroups(tagGroups: List<TagGroupData>) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                for ((index, tagGroup) in tagGroups.withIndex()) {
                    val tagGroupData = TagGroupFileManager.readTagGroup(tagGroup.id)
                    if (tagGroupData != null) {
                        val updatedTagGroupData = tagGroupData.copy(sortOrder = index * 1000)
                        TagGroupFileManager.writeTagGroup(updatedTagGroupData)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "重新排序标签组失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    suspend fun getTagsByTagGroupId(tagGroupId: Long): List<TagEntity> {
        return try {
            val tagGroupData = TagGroupFileManager.readTagGroup(tagGroupId)
            if (tagGroupData == null) {
                return emptyList()
            }
            val allTags = com.example.yumoflatimagemanager.data.model.TagFileManager.getAllTags()
            allTags
                .filter { tagGroupData.tagIds.contains(it.id) }
                .map { it.toTagEntity() }
        } catch (e: Exception) {
            e.printStackTrace()
            println("ERROR: 获取标签组下的标签失败 - 标签组ID: $tagGroupId, 错误: ${e.message}")
            emptyList()
        }
    }

    suspend fun getTagGroupsByTagId(tagId: Long): List<TagGroupData> {
        return try {
            TagGroupFileManager.getTagGroupsByTagId(tagId)
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    // ==================== 持久化（内联 TagPersistenceManager） ====================

    fun saveTagDrawerScrollPosition(index: Int) {
        tagState.updateTagDrawerScrollIndex(index)
        val tagConfig = ConfigManager.readTagConfig()
        tagConfig.tagDrawerScrollIndex = index
        ConfigManager.writeTagConfig(tagConfig)
    }

    fun restoreTagDrawerScrollPosition(): Int {
        val tagConfig = ConfigManager.readTagConfig()
        val index = tagConfig.tagDrawerScrollIndex
        tagState.updateTagDrawerScrollIndex(index)
        return index
    }

    fun restoreTagFilters() {
        val tagConfig = ConfigManager.readTagConfig()
        tagState.updateActiveTagFilterIds(tagConfig.activeTagFilterIds)
    }

    fun restoreAllTagStates() {
        val tagConfig = ConfigManager.readTagConfig()
        tagState.updateActiveTagFilterIds(tagConfig.activeTagFilterIds)
        tagState.updateExcludedTagIds(tagConfig.excludedTagIds)
        tagState.updateExpandedTagIds(tagConfig.expandedTagIds)
        tagState.updateExpandedReferencedTagIds(tagConfig.expandedReferencedTagIds)
        val index = tagConfig.tagDrawerScrollIndex
        tagState.updateTagDrawerScrollIndex(index)
        val savedGroupId = tagConfig.selectedTagGroupId?.let { if (it == 0L) null else it }
        tagState.setTagGroupSelection(savedGroupId)
    }

    fun resetAllTagStates() {
        tagState.resetAllStates()
        val tagConfig = ConfigManager.readTagConfig()
        tagConfig.activeTagFilterIds = emptySet()
        tagConfig.excludedTagIds = emptySet()
        tagConfig.expandedTagIds = emptySet()
        tagConfig.expandedReferencedTagIds = emptySet()
        tagConfig.tagDrawerScrollIndex = 0
        tagConfig.selectedTagGroupId = 1L
        ConfigManager.writeTagConfig(tagConfig)
        clearFilterCache()
    }

    // ==================== 缺失的方法补充 ====================

    fun triggerTagReferenceRefresh() {
        tagState.triggerTagReferenceRefresh()
    }

    fun showReferenceTagSortDialogForParent(parentTag: TagWithChildren) {
        dialogState.showReferenceTagSortDialog(parentTag)
    }

    fun hideReferenceTagSortDialog() = dialogState.hideReferenceTagSortDialog()

    fun showResetConfirmationDialog() = dialogState.showResetConfirmation()

    fun hideResetConfirmationDialog() = dialogState.hideResetConfirmation()

    fun toggleTagSelection(tagId: Long) {
        dialogState.toggleTagSelectionForOperation(tagId)
    }

    fun clearTagSelection() = dialogState.clearTagSelection()

    fun clearAllTagFilters() {
        tagState.clearAllFilters()
        clearFilterCache()
    }

    fun saveCurrentTagState() {
        val tagConfig = ConfigManager.readTagConfig()
        tagConfig.activeTagFilterIds = tagState.activeTagFilterIds
        tagConfig.excludedTagIds = tagState.excludedTagIds
        tagConfig.expandedTagIds = tagState.expandedTagIds
        tagConfig.expandedReferencedTagIds = tagState.expandedReferencedTagIds
        tagConfig.tagDrawerScrollIndex = tagState.tagDrawerScrollIndex
        tagConfig.selectedTagGroupId = tagState.selectedTagGroupId ?: 0L
        ConfigManager.writeTagConfig(tagConfig)
    }

    // ==================== 辅助方法 ====================

    suspend fun getTagNameById(tagId: Long): String? {
        return try {
            tagRepo.getTagById(tagId)?.name
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    suspend fun getAllTagsWithChildren(): List<TagWithChildren> {
        return try {
            tagRepo.observeRootTags().first()
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    suspend fun getTagWithChildrenForUi(tagId: Long): TagWithChildren? {
        return try {
            tagRepo.getTagById(tagId)?.let { tag ->
                val children = tagRepo.getTagsByParentId(tagId)
                val tagReferences = tagRepo.getTagReferences(tagId)
                val tagReferenceEntities = tagReferences.map { ref ->
                    TagReferenceEntity(
                        parentTagId = tagId,
                        childTagId = ref.tag.id,
                        sortOrder = ref.referenceSortOrder
                    )
                }
                TagWithChildren(tag, children, tagReferenceEntities)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    // ==================== 内联私有方法: TagCrudManager ====================

    private fun validateTagName(name: String): String? {
        if (name.isBlank()) {
            return "标签名称不能为空"
        }
        return null
    }

    private fun addTagImmediate(name: String, onSuccess: (Long) -> Unit, onError: (String) -> Unit) {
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

        viewModelScope.launch {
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

    private fun renameTagInternal(tag: TagEntity, newName: String) {
        val trimmedNewName = newName.trim()
        if (trimmedNewName.isBlank()) return

        val validationError = validateTagName(trimmedNewName)
        if (validationError != null) {
            viewModelScope.launch(Dispatchers.Main) {
                Toast.makeText(context, validationError, Toast.LENGTH_SHORT).show()
            }
            return
        }

        debounceHelper.debounce("rename_tag_${tag.id}_${trimmedNewName}", 500) {
            try {
                tagRepo.renameTag(tag.id, trimmedNewName, tag.parentId)
            } catch (e: Exception) {
                println("ERROR: 重命名标签失败: ${e.message}")
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "重命名失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun deleteTagInternal(tag: TagEntity, onStatisticsUpdate: (Long) -> Unit) {
        debounceHelper.debounce("delete_tag_${tag.id}", 500) {
            try {
                if (tagState.activeTagFilterIds.contains(tag.id)) {
                    tagState.removeActiveTagFilterId(tag.id)
                }
                TagGroupFileManager.removeTagFromAllTagGroups(tag.id)
                tagRepo.deleteTag(tag.id)
                onStatisticsUpdate(tag.id)
                if (tag.parentId != null) {
                    onStatisticsUpdate(tag.parentId)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "删除失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun deleteTagWithUndoInternal(
        tag: TagEntity,
        onStatisticsUpdate: (Long) -> Unit
    ) {
        undoDeleteJob?.cancel()

        if (tagState.activeTagFilterIds.contains(tag.id)) {
            tagState.removeActiveTagFilterId(tag.id)
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val mediaPaths = tagRepo.getMediaPathsByAnyTag(listOf(tag.id))
                val childReferences = tagRepo.getTagReferences(tag.id)
                    .map { ref -> TagReferenceEntity(tag.id, ref.tag.id) }
                val parentReferences = tagRepo.getTagReferencesByChildId(tag.id)
                val childTags = tagRepo.getTagsByParentId(tag.id)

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
                    childTags = childTags
                )

                TagGroupFileManager.removeTagFromAllTagGroups(tag.id)
                tagRepo.deleteTag(tag.id)

                onStatisticsUpdate(tag.id)
                if (tag.parentId != null) {
                    onStatisticsUpdate(tag.parentId)
                }

                withContext(Dispatchers.Main) {
                    dialogState.setDeletedTagCache(deletedTagCache)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                TagGroupFileManager.removeTagFromAllTagGroups(tag.id)
                tagRepo.deleteTag(tag.id)
                onStatisticsUpdate(tag.id)
                if (tag.parentId != null) {
                    onStatisticsUpdate(tag.parentId)
                }
                withContext(Dispatchers.Main) {
                    dialogState.clearDeletedTagCache()
                }
            }
        }

        undoDeleteJob = viewModelScope.launch {
            delay(5000)
            dialogState.hideUndoDeleteMessage()
            dialogState.clearDeletedTagCache()
        }
    }

    private fun undoDeleteTagInternal(onStatisticsUpdate: (Long) -> Unit) {
        undoDeleteJob?.cancel()

        val cache = dialogState.recentlyDeletedTag ?: return

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val newTagId = tagRepo.createTag(cache.tag.name, cache.tag.parentId)

                cache.associatedMediaPaths.forEach { mediaPath ->
                    try {
                        tagRepo.addTagToMedia(mediaPath, newTagId)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }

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

                onStatisticsUpdate(newTagId)
                if (cache.tag.parentId != null) {
                    onStatisticsUpdate(cache.tag.parentId)
                }

                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "已恢复标签 ${cache.tag.name}", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "恢复标签失败: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }

        dialogState.clearDeletedTagCache()
    }

    private suspend fun addTagReferenceInternal(parentTagId: Long, childTagId: Long): Boolean {
        return try {
            val success = tagRepo.addTagReference(parentTagId, childTagId)
            if (success) {
                tagState.triggerTagReferenceRefresh()
            }
            success
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private suspend fun removeTagReferenceInternal(parentTagId: Long, childTagId: Long) {
        try {
            tagRepo.removeTagReference(parentTagId, childTagId)
            tagState.triggerTagReferenceRefresh()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private suspend fun getAvailableTagsForReference(parentTagId: Long): List<TagEntity> {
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

    // ==================== 内联私有方法: TagStatisticsManager ====================

    private suspend fun calculateUntaggedStatistics(): TagStatistics {
        val taggedPaths = tagRepo.getAllTaggedMediaPaths()
        val allMediaImages = mediaContentManager.allImages + mediaContentManager.allVideos + mediaContentManager.allPrivateImages
        val allImagePaths = allMediaImages.map { it.uri.toString() }
        val untaggedPaths = allImagePaths.filter { !taggedPaths.contains(it) }
        return TagStatistics(
            tagId = -1L,
            directImageCount = untaggedPaths.size,
            totalImageCount = untaggedPaths.size,
            referencedCount = 0
        )
    }

    private fun clearTagStatisticsCacheForTag(tagId: Long) {
        tagStatisticsCache.remove(tagId)
        statisticsUpdateJobs[tagId]?.cancel()
        statisticsUpdateJobs.remove(tagId)

        updateTagStatistics(tagId)

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val parentTagIds = tagRepo.getParentTagIds(tagId)
                parentTagIds.forEach { parentTagId ->
                    tagStatisticsCache.remove(parentTagId)
                    statisticsUpdateJobs[parentTagId]?.cancel()
                    statisticsUpdateJobs.remove(parentTagId)
                    updateTagStatistics(parentTagId)
                }
            } catch (e: Exception) {
                Log.e("TagStatisticsManager", "更新父标签统计信息失败", e)
            }
        }
    }

    // ==================== 内联私有方法: TagSortManager ====================

    private suspend fun insertTagAtPositionInGroup(
        groupTags: List<TagWithChildren>,
        fromIndex: Int,
        toIndex: Int,
        isWithReferences: Boolean
    ) {
        if (fromIndex == toIndex) return

        val movedTag = groupTags[fromIndex]
        val baseSortOrder = if (isWithReferences) 1000 else 100000
        val newSortOrder = baseSortOrder + toIndex * 1000

        tagRepo.updateTagSort(movedTag.tag.id, newSortOrder)
        println("DEBUG: 分组内更新标签 ${movedTag.tag.name} 的排序值为 $newSortOrder")

        groupTags.forEachIndexed { index, tagWithChildren ->
            if (index != fromIndex) {
                val adjustedIndex = if (index > fromIndex && index <= toIndex) index - 1
                else if (index < fromIndex && index >= toIndex) index + 1
                else index

                val adjustedSortOrder = baseSortOrder + adjustedIndex * 1000
                tagRepo.updateTagSort(tagWithChildren.tag.id, adjustedSortOrder)
                println("DEBUG: 分组内调整标签 ${tagWithChildren.tag.name} 的排序值为 $adjustedSortOrder")
            }
        }
    }

    private suspend fun insertTagAtPosition(
        tags: List<TagWithChildren>,
        fromIndex: Int,
        toIndex: Int
    ) {
        if (fromIndex == toIndex) return

        val movedTag = tags[fromIndex]

        val newSortOrder = when {
            toIndex == 0 -> {
                val firstTag = tags[0]
                firstTag.tag.sortOrder - 1000
            }
            toIndex >= tags.size - 1 -> {
                val lastTag = tags[tags.size - 1]
                lastTag.tag.sortOrder + 1000
            }
            toIndex < fromIndex -> {
                val targetTag = tags[toIndex]
                targetTag.tag.sortOrder - 500
            }
            else -> {
                val targetTag = tags[toIndex]
                targetTag.tag.sortOrder - 500
            }
        }

        tagRepo.updateTagSort(movedTag.tag.id, newSortOrder)
        println("DEBUG: 更新标签 ${movedTag.tag.name} 的排序值为 $newSortOrder")

        updateAffectedTagsSortOrderForInsertion(tags, fromIndex, toIndex)
        redistributeAllTagSortOrders()
    }

    private suspend fun updateAffectedTagsSortOrderForInsertion(
        tags: List<TagWithChildren>,
        fromIndex: Int,
        toIndex: Int
    ) {
        when {
            toIndex == 0 -> {
                tags.forEachIndexed { i, tagWithChildren ->
                    if (i != fromIndex) {
                        val newSortOrder = tagWithChildren.tag.sortOrder + 1000
                        tagRepo.updateTagSort(tagWithChildren.tag.id, newSortOrder)
                        println("DEBUG: 插入到第一个位置 - 更新标签 ${tagWithChildren.tag.name} 的排序值为 $newSortOrder")
                    }
                }
            }
            toIndex >= tags.size - 1 -> {
                println("DEBUG: 插入到最后一个位置 - 其他标签排序值保持不变")
            }
            toIndex < fromIndex -> {
                tags.forEachIndexed { i, tagWithChildren ->
                    if (i >= toIndex && i < fromIndex) {
                        val newSortOrder = tagWithChildren.tag.sortOrder + 1000
                        tagRepo.updateTagSort(tagWithChildren.tag.id, newSortOrder)
                        println("DEBUG: 向前插入 - 更新标签 ${tagWithChildren.tag.name} 的排序值为 $newSortOrder")
                    }
                }
            }
            else -> {
                tags.forEachIndexed { i, tagWithChildren ->
                    if (i > fromIndex && i <= toIndex) {
                        val newSortOrder = tagWithChildren.tag.sortOrder - 1000
                        tagRepo.updateTagSort(tagWithChildren.tag.id, newSortOrder)
                        println("DEBUG: 向后插入 - 更新标签 ${tagWithChildren.tag.name} 的排序值为 $newSortOrder")
                    }
                }
            }
        }
    }

    private suspend fun redistributeAllTagSortOrders() {
        try {
            val allTags = tagRepo.getAllTags().first()
            val sortedTags = allTags.sortedBy { it.sortOrder }

            sortedTags.forEachIndexed { index, tag ->
                val newSortOrder = index * 10000
                tagRepo.updateTagSort(tag.id, newSortOrder)
                println("DEBUG: 重新分配标签 ${tag.name} 的排序值为 $newSortOrder")
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // ==================== 内联私有方法: TagFilterManager ====================

    private suspend fun applyActiveFilters(
        images: List<ImageItem>,
        filters: Set<Long>
    ): List<ImageItem> {
        try {
            if (filters.contains(-1L)) {
                val taggedPaths = tagRepo.getAllTaggedMediaPaths()
                val taggedPathSet = taggedPaths.toHashSet()
                val untaggedImages = images.filter { !taggedPathSet.contains(it.uri.toString()) }
                return if (filters.size == 1) untaggedImages else untaggedImages
            }

            val effectiveTagIdsPerFilter: List<Set<Long>> = filters
                .filter { it != -1L }
                .map { tagId ->
                    try {
                        val descendants = tagRepo.getDescendantTagIds(tagId)
                        (descendants + tagId).toSet()
                    } catch (e: Exception) {
                        Log.e("TagFilterManager", "获取标签后代失败: tagId=$tagId, ${e.message}")
                        setOf(tagId)
                    }
                }

            if (effectiveTagIdsPerFilter.isEmpty()) {
                return images
            }

            var intersection: Set<String>? = null
            for (tagIdSet in effectiveTagIdsPerFilter) {
                try {
                    val paths = tagRepo.getMediaPathsByAnyTag(tagIdSet.toList())
                    val pathSet = paths.toHashSet()
                    intersection = if (intersection == null) pathSet else intersection.intersect(pathSet)
                    if (intersection.isEmpty()) break
                } catch (e: Exception) {
                    Log.e("TagFilterManager", "获取标签媒体路径失败: ${e.message}")
                }
            }

            val finalSet = intersection ?: emptySet()
            return images.filter { finalSet.contains(it.uri.toString()) }
        } catch (e: Exception) {
            Log.e("TagFilterManager", "应用激活过滤失败: ${e.message}", e)
            return images
        }
    }

    private suspend fun applyExcludeFilters(
        images: List<ImageItem>,
        excludes: Set<Long>
    ): List<ImageItem> {
        try {
            Log.d("TagFilterManager", "应用排除过滤：excludes=$excludes, 当前图片数=${images.size}")

            val excludedPaths = mutableSetOf<String>()

            for (excludeTagId in excludes) {
                try {
                    if (excludeTagId == -1L) {
                        Log.d("TagFilterManager", "处理排除未分类标签")
                        val taggedPaths = tagRepo.getAllTaggedMediaPaths()
                        val taggedPathSet = taggedPaths.toHashSet()
                        Log.d("TagFilterManager", "已标记路径数：${taggedPaths.size}")
                        val result = images.filter { taggedPathSet.contains(it.uri.toString()) }
                        Log.d("TagFilterManager", "排除未分类后剩余图片数：${result.size}")
                        return result
                    }

                    val descendants = tagRepo.getDescendantTagIds(excludeTagId)
                    val allExcludeTagIds = (descendants + excludeTagId).toSet()
                    val paths = tagRepo.getMediaPathsByAnyTag(allExcludeTagIds.toList())
                    excludedPaths.addAll(paths)
                    Log.d("TagFilterManager", "排除标签 ID=$excludeTagId, 获取到 ${paths.size} 个路径")
                } catch (e: Exception) {
                    Log.e("TagFilterManager", "获取排除标签数据失败：tagId=$excludeTagId, ${e.message}")
                }
            }

            val result = images.filter { !excludedPaths.contains(it.uri.toString()) }
            Log.d("TagFilterManager", "排除过滤后剩余图片数：${result.size}")
            return result
        } catch (e: Exception) {
            Log.e("TagFilterManager", "应用排除过滤失败: ${e.message}", e)
            return images
        }
    }

    // ==================== 内联私有方法: TagPersistenceManager ====================

    private fun saveTagGroupSelection(selectedGroupId: Long?) {
        val tagConfig = ConfigManager.readTagConfig()
        tagConfig.selectedTagGroupId = selectedGroupId ?: 0L
        ConfigManager.writeTagConfig(tagConfig)
    }

    private fun getSavedTagGroupId(): Long? {
        val tagConfig = ConfigManager.readTagConfig()
        return tagConfig.selectedTagGroupId?.let { if (it == 0L) null else it }
    }

    private fun saveActiveTagFilters() {
        val tagConfig = ConfigManager.readTagConfig()
        tagConfig.activeTagFilterIds = tagState.activeTagFilterIds
        ConfigManager.writeTagConfig(tagConfig)
    }

    private fun saveExcludedTags() {
        val tagConfig = ConfigManager.readTagConfig()
        tagConfig.excludedTagIds = tagState.excludedTagIds
        ConfigManager.writeTagConfig(tagConfig)
    }

    private fun saveExpandedTags() {
        val tagConfig = ConfigManager.readTagConfig()
        tagConfig.expandedTagIds = tagState.expandedTagIds
        ConfigManager.writeTagConfig(tagConfig)
    }

    private fun saveExpandedReferencedTags() {
        val tagConfig = ConfigManager.readTagConfig()
        tagConfig.expandedReferencedTagIds = tagState.expandedReferencedTagIds
        ConfigManager.writeTagConfig(tagConfig)
    }

    // ==================== 生命周期 ====================

    override fun onCleared() {
        super.onCleared()
        clearTagStatisticsCache()
        clearDeletedTagCache()
    }
}
