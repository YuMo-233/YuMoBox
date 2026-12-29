package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.auth.CloudTokenSource
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.ConfigManager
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

    /** 正在下载的 remoteId 集合（跨批次去重，防止同一目标重复排队）。 */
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
        val fresh = cloudItems.filter { inFlightIds.add(it.remoteId!!) }
        if (fresh.isEmpty()) {
            AppMessageBus.show("所选云图已在下载中")
            return
        }
        val targetIds = fresh.mapNotNull { it.remoteId }.toSet()
        val total = fresh.size
        // 操作链 token：本条「正在下载…」与本批的结果提示共享（每批唯一，并发批次互不干扰）。
        val opToken = "dl:" + targetIds.hashCode().toUInt().toString(16) + "@" + System.nanoTime().toString(16)
        AppMessageBus.show("正在下载 $total 张云图…", opToken = opToken)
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
            // 按账号路由（Item 377 阶段 2b）：选中图可能来自多个账号，各用各自账号的令牌与缓存清单。
            val accounts = fresh.map { CloudAccountRouting.accountIdForRemoteId(it.remoteId, context) }.distinct()
            val tokensByAccount = java.util.concurrent.ConcurrentHashMap<String?, String?>()
            suspend fun tokenForAccount(acct: String?): String? {
                val key = acct ?: ""
                tokensByAccount[key]?.let { return it }
                val t = if (acct == null) MsalAuthManager.acquireTokenSilentSuspend()
                else CloudTokenSource.accessTokenOrNull(acct)
                tokensByAccount[key] = t
                return t
            }
            val anyToken = accounts.any { tokenForAccount(it) != null }
            if (accounts.isNotEmpty() && !anyToken) {
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("请先登录 Microsoft 账户")
                }
                return@launch
            }
            // 下载目标只由「条目自带的 remoteId + 本地缓存清单」解析：**不列云端目录**
            // （旧实现按相册名重列 album/ 再按 id 反查，任何偏差就整批判失败；见 CloudDownloadPlan）。
            val mergedAlbums = HashMap<String, CachedCloudAlbum>()
            for (acct in accounts) mergedAlbums.putAll(ConfigManager.readMediaSyncState(acct).albums)
            val cachedById = CloudDownloadPlan.index(mergedAlbums)

            // 落点收集（并发安全）：循环后一次批量写盘，取代每张 2 次整份 JSON 读写。
            val locations = java.util.concurrent.ConcurrentHashMap<String, String>()
            // removeCloudImage 非线程安全：循环内只收集，循环后在主线程串行执行。
            val removedIds = java.util.concurrent.ConcurrentLinkedQueue<String>()
            // 失败明细（P7）：循环内收集 remoteId，循环后汇总一条 Log.w，便于现场取证。
            val failedIds = java.util.concurrent.ConcurrentLinkedQueue<String>()

            fresh.mapConcurrent(SyncConcurrency.MEDIA_DOWNLOAD) { item ->
                val remoteId = item.remoteId!!
                val plan = CloudDownloadPlan.of(item, remoteId, cachedById[remoteId])
                val albumName = plan.albumName
                val fileName = plan.fileName
                val hint = plan.hint

                val (albumDir, isPrivate) = CloudMediaDownloadCore.albumDir(context, albumName)
                val acct = CloudAccountRouting.accountIdForRemoteId(remoteId, context)
                val token = tokenForAccount(acct) ?: run {
                    failedIds.add(remoteId)
                    failCount.incrementAndGet()
                    return@mapConcurrent null
                }
                // 按需下载：**遇重名加序号另存**，绝不覆盖本地已有文件。
                when (val r = CloudMediaDownloadCore.downloadOne(
                    context = context, token = token, remoteId = remoteId, dir = albumDir,
                    fileName = fileName, hint = hint, dirIsPrivate = isPrivate,
                    policy = CloudMediaDownloadCore.DownloadPolicy.UNIQUE_NAME,
                    accountId = acct
                )) {
                    is CloudMediaDownloadCore.Result.Ok -> {
                        // **不在此登记 cloudId 槽**：下载后文件在本地，过滤靠 path 命中；
                        // 只有"释放空间"删掉文件后才需要 cloudId，而那时会按落点表零哈希登记
                        // （见 MediaCloudActions）。这里只记录落点，供释放时反查 remoteId。
                        locations[remoteId] = CloudMediaDownloadCore.locationOf(r.sink)
                        removedIds.add(remoteId)
                        okCount.incrementAndGet()
                    }
                    is CloudMediaDownloadCore.Result.Skipped -> {
                        // 本地已有同名文件（跳过重下）：同样记落点 + 移除云占位，与 Ok 对齐。
                        // 此前漏 removedIds（P5）→ 若将来改回 SKIP_IF_EXISTS，云占位会永久残留。
                        locations[remoteId] = CloudMediaDownloadCore.locationOf(r.sink)
                        removedIds.add(remoteId)
                        okCount.incrementAndGet()
                    }
                    is CloudMediaDownloadCore.Result.Failed -> {
                        failedIds.add(remoteId)
                        failCount.incrementAndGet()
                    }
                }
                val done = processed.incrementAndGet()
                bumpProgress(targetIds, done, total)
                Log.i(TAG, "下载进度：$done/$total")
            }

            // 批量落点（一次读写状态文件）+ 主线程串行移除云占位。
            if (locations.isNotEmpty()) {
                runCatching { CloudTagLinker.rememberDownloadLocations(locations.toMap()) }
                    .onFailure { Log.w(TAG, "批量记落点失败（下载已完成）", it) }
            }
            withContext(Dispatchers.Main) {
                while (true) {
                    val id = removedIds.poll() ?: break
                    mediaContentManager.removeCloudImage(id)
                }
            }

            val ok = okCount.get()
            val fail = failCount.get()
            // P7：失败明细汇总（本层此前无任何失败日志，排障要翻 CloudMediaDownloadCore）。
            if (failedIds.isNotEmpty()) {
                Log.w(TAG, "下载失败 ${failedIds.size} 张：${failedIds.joinToString(",")}")
            }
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
            inFlightIds.removeAll(targetIds)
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

    /**
     * 确保列表中所有云图都落到本地（分享/复制等的"先下载再走原流程"）。
     * @return 原始顺序的列表，云图项替换为下载后的本地 file:// 项；下载失败的云图项被**剔除**。
     */
    suspend fun ensureLocal(
        orderedItems: List<ImageItem>,
        /** 无登录态时的回调（调用方据此提示「请先登录云账号」，而不是误报「云图下载失败」）。 */
        onNotLoggedIn: (() -> Unit)? = null
    ): List<ImageItem> = withContext(Dispatchers.IO) {
        // 同 downloadSelected：目标由 remoteId + 缓存清单解析，不列云端目录（旧实现列失败/找不到
        // 直接静默丢弃这项 → 分享/复制少图，且页面上没有任何提示）。
        // 按账号路由（Item 377 阶段 2b）：逐账号取令牌并按账号合并缓存清单。
        val accounts = orderedItems.filter { it.isCloudOnly && it.remoteId != null }
            .map { CloudAccountRouting.accountIdForRemoteId(it.remoteId, context) }.distinct()
        val tokensByAccount = java.util.concurrent.ConcurrentHashMap<String?, String?>()
        suspend fun tokenForAccount(acct: String?): String? {
            val key = acct ?: ""
            tokensByAccount[key]?.let { return it }
            val t = if (acct == null) MsalAuthManager.acquireTokenSilentSuspend()
            else CloudTokenSource.accessTokenOrNull(acct)
            tokensByAccount[key] = t
            return t
        }
        val mergedAlbums = HashMap<String, CachedCloudAlbum>()
        for (acct in accounts) mergedAlbums.putAll(ConfigManager.readMediaSyncState(acct).albums)
        val cachedById = CloudDownloadPlan.index(mergedAlbums)
        var notifiedNotLoggedIn = false

        val locations = java.util.concurrent.ConcurrentHashMap<String, String>()
        val removedIds = java.util.concurrent.ConcurrentLinkedQueue<String>()

        // mapConcurrent 返回与输入同序；云图成功项替换为本地项、失败项编码为 null，最后剔除 null。
        val mapped: List<ImageItem?> = orderedItems.mapConcurrent(SyncConcurrency.MEDIA_DOWNLOAD) { item ->
            if (!item.isCloudOnly) return@mapConcurrent item
            if (item.remoteId == null) {
                Log.w(TAG, "云图占位缺少 remoteId，跳过（${item.albumId}/${item.name}）")
                return@mapConcurrent null
            }
            val remoteId = item.remoteId
            val plan = CloudDownloadPlan.of(item, remoteId, cachedById[remoteId])
            val albumName = plan.albumName
            val fileName = plan.fileName
            val hint = plan.hint
            val (dir, isPrivate) = CloudMediaDownloadCore.albumDir(context, albumName)
            val acct = CloudAccountRouting.accountIdForRemoteId(remoteId, context)
            val token = tokenForAccount(acct) ?: run {
                if (!notifiedNotLoggedIn) {
                    notifiedNotLoggedIn = true
                    Log.w(TAG, "未登录：云图无法下载（${item.albumId}/${item.name}）")
                    onNotLoggedIn?.invoke()
                }
                return@mapConcurrent null
            }
            // 按需下载：遇重名加序号另存，绝不覆盖本地已有文件。
            when (val r = CloudMediaDownloadCore.downloadOne(
                context = context, token = token, remoteId = remoteId, dir = dir,
                fileName = fileName, hint = hint, dirIsPrivate = isPrivate,
                policy = CloudMediaDownloadCore.DownloadPolicy.UNIQUE_NAME,
                accountId = acct
            )) {
                is CloudMediaDownloadCore.Result.Ok, is CloudMediaDownloadCore.Result.Skipped -> {
                    val sink = (r as? CloudMediaDownloadCore.Result.Ok)?.sink
                        ?: (r as CloudMediaDownloadCore.Result.Skipped).sink
                    // **不在此登记 cloudId 槽**（同 downloadSelected）：文件在本地靠 path 命中，
                    // 登记只在"释放空间"删文件前做。这里只记录落点。
                    locations[remoteId] = CloudMediaDownloadCore.locationOf(sink)
                    removedIds.add(remoteId)
                    item.copy(
                        id = "downloaded_${remoteId.hashCode()}",
                        uri = Uri.fromFile(sink),
                        albumId = albumName,
                        cloudState = com.example.yumoflatimagemanager.data.CloudState.LOCAL,
                        remoteId = remoteId
                    )
                }
                is CloudMediaDownloadCore.Result.Failed -> null
            }
        }

        if (locations.isNotEmpty()) {
            runCatching { CloudTagLinker.rememberDownloadLocations(locations.toMap()) }
                .onFailure { Log.w(TAG, "批量记落点失败（ensureLocal 已完成）", it) }
        }
        withContext(Dispatchers.Main) {
            while (true) {
                val id = removedIds.poll() ?: break
                mediaContentManager.removeCloudImage(id)
            }
        }
        mapped.filterNotNull()
    }

    /**
     * 云图下载落点目录：私密相册落 `.名`（含 `.nomedia`，避免被系统图库索引 → 私密外泄），
     * 其余落相册同名公开目录。**与 MediaSyncReconciler / MediaCloudActions 三处保持一致**
     * （此前这里漏改，私密相册按需下载会落公开目录，审查 P0-1 的连带缺口）。
     * @return (落点目录, 是否私密)——后者供下载后同步 `.metadata_cache` 用。
     */
    // 落盘目录与时间写回统一走 CloudMediaDownloadCore（原 downloadAlbumDir/uniqueSink 已并入其中）。

    private companion object {
        const val TAG = "MediaCloudDownloader"
    }
}
