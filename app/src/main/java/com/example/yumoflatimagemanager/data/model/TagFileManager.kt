package com.example.yumoflatimagemanager.data.model

import android.os.Environment
import android.util.Log
import com.example.yumoflatimagemanager.data.DeleteJournal
import com.example.yumoflatimagemanager.utils.AtomicFile
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * 标签文件管理核心类，负责标签数据的文件读写
 * 使用Moshi进行JSON序列化和反序列化
 */
object TagFileManager {
    
    // 日志标签
    private const val TAG = "TagFileManager"
    
    // 目录名称
    private const val TAGS_DIR_NAME = "tags"
    
    // Moshi实例
    private val moshi: Moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

    // TagData 适配器（复用单例，避免每次解析都新建）
    private val tagDataAdapter: JsonAdapter<TagData> by lazy { moshi.adapter(TagData::class.java) }

    // 旧格式适配器：只在懒迁移时读取四个并列身份字段（见 docs/MIGRATIONS.md）
    private val legacyAdapter: JsonAdapter<LegacyTagIdentity> by lazy { moshi.adapter(LegacyTagIdentity::class.java) }

    // 旧格式标志键：命中任一即认为该文件仍是旧格式，需要合并
    private val LEGACY_MARKERS = listOf(
        "\"imageHashes\"", "\"hashToPathMap\"", "\"hashToFilePathMap\"", "\"hashToFileSizeMap\""
    )

    // 已在内存中合并、但尚未写回磁盘的标签 id（懒迁移的"待写回"集合）
    private val legacyPending: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    // 单标签升级写回的锁：避免并发读同一 tag 时重复截断写
    private val upgradeLocks: ConcurrentHashMap<Long, Any> = ConcurrentHashMap()

    /**
     * 统一的 TagData 解析入口：所有反序列化都必须走这里，不要再直接写 moshi.adapter(...).fromJson。
     * 解析后立即归一，把"JSON 中缺失字段在 release(R8) 下为 null"的情况就地吸收（见 ADR 0009）。
     *
     * 懒迁移：若文件仍是旧格式（含四个并列字段之一），就地合并进 images 并登记待写回。
     * 判旧用"任一旧键存在"而非"缺 images"，可兜住 `images:{}` 的半升级文件。
     */
    private fun parseTagData(jsonString: String): TagData? {
        val tagData = tagDataAdapter.fromJson(jsonString)?.normalizeAfterParse() ?: return null
        if (LEGACY_MARKERS.any { jsonString.contains(it) }) {
            val merged = tagData.mergeLegacy(legacyAdapter.fromJson(jsonString))
            if (merged) legacyPending.add(tagData.id)
        }
        return tagData
    }

    /**
     * 若该标签此前被懒迁移合并过且尚未写回，就把它升格到磁盘。
     * 只由单标签读路径调用；批量路径（getAllTagsPaged 等）只合并不写，
     * 避免启动期对全部标签文件做无谓改写。
     */
    private fun flushLegacyUpgrade(tagData: TagData) {
        if (!legacyPending.remove(tagData.id)) return
        val lock = upgradeLocks.getOrPut(tagData.id) { Any() }
        synchronized(lock) {
            if (writeTag(tagData, notifyChange = false)) {
                Log.i(TAG, "标签 ${tagData.id} 已从旧格式懒迁移到 images 结构")
            } else {
                // 写失败：重新登记，下次读到时再试
                legacyPending.add(tagData.id)
            }
        }
    }
    
    // 标签数据缓存
    private val tagCache: ConcurrentHashMap<Long, TagData> = ConcurrentHashMap()
    
    // 缓存更新时间记录
    private val cacheUpdateTimes: ConcurrentHashMap<Long, Long> = ConcurrentHashMap()
    
    // 缓存过期时间（毫秒）
    private const val CACHE_EXPIRY_TIME = 30000 // 30秒

    // ==================== 全量快照（ADR 0019） ====================
    // 以前每次 getAllTags() 都要「列举目录 + 按文件名排序 + 逐个查缓存」，
    // 而调用方经常一次操作里连扫好几遍（统计、引用、父子关系各一遍），
    // 子标签逐个取数时更是每个节点扫两遍。这里把「一次全量」的结果存成快照：
    // 目录没有变化时零成本复用；任何写入/删除都会 bump 内容版本让快照失效。
    private val contentVersion = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    private var tagsSnapshot: List<TagData> = emptyList()

