package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.auth.CloudTokenSource
import com.example.yumoflatimagemanager.data.CloudAlbumBinding
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.CloudMediaSyncConfig
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapUploadRecorder
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.media.MediaManager
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.sync.SyncConcurrency
import com.example.yumoflatimagemanager.sync.forEachConcurrent
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** 只遍历已确认的云相册。显示名不参与本机关联，也不会触发本机改名或删除。 */
class MediaSyncReconciler(
    private val context: Context,
    @Suppress("unused") private val mediaContentManager: MediaContentManager?
) {
    suspend fun runOnce(
        allLocalImages: List<ImageItem>,
        config: CloudMediaSyncConfig = ConfigManager.readCloudMediaSyncConfig(),
        accountId: String? = null
    ): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val snapshot = CloudTransferGuard.snapshot()
        if (!config.enabled) return@withContext 0 to 0
        val account = accountId ?: CloudAccountRouting.defaultOneDriveAccountId(context) ?: return@withContext 0 to 0
        val token = CloudTokenSource.accessTokenOrNull(account) ?: return@withContext 0 to 0
        if (!MediaUploadGate.tryAcquire()) return@withContext 0 to 0
        try {
            if (!MediaCloudInventory.refresh(context, account)) return@withContext 0 to 0
            val state = ConfigManager.readMediaSyncState(account)
            val client = CloudDriveClients.forAccount(account, context)
            val uploaded = AtomicInteger()
            val downloaded = AtomicInteger()
            val conflicts = AtomicInteger()
            val local = allLocalImages.filterNot { it.isCloudOnly }.groupBy { it.albumId }
            val locations = state.downloadedLocations.entries.groupBy { CloudTagLinker.pathKeyOf(context, it.value) }
            val bindings = CloudAlbumBindings.all().filter { it.accountId == account }.associateBy { it.driveId }
            for ((drive, album) in state.albums) {
                val binding = bindings[drive] ?: continue
                if (drive.isBlank() || album.cloudDriveId != drive || binding.albumId in state.pendingAttach ||
                    binding.cloudAlbumId in state.pendingAttach || album.name in state.pendingAttach) continue
                val intent = state.localCloudState[binding.cloudAlbumId] ?: state.localCloudState["cloud_$drive"]
                val released = intent == MediaCloudActions.STATE_RELEASED
                val pinned = intent == MediaCloudActions.STATE_PINNED
                // 仅设为私密不会触发首次下载。未绑定目录时绝不能按同名选本机照片。
                if (binding.localAlbumId == null && !pinned && !config.autoDownloadCloudOnly) continue
                val files = localFiles(binding, local[binding.albumId].orEmpty()) ?: continue
                val localGroups = files.images.groupBy { it.name.orEmpty() }
                val remoteGroups = album.images.groupBy { it.name }
                val ambiguous = localGroups.filterValues { it.size > 1 }.keys +
                    remoteGroups.filterValues { it.size > 1 }.keys
                val remote = remoteGroups.mapValues { it.value.first() }
                val entries = CloudReplicaVersions.forAlbum(account, drive)
                val byName = localGroups.mapValues { it.value.first() }
                val ids = mutableMapOf<String, String>()
                val blockedNames = ambiguous.toMutableSet()
                val remoteIds = remote.values.map { it.remoteId }.toSet()
                for ((name, item) in byName) {
                    val path = CloudTagLinker.pathKeyOf(context, item.uri.toString())
                    val file = File(path)
                    val key = CloudRemovalLedger.fileIdentity(file)
                    val registered = key?.let { entries[it] }
                    // 旧落点表的路径只能阻止误传，不足以授权覆盖或跟删。
                    val prior = locations[path]?.singleOrNull()?.key ?: item.remoteId
                    val known = registered ?: prior
                    if (known != null) ids[name] = known
                    if (key == null || name.isBlank() || !CloudMemberScope.mediaName(name) ||
                        CloudRemovalLedger.blocksUpload(account, drive, file)) {
                        blockedNames.add(name)
                    } else if (known != null && (known !in remoteIds || registered == null) ||
                        remote[name]?.remoteId?.let { it != registered } == true) {
                        blockedNames.add(name)
                        conflicts.incrementAndGet()
                    }
                }
                val blockedIds = remoteIds.filterTo(mutableSetOf()) { id ->
                    CloudRemovalLedger.blocksDownload(account, drive, id) ||
                        !CloudTransferGuard.isCurrent(account, id, snapshot)
                }
                val plan = MediaSyncPlanner.plan(
                    local = byName.mapValues { it.value.captureTime }, remote = remote,
                    albumReleased = released, autoDownloadCloudOnly = pinned || config.autoDownloadCloudOnly,
                    localRemoteIds = ids, localOnDiskNames = files.names,
                    tombstonedNames = MediaDeletionTomb.keysForAlbum(state.deletedMedia, binding.cloudAlbumId),
                    blockedIds = blockedIds, ambiguousNames = blockedNames
                )
                plan.forEachConcurrent(SyncConcurrency.RECONCILE) { action ->
                    when (action) {
                        is MediaSyncPlanner.Plan.Upload -> {
                            val item = byName.getValue(action.name)
                            val sent = BoundCloudUpload.send(context, client, binding, item, snapshot)
                            if (sent != null) {
                                uploaded.incrementAndGet()
                                CloudHashMapUploadRecorder.enqueueFileHash(context, account, sent.id, sent.file)
                            } else conflicts.incrementAndGet()
                        }
                        is MediaSyncPlanner.Plan.Download -> {
                            val result = CloudMediaDownloadCore.downloadCached(
                                context, token, account, album, remote.getValue(action.name),
                                CloudMediaDownloadCore.DownloadPolicy.SKIP_IF_EXISTS, snapshot, automatic = true
                            )
                            if (result is CloudMediaDownloadCore.Result.Ok) downloaded.incrementAndGet()
                            if (result is CloudMediaDownloadCore.Result.Failed) conflicts.incrementAndGet()
                        }
                        is MediaSyncPlanner.Plan.DeleteLocal, is MediaSyncPlanner.Plan.DeleteRemote -> Unit
                    }
                }
            }
            if (conflicts.get() > 0) {
                Log.w("MediaSyncReconciler", "${conflicts.get()} 项待核对")
                AppMessageBus.show("${conflicts.get()} 项未能确认副本或位置，已暂停同步并保留本机文件")
            }
            if (uploaded.get() > 0) MediaCloudInventory.refresh(context, account)
            uploaded.get() to downloaded.get()
        } finally {
            MediaUploadGate.release()
        }
    }

    private data class LocalFiles(val images: List<ImageItem>, val names: Set<String>)

    private fun localFiles(binding: CloudAlbumBinding, visible: List<ImageItem>): LocalFiles? {
        val id = binding.localAlbumId ?: return LocalFiles(emptyList(), emptySet())
        if (SecureModeManager.isTransitioning(id)) return null
        val original = SecureModeManager.publicAlbumDir(context, id) ?: return null
        val hidden = SecureModeManager.resolvePrivateAlbumDir(context, id)
        val owned = SecureModeManager.isAlbumPrivate(context, id) && hidden.isDirectory
        val privateItems = if (owned) MediaManager.loadImagesFromPrivateFolder(context, hidden.path, id)
            else emptyList()
        val names = buildSet {
            addAll(original.list().orEmpty())
            if (owned) addAll(hidden.list().orEmpty())
        }
        return LocalFiles((visible + privateItems).distinctBy { it.uri }, names)
    }
}
