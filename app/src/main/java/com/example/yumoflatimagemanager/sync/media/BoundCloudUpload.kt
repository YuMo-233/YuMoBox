package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.CloudAlbumBinding
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.media.FileOperationManager
import com.example.yumoflatimagemanager.secure.SecureModeManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** 上传前冻结源版本，网络只读取应用缓存。源随安全模式改名后仍须是同一文件。 */
internal object BoundCloudUpload {
    data class Receipt(val id: String, val file: File, val timePatched: Boolean)
    private const val TAG = "BoundCloudUpload"

    suspend fun send(
        context: Context, client: CloudDriveClient, binding: CloudAlbumBinding, image: ImageItem, snapshot: Long
    ): Receipt? {
        val albumId = binding.localAlbumId ?: return null
        val name = image.name ?: return null
        if (image.isCloudOnly || image.albumId != albumId || !CloudMemberScope.mediaName(name)) return null
        val account = binding.accountId
        val drive = binding.driveId
        val source = SecureModeManager.withAlbumLock(albumId) {
            FileOperationManager.snapshotForDeletion(context, image)
        } ?: return null
        val identity = CloudRemovalLedger.fileIdentity(source.file) ?: return null
        fun currentFile(): File? {
            if (CloudAlbumBindings.find(albumId) != binding) return null
            val public = source.album.publicDir
            val hidden = SecureModeManager.resolvePrivateAlbumDir(context, albumId)
            return listOf(File(public, name), File(hidden, name)).distinct().singleOrNull { candidate ->
                source.album.owns(context, candidate) && CloudRemovalLedger.fileIdentity(candidate) == identity &&
                    !CloudRemovalLedger.blocksUpload(account, drive, candidate)
            }
        }
        return try {
            CloudMediaDownloadCore.withTemporaryFile(context.cacheDir, name) transfer@{ temp ->
                val before = currentFile() ?: return@transfer null
                if (CloudReplicaVersions.remoteIdFor(account, drive, before) != null) return@transfer null
                before.inputStream().use { input -> temp.outputStream().use { input.copyTo(it) } }
                val digest = CloudReplicaVersions.digest(temp)
                if (temp.length() != source.version.size || currentFile() == null) return@transfer null
                currentCoroutineContext().ensureActive()
                val up = client.uploadIntoFolder(drive, name, temp)
                if (up !is CloudDriveResult.Ok) return@transfer null
                val id = up.value.id
                if (id.isBlank() || up.value.parentId != drive || up.value.name != name) return@transfer null
                fun deleted(version: String): Boolean {
                    if (!CloudRemovalLedger.wasLocalDeleteRequested(account, drive, identity)) return false
                    // 请求已真正落到云端。只记录这次响应的 ID 和版本，重试不能顺手删同名新图。
                    CloudRemovalLedger.requestDelete(account, drive, mapOf(id to version))
                    CloudTransferGuard.invalidate(account, listOf(id))
                    return true
                }
                fun valid() = CloudTransferGuard.isCurrent(account, id, snapshot) &&
                    !CloudRemovalLedger.isDeleting(account, drive, id)
                val uploadedVersion = up.value.versionKey()
                if (deleted(uploadedVersion) || !valid() || currentFile() == null) return@transfer null
                val created = image.captureTime.takeIf { it > 0 }
                val modified = image.modifyTime.takeIf { it > 0 }
                val needTime = created != null || modified != null
                val timeResult = if (needTime && uploadedVersion.isNotBlank()) {
                    client.patchUploadedTime(id, uploadedVersion, created, modified)
                } else null
                val patched = !needTime || timeResult is CloudDriveResult.Ok
                val confirmed = (timeResult as? CloudDriveResult.Ok)?.value ?: up.value
                if (confirmed.id != id || confirmed.versionKey().isBlank() || deleted(confirmed.versionKey())) {
                    return@transfer null
                }
                // 时间回写会改变 eTag。即便大小相同，也不能把其后发生的修改误认作已上传版本。
                val latest = (client.itemById(id) as? CloudDriveResult.Ok)?.value ?: return@transfer null
                if (deleted(confirmed.versionKey()) || confirmed.versionKey() != latest.versionKey() ||
                    !sameUpload(up.value, latest, drive, temp.length())) return@transfer null
                val actual = currentFile() ?: return@transfer null
                if (digest != CloudReplicaVersions.digest(actual)) return@transfer null
                val job = currentCoroutineContext()
                SecureModeManager.withAlbumLock(albumId) {
                    CloudTransferGuard.commit(account, id, snapshot) commit@{
                        if (deleted(confirmed.versionKey())) return@commit null
                        job.ensureActive()
                        val file = currentFile() ?: return@commit null
                        if (!valid() || !CloudReplicaVersions.record(account, drive, id, latest.versionKey(), file, digest) ||
                            !CloudTagLinker.recordLocation(account, id, file)) return@commit null
                        Receipt(id, file, patched)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "上传未完成，等待核对 $account/$drive", e)
            null
        }
    }

    internal fun sameUpload(sent: CloudDriveItem, latest: CloudDriveItem, drive: String, size: Long): Boolean =
        !latest.deleted && !latest.isFolder && sent.id.isNotBlank() && latest.id == sent.id &&
            latest.parentId == drive && sent.parentId == drive && latest.name == sent.name &&
            latest.sizeBytes == size && size > 0 && latest.versionKey().isNotBlank() &&
            (sent.contentHash == null || sent.contentHash == latest.contentHash)
}