    @Volatile
    private var tagsByIdSnapshot: Map<Long, TagData> = emptyMap()

    @Volatile
    private var tagsByParentSnapshot: Map<Long, List<TagData>> = emptyMap()

    @Volatile
    private var tagsSnapshotVersion: Long = -1L

    private val snapshotLock = Any()

    /** 标签内容发生变化：让全量快照作废（下一次读取时重建一次） */
    private fun invalidateSnapshot() {
        contentVersion.incrementAndGet()
    }

    /**
     * 测试专用：清空所有内存态（缓存、待写回集合、锁、全量快照）。
     * 磁盘文件不动，只让下一个测试从干净的内存状态开始，避免跨用例串味。
     * 生产代码永不调用。
     */
    @androidx.annotation.VisibleForTesting
    internal fun resetForTest() {
        tagCache.clear()
        cacheUpdateTimes.clear()
        legacyPending.clear()
        upgradeLocks.clear()
        synchronized(snapshotLock) {
            contentVersion.set(0L)
            tagsSnapshot = emptyList()
            tagsByIdSnapshot = emptyMap()
            tagsByParentSnapshot = emptyMap()
            tagsSnapshotVersion = -1L
        }
        readTagCount = 0
        writeTagCount = 0
        diskScanCount = 0
    }

    /**
     * 测试专用计数器：读盘/写盘次数（Item 356 验收探针）。生产代码不依赖它做逻辑。
     */
    @androidx.annotation.VisibleForTesting
    internal var readTagCount: Int = 0
        private set
    @androidx.annotation.VisibleForTesting
    internal var writeTagCount: Int = 0
        private set
    @androidx.annotation.VisibleForTesting
    internal var diskScanCount: Int = 0
        private set

    @androidx.annotation.VisibleForTesting
    internal fun recordRead() {
        readTagCount++
    }

    @androidx.annotation.VisibleForTesting
    internal fun recordWrite() {
        writeTagCount++
    }

    @androidx.annotation.VisibleForTesting
    internal fun recordDiskScan() {
        diskScanCount++
    }

    // 标签变化通知流，用于通知标签数据变化
    private val _tagChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val tagChanges: SharedFlow<Unit> = _tagChanges
    
    /**
     * 获取标签存储根目录
     * @return 标签存储根目录
     */
    fun getTagsRootDirectory(): File {
        return File(com.example.yumoflatimagemanager.utils.StoragePathCompat.getYuMoBoxDirectory(
            com.example.yumoflatimagemanager.AppApplication.appContext
        ), TAGS_DIR_NAME)
    }
    
    /**
     * 创建标签目录
     * @return 是否创建成功
     */
    fun createTagsDirectory(): Boolean {
        val tagsDir = getTagsRootDirectory()
        if (!tagsDir.exists()) {
            return tagsDir.mkdirs()
        }
        return true
    }
    
    /**
     * 获取标签数据文件
     * @param tagId 标签ID
     * @return 标签数据文件对象
     */
    fun getTagFile(tagId: Long): File {
        return File(getTagsRootDirectory(), "tag_$tagId.json")
    }
    
    /**
     * 读取标签数据
     * @param tagId 标签ID
     * @param forceRefresh 是否强制刷新缓存
     * @return 标签数据，如果文件不存在或读取失败则返回null
     */
    fun readTag(tagId: Long, forceRefresh: Boolean = false): TagData? {
        recordRead()
        // 检查缓存是否存在且未过期
        val cachedData = tagCache[tagId]
        val lastUpdateTime = cacheUpdateTimes[tagId]
        val currentTime = System.currentTimeMillis()
        
        if (cachedData != null && !forceRefresh && lastUpdateTime != null &&
            (currentTime - lastUpdateTime) < CACHE_EXPIRY_TIME) {
            // 批量路径（getAllTags 等）可能已就地合并旧格式但未写盘：单标签读到这里时补写回
            flushLegacyUpgrade(cachedData)
            return cachedData
        }
        
        val tagFile = getTagFile(tagId)
        if (!tagFile.exists()) {
            // 如果文件不存在，清除缓存
            tagCache.remove(tagId)
            cacheUpdateTimes.remove(tagId)
            return null
        }
        
        return try {
            val jsonString = FileInputStream(tagFile).bufferedReader().use { it.readText() }
            val tagData = parseTagData(jsonString)
            tagData?.let {
                tagCache[tagId] = it
                cacheUpdateTimes[tagId] = currentTime
                // 单标签读路径：命中懒迁移的标签在此写回磁盘
                flushLegacyUpgrade(it)
            }
            tagData
        } catch (e: IOException) {
            Log.e(TAG, "IO error reading tag file for id $tagId: ${e.message}")
            null
        } catch (e: JsonDataException) {
            Log.e(TAG, "Malformed JSON in tag file for id $tagId: ${e.message}")
            null
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error reading tag file for id $tagId: ${e.message}")
            null
        }
    }
    
