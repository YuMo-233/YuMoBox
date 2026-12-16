package com.example.yumoflatimagemanager.feature.tag.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yumoflatimagemanager.data.local.TagStatistics

/**
 * 标签状态管理类
 * 集中管理所有标签相关的 UI 状态
 */
class TagState {
    
    // ==================== 过滤状态 ====================
    
    /** 激活的标签过滤ID集合（并集） */
    var activeTagFilterIds by mutableStateOf<Set<Long>>(emptySet())
        private set
        
    /** 排除模式的标签ID集合 */
    var excludedTagIds by mutableStateOf<Set<Long>>(emptySet())
        private set

    // ==================== 虚拟相册内的临时标签选择（仅内存） ====================
    // 标签虚拟相册抽屉里的勾选/排除只作用在这两份集合上：
    //   - 绝不落盘（TagPersistenceManager 不感知它们）；
    //   - 进入与退出都清空；外部的 activeTagFilterIds/excludedTagIds 一律不参与虚拟页取图。
    // 取图时把「临时集合 ∪ 相册自身 tagId」作为过滤集合，实现「相册内启用标签真过滤」。

    /** 虚拟相册内的临时激活过滤集合 */
    var virtualAlbumActiveTagIds by mutableStateOf<Set<Long>>(emptySet())
        private set

    /** 虚拟相册内的临时排除集合 */
    var virtualAlbumExcludedTagIds by mutableStateOf<Set<Long>>(emptySet())
        private set

    /**
     * 打开虚拟相册：临时集合一律复位为空。
     * 绝不把外部 activeTagFilterIds/excludedTagIds 复制进来——虚拟页的过滤条件只由
     * 「虚拟页自身状态 + 自身 tagId」决定，主页标签筛选/排除/选择状态不得参与取图（Item 336）。
     */
    fun beginVirtualAlbumTagSelection() {
        virtualAlbumActiveTagIds = emptySet()
        virtualAlbumExcludedTagIds = emptySet()
    }

    /** 关闭虚拟相册：清空临时集合，外部 activeTagFilterIds/excludedTagIds 保持不动 */
    fun clearVirtualAlbumTagSelection() {
        virtualAlbumActiveTagIds = emptySet()
        virtualAlbumExcludedTagIds = emptySet()
    }

    fun toggleVirtualAlbumTagFilter(tagId: Long) {
        // 命中排除优先：从排除里移除，不进入激活（与全局 toggleTagFilter 语义一致）
        if (virtualAlbumExcludedTagIds.contains(tagId)) {
            virtualAlbumExcludedTagIds = virtualAlbumExcludedTagIds - tagId
            return
        }
        virtualAlbumActiveTagIds =
            if (virtualAlbumActiveTagIds.contains(tagId)) virtualAlbumActiveTagIds - tagId
            else virtualAlbumActiveTagIds + tagId
    }

    fun toggleVirtualAlbumTagExclusion(tagId: Long) {
        virtualAlbumExcludedTagIds =
            if (virtualAlbumExcludedTagIds.contains(tagId)) virtualAlbumExcludedTagIds - tagId
            else virtualAlbumExcludedTagIds + tagId
        // 排除某标签即取消其激活
        if (virtualAlbumExcludedTagIds.contains(tagId)) {
            virtualAlbumActiveTagIds = virtualAlbumActiveTagIds - tagId
        }
    }

    /** 重置虚拟相册抽屉的过滤：只清临时选择，绝不碰外部集合、也绝不折叠全局树 */
    fun clearVirtualAlbumTagFilters() {
        virtualAlbumActiveTagIds = emptySet()
        virtualAlbumExcludedTagIds = emptySet()
    }

    // ==================== 展开状态 ====================
    
    /** 标签展开状态 */
    var expandedTagIds by mutableStateOf<Set<Long>>(emptySet())
        private set
        
    /** 引用标签展开状态（独立于本体标签） */
    var expandedReferencedTagIds by mutableStateOf<Set<Long>>(emptySet())
        private set
    
    // ==================== 标签组状态 ====================
    
    /** 当前选中的标签组ID，null表示未选择任何标签组，显示所有标签 */
    var selectedTagGroupId by mutableStateOf<Long?>(1L) // 默认选中"未分组"标签组，null表示显示所有标签
        private set
        
    /** 标签组展开状态 */
    var expandedTagGroupIds by mutableStateOf<Set<Long>>(emptySet())
        private set
        
    /** 标签组拖拽排序状态 */
    var isTagGroupDragMode by mutableStateOf(false)
    
    /** 标签组管理页面是否显示 */
    var isTagGroupManagementVisible by mutableStateOf(false)
    
    // ==================== UI 状态 ====================
    
    /** 标签抽屉滚动位置 */
    var tagDrawerScrollIndex by mutableStateOf(0)
        private set
        
