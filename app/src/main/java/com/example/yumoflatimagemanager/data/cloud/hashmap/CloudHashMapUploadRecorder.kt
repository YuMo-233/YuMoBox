package com.example.yumoflatimagemanager.data.cloud.hashmap

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.cache.ImageHashCache
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.utils.ImageHashCalculator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * 上传成功写哈希入表（Item 404 阶段 2d）：拿到新上传成功的 remoteId 后按需刷新同步表，
 * 写入本地 hash map 并防抖安排 flush；哈希计算/落盘均不在上传热路径上阻塞。
 */
object CloudHashMapUploadRecorder {
    private const val TAG = "CloudHashMapUploadRecorder"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun recordUpload(
        context: Context,
        accountId: String?,
        remoteId: String,
        img: ImageItem,
        syncProvider: (Context, String) -> CloudHashMapSync? = { ctx, acct ->
            CloudHashMapSyncRegistry.forAccount(ctx, acct)
        },
        hashProvider: suspend (Context, ImageItem) -> String? = { ctx, i ->
            ImageHashCache.getOrComputeHash(ctx, i.uri)
        },
        sizeProvider: (Context, ImageItem) -> Long = { ctx, i -> imageSizeBytes(ctx, i.uri) },
        defaultAccountProvider: (Context) -> String? = { ctx ->
            CloudAccountRouting.defaultOneDriveAccountId(ctx)
        },
        now: () -> Long = System::currentTimeMillis
    ): Boolean {
        val hash = hashProvider(context, img) ?: return false
        val sizeBytes = sizeProvider(context, img).coerceAtLeast(0L)
        return recordHash(
            context = context,
            accountId = accountId,
            remoteId = remoteId,
            hash = hash,
            sizeBytes = sizeBytes,
            syncProvider = syncProvider,
            defaultAccountProvider = defaultAccountProvider,
            now = now
        )
    }

    suspend fun recordHash(
        context: Context,
        accountId: String?,
        remoteId: String,
        hash: String,
        sizeBytes: Long,
        syncProvider: (Context, String) -> CloudHashMapSync? = { ctx, acct ->
            CloudHashMapSyncRegistry.forAccount(ctx, acct)
        },
        defaultAccountProvider: (Context) -> String? = { ctx ->
            CloudAccountRouting.defaultOneDriveAccountId(ctx)
        },
        now: () -> Long = System::currentTimeMillis
    ): Boolean {
        val rid = remoteId.trim()
        if (rid.isEmpty()) return false
        val acct = accountId?.trim()?.takeIf { it.isNotEmpty() }
            ?: defaultAccountProvider(context)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return false
        val normalizedHash = hash.trim().takeIf { it.isNotEmpty() } ?: return false
        val sync = syncProvider(context, acct) ?: return false
        if (!sync.lastRefreshOk) {
            runCatching { sync.refreshFromCloud() }
        }
        sync.recordUpload(rid, normalizedHash, sizeBytes.coerceAtLeast(0L), now())
        if (sync.lastRefreshOk) {
            sync.scheduleFlush()
        }
        return true
    }

    /**
     * 下载落盘后顺手补录（Item 404 阶段 2g）：用**本地文件**算 pixel-sha256-v1，
     * 其余（账号路由 / 按需 refresh / 防抖 flush）与上传路径共用 [recordHash]。
     */
    suspend fun recordFileHash(
        context: Context,
        accountId: String?,
        remoteId: String,
        file: File,
        hashProvider: suspend (Context, File) -> String? = { ctx, f ->
            ImageHashCalculator.calculateImageHash(ctx, Uri.fromFile(f))
        },
        syncProvider: (Context, String) -> CloudHashMapSync? = { ctx, acct ->
            CloudHashMapSyncRegistry.forAccount(ctx, acct)
        },
        defaultAccountProvider: (Context) -> String? = { ctx ->
            CloudAccountRouting.defaultOneDriveAccountId(ctx)
        },
        now: () -> Long = System::currentTimeMillis
    ): Boolean {
        val hash = hashProvider(context, file)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return recordHash(
            context = context,
            accountId = accountId,
            remoteId = remoteId,
            hash = hash,
            sizeBytes = file.length().coerceAtLeast(0L),
            syncProvider = syncProvider,
            defaultAccountProvider = defaultAccountProvider,
            now = now
        )
    }