    /**
     * 写盘用的深拷贝：批量写（[TagRepository.addTagToMediaBatch]）在副本上改，
     * 只有 `writeTag` 成功才让副本进缓存。写失败时磁盘与内存都还是旧数据，
     * 不会出现「内存已加、磁盘没加」的半截状态（Item 356-B 的原子性要求）。
     *
     * 注意 `TagData.copy()` 是浅拷贝，images / mediaPaths / 引用列表必须逐个重建。
     */
    fun copyForWrite(tagData: TagData): TagData = tagData.copy(
        images = tagData.images.mapValuesTo(mutableMapOf()) { (_, identity) -> identity.copy() },
        @Suppress("DEPRECATION")
        mediaPaths = tagData.mediaPaths.toMutableList(),
        referencedTags = tagData.referencedTags.mapTo(mutableListOf()) { it.copy() },
        parentReferences = tagData.parentReferences.mapTo(mutableListOf()) { it.copy() }
    )

    /**
     * 写入标签数据
     * @param tagData 标签数据
     * @param notifyChange 是否作废快照并广播标签变化。懒迁移的格式升级传 false——
     *   格式变化不是内容变化，若广播会让 174 次升级反复击穿筛选/统计缓存。
     * @return 是否写入成功
     */
    fun writeTag(tagData: TagData, notifyChange: Boolean = true): Boolean {
        recordWrite()
        val tagFile = getTagFile(tagData.id)
        return try {
            val adapter: JsonAdapter<TagData> = tagDataAdapter
            val jsonString = adapter.toJson(tagData)
            
            // 调试日志：输出 JSON 内容的前 200 个字符
            Log.d(TAG, "写入标签数据：id=${tagData.id}, JSON 长度=${jsonString.length}, images 大小=${tagData.images.size}")
            if (jsonString.length < 500) {
                Log.d(TAG, "完整 JSON: $jsonString")
            } else {
                Log.d(TAG, "JSON 前 500 字符：${jsonString.take(500)}")
            }
            
            // 原子写（.tmp → rename）：直接覆盖写会在进程被杀时留下半截 JSON，
            // 读取方parse 失败当作"标签不存在"，云同步还会把半截文件传上去。
            if (!AtomicFile.writeText(tagFile, jsonString)) {
                // 写盘失败：绝不能更新缓存，否则内存认为写成功、磁盘上没有 → 下次重启标签消失
                Log.e(TAG, "标签写盘失败，缓存保持不变：id=${tagData.id}")
                return false
            }
            // 更新缓存和缓存时间
            tagCache[tagData.id] = tagData
            cacheUpdateTimes[tagData.id] = System.currentTimeMillis()
            if (notifyChange) {
                // 内容变了：快照作废，并发送标签变化通知
                invalidateSnapshot()
                _tagChanges.tryEmit(Unit)
            }
            // 任何成功写入后磁盘上都是新格式，懒迁移标记随之作废
            legacyPending.remove(tagData.id)

            Log.d(TAG, "写入标签文件成功：${tagFile.absolutePath}, 文件大小=${tagFile.length()}")
            true
        } catch (e: IOException) {
            Log.e(TAG, "IO error writing tag file for id ${tagData.id}: ${e.message}", e)
            false
        } catch (e: JsonDataException) {
            Log.e(TAG, "JSON serialization error writing tag file for id ${tagData.id}: ${e.message}", e)
            false
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error writing tag file for id ${tagData.id}: ${e.message}", e)
            false
        }
    }
    
