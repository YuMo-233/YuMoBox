package com.example.yumoflatimagemanager.feature.tag.manager

import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.data.repo.TagWithReferenceOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 标签排序 / 分组重排操作。
 *
 * 注意：本类与 [TagSortManager] 是**并行的两套实现**（ADR 0022 Q6：迁移期不合并）。
 * 本类服务 MainViewModel 的调用方（标签抽屉 TagListContent、ReferenceTagSortDialog 等），
 * TagSortManager 服务 TagViewModelNew。两者的收敛留给迁移完成后的独立清理批次。
 *
 * 排序值口径：主标签用「分组排序字段」（normalGroupSortOrder / referencedGroupSortOrder），
 * 子标签用引用关系的 referenceSortOrder；插入时按 1000 间隔取值，必要时整体重排。
 */
class TagSortOperations(
    private val scope: CoroutineScope,
    private val tagsFlow: Flow<List<TagWithChildren>>,
    private val tagRepo: TagRepository,
    private val onTriggerTagReferenceRefresh: () -> Unit
) {

    /**
     * 移动标签到新位置（拖拽排序）
     * @param fromIndex 源位置索引
     * @param toIndex 目标位置索引
     */
    fun moveTag(fromIndex: Int, toIndex: Int) {
        scope.launch(Dispatchers.IO) {
            try {
                // 获取当前标签列表
                val currentTags = tagsFlow.first()
                if (fromIndex < 0 || fromIndex >= currentTags.size ||
                    toIndex < 0 || toIndex >= currentTags.size ||
                    fromIndex == toIndex) {
                    return@launch
                }

                // 实现插入逻辑：将标签插入到目标位置，后面的标签排序值+1
                insertTagAtPosition(currentTags, fromIndex, toIndex)

            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /**
     * 分组内移动标签排序
     * @param fromIndex 源位置索引（基于可见标签列表）
     * @param toIndex 目标位置索引（基于可见标签列表）
     * @param isWithReferences 是否是有引用标签的本体标签组
     * @param visibleTags 当前可见的标签列表（已过滤，如标签组过滤、搜索过滤等）
     */
    fun moveTagInGroup(
        fromIndex: Int,
        toIndex: Int,
        isWithReferences: Boolean,
        visibleTags: List<TagWithChildren>
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                // 使用传入的可见标签列表，而不是重新获取和过滤
                // 这样可以确保排序只基于当前显示的标签，忽略被过滤掉的标签
                if (fromIndex < 0 || fromIndex >= visibleTags.size ||
                    toIndex < 0 || toIndex >= visibleTags.size ||
                    fromIndex == toIndex) {
                    return@launch
                }

                // 在组内实现插入逻辑
                insertTagAtPositionInGroup(visibleTags, fromIndex, toIndex, isWithReferences)

            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /**
     * 分组内实现插入逻辑：将标签插入到目标位置，使用分组排序值
     * 基于可见标签的排序值计算，确保只考虑当前显示的标签（如标签组过滤后的标签）
     */
    private suspend fun insertTagAtPositionInGroup(
        visibleTags: List<TagWithChildren>,
        fromIndex: Int,
        toIndex: Int,
        isWithReferences: Boolean
    ) {
        if (fromIndex == toIndex) return

        val movedTag = visibleTags[fromIndex]

        val newSortOrder = computeGroupedNewSortOrder(visibleTags, toIndex, isWithReferences)

        // 只更新被移动标签的排序值
        if (isWithReferences) {
            tagRepo.updateReferencedGroupSortOrder(movedTag.tag.id, newSortOrder)
        } else {
            tagRepo.updateNormalGroupSortOrder(movedTag.tag.id, newSortOrder)
        }
        println("DEBUG: 分组内更新标签 ${movedTag.tag.name} 的${if (isWithReferences) "引用组" else "普通组"}排序值为 $newSortOrder（基于可见标签排序）")
    }

    /**
     * 实现插入逻辑：将标签插入到目标位置，使用新的分组排序字段
     */
    private suspend fun insertTagAtPosition(
        tags: List<TagWithChildren>,
        fromIndex: Int,
        toIndex: Int
    ) {
        if (fromIndex == toIndex) return

        val movedTag = tags[fromIndex]
        val targetTag = tags[toIndex]

        // 判断移动的标签和目标位置的标签属于哪个组
        val movedTagHasReferences = movedTag.referencedTags.isNotEmpty()
        val targetTagHasReferences = targetTag.referencedTags.isNotEmpty()

        // 如果两个标签属于不同的组，需要先处理组切换
        if (movedTagHasReferences != targetTagHasReferences) {
            // 标签需要切换组
            switchTagGroup(movedTag.tag.id, targetTagHasReferences)
        }

        // 现在两个标签在同一个组内，使用分组内排序
        val isWithReferences = targetTagHasReferences
        val groupTags = if (isWithReferences) {
            tags.filter { it.referencedTags.isNotEmpty() }
        } else {
            tags.filter { it.referencedTags.isEmpty() }
        }

        // 找到在组内的索引
        val fromGroupIndex = groupTags.indexOf(movedTag)
        val toGroupIndex = groupTags.indexOf(targetTag)

        if (fromGroupIndex >= 0 && toGroupIndex >= 0) {
            // 在组内进行排序
            insertTagAtPositionInGroup(groupTags, fromGroupIndex, toGroupIndex, isWithReferences)
        }
    }

    // 注意：以下方法已被新的分组排序逻辑替代，不再需要
    // updateAffectedTagsSortOrderForInsertion, updateAffectedTagsSortOrder, reindexAllTags
    // 新的排序逻辑在 insertTagAtPositionInGroup 中处理

    /**
     * 刷新标签列表
     */
    fun refreshTags() {
        scope.launch(Dispatchers.IO) {
            try {
                // 强制刷新标签数据
                tagRepo.refreshTags()
                println("DEBUG: 标签列表已刷新")
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /**
     * 移动子标签排序（引用标签就是子标签）
     * @param parentTagId 父标签ID
     * @param fromIndex 源位置索引
     * @param toIndex 目标位置索引
     */
    fun moveChildTag(parentTagId: Long, fromIndex: Int, toIndex: Int) {
        scope.launch(Dispatchers.IO) {
            try {
                // 获取父标签的引用标签列表
                val parentTag = tagRepo.getTagById(parentTagId)
                if (parentTag == null) {
                    println("DEBUG: 父标签不存在，ID=$parentTagId")
                    return@launch
                }

                // 获取所有引用标签并按引用关系的sortOrder排序
                val referencedTags = tagRepo.getTagReferences(parentTagId)
                    .sortedBy { it.referenceSortOrder }  // 使用引用关系的sortOrder

                println("DEBUG: 子标签排序 - 父标签ID: $parentTagId, 从 $fromIndex 到 $toIndex")
                println("DEBUG: 引用标签数量: ${referencedTags.size}")
                println("DEBUG: 引用标签列表: ${referencedTags.map { "${it.tag.name}(refSortOrder=${it.referenceSortOrder})" }}")

                if (fromIndex < 0 || fromIndex >= referencedTags.size ||
                    toIndex < 0 || toIndex >= referencedTags.size ||
                    fromIndex == toIndex) {
                    println("DEBUG: 索引无效或相同 - fromIndex=$fromIndex, toIndex=$toIndex, size=${referencedTags.size}")
                    return@launch
                }

                // 实现子标签插入逻辑
                insertChildTagAtPosition(parentTagId, referencedTags, fromIndex, toIndex)

                // 强制刷新标签列表以确保UI更新
                println("DEBUG: 排序完成，刷新标签列表")
                tagRepo.refreshTags()

                // 触发标签引用刷新，更新UI
                withContext(Dispatchers.Main) {
                    onTriggerTagReferenceRefresh()
                }
                println("DEBUG: 已触发标签引用刷新")

            } catch (e: Exception) {
                println("DEBUG: 移动子标签时发生错误: ${e.message}")
                e.printStackTrace()
            }
        }
    }

    /**
     * 实现子标签插入逻辑
     */
    private suspend fun insertChildTagAtPosition(
        parentTagId: Long,
        referencedTags: List<TagWithReferenceOrder>,
        fromIndex: Int,
        toIndex: Int
    ) {
        if (fromIndex == toIndex) return

        val movedTag = referencedTags[fromIndex]

        // 使用引用关系的sortOrder计算新值
        val newSortOrder = computeChildNewSortOrder(referencedTags, fromIndex, toIndex)

        // 更新被移动标签的引用关系排序值
        tagRepo.updateTagReferenceSort(parentTagId, movedTag.tag.id, newSortOrder)
        println("DEBUG: 更新引用标签 ${movedTag.tag.name} 的排序值为 $newSortOrder")

        // 更新受影响的其他引用标签排序值
        updateAffectedChildTagsSortOrder(parentTagId, referencedTags)

        // 检查并修复可能的排序值重复
        tagRepo.checkAndFixSortOrderDuplicates(parentTagId)
    }

    /**
     * 更新受影响的子标签排序值
     */
    private suspend fun updateAffectedChildTagsSortOrder(
        parentTagId: Long,
        referencedTags: List<TagWithReferenceOrder>
    ) {
        // 由于使用了中间值计算，大多数情况下不需要调整其他标签的排序值
        // 只有在排序值过于接近时才需要重新分配
        if (needsReferenceSortOrderRedistribution(referencedTags)) {
            redistributeReferenceSortOrders(parentTagId, referencedTags)
        }
    }

    /**
     * 重新分配引用关系排序值，确保唯一性和足够的间隔
     */
    private suspend fun redistributeReferenceSortOrders(
        parentTagId: Long,
        referencedTags: List<TagWithReferenceOrder>
    ) {
        println("DEBUG: 重新分配引用关系排序值以确保唯一性")

        // 使用批量更新避免并发冲突
        val updates = referencedTags.mapIndexed { index, tagWithOrder ->
            val newSortOrder = (index + 1) * 1000  // 使用1000的间隔
            Triple(parentTagId, tagWithOrder.tag.id, newSortOrder)
        }

        // 批量执行更新
        updates.forEach { (parentId, childId, sortOrder) ->
            tagRepo.updateTagReferenceSort(parentId, childId, sortOrder)
            println("DEBUG: 重新分配引用标签排序值为 $sortOrder")
        }
    }

    /**
     * 重置标签排序（按名称排序）
     */
    fun resetTagSort() {
        scope.launch(Dispatchers.IO) {
            try {
                val currentTags = tagsFlow.first()
                currentTags.sortedBy { it.tag.name }.forEachIndexed { index, tagWithChildren ->
                    val newSortOrder = (index + 1) * 1000  // 使用1000的间隔确保唯一性
                    tagRepo.updateTagSort(tagWithChildren.tag.id, newSortOrder)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /**
     * 重置引用标签排序（按名称排序）
     */
    fun resetReferencedTagSort(parentTagId: Long) {
        scope.launch(Dispatchers.IO) {
            try {
                val referencedTags = tagRepo.getTagReferences(parentTagId).sortedBy { it.tag.name }
                referencedTags.forEachIndexed { index, refTag ->
                    val newSortOrder = (index + 1) * 1000  // 使用1000的间隔确保唯一性
                    tagRepo.updateTagReferenceSort(parentTagId, refTag.tag.id, newSortOrder)
                    println("DEBUG: 重置引用标签 ${refTag.tag.name} 的排序值为 $newSortOrder")
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /**
     * 检查并修复所有标签的排序值唯一性
     */
    fun checkAndFixAllSortOrders() {
        scope.launch(Dispatchers.IO) {
            try {
                val currentTags = tagsFlow.first()

                // 重新分配主标签的排序值
                currentTags.forEachIndexed { index, tagWithChildren ->
                    val newSortOrder = (index + 1) * 1000
                    tagRepo.updateTagSort(tagWithChildren.tag.id, newSortOrder)
                    println("DEBUG: 重新分配主标签 ${tagWithChildren.tag.name} 的排序值为 $newSortOrder")
                }

                // 检查并修复引用标签的排序值
                currentTags.forEach { tagWithChildren ->
                    tagRepo.checkAndFixSortOrderDuplicates(tagWithChildren.tag.id)
                }

                println("DEBUG: 完成所有标签排序值检查和修复")
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /**
     * 重新分配所有标签的排序值，确保唯一性和连续性
     */
    private suspend fun redistributeAllTagSortOrders() {
        try {
            val currentTags = tagsFlow.first()

            // 分别处理两个组的排序值重新分配
            val tagsWithReferences = currentTags.filter { it.referencedTags.isNotEmpty() }
            val tagsWithoutReferences = currentTags.filter { it.referencedTags.isEmpty() }

            // 重新分配有引用标签的本体标签组的排序值
            tagsWithReferences.forEachIndexed { index, tagWithChildren ->
                val newSortOrder = (index + 1) * 1000  // 从1000开始，间隔1000
                tagRepo.updateReferencedGroupSortOrder(tagWithChildren.tag.id, newSortOrder)
                println("DEBUG: 重新分配有引用标签的本体标签 ${tagWithChildren.tag.name} 的排序值为 $newSortOrder")
            }

            // 重新分配无引用标签的本体标签组的排序值
            tagsWithoutReferences.forEachIndexed { index, tagWithChildren ->
                val newSortOrder = (index + 1) * 1000  // 从1000开始，间隔1000
                tagRepo.updateNormalGroupSortOrder(tagWithChildren.tag.id, newSortOrder)
                println("DEBUG: 重新分配无引用标签的本体标签 ${tagWithChildren.tag.name} 的排序值为 $newSortOrder")
            }

            println("DEBUG: 完成所有标签排序值重新分配")
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * 当标签引用状态发生变化时，移动到正确的组
     * @param tagId 标签ID
     * @param hasReferences 是否有引用
     */
    fun moveTagToCorrectGroup(tagId: Long, hasReferences: Boolean) {
        scope.launch(Dispatchers.IO) {
            try {
                val currentTags = tagsFlow.first()
                val tag = currentTags.find { it.tag.id == tagId }
                if (tag == null) return@launch

                val baseSortOrder = if (hasReferences) 1000 else 100000
                val newSortOrder = baseSortOrder  // 移动到组的最上面

                tagRepo.updateTagSort(tagId, newSortOrder)
                println("DEBUG: 移动标签 ${tag.tag.name} 到${if (hasReferences) "有引用" else "无引用"}组，排序值为 $newSortOrder")

                // 重新分配排序值
                redistributeAllTagSortOrders()

            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /**
     * 处理标签在两组之间切换时的排序值分配
     * @param tagId 标签ID
     * @param hasReferences 是否有引用
     */
    fun handleTagGroupSwitch(tagId: Long, hasReferences: Boolean) {
        scope.launch(Dispatchers.IO) {
            try {
                switchTagGroup(tagId, hasReferences)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /**
     * 组切换的核心逻辑（挂起版本，供 insertTagAtPosition 在同一协程内直接调用）
     */
    private suspend fun switchTagGroup(tagId: Long, hasReferences: Boolean) {
        val allTags = tagsFlow.first()
        val tag = allTags.find { it.tag.id == tagId }
        if (tag == null) return

        if (hasReferences) {
            // 标签从普通组切换到有引用组
            // 清空普通组排序值，设置引用组排序值
            tagRepo.updateNormalGroupSortOrder(tagId, 0)

            val tagsWithReferences = allTags.filter { it.referencedTags.isNotEmpty() }
            val newSortOrder = computeNewPositionInGroup(
                tagsWithReferences.map { it.tag.referencedGroupSortOrder }
            )
            tagRepo.updateReferencedGroupSortOrder(tagId, newSortOrder)
            println("DEBUG: 标签 ${tag.tag.name} 切换到有引用组，排序值: $newSortOrder")

        } else {
            // 标签从有引用组切换到普通组
            // 清空引用组排序值，设置普通组排序值
            tagRepo.updateReferencedGroupSortOrder(tagId, 0)

            val tagsWithoutReferences = allTags.filter { it.referencedTags.isEmpty() }
            val newSortOrder = computeNewPositionInGroup(
                tagsWithoutReferences.map { it.tag.normalGroupSortOrder }
            )
            tagRepo.updateNormalGroupSortOrder(tagId, newSortOrder)
            println("DEBUG: 标签 ${tag.tag.name} 切换到普通组，排序值: $newSortOrder")
        }
    }

    /**
     * 处理新创建标签的默认位置
     * @param tagId 新标签ID
     */
    fun setNewTagDefaultPosition(tagId: Long) {
        scope.launch(Dispatchers.IO) {
            try {
                // 新标签默认在无引用组的最上面
                val baseSortOrder = 1000
                tagRepo.updateNormalGroupSortOrder(tagId, baseSortOrder)
                println("DEBUG: 新标签默认位置设置为无引用组最上面，排序值为 $baseSortOrder")

            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    companion object {
        /** 排序值步长：插入取中值时要求的最小间隔 */
        internal const val SORT_STEP = 1000

        /**
         * 分组内插入：计算被移动标签的新排序值。
         * 纯函数，便于单测锁定行为（ADR 0022 Q3）。
         */
        internal fun computeGroupedNewSortOrder(
            visibleTags: List<TagWithChildren>,
            toIndex: Int,
            isWithReferences: Boolean
        ): Int {
            val getSortOrder: (TagEntity) -> Int =
                if (isWithReferences) { tag -> tag.referencedGroupSortOrder } else { tag -> tag.normalGroupSortOrder }

            return when {
                toIndex == 0 -> {
                    // 移动到第一个位置：使用第一个可见标签的排序值 - 1000
                    getSortOrder(visibleTags[0].tag) - SORT_STEP
                }
                toIndex >= visibleTags.size - 1 || toIndex >= visibleTags.size -> {
                    // 移动到最后一个位置：使用最后一个可见标签的排序值 + 1000
                    getSortOrder(visibleTags[visibleTags.size - 1].tag) + SORT_STEP
                }
                else -> {
                    // 移动到中间位置：在前后两个可见标签的排序值之间插入
                    val prevSortOrder = getSortOrder(visibleTags[toIndex - 1].tag)
                    val nextSortOrder = getSortOrder(visibleTags[toIndex].tag)

                    // 如果间隔足够大，使用平均值；否则使用固定间隔
                    val gap = nextSortOrder - prevSortOrder
                    if (gap > 2) {
                        // 间隔足够大，使用平均值
                        (prevSortOrder + nextSortOrder) / 2
                    } else {
                        // 间隔太小，使用固定间隔
                        prevSortOrder + 500
                    }
                }
            }
        }

        /**
         * 子标签插入：计算引用关系的新排序值，确保唯一性。
         * 纯函数，便于单测锁定行为（ADR 0022 Q3）。
         */
        internal fun computeChildNewSortOrder(
            referencedTags: List<TagWithReferenceOrder>,
            fromIndex: Int,
            toIndex: Int
        ): Int {
            return when {
                toIndex == 0 -> {
                    // 插入到第一个位置：使用第一个标签的引用排序值减1000
                    referencedTags[0].referenceSortOrder - SORT_STEP
                }
                toIndex >= referencedTags.size - 1 -> {
                    // 插入到最后一个位置：使用最后一个标签的引用排序值加1000
                    referencedTags[referencedTags.size - 1].referenceSortOrder + SORT_STEP
                }
                toIndex < fromIndex -> {
                    // 向前插入：使用目标位置和前一位置引用排序值的中间值
                    val targetTag = referencedTags[toIndex]
                    val prevTag = if (toIndex > 0) referencedTags[toIndex - 1] else null
                    if (prevTag != null) {
                        (prevTag.referenceSortOrder + targetTag.referenceSortOrder) / 2
                    } else {
                        targetTag.referenceSortOrder - 500
                    }
                }
                else -> {
                    // 向后插入：使用目标位置和后一位置引用排序值的中间值
                    val targetTag = referencedTags[toIndex]
                    val nextTag = if (toIndex < referencedTags.size - 1) referencedTags[toIndex + 1] else null
                    if (nextTag != null) {
                        (targetTag.referenceSortOrder + nextTag.referenceSortOrder) / 2
                    } else {
                        targetTag.referenceSortOrder + 500
                    }
                }
            }
        }

        /**
         * 检查是否需要重新分配引用关系排序值（相邻间隔 < 10）。
         * 纯函数，便于单测锁定行为（ADR 0022 Q3）。
         */
        internal fun needsReferenceSortOrderRedistribution(
            referencedTags: List<TagWithReferenceOrder>
        ): Boolean {
            // 检查是否有引用排序值过于接近（差值小于10）
            for (i in 0 until referencedTags.size - 1) {
                val current = referencedTags[i].referenceSortOrder
                val next = referencedTags[i + 1].referenceSortOrder
                if (next - current < 10) {
                    return true
                }
            }
            return false
        }

        /**
         * 组切换时新位置的排序值：取组内最小排序值 - 1000；无值或已贴 0 时退回 1000。
         * 纯函数，便于单测锁定行为（ADR 0022 Q3）。
         */
        internal fun computeNewPositionInGroup(groupSortOrders: List<Int>): Int {
            if (groupSortOrders.isEmpty()) return SORT_STEP
            val minSortOrder = groupSortOrders.min()
            return if (minSortOrder > 0) minSortOrder - SORT_STEP else SORT_STEP
        }
    }
}
