package com.example.yumoflatimagemanager.feature.tag.manager

import com.example.yumoflatimagemanager.feature.tag.state.TagState

/**
 * 标签过滤状态管理器：只维护「哪些标签处于筛选/排除」这一份状态。
 *
 * 实际的三段式匹配已由 [com.example.yumoflatimagemanager.feature.filter.manager.FilterEngine]
 * 承担（ADR 0015）；本类原先并行实现了一份 `computeFilteredImages`/`getFilteredImages`
 * 与缓存，全仓无入口（零调用），已随 ADR 0036 删除，避免同一算法两份实现。
 */
class TagFilterManager(
    private val tagState: TagState
) {
    // ==================== 过滤控制 ====================

    /**
     * 切换标签过滤
     */
    fun toggleTagFilter(tagId: Long) {
        // 如果标签在排除模式中，先移除排除状态
        if (tagState.excludedTagIds.contains(tagId)) {
            tagState.removeExcludedTagId(tagId)
            clearFilterCache()
            return
        }

        if (tagState.activeTagFilterIds.contains(tagId)) {
            tagState.removeActiveTagFilterId(tagId)
        } else {
            tagState.addActiveTagFilterId(tagId)
        }

        clearFilterCache()
    }

    /**
     * 切换标签排除模式
     */
    fun toggleTagExclusion(tagId: Long) {
        if (tagState.excludedTagIds.contains(tagId)) {
            tagState.removeExcludedTagId(tagId)
        } else {
            tagState.addExcludedTagId(tagId)
        }

        // 确保一个标签不能同时处于激活和排除状态
        if (tagState.excludedTagIds.contains(tagId)) {
            tagState.removeActiveTagFilterId(tagId)
        }

        clearFilterCache()
    }

    /**
     * 清除所有标签过滤
     */
    fun clearTagFilters() {
        tagState.clearAllFilters()
    }

    /**
     * 清理过滤缓存。
     *
     * 实际过滤结果缓存由 [com.example.yumoflatimagemanager.feature.filter.manager.FilterEngine]
     * 持有并通过 `onInvalidateFilterCache` 失效；本类已无自己的缓存，保留空实现以维持
     * 既有调用点（`toggleTagFilter` 等）的语义占位。
     */
    fun clearFilterCache() {
        // 无本地缓存可清（见类注释）
    }
}
