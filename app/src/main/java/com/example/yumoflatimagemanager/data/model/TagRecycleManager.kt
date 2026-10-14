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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

    // 人类可读时间格式：精确到小时，无分秒（方便人工直接读/改 JSON）
    private const val HUMAN_DATETIME_PATTERN = "yyyy年M月d日H时"

    private val moshi: Moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

    /** 旧数据模型：v1 档案用毫秒时间戳 deletedAtMillis，现仅用于读取迁移 */
    private data class LegacyRecycleEntry(
        val hash: String? = null,
        val mediaPath: String? = null,
        val deletedAtMillis: Long? = null
    )

    private data class LegacyTagRecycleData(
        val tagId: Long = 0,
        val entries: List<LegacyRecycleEntry> = emptyList()
    )

    /**
     * 毫秒时间戳 → 人类可读字符串 ""2026年9月15日8时""
     */
    fun formatMillisToHuman(millis: Long): String {
        return SimpleDateFormat(HUMAN_DATETIME_PATTERN, Locale.getDefault()).format(Date(millis))
    }

    /**
     * 人类可读字符串 → 毫秒时间戳。
     * 返回 null 表示格式损坏（人工误改/旧数据缺时间），调用方应保守跳过、不判活不判死。
     */
    fun parseHumanToMillis(deletedAt: String?): Long? {
        if (deletedAt.isNullOrBlank()) return null
        return try {
            SimpleDateFormat(HUMAN_DATETIME_PATTERN, Locale.getDefault()).parse(deletedAt)?.time
        } catch (e: Exception) {
            Log.w(TAG, "解析删除档案时间失败（保留原样，保守跳过）：deletedAt=$deletedAt")
            null
        }
    }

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
     * 读取某标签的删除档案；文件不存在或损坏时返回空列表。
     *
     * 惰性迁移：读到存在 deletedAt 为空的条目（旧数据、毫秒时间戳）时，
     * 用旧模型取出毫秒并转为人类可读字符串，随后按新格式写回磁盘——首次访问即完成迁移，
     * 幂等且覆盖所有目录内文件；写回时若条目已清空则直接删除空文件。
     */
    fun readEntries(tagId: Long): List<RecycleEntry> {
        val file = getRecycleFile(tagId)
        if (!file.exists()) return emptyList()
        return try {
            val jsonString = FileInputStream(file).bufferedReader().use { it.readText() }

            // 1. 先按新模型读；全部条目都有可读时间则直接返回
            val newData = moshi.adapter(TagRecycleData::class.java).fromJson(jsonString)
            if (newData != null && newData.entries.all { it.deletedAt != null }) {
                return newData.entries
            }

            // 2. 存在旧条目（deletedAt 缺失）→ 按旧模型解析毫秒并迁移
            val legacy = moshi.adapter(LegacyTagRecycleData::class.java).fromJson(jsonString)
            val migrated = legacy?.entries?.mapNotNull { old ->
                val millis = old.deletedAtMillis
                if (old.hash == null || millis == null) {
                    // 迁移源不完整：无哈希或无时间，无法再造有效条目，丢弃
                    Log.w(TAG, "旧删除档案条目不完整，丢弃：hash=${old.hash}, millis=$millis")
                    null
                } else {
                    RecycleEntry(hash = old.hash, mediaPath = old.mediaPath ?: "", deletedAt = formatMillisToHuman(millis))
                }
            } ?: emptyList()

            // 写回新格式（迁移落盘）；无有效条目时不留空文件
            writeEntries(tagId, migrated)
            migrated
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
        // 空档案不留文件：目录保持干净，也避免 getAllTagIdsWithEntries 读到空档案
        if (entries.isEmpty()) {
            deleteTagRecycle(tagId)
            return true
        }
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
     * 同哈希重复归档时更新归档时间（图片再次被删除时复活窗口重新起算）。
     *
     * @param tagId 所属标签
     * @param hash 图片 SHA-256 内容哈希
     * @param mediaPath 归档时该图片的 URI/路径
     * @param deletedAt 人类可读归档时间（默认当前时刻转换），见 [formatMillisToHuman]
     */
    fun addEntry(tagId: Long, hash: String, mediaPath: String, deletedAt: String = formatMillisToHuman(System.currentTimeMillis())) {
        val entries = readEntries(tagId).toMutableList()
        val existing = entries.find { it.hash == hash }
        if (existing != null) {
            existing.mediaPath = mediaPath
            existing.deletedAt = deletedAt
        } else {
            entries.add(RecycleEntry(hash = hash, mediaPath = mediaPath, deletedAt = deletedAt))
        }
        writeEntries(tagId, entries)
    }

    /**
     * 移除某标签下的一条档案（存活判定完成或解绑后调用）。
     * 移除后若无剩余条目则顺手删除该档案文件，保持目录干净。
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
     * - 无法确认存活 → 保留档案与标签关联，等下次检查（不判死，见 ADR 0005）
     *
     * 判定只使用 ImageHashCache 中的缓存哈希（peek 不计算）：未命中仅代表"无法确认存活"
     * （缓存过期、换机后地址全新、图片被移入私密目录都会未命中），并不构成"已消失"的证据；
     * 因此未命中时既不解绑也不删档案，避免误删标签关联。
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
        // 时间解析失败的条目（人工误改/旧数据缺时间）保守跳过：不判活、不判死，避免误清标签关联
        val expiredPairs = getAllEntries().flatMap { (tagId, entries) ->
            entries.mapNotNull { entry ->
                val millis = parseHumanToMillis(entry.deletedAt) ?: return@mapNotNull null
                if (System.currentTimeMillis() - millis >= ttlMillis) tagId to entry else null
            }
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
                    // 无法确认存活时"不判死"：保留档案与标签关联，等下次检查（见 ADR 0005）。
                    // 曾经这里直接 removeHashFromAllTags，导致换机（地址全新、缓存为空）或缓存过期时
                    // 把仍然存活的图片误判为已消失，真删掉标签关联。
                    Log.d(TAG, "无法确认图片已消失，保留档案与标签关联：tagId=$tagId, hash=${entry.hash}")
                }
                processed++
            } catch (e: Exception) {
                Log.e(TAG, "惰性回收检查处理失败：tagId=$tagId, hash=${entry.hash}", e)
            }
        }
        return processed
    }
}