    /**
     * [recordFileHash] 的 fire-and-forget 入口：映射表已有该 remoteId 的
     * pixel-sha256-v1 且非空 hash 就**直接跳过**（连哈希都不算），否则后台补录；
     * 失败只记日志，绝不反压下载主流程。
     */
    fun enqueueFileHash(
        context: Context,
        accountId: String?,
        remoteId: String,
        file: File
    ) {
        enqueueFileHash(
            context = context,
            accountId = accountId,
            remoteId = remoteId,
            file = file,
            hashProvider = { ctx, f -> ImageHashCalculator.calculateImageHash(ctx, Uri.fromFile(f)) },
            syncProvider = { ctx, acct -> CloudHashMapSyncRegistry.forAccount(ctx, acct) },
            defaultAccountProvider = { ctx -> CloudAccountRouting.defaultOneDriveAccountId(ctx) },
            now = System::currentTimeMillis
        )
    }

    internal fun enqueueFileHash(
        context: Context,
        accountId: String?,
        remoteId: String,
        file: File,
        hashProvider: suspend (Context, File) -> String?,
        syncProvider: (Context, String) -> CloudHashMapSync?,
        defaultAccountProvider: (Context) -> String?,
        now: () -> Long
    ) {
        val rid = remoteId.trim()
        if (rid.isEmpty()) return
        val acct = accountId?.trim()?.takeIf { it.isNotEmpty() }
            ?: defaultAccountProvider(context)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return
        scope.launch {
            val existing = runCatching {
                syncProvider(context, acct)?.snapshot()?.entries?.get(rid)
            }.getOrNull()
            if (
                existing != null &&
                existing.hashKind == CLOUD_HASH_KIND_PIXEL_SHA256_V1 &&
                existing.hash.isNotBlank()
            ) {
                return@launch
            }
            runCatching {
                recordFileHash(
                    context = context,
                    accountId = acct,
                    remoteId = rid,
                    file = file,
                    hashProvider = hashProvider,
                    syncProvider = syncProvider,
                    defaultAccountProvider = defaultAccountProvider,
                    now = now
                )
            }.onFailure {
                Log.w(TAG, "下载顺手补录哈希失败 remoteId=$rid", it)
            }
        }
    }

    fun enqueueUploadBatch(context: Context, entries: List<Triple<String?, String, ImageItem>>) {
        enqueueUploadBatch(
            context = context,
            entries = entries,
            syncProvider = { ctx, acct -> CloudHashMapSyncRegistry.forAccount(ctx, acct) },
            hashProvider = { ctx, i -> ImageHashCache.getOrComputeHash(ctx, i.uri) },
            sizeProvider = { ctx, i -> imageSizeBytes(ctx, i.uri) },
            defaultAccountProvider = { ctx -> CloudAccountRouting.defaultOneDriveAccountId(ctx) },
            now = System::currentTimeMillis
        )
    }

    internal fun enqueueUploadBatch(
        context: Context,
        entries: List<Triple<String?, String, ImageItem>>,
        syncProvider: (Context, String) -> CloudHashMapSync?,
        hashProvider: suspend (Context, ImageItem) -> String?,
        sizeProvider: (Context, ImageItem) -> Long,
        defaultAccountProvider: (Context) -> String?,
        now: () -> Long
    ) {
        if (entries.isEmpty()) return
        scope.launch {
            for ((accountId, remoteId, img) in entries) {
                runCatching {
                    recordUpload(
                        context = context,
                        accountId = accountId,
                        remoteId = remoteId,
                        img = img,
                        syncProvider = syncProvider,
                        hashProvider = hashProvider,
                        sizeProvider = sizeProvider,
                        defaultAccountProvider = defaultAccountProvider,
                        now = now
                    )
                }.onFailure {
                    Log.w(TAG, "上传哈希入表失败 remoteId=$remoteId", it)
                }
            }
        }
    }

    internal fun imageSizeBytes(context: Context, uri: Uri): Long {
        return try {
            if (uri.scheme == "file") {
                val path = uri.path ?: return 0L
                File(path).length()
            } else {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use 0L
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else 0L
                } ?: 0L
            }
        } catch (e: Exception) {
            0L
        }
    }
}
