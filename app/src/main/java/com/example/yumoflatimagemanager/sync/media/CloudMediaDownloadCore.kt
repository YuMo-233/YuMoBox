package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapUploadRecorder
import com.example.yumoflatimagemanager.graph.DriveItemDto
import com.example.yumoflatimagemanager.media.LocalAlbumKey
import com.example.yumoflatimagemanager.media.MediaStoreTimeWriter
import com.example.yumoflatimagemanager.media.TimeMetadataUpdater
import com.example.yumoflatimagemanager.secure.SecureModeManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

/** 路径片段只可指向本层媒体，不能写入隐藏标记、父目录或子目录。 */
internal fun isSafeCloudComponent(name: String): Boolean =
    name.isNotBlank() && !name.startsWith('.') && name.none { it.isISOControl() || it == '/' || it == '\\' }

/** 下载在独立缓存中完成。位置、命名及归属只在最后一次短锁中确定。 */
object CloudMediaDownloadCore {
    private const val TAG = "CloudMediaDownloadCore"

    enum class DownloadPolicy { UNIQUE_NAME, SKIP_IF_EXISTS }

    sealed class Result {
        data class Ok(val sink: File) : Result()
        data class Skipped(val sink: File) : Result()
        data class Failed(val code: Int, val message: String) : Result()
    }

    /** 纯云首次落地只为已知账号和目录分配新位置，之后始终沿用本机绑定。 */
    fun bindLocalAlbum(context: Context, accountId: String, album: CachedCloudAlbum): String? {
        val drive = album.cloudDriveId
        val before = CloudAlbumBindings.lookup(accountId, drive) ?: return null
        before.localAlbumId?.let { return it }
        if (!isSafeCloudComponent(album.name)) return null
        return SecureModeManager.withAlbumLock(before.cloudAlbumId) {
            val now = CloudAlbumBindings.lookup(accountId, drive) ?: return@withAlbumLock null
            if (now.cloudAlbumId != before.cloudAlbumId) return@withAlbumLock null
            now.localAlbumId?.let { return@withAlbumLock it }
            val dir = SecureModeManager.preparePublicAlbumDir(context, now.cloudAlbumId, album.name)
            val id = LocalAlbumKey.idFor(dir)
            if (CloudAlbumBindings.bind(accountId, drive, id)) id else null
        }
    }

    fun albumDir(context: Context, albumName: String): Pair<File, Boolean> {
        val hidden = SecureModeManager.shouldHide(context, albumName)
        val dir = if (hidden) SecureModeManager.ensurePrivateAlbumDir(context, albumName)
            else SecureModeManager.publicAlbumDir(context, albumName) ?: throw IOException("本机目录尚未确认")
        return dir to hidden
    }

    /**
     * 由云端条目构造"时间保真 hint"（拍摄时间 createdDateTime + 修改时间 lastModifiedDateTime）。
     * 与各下载入口此前的内联构造口径一致（见 ADR 0031 时间保真）。
     */
    fun hintOf(dto: DriveItemDto): TimeMetadataUpdater.CloudTimeHint {
        val captureMillis = MediaCloudScanner.captureMillisOf(dto)
        val captureTrusted = dto.fileSystemInfo?.createdDateTime?.let {
            runCatching { java.time.Instant.parse(it) }.isSuccess
        } == true
        return TimeMetadataUpdater.CloudTimeHint(
            takenMillis = captureMillis,
            takenTrusted = captureTrusted,
            modifiedMillis = MediaCloudScanner.lastModifiedMillisOf(dto),
            isVideo = dto.file?.mimeType?.startsWith("video/") == true
        )
    }

    /**
     * 由缓存清单条目构造 hint（与 [hintOf] 同口径，只是数据来源换成 `media_sync_state.json`）。
     * 按需下载不再列云端目录，时间线索从缓存清单取（见 [CloudDownloadPlan]）。
     */
    fun hintOf(cached: CachedCloudImage): TimeMetadataUpdater.CloudTimeHint =
        TimeMetadataUpdater.CloudTimeHint(
            takenMillis = cached.captureMillis,
            takenTrusted = cached.captureTrusted,
            modifiedMillis = cached.lastModifiedMillis,
            isVideo = cached.isVideo
        )

    /**
     * 由云图占位条目构造 hint：缓存清单里查不到同 id 条目时用它（`takenTrusted` 只能保守取 false——
     * 占位时间绝不可写进 EXIF，见 [TimeMetadataUpdater.finalizeDownloadedTime]）。
     */
    fun hintOf(item: ImageItem): TimeMetadataUpdater.CloudTimeHint =
        TimeMetadataUpdater.CloudTimeHint(
            takenMillis = item.captureTime,
            takenTrusted = false,
            modifiedMillis = item.modifyTime,
            isVideo = item.isVideo
        )

