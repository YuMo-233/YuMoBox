package com.example.yumoflatimagemanager.data.model

import android.util.Log
import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * 标签回收站（tags_recycle）文件管理核心类
 *
 * 存放"删除图片 → 标签解绑"时间窗口方案的后台档案：
 * - 目录：YuMoBox/tags_recycle/（公开目录，随用户配置走）
 * - 每标签一份档案文件：tag_{tagId}_recycle.json，删除标签时整份删除，随标签撤回一并恢复
 *
 * 为什么按标签分文件而不是一个大 JSON：删除标签的联动（连带删档案）天然对齐——
 * 删一个标签只动一个文件，无需在大 JSON 里挑拣条目。
 */
object TagRecycleManager {

    private const val TAG = "TagRecycleManager"
    private const val TAGS_RECYCLE_DIR_NAME = "tags_recycle"
    private const val FILE_PREFIX = "tag_"
    private const val FILE_SUFFIX = "_recycle.json"

    private val moshi: Moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

    /**
     * 标签回收站根目录（公开存储）
     */
    fun getTagsRecycleDirectory(): File {
        return File(
            StoragePathCompat.getYuMoBoxDirectory(AppApplication.appContext),
            TAGS_RECYCLE_DIR_NAME
        )
    }

    /**
     * 某标签的回收站档案文件
     */
    fun getRecycleFile(tagId: Long): File {
        return File(getTagsRecycleDirectory(), "$FILE_PREFIX${tagId}$FILE_SUFFIX")
    }

    /**
     * 读取某标签的删除档案；文件不存在或损坏时返回空列表
     */
    fun readEntries(tagId: Long): List<RecycleEntry> {
        val file = getRecycleFile(tagId)
        if (!file.exists()) return emptyList()
        return try {
            val jsonString = FileInputStream(file).bufferedReader().use { it.readText() }
            val adapter: JsonAdapter<TagRecycleData> = moshi.adapter(TagRecycleData::class.java)
            adapter.fromJson(jsonString)?.entries ?: emptyList()
        } catch (e: IOException) {
            Log.e(TAG, "IO error reading recycle file for tag $tagId: ${e.message}")
            emptyList()
        } catch (e: JsonDataException) {
            Log.e(TAG, "Malformed JSON in recycle file for tag $tagId: ${e.message}")
            emptyList()
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error reading recycle file for tag $tagId: ${e.message}")
            emptyList()
        }
    }

    /**
     * 写入某标签的删除档案（覆盖整份）
     */
    private fun writeEntries(tagId: Long, entries: List<RecycleEntry>): Boolean {
        val dir = getTagsRecycleDirectory()
        if (!dir.exists() && !dir.mkdirs()) {
            Log.e(TAG, "创建标签回收站目录失败：${dir.absolutePath}")
            return false
        }
        val file = getRecycleFile(tagId)
        return try {
            val adapter: JsonAdapter<TagRecycleData> = moshi.adapter(TagRecycleData::class.java)
            val jsonString = adapter.toJson(TagRecycleData(tagId = tagId, entries = entries.toMutableList()))
            FileOutputStream(file).bufferedWriter().use { it.write(jsonString) }
            true
        } catch (e: IOException) {
            Log.e(TAG, "IO error writing recycle file for tag $tagId: ${e.message}")
            false
        } catch (e: JsonDataException) {
            Log.e(TAG, "JSON serialization error writing recycle file for tag $tagId: ${e.message}")
            false
        }
    }

    /**
     * 归档一条删除档案。
     * 同哈希重复归档时更新时间戳（图片再次被删除时复活窗口重新起算）。
     *
     * @param tagId 所属标签
     * @param hash 图片 SHA-256 内容哈希
     * @param mediaPath 归档时该图片的 URI/路径
     * @param deletedAtMillis 归档时间戳
     */
    fun addEntry(tagId: Long, hash: String, mediaPath: String, deletedAtMillis: Long = System.currentTimeMillis()) {
        val entries = readEntries(tagId).toMutableList()
        val existing = entries.find { it.hash == hash }
        if (existing != null) {
            existing.mediaPath = mediaPath
            existing.deletedAtMillis = deletedAtMillis
        } else {
            entries.add(RecycleEntry(hash = hash, mediaPath = mediaPath, deletedAtMillis = deletedAtMillis))
        }
        writeEntries(tagId, entries)
    }

