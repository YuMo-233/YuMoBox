package com.example.yumoflatimagemanager.data.cloud.dedup

import android.content.Context
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.MediaSyncStateFile
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.data.cloud.hashmap.CLOUD_HASH_KIND_PIXEL_SHA256_V1
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapEntry
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapSyncRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Item 406 阶段 B：云图去重的后台扫描入口（判定 + 落库 + 出建议，只提示不删）。
 *
 * 口径（ADR 0057 / 0059 / 0061）：
 * - 账号列表走 [CloudAccountRouting] 现有入口，不新造账号发现逻辑；
 * - 相册清单读 [ConfigManager.readMediaSyncState]，跳过视频与空 remoteId 的云图；
 * - 逐图哈希只认 [CLOUD_HASH_KIND_PIXEL_SHA256_V1]（pixel-sha256-v1）且非空白；
 * - 判定交给阶段 A 的 [DuplicateDetection.detect]，结果全量替换落库（幂等事务）。
 *
 * 全程 runCatching 兜底：扫描异常返回空列表，不崩页面、不弹系统级错误。
 */
object DuplicateScan {

    /** 账号清单入口：先 OneDrive 活跃账号，缺省回落到默认 OneDrive 账号（现有入口）。 */
    internal fun accountIds(context: Context): List<String> =
        runCatching { CloudAccountRouting.activeOneDriveAccountIds(context) }
            .getOrDefault(emptyList())
            .ifEmpty {
                runCatching { listOfNotNull(CloudAccountRouting.defaultOneDriveAccountId(context)) }
                    .getOrDefault(emptyList())
            }

    /** 后台扫描：判定 → 落库 → 返回建议（异常即空列表，绝不抛到 UI）。 */
    suspend fun scan(context: Context): List<DuplicateSuggestion> =
        withContext(Dispatchers.IO) { runCatching { scanBlocking(context) }.getOrDefault(emptyList()) }

    internal fun scanBlocking(context: Context): List<DuplicateSuggestion> {
        val accounts = accountIds(context)
        if (accounts.isEmpty()) {
            DuplicateGroupsStore.replaceAll(context, emptyList(), System.currentTimeMillis())
            return emptyList()
        }
        val albums = ArrayList<DedupAlbum>()
        val entriesByAccount = HashMap<String, Map<String, CloudHashMapEntry>>()
        for (accountId in accounts) {
            val state = runCatching { ConfigManager.readMediaSyncState(accountId) }.getOrNull()
            if (state != null) albums.addAll(buildAlbums(accountId, state))
            val entries = runCatching {
                CloudHashMapSyncRegistry.forAccount(context, accountId)?.snapshot()?.entries
            }.getOrNull().orEmpty()
            entriesByAccount[accountId] = entries
        }
        val suggestions = DuplicateDetection.detect(albums, hashResolverFor(entriesByAccount))
        DuplicateGroupsStore.replaceAll(context, suggestions, System.currentTimeMillis())
        return suggestions
    }

    /**
     * 纯拼装（可单测）：账号分片 → 去重输入。albumId 用 `state.albums` 的 map key
     * （与落盘 key 一致）；跳过视频与空 remoteId；name/size 透传。
     */
    internal fun buildAlbums(accountId: String, state: MediaSyncStateFile): List<DedupAlbum> =
        state.albums.map { (albumId, album) ->
            DedupAlbum(
                accountId = accountId,
                albumId = albumId,
                albumName = album.name,
                images = album.images
                    .filter { !it.isVideo && it.remoteId.isNotBlank() }
                    .map { DedupImage(remoteId = it.remoteId, name = it.name, sizeBytes = it.size) }
            )
        }

    /**
     * 纯拼装（可单测）：逐图哈希解析器，只认 [CLOUD_HASH_KIND_PIXEL_SHA256_V1]
     * 且 hash 非空白，其余一律视为无哈希（null）。
     */
    internal fun hashResolverFor(
        entriesByAccount: Map<String, Map<String, CloudHashMapEntry>>
    ): DuplicateHashResolver = { accountId, remoteId ->
        val entry = entriesByAccount[accountId]?.get(remoteId)
        if (entry == null) null
        else if (entry.hashKind != CLOUD_HASH_KIND_PIXEL_SHA256_V1) null
        else if (entry.hash.isBlank()) null
        else entry.hash to entry.hashKind
    }
}
