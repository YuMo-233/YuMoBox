package com.example.yumoflatimagemanager.data.repo

import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapBackfill
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapLookup
import com.example.yumoflatimagemanager.data.local.MediaTagCrossRef
import com.example.yumoflatimagemanager.data.local.TagDao
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.data.local.TagStatistics
import com.example.yumoflatimagemanager.data.local.TagReferenceEntity
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.model.TagFileManager
import com.example.yumoflatimagemanager.data.cache.ImageHashCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.ArrayDeque

/**
 * 标签及其引用关系排序值的数据?
 */
data class TagWithReferenceOrder(
    val tag: TagEntity,
    val referenceSortOrder: Int
)

/**
 * 引用删除前的快照（Item 461 / I6）。
 * 记录父侧、子侧各自的 sortOrder：引用关系是双向记录的，撤回时要按原值写回，
 * 否则重新 addTagReference 会把引用排到队尾，出现"撤回后顺序变了"。
 */
data class TagReferenceSnapshot(
    val parentTagId: Long,
    val childTagId: Long,
    val parentTagName: String,
    val childTagName: String,
    val parentSortOrder: Int,
    val childSortOrder: Int
)

interface TagRepository {
	fun observeRootTags(): Flow<List<TagWithChildren>>
	fun getAllTags(): Flow<List<TagEntity>>
	suspend fun getAllTagsList(): List<TagEntity>
	/**
	 * 创建标签。
	 * @param preferredId 撤回删除时传入原 id：能复用就复用（云端那条还是同一个文件，
	 *   不会变成"删旧建新"留下孤儿），并顺手清掉该 id 的墓碑。已被占用/非法时退回自动发号。
	 */
	suspend fun createTag(name: String, parentId: Long? = null, preferredId: Long? = null): Long
	suspend fun renameTag(id: Long, newName: String, parentId: Long? = null)
	suspend fun deleteTag(id: Long)
	suspend fun addTagToMedia(mediaPath: String, tagId: Long): Boolean

    /**
     * 批量加标签：一次读盘、内存里逐个追加、最后**一次**写盘（Item 356-B）。
     * 返回与 mediaPaths 等长、按原顺序的「是否新加入」布尔列表。
     *
     * 默认实现是「逐张走 addTagToMedia」的慢路径，只给没有批量能力的实现兜底。
     */
    suspend fun addTagToMediaBatch(mediaPaths: List<String>, tagId: Long): List<Boolean> =
        mediaPaths.map { addTagToMedia(it, tagId) }
	suspend fun removeTagFromMedia(mediaPath: String, tagId: Long)
	suspend fun removeAllTagsFromMedia(mediaPath: String)
	
	/**
	 * 从所有标签中移除指定内容哈希（已知哈希的直接解绑，不重新计算）
	 * 用于标签回收站：删除档案超时且图片确认不存在时，按哈希将图片从各标签解绑
	 */
	suspend fun removeHashFromAllTags(hash: String)
	suspend fun updateMediaPath(oldPath: String, newPath: String)
	suspend fun isMediaTagged(mediaPath: String, tagId: Long): Boolean
	suspend fun areAllMediaTagged(mediaPaths: List<String>, tagId: Long): Boolean
	suspend fun getMediaPathsByAnyTag(tagIds: List<Long>): List<String>
	suspend fun updateTagParent(tagId: Long, newParentId: Long?)
	suspend fun updateTagSort(tagId: Long, sortOrder: Int)
	suspend fun updateReferencedGroupSortOrder(tagId: Long, sortOrder: Int)
	suspend fun updateNormalGroupSortOrder(tagId: Long, sortOrder: Int)
	suspend fun getDescendantTagIds(tagId: Long): List<Long>
	suspend fun getAllTaggedMediaPaths(): List<String>
	
	// === SHA-256 哈希匹配相关方法 ===
	/**
	 * 通过哈希值获取图片路?
	 * @param tagIds 标签 ID 列表
	 * @return 匹配的图片路径列?
	 */
	suspend fun getImagePathsByHashes(tagIds: List<Long>): List<String>
	
	/**
	 * 添加哈希到标?
	 * @param imageHash 图片 SHA-256 哈希?
	 * @param tagId 标签 ID
	 */
	suspend fun addHashToTag(imageHash: String, tagId: Long)
	
	/**
	 * 从标签移除哈?
	 * @param imageHash 图片 SHA-256 哈希?
	 * @param tagId 标签 ID
	 */
	suspend fun removeHashFromTag(imageHash: String, tagId: Long)
	
	/**
	 * 检查图片是否被标签（通过哈希?
	 * @param imageHash 图片 SHA-256 哈希?
	 * @param tagId 标签 ID
	 * @return 是否被标?
	 */
	suspend fun isImageTagged(imageHash: String, tagId: Long): Boolean
	
	// 新的标签功能
	suspend fun addTagReference(parentTagId: Long, childTagId: Long): Boolean
	suspend fun removeTagReference(parentTagId: Long, childTagId: Long)

	/**
	 * 删除引用前快照（Item 461 / I6）。
	 * 引用不存在或任一侧标签缺失时返回 null，调用方据此决定是否提供撤回。
	 */
	suspend fun snapshotTagReference(parentTagId: Long, childTagId: Long): TagReferenceSnapshot?

	/** 按快照恢复被删除的引用（Item 461 / I6）。幂等：已存在则只修 sortOrder。 */
	suspend fun restoreTagReference(snapshot: TagReferenceSnapshot)
	suspend fun getTagReferences(parentTagId: Long): List<TagWithReferenceOrder>
	suspend fun getTagReferencesByChildId(childTagId: Long): List<TagReferenceEntity>
	suspend fun getTagStatistics(tagId: Long): TagStatistics
	suspend fun updateTagImageCount(tagId: Long)
	suspend fun getAllReferencedTagIds(tagId: Long): List<Long>
	suspend fun getTagById(tagId: Long): TagEntity?
	suspend fun getParentTagIds(tagId: Long): List<Long>
	suspend fun getTagsByParentId(parentId: Long): List<TagEntity>
	suspend fun updateTagReferenceSort(parentTagId: Long, childTagId: Long, sortOrder: Int)
	suspend fun checkAndFixSortOrderDuplicates(parentTagId: Long)
	suspend fun moveChildTag(parentTagId: Long, fromIndex: Int, toIndex: Int)
	suspend fun refreshTags()

