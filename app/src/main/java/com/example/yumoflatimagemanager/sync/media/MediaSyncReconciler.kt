package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CloudMediaSyncConfig
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import com.example.yumoflatimagemanager.media.FileOperationManager
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.media.TimeMetadataUpdater
import com.example.yumoflatimagemanager.sync.SyncConcurrency
import com.example.yumoflatimagemanager.sync.forEachConcurrent
import com.example.yumoflatimagemanager.utils.SyncRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 自动双向 reconcile 的执行器（阶段二 P3a）：把 [MediaSyncPlanner] 的计划落到实际 IO。
 *
 * 流程（对每个"已接入"的相册）：
 * 1. 先刷云端清单（保证 remote 现状最新）。
 * 2. 取本地该相册的图片 + 云端该相册的缓存条目。
 * 3. 交给 [MediaSyncPlanner.plan] 得出上/下动作（含冲突"时间新者赢"）。
 * 4. 执行：上传走简单 PUT/upload session + 写 createdDateTime；下载走 downloadFile + 保序写回。
 * 5. 读意图层：RELEASED 相册不回拉云端独有图；下载完成后清 downloadedIds（本地已有）。
 *
 * 只处理**已接入**相册（云端 album/ 下已有目录）。本地从未接入的相册不擅自上传。
 */