    /**
     * 删除标签数据
     * @param tagId 标签ID
     * @return 是否删除成功
     */
    fun deleteTag(tagId: Long): Boolean {
        val tagFile = getTagFile(tagId)
        return try {
            val deleted = tagFile.delete()
            if (deleted) {
                // 删除证据（ADR 0044）：同步只凭这条证据才敢删云端。
                // 写在本地删除**成功之后**；记录失败不阻塞删除（宁可云端残留，不可误删）。
                DeleteJournal.record(
                    "tags/${tagFile.name}",
                    origin = com.example.yumoflatimagemanager.data.Tomb.ORIGIN_LOCAL
                )
                // 从缓存中移除
                tagCache.remove(tagId)
                cacheUpdateTimes.remove(tagId)
                // 内容变了：快照作废，并发送标签变化通知
                invalidateSnapshot()
                _tagChanges.tryEmit(Unit)
            }
            deleted
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete tag file for id $tagId: ${e.message}")
            false
        }
    }
    
    /**
     * 刷新特定标签的缓存
     * @param tagId 标签ID
     * @return 刷新后的标签数据，如果刷新失败则返回null
     */
    fun refreshTagCache(tagId: Long): TagData? {
        return readTag(tagId, forceRefresh = true)
    }
    
    /**
     * 清除特定标签的缓存
     * @param tagId 标签ID
     */
    fun clearTagCache(tagId: Long) {
        tagCache.remove(tagId)
        cacheUpdateTimes.remove(tagId)
    }
    
    /**
     * 获取所有标签数据
     * @return 所有标签数据列表
     */
    fun getAllTags(): List<TagData> {
        val version = contentVersion.get()
        if (tagsSnapshotVersion == version) return tagsSnapshot

        synchronized(snapshotLock) {
            val current = contentVersion.get()
            if (tagsSnapshotVersion == current) return tagsSnapshot

            recordDiskScan()
            val loaded = getAllTagsPaged(0, Int.MAX_VALUE)
            tagsByIdSnapshot = loaded.associateBy { it.id }
            tagsByParentSnapshot = loaded
                .filter { it.parentId != null }
                .groupBy { it.parentId!! }
            tagsSnapshot = loaded
            tagsSnapshotVersion = current
            return loaded
        }
    }

    /**
     * 全量标签的 id → TagData 索引（与 getAllTags 同一份快照）。
     * 供需要反复按 id 查找的调用方使用，避免在每个循环里 allTags.find { } 的 O(n) 扫描。
     */
    fun getAllTagsById(): Map<Long, TagData> {
        getAllTags()
        return tagsByIdSnapshot
    }

    /**
     * 父标签 id → 直接子标签列表（与 getAllTags 同一份快照）。
     * 递归遍历子孙时用它，避免每层都 filter 一遍全量列表。
     */
    fun getTagsByParentIndex(): Map<Long, List<TagData>> {
        getAllTags()
        return tagsByParentSnapshot
    }
    
    /**
     * 分页获取标签数据
     * @param offset 起始位置
     * @param limit 每页数量
     * @return 分页标签数据列表
     */
    fun getAllTagsPaged(offset: Int = 0, limit: Int = 100): List<TagData> {
        val tagsDir = getTagsRootDirectory()
        if (!tagsDir.exists()) {
            return emptyList()
        }
        
        val tagFiles = tagsDir.listFiles { file -> file.name.startsWith("tag_") && file.name.endsWith(".json") }
        if (tagFiles.isNullOrEmpty()) {
            return emptyList()
        }
        
        // 对文件按名称排序，确保结果稳定
        val sortedTagFiles = tagFiles.sortedBy { it.name }
        
        val allTags = mutableListOf<TagData>()
        val endIndex = minOf(offset + limit, sortedTagFiles.size)
        
        for (i in offset until endIndex) {
            val tagFile = sortedTagFiles[i]
            // 从文件名中提取tagId
            val tagId = try {
                tagFile.name.substringAfter("tag_").substringBefore(".json").toLong()
            } catch (e: NumberFormatException) {
                Log.e(TAG, "Invalid tag file name: ${tagFile.name}")
                continue
            }
            
            // 先从缓存中查找，缓存中没有则读取文件
            var tagData = tagCache[tagId]
            if (tagData == null) {
                // 竞态：上面 listFiles 拿到的是文件名快照，此处 open 之间文件可能已被删除
                // （删标签协程与 _tagChanges 触发的重列在同一时刻发生）。文件没了就当该标签
                // 不存在，跳过继续读下一个——否则 FileNotFoundException 会冒泡击穿协程导致闪退。
                val jsonString = try {
                    FileInputStream(tagFile).bufferedReader().use { it.readText() }
                } catch (e: Exception) {
                    Log.w(TAG, "Tag file vanished before read (concurrent delete?): ${tagFile.name}")
                    continue
                }
                tagData = parseTagData(jsonString)
                tagData?.let {
                    tagCache[tagId] = it
                    // 批量加载同样要登记时间戳：否则 readTag() 会认为「缓存无时间戳 = 不可信」，
                    // 导致刚批量解析过的标签又被逐个重读重解析（子标签取名慢的一环）
                    cacheUpdateTimes[tagId] = System.currentTimeMillis()
                }
            }

            tagData?.let { allTags.add(it) }
        }

        return allTags
    }

