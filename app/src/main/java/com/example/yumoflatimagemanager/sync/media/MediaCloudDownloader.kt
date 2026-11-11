package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import com.example.yumoflatimagemanager.media.FileOperationManager
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.media.TimeMetadataUpdater
import com.example.yumoflatimagemanager.utils.SyncRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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
     * 下载进行中进度（已处理, 总数）；null = 空闲。供 UI 把"下载"按钮显示进度并变灰。
     * 真机反馈：下载此前全程无反馈（点击瞬间面板就关了、什么也没发生），大相册耗时久易被当成卡死。
     */
    private val _downloadProgress = kotlinx.coroutines.flow.MutableStateFlow<Pair<Int, Int>?>(null)
    val downloadProgress: kotlinx.coroutines.flow.StateFlow<Pair<Int, Int>?> = _downloadProgress

    /**
     * 下载选中的云图到其所属本地相册目录。
     * @param orderedItems 当前网格顺序的选中项（保持顺序）
     * @param onDone 全部完成后回调（刷新媒体/相册，使新文件入列、去掉云图占位）
     */
    fun downloadSelected(orderedItems: List<ImageItem>, onDone: () -> Unit) {
        val cloudItems = orderedItems.filter { it.isCloudOnly && it.remoteId != null }
        if (cloudItems.isEmpty()) {
            Toast.makeText(context, "没有可下载的云图", Toast.LENGTH_SHORT).show()
            return
        }
        val total = cloudItems.size
        Toast.makeText(context, "正在下载 $total 张云图…", Toast.LENGTH_SHORT).show()
        _downloadProgress.value = 0 to total
        Log.i(TAG, "下载开始：$total 张（进度 StateFlow 置为 0/$total，按钮应显示并禁用）")
        scope.launch(Dispatchers.IO) {
          try {
            val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "请先登录 Microsoft 账户", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            var ok = 0
            var fail = 0
            var processed = 0
            // 相册 → 该相册云端子项（按 id 查文件名与拍摄时间），一次列目录供本相册复用
            val albumChildrenCache = HashMap<String, Map<String, com.example.yumoflatimagemanager.graph.DriveItemDto>>()

            for (item in cloudItems) {
                val remoteId = item.remoteId!!
                val albumName = item.albumId
                val byId = albumChildrenCache.getOrPut(albumName) {
                    val r = GraphClientManager.listChildrenExpanded(
                        token, "${SyncRoot.ROOT_NAME}/album/$albumName"
                    )
                    when (r) {
                        is GraphResult.Ok -> r.value.associateBy { it.id ?: "" }
                        is GraphResult.Err -> {
                            Log.w(TAG, "列相册失败 $albumName: ${r.code} ${r.message}")
                            emptyMap()
                        }
                    }
                }
                val dto = byId[remoteId]
                if (dto == null) {
                    Log.w(TAG, "云端找不到 $remoteId（$albumName）")
                    fail++
                    processed++
                    _downloadProgress.value = processed to total
                    continue
                }
                val fileName = dto.name ?: "cloud_$remoteId"
                val captureMillis = MediaCloudScanner.captureMillisOf(dto)

                val albumDir = File(
                    FileOperationManager.getAlbumPhysicalPath(context, albumName, false)
                )
                albumDir.mkdirs()
                val sink = uniqueSink(albumDir, fileName)

                when (val dl = GraphClientManager.downloadFile(token, remoteId, sink)) {
                    is GraphResult.Ok -> {
                        // 保序写回：写 EXIF + mtime + 重扫，使 DATE_TAKEN 入库、captureTime 复原
                        if (captureMillis > 0) {
                            TimeMetadataUpdater.updateTakenTimeWithExif(
                                context, Uri.fromFile(sink), captureMillis
                            )
                        }
                        // 登记云图门牌号：本机有真实文件，用内容哈希关联，释放空间后标签不丢。
                        // size 用云端记录的原始字节（写 EXIF 后本地字节已变，不能用 sink.length()）。
                        CloudTagLinker.linkLocalToRemote(
                            context, Uri.fromFile(sink), remoteId, item.isVideo,
                            dto.size?.takeIf { it > 0 } ?: sink.length()
                        )
                        CloudTagLinker.rememberDownloadLocation(remoteId, Uri.fromFile(sink))
                        mediaContentManager.removeCloudImage(remoteId)
                        markDownloaded(remoteId)
                        ok++
                    }
                    is GraphResult.Err -> {
                        Log.w(TAG, "下载失败 $remoteId: ${dl.code} ${dl.message}")
                        sink.delete()
                        fail++
                    }
                }
                processed++
                _downloadProgress.value = processed to total
                Log.i(TAG, "下载进度：$processed/$total")
            }

            withContext(Dispatchers.Main) {
                val msg = when {
                    fail == 0 -> "已下载 $ok 张云图"
                    ok == 0 -> "下载失败 $fail 张"
                    else -> "下载完成 $ok 张，失败 $fail 张"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                if (ok > 0) onDone()
            }
          } catch (e: Exception) {
            Log.e(TAG, "下载异常", e)
            withContext(Dispatchers.Main) {
                Toast.makeText(context, "下载失败：${e.message}", Toast.LENGTH_LONG).show()
            }
          } finally {
            // 无论成功/失败/异常都清进度，否则按钮永久停在"下载中"
            _downloadProgress.value = null
          }
        }
    }

    /**
     * 确保列表中所有云图都落到本地（分享/复制等的"先下载再走原流程"）。
     * @return 原始顺序的列表，云图项替换为下载后的本地 file:// 项；下载失败的云图项被**剔除**。
     */
    suspend fun ensureLocal(orderedItems: List<ImageItem>): List<ImageItem> = withContext(Dispatchers.IO) {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: return@withContext orderedItems.filterNot { it.isCloudOnly }
        val childrenCache = HashMap<String, Map<String, com.example.yumoflatimagemanager.graph.DriveItemDto>>()
        val result = ArrayList<ImageItem>(orderedItems.size)
        for (item in orderedItems) {
            if (!item.isCloudOnly) { result.add(item); continue }
            val remoteId = item.remoteId ?: continue
            val albumName = item.albumId
            val byId = childrenCache.getOrPut(albumName) {
                when (val r = GraphClientManager.listChildrenExpanded(token, "${SyncRoot.ROOT_NAME}/album/$albumName")) {
                    is GraphResult.Ok -> r.value.associateBy { it.id ?: "" }
                    is GraphResult.Err -> emptyMap()
                }
            }
            val dto = byId[remoteId] ?: continue
            val fileName = dto.name ?: "cloud_$remoteId"
            val captureMillis = MediaCloudScanner.captureMillisOf(dto)
            val dir = File(FileOperationManager.getAlbumPhysicalPath(context, albumName, false)).apply { mkdirs() }
            val sink = uniqueSink(dir, fileName)
            if (GraphClientManager.downloadFile(token, remoteId, sink) is GraphResult.Ok) {
                if (captureMillis > 0) {
                    TimeMetadataUpdater.updateTakenTimeWithExif(context, Uri.fromFile(sink), captureMillis)
                }
                // 登记云图门牌号（内容哈希关联），释放空间后标签不丢。size 用云端原始字节。
                CloudTagLinker.linkLocalToRemote(
                    context, Uri.fromFile(sink), remoteId, item.isVideo,
                    dto.size?.takeIf { it > 0 } ?: sink.length()
                )
                CloudTagLinker.rememberDownloadLocation(remoteId, Uri.fromFile(sink))
                mediaContentManager.removeCloudImage(remoteId)
                markDownloaded(remoteId)
                result.add(
                    item.copy(
                        id = "downloaded_${remoteId.hashCode()}",
                        uri = Uri.fromFile(sink),
                        albumId = albumName,
                        cloudState = com.example.yumoflatimagemanager.data.CloudState.LOCAL,
                        remoteId = remoteId
                    )
                )
            } else {
                sink.delete()
            }
        }
        result
    }

    /** 记录"该云图已下载到本机"，供后续刷新云清单时跳过、避免与本地文件重复。 */
    private fun markDownloaded(remoteId: String) {
        val state = com.example.yumoflatimagemanager.data.ConfigManager.readMediaSyncState()
        state.downloadedIds.add(remoteId)
        com.example.yumoflatimagemanager.data.ConfigManager.writeMediaSyncState(state)
    }

    /** 目标文件名已存在时追加序号，避免覆盖本地同名文件。 */
    private fun uniqueSink(dir: File, name: String): File {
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

    private companion object {
        const val TAG = "MediaCloudDownloader"
    }
}
