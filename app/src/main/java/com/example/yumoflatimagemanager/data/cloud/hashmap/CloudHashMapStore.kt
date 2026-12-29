package com.example.yumoflatimagemanager.data.cloud.hashmap

import java.io.File

/**
 * 云端哈希映射表的本机缓存仓库（Item 404 阶段 2b）。
 * 每账号一份 `<cacheDir>/<sanitize(accountId)>.json`：读优先本机文件，
 * 每次变更先走阶段 1 的纯操作，再原子写回（同目录 `.tmp` → rename 覆盖）。
 * 不访问网络，不引入数据库/Android 依赖。
 */
class CloudHashMapStore(
    private val accountId: String,
    private val cacheDir: File,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val file: File = File(cacheDir, "${sanitize(accountId)}.json")
    private var current: CloudHashMap = loadOrEmpty()

    @Synchronized
    fun snapshot(): CloudHashMap = current

    @Synchronized
    fun recordUpload(
        remoteId: String,
        hash: String,
        sizeBytes: Long,
        updatedAt: Long = clock()
    ): CloudHashMap {
        val entry = CloudHashMapEntry(
            hash = hash,
            hashKind = CLOUD_HASH_KIND_PIXEL_SHA256_V1,
            sizeBytes = sizeBytes,
            updatedAt = updatedAt
        )
        return commit(current.recordEntry(remoteId, entry))
    }

    @Synchronized
    fun markDeleted(remoteId: String, deletedAt: Long = clock()): CloudHashMap =
        commit(current.markDeleted(remoteId, deletedAt))

    @Synchronized
    fun mergeRemote(remote: CloudHashMap): CloudHashMap {
        val merged = mergeCloudHashMaps(current, remote)
        if (merged == current) return merged
        return commit(merged)
    }

    @Synchronized
    fun reconcile(remoteIds: Set<String>, now: Long = clock()): CloudHashMap =
        commit(current.reconcileWithListing(remoteIds, now))

    @Synchronized
    fun compact(
        now: Long = clock(),
        retentionMillis: Long = 30L * 24 * 60 * 60 * 1000
    ): CloudHashMap = commit(current.compact(now, retentionMillis))
    /**
     * 登出 / 删账号：删掉本账号的本地 JSON，并把内存重置为空表（**不落盘**，否则文件又回来）。
     * 文件本来就不存在也算成功。
     */
    @Synchronized
    fun deleteLocal(): Boolean {
        current = CloudHashMap()
        return !file.exists() || file.delete()
    }

    private fun commit(next: CloudHashMap): CloudHashMap {
        persist(next)
        current = next
        return next
    }

    private fun loadOrEmpty(): CloudHashMap {
        if (!file.exists()) return CloudHashMap()
        return try {
            parseCloudHashMap(file.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            CloudHashMap()
        }
    }

    private fun persist(map: CloudHashMap) {
        cacheDir.mkdirs()
        val json = map.toJson()
        val tmp = File(cacheDir, file.name + ".tmp")
        try {
            tmp.writeText(json, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(json, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private fun sanitize(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (c in raw) {
            val ok = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' ||
                c == '.' || c == '_' || c == '-'
            sb.append(if (ok) c else '_')
        }
        return sb.toString()
    }
}
