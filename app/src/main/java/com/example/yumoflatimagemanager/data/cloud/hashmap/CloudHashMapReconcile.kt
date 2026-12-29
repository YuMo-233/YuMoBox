package com.example.yumoflatimagemanager.data.cloud.hashmap

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.MediaSyncStateFile
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting

/**
 * 云端哈希映射表的对账 / 过期墓碑清理 / 后台刷新（Item 404 阶段 2h）。
 *
 * 每账号：先读云合并（[CloudHashMapSync.refreshFromCloud]）→ 用该账号云图清单对账（清单为空跳过，
 * 避免把没扫过的账号整表写成墓碑）→ 清掉超过 30 天的墓碑。全程 runCatching，不向调用方抛。
 */
object CloudHashMapReconcile {
    private const val TAG = "CloudHashMapReconcile"

    /** 对每个已接入账号跑一遍刷新 + 对账 + 清理；返回处理过的账号数。 */
    suspend fun refreshAll(
        context: Context,
        accountIdsProvider: (Context) -> List<String> = { ctx ->
            CloudAccountRouting.activeOneDriveAccountIds(ctx)
        },
        syncProvider: (Context, String) -> CloudHashMapSync? = { ctx, acct ->
            CloudHashMapSyncRegistry.forAccount(ctx, acct)
        }
    ): Int {
        val accountIds = runCatching { accountIdsProvider(context) }.getOrDefault(emptyList())
        var handled = 0
        for (accountId in accountIds) {
            runCatching {
                val sync = syncProvider(context, accountId) ?: return@runCatching
                runCatching { sync.refreshFromCloud() }
                    .onFailure { Log.w(TAG, "刷新云端哈希映射表失败 $accountId", it) }
                reconcileAndCompact(context, accountId, sync)
                handled++
            }.onFailure { Log.w(TAG, "对账哈希映射表失败 $accountId", it) }
        }
        return handled
    }

    /** 用指定账号本地缓存的云图清单（非视频、remoteId 非空白）对账并清墓碑；清单为空跳过对账。 */
    suspend fun reconcileAndCompact(
        context: Context,
        accountId: String,
        sync: CloudHashMapSync,
        state: MediaSyncStateFile? = null
    ): Boolean {
        val listing = state ?: runCatching { ConfigManager.readMediaSyncState(accountId) }.getOrNull()
        val remoteIds = remoteIdsOf(listing)
        var changed = false
        if (remoteIds.isNotEmpty()) {
            changed = runCatching { sync.reconcile(remoteIds) }.getOrDefault(false) || changed
        }
        changed = runCatching { sync.compact() }.getOrDefault(false) || changed
        return changed
    }

    /** 从媒体同步状态里收集非视频、remoteId 非空白的云端图片 id 集合。 */
    internal fun remoteIdsOf(state: MediaSyncStateFile?): Set<String> {
        if (state == null) return emptySet()
        val ids = LinkedHashSet<String>()
        for (album in state.albums.values) {
            for (image in album.images) {
                if (image.isVideo) continue
                val rid = image.remoteId
                if (rid.isBlank()) continue
                ids.add(rid)
            }
        }
        return ids
    }
}
