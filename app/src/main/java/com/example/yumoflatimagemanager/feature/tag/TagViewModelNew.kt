package com.example.yumoflatimagemanager.feature.tag

import android.content.Context
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagStatistics
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.data.model.TagGroupData
import com.example.yumoflatimagemanager.data.model.TagGroupFileManager
import com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.domain.usecase.ObserveTagsUseCase
import com.example.yumoflatimagemanager.feature.tag.manager.TagCrudManager
import com.example.yumoflatimagemanager.feature.tag.manager.TagFilterManager
import com.example.yumoflatimagemanager.feature.tag.manager.TagPersistenceManager
import com.example.yumoflatimagemanager.feature.tag.manager.TagSortManager
import com.example.yumoflatimagemanager.feature.tag.manager.TagStatisticsManager
import com.example.yumoflatimagemanager.feature.tag.model.BatchResult
import com.example.yumoflatimagemanager.feature.tag.model.DeletedTagGroupCache
import com.example.yumoflatimagemanager.feature.tag.model.TagBatchAddResult
import com.example.yumoflatimagemanager.feature.tag.model.TagFlashResult
import com.example.yumoflatimagemanager.feature.tag.state.TagDialogState
import com.example.yumoflatimagemanager.feature.tag.state.TagState
import com.example.yumoflatimagemanager.media.MediaContentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * 标签 ViewModel - 协调器模式
 * 组合各个功能管理器，提供统一的API给UI层
 */
