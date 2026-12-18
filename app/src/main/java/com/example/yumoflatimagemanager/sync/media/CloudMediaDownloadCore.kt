package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapUploadRecorder
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.graph.DriveItemDto
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import com.example.yumoflatimagemanager.media.FileOperationManager
import com.example.yumoflatimagemanager.media.TimeMetadataUpdater
import com.example.yumoflatimagemanager.secure.SecureModeManager
import java.io.File

/**
 * "把一张云图落到本地相册目录"的**共享实现**。
 *
 * 此前这段"落盘 → 写回拍摄/修改时间（保序/保真）→ 私密相册同步缓存"在 4 处各写一遍：
 * `MediaCloudDownloader.downloadSelected` / `MediaCloudDownloader.ensureLocal` /
 * `MediaSyncReconciler.downloadOne` / `MediaCloudActions.pinAlbum`。差异只在**命名策略**
 * （按需下载用唯一名不覆盖；固定/reconcile 用固定名 + "已存在则跳过"），故由调用方经
 * [DownloadPolicy] 选择；其余逻辑（时间 hint 构造、downloadFile、finalize、私密缓存）统一到这里，
 * 避免"改一处漏三处"。
 */
object CloudMediaDownloadCore {

    private const val TAG = "CloudMediaDownloadCore"

    /** 命名策略：决定落盘目标文件名（是否覆盖/改名）。 */
    enum class DownloadPolicy {
        /** 已存在同名则追加 ` (n)` 另存（按需下载：绝不覆盖本地已有）。 */
        UNIQUE_NAME,
        /**
         * 已存在同名且 >0 字节则**跳过**（固定/reconcile：本地优先，绝不覆盖；0 字节视为半截需重下）。
         */
        SKIP_IF_EXISTS
    }

    /** 一次下载的结果。 */
    sealed class Result {
        /** 成功落盘：[sink] 是最终文件（可能是改名后的）。 */
        data class Ok(val sink: File) : Result()
        /** 已存在同名非空文件，按策略跳过（视为成功，[sink] 是既有文件）。 */
        data class Skipped(val sink: File) : Result()
        /** 下载失败（网络/HTTP）；临时文件已清理。 */
        data class Failed(val code: Int, val message: String) : Result()
    }

    /**
     * 相册名 → 云图落点目录 + 是否私密。私密落 `.名`（含 `.nomedia`，避免被系统图库索引 → 私密外泄）；
     * 其余落相册同名公开目录。**与 [SecureModeManager] 的口径三处统一**。
     */
    fun albumDir(context: Context, albumName: String): Pair<File, Boolean> {
        val isPrivate = SecureModeManager.isAlbumPrivate(context, albumName)
        val dir = if (isPrivate) SecureModeManager.ensurePrivateAlbumDir(context, albumName)
        else File(FileOperationManager.getAlbumPhysicalPath(context, albumName, false))
        return dir to isPrivate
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

    /**
     * 把 [remoteId] 的内容下到 [dir]，按 [policy] 命名，成功后写回时间。
     * @param fileName 期望文件名（通常取云端条目 name）。
     * @return [Result]
     */
    suspend fun downloadOne(
        context: Context,
        token: String,
        remoteId: String,
        dir: File,
        fileName: String,
        hint: TimeMetadataUpdater.CloudTimeHint,
        dirIsPrivate: Boolean,
        policy: DownloadPolicy,
        accountId: String? = null,
        clientFactory: (CloudProvider, String) -> CloudDriveClient = { provider, id ->
            CloudDriveClients.forProvider(provider, id)
        }
    ): Result {
        dir.mkdirs()
        val sink = resolveSink(dir, fileName, policy)
        // SKIP_IF_EXISTS 命中既有非空文件：直接返回 Skipped（绝不覆盖）。
        if (policy == DownloadPolicy.SKIP_IF_EXISTS && sink.exists() && sink.length() > 0) {
            return Result.Skipped(sink)
        }
        val download: CloudDriveResult<Unit> = if (accountId != null) {
            val provider = CloudAccountRouting.providerOf(accountId, context) ?: CloudProvider.ONEDRIVE
            clientFactory(provider, accountId).downloadFile(remoteId, sink)
        } else {
            // 旧单账号档（库里无账号行）保持 Graph 原路径。
            when (val legacy = GraphClientManager.downloadFile(token, remoteId, sink)) {
                is GraphResult.Ok -> CloudDriveResult.Ok(Unit)
                is GraphResult.Err -> CloudDriveResult.Err(
                    CloudDriveError.Http(legacy.code, legacy.message, retryable = false)
                )
            }
        }
        return when (download) {
            is CloudDriveResult.Ok -> {
                // 时间保真：拍摄时间（EXIF DateTimeOriginal + mtime）与修改时间各自对齐，
                // 与 downloadFile 的 `.tmp→rename` 天然串行（同张内先落盘再写 EXIF），并行不影响。
                TimeMetadataUpdater.finalizeDownloadedTime(context, sink, hint)
                TimeMetadataUpdater.syncPrivateCacheIfNeeded(sink, dirIsPrivate, hint)
                // Item 404 阶段 2g：正常下载成功后顺手补录哈希（fire-and-forget，不 await 主流程）。
                if (accountId != null && remoteId.isNotBlank()) {
                    CloudHashMapUploadRecorder.enqueueFileHash(context, accountId, remoteId, sink)
                }
                Result.Ok(sink)
            }
            is CloudDriveResult.Err -> {
                val code = download.error.httpCode()
                val message = download.error.describe()
                Log.w(TAG, "下载失败 $remoteId: $code $message")
                sink.delete()
                Result.Failed(code, message)
            }
        }
    }

    /** 按策略解析目标文件：UNIQUE_NAME 遇重名加序号；SKIP_IF_EXISTS 用原名（已存在由调用方判跳过）。 */
    private fun resolveSink(dir: File, name: String, policy: DownloadPolicy): File {
        if (policy == DownloadPolicy.SKIP_IF_EXISTS) return File(dir, name)
        var f = File(dir, name)
        if (!f.exists()) return f
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (f.exists()) {
            f = File(dir, "$base ($i)$ext")
            i++
        }
        return f
    }

    /** 落点 uri 字符串（downloadedLocations 用）。 */
    fun locationOf(sink: File): String = Uri.fromFile(sink).toString()
}