	// —— 整对象读写（业务层不越过仓库直连 TagFileManager，见 ADR 0039）——
	/** 读全部标签的完整对象（供地址校准/回填/云图登记等需要整卡操作的场景）。 */
	suspend fun getAllTagData(): List<TagData>
	/**
	 * 同步读标签快照（内存索引，ADR 0020 的 tagsSnapshot）。
	 * 供筛选热路径，**不切换线程**；勿在 UI 线程大量调用。
	 */
	fun allTagDataSnapshot(): List<TagData>
	/** 读单个标签的完整对象。 */
	suspend fun getTagData(tagId: Long): TagData?
	/** 写回整份标签对象（内容变更，会触发 tagChanges）。 */
	suspend fun writeTagData(tagData: TagData)
	/** 标签数据变更事件（SharedFlow），供统计/缓存订阅。 */
	val tagChanges: kotlinx.coroutines.flow.SharedFlow<Unit>
}

/**
 * 标签文件根目录（供同步上传扫描定位）。业务层不直连 TagFileManager，见 ADR 0039。
 * 保留在 data/repo 包内是有意的——它仍读 TagFileManager，但调用方只见本函数。
 */
fun tagsRootDirectory(): java.io.File = TagFileManager.getTagsRootDirectory()

/**
 * 基于文件存储的TagRepository实现
 */
