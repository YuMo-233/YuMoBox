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
    fun clearTagFilters()

    // ── 引用关系 ─────────────────────────────────────────────────────
    fun addTagReference(parentTagId: Long, childTagId: Long)
    fun removeTagReference(parentTagId: Long, childTagId: Long)

    /** 移除引用并给「撤回」条（Item 461 / I6）：删除前快照，撤回时按原 sortOrder 恢复。 */
    fun removeTagReferenceWithUndo(parentTagId: Long, childTagId: Long)

    /** 撤回上一次「移除引用」。 */
    fun undoDeleteTagReference()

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

    // ── 打标签后的边框闪烁（绿=新增，红=已存在）────────────────────
    // item334：辉光改成「带批次号」下发 + 按批次号清理。
    //   · setTagFlash 返回本批批次号（空批返回 null），交给清理定时器；
    //   · clearTagFlash(batchId) 只清自己那批 —— 先到的定时器不会抹掉后一批。
    fun setTagFlash(green: Set<String>, red: Set<String>): Long?
    fun clearTagFlash(batchId: Long)
}
