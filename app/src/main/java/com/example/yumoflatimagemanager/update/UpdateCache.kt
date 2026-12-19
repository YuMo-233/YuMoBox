package com.example.yumoflatimagemanager.update

import android.util.Log
import androidx.core.util.AtomicFile
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.io.File

/** 磁盘缓存负载（带保存时间，便于失效判断）。 */
@JsonClass(generateAdapter = true)
internal data class ReleaseCachePayload(
    val savedAt: Long = 0L,
    val entries: List<ReleaseInfo> = emptyList()
)

/**
 * 更新日志缓存：内存 LRU + 磁盘 AtomicFile 双份，条数与字节双上限，超限淘汰最旧。
 *
 * - 上限：内存/磁盘各 [maxEntries] 条、[maxBytes] 字节（按序列化长度估算）；
 * - 损坏丢弃：磁盘文件解析失败直接删掉重拉，绝不把坏数据喂给 UI；
 * - 只有用户主动打开更新页才 putAll（后台检查只拿版本号，不落详情）。
 */
class UpdateCache(
    private val dir: File,
    private val maxEntries: Int = MAX_ENTRIES,
    private val maxBytes: Int = MAX_BYTES
) {
    private val moshi: Moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val adapter = moshi.adapter(ReleaseCachePayload::class.java)
    private val file = File(dir, FILE_NAME)

    /** 访问序 LRU：get 过的移到队尾，淘汰永远从队头（最旧/最久未用）开始。 */
    private val memory = LinkedHashMap<String, ReleaseInfo>(16, 0.75f, true)

    fun get(version: String): ReleaseInfo? = memory[version]

    fun size(): Int = memory.size

    /** 当前内存条目（新→旧）。 */
    fun entries(): List<ReleaseInfo> = memory.values.toList()

    fun clear() {
        memory.clear()
        file.delete()
    }

    fun put(release: ReleaseInfo) {
        memory[release.version] = release
        enforceLimits()
    }

    fun putAll(releases: List<ReleaseInfo>) {
        releases.forEach { memory[it.version] = it }
        enforceLimits()
    }

    /** 从磁盘加载；文件不存在或损坏则清空并删除（下次重新拉取）。 */
    fun load() {
        memory.clear()
        if (!file.exists()) return
        val text = runCatching { AtomicFile(file).readFully().toString(Charsets.UTF_8) }.getOrNull()
        val payload = runCatching { text?.let { adapter.fromJson(it) } }.getOrNull()
        if (payload == null) {
            Log.w(TAG, "更新缓存损坏，丢弃重拉")
            file.delete()
            return
        }
        payload.entries.forEach { memory[it.version] = it }
        enforceLimits()
    }

    /** 原子写盘（AtomicFile：写临时文件再 rename，中途被杀不会写坏）。 */
    fun flush() {
        if (memory.isEmpty()) {
            file.delete()
            return
        }
        dir.mkdirs()
        val payload = ReleaseCachePayload(savedAt = System.currentTimeMillis(), entries = memory.values.toList())
        val bytes = adapter.toJson(payload).toByteArray(Charsets.UTF_8)
        val atomic = AtomicFile(file)
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(bytes)
            stream.flush()
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            stream?.let { atomic.failWrite(it) }
            Log.w(TAG, "更新缓存写盘失败: ${e.message}")
        }
    }

    /** 条数 + 字节双上限，超限淘汰最旧（迭代器按插入/访问序）。 */
    internal fun enforceLimits() {
        while (memory.size > maxEntries || totalBytes() > maxBytes) {
            val oldest = memory.keys.firstOrNull() ?: break
            memory.remove(oldest)
        }
    }

    private fun totalBytes(): Int {
        var sum = 0
        for (release in memory.values) {
            sum += adapter.toJson(ReleaseCachePayload(entries = listOf(release))).length
        }
        return sum
    }

    companion object {
        private const val TAG = "UpdateCache"
        const val FILE_NAME = "update_releases_cache.json"
        const val MAX_ENTRIES = 20
        const val MAX_BYTES = 256 * 1024
    }
}
