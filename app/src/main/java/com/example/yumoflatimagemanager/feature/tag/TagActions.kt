package com.example.yumoflatimagemanager.feature.tag

import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren

/**
 * 标签域对外契约：给图片施加/移除标签、切换标签筛选与排除、维护标签引用、删除标签。
 *
 * 由 MainViewModel 以 Kotlin 接口委托（`by`）持有，UI 的调用点完全不变；
 * 实现见 [com.example.yumoflatimagemanager.feature.tag.manager.TagActionsImpl]。
 *
 * 约定（ADR 0023）：标签域新增能力一律先加到本接口，不再直接往 MainViewModel 里加方法。
 */
interface TagActions {

    // ── 施加/移除标签（作用于当前选中集）──────────────────────────────
    fun addTagToSelected(tagId: Long)
    fun removeTagFromSelected(tagId: Long)
    fun addTagToSelectedImages(tagId: Long)
    fun removeTagFromSelectedImages(tagId: Long)

    /** 把"标签选择面板"里勾选的多个标签批量加到选中图片上（带结果提示与边框闪烁） */
    fun addSelectedTagsToImages()

    /** 把"标签选择面板"里勾选的多个标签从选中图片上批量移除 */
    fun removeSelectedTagsFromImages()

    // ── 筛选与排除 ───────────────────────────────────────────────────
    fun toggleTagFilter(tagId: Long)
    fun toggleTagExclusion(tagId: Long)
    fun clearTagExclusions()
    fun clearTagFilters()

    // ── 引用关系 ─────────────────────────────────────────────────────
    fun addTagReference(parentTagId: Long, childTagId: Long)
    fun removeTagReference(parentTagId: Long, childTagId: Long)

    // ── 删除 ─────────────────────────────────────────────────────────
    fun deleteTag()
    fun deleteTagWithUndo(tag: TagEntity)
    fun undoDeleteTag()

    // ── 统计与查询 ───────────────────────────────────────────────────
    fun updateAllTagStatistics()
    suspend fun getTagNameById(tagId: Long): String?
    suspend fun getAllTagsWithChildren(): List<TagWithChildren>
    suspend fun getTagsByTagGroupId(
        tagGroupId: Long,
        allTags: List<TagWithChildren>
    ): List<TagWithChildren>

    /** 标签命中的全部图片路径（含子标签与引用标签）；内部阻塞读取，勿在 UI 线程高频调用 */
    fun getTagMediaPaths(tagId: Long): List<String>

    // ── 打标签后的边框闪烁（绿=新增，红=已存在）────────────────────
    fun setTagFlash(green: Set<String>, red: Set<String>)
    fun clearTagFlash()
}
