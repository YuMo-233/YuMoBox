package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.CloudAlbumBinding
import com.example.yumoflatimagemanager.data.CloudAlbumBindings

/** 确认时冻结的本层云媒体。新清单只能收窄范围，不能增加授权。 */
class CloudMemberScope private constructor(
    val binding: CloudAlbumBinding,
    val album: CachedCloudAlbum
) {
    val accountId get() = binding.accountId
    val driveId get() = binding.driveId
    val members = album.images.associateBy { it.remoteId }

    internal fun stillBound(): Boolean {
        val current = CloudAlbumBindings.lookup(accountId, driveId) ?: return false
        return current.cloudAlbumId == binding.cloudAlbumId &&
            (binding.localAlbumId == null || current.localAlbumId == binding.localAlbumId) &&
            CloudAlbumBindings.find(current.albumId) == current
    }

    internal fun markDeleting(files: Set<String> = emptySet(), requiresLocal: Boolean = false): Boolean {
        if (!stillBound() || !CloudRemovalLedger.requestDelete(
                accountId, driveId, members.mapValues { it.value.eTag }, files, requiresLocal
            )) return false
        CloudTransferGuard.invalidate(accountId, members.keys)
        return true
    }

    internal fun subset(ids: Set<String>): CloudMemberScope? {
        if (!members.keys.containsAll(ids)) return null
        return CloudMemberScope(binding, album.copy(images = members.filterKeys { it in ids }.values.toMutableList()))
    }

    /** 目录、文档、子册、重传后同名的另一张图，均不能通过。 */
    internal fun accepts(item: CloudDriveItem): Boolean {
        val approved = members[item.id] ?: return false
        return item.parentId == driveId && item.isMediaFile() && approved.eTag.isNotBlank() &&
            approved.eTag.trim() != "*" && item.eTag == approved.eTag
    }

    companion object {
        internal fun retry(binding: CloudAlbumBinding, remote: String, version: String) =
            CloudMemberScope(binding, CachedCloudAlbum(cloudDriveId = binding.driveId,
                images = mutableListOf(CachedCloudImage(remoteId = remote, eTag = version))))

        internal fun mediaName(name: String): Boolean =
            name.none { it.isISOControl() } && MediaCloudInventory.isMedia(name)

        internal fun capture(
            albumId: String, driveId: String? = null,
            snapshots: Map<CloudAlbumBinding, CachedCloudAlbum> = CloudAlbumBindings.snapshots()
        ): CloudMemberScope? {
            val (binding, cached) = snapshots.entries.singleOrNull { (b, _) ->
                b.localAlbumId == albumId || b.cloudAlbumId == albumId
            } ?: return null
            if (driveId != null && binding.driveId != driveId) return null
            if (cached.cloudDriveId != binding.driveId || binding.driveId.isBlank()) return null
            val images = cached.images.filter { mediaName(it.name) }.map { image ->
                image.copy().apply { isVideo = image.isVideo }
            }
            if (images.any { it.remoteId.isBlank() } || images.distinctBy { it.remoteId }.size != images.size) return null
            return CloudMemberScope(binding, cached.copy(images = images.toMutableList()))
        }
    }
}

internal fun CloudDriveItem.isMediaFile(): Boolean {
    val mime = mimeType ?: return false
    return !deleted && !isFolder && id.isNotBlank() && CloudMemberScope.mediaName(name) &&
        (mime.startsWith("image/") || mime.startsWith("video/"))
}

/** 所有本机副本先通过复核才可发送第一条删除。每次发送前仍要重查该项。 */
internal suspend fun removeConfirmedMembers(
    scope: CloudMemberScope,
    live: List<CloudDriveItem>,
    restore: (suspend (CachedCloudImage) -> Boolean)?,
    canRemove: suspend (CachedCloudImage) -> Boolean,
    remove: suspend (CachedCloudImage) -> Boolean
): Boolean {
    val direct = live.filter { it.parentId == scope.driveId && it.isMediaFile() }
    if (direct.map { it.id }.distinct().size != direct.size) return false
    val byId = direct.associateBy { it.id }
    val approved = scope.members.values
    if (approved.any { byId[it.remoteId]?.let(scope::accepts) != true }) return false
    if (restore != null) {
        // 清单不完整或确认后新增了媒体，取消接入须重新确认。
        if (byId.keys != scope.members.keys) return false
        if (approved.any { !restore(it) } || approved.any { !canRemove(it) }) return false
    }
    for (image in approved) {
        if (!canRemove(image) || !remove(image)) return false
    }
    return true
}
