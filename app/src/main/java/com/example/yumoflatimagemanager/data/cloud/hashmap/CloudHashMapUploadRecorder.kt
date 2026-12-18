package com.example.yumoflatimagemanager.data.cloud.hashmap

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.cache.ImageHashCache
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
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
