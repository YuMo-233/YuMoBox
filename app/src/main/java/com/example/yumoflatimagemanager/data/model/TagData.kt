package com.example.yumoflatimagemanager.data.model

import com.example.yumoflatimagemanager.data.local.TagReferenceEntity

/**
 * 标签数据模型，用于文件存储
 * 包含标签基本信息、媒体关联、引用关系等完整数据
 */
data class TagData(
    var id: Long = 0,
    var parentId: Long? = null,
    var name: String,
    var sortOrder: Int = 0,  // 保留用于兼容性，将逐步废弃
    var referencedGroupSortOrder: Int = 0,  // 有引用标签的本体标签组的排序值
    var normalGroupSortOrder: Int = 0,      // 无引用标签的本体标签组的排序值
    var isExpanded: Boolean = true,  // 标签是否展开
    var imageCount: Int = 0,  // 标签包含的图片数量（包含引用标签）
    var directImageCount: Int = 0,  // 直接关联的图片数量
    var totalImageCount: Int = 0,   // 包含所有引用标签的图片总数
    var referencedCount: Int = 0,    // 被其他标签引用的次数
    
    // === SHA-256 哈希匹配相关字段 ===
    
    /**
     * 图片 SHA-256 哈希集合（新方式）
     * 替代 mediaPaths 用于图片匹配
     */
    var imageHashes: MutableSet<String> = mutableSetOf(),
    
    /**
     * 是否需要迁移（如果存在 mediaPaths 则为 true）
     */
    var needsMigration: Boolean = false,
    
    /**
     * 迁移状态
     */
    var migrationStatus: MigrationStatus = MigrationStatus.NOT_STARTED,
    
    /**
     * 媒体ID 地址槽：哈希 → 媒体地址（content:// 形态）
     * 与 hashToFilePathMap 共同构成"两个地址槽"：判定时命中任一即视为地址可用。
     * 地址只是缓存，可随时由"媒体地址校准"重建。
     */
    var hashToPathMap: MutableMap<String, String> = mutableMapOf(),

    /**
     * 文件地址槽：哈希 → 文件路径（/storage/... 或 file:// 形态）
     * 私密相册（安全模式）与被批量移动过的图片主要走这一形态。
     */
    var hashToFilePathMap: MutableMap<String, String> = mutableMapOf(),

    /**
     * 哈希 → 文件大小。用于地址校验与"按大小找回地址"（大小只作预过滤，不作裁决）。
     */
    var hashToFileSizeMap: MutableMap<String, Long> = mutableMapOf(),
    
    /**
     * 直接关联的媒体文件路径列表（旧方式，保留用于向后兼容和迁移）
     * @deprecated 使用 imageHashes 替代
     */
    @Deprecated("Use imageHashes instead", level = DeprecationLevel.WARNING)
    var mediaPaths: MutableList<String> = mutableListOf(),
    
    var referencedTags: MutableList<ReferencedTag> = mutableListOf(),  // 该标签引用的其他标签
    var parentReferences: MutableList<ParentReference> = mutableListOf()  // 引用该标签的其他标签
) {
    /**
     * 引用标签信息
     */
    data class ReferencedTag(
        var childTagId: Long,
        var sortOrder: Int = 0
    )

    /**
     * 父引用信息（被其他标签引用）
     */
    data class ParentReference(
        var parentTagId: Long,
        var sortOrder: Int = 0
    )
    
    /**
     * 转换为 TagEntity 对象
     */
    fun toTagEntity(): com.example.yumoflatimagemanager.data.local.TagEntity {
        return com.example.yumoflatimagemanager.data.local.TagEntity(
            id = id,
            parentId = parentId,
            name = name,
            sortOrder = sortOrder,
            referencedGroupSortOrder = referencedGroupSortOrder,
            normalGroupSortOrder = normalGroupSortOrder,
            isExpanded = isExpanded,
            imageCount = imageCount
        )
    }
    
    /**
     * 检查是否需要迁移
     * 如果存在旧的 mediaPaths 数据，则需要迁移
     */
    fun checkNeedsMigration(): Boolean {
        // 检查 needsMigration 标志或 mediaPaths 是否为空
        // 只要 mediaPaths 不为空，就需要继续迁移
        // 因为可能还有旧路径没有转换为哈希
        @Suppress("DEPRECATION")
        return needsMigration || mediaPaths.isNotEmpty()
    }
    
    /**
     * 添加图片哈希到标签
     * @param hash SHA-256 哈希值
     * @param path 可选的文件路径（用于反向映射）
     */
    /**
     * 添加图片哈希到标签
     * @param hash SHA-256 哈希值
     * @param address 可选地址，按形态写入对应槽位（content:// → 媒体ID槽，其余 → 文件路径槽）
     * @param size 可选文件大小，用于后续地址校验与按大小找回
     */
    fun addImageHash(hash: String, address: String? = null, size: Long? = null) {
        imageHashes.add(hash)
        if (address != null) {
            recordAddress(hash, address)
        }
        if (size != null && size > 0) {
            hashToFileSizeMap[hash] = size
        }
    }

    /**
     * 按地址形态写入对应槽位（不改动 imageHashes）
     */
    fun recordAddress(hash: String, address: String) {
        if (address.startsWith("content://")) {
            hashToPathMap[hash] = address
        } else {
            hashToFilePathMap[hash] = address
        }
    }

    /**
     * 该身份当前已知的全部地址（两个槽，可能为空或一条）
     */
    fun addressesOf(hash: String): List<String> {
        val result = mutableListOf<String>()
        hashToPathMap[hash]?.let { result.add(it) }
        hashToFilePathMap[hash]?.let { result.add(it) }
        return result
    }

    /**
     * 移除图片哈希（连同它的地址与大小一起清理）
     * @param hash SHA-256 哈希值
     */
    fun removeImageHash(hash: String) {
        imageHashes.remove(hash)
        hashToPathMap.remove(hash)
        hashToFilePathMap.remove(hash)
        hashToFileSizeMap.remove(hash)
    }
}

/**
 * 标签迁移状态枚举
 */
enum class MigrationStatus {
    /** 未开始迁移 */
    NOT_STARTED,
    
    /** 迁移中 */
    IN_PROGRESS,
    
    /** 迁移完成 */
    COMPLETED,
    
    /** 迁移失败 */
    FAILED,
    
    /** 部分成功 */
    PARTIAL_SUCCESS
}
