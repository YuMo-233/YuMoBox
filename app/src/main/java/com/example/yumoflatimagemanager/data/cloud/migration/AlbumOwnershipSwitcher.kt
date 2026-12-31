package com.example.yumoflatimagemanager.data.cloud.migration

import com.example.yumoflatimagemanager.data.CloudAlbumKey
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.MediaSyncStateFile
import com.example.yumoflatimagemanager.data.MediaSyncStateRoot
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.data.cloud.LandingRole
import com.example.yumoflatimagemanager.data.cloud.LandingState
import com.example.yumoflatimagemanager.secure.SecureModeManager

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
        val source = store.accountById(request.sourceAccountId)
        val target = store.accountById(request.targetAccountId)
        val from = store.landingById(request.sourceLandingId)
        val to = store.landingById(request.targetLandingId)
        if (source == null || target == null || from == null || to == null ||
            source.provider != request.provider || target.provider != request.provider ||
            source.status != CloudAccountStatus.ACTIVE || target.status != CloudAccountStatus.ACTIVE ||
            source.providerAccountId.isBlank() || target.providerAccountId.isBlank() ||
            from.accountId != source.id || to.accountId != target.id ||
            from.provider != request.provider.wire || to.provider != request.provider.wire ||
            from.albumId != request.albumId || to.albumId != request.albumId ||
            from.remoteDirId != request.sourceRemoteDirId || to.remoteDirId != request.targetRemoteDirId ||
            from.role != LandingRole.PRIMARY.wire || from.state != LandingState.ACTIVE.wire ||
            to.role != LandingRole.REPLICA.wire || to.state != LandingState.STAGING.wire
        ) return AlbumSwitchResult(false, "账号或相册落点已变化，保留原副本")
        val remap = request.items.map { item ->
            if (!item.uploadAcknowledged || item.sourceRemoteId.isBlank() || item.targetRemoteId.isNullOrBlank()) {
                return AlbumSwitchResult(false, "无法确认迁移副本，保留原副本")
            }
            Triple(item.sourceRemoteId, item.targetRemoteId, item.sizeBytes)
        }
        if (remap.isEmpty() || remap.distinctBy { it.first }.size != remap.size ||
            remap.distinctBy { it.second }.size != remap.size
        ) return AlbumSwitchResult(false, "迁移副本缺失或重复")
        val oldId = CloudAlbumKey(request.provider, source.providerAccountId, from.remoteDirId).id
        val newId = CloudAlbumKey(request.provider, target.providerAccountId, to.remoteDirId).id
        val lockId = ConfigManager.readAlbumBindings()?.localIds?.get(oldId) ?: oldId
        // 与下载、上传的最终写入串行。网络传输和媒体缓存刷新均在这把短锁之外。
        val switched = SecureModeManager.withAlbumLock(lockId) {
            ConfigManager.transferAlbumBinding(oldId, newId, request.now, lockId) {
                store.switchAlbumPrimary(
                    albumId = request.albumId,
                    sourceLandingId = request.sourceLandingId,
                    targetLandingId = request.targetLandingId,
                    targetProvider = request.provider.wire,
                    targetAccountId = request.targetAccountId,
                    imageRemap = remap,
                    now = request.now
                )
            }
        }
        if (!switched) return AlbumSwitchResult(false, "无法更新本机绑定或相册归属，保留原副本")
        runCatching { moveSyncCache(request) }
        return AlbumSwitchResult(true)
    }
}

internal fun moveAlbumCacheBetweenShards(request: AlbumSwitchRequest) {
    val sourceHome = CloudAccountRouting.homeAccountIdOf(request.sourceAccountId) ?: return
    val targetHome = CloudAccountRouting.homeAccountIdOf(request.targetAccountId) ?: return
    ConfigManager.moveMediaSyncCache { root -> moveAlbumCache(root, request, sourceHome, targetHome) }
}

/** 只转移已确认的目录、文件映射和本机意图，目标版本按新账号的回执重建。 */
internal fun moveAlbumCache(
    root: MediaSyncStateRoot, request: AlbumSwitchRequest, sourceHome: String, targetHome: String
): Boolean {
    if (sourceHome == targetHome) return false
    val provider = request.provider
    fun shardKey(home: String): String {
        val scoped = "${provider.wire}:$home"
        return if (provider == CloudProvider.ONEDRIVE && scoped !in root.accounts && home in root.accounts) {
            home
        } else scoped
    }
    val old = root.accounts[shardKey(sourceHome)] ?: return false
    val album = old.albums[request.sourceRemoteDirId] ?: return false
    if (album.cloudDriveId != request.sourceRemoteDirId) return false
    val next = root.accounts.getOrPut(shardKey(targetHome)) { MediaSyncStateFile() }
    val copies = request.items.filter { it.uploadAcknowledged }.associateBy { it.sourceRemoteId }
    val images = album.images.mapNotNull { image ->
        val item = copies[image.remoteId] ?: return@mapNotNull null
        val newId = item.targetRemoteId ?: return@mapNotNull null
        if (image.size != item.sizeBytes || item.sourceVersion != null && item.sourceVersion != image.eTag) {
            return@mapNotNull null
        }
        if (old.downloadedIds.remove(image.remoteId)) next.downloadedIds.add(newId)
        old.downloadedLocations.remove(image.remoteId)?.let { next.downloadedLocations[newId] = it }
        old.localCloudState.remove(image.remoteId)?.let { next.localCloudState[newId] = it }
        image.copy(remoteId = newId, eTag = item.targetVersion.orEmpty()).also { it.isVideo = image.isVideo }
    }.toMutableList()
    val oldKey = CloudAlbumKey(provider, sourceHome, album.cloudDriveId).id
    val newKey = CloudAlbumKey(provider, targetHome, request.targetRemoteDirId).id
    val intent = old.localCloudState.remove(oldKey) ?: old.localCloudState.remove("cloud_${album.cloudDriveId}")
    if (intent != null) next.localCloudState[newKey] = intent
    old.albums.remove(request.sourceRemoteDirId)
    next.albums.putIfAbsent(request.targetRemoteDirId, album.copy(
        cloudDriveId = request.targetRemoteDirId, images = images, childCount = images.size
    ))
    return true
}
