package com.example.yumoflatimagemanager.data.cloud.hashmap

import com.example.yumoflatimagemanager.sync.media.CloudDriveClient
import com.example.yumoflatimagemanager.sync.media.CloudDriveError
import com.example.yumoflatimagemanager.sync.media.CloudDriveResult
import com.example.yumoflatimagemanager.utils.SyncRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 云端哈希映射表 JSON 的完整远端路径（应用同步根下）。
 *
 * 注意：这里不能用 const val —— [SyncRoot.ROOT_NAME] 是随 debug/release 变的 getter，
 * 不是编译期常量。release 下结果即 `YuMoBox/cloud-hash-map.json`，debug 下随根目录隔离。
 */
val CLOUD_HASH_MAP_PATH: String get() = "${SyncRoot.ROOT_NAME}/cloud-hash-map.json"

/**
 * 云端哈希映射表同步层（Item 404 阶段 2c）。
 * 负责读云/合并/LWW 落盘、If-Match 上传、冲突重读后重试一次、以及防抖合并 flush。
 * 不直接接上传/标签/清理调用点。
 */
class CloudHashMapSync(
    private val store: CloudHashMapStore,
    private val client: CloudDriveClient,
    private val scope: CoroutineScope,
    private val debounceMillis: Long = 2_000L,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private var dirty: Boolean = false
    private var lastETag: String? = null
    private var pendingFlush: Job? = null
    @Volatile
    var lastRefreshOk: Boolean = false
        private set

    @Synchronized
    fun snapshot(): CloudHashMap = store.snapshot()

    @Synchronized
    fun recordUpload(
        remoteId: String,
        hash: String,
        sizeBytes: Long,
        updatedAt: Long = clock()
    ): CloudHashMap {
        val next = store.recordUpload(remoteId, hash, sizeBytes, updatedAt)
        dirty = true
        return next
    }

    @Synchronized
    fun markDeleted(remoteId: String, deletedAt: Long = clock()): CloudHashMap {
        val next = store.markDeleted(remoteId, deletedAt)
        dirty = true
        return next
    }
    /** 登出 / 删账号：丢掉本机缓存文件与内存表，并清掉待上传脏标记（避免把空表再传上云）。 */
    @Synchronized
    fun deleteLocalCache(): Boolean {
        dirty = false
        lastETag = null
        return store.deleteLocal()
    }

    /** 与列目录清单对账（Item 404 阶段 2h）：本地表有、清单没有的条目变墓碑；有变化才调度上传，返回是否变化。 */
    suspend fun reconcile(remoteIds: Set<String>, now: Long = clock()): Boolean {
        val before = snapshot()
        val after = synchronized(this) { store.reconcile(remoteIds, now) }
        val changed = before != after
        if (changed) {
            synchronized(this) { dirty = true }
            scheduleFlush()
        }
        return changed
    }

    /** 清掉超过保留期的旧墓碑（Item 404 阶段 2h）；有变化才调度上传，返回是否变化。 */
    suspend fun compact(
        now: Long = clock(),
        retentionMillis: Long = 30L * 24 * 3600 * 1000
    ): Boolean {
        val before = snapshot()
        val after = synchronized(this) { store.compact(now, retentionMillis) }
        val changed = before != after
        if (changed) {
            synchronized(this) { dirty = true }
            scheduleFlush()
        }
        return changed
    }

    suspend fun refreshFromCloud(): CloudHashMap {
        return when (val result = client.readTextFile(CLOUD_HASH_MAP_PATH)) {
            is CloudDriveResult.Ok -> {
                val file = result.value
                if (file == null) {
                    synchronized(this) {
                        lastETag = null
                        lastRefreshOk = true
                    }
                    store.snapshot()
                } else {
                    synchronized(this) {
                        lastETag = file.eTag
                        val remote = try {
                            parseCloudHashMap(file.text)
                        } catch (e: Exception) {
                            null
                        }
                        if (remote == null) {
                            lastRefreshOk = false
                            store.snapshot()
                        } else {
                            lastRefreshOk = true
                            val merged = store.mergeRemote(remote)
                            dirty = merged != remote
                            merged
                        }
                    }
                }
            }
            is CloudDriveResult.Err -> {
                synchronized(this) { lastRefreshOk = false }
                store.snapshot()
            }
        }
    }

    suspend fun flush(): Boolean {
        val pending: Pair<ByteArray, String?> = synchronized(this) {
            if (!dirty) return true
            store.snapshot().toJson().toByteArray(Charsets.UTF_8) to lastETag
        }
        val payload = pending.first
        val etag = pending.second
        return when (val result = client.uploadFile(
            remotePath = CLOUD_HASH_MAP_PATH,
            bytes = payload,
            mimeType = "application/json",
            ifMatch = etag
        )) {
            is CloudDriveResult.Ok -> {
                synchronized(this) {
                    dirty = false
                    lastETag = result.value.eTag
                }
                true
            }
            is CloudDriveResult.Err -> {
                if (isConflict(result.error)) {
                    retryAfterConflict()
                } else {
                    false
                }
            }
        }
    }

    @Synchronized
    fun scheduleFlush(): Job {
        val current = pendingFlush
        if (current?.isActive == true) return current
        val job = scope.launch {
            delay(debounceMillis)
            try {
                flush()
            } finally {
                synchronized(this@CloudHashMapSync) {
                    pendingFlush = null
                }
            }
        }
        pendingFlush = job
        return job
    }

    private suspend fun retryAfterConflict(): Boolean {
        var retryIfMatch: String? = null
        when (val reread = client.readTextFile(CLOUD_HASH_MAP_PATH)) {
            is CloudDriveResult.Ok -> {
                val file = reread.value
                if (file == null) {
                    synchronized(this) { lastETag = null }
                    retryIfMatch = null
                } else {
                    val remote = try {
                        parseCloudHashMap(file.text)
                    } catch (e: Exception) {
                        return false
                    }
                    synchronized(this) {
                        store.mergeRemote(remote)
                        lastETag = file.eTag
                        retryIfMatch = file.eTag
                    }
                }
            }
            is CloudDriveResult.Err -> return false
        }
        val payload = store.snapshot().toJson().toByteArray(Charsets.UTF_8)
        return when (val retry = client.uploadFile(
            remotePath = CLOUD_HASH_MAP_PATH,
            bytes = payload,
            mimeType = "application/json",
            ifMatch = retryIfMatch
        )) {
            is CloudDriveResult.Ok -> {
                synchronized(this) {
                    dirty = false
                    lastETag = retry.value.eTag
                }
                true
            }
            is CloudDriveResult.Err -> false
        }
    }

    private fun isConflict(error: CloudDriveError): Boolean = when (error) {
        is CloudDriveError.Conflict -> true
        is CloudDriveError.Http -> error.statusCode == 409 || error.statusCode == 412
        else -> false
    }
}
