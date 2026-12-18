package com.example.yumoflatimagemanager.data.cloud.hashmap

import android.content.Context
import com.example.yumoflatimagemanager.data.CloudUri

/**
 * 云图标签身份查询（Item 404 阶段 2e）：只读本机哈希映射表。
 * 不刷新、不下载、不算哈希；任何失败返回 null。
 */
object CloudHashMapLookup {
    fun pixelHashForCloudUri(
        context: Context,
        mediaPath: String,
        syncProvider: (Context, String) -> CloudHashMapSync? = { ctx, acct ->
            CloudHashMapSyncRegistry.forAccount(ctx, acct)
        }
    ): String? = runCatching {
        val ref = CloudUri.parse(mediaPath) ?: return@runCatching null
        val sync = syncProvider(context, ref.accountId) ?: return@runCatching null
        val entry = sync.snapshot().entries[ref.remoteId] ?: return@runCatching null
        if (entry.hashKind != CLOUD_HASH_KIND_PIXEL_SHA256_V1) return@runCatching null
        if (entry.hash.isBlank()) return@runCatching null
        entry.hash
    }.getOrNull()
}
