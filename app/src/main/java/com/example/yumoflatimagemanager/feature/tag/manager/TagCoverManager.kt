package com.example.yumoflatimagemanager.feature.tag.manager

import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.repo.TagRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 标签封面管理：缺省封面回写去抖、残留 key 清理、封面取址与有效性校验。
 *
 * 封面 URI 的响应式薄记（`tagCoverUris`）由调用方（MainViewModel）持有并暴露给 UI，
 * 本管理器通过 [tagCoverUrisProvider] / [onTagCoverUrisChanged] 读写，不自己持有 Compose 状态。
 */
class TagCoverManager(
    private val tagRepo: TagRepository,
    private val scope: CoroutineScope,
    private val tagCoverUrisProvider: () -> Map<Long, Uri?>,
    private val onTagCoverUrisChanged: (Map<Long, Uri?>) -> Unit,
    private val mediaPoolProvider: () -> List<ImageItem>,
    private val mediaUriSetProvider: () -> Set<String>
) {
    // 封面回写去抖：网格首开批量算出缺省封面后统一落盘，避免逐卡片整份写 album.json
    private val pendingTagCovers = mutableMapOf<Long, Uri?>()
    private var tagCoverFlushJob: Job? = null

    /** 封面回写入队：卡片算出缺省封面后调用，去抖合并为一次 album.json 全量写 */
    fun queueTagCoverPersist(tagId: Long, uri: Uri?) {
        if (uri == null) return
        pendingTagCovers[tagId] = uri
        tagCoverFlushJob?.cancel()
        tagCoverFlushJob = scope.launch {
            delay(400) // 去抖窗口：合并首开的多张缺省封面为单次落盘
            flushPendingTagCovers()
        }
    }

    /** 一次性把待持久化封面写入 tagCoverUris（内存态 + album.json） */
    fun flushPendingTagCovers() {
        if (pendingTagCovers.isEmpty()) return
        val cfg = ConfigManager.readAlbumConfig()
        var dirty = false
        pendingTagCovers.forEach { (tagId, uri) ->
            val key = "tag_$tagId"
            val value = uri.toString()
            if (cfg.tagCoverUris[key] != value) {
                cfg.tagCoverUris[key] = value
                dirty = true
            }
            // 同步内存响应式封面，驱动 UI 立即更新
            onTagCoverUrisChanged(tagCoverUrisProvider() + (tagId to uri))
        }
        pendingTagCovers.clear()
        if (dirty) ConfigManager.writeAlbumConfig(cfg)
    }

    /** 清理残留封面 key：删除/合并标签时联动移除，启动时扫一次兜底，防止 tagCoverUris 无界堆积 */
    fun removeTagCoverPersistence(tagId: Long) {
        val cfg = ConfigManager.readAlbumConfig()
        val key = "tag_$tagId"
        if (cfg.tagCoverUris.remove(key) != null) {
            ConfigManager.writeAlbumConfig(cfg)
        }
    }

    /** 启动时扫描一次：清掉已不存在标签的封面 key */
    suspend fun pruneStaleTagCovers() {
        try {
            val cfg = ConfigManager.readAlbumConfig()
            if (cfg.tagCoverUris.isEmpty()) return
            // 标签表可能尚未迁移完成，为空时跳过清理，避免误删
            val tags = tagRepo.getAllTagsList().map { it.id }.toSet()
            if (tags.isEmpty()) return
            val toRemove = cfg.tagCoverUris.keys.filter { key ->
                key.removePrefix("tag_").toLongOrNull()?.let { it !in tags } ?: true
            }
            if (toRemove.isNotEmpty()) {
                toRemove.forEach { cfg.tagCoverUris.remove(it) }
                ConfigManager.writeAlbumConfig(cfg)
            }
        } catch (e: Exception) {
            Log.e("MainViewModel", "清理过期标签封面失败: ${e.message}")
        }
    }

    /** 获取标签的第一张图片路径（用于标签相册封面） */
    suspend fun getFirstMediaPathForTag(tagId: Long): String? {
        // 1. 先查 media_tag_cross_ref（最快）
        val paths = tagRepo.getMediaPathsByAnyTag(listOf(tagId))
        if (paths.isNotEmpty()) return paths.first()
        // 2. 查 TagEntity.hashToPathMap
        try {
            val tag = tagRepo.getTagById(tagId) ?: return null
            if (tag.hashToPathMap.isNotBlank() && tag.hashToPathMap != "{}") {
                val map = com.google.gson.Gson().fromJson(tag.hashToPathMap, Map::class.java)
                if (map is Map<*, *> && map.isNotEmpty()) {
                    val first = map.values.firstOrNull()?.toString()
                    if (first != null) return first
                }
            }
        } catch (e: Exception) { Log.e("MainViewModel", "获取标签封面路径(JSON解析)失败", e) }
        // 3. 查文件存储的 TagData
        try {
            val tagData = com.example.yumoflatimagemanager.data.model.TagFileManager.readTag(tagId)
            if (tagData != null) {
                if (tagData.hashToPathMap.isNotEmpty()) {
                    return tagData.hashToPathMap.values.first()
                }
                if (tagData.hashToFilePathMap.isNotEmpty()) {
                    return tagData.hashToFilePathMap.values.first()
                }
                if (tagData.mediaPaths.isNotEmpty()) {
                    return tagData.mediaPaths.first()
                }
            }
        } catch (e: Exception) { Log.e("MainViewModel", "获取标签封面路径(TagFile)失败", e) }
        // 4. 回退：查后代标签（子标签有图片则用子标签的图片做封面）
        try {
            val descendantIds = tagRepo.getDescendantTagIds(tagId).filter { it != tagId }
            if (descendantIds.isNotEmpty()) {
                val descendantPaths = tagRepo.getMediaPathsByAnyTag(descendantIds)
                if (descendantPaths.isNotEmpty()) return descendantPaths.first()
            }
        } catch (e: Exception) { Log.e("MainViewModel", "获取标签封面路径(后代标签)失败", e) }
        return null
    }

    /**
     * 获取标签相册排序后的第一张图片URI（用于封面）
     * 根据标签的sortConfig排序后取第一张
     */
    suspend fun getFirstMediaUriForTag(tagId: Long, sortConfig: SortConfig): Uri? {
        return withContext(Dispatchers.IO) {
            val descendantIds = tagRepo.getDescendantTagIds(tagId)
            val allIds = listOf(tagId) + descendantIds
            val mediaPaths = tagRepo.getMediaPathsByAnyTag(allIds)
            val pathSet = mediaPaths.toHashSet()

            // 封面池并入私密图：安全模式下纯私密标签的封面不再必然空白
            // （保持纯地址匹配——封面是逐标签调用的高频轻量操作，不走身份计算）
            val allMedia = mediaPoolProvider()
            val filtered = allMedia.filter { it.uri.toString() in pathSet }
            val sorted = com.example.yumoflatimagemanager.media.MediaManager.sortImages(filtered, sortConfig)

            // 取第一张非视频图片作为封面
            for (item in sorted) {
                if (!item.isVideo) return@withContext item.uri
            }
            sorted.firstOrNull()?.uri
        }
    }

    /**
     * 校验持久化封面 URI 是否仍指向当前媒体池中的有效条目。
     * 安全模式改名目录（如 Twitter → .Twitter）+ .nomedia 后，旧的 content:// URI 会被
     * MediaStore 逐出、旧 file:// 路径失效，若继续信任持久化封面就会出现纯白封面；
     * 因此封面卡片在使用持久化值前先对媒体池做一次成员校验，失效则重算。
     */
    fun isTagCoverUriValid(uri: Uri): Boolean {
        // 媒体池 URI 集合是 O(1) 查询（见 MediaContentManager.mediaUriSet），
        // 不再为每张卡片遍历全部媒体做强转字符串比较
        return uri.toString() in mediaUriSetProvider()
    }
}
