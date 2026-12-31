package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.auth.CloudTokenSource
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.media.AlbumFileAccess
import com.example.yumoflatimagemanager.media.FileOperationManager
import com.example.yumoflatimagemanager.media.LocalAlbumKey
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** 清理仅接受已绑定账号、目录和逐项身份。目录本身不是删除对象。 */
class MediaCloudActions(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mediaContentManager: MediaContentManager,
    /** 标签仓库（cloudId 槽登记经它读写，业务层不直连 TagFileManager，见 ADR 0039）。 */
    private val tagRepo: com.example.yumoflatimagemanager.data.repo.TagRepository
) {
    companion object {
        const val STATE_RELEASED = "RELEASED"
        /** 固定到本机：该相册自动下载云端内容并保持同步。 */
        const val STATE_PINNED = "PINNED"
        private const val TAG = "MediaCloudActions"

        /** 有本机与云端版本证据才可释放。同名、旧路径、空版本都不能替代。 */
        internal fun canRelease(
            driveId: String, remoteId: String, latest: CloudDriveItem, verified: Boolean
        ): Boolean = verified && remoteId.isNotBlank() && latest.id == remoteId &&
            latest.parentId == driveId && latest.isMediaFile() && latest.versionKey().isNotBlank()
    }

    private suspend fun <T> safely(default: T, task: suspend () -> T): T = try {
        task()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "无法确认操作结果，保留未完成项", e)
        default
    }

    private fun launchAction(
        token: String?, start: String, onDone: () -> Unit, task: suspend () -> String
    ) {
        AppMessageBus.showIndeterminate(start, opToken = token)
        scope.launch(Dispatchers.IO) {
            val result = safely("无法核对副本，未完成的项目请稍后重试", task)
            withContext(Dispatchers.Main) {
                AppMessageBus.show(result, opToken = token)
                onDone()
            }
        }
    }

    private fun client(target: CloudMemberScope): CloudDriveClient {
        val provider = com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
            .providerOf(target.accountId, context) ?: throw IOException("无法确认云端账号")
        return CloudDriveClients.forProvider(provider, target.accountId)
    }

    private fun recordIntent(target: CloudMemberScope, intent: String?): Boolean {
        if (!target.stillBound()) return false
        return ConfigManager.updateMediaSyncState(target.accountId) { state ->
            val key = target.binding.cloudAlbumId
            if (intent == null) state.localCloudState.remove(key) else state.localCloudState[key] = intent
        }
    }

    fun unpinAlbum(album: Album, opToken: String? = null, onDone: () -> Unit) {
        launchAction(opToken, "正在取消固定…", onDone) {
            val target = CloudMemberScope.capture(album.id, album.cloudDriveId)
            if (target != null && recordIntent(target, null)) "已取消固定到本机" else "无法确认相册，取消固定失败"
        }
    }

    fun pinAlbum(album: Album, onPinned: () -> Unit = {}, opToken: String? = null, onDone: () -> Unit) {
        val snapshot = CloudTransferGuard.snapshot()
        launchAction(opToken, "正在固定到本机…", onDone) {
            val target = CloudMemberScope.capture(album.id, album.cloudDriveId)
                ?: return@launchAction "无法确认相册账号，固定失败"
            if (!recordIntent(target, STATE_PINNED)) return@launchAction "无法记录固定选择"
            withContext(Dispatchers.Main) { onPinned() }
            val token = CloudTokenSource.accessTokenOrNull(target.accountId)
                ?: return@launchAction "已记录固定选择，请登录对应账号后重试下载"
            var missing = 0
            for ((i, image) in target.members.values.withIndex()) {
                if (!ensureLocal(target, image, token, snapshot)) missing++
                AppMessageBus.showProgress("正在固定到本机…", (i + 1f) / target.members.size, opToken)
            }
            if (missing == 0) "已固定到本机" else "已记录固定选择，还有 $missing 项待下载"
        }
    }

    /** 位置只用来查找候选。必须核验同一账号的本机文件身份、内容和远端版本。 */
    private fun localReplica(target: CloudMemberScope, image: CachedCloudImage): File? {
        val account = target.accountId
        val drive = target.driveId
        val id = CloudAlbumBindings.lookup(account, drive)?.localAlbumId ?: return null
        val original = LocalAlbumKey.directory(id) ?: return null
        val access = AlbumFileAccess(original)
        val location = ConfigManager.readMediaSyncState(account).downloadedLocations[image.remoteId]
        val candidates = linkedSetOf<File>()
        if (location != null) {
            val uri = Uri.parse(location)
            val path = if (uri.scheme == "file") uri.path else CloudTagLinker.pathKeyOf(context, location)
            if (path != null && path.startsWith("/")) candidates.add(File(path))
        }
        val hidden = SecureModeManager.resolvePrivateAlbumDir(context, id)
        for (name in candidates.map { it.name } + image.name) {
            if (CloudMemberScope.mediaName(name)) {
                candidates.add(File(original, name))
                candidates.add(File(hidden, name))
            }
        }
        return candidates.firstOrNull { file ->
            access.owns(context, file) && CloudReplicaVersions.matches(account, drive, image.remoteId, image.eTag, file)
        }
    }

    private suspend fun ensureLocal(
        target: CloudMemberScope, image: CachedCloudImage, token: String, snapshot: Long
    ): Boolean {
        if (!target.stillBound() || !CloudTransferGuard.isCurrent(target.accountId, image.remoteId, snapshot)) return false
        if (localReplica(target, image) != null) return true
        if (CloudRemovalLedger.isDeleting(target.accountId, target.driveId, image.remoteId)) return false
        val result = CloudMediaDownloadCore.downloadCached(
            context, token, target.accountId, target.album, image,
            CloudMediaDownloadCore.DownloadPolicy.UNIQUE_NAME, snapshot
        )
        return result !is CloudMediaDownloadCore.Result.Failed && target.stillBound() && localReplica(target, image) != null
    }

    fun releaseImages(images: List<ImageItem>, onDone: () -> Unit) {
        release(null, images.filterNot { it.isCloudOnly }, "release:${System.nanoTime()}", onDone)
    }

    fun releaseSpace(album: Album, localImages: List<ImageItem>, chainToken: String? = null, onDone: () -> Unit) {
        release(album, localImages.filterNot { it.isCloudOnly }, chainToken, onDone)
    }

    private fun release(album: Album?, images: List<ImageItem>, token: String?, onDone: () -> Unit) {
        val snapshot = CloudTransferGuard.snapshot()
        launchAction(token, "正在核对云端副本…", onDone) {
            val bindings = CloudAlbumBindings.snapshots()
            val files = images.associateWith { FileOperationManager.snapshotForDeletion(context, it) }
            var removed = 0
            var processed = 0
            for ((id, group) in images.groupBy { it.albumId }) {
                val target = CloudMemberScope.capture(id, album?.cloudDriveId, bindings) ?: continue
                if (album != null && album.id != target.binding.albumId && album.id != target.binding.cloudAlbumId) continue
                val start = removed
                for (image in group) {
                    val selected = files[image]
                    if (selected != null && safely(false) { releaseOne(target, selected, snapshot) }) removed++
                    processed++
                    AppMessageBus.showProgress("正在释放本机空间…", processed.toFloat() / images.size, token)
                }
                if (album != null && removed - start == images.size && !recordIntent(target, STATE_RELEASED)) {
                    return@launchAction "已释放 $removed 项，相册的释放选择未保存，请重试"
                }
            }
            when {
                images.isEmpty() -> "没有可释放的本机文件"
                removed == images.size -> "已释放 $removed 项，云端保留"
                else -> "已释放 $removed 项，${images.size - removed} 项未确认云端副本，已保留在本机"
            }
        }
    }

    private suspend fun releaseOne(
        target: CloudMemberScope, selected: FileOperationManager.DeleteSnapshot, snapshot: Long
    ): Boolean {
        val account = target.accountId
        val drive = target.driveId
        val file = selected.file
        val image = selected.image
        if (selected.version.key == null || !target.stillBound() || target.binding.localAlbumId != image.albumId ||
            !CloudMemberScope.mediaName(file.name) || CloudRemovalLedger.blocksUpload(account, drive, file)) return false
        val known = CloudReplicaVersions.remoteIdFor(account, drive, file)
        if (image.remoteId != null && image.remoteId != known) return false
        val remote = known ?: uploadMissing(target, selected) ?: return false
        if (!CloudTransferGuard.isCurrent(account, remote, snapshot) ||
            CloudRemovalLedger.isDeleting(account, drive, remote)) return false
        val latest = (client(target).itemById(remote) as? CloudDriveResult.Ok)?.value ?: return false
        val verified = CloudReplicaVersions.matches(account, drive, remote, latest.versionKey(), file)
        if (!canRelease(drive, remote, latest, verified) || !target.stillBound()) return false
        CloudTagLinker.linkByPathKeys(context, mapOf(file.path to remote), tagRepo, account)
        val stillLive = (client(target).itemById(remote) as? CloudDriveResult.Ok)?.value ?: return false
        if (!canRelease(drive, remote, stillLive, latest.versionKey() == stillLive.versionKey())) return false
        val removed = SecureModeManager.withAlbumLock(image.albumId) {
            CloudTransferGuard.commit(account, remote, snapshot) {
                if (!target.stillBound() || !selected.album.owns(context, file) ||
                    com.example.yumoflatimagemanager.media.LocalFileVersion.read(file) != selected.version ||
                    !CloudReplicaVersions.sameFile(account, drive, remote, file) ||
                    !CloudRemovalLedger.release(account, drive, remote)) return@commit false
                CloudTransferGuard.invalidate(account, listOf(remote))
                if (!file.delete()) {
                    CloudRemovalLedger.clearRelease(account, drive, remote)
                    return@commit false
                }
                ConfigManager.updateMediaSyncState(account) { state ->
                    state.downloadedIds.remove(remote)
                    state.downloadedLocations.remove(remote)
                }
                true
            } == true
        }
        if (removed) runCatching { MediaScannerConnection.scanFile(context, arrayOf(file.path), null, null) }
        return removed
    }

    private suspend fun uploadMissing(
        target: CloudMemberScope, selected: FileOperationManager.DeleteSnapshot
    ): String? {
        val account = target.accountId
        val drive = target.driveId
        val file = selected.file
        val image = selected.image
        // 旧落点缺乏版本证据，先保留。即便远端同名也不授权覆盖。
        val state = ConfigManager.readMediaSyncState(account)
        if (state.downloadedLocations.any { (id, location) ->
                id in target.members && CloudTagLinker.pathKeyOf(context, location) == file.path
            }) return null
        MediaUploadGate.acquire()
        try {
            CloudReplicaVersions.remoteIdFor(account, drive, file)?.let { return it }
            if (!target.stillBound() || CloudRemovalLedger.blocksUpload(account, drive, file)) return null
            val check = FileOperationManager.snapshotForDeletion(context, image) ?: return null
            if (check.version != selected.version || check.file != file) return null
            return BoundCloudUpload.send(context, client(target), target.binding, image, CloudTransferGuard.snapshot())?.id
        } finally {
            MediaUploadGate.release()
        }
    }

    /** 设置页取消接入。补齐本机失败时不会发出任何删除请求。 */
    fun deleteCloudAlbum(album: Album, onDone: () -> Unit, opToken: String? = null) {
        launchAction(opToken, "正在核对并补齐本机副本…", onDone) {
            if (deleteCloudAlbumAwait(album)) "已取消接入，完整副本保留在本机"
            else "取消接入未完成，请核对本机和云端副本后重试"
        }
    }

    suspend fun deleteCloudAlbumAwait(album: Album): Boolean = withContext(Dispatchers.IO) {
        val target = CloudMemberScope.capture(album.id, album.cloudDriveId) ?: return@withContext false
        detachAwait(target)
    }

    internal suspend fun detachAwait(target: CloudMemberScope): Boolean = safely(false) {
        remove(target, detach = true, wholeAlbum = true)
    }

    /** 两端都删。只允许传入确认框展示前已冻结的版本清单。 */
    suspend fun deleteAlbumMembersAwait(target: CloudMemberScope): Boolean = safely(false) {
        remove(target, detach = false, wholeAlbum = true)
    }

    private suspend fun remove(target: CloudMemberScope, detach: Boolean, wholeAlbum: Boolean): Boolean {
        if (!target.stillBound()) return false
        val account = target.accountId
        val drive = target.driveId
        val client = client(target)
        if (!detach && !target.markDeleting()) return false
        val snapshot = CloudTransferGuard.snapshot()
        val live = (client.listMembers(drive) as? CloudDriveResult.Ok)?.value ?: return false
        val restore: (suspend (CachedCloudImage) -> Boolean)? = if (detach) {
            val token = CloudTokenSource.accessTokenOrNull(account) ?: return false
            val check: suspend (CachedCloudImage) -> Boolean = { ensureLocal(target, it, token, snapshot) }
            check
        } else null
        var marked = !detach
        val success = removeConfirmedMembers(target, live, restore, canRemove = { image ->
            target.stillBound() && (!detach || (localReplica(target, image) != null &&
                (marked || CloudTransferGuard.isCurrent(account, image.remoteId, snapshot))))
        }, remove = { image ->
            if (!marked) marked = target.markDeleting(requiresLocal = true)
            marked && deleteVersion(target, client, image, detach)
        })
        if (!success || !wholeAlbum) return success
        // 不删目录壳。若处理中新增了媒体，保留其关联并提示再次确认。
        val remaining = (client.listMembers(drive) as? CloudDriveResult.Ok)?.value ?: return false
        if (remaining.any { it.isMediaFile() } || !target.stillBound()) return false
        if (!CloudAlbumBindings.detach(account, drive)) return false
        return ConfigManager.updateMediaSyncState(account) { state ->
            state.albums.remove(drive)
            state.localCloudState.remove(target.binding.cloudAlbumId)
            state.pendingAttach.remove(target.binding.albumId)
            state.pendingRenames.remove(drive)
        }
    }

    private suspend fun deleteVersion(
        target: CloudMemberScope, client: CloudDriveClient, image: CachedCloudImage, requireLocal: Boolean
    ): Boolean {
        val account = target.accountId
        val drive = target.driveId
        val id = image.remoteId
        val item = (client.itemById(id) as? CloudDriveResult.Ok)?.value ?: return false
        if (!target.accepts(item) || item.id != id || !target.stillBound()) return false
        if (requireLocal && localReplica(target, image) == null) return false
        val result = client.deleteVersion(id, image.eTag)
        // 网络错误可能发生在服务端生效之后。只采信针对原 ID 的明确不存在。
        if (result !is CloudDriveResult.Ok) {
            val check = client.itemById(id)
            if (check !is CloudDriveResult.Err || check.error !is CloudDriveError.NotFound) return false
        }
        return finishDeleted(target, image)
    }

    /** 同步时只重试已明确删除的版本。单纯缺页、目录改名和条件冲突都保持待处理。 */
    internal suspend fun retryPendingDeletes(): Int {
        val pending = CloudRemovalLedger.pending()
        for (entry in pending) {
            if (entry.requiresLocal) continue
            safely(false) {
                val binding = CloudAlbumBindings.lookup(entry.account, entry.drive) ?: return@safely false
                val target = CloudMemberScope.retry(binding, entry.remote, entry.version)
                if (!target.stillBound()) return@safely false
                val client = client(target)
                val image = target.members.getValue(entry.remote)
                if (CloudRemovalLedger.pendingVersion(entry.account, entry.drive, entry.remote) != entry.version) {
                    return@safely false
                }
                CloudTransferGuard.invalidate(entry.account, listOf(entry.remote))
                val item = client.itemById(entry.remote)
                when {
                    item is CloudDriveResult.Err && item.error is CloudDriveError.NotFound ->
                        finishDeleted(target, image)
                    item is CloudDriveResult.Ok && item.value.id == entry.remote && target.accepts(item.value) ->
                        deleteVersion(target, client, image, requireLocal = false)
                    else -> false
                }
            }
        }
        return CloudRemovalLedger.pending().size
    }

    private suspend fun finishDeleted(target: CloudMemberScope, image: CachedCloudImage): Boolean {
        val account = target.accountId
        val drive = target.driveId
        val id = image.remoteId
        if (!target.stillBound() || !CloudRemovalLedger.confirmDeleted(account, drive, id, image.eTag)) return false
        ConfigManager.updateMediaSyncState(account) { state ->
            state.albums[drive]?.images?.removeAll { it.remoteId == id && it.eTag == image.eTag }
            state.downloadedLocations.remove(id)
            state.downloadedIds.remove(id)
        }
        runCatching {
            com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapSyncRegistry
                .forAccount(context, account)?.let { it.markDeleted(id); it.scheduleFlush() }
        }
        withContext(Dispatchers.Main) { mediaContentManager.removeCloudImage(id, target.binding.albumId) }
        return true
    }

    /** 兼容旧调用：必须传入独立相册 ID 及云文件 ID，拒绝按名称推断。 */
    @Suppress("UNUSED_PARAMETER")
    suspend fun deleteCloudCounterparts(albumName: String, names: Set<String>, remoteIds: Set<String> = emptySet()) {
        val target = CloudMemberScope.capture(albumName)?.subset(remoteIds)
        if (target == null || remoteIds.isEmpty() || !remove(target, detach = false, wholeAlbum = false)) {
            AppMessageBus.show("未确认云端文件身份，云端删除待处理")
        }
    }

    suspend fun deleteCloudFilesForImages(images: List<ImageItem>) {
        prepareCloudDelete(images).invoke()
    }

    /** 仅捕获身份，撤销窗口结束前既不记录删除意图也不发送请求。 */
    fun prepareCloudDelete(images: List<ImageItem>): suspend () -> Unit {
        val plans = mutableListOf<Pair<CloudMemberScope, Set<String>>>()
        val bindings = CloudAlbumBindings.snapshots()
        for ((albumId, group) in images.groupBy { it.albumId }) {
            val target = CloudMemberScope.capture(albumId, snapshots = bindings)
            if (target == null) {
                if (group.any { it.isCloudOnly || it.remoteId != null } || CloudAlbumBindings.find(albumId) != null) {
                    throw IOException("无法核对云端相册，删除待处理")
                }
                continue
            }
            val ids = linkedSetOf<String>()
            val files = linkedSetOf<String>()
            for (image in group) {
                if (image.isCloudOnly) {
                    ids.add(image.remoteId ?: throw IOException("未确认云端文件身份"))
                    continue
                }
                val file = FileOperationManager.snapshotForDeletion(context, image)?.file
                    ?: throw IOException("无法核对本机文件，删除待处理")
                files.add(CloudRemovalLedger.fileIdentity(file) ?: throw IOException("文件缺少稳定身份"))
                val id = CloudReplicaVersions.remoteIdFor(target.accountId, target.driveId, file)
                if (image.remoteId != null && image.remoteId != id) throw IOException("文件版本已改变")
                if (id != null) {
                    val version = target.members[id]?.eTag ?: throw IOException("云端版本待核对")
                    if (!CloudReplicaVersions.matches(target.accountId, target.driveId, id, version, file)) {
                        throw IOException("本机或云端版本已改变，删除待处理")
                    }
                    ids.add(id)
                }
            }
            val selected = target.subset(ids) ?: throw IOException("无法核对成员，删除待处理")
            plans.add(selected to files)
        }
        return {
            for ((target, files) in plans) {
                if (!target.markDeleting(files)) throw IOException("删除范围有变化，请核对后重试")
            }
            for ((target, _) in plans) {
                if (target.members.isNotEmpty() && !remove(target, detach = false, wholeAlbum = false)) {
                    throw IOException("云端删除待处理，未继续删除本机文件，请刷新后重试")
                }
            }
        }
    }

    suspend fun renameCloudAlbumAwait(album: Album, newName: String): Boolean = withContext(Dispatchers.IO) {
        val target = CloudMemberScope.capture(album.id, album.cloudDriveId) ?: return@withContext false
        if (!target.stillBound()) return@withContext false
        val renamed = (client(target).rename(target.driveId, newName) as? CloudDriveResult.Ok)?.value
            ?: return@withContext false
        if (renamed.id != target.driveId || !renamed.isFolder || !target.stillBound()) return@withContext false
        ConfigManager.updateMediaSyncState(target.accountId) { state ->
            state.albums[target.driveId]?.name = renamed.name
            state.pendingRenames.remove(target.driveId)
        }
    }
}
