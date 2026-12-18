package com.example.yumoflatimagemanager.data.cloud.migration

import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.MediaSyncStateFile
import com.example.yumoflatimagemanager.data.MediaSyncStateRoot
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore

/** SWITCHING 的输入：把一本相册的主落点从源账号切到目标账号。 */
data class AlbumSwitchRequest(
    val albumId: String,
    val provider: CloudProvider,
    val albumName: String,
    val sourceAccountId: String,
    val targetAccountId: String,
    val sourceLandingId: String,
    val sourceRemoteDirId: String,
    val targetLandingId: String,
    val targetRemoteDirId: String,
    val items: List<MigrationItem>,
    val now: Long
)

data class AlbumSwitchResult(val switched: Boolean, val reason: String? = null)

/** 切主动作（单测注入假实现；生产走 [CloudStoreAlbumSwitcher]）。 */
fun interface AlbumOwnershipSwitcher {
    fun switch(request: AlbumSwitchRequest): AlbumSwitchResult
}

/**
 * 生产实现：单个 SQLite 事务改本地归属（`album_landings` + `logical_albums` + `cloud_images`），
 * 事务成功后把 `media_sync_state.json` 里那本相册的缓存从源账号分片挪到目标账号分片（尽力而为，DB 是权威）。
 */
class CloudStoreAlbumSwitcher(
    private val store: CloudStore,
    private val moveSyncCache: (AlbumSwitchRequest) -> Unit = { moveAlbumCacheBetweenShards(it) }
) : AlbumOwnershipSwitcher {

    override fun switch(request: AlbumSwitchRequest): AlbumSwitchResult {
        val remap = request.items.mapNotNull { item ->
            val targetRemoteId = item.targetRemoteId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Triple(item.sourceRemoteId, targetRemoteId, item.sizeBytes)
        }
        val switched = store.switchAlbumPrimary(
            albumId = request.albumId,
            sourceLandingId = request.sourceLandingId,
            targetLandingId = request.targetLandingId,
            targetProvider = request.provider.wire,
            targetAccountId = request.targetAccountId,
            imageRemap = remap,
            now = request.now
        )
        if (!switched) return AlbumSwitchResult(false, "本地切主事务失败（落点或逻辑相册缺行）")
        runCatching { moveSyncCache(request) }
        return AlbumSwitchResult(true)
    }
}

/**
 * 把 `media_sync_state.json` 里该相册的缓存条目从源账号分片挪到目标账号分片，
 * 并把云端目录 id / 每张图的 remoteId 改成目标账号上传后的新值。
 * 仅改本地缓存；失败不影响切主结果（DB 是权威，缓存会由目标账号下一轮扫描补回）。
 */
internal fun moveAlbumCacheBetweenShards(request: AlbumSwitchRequest) {
    val sourceHome = CloudAccountRouting.homeAccountIdOf(request.sourceAccountId) ?: return
    val targetHome = CloudAccountRouting.homeAccountIdOf(request.targetAccountId) ?: return
    if (sourceHome == targetHome) return
    val root: MediaSyncStateRoot = ConfigManager.readMediaSyncStateRootForCloudMigration()
    val wire = request.provider.wire
    val sourceKey = findShardKey(root, wire, sourceHome) ?: return
    val sourceShard = root.accounts[sourceKey] ?: return
    val targetKey = findShardKey(root, wire, targetHome) ?: "$wire:$targetHome"
    val targetShard = root.accounts.getOrPut(targetKey) { MediaSyncStateFile() }
    val moved = sourceShard.albums.filterValues {
        it.cloudDriveId == request.sourceRemoteDirId || it.name == request.albumName
    }
    if (moved.isEmpty()) return
    val remoteIdMap = request.items.mapNotNull { item ->
        item.targetRemoteId?.takeIf { it.isNotBlank() }?.let { item.sourceRemoteId to it }
    }.toMap()
    for ((driveId, album) in moved) {
        sourceShard.albums.remove(driveId)
        val images = album.images.map { image ->
            val newRemoteId = remoteIdMap[image.remoteId]
            if (newRemoteId != null) image.copy(remoteId = newRemoteId) else image
        }.toMutableList()
        targetShard.albums[request.targetRemoteDirId] = CachedCloudAlbum(
            cloudDriveId = request.targetRemoteDirId,
            name = album.name.ifBlank { request.albumName },
            childCount = album.childCount,
            images = images
        )
    }
    ConfigManager.writeMediaSyncStateRootForCloudMigration(root)
}

private fun findShardKey(root: MediaSyncStateRoot, providerWire: String, home: String): String? =
    root.accounts.keys.firstOrNull { it == "$providerWire:$home" || it == home }
