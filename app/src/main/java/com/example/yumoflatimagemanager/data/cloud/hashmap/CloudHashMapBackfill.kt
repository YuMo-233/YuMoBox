package com.example.yumoflatimagemanager.data.cloud.hashmap

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.yumoflatimagemanager.DebugEnv
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.sync.CloudHashMapBackfillWorker
import com.example.yumoflatimagemanager.sync.media.CloudDriveClients
import com.example.yumoflatimagemanager.sync.media.CloudDriveResult
import com.example.yumoflatimagemanager.utils.ImageHashCalculator
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 旧云图哈希懒补（Item 404 阶段 2f）：缺映射的云图入低优先级后台队列，
 * 一次一张下载算 pixel-sha256-v1 并写回本地哈希映射表；不批量下载、不做清理/对账。
 */
object CloudHashMapBackfill {
    private const val TAG = "CloudHashMapBackfill"

    data class Item(val accountId: String, val remoteId: String, val fileName: String)

    suspend fun backfillOne(
        context: Context,
        accountId: String,
        remoteId: String,
        fileName: String,
        syncProvider: (Context, String) -> CloudHashMapSync? = { ctx, acct ->
            CloudHashMapSyncRegistry.forAccount(ctx, acct)
        },
        downloader: suspend (Context, String, String, File) -> Boolean = { ctx, acct, rid, sink ->
            runCatching {
                val client = CloudDriveClients.forAccount(acct, ctx)
                client.downloadFile(rid, sink) is CloudDriveResult.Ok
            }.getOrDefault(false)
        },
        hashProvider: suspend (Context, File) -> String? = { ctx, file ->
            runCatching {
                ImageHashCalculator.calculateImageHash(ctx, Uri.fromFile(file))
            }.getOrNull()
        },
        now: () -> Long = System::currentTimeMillis,
        recorder: suspend (Context, String, String, String, Long) -> Boolean = { ctx, acct, rid, hash, size ->
            CloudHashMapUploadRecorder.recordHash(
                context = ctx,
                accountId = acct,
                remoteId = rid,
                hash = hash,
                sizeBytes = size,
                syncProvider = syncProvider,
                now = now
            )
        }
    ): Boolean {
        val sync = syncProvider(context, accountId) ?: return false
        if (hasUsableHash(sync, remoteId)) return true
        if (!sync.lastRefreshOk) {
            runCatching { sync.refreshFromCloud() }
            if (hasUsableHash(sync, remoteId)) return true
        }

        val dir = File(context.cacheDir, "hash_backfill")
        dir.mkdirs()
        val safeName = remoteId.replace(Regex("[^A-Za-z0-9]"), "_")
        val tmp = File(dir, "$safeName.tmp")
        try {
            val downloaded = runCatching {
                downloader(context, accountId, remoteId, tmp)
            }.getOrDefault(false)
            if (!downloaded) return false
            val hash = runCatching { hashProvider(context, tmp) }.getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return false
            val size = tmp.length()
            return runCatching {
                recorder(context, accountId, remoteId, hash, size)
            }.getOrDefault(false)
        } finally {
            runCatching { tmp.delete() }
        }
    }

    suspend fun pendingItems(
        context: Context,
        accountIdsProvider: (Context) -> List<String> = { ctx ->
            CloudAccountRouting.activeOneDriveAccountIds(ctx)
        },
        syncProvider: (Context, String) -> CloudHashMapSync? = { ctx, acct ->
            CloudHashMapSyncRegistry.forAccount(ctx, acct)
        }
    ): List<Item> {
        val result = mutableListOf<Item>()
        val seen = mutableSetOf<Pair<String, String>>()
        val accountIds = runCatching { accountIdsProvider(context) }.getOrDefault(emptyList())
        for (accountId in accountIds) {
            val state = runCatching { ConfigManager.readMediaSyncState(accountId) }.getOrNull() ?: continue
            val sync = runCatching { syncProvider(context, accountId) }.getOrNull()
            for (album in state.albums.values) {
                for (image in album.images) {
                    if (image.isVideo) continue
                    val remoteId = image.remoteId
                    if (remoteId.isBlank()) continue
                    if (!seen.add(accountId to remoteId)) continue
                    if (hasUsableHash(sync, remoteId)) continue
                    result.add(Item(accountId, remoteId, image.name))
                }
            }
        }
        return result
    }

    fun schedule(context: Context) {
        runCatching {
            val uniqueName = "cloud_hash_map_backfill" + if (DebugEnv.isDebug) "_debug" else ""
            val request = OneTimeWorkRequestBuilder<CloudHashMapBackfillWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.UNMETERED)
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                uniqueName,
                ExistingWorkPolicy.KEEP,
                request
            )
        }.onFailure { Log.w(TAG, "调度云图哈希懒补失败", it) }
    }

    private fun hasUsableHash(sync: CloudHashMapSync?, remoteId: String): Boolean = runCatching {
        val entry = sync?.snapshot()?.entries?.get(remoteId) ?: return@runCatching false
        entry.hashKind == CLOUD_HASH_KIND_PIXEL_SHA256_V1 && entry.hash.isNotBlank()
    }.getOrDefault(false)
}