    /** 保留原入口，传入的旧目录只作兼容，绝不据此写回过时位置。 */
    @Suppress("UNUSED_PARAMETER")
    suspend fun downloadOne(
        context: Context, token: String, remoteId: String, dir: File, fileName: String,
        hint: TimeMetadataUpdater.CloudTimeHint, dirIsPrivate: Boolean, policy: DownloadPolicy,
        accountId: String? = null,
        clientFactory: (CloudProvider, String) -> CloudDriveClient = { provider, id -> CloudDriveClients.forProvider(provider, id) }
    ): Result {
        val snapshot = CloudTransferGuard.snapshot()
        val match = CloudAlbumBindings.snapshots().entries.singleOrNull { (binding, album) ->
            (accountId == null || binding.accountId == accountId) && album.images.any { it.remoteId == remoteId }
        } ?: return stale()
        val image = match.value.images.singleOrNull { it.remoteId == remoteId } ?: return stale()
        return downloadCached(context, token, match.key.accountId, match.value, image, policy, snapshot,
            clientFactory = clientFactory)
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun downloadCached(
        context: Context, token: String, accountId: String?, album: CachedCloudAlbum, image: CachedCloudImage,
        policy: DownloadPolicy, snapshot: Long, automatic: Boolean = false,
        clientFactory: (CloudProvider, String) -> CloudDriveClient = { provider, id -> CloudDriveClients.forProvider(provider, id) }
    ): Result {
        val account = accountId ?: return stale()
        val remote = image.remoteId
        val drive = album.cloudDriveId
        if (remote.isBlank() || drive.isBlank() || !CloudMemberScope.mediaName(image.name)) return stale()
        fun blocked() = !CloudTransferGuard.isCurrent(account, remote, snapshot) ||
            if (automatic) CloudRemovalLedger.blocksDownload(account, drive, remote)
            else CloudRemovalLedger.isDeleting(account, drive, remote)
        return try {
            if (blocked()) return stale()
            val provider = CloudAccountRouting.providerOf(account, context) ?: return stale()
            val binding = CloudAlbumBindings.lookup(account, drive) ?: return stale()
            val albumId = bindLocalAlbum(context, account, album) ?: return stale()
            val original = SecureModeManager.publicAlbumDir(context, albumId) ?: return stale()
            val client = clientFactory(provider, account)
            if (client.provider != provider) return stale()
            val version = image.eTag.takeIf { it.isNotBlank() && it != "*" }
                ?: verifiedVersion(client, drive, image) ?: return stale()
            val hint = hintOf(image)
            withTemporaryFile(cacheFor(context, original), image.name) { temp ->
                when (val result = client.downloadFile(remote, temp)) {
                    is CloudDriveResult.Err -> return@withTemporaryFile Result.Failed(
                        result.error.httpCode(), result.error.describe()
                    )
                    is CloudDriveResult.Ok -> Unit
                }
                if (blocked() || !temp.isFile || temp.length() == 0L ||
                    (image.size > 0 && temp.length() != image.size)) return@withTemporaryFile stale()
                // 临时文件保留扩展名，便于 EXIF 校时。视频的图库时间只在公开落位后写入。
                TimeMetadataUpdater.finalizeDownloadedTime(context, temp, hint.copy(isVideo = false))
                val digest = CloudReplicaVersions.digest(temp)
                if (verifiedVersion(client, drive, image) != version) return@withTemporaryFile stale()
                val coroutine = currentCoroutineContext()
                val result = SecureModeManager.withAlbumLock(albumId) {
                    CloudTransferGuard.commit(account, remote, snapshot) commit@{
                        coroutine.ensureActive()
                        val now = CloudAlbumBindings.lookup(account, drive)
                        if (now?.localAlbumId != albumId || now.cloudAlbumId != binding.cloudAlbumId || blocked()) {
                            return@commit stale()
                        }
                        val state = ConfigManager.readMediaSyncState(account)
                        val current = state.albums[drive]?.images?.singleOrNull { it.remoteId == remote }
                        if (current != image || (automatic &&
                                state.localCloudState[now.cloudAlbumId] == MediaCloudActions.STATE_RELEASED)) {
                            return@commit stale()
                        }
                        val (dir, hidden) = albumDir(context, albumId)
                        if (!dir.isDirectory && (!dir.mkdir() || dir.canonicalFile != dir)) return@commit stale()
                        val old = state.downloadedLocations[remote]?.let { File(CloudTagLinker.pathKeyOf(context, it)) }
                        if (old != null && old.parentFile == dir && CloudReplicaVersions.sameFile(account, drive, remote, old)) {
                            return@commit Result.Skipped(old)
                        }
                        val sink = resolveSink(dir, image.name, policy)
                        if (Files.exists(sink.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                            // 同名不能授权认领，包含零字节、目录和符号链接。
                            return@commit Result.Failed(409, "目标已被其他文件占用")
                        }
                        if (blocked() || SecureModeManager.shouldHide(context, albumId) != hidden) return@commit stale()
                        publish(temp, sink)
                        TimeMetadataUpdater.syncPrivateCacheIfNeeded(sink, hidden, hint)
                        if (!CloudReplicaVersions.record(account, drive, remote, version, sink, digest) ||
                            !CloudTagLinker.recordLocation(account, remote, sink) ||
                            (!automatic && !CloudRemovalLedger.clearRelease(account, drive, remote))) {
                            return@commit Result.Failed(0, "已落盘，关联待核对")
                        }
                        Result.Ok(sink)
                    } ?: stale()
                }
                if (result is Result.Ok) {
                    val sink = result.sink
                    if (sink.parentFile == original && !SecureModeManager.shouldHide(context, albumId)) {
                        if (hint.isVideo && hint.takenTrusted) {
                            MediaStoreTimeWriter.writeDateTaken(context, sink, hint.takenMillis, true)
                        } else {
                            android.media.MediaScannerConnection.scanFile(context, arrayOf(sink.path), null, null)
                        }
                    }
                    if (!blocked() && CloudReplicaVersions.sameFile(account, drive, remote, sink)) {
                        CloudHashMapUploadRecorder.enqueueFileHash(context, account, remote, sink)
                    }
                }
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "下载未完成 $remote", e)
            Result.Failed(0, e.message ?: "下载失败")
        }
    }


    private suspend fun verifiedVersion(
        client: CloudDriveClient, driveId: String, image: CachedCloudImage
    ): String? {
        val item = (client.itemById(image.remoteId) as? CloudDriveResult.Ok)?.value ?: return null
        if (item.deleted || item.isFolder || item.id != image.remoteId || item.parentId != driveId ||
            item.name != image.name || (image.size > 0 && item.sizeBytes != image.size)) return null
        return item.versionKey().takeIf { it.isNotBlank() }
    }

    private fun stale() = Result.Failed(409, "相册归属、文件版本或操作状态已变化，下载暂停")

    /** 只选同一存储卷的应用缓存，禁止落到用户相册旁或在短锁里跨卷复制。 */
    internal fun cacheFor(context: Context, original: File): File {
        val manager = context.getSystemService(android.os.storage.StorageManager::class.java)
        val volume = manager?.getStorageVolume(original)
        if (volume != null) {
            return context.externalCacheDirs.filterNotNull().firstOrNull { manager.getStorageVolume(it) == volume }
                ?: throw IOException("相册所在卷没有可用缓存")
        }
        // 部分系统对尚未创建的目录不返回 StorageVolume。只允许明确的主存储根。
        val root = android.os.Environment.getExternalStorageDirectory().canonicalFile
        val cache = context.externalCacheDir?.canonicalFile
        if (cache != null && original.canonicalFile.startsWith(root) && cache.startsWith(root)) return cache
        if (original.toPath().startsWith(context.applicationInfo.dataDir)) return context.cacheDir
        throw IOException("相册所在卷不可用")
    }

    internal suspend fun <T> withTemporaryFile(cache: File, name: String, block: suspend (File) -> T): T {
        require(isSafeCloudComponent(name))
        val task = Files.createTempDirectory(cache.toPath(), ".media-").toFile()
        val file = File(task, "payload." + name.substringAfterLast('.', "part"))
        try {
            return block(file)
        } finally {
            // 不递归清理目录，只删本次申请的临时文件和下载器可能留下的两个伴随文件。
            file.delete()
            File(task, file.name + ".tmp").delete()
            File(task, file.name + ".bak").delete()
            task.delete()
        }
    }

    internal fun publish(temp: File, sink: File) {
        if (!temp.isFile || !isSafeCloudComponent(sink.name) || sink.parentFile?.canonicalFile != sink.parentFile) {
            throw IOException("不安全的下载位置")
        }
        // 不传 REPLACE_EXISTING 或 ATOMIC_MOVE，后者对已存在的目标允许覆盖。
        Files.move(temp.toPath(), sink.toPath())
    }

    /** 按策略解析目标文件：UNIQUE_NAME 遇重名加序号；SKIP_IF_EXISTS 用原名（已存在由调用方判跳过）。 */
    internal fun resolveSink(dir: File, name: String, policy: DownloadPolicy): File {
        if (policy == DownloadPolicy.SKIP_IF_EXISTS) return File(dir, name)
        var f = File(dir, name)
        if (!Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) return f
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            f = File(dir, "$base ($i)$ext")
            i++
        }
        return f
    }

    /** 落点 uri 字符串（downloadedLocations 用）。 */
    fun locationOf(sink: File): String = Uri.fromFile(sink).toString()
}
