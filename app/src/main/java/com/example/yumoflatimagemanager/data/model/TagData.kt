package com.example.yumoflatimagemanager.data.model

import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.local.TagReferenceEntity
import com.squareup.moshi.JsonClass

/**
 * 标签数据模型，用于文件存储
 * 包含标签基本信息、媒体关联、引用关系等完整数据
 *
 * 说明：使用 Moshi codegen（@JsonClass）而非反射适配器——反射路径在 release(R8) 下
 * 对"JSON 里缺失的字段"不会应用 Kotlin 默认值、而是留成 null（见 ADR 0009）。
 */
@JsonClass(generateAdapter = true)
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
    
    // === 图片身份（内容哈希 → 身份卡） ===

    /**
     * 图片身份卡：哈希 → 身份卡（内容哈希 + 两个地址槽 + 文件大小），hash 即键。
     *
     * 取代原先并列的 imageHashes / hashToPathMap / hashToFilePathMap / hashToFileSizeMap 四本账，
     * 让"一张图"在标签档案里只有一处记录（见 ADR 0025）。hash 作 key 保持 O(1) 查询。
     */
    var images: MutableMap<String, ImageIdentity> = mutableMapOf(),

    /**
     * 是否需要迁移（如果存在 mediaPaths 则为 true）
     */
    var needsMigration: Boolean = false,
    
    /**
     * 迁移状态
     */
    var migrationStatus: MigrationStatus = MigrationStatus.NOT_STARTED,

    /**
     * 直接关联的媒体文件路径列表（旧方式，保留用于向后兼容和迁移）
     *
     * 现存内容全部是"算不出内容哈希的视频"的 content:// 地址：它们没有 hash，塞不进 images。
     * 等视频封面帧 dHash 回填后自然清空。
     * @deprecated 使用 images 替代
     */
    @Deprecated("Use images instead", level = DeprecationLevel.WARNING)
    var mediaPaths: MutableList<String> = mutableListOf(),

    var referencedTags: MutableList<ReferencedTag> = mutableListOf(),  // 该标签引用的其他标签
    var parentReferences: MutableList<ParentReference> = mutableListOf()  // 引用该标签的其他标签
) {
    /**
     * 图片身份卡：一张图在标签档案里的唯一记录。
     *
     * uri = 媒体ID 地址槽（content:// 形态），path = 文件路径槽（/storage 或 file:// 形态），
     * cloudId = 云图地址槽（`yumocloud://<remoteId>` 形态，阶段二；本机无文件时代表"这张图在云上"），
     * size = 文件字节大小。所有字段都可缺失：缺失即"未知"，由媒体地址校准后续补全。
     *
     * 三个地址槽都只是"快车道线索、非权威"——找不到就退回"字节大小 + 内容哈希"确认（见 CONTEXT「图片地址」）。
     */
    @JsonClass(generateAdapter = true)
    data class ImageIdentity(
        var uri: String? = null,
        var path: String? = null,
        var cloudId: String? = null,
        var size: Long? = null
    )

    /**
     * 引用标签信息
     */
    @JsonClass(generateAdapter = true)
    data class ReferencedTag(
        var childTagId: Long,
        var sortOrder: Int = 0
    )

    /**
     * 父引用信息（被其他标签引用）
     */
    @JsonClass(generateAdapter = true)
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
     * 解析后归一：把"JSON 里没有、于是在 release(R8) 构建下被留成 null"的集合/Map 字段补成空集合。
     *
     * 背景（见 ADR 0009）：R8 开启时，Moshi 反射适配器遇到"文件里缺失的字段"不会走 Kotlin 默认值，
     * 而是留成 null。老标签文件缺 images 时，取址代码的 `.values` 会直接抛 NPE——release 专属，
     * debug 与关闭 R8 都不复现。
     *
     * 注意：这里用 `as Any?` 中转，避免编译器把"非空类型 == null"判成恒假而把兜底优化掉。
     */
    fun normalizeAfterParse(): TagData {
        if ((images as Any?) == null) images = mutableMapOf()
        @Suppress("DEPRECATION")
        if ((mediaPaths as Any?) == null) mediaPaths = mutableListOf()
        if ((referencedTags as Any?) == null) referencedTags = mutableListOf()
        if ((parentReferences as Any?) == null) parentReferences = mutableListOf()
        return this
    }

    /**
     * 添加图片身份（已存在则补字段，不覆盖已有值）
     * @param hash 内容哈希（图片 SHA-256 / 视频封面帧 dHash）
     * @param address 可选地址，按形态写入对应槽位（content:// → uri 槽，其余 → path 槽）
     * @param size 可选文件大小，用于后续地址校验与按大小找回
     */
    fun addImageHash(hash: String, address: String? = null, size: Long? = null) {
        val identity = images.getOrPut(hash) { ImageIdentity() }
        if (address != null) {
            recordAddress(hash, address)
        }
        if (size != null && size > 0) {
            identity.size = size
        }
    }

    /**
     * 按地址形态写入对应槽位（不改动哈希键集合）
     */
    fun recordAddress(hash: String, address: String) {
        val identity = images.getOrPut(hash) { ImageIdentity() }
        when {
            address.startsWith("yumocloud://") -> identity.cloudId = address
            address.startsWith("content://") -> identity.uri = address
            else -> identity.path = address
        }
    }

    /**
     * 该身份当前已知的全部地址（三个槽，可能为空或多条）。
     *
     * 云图槽（`yumocloud://<remoteId>`）**原样返回**：全部取址方（FilterEngine 的 uriSet、
     * VideoIdentityUtils.identityOf）都以 `Uri.toString()` 作键，而 `ImageItem.uri` 同样是
     * `yumocloud://<remoteId>`（见 CloudUri），两边字符串逐字一致才能命中。
     */
    fun addressesOf(hash: String): List<String> =
        images[hash]?.let { withCloudAliases(listOf(it.uri, it.path, it.cloudId)) } ?: emptyList()

    /**
     * 全部身份的地址扁平化（媒体ID槽 + 文件路径槽 + 云图槽），供取址方复用。
     */
    fun allAddresses(): List<String> =
        images.values.flatMap { withCloudAliases(listOf(it.uri, it.path, it.cloudId)) }

    /**
     * 云图地址同时给出规范化形式（ADR 0057：旧 `yumocloud://<remoteId>` 与新
     * `yumocloud://<provider>/<account>/<remoteId>` 指同一张图）。档案里存的旧串**原样不改**，
     * 只在读路径补一个别名，避免旧档案与新 ImageItem.uri 失配。
     */
    private fun withCloudAliases(addresses: List<String?>): List<String> {
        val out = ArrayList<String>(addresses.size)
        for (address in addresses) {
            if (address == null) continue
            out.add(address)
            if (address.startsWith("yumocloud://")) {
                val canonical = CloudUri.canonical(address)
                if (canonical != null && canonical != address) out.add(canonical)
            }
        }
        return out
    }

    /**
     * 移除图片身份（整张卡一起走）
     * @param hash 内容哈希
     */
    fun removeImageHash(hash: String) {
        images.remove(hash)
    }

    /**
     * 合并旧格式（四个并列字段）到 images：纯函数、幂等。
     *
     * 四个来源取键并集，逐 hash **只补缺失字段、不覆盖已有值**——半升级文件里 images 是较新的
     * 事实，不能被旧键回冲。size <= 0 视为未知落 null。
     *
     * 非线程安全：调用方须保证同一实例不被并发合并（生产路径只在新建对象上调用，见 TagFileManager.parseTagData）。
     * @return 是否发生了实际新增/补全（供"是否需要写回磁盘"判定）
     */
    fun mergeLegacy(legacy: LegacyTagIdentity?): Boolean {
        if (legacy == null) return false
        var changed = false
        val hashes = LinkedHashSet<String>()
        legacy.imageHashes?.let { hashes.addAll(it) }
        legacy.hashToPathMap?.keys?.let { hashes.addAll(it) }
        legacy.hashToFilePathMap?.keys?.let { hashes.addAll(it) }
        legacy.hashToFileSizeMap?.keys?.let { hashes.addAll(it) }

        for (hash in hashes) {
            val existing = images[hash]
            val identity = existing ?: ImageIdentity().also { images[hash] = it; changed = true }

            val uri = legacy.hashToPathMap?.get(hash)
            if (uri != null && identity.uri == null) {
                identity.uri = uri
                changed = true
            }
            val path = legacy.hashToFilePathMap?.get(hash)
            if (path != null && identity.path == null) {
                identity.path = path
                changed = true
            }
            val size = legacy.hashToFileSizeMap?.get(hash)
            if (size != null && size > 0 && identity.size == null) {
                identity.size = size
                changed = true
            }
        }
        return changed
    }

    /**
     * 只读视图：内容哈希集合 = images.keys。不参与序列化。
     * 保留旧名以缩小读方改动面；写操作走 addImageHash / recordAddress / removeImageHash。
     */
    val imageHashes: Set<String> get() = images.keys
}

/**
 * 旧标签文件里的四个并列身份字段，只在懒迁移时读取，绝不写回。
 * 字段全部可空：老文件可能只有其中一部分（见 docs/MIGRATIONS.md）。
 */
@JsonClass(generateAdapter = true)
data class LegacyTagIdentity(
    val imageHashes: List<String>? = null,
    val hashToPathMap: Map<String, String>? = null,
    val hashToFilePathMap: Map<String, String>? = null,
    val hashToFileSizeMap: Map<String, Long>? = null
)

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
