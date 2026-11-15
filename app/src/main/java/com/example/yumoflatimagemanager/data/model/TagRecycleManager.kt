package com.example.yumoflatimagemanager.data.model

import android.util.Log
import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.data.DeleteJournal
import com.example.yumoflatimagemanager.utils.AtomicFile
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.io.File
import java.io.FileInputStream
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
            // 原子写（.tmp → rename），理由同 TagFileManager.writeTag
            AtomicFile.writeText(file, jsonString)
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
     * @param hash 图片 SHA-256 内容哈希（视频为封面帧 dHash）
     * @param mediaPath 归档时该图片的 URI/路径
     * @param deletedAt 人类可读归档时间（默认当前时刻转换），见 [formatMillisToHuman]
     * @param fileSize 归档时文件字节大小；存活判定靠它把候选压到极少（见 ADR 0006）
     */
    fun addEntry(
        tagId: Long,
        hash: String,
        mediaPath: String,
        deletedAt: String = formatMillisToHuman(System.currentTimeMillis()),
        fileSize: Long? = null
    ) {
        val entries = readEntries(tagId).toMutableList()
        val existing = entries.find { it.hash == hash }
        if (existing != null) {
            existing.mediaPath = mediaPath
            existing.deletedAt = deletedAt
            if (fileSize != null && fileSize > 0) existing.fileSize = fileSize
        } else {
            entries.add(RecycleEntry(hash = hash, mediaPath = mediaPath, deletedAt = deletedAt, fileSize = fileSize))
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
            val file = getRecycleFile(tagId)
            val deleted = file.delete()
            if (deleted) {
                // 删除证据（ADR 0044）：同步只凭这条证据才敢删云端
                DeleteJournal.record(
                    "tags_recycle/${file.name}",
                    origin = com.example.yumoflatimagemanager.data.Tomb.ORIGIN_LOCAL
                )
            }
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
     * 存活媒体（地址 + 大小）：大小用于把候选压到极少，避免对全库算哈希
     */
    data class LiveMedia(val uri: String, val size: Long)

    /**
     * 惰性回收检查：访问标签/刷新标签统计时顺带执行，不做定时后台任务
     *
     * 对超过失效时间（TTL）的删除档案判定内容是否仍存活（走 ADR 0006 的置信度阶梯）：
     * 1. 档案地址的缓存哈希命中 → 存活（最便宜，只看缓存不做计算）
     * 2. 按档案记录的**文件大小**预筛存活媒体：
     *    - 无同大小候选 → 该内容已不在库中，证据确凿 → 解绑并清档
     *    - 有候选（通常 0~1 个）→ 只对候选算身份确认（图片 SHA-256 / 视频封面帧 dHash）
     * 3. 其余情况（档案缺大小、取不到身份）→ 不判死，保留档案与标签关联，等下次检查
     *
     * 注意第 1 条与第 2 条的区别：缓存未命中只代表"查不到"，而"库中无同大小候选"才是证据。
     * 换机后缓存为空、地址全新，判定会落到第 2 条，因此不会把仍存活的图片误判为已消失。
     *
     * @param tagRepo 标签仓库（按哈希解绑）
     * @param liveMedia 当前存活的媒体（图片 + 视频 + 私密图，含大小）
     * @return 本次处理的档案条数
     */
    suspend fun performLazyRecycleCheck(
        tagRepo: com.example.yumoflatimagemanager.data.repo.TagRepository,
        liveMedia: List<LiveMedia>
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

        val context = com.example.yumoflatimagemanager.AppApplication.appContext
        var processed = 0
        for ((tagId, entry) in expiredPairs) {
            try {
                // 1) 最便宜的一档：档案地址仍在库中，且它的缓存哈希与档案一致
                var alive = liveMedia.any { media ->
                    media.uri == entry.mediaPath &&
                        com.example.yumoflatimagemanager.data.cache.ImageHashCache.peekHash(media.uri) == entry.hash
                }

                if (!alive) {
                    val entrySize = entry.fileSize
                    if (entrySize != null && entrySize > 0) {
                        val candidates = liveMedia.filter { it.size == entrySize }
                        if (candidates.isEmpty()) {
                            // 2a) 库中无同大小候选 → 证据确凿：内容确实不在了 → 解绑并清档
                            tagRepo.removeHashFromAllTags(entry.hash)
                            removeEntry(tagId, entry.hash)
                            Log.i(TAG, "确认内容已消失，解绑并清档：tagId=$tagId, hash=${entry.hash.take(16)}")
                            processed++
                            continue
                        }
                        // 2b) 有候选 → 只对候选算身份确认
                        alive = candidates.any { candidate ->
                            val candidateUri = android.net.Uri.parse(candidate.uri)
                            val identity =
                                if (com.example.yumoflatimagemanager.utils.VideoIdentityUtils.isVideoIdentity(entry.hash)) {
                                    com.example.yumoflatimagemanager.utils.VideoIdentityUtils
                                        .computeFrameDHash(context, candidateUri)
                                } else {
                                    com.example.yumoflatimagemanager.data.cache.ImageHashCache
                                        .getOrComputeHash(context, candidateUri)
                                }
                            identity == entry.hash
                        }
                    }
                }

                if (alive) {
                    // 复活：图片回来了（或同内容复制品存活），标签关联保留，清掉档案
                    removeEntry(tagId, entry.hash)
                } else {
                    // 没有确凿证据时"不判死"：保留档案与标签关联，等下次检查。
                    // 旧实现直接按"缓存未命中"判死解绑，会在换机（地址全新、缓存为空）或缓存过期时
                    // 把仍然存活的图片误判为已消失，真删掉标签关联。
                    Log.d(TAG, "无法确认内容已消失，保留档案与标签关联：tagId=$tagId, hash=${entry.hash.take(16)}")
                }
                processed++
            } catch (e: Exception) {
                Log.e(TAG, "惰性回收检查处理失败：tagId=$tagId, hash=${entry.hash}", e)
            }
        }
        return processed
    }
}