    /**
     * 移除某标签下的一条档案（存活判定完成或解绑后调用）
     */
    fun removeEntry(tagId: Long, hash: String) {
        val entries = readEntries(tagId).filter { it.hash != hash }
        writeEntries(tagId, entries)
    }

    /**
     * 删除某标签的整份档案（删除标签时调用；撤回标签时需一并恢复）
     */
    fun deleteTagRecycle(tagId: Long) {
        try {
            getRecycleFile(tagId).delete()
        } catch (e: Exception) {
            Log.e(TAG, "删除标签回收站档案失败：tagId=$tagId, ${e.message}")
        }
    }

    /**
     * 列出所有存在档案的标签 ID
     */
    fun getAllTagIdsWithEntries(): List<Long> {
        val dir = getTagsRecycleDirectory()
        if (!dir.exists()) return emptyList()
        return dir.listFiles { f ->
            f.isFile && f.name.startsWith(FILE_PREFIX) && f.name.endsWith(FILE_SUFFIX)
        }?.mapNotNull { f ->
            f.name.removePrefix(FILE_PREFIX).removeSuffix(FILE_SUFFIX).toLongOrNull()
        } ?: emptyList()
    }

    /**
     * 读取全部标签的删除档案
     * @return tagId → 该标签的删除档案列表
     */
    fun getAllEntries(): Map<Long, List<RecycleEntry>> {
        return getAllTagIdsWithEntries().associateWith { readEntries(it) }
    }

    /**
     * 当前生效的失效时间（毫秒）
     *
     * debug 分钟档（deletionRecordTtlDebugMinutes > 0）优先于天档，用于调试时快速验证
     * "复活恢复/超时解绑"时间窗口逻辑，不必真等 1 天。
     */
    fun currentTtlMillis(): Long {
        val config = com.example.yumoflatimagemanager.data.ConfigManager.readTagConfig()
        return if (config.deletionRecordTtlDebugMinutes > 0) {
            config.deletionRecordTtlDebugMinutes * 60_000L
        } else {
            config.deletionRecordTtlDays * 24 * 60 * 60 * 1000L
        }
    }

    /**
     * 惰性回收检查：访问标签/刷新标签统计时顺带执行，不做定时后台任务
     *
     * 对超过失效时间（TTL）的删除档案判定图片是否仍存活：
     * - 存活（重新导入/复制品存活/云同步恢复）→ 删除档案，标签关联保持（复活自动恢复）
     * - 不存在 → 从对应标签解绑（移除哈希），并删除档案
     *
     * 存活判定只比对 ImageHashCache 缓存中的哈希（peek 不计算），未缓存图片保守跳过
     * 不做"判死"，避免惰性检查触发全量哈希计算。
     *
     * @param tagRepo 标签仓库（按哈希解绑）
     * @param liveMediaUris 当前存活的媒体 URI 列表（MediaContentManager.allImages + allVideos）
     * @return 本次处理的档案条数
     */
    suspend fun performLazyRecycleCheck(
        tagRepo: com.example.yumoflatimagemanager.data.repo.TagRepository,
        liveMediaUris: List<String>
    ): Int {
        val ttlMillis = currentTtlMillis()

        // 收集所有超过失效时间的档案（tagId to entry）
        val expiredPairs = getAllEntries().flatMap { (tagId, entries) ->
            entries.filter { entry ->
                System.currentTimeMillis() - entry.deletedAtMillis >= ttlMillis
            }.map { tagId to it }
        }
        if (expiredPairs.isEmpty()) return 0

        var processed = 0
        for ((tagId, entry) in expiredPairs) {
            try {
                val alive = liveMediaUris.any { uri ->
                    com.example.yumoflatimagemanager.data.cache.ImageHashCache.peekHash(uri) == entry.hash
                }
                if (alive) {
                    // 复活：图片回来了（或同内容复制品存活），标签关联保留，清掉档案
                    removeEntry(tagId, entry.hash)
                } else {
                    // 确认不存在：从所有标签解绑该哈希
                    tagRepo.removeHashFromAllTags(entry.hash)
                    removeEntry(tagId, entry.hash)
                }
                processed++
            } catch (e: Exception) {
                Log.e(TAG, "惰性回收检查处理失败：tagId=$tagId, hash=${entry.hash}", e)
            }
        }
        return processed
    }
}