class FileTagRepositoryImpl(
    private val dao: TagDao,
    private val context: android.content.Context
) : TagRepository {
    
    // 计数器，用于生成新标签ID
    private var tagIdCounter: Long = 0L

    /**
     * 串行化"算号 + 落盘"。
     *
     * 为什么必须：`addTagImmediate`（引用对话框快速创建）没有防抖，两处并发创建会同时读到同一个
     * max(id)，生成同一个 id → 后者覆盖前者的 `tag_N.json`，表现为"新建的标签丢了一个"。
     * 顺带也让"跳过已占用 id"的循环在并发下仍然正确。
     */
    private val createTagMutex = Mutex()
    
    override fun observeRootTags(): Flow<List<TagWithChildren>> = flow {
        // 初始获取一次标签数?
        emit(getRootTagsWithChildren())
        
        // 监听标签变化通知，每次变化时重新获取数据
        TagFileManager.tagChanges.collect {
            emit(getRootTagsWithChildren())
        }
    }.flowOn(Dispatchers.IO)
    
    /**
     * 获取根标签及其子标签数据
     */
    private fun getRootTagsWithChildren(): List<TagWithChildren> {
        val allTags = TagFileManager.getAllTags()
        // 父子索引：每个根标签取子标签是 O(1)，不再是 O(根标签数 × 标签总数)
        val childrenByParent = TagFileManager.getTagsByParentIndex()
        
        // 筛选根标签并按排序字段排序（与DAO查询逻辑一致）
        val rootTags = allTags.filter { it.parentId == null }
            .sortedWith(compareBy(
                // 首先按排序值排序：有引用组排序值优先，否则使用普通组排序?1000000
                { tagData ->
                    if (tagData.referencedGroupSortOrder > 0) {
                        tagData.referencedGroupSortOrder
                    } else {
                        tagData.normalGroupSortOrder + 1000000
                    }
                },
                // 然后按名称排?
                { tagData -> tagData.name }
            ))
        
        // 将文件存储的TagData转换为数据库模型的TagWithChildren
        return rootTags.mapNotNull { tagData ->
            val tagEntity = tagData.toTagEntity()
            
            // 使用父子索引直接取子标签
            val children = childrenByParent[tagData.id].orEmpty()
                .map { it.toTagEntity() }
            
            // 创建引用标签实体
            val referencedTags = tagData.referencedTags.map { ref ->
                TagReferenceEntity(
                    parentTagId = tagData.id,
                    childTagId = ref.childTagId,
                    sortOrder = ref.sortOrder
                )
            }
            
            TagWithChildren(tagEntity, children, referencedTags)
        }
    }
    
    override fun getAllTags(): Flow<List<TagEntity>> = flow {
        // 初始获取一次标签数?
        emit(getAllTagsList())
        
        // 监听标签变化通知，每次变化时重新获取数据
        TagFileManager.tagChanges.collect {
            emit(getAllTagsList())
        }
    }.flowOn(Dispatchers.IO)
    
    override suspend fun getAllTagsList(): List<TagEntity> = withContext(Dispatchers.IO) {
        TagFileManager.getAllTags().map { it.toTagEntity() }
    }
    
    override suspend fun createTag(name: String, parentId: Long?, preferredId: Long?): Long = withContext(Dispatchers.IO) {
        createTagMutex.withLock {
            // 获取所有标签，从 max(id)+1 起找第一个**磁盘上不存在**的号。
            // 为什么不能直接用 max+1：删掉最大 id 的标签后新建，会复用同一 id 与同一路径
            // （tags/tag_N.json）。一旦基线里还留着这个路径，同步就可能把它当成"旧的同一个文件"，
            // 这是"新建标签立刻同步就消失"的放大器（ADR 0044）。
            val existingIds = TagFileManager.getAllTags().mapTo(java.util.HashSet()) { it.id }

            // 撤回删除优先复用原 id：文件路径不变，云端那条仍是同一个对象，
            // 不会退化成"删旧建新"。同时清掉旧墓碑，避免下轮同步凭残留证据删云端。
            val reusable = preferredId != null && preferredId > 0 && preferredId !in existingIds
            tagIdCounter = if (reusable) {
                preferredId!!
            } else {
                var nextId = (existingIds.maxOrNull() ?: 0L) + 1
                while (nextId in existingIds) nextId++
                nextId
            }

            val newTagData = TagData(
                id = tagIdCounter,
                name = name,
                parentId = parentId
            )

            TagFileManager.writeTag(newTagData)

            // 无论是否复用了原 id，都清掉这个 id 的墓碑：
            // 复用 → 文件"复活"，删除证据失效；不复用 → 原 id 的删除仍需保留（那是另一条真实删除），
            // 故只在复用时清。
            if (reusable) {
                com.example.yumoflatimagemanager.data.DeleteJournal.clear(
                    "tags/${TagFileManager.getTagFile(tagIdCounter).name}"
                )
            }

            tagIdCounter
        }
    }
    
    override suspend fun renameTag(id: Long, newName: String, parentId: Long?) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(id)
        if (tagData != null) {
            tagData.name = newName
            tagData.parentId = parentId
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun deleteTag(id: Long) {
        withContext(Dispatchers.IO) {
            // 1. 获取所有标?
            val allTags = TagFileManager.getAllTags()
            
            // 2. 遍历所有标签，更新引用关系
            for (tagData in allTags) {
                var isModified = false
                
                // 2.1 删除该标签的所有引用关系（作为父标签）
                val initialReferencedTagsSize = tagData.referencedTags.size
                tagData.referencedTags.removeIf { it.childTagId == id }
                if (tagData.referencedTags.size != initialReferencedTagsSize) {
                    isModified = true
                }
                
                // 2.2 删除该标签的所有被引用关系（作为引用标签）
                val initialParentReferencesSize = tagData.parentReferences.size
                tagData.parentReferences.removeIf { it.parentTagId == id }
                if (tagData.parentReferences.size != initialParentReferencesSize) {
                    isModified = true
                }
                
                // 2.3 处理子标签：将子标签的父级设为null
                if (tagData.parentId == id) {
                    tagData.parentId = null
                    isModified = true
                }
                
                // 2.4 只有在标签数据发生变化时才更新文?
                if (isModified) {
                    TagFileManager.writeTag(tagData)
                }
            }
            
            // 3. 最后删除标签本?
            TagFileManager.deleteTag(id)
        }
    }
    
    /**
     * 标签路径的内容身份：优先本地像素哈希；云图（本机无文件）退回只读本地哈希映射表；
     * 仍拿不到再走原有的封面帧 dHash 兜底。不下载、不刷新映射表。
     */
    private suspend fun identityHash(mediaPath: String): String? {
        val uri = runCatching { android.net.Uri.parse(mediaPath) }.getOrNull() ?: return null
        var hash = runCatching { ImageHashCache.getOrComputeHash(context, uri) }.getOrNull()
        var cloudLookupMissed = false
        if (hash == null && CloudUri.isCloud(uri)) {
            hash = runCatching { CloudHashMapLookup.pixelHashForCloudUri(context, mediaPath) }.getOrNull()
            cloudLookupMissed = hash == null
        }
        if (hash == null) {
            hash = runCatching {
                com.example.yumoflatimagemanager.utils.VideoIdentityUtils.computeFrameDHash(context, uri)
            }.getOrNull()
        }
        if (cloudLookupMissed) {
            runCatching { CloudHashMapBackfill.schedule(context) }
        }
        return hash
    }

    override suspend fun addTagToMedia(mediaPath: String, tagId: Long): Boolean = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData == null) return@withContext false
        var added = false
        
        // 新逻辑：使用哈希匹配而不是路?
        try {
            val hash = identityHash(mediaPath)
            
            if (hash != null) {
                val uri = android.net.Uri.parse(mediaPath)
                // 2. 添加哈希到标?
                if (!tagData.imageHashes.contains(hash)) {
                    // 记录身份 + 地址（按形态入槽）+ 文件大小；大小用于日后地址校验与按大小找回
                    val size = com.example.yumoflatimagemanager.utils.MediaAddressUtils.fileSizeOf(context, uri)
                    tagData.addImageHash(hash, mediaPath, if (size > 0) size else null)
                    // 双地址写入：公开态下顺手记下文件路径槽，进安全模式后可零成本命中
                    com.example.yumoflatimagemanager.utils.MediaAddressUtils.resolveFilePath(context, uri)
                        ?.let { tagData.recordAddress(hash, it) }
                    TagFileManager.writeTag(tagData)
                    added = true
                    android.util.Log.d("TagRepository", "成功添加哈希到标签：tagId=$tagId, hash=${hash.take(16)}...")
                } else {
                    android.util.Log.d("TagRepository", "哈希已存在于标签：tagId=$tagId")
                }
            } else {
                // 哈希计算失败，回退到旧方法（向后兼容）
                android.util.Log.w("TagRepository", "哈希计算失败，回退到路径匹配：mediaPath=$mediaPath")
                @Suppress("DEPRECATION", "kotlin:S1874")
                if (!tagData.mediaPaths.contains(mediaPath)) {
                    tagData.mediaPaths.add(mediaPath)
                    // 记账按哈希口径（ADR 0014）：仅落 mediaPaths 的遗留成员不计入 directImageCount
                    tagData.directImageCount = tagData.imageHashes.size
                    TagFileManager.writeTag(tagData)
                    added = true
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("TagRepository", "添加标签失败：mediaPath=$mediaPath, tagId=$tagId", e)
            // 异常情况下回退到旧方法
            @Suppress("DEPRECATION", "kotlin:S1874")
            if (!tagData.mediaPaths.contains(mediaPath)) {
                tagData.mediaPaths.add(mediaPath)
                // 记账按哈希口径（ADR 0014）：仅落 mediaPaths 的遗留成员不计入 directImageCount
                tagData.directImageCount = tagData.imageHashes.size
                TagFileManager.writeTag(tagData)
                added = true
            }
        }
        return@withContext added
    }
    
    /**
     * 批量加标签（Item 356-B）：**读一次 → 内存逐个追加 → 写一次**。
     *
     * 旧路径 addTagToMedia 每张图都 readTag→改→writeTag，N 张图 = N 次全量重写整个标签 JSON，
     * 字节量 O(N²)（标签已含 1 万哈希时，加 100 张要重写 133 MB，外推 5000 张 ≈ 6.7 GB）。
     * 这里把 N 次读压成 1 次、N 次写压成 1 次，字节量降到 O(标签体积)。
     *
     * **原子性**：所有改动落在 TagFileManager.copyForWrite 出的副本上，只有最后一次
     * TagFileManager.writeTag 成功才让副本进缓存；写失败时磁盘与内存都保持原文件不变
     *（底层 AtomicFile 先写 .tmp 再 rename，最坏情况旧文件原样还在，不会留半截 JSON）。
     * 单张图的哈希/地址计算失败只影响那一张（返回 false），不影响其余。
     *
     * @return 与输入等长、按原顺序的「是否新加入」；mediaPaths 为空返回空列表；
     *         标签不存在则全为 false；写盘失败抛 IOException（磁盘保持原样，由调用方按整批失败处理）。
     */
    override suspend fun addTagToMediaBatch(mediaPaths: List<String>, tagId: Long): List<Boolean> =
        withContext(Dispatchers.IO) {
            val results = MutableList(mediaPaths.size) { false }
            if (mediaPaths.isEmpty()) return@withContext results

            // 一次读回（命中缓存则不再落盘）
            val source = TagFileManager.readTag(tagId) ?: return@withContext results
            // 在副本上改：写盘失败时内存与磁盘都保持旧数据
            val working = TagFileManager.copyForWrite(source)
            var mutated = false

            mediaPaths.forEachIndexed { index, mediaPath ->
                try {
                    // 1. 计算图片 SHA-256 哈希
                    val hash = identityHash(mediaPath)

                    if (hash != null) {
                        val uri = android.net.Uri.parse(mediaPath)
                        // 2. 添加哈希到标签
                        if (working.imageHashes.contains(hash)) {
                            android.util.Log.d("TagRepository", "哈希已存在于标签：tagId=$tagId")
                        } else {
                            val size = com.example.yumoflatimagemanager.utils.MediaAddressUtils.fileSizeOf(context, uri)
                            working.addImageHash(hash, mediaPath, if (size > 0) size else null)
                            // 双地址写入：公开态下顺手记下文件路径槽，进安全模式后可零成本命中
                            com.example.yumoflatimagemanager.utils.MediaAddressUtils.resolveFilePath(context, uri)
                                ?.let { working.recordAddress(hash, it) }
                            results[index] = true
                            mutated = true
                        }
                    } else {
                        // 哈希计算失败，回退到旧方法（向后兼容）
                        android.util.Log.w("TagRepository", "哈希计算失败，回退到路径匹配：mediaPath=$mediaPath")
                        if (!working.mediaPaths.contains(mediaPath)) {
                            @Suppress("DEPRECATION", "kotlin:S1874")
                            working.mediaPaths.add(mediaPath)
                            // 记账按哈希口径（ADR 0014）：仅落 mediaPaths 的遗留成员不计入 directImageCount
                            working.directImageCount = working.imageHashes.size
                            results[index] = true
                            mutated = true
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("TagRepository", "添加标签失败：mediaPath=$mediaPath, tagId=$tagId", e)
                    if (!working.mediaPaths.contains(mediaPath)) {
                        @Suppress("DEPRECATION", "kotlin:S1874")
                        working.mediaPaths.add(mediaPath)
                        working.directImageCount = working.imageHashes.size
                        results[index] = true
                        mutated = true
                    }
                }
            }

            if (mutated) {
                if (!TagFileManager.writeTag(working)) {
                    // 写盘失败：磁盘与内存都保持原文件。抛出去让调用方按「整批失败」处理，
                    // 不能返回全 false（那会被上层误算成「已存在、跳过」，等于静默失败）。
                    android.util.Log.e("TagRepository", "批量写标签失败：tagId=$tagId，磁盘保持原样")
                    throw java.io.IOException("批量写标签失败：tagId=$tagId，磁盘保持原样")
                }
            }
            results
        }
    override suspend fun removeTagFromMedia(mediaPath: String, tagId: Long) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData == null) return@withContext
        
        // 新逻辑：使用哈希匹配而不是路?
        try {
            val hash = identityHash(mediaPath)
            
            if (hash != null) {
                // 2. 从标签移除哈?
                if (tagData.imageHashes.contains(hash)) {
                    tagData.removeImageHash(hash)
                    TagFileManager.writeTag(tagData)
                    android.util.Log.d("TagRepository", "成功从标签移除哈希：tagId=$tagId, hash=${hash.take(16)}...")
                } else {
                    android.util.Log.d("TagRepository", "哈希不存在于标签：tagId=$tagId")
                }
            } else {
                // 哈希计算失败，回退到旧方法（向后兼容）
                android.util.Log.w("TagRepository", "哈希计算失败，回退到路径匹配：mediaPath=$mediaPath")
                @Suppress("DEPRECATION", "kotlin:S1874")
                if (tagData.mediaPaths.contains(mediaPath)) {
                    tagData.mediaPaths.remove(mediaPath)
                    // 记账按哈希口径（ADR 0014）
                    tagData.directImageCount = tagData.imageHashes.size
                    TagFileManager.writeTag(tagData)
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("TagRepository", "移除标签失败：mediaPath=$mediaPath, tagId=$tagId", e)
            // 异常情况下回退到旧方法
            @Suppress("DEPRECATION", "kotlin:S1874")
            if (tagData.mediaPaths.contains(mediaPath)) {
                tagData.mediaPaths.remove(mediaPath)
                // 记账按哈希口径（ADR 0014）
                tagData.directImageCount = tagData.imageHashes.size
                TagFileManager.writeTag(tagData)
            }
        }
    }
    
    override suspend fun removeAllTagsFromMedia(mediaPath: String) = withContext(Dispatchers.IO) {
        val allTags = TagFileManager.getAllTags()
        
        // 计算哈希?
        var hash: String? = null
        try {
            hash = identityHash(mediaPath)
        } catch (e: Exception) {
            android.util.Log.e("TagRepository", "计算哈希失败：mediaPath=$mediaPath", e)
        }
        
        for (tagData in allTags) {
            var isModified = false
            
            // 优先使用哈希匹配移除
            if (hash != null && tagData.imageHashes.contains(hash)) {
                tagData.removeImageHash(hash)
                isModified = true
            }
            
            // 同时保留旧方法作为补充（向后兼容?
            @Suppress("DEPRECATION", "kotlin:S1874")
            if (tagData.mediaPaths.contains(mediaPath)) {
                tagData.mediaPaths.remove(mediaPath)
                isModified = true
            }
            
            // 重新计算 directImageCount（按哈希口径，ADR 0014）
            if (isModified) {
                tagData.directImageCount = tagData.imageHashes.size
                TagFileManager.writeTag(tagData)
            }
        }
    }
    
    override suspend fun removeHashFromAllTags(hash: String) = withContext(Dispatchers.IO) {
        val allTags = TagFileManager.getAllTags()
        
        for (tagData in allTags) {
            if (tagData.imageHashes.contains(hash)) {
                tagData.removeImageHash(hash)
                // 按哈希口径回写（ADR 0014）
                tagData.directImageCount = tagData.imageHashes.size
                TagFileManager.writeTag(tagData)
            }
        }
    }
    
    override suspend fun updateMediaPath(oldPath: String, newPath: String) = withContext(Dispatchers.IO) {
        val allTags = TagFileManager.getAllTags()
        
        // 计算新旧路径的哈希?
        var oldHash: String? = null
        var newHash: String? = null
        try {
            oldHash = ImageHashCache.getOrComputeHash(oldPath)
            newHash = ImageHashCache.getOrComputeHash(newPath)
        } catch (e: Exception) {
            android.util.Log.e("TagRepository", "计算哈希失败：oldPath=$oldPath, newPath=$newPath", e)
        }
        
        for (tagData in allTags) {
            var isModified = false
            
            // 优先使用哈希匹配更新
            if (oldHash != null && tagData.imageHashes.contains(oldHash)) {
                // 移除旧哈?（整卡移除，不留 path/size 孤儿）
                tagData.removeImageHash(oldHash)

                // 添加新哈?
                if (newHash != null) {
                    val newSize = com.example.yumoflatimagemanager.utils.MediaAddressUtils
                        .fileSizeOf(context, android.net.Uri.parse(newPath))
                    tagData.addImageHash(newHash, newPath, if (newSize > 0) newSize else null)
                }
                
                isModified = true
            }
            
            // 同时保留旧方法作为补充（向后兼容?
            @Suppress("DEPRECATION", "kotlin:S1874")
            if (tagData.mediaPaths.contains(oldPath)) {
                tagData.mediaPaths.remove(oldPath)
                tagData.mediaPaths.add(newPath)
                isModified = true
            }
            
            if (isModified) {
                TagFileManager.writeTag(tagData)
            }
        }
    }
    
    override suspend fun isMediaTagged(mediaPath: String, tagId: Long): Boolean = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData == null) return@withContext false
        
        // 新逻辑：优先检查哈希匹?
        try {
            val uri = android.net.Uri.parse(mediaPath)
            var hash = ImageHashCache.getOrComputeHash(context, uri)
            if (hash == null) {
                // 视频算不出像素哈希：改用封面帧身份（见 ADR 0006）
                hash = com.example.yumoflatimagemanager.utils.VideoIdentityUtils.computeFrameDHash(context, uri)
            }
            if (hash != null) {
                return@withContext tagData.imageHashes.contains(hash)
            }
        } catch (e: Exception) {
            android.util.Log.e("TagRepository", "检查标签状态失败：mediaPath=$mediaPath, tagId=$tagId", e)
        }
        
        // 回退到旧方法（向后兼容）
        @Suppress("DEPRECATION", "kotlin:S1874")
        return@withContext tagData.mediaPaths.contains(mediaPath)
    }
    
    override suspend fun areAllMediaTagged(mediaPaths: List<String>, tagId: Long): Boolean = withContext(Dispatchers.IO) {
        if (mediaPaths.isEmpty()) return@withContext false
        
        val tagData = TagFileManager.readTag(tagId)
        if (tagData == null) return@withContext false
        
        // 新逻辑：使用哈希匹?
        try {
            var allHashesMatch = true
            for (path in mediaPaths) {
                val pathUri = try {
                    android.net.Uri.parse(path)
                } catch (e: Exception) {
                    allHashesMatch = false
                    break
                }
                var hash = ImageHashCache.getOrComputeHash(context, pathUri)
                if (hash == null) {
                    // 视频算不出像素哈希：改用封面帧身份（见 ADR 0006）
                    hash = com.example.yumoflatimagemanager.utils.VideoIdentityUtils.computeFrameDHash(context, pathUri)
                }
                if (hash == null || !tagData.imageHashes.contains(hash)) {
                    allHashesMatch = false
                    break
                }
            }
            
            if (allHashesMatch) {
                return@withContext true
            }
        } catch (e: Exception) {
            android.util.Log.e("TagRepository", "检查所有媒体标签失败：tagId=$tagId", e)
        }
        
        // 回退到旧方法（向后兼容）
        @Suppress("DEPRECATION", "kotlin:S1874")
        return@withContext tagData.mediaPaths.let { tagMediaPaths ->
            mediaPaths.all { tagMediaPaths.contains(it) }
        }
    }
    
    override suspend fun getMediaPathsByAnyTag(tagIds: List<Long>): List<String> = withContext(Dispatchers.IO) {
        if (tagIds.isEmpty()) return@withContext emptyList()
        
        val allMediaPaths = mutableSetOf<String>()
        val allTags = TagFileManager.getAllTags()
        
        for (tagId in tagIds) {
            val tagData = allTags.find { it.id == tagId }
            if (tagData != null) {
                // 地址有两个槽（媒体ID / 文件路径），取址时两者都要算上
                allMediaPaths.addAll(tagData.allAddresses())

                // 同时保留旧方法作为补充（向后兼容?
                @Suppress("DEPRECATION", "kotlin:S1874")
                allMediaPaths.addAll(tagData.mediaPaths)
            }
        }
        
        allMediaPaths.toList()
    }
    
    override suspend fun updateTagParent(tagId: Long, newParentId: Long?) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            tagData.parentId = newParentId
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun updateTagSort(tagId: Long, sortOrder: Int) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            tagData.sortOrder = sortOrder
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun updateReferencedGroupSortOrder(tagId: Long, sortOrder: Int) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            tagData.referencedGroupSortOrder = sortOrder
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun updateNormalGroupSortOrder(tagId: Long, sortOrder: Int) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            tagData.normalGroupSortOrder = sortOrder
            TagFileManager.writeTag(tagData)
        }
    }
    
    // 递归获取所有子孙标签id（包括引用的标签?
    override suspend fun getDescendantTagIds(tagId: Long): List<Long> = withContext(Dispatchers.IO) {
        val result = mutableSetOf<Long>()
        val visited = mutableSetOf<Long>()
        val queue = ArrayDeque<Long>()
        
        queue.add(tagId)
        visited.add(tagId)
        result.add(tagId)
        
        // 预建索引：避免每层 BFS 都对全量列表 filter 一遍（O(n²) → O(n+e)）
        val tagsById = TagFileManager.getAllTagsById()
        val childrenByParent = TagFileManager.getTagsByParentIndex()
        
        while (queue.isNotEmpty() && result.size < 1000) {
            val current = queue.removeFirst()
            
            // 获取子标签（通过parentId?
            val children = childrenByParent[current].orEmpty().map { it.id }
            for (child in children) {
                if (child !in visited) {
                    result.add(child)
                    visited.add(child)
                    queue.add(child)
                }
            }
            
            // 获取引用标签（通过tag_references?
            val tagData = tagsById[current]
            val references = tagData?.referencedTags?.map { it.childTagId } ?: emptyList()
            for (refId in references) {
                if (refId !in visited) {
                    result.add(refId)
                    visited.add(refId)
                    queue.add(refId)
                }
            }
        }
        
        result.toList()
    }
    
    // 获取所有被引用的标签ID（使用应用层循环检测）
    override suspend fun getAllReferencedTagIds(tagId: Long): List<Long> = withContext(Dispatchers.IO) {
        val result = mutableSetOf<Long>()
        val visited = mutableSetOf<Long>()
        val queue = ArrayDeque<Long>()
        
        queue.add(tagId)
        visited.add(tagId)
        
        // 预建索引：避免每层 BFS 都对全量列表 filter 一遍（O(n²) → O(n+e)）
        val tagsById = TagFileManager.getAllTagsById()
        val childrenByParent = TagFileManager.getTagsByParentIndex()
        
        while (queue.isNotEmpty() && result.size < 1000) {
            val current = queue.removeFirst()
            
            // 获取子标签（通过parentId?
            val children = childrenByParent[current].orEmpty().map { it.id }
            for (child in children) {
                if (child !in visited) {
                    result.add(child)
                    visited.add(child)
                    queue.add(child)
                }
            }
            
            // 获取引用标签（通过referencedTags?
            val tagData = tagsById[current]
            val references = tagData?.referencedTags?.map { it.childTagId } ?: emptyList()
            for (refId in references) {
                if (refId !in visited) {
                    result.add(refId)
                    visited.add(refId)
                    queue.add(refId)
                }
            }
        }
        
        // 返回包括原始标签在内的所有相关标签ID
        return@withContext if (result.isEmpty()) {
            listOf(tagId) // 如果没有引用关系，至少返回原始标签本?
        } else {
            result.toList()
        }
    }
    
    // 获取所有已打标签的媒体路径，用于计算未分类图片
    override suspend fun getAllTaggedMediaPaths(): List<String> = withContext(Dispatchers.IO) {
        val allTags = TagFileManager.getAllTags()
        val allMediaPaths = mutableSetOf<String>()
        
        for (tagData in allTags) {
            // 地址有两个槽（媒体ID / 文件路径），取址时两者都要算上
            allMediaPaths.addAll(tagData.allAddresses())
            // 同时保留旧方法作为补?
            @Suppress("DEPRECATION", "kotlin:S1874")
            allMediaPaths.addAll(tagData.mediaPaths)
        }
        
        allMediaPaths.toList()
    }
    
    // 添加标签引用（支持多对多关系?
    override suspend fun addTagReference(parentTagId: Long, childTagId: Long): Boolean = withContext(Dispatchers.IO) {
        val parentTagData = TagFileManager.readTag(parentTagId)
        val childTagData = TagFileManager.readTag(childTagId)
        
        if (parentTagData == null || childTagData == null) {
            return@withContext false
        }
        
        // 检查是否已存在
        if (parentTagData.referencedTags.any { it.childTagId == childTagId }) {
            return@withContext true // 已存在，返回成功
        }
        
        // 检查是否存在循环引?
        if (isCyclicReference(parentTagId, childTagId)) {
            return@withContext false // 存在循环引用，拒绝添?
        }
        
        // 添加引用关系到父标签
        parentTagData.referencedTags.add(TagData.ReferencedTag(childTagId, parentTagData.referencedTags.size * 1000))
        
        // 添加父引用关系到子标?
        childTagData.parentReferences.add(TagData.ParentReference(parentTagId, childTagData.parentReferences.size * 1000))
        
        // 写入文件
        TagFileManager.writeTag(parentTagData)
        TagFileManager.writeTag(childTagData)
        
        return@withContext true
    }
    
    /**
     * 检测是否存在循环引?
     * @param parentTagId 父标签ID
     * @param childTagId 子标签ID（被引用标签?
     * @return 如果存在循环引用则返回true，否则返回false
     */
    private suspend fun isCyclicReference(parentTagId: Long, childTagId: Long): Boolean = withContext(Dispatchers.IO) {
        // 1. 自循环检测：父标签不能引用自?
        if (parentTagId == childTagId) {
            return@withContext true
        }
        
        // 2. 祖先-子孙循环检测：检查子标签是否是父标签的祖?
        val tagsById = TagFileManager.getAllTagsById()
        val visited = mutableSetOf<Long>()
        val queue = ArrayDeque<Long>()
        
        queue.add(childTagId)
        visited.add(childTagId)
        
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            
            // 检查当前标签是否是父标?
            if (current == parentTagId) {
                return@withContext true // 检测到循环引用
            }
            
            // 获取当前标签的所有父引用
            val tagData = tagsById[current]
            
            // 检查直接父标签（通过parentId?
            val parentId = tagData?.parentId
            if (parentId != null && parentId !in visited) {
                visited.add(parentId)
                queue.add(parentId)
            }
            
            // 检查引用父标签（通过parentReferences?
            val parentReferences = tagData?.parentReferences?.map { it.parentTagId } ?: emptyList()
            for (refParentId in parentReferences) {
                if (refParentId !in visited) {
                    visited.add(refParentId)
                    queue.add(refParentId)
                }
            }
        }
        
        return@withContext false // 未检测到循环引用
    }
    
    // 移除标签引用
    override suspend fun removeTagReference(parentTagId: Long, childTagId: Long) = withContext(Dispatchers.IO) {
        val parentTagData = TagFileManager.readTag(parentTagId)
        val childTagData = TagFileManager.readTag(childTagId)
        
        if (parentTagData != null && childTagData != null) {
            // 从父标签移除引用关系
            parentTagData.referencedTags.removeIf { it.childTagId == childTagId }
            
            // 从子标签移除父引用关?
            childTagData.parentReferences.removeIf { it.parentTagId == parentTagId }
            
            // 写入文件
            TagFileManager.writeTag(parentTagData)
            TagFileManager.writeTag(childTagData)
        }
    }
    
    // 删除引用前快照（Item 461 / I6）：引用不存在或任一侧标签缺失时返回 null
    override suspend fun snapshotTagReference(parentTagId: Long, childTagId: Long): TagReferenceSnapshot? = withContext(Dispatchers.IO) {
        val parentTagData = TagFileManager.readTag(parentTagId)
        val childTagData = TagFileManager.readTag(childTagId)
        if (parentTagData == null || childTagData == null) return@withContext null

        val parentRef = parentTagData.referencedTags.firstOrNull { it.childTagId == childTagId }
        val childRef = childTagData.parentReferences.firstOrNull { it.parentTagId == parentTagId }
        if (parentRef == null || childRef == null) return@withContext null

        TagReferenceSnapshot(
            parentTagId = parentTagId,
            childTagId = childTagId,
            parentTagName = parentTagData.name,
            childTagName = childTagData.name,
            parentSortOrder = parentRef.sortOrder,
            childSortOrder = childRef.sortOrder
        )
    }

    // 按快照恢复引用（Item 461 / I6）：按原 sortOrder 写回两侧，幂等
    override suspend fun restoreTagReference(snapshot: TagReferenceSnapshot) = withContext(Dispatchers.IO) {
        val parentTagData = TagFileManager.readTag(snapshot.parentTagId)
        val childTagData = TagFileManager.readTag(snapshot.childTagId)
        if (parentTagData == null || childTagData == null) return@withContext

        val parentRef = parentTagData.referencedTags.firstOrNull { it.childTagId == snapshot.childTagId }
        if (parentRef == null) {
            parentTagData.referencedTags.add(TagData.ReferencedTag(childTagId = snapshot.childTagId, sortOrder = snapshot.parentSortOrder))
        } else {
            parentRef.sortOrder = snapshot.parentSortOrder
        }

        val childRef = childTagData.parentReferences.firstOrNull { it.parentTagId == snapshot.parentTagId }
        if (childRef == null) {
            childTagData.parentReferences.add(TagData.ParentReference(parentTagId = snapshot.parentTagId, sortOrder = snapshot.childSortOrder))
        } else {
            childRef.sortOrder = snapshot.childSortOrder
        }

        TagFileManager.writeTag(parentTagData)
        TagFileManager.writeTag(childTagData)
    }

    // 获取标签的引用标签（包含引用关系的排序值）
    override suspend fun getTagReferences(parentTagId: Long): List<TagWithReferenceOrder> = withContext(Dispatchers.IO) {
        val tagsById = TagFileManager.getAllTagsById()
        val parentTagData = tagsById[parentTagId]
        
        parentTagData?.let { tagData ->
            tagData.referencedTags.mapNotNull { ref ->
                tagsById[ref.childTagId]?.let { childTag ->
                    TagWithReferenceOrder(childTag.toTagEntity(), ref.sortOrder)
                }
            }
        } ?: emptyList()
    }
    
    // 获取某个标签的所有父引用
    override suspend fun getTagReferencesByChildId(childTagId: Long): List<TagReferenceEntity> = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(childTagId)
        
        tagData?.let { tag ->
            tag.parentReferences.map { parentRef ->
                TagReferenceEntity(
                    parentTagId = parentRef.parentTagId,
                    childTagId = childTagId,
                    sortOrder = parentRef.sortOrder
                )
            }
        } ?: emptyList()
    }
    
    // 获取标签的所有父标签和祖宗标签（使用应用层循环检测）
    override suspend fun getParentTagIds(tagId: Long): List<Long> = withContext(Dispatchers.IO) {
        val result = mutableListOf<Long>()
        val visited = mutableSetOf<Long>()
        val queue = ArrayDeque<Long>()
        
        queue.add(tagId)
        visited.add(tagId)
        
        val tagsById = TagFileManager.getAllTagsById()
        
        while (queue.isNotEmpty() && result.size < 1000) {
            val current = queue.removeFirst()
            
            val tagData = tagsById[current]
            
            // 获取直接引用当前标签的父标签
            tagData?.parentReferences?.forEach { parentRef ->
                if (parentRef.parentTagId !in visited) {
                    result.add(parentRef.parentTagId)
                    visited.add(parentRef.parentTagId)
                    queue.add(parentRef.parentTagId)
                }
            }
            
            // 获取通过层级关系（parentId）的父标?
            val parentId = tagData?.parentId
            if (parentId != null && parentId !in visited) {
                result.add(parentId)
                visited.add(parentId)
                queue.add(parentId)
            }
        }
        
        result.distinct()
    }
    
    // 获取标签统计信息
    // 口径（ADR 0014）：一律按内容哈希计数——一张图无论记录了几种地址形态都只算一张；
    // 地址槽降级为"哈希→地址"映射，遗留 mediaPaths 不参与统计。
    override suspend fun getTagStatistics(tagId: Long): TagStatistics = withContext(Dispatchers.IO) {
        val tagsById = TagFileManager.getAllTagsById()
        val tagData = tagsById[tagId]

        tagData?.let { tag ->
            // 直接数：按内容哈希去重（地址化名不再计入）
            val directCount = tag.imageHashes.size

            // 计算被引用次数
            val referencedCount = tag.parentReferences.size

            // 总数：本标签及全部子孙/引用标签的哈希并集（地址槽的 key 即哈希，一并并入兜底残缺身份）
            val descendantIds = getDescendantTagIds(tagId)
            val allHashes = mutableSetOf<String>()

            for (tagIdToProcess in descendantIds) {
                val descendantTagData = tagsById[tagIdToProcess]
                if (descendantTagData != null) {
                    allHashes.addAll(descendantTagData.imageHashes)
                }
            }

            TagStatistics(
                tagId = tagId,
                directImageCount = directCount,
                totalImageCount = allHashes.size,
                referencedCount = referencedCount
            )
        } ?: TagStatistics(tagId = tagId, directImageCount = 0, totalImageCount = 0, referencedCount = 0)
    }
    
    // 更新标签图片计数
    override suspend fun updateTagImageCount(tagId: Long) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            val statistics = getTagStatistics(tagId)
            tagData.imageCount = statistics.totalImageCount
            tagData.directImageCount = statistics.directImageCount
            TagFileManager.writeTag(tagData)
        }
    }
    
    // 根据ID获取标签
    override suspend fun getTagById(tagId: Long): TagEntity? = withContext(Dispatchers.IO) {
        TagFileManager.readTag(tagId)?.toTagEntity()
    }
    
    // 根据父标签ID获取引用标签列表
    override suspend fun getTagsByParentId(parentId: Long): List<TagEntity> = withContext(Dispatchers.IO) {
        TagFileManager.getTagsByParentIndex()[parentId].orEmpty()
            .map { it.toTagEntity() }
    }
    
    override suspend fun updateTagReferenceSort(parentTagId: Long, childTagId: Long, sortOrder: Int) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(parentTagId)
        if (tagData != null) {
            val referencedTag = tagData.referencedTags.find { it.childTagId == childTagId }
            referencedTag?.sortOrder = sortOrder
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun checkAndFixSortOrderDuplicates(parentTagId: Long) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(parentTagId)
        if (tagData != null) {
            val referencedTags = tagData.referencedTags.sortedBy { it.sortOrder }
            
            // 检查是否有重复的排序?
            val sortOrders = referencedTags.map { it.sortOrder }
            val hasDuplicates = sortOrders.size != sortOrders.distinct().size
            
            if (hasDuplicates) {
                // 重新分配排序?
                referencedTags.forEachIndexed { index, refTag ->
                    refTag.sortOrder = (index + 1) * 1000
                }
                TagFileManager.writeTag(tagData)
            }
        }
    }
    
    override suspend fun moveChildTag(parentTagId: Long, fromIndex: Int, toIndex: Int) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(parentTagId)
        if (tagData != null) {
            val referencedTags = tagData.referencedTags.sortedBy { it.sortOrder }.toMutableList()
            if (fromIndex < 0 || fromIndex >= referencedTags.size || toIndex < 0 || toIndex >= referencedTags.size) {
                return@withContext
            }
            
            // 重新排列引用关系
            val movedRef = referencedTags.removeAt(fromIndex)
            referencedTags.add(toIndex, movedRef)
            
            // 更新排序?
            referencedTags.forEachIndexed { index, ref ->
                ref.sortOrder = (index + 1) * 1000
            }
            
            tagData.referencedTags = referencedTags
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun refreshTags() = withContext(Dispatchers.IO) {
        // 刷新标签数据，清理缓?
        TagFileManager.clearCache()
    }

    // —— 整对象读写：业务层的唯一入口（ADR 0039），内部仍由 TagFileManager 落盘 ——

    override suspend fun getAllTagData(): List<TagData> = withContext(Dispatchers.IO) {
        TagFileManager.getAllTags()
    }

    override fun allTagDataSnapshot(): List<TagData> = TagFileManager.getAllTags()

    override suspend fun getTagData(tagId: Long): TagData? = withContext(Dispatchers.IO) {
        TagFileManager.readTag(tagId)
    }

    override suspend fun writeTagData(tagData: TagData) {
        withContext(Dispatchers.IO) { TagFileManager.writeTag(tagData) }
    }

    override val tagChanges: kotlinx.coroutines.flow.SharedFlow<Unit>
        get() = TagFileManager.tagChanges
    
    // ==================== SHA-256 哈希匹配相关方法实现 ====================
    
    override suspend fun getImagePathsByHashes(tagIds: List<Long>): List<String> = withContext(Dispatchers.IO) {
        if (tagIds.isEmpty()) return@withContext emptyList()
        
        val allImagePaths = mutableSetOf<String>()
        val allTags = TagFileManager.getAllTags()
        val allHashes = mutableSetOf<String>()
        
        // 1. 收集所有标签的哈希值（包括子孙标签?
        for (tagId in tagIds) {
            val descendantIds = getDescendantTagIds(tagId)
            
            for (descendantId in descendantIds) {
                val tagData = allTags.find { it.id == descendantId }
                tagData?.imageHashes?.let { allHashes.addAll(it) }
            }
        }
        
        // 2. 如果没有哈希值，返回空列?
        if (allHashes.isEmpty()) {
            // 向后兼容：如果标签使用旧?mediaPaths，则使用旧方?
            return@withContext getMediaPathsByAnyTag(tagIds)
        }
        
        // 3. 注意：这里不直接遍历所有图片匹配哈希（性能考虑?
        // 而是返回标签中存储的身份卡里的地址
        // 真正的哈希匹配在图片加载时进?
        for (tagId in tagIds) {
            val tagData = allTags.find { it.id == tagId }
            tagData?.allAddresses()?.let { allImagePaths.addAll(it) }
        }
        
        allImagePaths.toList()
    }
    
    override suspend fun addHashToTag(imageHash: String, tagId: Long) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            tagData.addImageHash(imageHash)
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun removeHashFromTag(imageHash: String, tagId: Long) = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        if (tagData != null) {
            tagData.removeImageHash(imageHash)
            TagFileManager.writeTag(tagData)
        }
    }
    
    override suspend fun isImageTagged(imageHash: String, tagId: Long): Boolean = withContext(Dispatchers.IO) {
        val tagData = TagFileManager.readTag(tagId)
        return@withContext tagData?.imageHashes?.contains(imageHash) == true
    }
    
    /**
     * 将文件存储的 TagData 转换为数据库模型?TagEntity
     */
    private fun TagData.toTagEntity(): TagEntity {
        return TagEntity(
            id = this.id,
            parentId = this.parentId,
            name = this.name,
            sortOrder = this.sortOrder,
            referencedGroupSortOrder = this.referencedGroupSortOrder,
            normalGroupSortOrder = this.normalGroupSortOrder,
            isExpanded = this.isExpanded,
            imageCount = this.imageCount
        )
    }
}