    /** 标签统计信息 */
    var tagStatistics by mutableStateOf<Map<Long, TagStatistics>>(emptyMap())
        private set
    
    /** 标签引用刷新触发器 */
    var tagReferenceRefreshTrigger by mutableStateOf(0L)
        private set
    
    /** 待确认的引用（乐观更新用，key=parentTagId, value=list of pending child tags） */
    var pendingTagReferences by mutableStateOf<Map<Long, List<com.example.yumoflatimagemanager.data.local.TagEntity>>>(emptyMap())
        private set
    
    // ==================== 更新方法 ====================
    
    fun updateActiveTagFilterIds(ids: Set<Long>) {
        activeTagFilterIds = ids
    }
    
    fun addActiveTagFilterId(id: Long) {
        activeTagFilterIds = activeTagFilterIds + id
    }
    
    fun removeActiveTagFilterId(id: Long) {
        activeTagFilterIds = activeTagFilterIds - id
    }
    
    fun updateExcludedTagIds(ids: Set<Long>) {
        excludedTagIds = ids
    }
    
    fun addExcludedTagId(id: Long) {
        excludedTagIds = excludedTagIds + id
    }
    
    fun removeExcludedTagId(id: Long) {
        excludedTagIds = excludedTagIds - id
    }
    
    fun updateExpandedTagIds(ids: Set<Long>) {
        expandedTagIds = ids
    }
    
    fun toggleExpandedTagId(id: Long) {
        expandedTagIds = if (expandedTagIds.contains(id)) {
            expandedTagIds - id
        } else {
            expandedTagIds + id
        }
    }
    
    fun updateExpandedReferencedTagIds(ids: Set<Long>) {
        expandedReferencedTagIds = ids
    }
    
    fun toggleExpandedReferencedTagId(id: Long) {
        expandedReferencedTagIds = if (expandedReferencedTagIds.contains(id)) {
            expandedReferencedTagIds - id
        } else {
            expandedReferencedTagIds + id
        }
    }
    
    fun updateTagDrawerScrollIndex(index: Int) {
        tagDrawerScrollIndex = index
    }
    
    fun updateTagStatistics(statistics: Map<Long, TagStatistics>) {
        tagStatistics = statistics
    }
    
    fun updateTagStatistic(tagId: Long, statistic: TagStatistics) {
        tagStatistics = tagStatistics.toMutableMap().apply {
            put(tagId, statistic)
        }
    }
    
    fun triggerTagReferenceRefresh() {
        tagReferenceRefreshTrigger = System.currentTimeMillis()
    }
    
    fun addPendingReference(parentTagId: Long, childTag: com.example.yumoflatimagemanager.data.local.TagEntity) {
        val current = pendingTagReferences.toMutableMap()
        val pending = current.getOrPut(parentTagId) { emptyList() }.toMutableList()
        pending.add(childTag)
        current[parentTagId] = pending
        pendingTagReferences = current
    }
    
    fun removePendingReference(parentTagId: Long, childTagId: Long) {
        val current = pendingTagReferences.toMutableMap()
        current[parentTagId]?.let { pending ->
            val filtered = pending.filter { it.id != childTagId }
            if (filtered.isEmpty()) {
                current.remove(parentTagId)
            } else {
                current[parentTagId] = filtered
            }
            pendingTagReferences = current
        }
    }
    
    fun clearPendingReferences() {
        pendingTagReferences = emptyMap()
    }
    
    fun clearAllFilters() {
        activeTagFilterIds = emptySet()
        excludedTagIds = emptySet()
    }
    
    fun resetAllStates() {
        activeTagFilterIds = emptySet()
        excludedTagIds = emptySet()
        expandedTagIds = emptySet()
        expandedReferencedTagIds = emptySet()
        tagDrawerScrollIndex = 0
        selectedTagGroupId = 1L // 重置为默认的"未分组"标签组
        isTagGroupDragMode = false
        isTagGroupManagementVisible = false
    }
    
    fun setTagGroupSelection(groupId: Long?) {
        selectedTagGroupId = groupId
    }
    
    // ==================== 标签组状态更新方法 ====================
    
    fun selectTagGroup(groupId: Long) {
        // 实现未选中功能：重复点击已选中标签组进入未选择状态
        selectedTagGroupId = if (selectedTagGroupId == groupId) {
            null // 未选择任何标签组，显示所有标签
        } else {
            groupId // 选中指定标签组
        }
    }
    
    fun toggleTagGroupExpanded(groupId: Long) {
        expandedTagGroupIds = if (expandedTagGroupIds.contains(groupId)) {
            expandedTagGroupIds - groupId
        } else {
            expandedTagGroupIds + groupId
        }
    }
    
    fun toggleTagGroupManagement() {
        isTagGroupManagementVisible = !isTagGroupManagementVisible
    }
}