    /**
     * 只获取根标签数据（不包含子标签和引用标签）
     * @return 根标签数据列表
     */
    fun getRootTagsOnly(): List<TagData> {
        val tagsDir = getTagsRootDirectory()
        if (!tagsDir.exists()) {
            return emptyList()
        }
        
        val tagFiles = tagsDir.listFiles { file -> file.name.startsWith("tag_") && file.name.endsWith(".json") }
        if (tagFiles.isNullOrEmpty()) {
            return emptyList()
        }
        
        val rootTags = mutableListOf<TagData>()
        
        for (tagFile in tagFiles) {
            // 从文件名中提取tagId
            val tagId = try {
                tagFile.name.substringAfter("tag_").substringBefore(".json").toLong()
            } catch (e: NumberFormatException) {
                Log.e(TAG, "Invalid tag file name: ${tagFile.name}")
                continue
            }
            
            // 先从缓存中查找，缓存中没有则读取文件
            var tagData = tagCache[tagId]
            if (tagData == null) {
                // 同 getAllTagsPaged：listFiles 快照与 open 之间有 TOCTOU 窗口，
                // 并发删除时文件可能已不在，跳过即可，不可让异常冒泡闪退。
                val jsonString = try {
                    FileInputStream(tagFile).bufferedReader().use { it.readText() }
                } catch (e: Exception) {
                    Log.w(TAG, "Tag file vanished before read (concurrent delete?): ${tagFile.name}")
                    continue
                }
                tagData = parseTagData(jsonString)
                tagData?.let { tagCache[tagId] = it }
            }

            // 只添加根标签（parentId为null）
            tagData?.let { if (it.parentId == null) rootTags.add(it) }
        }
        
        return rootTags
    }
    
    /**
     * 查找标签数据
     * @param name 标签名称
     * @return 标签数据，如果不存在则返回null
     */
    fun findTagByName(name: String): TagData? {
        // 先在缓存中查找
        tagCache.values.find { it.name == name }?.let { return it }
        
        // 缓存中没有则遍历所有标签文件
        val tagsDir = getTagsRootDirectory()
        if (!tagsDir.exists()) {
            return null
        }
        
        val tagFiles = tagsDir.listFiles { file -> file.name.startsWith("tag_") && file.name.endsWith(".json") }
        if (tagFiles.isNullOrEmpty()) {
            return null
        }
        
        for (tagFile in tagFiles) {
            try {
                val jsonString = FileInputStream(tagFile).bufferedReader().use { it.readText() }
                val tagData = parseTagData(jsonString)
                if (tagData?.name == name) {
                    // 更新缓存
                    tagCache[tagData.id] = tagData
                    return tagData
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to read tag file ${tagFile.name}: ${e.message}")
                continue
            }
        }
        
        return null
    }
    
    /**
     * 清除标签缓存
     */
    fun clearCache() {
        tagCache.clear()
        cacheUpdateTimes.clear()
        invalidateSnapshot()
        // 发送标签变化通知
        _tagChanges.tryEmit(Unit)
    }
    
    /**
     * 删除所有标签文件
     * @return 是否删除成功
     */
    fun deleteAllTags(): Boolean {
        val tagsDir = getTagsRootDirectory()
        if (!tagsDir.exists()) {
            return true
        }
        
        val tagFiles = tagsDir.listFiles { file -> file.name.startsWith("tag_") && file.name.endsWith(".json") }
        if (tagFiles.isNullOrEmpty()) {
            return true
        }
        
        var allDeleted = true
        for (tagFile in tagFiles) {
            if (!tagFile.delete()) {
                allDeleted = false
            }
        }
        
        if (allDeleted) {
            clearCache()
            // 发送标签变化通知
            _tagChanges.tryEmit(Unit)
        }
        
        return allDeleted
    }
}