class TagViewModelNew(
    private val context: Context,
    private val mediaContentManager: MediaContentManager,
    tagRepository: TagRepository? = null,
    /**
     * 云图按需下载器（阶段二 T3）：给未下载的云图打标签前，先把它落地成本地文件，
     * 才能算出与档案一致的内容哈希。可空：无云能力时跳过（云图会打标签失败）。
     */
    private val cloudDownloaderProvider: (() -> com.example.yumoflatimagemanager.sync.media.MediaCloudDownloader)? = null
) : ViewModel() {

    // 数据库和仓库（ADR 0014：与 MainViewModel 共享同一 FileTagRepositoryImpl 实例，未注入时才自建）
    private val db by lazy { com.example.yumoflatimagemanager.data.local.AppDatabase.get(context) }
    private val tagRepo: TagRepository = tagRepository ?: FileTagRepositoryImpl(db.tagDao(), context)
    
    // 状态管理
    val tagState = TagState()
    val dialogState = TagDialogState()
    
    // 功能管理器
    private val crudManager = TagCrudManager(context, tagRepo, tagState, dialogState, viewModelScope)
    private val filterManager = TagFilterManager(tagRepo, tagState)
    private val statisticsManager = TagStatisticsManager(tagRepo, mediaContentManager, tagState, viewModelScope)
    private val sortManager = TagSortManager(tagRepo, viewModelScope)
    private val persistenceManager = TagPersistenceManager(tagState)
    private var undoDeleteTagGroupJob: Job? = null
    
    // 标签流
    val tagsFlow: Flow<List<com.example.yumoflatimagemanager.data.local.TagWithChildren>> = ObserveTagsUseCase(tagRepo).invoke()
    
    // 标签组流 - 从文件系统获取
    val tagGroupsFlow: Flow<List<TagGroupData>> = flow {
        // 初始加载
        emit(getAllTagGroupsFromFiles())
        
        // 监听标签组变化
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
            
            // 恢复上次选中的标签组：若不存在则回退到默认或第一个
            val savedGroupId = persistenceManager.getSavedTagGroupId()
            val targetGroupId = when {
                // 已保存且存在 -> 选中
                savedGroupId != null && allTagGroups.any { it.id == savedGroupId } -> savedGroupId
                // 未保存（null）-> 保持 null
                savedGroupId == null -> null
                // 保存的不存在 -> 回退默认/第一项，否则 null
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
    val pendingTagReferences: Map<Long, List<TagEntity>> get() = tagState.pendingTagReferences
    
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
    val parentTagForReferenceSort: com.example.yumoflatimagemanager.data.local.TagWithChildren? get() = dialogState.parentTagForReferenceSort
    val showReferenceTagSortDialog: Boolean get() = dialogState.showReferenceTagSortDialog
    
    // ==================== CRUD 操作（代理到 crudManager） ====================
    
    fun addTag(name: String, onSuccess: ((Long) -> Unit)? = null) = crudManager.addTag(name, onSuccess)
    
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
            crudManager.renameTag(tag, newName)
        }
        hideRenameTagDialog()
    }
    
    fun showDeleteTagDialog(tag: TagEntity) = dialogState.showDeleteDialog(tag)
    fun showDeleteTagDialog() = dialogState.showDeleteDialog()
    fun hideDeleteTagDialog() = dialogState.hideDeleteDialog()
    
    fun deleteTag() {
        dialogState.tagToDelete?.let { tag ->
            crudManager.deleteTag(tag) { tagId ->
                statisticsManager.updateTagStatistics(tagId)
            }
        }
        hideDeleteTagDialog()
    }
    
    fun deleteTagWithUndo(tag: TagEntity) {
        crudManager.deleteTagWithUndo(tag) { tagId ->
            statisticsManager.updateTagStatistics(tagId)
        }
    }
    
    fun undoDeleteTag() {
        crudManager.undoDeleteTag { tagId ->
            statisticsManager.updateTagStatistics(tagId)
        }
    }
    
    fun hideUndoDeleteMessage() = dialogState.hideUndoDeleteMessage()
    fun clearDeletedTagCache() = crudManager.clearDeletedTagCache()
    
    // ==================== 过滤操作（代理到 filterManager） ====================
    
    fun toggleTagFilter(tagId: Long) {
        filterManager.toggleTagFilter(tagId)
        persistenceManager.saveActiveTagFilters()
        persistenceManager.saveExcludedTags()
        // 更新未分类标签统计
        if (tagId == -1L) {
            statisticsManager.updateTagStatistics(-1L)
        }
    }
    
    fun toggleTagExclusion(tagId: Long) {
        filterManager.toggleTagExclusion(tagId)
        persistenceManager.saveExcludedTags()
    }
    
    fun clearTagExclusions() = filterManager.clearTagExclusions()
    fun clearTagFilters() = filterManager.clearTagFilters()
    fun clearFilterCache() = filterManager.clearFilterCache()
    
    suspend fun computeFilteredImages(
        currentImages: List<ImageItem>,
        filters: Set<Long> = activeTagFilterIds,
        excludes: Set<Long> = excludedTagIds
    ): List<ImageItem> = filterManager.computeFilteredImages(currentImages, filters, excludes)
    
    fun getFilteredImages(currentImages: List<ImageItem>): List<ImageItem> {
        return kotlinx.coroutines.runBlocking {
            filterManager.getFilteredImages(currentImages)
        }
    }
    
    fun getTagMediaPaths(tagId: Long): List<String> {
        return kotlinx.coroutines.runBlocking {
            filterManager.getTagMediaPaths(tagId)
        }
    }
    
    // ==================== 展开状态（代理到 tagState 和 persistenceManager） ====================
    
    // 展开/收起是纯 UI 偏好，只写 tagConfig（ADR 0019）。
    // 曾经这里还调 tagRepo.toggleTagExpanded() 去写 tag_<id>.json：那会重写整份标签档案（含全部
    // 哈希/地址/大小映射）并 emit tagChanges，让统计缓存与结构缓存整体失效，子标签被迫重新走
    // 「逐项读盘 + 全目录扫描」的慢路径。TagData.isExpanded 是只写不读的死字段，删除该调用零语义损失。
    private var expandedStateSaveJob: Job? = null

    fun toggleTagExpanded(tagId: Long) {
        tagState.toggleExpandedTagId(tagId)
        scheduleExpandedStateSave()
    }
    
    fun toggleReferencedTagExpanded(tagId: Long) {
        tagState.toggleExpandedReferencedTagId(tagId)
        scheduleExpandedStateSave()
    }

    // 连续展开多个标签只落盘一次；写盘切到 IO，避免主线程做整份 tagConfig 的序列化与覆盖写
    private fun scheduleExpandedStateSave() {
        expandedStateSaveJob?.cancel()
        expandedStateSaveJob = viewModelScope.launch {
            delay(400)
            val expanded = tagState.expandedTagIds
            val expandedReferenced = tagState.expandedReferencedTagIds
            withContext(Dispatchers.IO) {
                persistenceManager.saveExpandedTags(expanded, expandedReferenced)
            }
        }
    }
    
    // ==================== 标签引用管理（代理到 crudManager） ====================
    
    fun addTagReference(parentTagId: Long, childTagId: Long, messagePrefix: String = "已引用") {
        viewModelScope.launch {
            val tagName = try {
                tagRepo.getTagById(childTagId)?.name ?: "未知标签"
            } catch (e: Exception) {
                "标签"
            }
            val success = crudManager.addTagReference(parentTagId, childTagId)
            if (!success) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        context,
                        "添加引用失败：检测到自循环/祖先-子孙循环",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } else {
                statisticsManager.updateTagStatistics(parentTagId)
                statisticsManager.updateTagStatistics(childTagId)
                withContext(Dispatchers.Main) {
                    dialogState.showTagReferenceSnackbar("$messagePrefix $tagName")
                }
            }
        }
    }
    
    /**
     * 在引用对话框中创建新标签并添加引用（乐观更新）
     * 立即关闭弹窗，后台完成创建+引用
     */
    fun createTagAndReferenceImmediate(parentTagId: Long, tagName: String, onDismiss: () -> Unit) {
        val trimmedName = tagName.trim()
        if (trimmedName.isBlank()) return
        
        // 乐观更新：立即把pending引用加入状态
        val tempPendingTag = TagEntity(id = -System.currentTimeMillis(), name = trimmedName)
        tagState.addPendingReference(parentTagId, tempPendingTag)
        
        // 立即关闭弹窗
        hideAddTagReferenceDialog()
        
        // 后台创建标签+添加引用
        crudManager.addTagImmediate(
            name = trimmedName,
            onSuccess = { tagId ->
                // 移除pending，添加真实引用
                tagState.removePendingReference(parentTagId, tempPendingTag.id)
                addTagReference(parentTagId, tagId, messagePrefix = "创建并引用")
            },
            onError = { errorMsg ->
                // 失败回滚
                tagState.removePendingReference(parentTagId, tempPendingTag.id)
                android.widget.Toast.makeText(context, errorMsg, android.widget.Toast.LENGTH_SHORT).show()
            }
        )
    }
    
    fun removeTagReference(parentTagId: Long, childTagId: Long) {
        viewModelScope.launch {
            crudManager.removeTagReference(parentTagId, childTagId)
            statisticsManager.updateTagStatistics(parentTagId)
            statisticsManager.updateTagStatistics(childTagId)
        }
    }
    
    fun showAddTagReferenceDialog(parentTagId: Long) {
        viewModelScope.launch {
            val availableTags = crudManager.getAvailableTagsForReference(parentTagId)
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

            // 云图未下载 → 先落地（算得出内容哈希才能打标签）
            val localTargets = resolveCloudTargets(targets, "打标签")

            val result = batchAddTagToMedia(localTargets, tagId)
            val addedCount = result.addedMediaPaths.size
            val skippedCount = result.skippedMediaPaths.size

            // 统计刷新由 tagChanges 事件驱动（ADR 0014），无需手动失效

            withContext(Dispatchers.Main) {
                val message = when {
                    result.failureCount > 0 && addedCount > 0 -> "已添加${addedCount}张图片到${tagName}，${skippedCount}张已存在，${result.failureCount}张失败"
                    result.failureCount > 0 -> "添加失败：${tagName}标签添加失败"
                    addedCount > 0 && skippedCount > 0 -> "已添加${addedCount}张图片到${tagName}，${skippedCount}张已存在"
                    addedCount > 0 -> "已添加${addedCount}张图片到${tagName}"
                    else -> "选中的图片都已有标签 ${tagName}"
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

            // 统计刷新由 tagChanges 事件驱动（ADR 0014），无需手动失效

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
    
    /**
     * 若选集含未下载云图，先静默下载落地（阶段二 T3），返回"本地化"的列表。
     * 下载完成后由 [com.example.yumoflatimagemanager.sync.media.CloudTagLinker] 立即登记 cloudId 槽。
     * 无下载器或下载失败时，云图项被剔除（不会静默打上错误的标签）。
     */
    private suspend fun resolveCloudTargets(targets: List<ImageItem>, action: String): List<ImageItem> {
        if (targets.none { it.isCloudOnly }) return targets
        val downloader = cloudDownloaderProvider?.invoke() ?: return targets.filterNot { it.isCloudOnly }
        val cloudCount = targets.count { it.isCloudOnly }
        withContext(Dispatchers.Main) {
            Toast.makeText(context, "正在下载 $cloudCount 张云图以便$action…", Toast.LENGTH_SHORT).show()
        }
        return downloader.ensureLocal(targets)
    }

    private suspend fun batchAddTagToMedia(images: List<ImageItem>, tagId: Long): TagBatchAddResult {
        val addedPaths = mutableListOf<String>()
        val skippedPaths = mutableListOf<String>()
        var failureCount = 0
        val batchSize = 20
        val batches = images.chunked(batchSize)
        
        for (batch in batches) {
            for (image in batch) {
                val uri = image.uri.toString()
                try {
                    val added = tagRepo.addTagToMedia(uri, tagId)
                    if (added) addedPaths.add(uri) else skippedPaths.add(uri)
                } catch (e: Exception) {
                    failureCount++
                    println("ERROR: 添加标签失败 - 图片: ${image.uri}, 标签ID: $tagId, 错误: ${e.message}")
                }
            }
        }
        
        return TagBatchAddResult(addedPaths, skippedPaths, failureCount)
    }

    /**
     * 批量给选中图片添加多个标签，聚合新增/已存在/失败结果，用于闪烁反馈与文案
     */
    suspend fun addTagsToSelectedImagesBatch(tagIds: List<Long>, targets: List<ImageItem>): TagFlashResult = withContext(Dispatchers.IO) {
        val greenUris = mutableSetOf<String>()
        val redUris = mutableSetOf<String>()
        var failureCount = 0
        val tagNames = mutableListOf<String>()
        // 云图未下载 → 先落地（只需一次，多标签共用同一批本地项）
        val localTargets = resolveCloudTargets(targets, "打标签")
        for (tagId in tagIds) {
            if (tagId == -1L) continue
            val tagName = try {
                tagRepo.getTagById(tagId)?.name ?: "未知标签"
            } catch (e: Exception) {
                "标签"
            }
            val result = batchAddTagToMedia(localTargets, tagId)
            greenUris.addAll(result.addedMediaPaths)
            redUris.addAll(result.skippedMediaPaths)
            failureCount += result.failureCount
            // 统计刷新由 tagChanges 事件驱动（ADR 0014），无需手动失效
            tagNames.add(tagName)
        }
        val green = greenUris
        val red = redUris - greenUris
        TagFlashResult(green, red, failureCount, tagNames)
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
    
    // ==================== 统计信息（代理到 statisticsManager） ====================
    
    fun updateTagStatistics(tagId: Long) = statisticsManager.updateTagStatistics(tagId)
    fun updateTagStatistic(tagId: Long, statistic: TagStatistics) = tagState.updateTagStatistic(tagId, statistic)
    fun updateTagStatisticsBatch(tagIds: List<Long>) = statisticsManager.updateTagStatisticsBatch(tagIds)
    fun updateTagStatisticsBatchIfNeeded(tagIds: List<Long>) = statisticsManager.updateTagStatisticsBatchIfNeeded(tagIds)
    fun updateAllTagStatistics() = statisticsManager.updateAllTagStatistics()
    fun clearTagStatisticsCache() = statisticsManager.clearTagStatisticsCache()
    
    // ==================== 排序管理（代理到 sortManager） ====================
    
    fun moveTag(fromIndex: Int, toIndex: Int, tags: List<TagWithChildren>) {
        sortManager.moveTag(fromIndex, toIndex, tags)
    }
    
    fun moveTagInGroup(fromIndex: Int, toIndex: Int, groupTags: List<TagWithChildren>, isWithReferences: Boolean) {
        sortManager.moveTagInGroup(fromIndex, toIndex, groupTags, isWithReferences)
    }
    
    fun moveChildTag(parentTagId: Long, fromIndex: Int, toIndex: Int) {
        sortManager.moveChildTag(parentTagId, fromIndex, toIndex)
    }
    
    fun checkAndFixAllSortOrders() {
        sortManager.checkAndFixAllSortOrders()
    }
    
    // ==================== 标签组管理 ====================
    
    // 从文件系统获取所有标签组
    private fun getAllTagGroupsFromFiles(): List<TagGroupData> {
        return TagGroupFileManager.getAllTagGroups()
    }
    
    // 标签组状态操作
    fun selectTagGroup(groupId: Long) {
        tagState.selectTagGroup(groupId)
        persistenceManager.saveTagGroupSelection(tagState.selectedTagGroupId)
    }

    fun setTagGroupSelection(groupId: Long?) {
        tagState.setTagGroupSelection(groupId)
        persistenceManager.saveTagGroupSelection(groupId)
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
    
    // 标签组CRUD操作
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
        if (tagGroup.isDefault) return // 不可删除默认组
        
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
    
    // 标签组与标签关联管理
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
    
    // 标签组排序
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
    
    // 标签组拖拽排序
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
    
    // 获取标签组下的标签
    suspend fun getTagsByTagGroupId(tagGroupId: Long): List<com.example.yumoflatimagemanager.data.local.TagEntity> {
        return try {
            // 从文件系统获取标签组数据
            val tagGroupData = TagGroupFileManager.readTagGroup(tagGroupId)
            if (tagGroupData == null) {
                return emptyList()
            }
            
            // 从标签文件管理器获取所有标签
            val allTags = com.example.yumoflatimagemanager.data.model.TagFileManager.getAllTags()
            
            // 根据 tagIds 过滤并转换为 TagEntity
            return allTags
                .filter { tagGroupData.tagIds.contains(it.id) }
                .map { it.toTagEntity() }
        } catch (e: Exception) {
            e.printStackTrace()
            println("ERROR: 获取标签组下的标签失败 - 标签组ID: $tagGroupId, 错误: ${e.message}")
            emptyList()
        }
    }
    
    // 获取标签所属的标签组
    suspend fun getTagGroupsByTagId(tagId: Long): List<TagGroupData> {
        return try {
            TagGroupFileManager.getTagGroupsByTagId(tagId)
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }
    
    // ==================== 持久化（代理到 persistenceManager） ====================
    
    fun saveTagDrawerScrollPosition(index: Int) = persistenceManager.saveTagDrawerScrollPosition(index)
    fun restoreTagDrawerScrollPosition(): Int = persistenceManager.restoreTagDrawerScrollPosition()
    fun restoreTagFilters() = persistenceManager.restoreActiveTagFilters()
    fun restoreAllTagStates() = persistenceManager.restoreAllTagStates()
    fun resetAllTagStates() {
        persistenceManager.resetAllTagStates()
        filterManager.clearFilterCache()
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
        filterManager.clearTagFilters()
        filterManager.clearFilterCache()
    }
    
    fun saveCurrentTagState() = persistenceManager.saveAllTagStates()
    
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
    
    suspend fun getTagWithChildrenForUi(tagId: Long): com.example.yumoflatimagemanager.data.local.TagWithChildren? {
        return try {
            tagRepo.getTagById(tagId)?.let { tag ->
                val children = tagRepo.getTagsByParentId(tagId)
                val tagReferences = tagRepo.getTagReferences(tagId)
                val tagReferenceEntities = tagReferences.map { ref -> 
                    com.example.yumoflatimagemanager.data.local.TagReferenceEntity(
                        parentTagId = tagId, 
                        childTagId = ref.tag.id, 
                        sortOrder = ref.referenceSortOrder
                    )
                }
                com.example.yumoflatimagemanager.data.local.TagWithChildren(tag, children, tagReferenceEntities)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
    
    // ==================== 生命周期 ====================
    
    override fun onCleared() {
        super.onCleared()
        statisticsManager.clearTagStatisticsCache()
        crudManager.clearDeletedTagCache()
    }
}

