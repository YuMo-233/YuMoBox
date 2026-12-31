package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.auth.CloudTokenSource
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.media.TimeMetadataUpdater
import com.example.yumoflatimagemanager.sync.SyncConcurrency
import com.example.yumoflatimagemanager.sync.mapConcurrent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 按需下载云图到本地（阶段二 P1）。
 *
 * **核心红线（排序保真）**：下载后不仅要落文件，还要把拍摄时间写回，使本地 `captureTime`
 * 与接入前完全一致——无 EXIF 的图（截图/下载图/微信图）若不写回，MediaStore 会把
 * `DATE_ADDED` 记成"下载时刻"，排序必乱。
 *
 * 保序链路：下载原图 → 用云端 `fileSystemInfo.createdDateTime`（上传时写入的拍摄时间）
 * 经 [TimeMetadataUpdater.updateTakenTimeWithExif] 写 EXIF `DateTimeOriginal` + 文件 mtime +
 * MediaScanner 重扫 → `DATE_TAKEN` 入库 → `captureTime` 复原。
 */
class MediaCloudDownloader(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mediaContentManager: MediaContentManager
) {

    /**
     * 下载进度：进行中的**批次**列表。空 = 空闲。
     *
     * 旧实现是全局单值 `(已处理, 总数)`，UI 只判「非空 → 本页在下载」：给 DL2 下载时，xp 的
     * 「下载」按钮也显示「下载中 16/20」且不可点（真机实测缺陷）。改为按批次携带目标集合后，
     * UI 只对「选中项与批次目标求交集」显示进度（见 CloudBusyState）。
     */
    private val _downloads = kotlinx.coroutines.flow.MutableStateFlow<List<DownloadBatch>>(emptyList())
    val downloads: kotlinx.coroutines.flow.StateFlow<List<DownloadBatch>> = _downloads

    /** 正在下载的账号限定 URI 集合（跨批次去重，防止同一目标重复排队）。 */
    private val inFlightIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * 下载选中的云图到其所属本地相册目录。
     * @param orderedItems 当前网格顺序的选中项（保持顺序）
     * @param onDone 全部完成后回调（刷新媒体/相册，使新文件入列、去掉云图占位）
     */
    fun downloadSelected(orderedItems: List<ImageItem>, onDone: () -> Unit) {
        val cloudItems = orderedItems.filter { it.isCloudOnly && it.remoteId != null }
        if (cloudItems.isEmpty()) {
            AppMessageBus.show("没有可下载的云图")
            return
        }
        // 剔掉已在下下载中的目标：允许对不同目标并发，同一目标重复点被忽略。
        val snapshot = CloudTransferGuard.snapshot()
        val fresh = cloudItems.filter { inFlightIds.add(it.uri.toString()) }
        if (fresh.isEmpty()) {
            AppMessageBus.show("所选云图已在下载中")
            return
        }
        val targetIds = fresh.mapNotNull { it.remoteId }.toSet()
        val total = fresh.size
        // 操作链 token：本条「正在下载…」与本批的结果提示共享（每批唯一，并发批次互不干扰）。
        val opToken = "dl:" + targetIds.hashCode().toUInt().toString(16) + "@" + System.nanoTime().toString(16)
        AppMessageBus.showIndeterminate("正在下载 $total 张云图…", opToken = opToken)
        // 登记本批（各自独立一条，互不覆盖）。
        val batch = DownloadBatch(targets = targetIds, done = 0, total = total)
        _downloads.value = _downloads.value + batch
        // 媒体活动：让设置页进度条也能看到"正在下载 X/Y"（不依赖当前所在页面）。
        val activityId = "download_${targetIds.hashCode()}"
        MediaActivityTracker.begin(activityId, MediaActivityTracker.Kind.DOWNLOAD, total)
        Log.i(TAG, "下载开始：$total 张（批次 target=${targetIds.size}，只有选中这些目标的页面显示进度）")
        scope.launch(Dispatchers.IO) {
          val okCount = java.util.concurrent.atomic.AtomicInteger(0)
          val failCount = java.util.concurrent.atomic.AtomicInteger(0)
          val processed = java.util.concurrent.atomic.AtomicInteger(0)
          try {
            val downloads = Batch(snapshot)
            val removed = java.util.concurrent.ConcurrentLinkedQueue<ImageItem>()
            fresh.mapConcurrent(SyncConcurrency.MEDIA_DOWNLOAD) { item ->
                if (downloads.load(item) != null) {
                    removed.add(item)
                    okCount.incrementAndGet()
                } else {
                    failCount.incrementAndGet()
                }
                val done = processed.incrementAndGet()
                bumpProgress(targetIds, done, total)
                AppMessageBus.showProgress("正在下载 $done/$total 张云图", done.toFloat() / total, opToken)
            }
            withContext(Dispatchers.Main) {
                mediaContentManager.removeCloudImages(removed)
            }
            val ok = okCount.get()
            val fail = failCount.get()
            withContext(Dispatchers.Main) {
                val msg = when {
                    fail == 0 -> "已下载 $ok 张云图"
                    ok == 0 -> "下载失败 $fail 张"
                    else -> "下载完成 $ok 张，失败 $fail 张"
                }
                // 结果提示**必弹**（P6）：不再复用进行中提示的 opToken，否则用户点掉进行中提示后
                // 「已下载 N 张」会被同 token 抑制吞掉，下载完完全没有反馈。
                AppMessageBus.show(msg, opToken = null)
                if (ok > 0) onDone()
            }
          } catch (e: Exception) {
            Log.e(TAG, "下载异常", e)
            withContext(Dispatchers.Main) {
                AppMessageBus.show("下载失败：${e.message}")
            }
          } finally {
            // 无论成功/失败/异常都移除本批并释放目标，否则按钮永久停在"下载中"
            _downloads.update { list -> list.filterNot { it.targets == targetIds } }
            inFlightIds.removeAll(fresh.map { it.uri.toString() }.toSet())
            MediaActivityTracker.finish(activityId)
          }
        }
    }

    /** 只更新**本批**的已处理数（其他批次不受影响）。并行下必须 CAS，否则读-改-写会丢更新。 */
    private fun bumpProgress(targets: Set<String>, done: Int, total: Int) {
        _downloads.update { list ->
            list.map { if (it.targets == targets) it.copy(done = done, total = total) else it }
        }
        MediaActivityTracker.progress("download_${targets.hashCode()}", done)
    }

    /** 同名或同 remoteId 的不同账号分别解析，不允许默认账号兜底。 */
    private inner class Batch(private val snapshot: Long) {
        private val albums = CloudAlbumBindings.snapshots()
        private val tokens = java.util.concurrent.ConcurrentHashMap<String, String>()
        private val notified = java.util.concurrent.atomic.AtomicBoolean()

        suspend fun load(item: ImageItem, onNotLoggedIn: (() -> Unit)? = null): ImageItem? {
            val ref = CloudUri.parse(item.uri) ?: return null
            val remoteId = item.remoteId?.takeIf { it == ref.remoteId } ?: return null
            val selected = albums.entries.singleOrNull { (binding, _) ->
                binding.accountId == ref.accountId &&
                    (binding.albumId == item.albumId || binding.cloudAlbumId == item.albumId)
            } ?: return null
            if (CloudAccountRouting.providerOf(ref.accountId, context) != ref.provider) return null
            val album = selected.value
            val image = album.images.singleOrNull { it.remoteId == remoteId } ?: return null
            val token = tokens[ref.accountId] ?: CloudTokenSource.accessTokenOrNull(ref.accountId)?.also {
                tokens[ref.accountId] = it
            } ?: run {
                if (notified.compareAndSet(false, true)) onNotLoggedIn?.invoke()
                return null
            }
            val sink = when (val result = CloudMediaDownloadCore.downloadCached(
                context, token, ref.accountId, album, image,
                CloudMediaDownloadCore.DownloadPolicy.UNIQUE_NAME, snapshot
            )) {
                is CloudMediaDownloadCore.Result.Ok -> result.sink
                is CloudMediaDownloadCore.Result.Skipped -> result.sink
                is CloudMediaDownloadCore.Result.Failed -> return null
            }
            val albumId = CloudAlbumBindings.lookup(ref.accountId, album.cloudDriveId)?.localAlbumId ?: return null
            if (!CloudTransferGuard.isCurrent(ref.accountId, remoteId, snapshot) ||
                !CloudReplicaVersions.sameFile(ref.accountId, album.cloudDriveId, remoteId, sink)) return null
            return item.copy(
                id = "downloaded_${CloudUri.format(ref)}", uri = Uri.fromFile(sink), name = sink.name,
                albumId = albumId, cloudState = CloudState.LOCAL, remoteId = remoteId, size = sink.length()
            )
        }
    }

    suspend fun ensureLocal(
        orderedItems: List<ImageItem>, onNotLoggedIn: (() -> Unit)? = null
    ): List<ImageItem> {
        val snapshot = CloudTransferGuard.snapshot()
        if (orderedItems.none { it.isCloudOnly }) return orderedItems
        return withContext(Dispatchers.IO) {
            val batch = Batch(snapshot)
            val mapped = orderedItems.mapConcurrent(SyncConcurrency.MEDIA_DOWNLOAD) { item ->
                if (item.isCloudOnly) batch.load(item, onNotLoggedIn) else item
            }
            withContext(Dispatchers.Main) {
                mediaContentManager.removeCloudImages(orderedItems.filterIndexed { i, item ->
                    item.isCloudOnly && mapped[i] != null
                })
            }
            mapped.filterNotNull()
        }
    }

    private companion object {
        const val TAG = "MediaCloudDownloader"
    }
}
