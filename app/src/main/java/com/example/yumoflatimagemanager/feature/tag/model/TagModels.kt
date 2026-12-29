package com.example.yumoflatimagemanager.feature.tag.model

import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagReferenceEntity

/**
 * 标签相关的数据模型类
 */

/**
 * 缓存被删除标签的数据类
 * 用于实现撤回删除功能
 */
data class DeletedTagCache(
    val tag: TagEntity,
    val associatedMediaPaths: List<String>,
    val childReferences: List<TagReferenceEntity>,
    val parentReferences: List<TagReferenceEntity>,
    val childTags: List<TagEntity>,
    // 该标签的标签回收站档案：删除标签时连带删除，撤回时一并恢复
    val recycleEntries: List<com.example.yumoflatimagemanager.data.model.RecycleEntry> = emptyList()
)

/**
 * 缓存被删除的标签组，用于撤回
 */
data class DeletedTagGroupCache(
    val tagGroupData: com.example.yumoflatimagemanager.data.model.TagGroupData,
    val previousSelectedGroupId: Long?
)

/**
 * 缓存被移除的标签引用，用于撤回（Item 461 / I6）。
 * 快照记录两侧原来的排序值，撤回时按原值写回，避免引用排到队尾。
 */
data class DeletedTagReferenceCache(
    val snapshot: com.example.yumoflatimagemanager.data.repo.TagReferenceSnapshot,
    val parentTagName: String,
    val childTagName: String
)

/**
 * 批量操作结果
 */
data class BatchResult(
    val successCount: Int,
    val failureCount: Int
)

/**
 * 批量添加标签的明细结果
 */
data class TagBatchAddResult(
    val addedMediaPaths: List<String>,   // 真正新增的图片路径
    val skippedMediaPaths: List<String>, // 已存在该标签被跳过的图片路径
    val failedMediaPaths: List<String>,  // 添加抛异常而失败的图片路径（同样要打红光）
    val failureCount: Int
)

/**
 * 打标签后的闪烁反馈结果
 */
data class TagFlashResult(
    val greenUris: Set<String>,   // 真正新增（绿闪）
    val redUris: Set<String>,     // 已存在重复或添加失败（红闪）
    val failureCount: Int,
    val tagNames: List<String>    // 涉及的标签名（用于文案）
)

