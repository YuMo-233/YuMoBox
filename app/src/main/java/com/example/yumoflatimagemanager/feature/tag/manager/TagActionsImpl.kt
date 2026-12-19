package com.example.yumoflatimagemanager.feature.tag.manager

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.feature.tag.TagActions
import com.example.yumoflatimagemanager.feature.tag.TagViewModelNew
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.utils.TagFlashTiming
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * [TagActions] 的实现：标签施加、筛选切换、引用维护、删除与统计。
 *
 * 依赖以 provider lambda 传入而非直接持有 MainViewModel：
 * ① 避免 feature 包反向依赖 ViewModel；② provider 在构造完成后才会被调用，
 * 因此可以安全地由宿主用 `{ self.xxx }` 兜住"实例尚未构造完"的时序（见 ADR 0023）。
 *
 * 日志 tag 仍沿用 "MainViewModel"，保持既有排查习惯（同 FilterEngine 的迁移约定）。
 */
class TagActionsImpl(
    private val contextProvider: () -> Context,
    private val scopeProvider: () -> CoroutineScope,
    private val tagViewModelProvider: () -> TagViewModelNew,
    private val tagRepoProvider: () -> TagRepository,
    private val selectedImagesProvider: () -> List<ImageItem>,
    private val tagsFlowProvider: () -> Flow<List<TagWithChildren>>,
    private val mediaContentManagerProvider: () -> MediaContentManager,
    private val onApplyTagFlash: (green: Set<String>, red: Set<String>) -> Long?,
    private val onApplyTagFlashClear: (batchId: Long) -> Unit,
    private val onInvalidateFilterCache: () -> Unit,
    private val onRemoveTagCover: (tagId: Long) -> Unit,
    private val onTagGroupSwitch: (tagId: Long, hasReferences: Boolean) -> Unit,
    private val onExitMultiSelect: () -> Unit
) : TagActions {

    private val tagVm get() = tagViewModelProvider()
    private val scope get() = scopeProvider()

    // ── 施加/移除标签 ────────────────────────────────────────────────

    override fun addTagToSelected(tagId: Long) {
        if (selectedImagesProvider().isEmpty()) return
        tagVm.addTagToSelectedImages(selectedImagesProvider(), tagId)
    }

    override fun removeTagFromSelected(tagId: Long) {
        if (selectedImagesProvider().isEmpty()) return
        tagVm.removeTagFromSelectedImages(selectedImagesProvider(), tagId)
    }

    override fun addTagToSelectedImages(tagId: Long) {
        if (tagId == -1L || selectedImagesProvider().isEmpty()) return
        tagVm.addTagToSelectedImages(selectedImagesProvider(), tagId)
        tagVm.hideTagSelectionDialog()
    }

    override fun removeTagFromSelectedImages(tagId: Long) {
        if (tagId == -1L || selectedImagesProvider().isEmpty()) return
        tagVm.removeTagFromSelectedImages(selectedImagesProvider(), tagId)
        tagVm.hideTagSelectionDialog()
    }

    override fun addSelectedTagsToImages() {
        if (tagVm.selectedTagIdsForOperation.isEmpty() || selectedImagesProvider().isEmpty()) return
        val targets = selectedImagesProvider()
        val tagIds = tagVm.selectedTagIdsForOperation.filter { it != -1L }
        scope.launch {
            val result = tagVm.addTagsToSelectedImagesBatch(tagIds, targets)
            // item334：辉光按「批次号」下发。setTagFlash 返回本批批次号（空批返回 null）；
            // 定时器带着这个号到期，只清自己那批，重叠的下一批不受影响。
            val batchId = withContext(Dispatchers.Main) {
                val newBatchId = setTagFlash(result.greenUris, result.redUris)
                val addedCount = result.greenUris.size
                val skippedCount = result.redUris.size
                val names = result.tagNames.joinToString("、")
                val message = when {
                    result.failureCount > 0 && addedCount > 0 ->
                        "已添加${addedCount}张图片到${names}，${skippedCount}张已存在，${result.failureCount}张失败"
                    result.failureCount > 0 -> "添加失败：${names}"
                    addedCount > 0 && skippedCount > 0 ->
                        "已添加${addedCount}张图片到${names}，${skippedCount}张已存在"
                    addedCount > 0 -> "已添加${addedCount}张图片到${names}"
                    else -> "选中的图片都已有标签 ${names}"
                }
                AppMessageBus.show(message)
                newBatchId
            }
            tagVm.clearTagSelection()
            tagVm.hideTagSelectionDialog()
            // 打标签结束即退出多选：先退出，再让边框闪烁自己播完（闪烁在非多选列表里照常渲染）
            onExitMultiSelect()
            // 等闪烁淡出播完再清（时长见 TagFlashTiming，是历史 4 秒的 2.5 倍）
            if (batchId != null) {
                launch {
                    delay(TagFlashTiming.CLEAR_AFTER_MILLIS)
                    clearTagFlash(batchId)
                }
            }
        }
    }

    override fun removeSelectedTagsFromImages() {
        if (tagVm.selectedTagIdsForOperation.isEmpty() || selectedImagesProvider().isEmpty()) return
        val tagIds = tagVm.selectedTagIdsForOperation
        scope.launch {
            tagIds.forEach { tagId ->
                if (tagId != -1L) {
                    tagVm.removeTagFromSelectedImages(selectedImagesProvider(), tagId)
                }
            }
            tagVm.clearTagSelection()
            tagVm.hideTagSelectionDialog()
            // 移除标签结束，退出多选
            onExitMultiSelect()
        }
    }

    // ── 筛选与排除 ──────────────────────────────────────────────────

    override fun toggleTagFilter(tagId: Long) {
        // 先委托给 TagViewModelNew 处理状态更新
        tagVm.toggleTagFilter(tagId)
        onInvalidateFilterCache()

        // === 被动迁移触发器 ===
        // 当启用标签过滤时，检查是否需要迁移
        if (tagVm.activeTagFilterIds.contains(tagId)) {
            triggerPassiveMigration(tagId)
        }
    }

    override fun toggleTagExclusion(tagId: Long) {
        tagVm.toggleTagExclusion(tagId)
        onInvalidateFilterCache()
    }

    override fun clearTagFilters() {
        tagVm.clearAllTagFilters()
        // 持久化清除的标签状态，确保在页面切换或重启后也生效
        tagVm.saveCurrentTagState()
        // 清理过滤缓存并触发过滤更新，避免视觉与实际过滤不一致
        onInvalidateFilterCache()
    }

    /**
     * 触发被动迁移：用户访问（启用过滤）标签时检查并迁移旧数据（路径 → 内容哈希）。
     * 纯后台任务，不阻塞 UI。
     */
    private fun triggerPassiveMigration(tagId: Long) {
        Log.d("MainViewModel", "=== 开始触发被动迁移 tagId=$tagId ===")
        scope.launch(Dispatchers.IO) {
            try {
                // 1. 获取标签数据（经仓库读，业务层不直连 TagFileManager，见 ADR 0039）
                val tagData = tagRepoProvider().getTagData(tagId)
                    ?: run {
                        Log.e("MainViewModel", "读取标签失败：tagId=$tagId, 文件不存在")
                        return@launch
                    }

                Log.d(
                    "MainViewModel",
                    "读取标签成功：tagId=$tagId, name=${tagData.name}, mediaPaths 大小=${tagData.mediaPaths.size}, imageHashes 大小=${tagData.imageHashes.size}, needsMigration=${tagData.needsMigration}"
                )

                // 2. 检查是否需要迁移
                val needsMigration = tagData.checkNeedsMigration()
                Log.d("MainViewModel", "checkNeedsMigration 结果=$needsMigration")

                if (!needsMigration) {
                    Log.d("MainViewModel", "标签不需要迁移：tagId=$tagId")
                    return@launch
                }

                Log.d("MainViewModel", "触发被动迁移：tagId=$tagId, name=${tagData.name}")

                // 3. 执行迁移（不阻塞 UI）
                Log.d("MainViewModel", "开始调用 migrateTagFromPathsToHashes...")
                val result = com.example.yumoflatimagemanager.data.model.TagDataMigration
                    .migrateTagFromPathsToHashes(contextProvider(), tagId)

                Log.d(
                    "MainViewModel",
                    "迁移返回：success=${result.success}, message=${result.message}, migratedCount=${result.migratedCount}"
                )

                withContext(Dispatchers.Main) {
                    if (result.success) {
                        Log.d("MainViewModel", "被动迁移成功：tagId=$tagId")
                    } else {
                        Log.w("MainViewModel", "被动迁移失败：tagId=$tagId, message=${result.message}")
                    }
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "被动迁移异常：tagId=$tagId", e)
            }
        }
    }

    // ── 引用关系 ────────────────────────────────────────────────────

    override fun addTagReference(parentTagId: Long, childTagId: Long) {
        scope.launch {
            val success = tagRepoProvider().addTagReference(parentTagId, childTagId)
            if (!success) {
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("添加引用失败：检测到自循环/祖先-子孙循环")
                }
            } else {
                // 触发引用刷新
                tagVm.triggerTagReferenceRefresh()
                // 更新相关标签的统计信息
                tagVm.updateTagStatistics(parentTagId)
                tagVm.updateTagStatistics(childTagId)

                // 检查父标签是否需要切换到有引用组
                val allTags = tagsFlowProvider().first()
                val parentTag = allTags.find { it.tag.id == parentTagId }
                if (parentTag != null && parentTag.referencedTags.isEmpty()) {
                    // 父标签之前没有引用，现在有了，需要切换到有引用组
                    onTagGroupSwitch(parentTagId, true)
                }
            }
        }
    }

    override fun removeTagReference(parentTagId: Long, childTagId: Long) {
        scope.launch {
            tagRepoProvider().removeTagReference(parentTagId, childTagId)
            // 触发引用刷新
            tagVm.triggerTagReferenceRefresh()
            // 统计刷新由 tagChanges 事件驱动（ADR 0014），无需手动失效

            // 检查父标签是否需要切换到普通组
            val allTags = tagsFlowProvider().first()
            val parentTag = allTags.find { it.tag.id == parentTagId }
            if (parentTag != null && parentTag.referencedTags.isEmpty()) {
                // 父标签现在没有引用了，需要切换到普通组
                onTagGroupSwitch(parentTagId, false)
            }
        }
    }

    override fun removeTagReferenceWithUndo(parentTagId: Long, childTagId: Long) {
        scope.launch {
            tagVm.removeTagReferenceWithUndo(parentTagId, childTagId)

            // 与 removeTagReference 保持一致：父标签没有引用了就切回普通组
            val allTags = tagsFlowProvider().first()
            val parentTag = allTags.find { it.tag.id == parentTagId }
            if (parentTag != null && parentTag.referencedTags.isEmpty()) {
                onTagGroupSwitch(parentTagId, false)
            }
        }
    }

    override fun undoDeleteTagReference() {
        tagVm.undoDeleteTagReference()
    }

    // ── 删除 ────────────────────────────────────────────────────────

    override fun deleteTag() {
        tagVm.tagToDelete?.let { tag ->
            if (tagVm.activeTagFilterIds.contains(tag.id)) {
                tagVm.toggleTagFilter(tag.id)
                onInvalidateFilterCache()
            }
            scope.launch {
                tagRepoProvider().deleteTag(tag.id)
                onRemoveTagCover(tag.id)
                tagVm.updateTagStatistics(tag.id)
                if (tag.parentId != null) tagVm.updateTagStatistics(tag.parentId)
            }
        }
        tagVm.hideDeleteTagDialog()
    }

    override fun deleteTagWithUndo(tag: TagEntity) {
        if (tagVm.activeTagFilterIds.contains(tag.id)) {
            tagVm.toggleTagFilter(tag.id)
            onInvalidateFilterCache()
        }
        onRemoveTagCover(tag.id)
        tagVm.deleteTagWithUndo(tag)
        scope.launch {
            tagVm.updateTagStatistics(tag.id)
            if (tag.parentId != null) tagVm.updateTagStatistics(tag.parentId)
        }
    }

    override fun undoDeleteTag() {
        tagVm.undoDeleteTag()
    }

    // ── 统计与查询 ──────────────────────────────────────────────────

    override fun updateAllTagStatistics() {
        // 媒体地址校准：地址只是可重建的缓存，内置节流（ADR 0006）；
        // 惰性回收检查与统计重算本体由 TagStatisticsManager.updateAllTagStatistics 负责。
        scope.launch(Dispatchers.IO) {
            runCatching {
                val media = mediaContentManagerProvider()
                com.example.yumoflatimagemanager.feature.tag.manager.TagAddressReconciler.reconcileIfDue(
                    context = contextProvider(),
                    media = media.allImages + media.allVideos + media.allPrivateImages,
                    tagRepo = tagRepoProvider()
                )
            }
        }
        tagVm.updateAllTagStatistics()
    }

    override suspend fun getTagNameById(tagId: Long): String? {
        return try {
            tagRepoProvider().getTagById(tagId)?.name
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override suspend fun getAllTagsWithChildren(): List<TagWithChildren> {
        return try {
            tagRepoProvider().observeRootTags().first()
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    override suspend fun getTagsByTagGroupId(
        tagGroupId: Long,
        allTags: List<TagWithChildren>
    ): List<TagWithChildren> {
        return try {
            if (tagGroupId == 1L) {
                // 未分组标签组的特殊处理：显示所有不在任何标签组中的标签

                // 获取所有标签组
                val allTagGroups = tagVm.tagGroupsFlow.first()

                // 获取所有标签组的标签ID集合
                val allTagsInAnyGroup = mutableSetOf<Long>()
                for (tagGroup in allTagGroups) {
                    if (tagGroup.id != 1L) { // 排除未分组自身
                        val tagIdsInGroup = tagVm.getTagsByTagGroupId(tagGroup.id).map { it.id }
                        allTagsInAnyGroup.addAll(tagIdsInGroup)
                    }
                }

                // 找出所有标签中不在任何标签组中的标签
                allTags.filter { !allTagsInAnyGroup.contains(it.tag.id) }
            } else {
                // 普通标签组：显示该组下的标签
                val tagIdsInGroup = tagVm.getTagsByTagGroupId(tagGroupId).map { it.id }.toSet()
                allTags.filter { tagIdsInGroup.contains(it.tag.id) }
            }
        } catch (e: Exception) {
            Log.e("MainViewModel", "获取标签组下的标签失败: $tagGroupId", e)
            allTags // 发生错误时返回所有标签
        }
    }

    // ── 边框闪烁 ────────────────────────────────────────────────────

    override fun setTagFlash(green: Set<String>, red: Set<String>): Long? = onApplyTagFlash(green, red)

    /** 到期清理：只清 batchId 那批（号对不上就什么都不做） */
    override fun clearTagFlash(batchId: Long) {
        onApplyTagFlashClear(batchId)
    }
}