class MediaSyncReconciler(
    private val context: Context,
    @Suppress("unused") private val mediaContentManager: MediaContentManager?
) {

    /**
     * 跑一轮 reconcile。
     * @param allLocalImages 本机全部本地图片（Worker 用 MediaManager 直接加载；前台用 MediaContentManager）。
     * @return (上传数, 下载数)；未登录或失败返回 (0,0)
     */
    suspend fun runOnce(
        allLocalImages: List<ImageItem>,
        config: CloudMediaSyncConfig = ConfigManager.readCloudMediaSyncConfig()
    ): Pair<Int, Int> =
        withContext(Dispatchers.IO) {
            if (!config.enabled) return@withContext 0 to 0
            val token = MsalAuthManager.acquireTokenSilentSuspend() ?: return@withContext 0 to 0

            // 先刷云端清单（写缓存）
            MediaCloudInventory.refresh(context)
            val state = ConfigManager.readMediaSyncState()
            val root = SyncRoot.ROOT_NAME

            var uploaded = 0
            var downloaded = 0
            // 落点收集（并发安全）：本相册处理完一次批量写盘，取代每张 2 次整份 JSON 读写。
            val locations = java.util.concurrent.ConcurrentHashMap<String, String>()

            // 只处理已接入相册（缓存里的云端相册）。相册外层保持串行（各相册独立 plan，且要读同一 state）。
            for (cached in state.albums.values.toList()) {
                val albumName = cached.name
                val remoteByName = cached.images.associateBy { it.name }
                val released = state.localCloudState[cached.cloudDriveId] == MediaCloudActions.STATE_RELEASED
                val pinned = state.localCloudState[cached.cloudDriveId] == MediaCloudActions.STATE_PINNED

                val localImages = allLocalImages.filter { it.albumId == albumName && !it.isCloudOnly }
                val localByName = localImages.mapNotNull { img ->
                    img.name?.let { it to img }
                }.toMap()
                val localCapture = localByName.mapValues { it.value.captureTime }

                val plan = MediaSyncPlanner.plan(
                    local = localCapture,
                    remote = remoteByName,
                    albumReleased = released,
                    // 相册被固定，或本机"自动下载云端独有的图"开启时才自动下拉
                    autoDownloadCloudOnly = pinned || config.autoDownloadCloudOnly
                )

                // 相册内动作并行（下载/上传互相独立）。计数用原子量，落点收集到共享 map。
                val up = java.util.concurrent.atomic.AtomicInteger(0)
                val down = java.util.concurrent.atomic.AtomicInteger(0)
                plan.forEachConcurrent(SyncConcurrency.RECONCILE) { action ->
                    when (action) {
                        is MediaSyncPlanner.Plan.Upload -> {
                            val img = localByName[action.name]
                            if (img != null && uploadOne(token, root, albumName, img)) up.incrementAndGet()
                        }
                        is MediaSyncPlanner.Plan.Download -> {
                            val remoteSize = remoteByName[action.name]?.size ?: 0L
                            if (downloadOne(
                                    token, albumName, action.name, action.remoteId,
                                    action.remoteCaptureMillis, remoteSize, locations
                                )
                            ) {
                                down.incrementAndGet()
                            }
                        }
                        is MediaSyncPlanner.Plan.DeleteRemote -> Unit // 自动删除暂不开放（安全）
                    }
                }
                uploaded += up.get()
                downloaded += down.get()
                // 本相册处理完立即批量落点（一次读写），不必等所有相册跑完。
                if (locations.isNotEmpty()) {
                    val batch = HashMap(locations)
                    locations.clear()
                    runCatching { CloudTagLinker.rememberDownloadLocations(batch) }
                        .onFailure { Log.w(TAG, "批量记落点失败（reconcile 已完成）", it) }
                }
            }

            if (uploaded > 0 || downloaded > 0) {
                Log.i(TAG, "双向 reconcile：上传 $uploaded，下载 $downloaded")
                MediaCloudInventory.refresh(context) // 结果写回缓存
            }
            uploaded to downloaded
        }

    private suspend fun uploadOne(token: String, root: String, albumName: String, img: ImageItem): Boolean {
        val name = img.name ?: return false
        val remotePath = "$root/album/$albumName/$name"
        val up = when {
            img.uri.scheme == "file" -> {
                val f = img.uri.path?.let { File(it) } ?: return false
                if (!f.exists()) return false
                if (f.length() <= 4L * 1024 * 1024) GraphClientManager.uploadSmallFile(token, remotePath, f.readBytes())
                else GraphClientManager.uploadLargeFile(token, remotePath, f)
            }
            else -> {
                val bytes = runCatching {
                    context.contentResolver.openInputStream(img.uri)?.use { it.readBytes() }
                }.getOrNull() ?: return false
                if (bytes.size <= 4 * 1024 * 1024) GraphClientManager.uploadSmallFile(token, remotePath, bytes)
                else {
                    val tmp = File(context.cacheDir, "reconcile_${img.id}.tmp")
                    tmp.writeBytes(bytes)
                    try { GraphClientManager.uploadLargeFile(token, remotePath, tmp) } finally { tmp.delete() }
                }
            }
        }
        return when (up) {
            is GraphResult.Ok -> {
                up.value.id?.let { id ->
                    if (img.captureTime > 0) {
                        val patched = GraphClientManager.patchItemFileSystem(
                            token, id, createdDateTime = GraphClientManager.mtimeMillisToIso(img.captureTime)
                        )
                        // 保序红线：PATCH 失败不能静默（否则该图云端无拍摄时间，下载回本地排序错位）。
                        if (patched is GraphResult.Err) {
                            Log.w(TAG, "拍摄时间回写失败（保序风险）$remotePath: ${patched.code} ${patched.message}")
                        }
                    }
                    // **不在此登记 cloudId 槽**：文件在本地靠 path 命中；登记只在"释放空间"删文件前做
                }
                true
            }
            is GraphResult.Err -> {
                Log.w(TAG, "上传失败 $remotePath: ${up.code} ${up.message}")
                false
            }
        }
    }

    private suspend fun downloadOne(
        token: String, albumName: String, name: String, remoteId: String,
        captureMillis: Long, remoteSize: Long,
        locations: MutableMap<String, String>
    ): Boolean {
        val albumDir = File(FileOperationManager.getAlbumPhysicalPath(context, albumName, false)).apply { mkdirs() }
        val sink = File(albumDir, name)
        return when (val dl = GraphClientManager.downloadFile(token, remoteId, sink)) {
            is GraphResult.Ok -> {
                if (captureMillis > 0) {
                    TimeMetadataUpdater.updateTakenTimeWithExif(context, Uri.fromFile(sink), captureMillis)
                }
                // **不在此登记 cloudId 槽**（同上传）：文件在本地靠 path 命中。
                // 记录"已下载到本机"（downloadedIds + 落点）：刷新云清单时跳过云占位，避免同图重复显示。
                // 收集到共享 map，由调用方在相册处理完后一次批量写盘。
                locations[remoteId] = Uri.fromFile(sink).toString()
                true
            }
            is GraphResult.Err -> {
                Log.w(TAG, "下载失败 $name: ${dl.code} ${dl.message}")
                sink.delete()
                false
            }
        }
    }

    private companion object {
        const val TAG = "MediaSyncReconciler"
    }
}
