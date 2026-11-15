package com.example.yumoflatimagemanager.data

import android.util.Log
import com.example.yumoflatimagemanager.utils.AtomicFile
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.io.File
import java.io.FileInputStream

/**
 * 一条「删除证据」：某个同步路径确实**被明确删除过**。
 *
 * 与 [BaselineEntry] 的区别：基线记的是"上次同步完两边长啥样"，它只能反推"某端少了东西"，
 * 无法区分"被删了"与"还没被索引到"。墓碑记的是"有人明确告诉我删了"，不靠推断。
 */
@JsonClass(generateAdapter = true)
data class Tomb(
    /** 同步根下的相对路径，如 `tags/tag_5.json`。 */
    var relPath: String = "",
    /** 云端那条的 item id；云端删除时用它精确匹配，避免同名文件误删。 */
    var remoteId: String = "",
    /** [ORIGIN_LOCAL] = 本地用户删的；[ORIGIN_REMOTE] = 云端 delta 告知删的。 */
    var origin: String = ORIGIN_LOCAL,
    var deletedAt: Long = 0L
) {
    companion object {
        const val ORIGIN_LOCAL = "LOCAL"
        const val ORIGIN_REMOTE = "REMOTE"
    }
}

/**
 * 删除证据账本（ADR 0044）。
 *
 * **为什么需要**：旧同步逻辑用「基线里有该路径 + 本轮云端清单没有」推断出"云端删了"，
 * 再删本地文件。这是**猜**——云端可能只是还没索引到刚上传的文件，或者该路径已被一个
 * 新建的文件复用（标签 id 复用）。删除是全系统唯一不可逆操作，不能建立在推断上。
 *
 * 本账本把删除变成**有明确来源的事件**：
 * - 本地删文件的那一刻，由删除入口写 [Tomb.ORIGIN_LOCAL]；
 * - 云端 delta 返回 `deleted` 项时，由同步引擎写 [Tomb.ORIGIN_REMOTE]。
 *
 * 同步规划只认这两种证据，没有证据一律不删。
 *
 * 落盘在 `config/sync_tombs.json`：不在 [com.example.yumoflatimagemanager.sync.UploadTargets]
 * 的 config 白名单内，天然不上传、也不被本地扫描当作同步对象。
 */
object DeleteJournal {

    private const val TAG = "DeleteJournal"

    /** 文件名。刻意与 sync_state.json 分开：清基线不该连带清掉删除证据。 */
    private const val FILE_NAME = "sync_tombs.json"

    /** 墓碑默认存活 30 天：足够覆盖"删了但还没同步"的各种延迟，又不会无限增长。 */
    const val DEFAULT_TTL_MS = 30L * 24 * 60 * 60 * 1000

    @JsonClass(generateAdapter = true)
    data class JournalFile(
        var tombs: MutableList<Tomb> = mutableListOf()
    )

    private val moshi: Moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val adapter = moshi.adapter(JournalFile::class.java)

    /** 读写串行化：同步引擎与删除入口可能并发写同一份文件。 */
    private val lock = Any()

    private fun journalFile(): File = ConfigManager.getConfigFile(FILE_NAME)

    private fun readAll(): JournalFile {
        val file = journalFile()
        if (!file.exists()) return JournalFile()
        return try {
            val json = FileInputStream(file).bufferedReader().use { it.readText() }
            adapter.fromJson(json) ?: JournalFile()
        } catch (e: Exception) {
            // 坏文件不能抛：它是辅助证据，宁可当作"没有证据"（保守=不删），也不能让同步崩掉
            Log.w(TAG, "读取删除账本失败，按空账本处理: ${e.message}")
            JournalFile()
        }
    }

    private fun writeAll(data: JournalFile): Boolean {
        return try {
            AtomicFile.writeText(journalFile(), adapter.toJson(data))
        } catch (e: Exception) {
            Log.e(TAG, "写入删除账本失败: ${e.message}", e)
            false
        }
    }

    /**
     * 记录一条删除证据。同一 `relPath + origin` 已存在时覆盖（更新时间与 remoteId）。
     *
     * 失败**不抛**：宁可云端残留一份，也绝不能因为账本写不进去就阻塞用户的删除动作。
     *
     * @return 是否落盘成功（调用方一般只打日志，不据此回滚业务）
     */
    fun record(relPath: String, remoteId: String = "", origin: String): Boolean {
        if (relPath.isBlank()) return false
        synchronized(lock) {
            val data = readAll()
            data.tombs.removeAll { it.relPath == relPath && it.origin == origin }
            data.tombs.add(Tomb(relPath, remoteId, origin, System.currentTimeMillis()))
            return writeAll(data)
        }
    }

    /** 指定来源的全部证据：`relPath → Tomb`。供规划器按路径 O(1) 查询。 */
    fun byOrigin(origin: String): Map<String, Tomb> = synchronized(lock) {
        readAll().tombs.filter { it.origin == origin }.associateBy { it.relPath }
    }

    /** 本地删除证据表。 */
    fun localTombs(): Map<String, Tomb> = byOrigin(Tomb.ORIGIN_LOCAL)

    /** 云端删除证据表。 */
    fun remoteTombs(): Map<String, Tomb> = byOrigin(Tomb.ORIGIN_REMOTE)

    /** 删除落实后清掉对应证据。origin 为空表示两种来源都清。 */
    fun clear(relPath: String, origin: String? = null) {
        synchronized(lock) {
            val data = readAll()
            val removed = data.tombs.removeAll {
                it.relPath == relPath && (origin == null || it.origin == origin)
            }
            if (removed) writeAll(data)
        }
    }

    /** 清掉超过 [ttlMillis] 的旧证据，防无限增长。返回删除条数。 */
    fun purgeExpired(
        now: Long = System.currentTimeMillis(),
        ttlMillis: Long = DEFAULT_TTL_MS
    ): Int {
        synchronized(lock) {
            val data = readAll()
            val before = data.tombs.size
            data.tombs.removeAll { now - it.deletedAt > ttlMillis }
            val removed = before - data.tombs.size
            if (removed > 0) writeAll(data)
            return removed
        }
    }

    /** 清空全部证据（测试与「重置同步状态」用）。 */
    fun clearAll() {
        synchronized(lock) {
            if (journalFile().exists()) journalFile().delete()
        }
    }
}
