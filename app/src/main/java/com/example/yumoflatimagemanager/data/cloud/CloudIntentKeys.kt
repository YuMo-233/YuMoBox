package com.example.yumoflatimagemanager.data.cloud

import com.example.yumoflatimagemanager.data.MediaSyncStateFile
import com.example.yumoflatimagemanager.sync.media.MediaCloudScanner
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.CloudAlbumKey
import com.example.yumoflatimagemanager.data.ConfigManager

/**
 * 意图键规范化（ADR 0057 旧存档迁移 4）：`localCloudState` / `pendingAttach` / `deletedMedia` 的键
 * 从「相册名」换成相册的稳定身份键（= [canonicalAlbumKey]）。
 *
 * 已知账号的云端目录使用 `CloudAlbumKey`。旧分片中的 `cloud_<cloudDriveId>` 仅作兼容，
 * 由 [scopeLocalState] 在对应服务商和账号分片内补齐身份。本机相册使用自身 ID。
 *
 * 旧数据一次性迁移：按当前分片缓存里的 `相册名 → cloud_<driveId>` 映射重写旧键；
 * 映射不到的键原样保留（本地相册名与 id 相同，等价）。幂等：第二次跑目标键已不在旧名集合里。
 */
object CloudIntentKeys {

    /** 相册的稳定意图键：有云端目录身份就用云相册 id，否则用本地相册 id。 */
    fun canonicalAlbumKey(cloudDriveId: String?, albumId: String): String =
        cloudDriveId?.takeIf { it.isNotBlank() }?.let { MediaCloudScanner.albumIdOf(it) } ?: albumId

    /** 界面/动作侧取相册的意图键（与落盘键同一口径）。 */
    fun intentKeyOf(album: Album): String {
        if (CloudAlbumKey.parse(album.id) != null) return album.id
        if (album.id.startsWith("local_") && !album.cloudDriveId.isNullOrBlank()) {
            return ConfigManager.readAlbumBindings()?.localIds?.entries?.singleOrNull { (id, local) ->
                local == album.id && CloudAlbumKey.parse(id)?.driveId == album.cloudDriveId
            }?.key ?: album.id
        }
        return canonicalAlbumKey(album.cloudDriveId, album.id)
    }

    /** 只迁移当前已知分片的旧目录意图，绝不按相册名跨账号认领。 */
    internal fun scopeLocalState(shard: MediaSyncStateFile, provider: CloudProvider, home: String) {
        if (shard.localCloudState.isEmpty()) return
        for ((driveId, cached) in shard.albums) {
            if (driveId.isBlank() || driveId != cached.cloudDriveId) continue
            val old = MediaCloudScanner.albumIdOf(driveId)
            val value = shard.localCloudState.remove(old) ?: continue
            shard.localCloudState.putIfAbsent(CloudAlbumKey(provider, home, driveId).id, value)
        }
    }

    /** 分片内「旧键（相册名）→ 新键（相册 id）」映射；来自已缓存的云相册（name → cloud_<driveId>）。 */
    fun nameToKeyMap(shard: MediaSyncStateFile): Map<String, String> =
        shard.albums.values.groupBy { it.name }.values.mapNotNull { matches ->
            val cached = matches.singleOrNull() ?: return@mapNotNull null
            cached.cloudDriveId.takeIf { it.isNotBlank() }?.let { cached.name to MediaCloudScanner.albumIdOf(it) }
        }.toMap()

    /**
     * 原地重写一个分片的三个意图键表（旧相册名 → 相册 id）。
     * @return 是否有键发生变化
     */
    fun migrateShard(shard: MediaSyncStateFile): Boolean {
        val map = nameToKeyMap(shard)
        if (map.isEmpty()) return false
        var changed = false

        val state = LinkedHashMap<String, String>()
        for ((key, value) in shard.localCloudState) {
            val newKey = map[key] ?: key
            if (newKey != key) changed = true
            // 目标键已存在（同相册的规范化键或重复旧键）→ 保留先到者，不覆盖
            if (!state.containsKey(newKey)) state[newKey] = value
        }
        if (changed) shard.localCloudState = state

        // pendingAttach 的键始终是本地相册 id（桶名 / 相册名同一个字面），与旧键逐字相同，无需改写。

        val tombstones = LinkedHashMap<String, Long>()
        var tombChanged = false
        for ((key, at) in shard.deletedMedia) {
            val slash = key.indexOf('/')
            val newKey = if (slash > 0) {
                val albumPart = key.substring(0, slash)
                val filePart = key.substring(slash + 1)
                val mapped = map[albumPart] ?: albumPart
                if (mapped != albumPart) tombChanged = true
                "$mapped/$filePart"
            } else key
            if (!tombstones.containsKey(newKey)) tombstones[newKey] = at
        }
        if (tombChanged) {
            shard.deletedMedia = tombstones
            changed = true
        }
        return changed
    }
}
