package com.example.yumoflatimagemanager.feature.cloud.manager

import android.content.Context
import android.net.Uri
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.sync.media.MediaCloudActions
import com.example.yumoflatimagemanager.sync.media.describe
import com.example.yumoflatimagemanager.sync.media.httpCode
import com.example.yumoflatimagemanager.sync.media.MediaCloudDownloader
import com.example.yumoflatimagemanager.sync.media.MediaCloudUploader
import com.example.yumoflatimagemanager.ui.SelectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * 云媒体编排（自 MainViewModel 抽出，见 ADR 0023、ADR 0038）。
 *
 * 范围：本地↔云端关系的全部**编排**——下载/上传进度、接入/取消接入、固定/取消固定、
 * 释放空间、删除云端备份、打开云图/云视频、云清单刷新，以及云意图状态 [cloudAlbumStateFlow]。
 *
 * 形态：本类只做编排，真正的云端能力仍在 `sync/media/` 的 downloader/uploader/actions/
 * repository/inventory 里（ADR 0031/0032）。依赖一律经构造注入，宿主侧状态（选中相册、
 * 刷新、载入相册）用 lambda 延迟求值（ADR 0023 铁律一：provider 必须是 lambda）。
 *
 * 不写 init 块（ADR 0023 铁律二）：需要启动时的初始化由宿主在 start() 后显式调用。
 */
class CloudMediaOrchestrator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mediaContentManager: MediaContentManager,
    private val selectionManager: SelectionManager,
    private val mediaCloudDownloader: MediaCloudDownloader,
    private val mediaCloudUploader: MediaCloudUploader,
    private val mediaCloudActions: MediaCloudActions,
    /** 当前选中的相册（宿主提供）。 */
    private val selectedAlbumsProvider: () -> List<Album>,
    /** 重扫本地媒体。 */
    private val refreshMedia: () -> Unit,
    /** 重载相册数据（重建 UI 列表）。 */
    private val loadAlbumData: () -> Unit,
    /** 用户提示文案。 */
    private val notify: (String) -> Unit,
    /**
     * 带操作链 token 的提示：进行中与结果共用同一个 token，用户点掉进行中提示后结果不再出现。
     * 默认直接走全局提示条；只关心文案的宿主继续用 [notify] 即可。
     */
    private val notifyOp: (String, String?) -> Unit = { text, opToken ->
        com.example.yumoflatimagemanager.ui.components.AppMessageBus.show(text, opToken = opToken)
    },
    /** 接入上传：默认走 [MediaCloudUploader.attachAlbums]；测试可注入假实现并立即回调完成。 */
    private val attachRunner: (Map<String, List<ImageItem>>, String?, () -> Unit) -> Unit = { albums, accountId, onDone ->
        mediaCloudUploader.attachAlbums(albums, accountId, onDone)
    },
    /**
     * 接入/取消接入后同步云端清单：先刷库存，再重建内存云图表。
     * 提成注入点后，单测可就近观察「接入完成后必须刷库存」这条不变量。
     */
    private val cloudInventorySync: suspend () -> Unit = {
        runCatching {
            com.example.yumoflatimagemanager.sync.media.MediaCloudInventory.refresh(context)
        }
        com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(context, mediaContentManager).refresh()
    },
    /** 取消接入：删除单个相册的云端备份目录。默认走 [MediaCloudActions.deleteCloudAlbumAwait]。 */
    private val detachAlbumRunner: suspend (Album) -> Boolean = { album ->
        mediaCloudActions.deleteCloudAlbumAwait(album)
    },
    /** 取消在飞接入上传：默认走 [MediaCloudUploader.cancelAttach]，返回被取消的 Job 供 join。 */
    private val cancelAttachRunner: (Collection<String>) -> List<kotlinx.coroutines.Job> = { names ->
        mediaCloudUploader.cancelAttach(names)
    },
    /** 设置页"删除云端备份"：默认走 [MediaCloudActions.deleteCloudAlbum]。测试可注入假实现。 */
    private val deleteBackupRunner: (Album, String?, () -> Unit) -> Unit = { album, opToken, onDone ->
        mediaCloudActions.deleteCloudAlbum(album, onDone, opToken)
    },
    /**
     * 取消接入后清理选择态。默认与旧行为一致：清空选择并切一次选择模式。
     * 提成注入点后，单测可观察调用顺序（必须在删除之后）。
     */
    private val exitSelectionAfterDetach: () -> Unit = {
        selectionManager.clearSelection()
        selectionManager.toggleSelectionMode()
    },
) {

    // ==================== 云图按需下载（阶段二 P1） ====================

    /** 下载批次列表（进行中）。空 = 空闲。UI 按「选中项与批次目标求交集」显示进度/禁用。 */
    val cloudDownloads get() = mediaCloudDownloader.downloads

    /** 正在下载的 remoteId 集合（派生），供图片角标精确命中。 */
    val cloudDownloadingIds: StateFlow<Set<String>> by lazy {
        val flow = MutableStateFlow(emptySet<String>())
        scope.launch {
            mediaCloudDownloader.downloads.collect { batches ->
                flow.value = com.example.yumoflatimagemanager.sync.media.downloadingIdsOf(batches)
            }
        }
        flow
    }

    /**
     * 下载选中的云图到本地，完成后刷新媒体（新文件入列、云占位消失）。
     *
     * **下载期间不退出多选**：否则二级底栏消失、"下载中 N/M"按钮也就没了，用户看不到进度
     * （真机反馈）。下载**完成后**再退出多选——届时按钮已完成使命。
     */
    fun downloadSelectedCloudImages(orderedItems: List<ImageItem>) {
        mediaCloudDownloader.downloadSelected(orderedItems) {
            // 与 pinAlbumToDevice 共用同一套收尾（见 [reloadAfterCloudBatch]）：刷新云意图、重扫本地、
            // 重载相册数据。此前只 refreshMedia + 退出多选，不重载详情网格，导致下载完成后云相册详情
            // 被清空（缺陷 B，item333）。下载期间仍不退出多选（见上），完成才退出。
            reloadAfterCloudBatch()
            selectionManager.exitSelectionMode() // 下载完成才退出，全程保留进度按钮
        }
    }

    /**
     * 云端图片下载/固定完成后的统一收尾：刷新云意图状态 → 重扫本地媒体 → 重载相册数据。
     * 抽成一处防止与 [pinAlbumToDevice] 再次分叉（此前下载收尾漏了 refreshCloudAlbumState 与
     * loadAlbumData，是详情页空列表的直接原因，item333 缺陷 B）。
     */
    private fun reloadAfterCloudBatch() {
        refreshCloudAlbumState()
        refreshMedia()
        loadAlbumData()
    }

    // ==================== 本地相册接入云端（阶段二 P2a） ====================

    /** 接入进度：相册键 → 进度。空 = 空闲。UI 按「选中相册与这些 key 求交集」显示进度/禁用。 */
    val cloudAttachProgress get() = mediaCloudUploader.attachProgress

    /**
     * 未完成的接入进度（相册名 → PendingAttach），**可观察**。UI 据此显示"继续接入 X/Y"。
     * 进程被杀后遗留 UPLOADING 在 [refreshCloudPendingAttach] 里归一为 PAUSED。
     */
    private val _cloudPendingAttach = MutableStateFlow<Map<String, com.example.yumoflatimagemanager.data.PendingAttach>>(emptyMap())
    val cloudPendingAttach: StateFlow<Map<String, com.example.yumoflatimagemanager.data.PendingAttach>> = _cloudPendingAttach

    /** 从磁盘读一次未完成接入进度并推给 UI（启动/接入/取消后调用）。 */
    fun refreshCloudPendingAttach() {
        scope.launch(Dispatchers.IO) {
            runCatching { ConfigManager.normalizeStaleAttachPhases() }
            val pending = runCatching { ConfigManager.readPendingAttach() }.getOrDefault(emptyMap())
            _cloudPendingAttach.value = pending
        }
    }

    /**
     * 正在取消接入的相册名集合（**可观察**）：点下取消立刻置入，UI 据此把按钮变"取消中…"，
     * 收尾（≤10s）后移除、自动回落到"继续接入 X/Y"。解决"点了取消界面一动不动像没反应"。
     */
    private val _cancellingAlbums = MutableStateFlow<Set<String>>(emptySet())
    val cancellingAlbums: StateFlow<Set<String>> = _cancellingAlbums

    /**
     * 云相册意图状态（albumDriveId/相册名 → PINNED/RELEASED），**可观察**。
     *
     * 此前 `localCloudState` 只存盘（`media_sync_state.json`），UI 读不到"当前值"——只能靠操作后
     * 整体刷新，角标不会实时变。这里暴露成 StateFlow，[refreshCloudAlbumState] 在固定/释放/取消接入/
     * 载入相册后刷新；图标据此画"已固定/已释放"。
     */
    private val _cloudAlbumStateFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    val cloudAlbumStateFlow: StateFlow<Map<String, String>> = _cloudAlbumStateFlow

    /** 从磁盘读一次本地云意图状态并推给 UI（固定/释放/取消接入后调用）。 */
    fun refreshCloudAlbumState() {
        _cloudAlbumStateFlow.value = ConfigManager.readMediaSyncState().localCloudState.toMap()
    }

    // ==================== 云媒体动作：释放空间 / 删除云端（P2b） ====================

    /** 释放空间（图片级）：删除选中图片的本地文件、云端保留（不改相册级 RELEASED 意图）。发起即退出多选。 */
    fun releaseSelectedImages(images: List<ImageItem>) {
        selectionManager.exitSelectionMode()
        mediaCloudActions.releaseImages(images) {
            refreshCloudAlbumState()
            refreshMedia()
            // 重跑 applyCached 让刚释放的图**当场**变回云占位（否则内存云清单停在过滤后的旧快照，
            // 要重启才恢复——真机反馈）。
            refreshCloudInventory()
            loadAlbumData()
        }
    }

    /** 释放空间（相册级）：删本地文件、云端保留。 */
    fun releaseSpaceForAlbum(album: Album, opToken: String? = null) {
        selectionManager.exitSelectionMode()
        val locals = mediaContentManager.getImagesByAlbumId(album.id, SortConfig()).filterNot { it.isCloudOnly }
        mediaCloudActions.releaseSpace(album, locals, opToken) {
            refreshCloudAlbumState() // 意图状态变了，让角标实时变"已释放"
            refreshCloudInventory()
            loadAlbumData()
        }
    }

    /** 主页相册多选：把选中的已接入相册逐个**固定到设备**（持续下载保持同步）。 */
    fun pinSelectedAlbumsToDevice() {
        val targets = selectedAlbumsProvider().filter { mediaContentManager.isCloudLinked(it) }
        if (targets.isEmpty()) {
            notify("所选相册未接入云端")
            return
        }
        selectionManager.exitSelectionMode()
        // 即时反馈：整册下载较多时，先告诉用户"开始了"，按钮随后变"取消固定"。
        // 操作链 token：本条「正在固定…」与各相册的固定结果共享。
        val opToken = "pin:" + batchOpTokenOf(targets.joinToString(",") { it.name })
        notifyOp("正在固定 ${targets.size} 个相册到本机…", opToken)
        targets.forEach { pinAlbumToDevice(it, opToken) }
    }

    /** 主页相册多选：把选中的已固定相册逐个**取消固定**（保留本地文件、停止自动回拉）。 */
    fun unpinSelectedAlbumsFromDevice() {
        val targets = selectedAlbumsProvider().filter { mediaContentManager.isCloudLinked(it) }
        if (targets.isEmpty()) {
            notify("所选相册未接入云端")
            return
        }
        selectionManager.exitSelectionMode()
        // 操作链 token：本条「正在取消固定…」与各相册的结果共享。
        val opToken = "unpin:" + batchOpTokenOf(targets.joinToString(",") { it.name })
        notifyOp("正在取消固定 ${targets.size} 个相册…", opToken)
        targets.forEach { album ->
            mediaCloudActions.unpinAlbum(album, opToken) {
                refreshCloudAlbumState()
                loadAlbumData()
            }
        }
    }

    /** 主页相册多选：把选中的已接入相册逐个**释放空间**（删本地、云端保留）。 */
    fun releaseSelectedAlbumsSpace() {
        val targets = selectedAlbumsProvider().filter { mediaContentManager.isCloudLinked(it) }
        if (targets.isEmpty()) {
            notify("所选相册未接入云端")
            return
        }
        selectionManager.exitSelectionMode()
        // 操作链 token：本条「正在释放…」与各相册的释放结果共享。
        val opToken = "release-batch:" + batchOpTokenOf(targets.joinToString(",") { it.name })
        notifyOp("正在释放 ${targets.size} 个相册的本地空间…", opToken)
        targets.forEach { releaseSpaceForAlbum(it, opToken) }
    }

    /**
     * 重跑一次云端清单刷新并重建内存云图表（`MediaCloudRepository.refresh` → `applyCached`）。
     * 释放/取消固定等改变"本地↔云端"关系的操作后调用，让云占位当场回来。
     */
    private fun refreshCloudInventory() {
        scope.launch(Dispatchers.IO) {
            runCatching {
                com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(
                    context, mediaContentManager
                ).refresh()
            }
            withContext(Dispatchers.Main) { loadAlbumData() }
        }
    }

    /**
     * 正在删除云端备份的相册名（可观察），设置页按钮据此显示"删除中…"并禁用。
     */
    private val _deletingBackups = MutableStateFlow<Set<String>>(emptySet())
    val deletingBackups: StateFlow<Set<String>> = _deletingBackups

    /** 删除云端备份（取消接入），设置页云空间面板用。 */
    fun deleteCloudBackup(album: Album) {
        // 立即反馈：按钮"删除中…" + 提示条（否则点了确认后界面毫无变化 —— 真机反馈）。
        _deletingBackups.value = _deletingBackups.value + album.name
        // 操作链 token：本条「正在删除…的云端备份…」与 [MediaCloudActions] 的结果提示共享。
        val opToken = "del-cloud:" + batchOpTokenOf(album.name)
        notifyOp("正在删除「${album.name}」的云端备份…", opToken)
        deleteBackupRunner(album, opToken) {
            scope.launch(Dispatchers.IO) {
                // **重建内存云清单**：deleteCloudAlbum 只清了磁盘状态，设置页读的是内存
                // `cloudAlbums`/`cloudAlbumNames`，不 refresh 就会一直显示旧卡（真机 bug：重启才消失）。
                cloudInventorySync()
                withContext(Dispatchers.Main) {
                    _deletingBackups.value = _deletingBackups.value - album.name
                    refreshCloudAlbumState()
                    refreshCloudPendingAttach()
                    loadAlbumData()
                }
            }
        }
    }

    /** 固定到本机（相册级）：下载云端内容并持续保持。 */
    fun pinAlbumToDevice(album: Album, opToken: String? = null) {
        // onPinned：写盘 PINNED 后**立即**触发（下载开始前），让按钮当场变"取消固定"；
        // 否则下载整册期间文案仍停在"固定到设备"（真机反馈）。
        mediaCloudActions.pinAlbum(album, onPinned = { refreshCloudAlbumState() }, opToken = opToken) {
            // 下载完的收尾与直接下载云图共用同一套（[reloadAfterCloudBatch]），避免两处口径分叉。
            reloadAfterCloudBatch()
        }
    }

    /**
     * 云图缩略图 uri → 原图本地文件（阻塞下载/已缓存）。供查看器放大超档时拉原图。
     * 依赖 [com.example.yumoflatimagemanager.sync.media.CloudViewUriMap]（openCloudImage 时登记 thumbUri→remoteId）。
     */
    fun resolveCloudOriginal(thumbUri: Uri): java.io.File? {
        val remoteId = com.example.yumoflatimagemanager.sync.media.CloudViewUriMap.remoteIdOf(thumbUri.toString())
            ?: return null
        val dir = java.io.File(context.cacheDir, "cloud_view").apply { mkdirs() }
        val sink = java.io.File(dir, "full_${remoteId.hashCode()}.img")
        if (sink.exists() && sink.length() > 0) return sink
        // 原图按 remoteId 归属账号/服务商路由（Item 377 阶段 4b）；无账号行时退回旧 Graph 口径。
        val acct = com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting.accountIdForRemoteId(remoteId, context)
        if (acct != null) {
            val provider = com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting.providerOf(acct, context)
                ?: com.example.yumoflatimagemanager.data.cloud.CloudProvider.ONEDRIVE
            val client = com.example.yumoflatimagemanager.sync.media.CloudDriveClients.forProvider(provider, acct)
            val ok = runBlocking {
                client.downloadFileRanged(remoteId, sink) is com.example.yumoflatimagemanager.sync.media.CloudDriveResult.Ok
            }
            return if (ok && sink.exists()) sink else null
        }
        val token = runCatching { runBlocking { com.example.yumoflatimagemanager.auth.MsalAuthManager.acquireTokenSilentSuspend() } }
            .getOrNull() ?: return null
        // 大原图（查看器放大才拉）：直链 + 按大小自动 Range 并行（>10MB 才真并行，小图单流无额外开销）。
        return if (com.example.yumoflatimagemanager.graph.GraphClientManager
                .downloadFileRangedBlocking(token, remoteId, sink)) sink else null
    }

    /**
     * 打开未下载的云视频：取 `@microsoft.graph.downloadUrl` 直链，回调其 uri 供 ExoPlayer 在线
     * 边下边播（Range 请求触发分段）。直链约 1 小时过期；播放失败需重新调用取新链。
     */
    fun openCloudVideo(image: ImageItem, onReady: (Uri?) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val remoteId = image.remoteId
            val acct = com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting.accountIdForRemoteId(remoteId, context)
            if (remoteId == null) {
                withContext(Dispatchers.Main) { onReady(null) }
                return@launch
            }
            val url: String? = if (acct != null) {
                val provider = com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting.providerOf(acct, context)
                    ?: com.example.yumoflatimagemanager.data.cloud.CloudProvider.ONEDRIVE
                val client = com.example.yumoflatimagemanager.sync.media.CloudDriveClients.forProvider(provider, acct)
                when (val r = client.getDownloadUrl(remoteId)) {
                    is com.example.yumoflatimagemanager.sync.media.CloudDriveResult.Ok -> r.value
                    is com.example.yumoflatimagemanager.sync.media.CloudDriveResult.Err -> {
                        android.util.Log.w("CloudMediaOrchestrator", "直链失败 ${r.error.httpCode()} ${r.error.describe()}")
                        null
                    }
                }
            } else {
                val token = com.example.yumoflatimagemanager.auth.MsalAuthManager.acquireTokenSilentSuspend()
                if (token == null) null
                else com.example.yumoflatimagemanager.graph.GraphClientManager.getDownloadUrl(token, remoteId)
            }
            android.util.Log.i("CloudMediaOrchestrator", "openCloudVideo remoteId=$remoteId url=${url?.take(60)}")
            if (url != null) {
                com.example.yumoflatimagemanager.sync.media.CloudViewUriMap.registerVideo(url)
            }
            withContext(Dispatchers.Main) {
                onReady(url?.let { Uri.parse(it) })
            }
        }
    }

    /** 云图已缓存缩略图（网格档）的本地 uri；未缓存返回 null。供查看器相邻页填充。 */
    fun cachedCloudThumbUri(image: ImageItem): Uri? {
        val remoteId = image.remoteId ?: return null
        val eTag = com.example.yumoflatimagemanager.sync.media.CloudThumbIndex.eTagOf(remoteId)
        val f = com.example.yumoflatimagemanager.sync.media.CloudThumbCache
            .cached(context, remoteId, eTag, com.example.yumoflatimagemanager.sync.media.CloudThumbCache.SIZE_GRID)
            ?: return null
        return Uri.fromFile(f)
    }

    /**
     * 打开未下载的云图（两档）：先给大档缩略图秒开（[onThumb]），同时后台取原图，
     * 到达即回调 [onFull] 供无缝替换。见 ADR 0031"两档缩略图"。
     *
     * 说明：本项目查看器刻意禁用"放大触发动态分辨率切换"（避免回弹，见 PhotoViewerActivity
     * setupZoomListener 注释），故这里用"秒开缩略图 + 后台并行拉原图、到达即替换"实现两档，
     * 不依赖放大动作、无回弹风险。
     */
    fun openCloudImage(
        image: ImageItem,
        onThumb: (Uri?) -> Unit,
        onFull: (Uri?) -> Unit = {},
        /** 是否需要后台拉原图。默认 false：只有确实要"两档"的调用方（查看器）才开，避免白占带宽。 */
        wantFull: Boolean = false
    ) {
        scope.launch(Dispatchers.IO) {
            val remoteId = image.remoteId
            if (remoteId == null) {
                withContext(Dispatchers.Main) { onThumb(null); onFull(null) }
                return@launch
            }
            val eTag = com.example.yumoflatimagemanager.sync.media.CloudThumbIndex.eTagOf(remoteId)
            val cache = com.example.yumoflatimagemanager.sync.media.CloudThumbCache

            // 1) **优先复用网格档缓存**（网格显示时已落盘）→ 立即回调，**不联网、不阻塞**。
            //    真机反馈：此前无条件 ensure(SIZE_VIEW)（token + HTTP + 写盘）才打开，明显滞后。
            var thumb = cache.cached(context, remoteId, eTag, cache.SIZE_GRID)
            // 2) 网格档没缓存 → 退而求其次看大档缓存
            if (thumb == null) thumb = cache.cached(context, remoteId, eTag, cache.SIZE_VIEW)
            if (thumb != null) {
                com.example.yumoflatimagemanager.sync.media.CloudViewUriMap
                    .register(Uri.fromFile(thumb).toString(), remoteId)
                withContext(Dispatchers.Main) { onThumb(Uri.fromFile(thumb)) }
            } else {
                // 3) 两档都没缓存 → 才拉大档（冷启动首次打开）
                val fetched = cache.ensure(context, remoteId, eTag, cache.SIZE_VIEW)
                if (fetched != null) {
                    com.example.yumoflatimagemanager.sync.media.CloudViewUriMap
                        .register(Uri.fromFile(fetched).toString(), remoteId)
                }
                withContext(Dispatchers.Main) { onThumb(fetched?.let { Uri.fromFile(it) }) }
            }

            // 4) 原图：仅当调用方**确实要**（wantFull）才后台拉，避免白占带宽。
            if (wantFull) {
                val acct = com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting.accountIdForRemoteId(remoteId, context)
                val dir = java.io.File(context.cacheDir, "cloud_view").apply { mkdirs() }
                val sink = java.io.File(dir, "full_${remoteId.hashCode()}.img")
                val ok = sink.exists() || if (acct != null) {
                    val provider = com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting.providerOf(acct, context)
                        ?: com.example.yumoflatimagemanager.data.cloud.CloudProvider.ONEDRIVE
                    val client = com.example.yumoflatimagemanager.sync.media.CloudDriveClients.forProvider(provider, acct)
                    client.downloadFile(remoteId, sink) is com.example.yumoflatimagemanager.sync.media.CloudDriveResult.Ok
                } else {
                    val token = com.example.yumoflatimagemanager.auth.MsalAuthManager.acquireTokenSilentSuspend()
                    token != null && com.example.yumoflatimagemanager.graph.GraphClientManager
                        .downloadFile(token, remoteId, sink) is com.example.yumoflatimagemanager.graph.GraphResult.Ok
                }
                withContext(Dispatchers.Main) {
                    onFull(if (ok && sink.exists()) Uri.fromFile(sink) else null)
                }
            }
        }
    }

    /** 手动/自动触发一次云媒体同步：先双向 reconcile（上/下/冲突），再刷新清单到 UI。 */
    fun refreshCloudMedia() {
        // 操作链 token：本条「正在同步云媒体…」与它的结果提示共享。
        val opToken = "sync:" + batchOpTokenOf("reconcile")
        notifyOp("正在同步云媒体…", opToken)
        // 一路媒体活动（设置页进度条据此显示"同步中"）。总量未知 → 用不定长进度。
        val activityId = "reconcile"
        com.example.yumoflatimagemanager.sync.media.MediaActivityTracker.begin(
            activityId, com.example.yumoflatimagemanager.sync.media.MediaActivityTracker.Kind.SYNC, total = 0
        )
        scope.launch(Dispatchers.IO) {
          try {
            val r = runCatching {
                com.example.yumoflatimagemanager.sync.media.MediaSyncReconciler(
                    context, mediaContentManager
                ).runOnce(mediaContentManager.allImages)
            }.getOrNull()
            com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(
                context, mediaContentManager
            ).refresh()
            withContext(Dispatchers.Main) {
                notifyOp(
                    if (r == null) "云媒体同步失败"
                    else if (r.first == 0 && r.second == 0) "云媒体已是最新"
                    else "云媒体同步完成：上传 ${r.first}，下载 ${r.second}",
                    if (r == null) null else opToken
                )
                loadAlbumData()
            }
          } finally {
            withContext(Dispatchers.Main) {
                com.example.yumoflatimagemanager.sync.media.MediaActivityTracker.finish(activityId)
            }
          }
        }
    }

    /** 把选中的本地相册接入云端：上传其全部图片，完成后刷新云相册清单。 */
    fun attachSelectedAlbumsToCloud(accountId: String? = null) {
        val all = selectedAlbumsProvider()
        // 可接入判定统一走 isAttachable（与 UI 置灰口径同一处）。
        val selected = all.filter {
            com.example.yumoflatimagemanager.sync.media.isAttachable(it)
        }
        android.util.Log.i(
            "CloudMediaOrchestrator",
            "接入云端：选中 ${all.size} 个，可接入 ${selected.size} 个"
        )
        if (selected.isEmpty()) {
            notify("请选择本地相册（相机/截图/录屏等系统相册不参与接入）")
            return
        }
        val albums = selected.associate { album ->
            album.id to mediaContentManager.getImagesByAlbumId(album.id, SortConfig())
        }
        attachRunner(albums, accountId) {
            // 上传完成后必须**刷新云端清单**（只 loadAlbumData 只重扫本地，新云相册不会出现——
            // 真机实测："接入成功但设置页/主页看不到"的直接原因）。
            scope.launch(Dispatchers.IO) {
                cloudInventorySync()
                refreshCloudPendingAttach()
                withContext(Dispatchers.Main) { loadAlbumData() }
            }
        }
    }

    /**
     * 取消选中相册**正在进行的接入上传**（打断上传；已上传的保留，可续传）。
     * 与 [detachSelectedAlbumsFromCloud]（删云端目录）不同：这里不动云端已上传文件。
     */
    fun cancelSelectedAlbumsAttach() {
        val names = selectedAlbumsProvider()
            .filterNot { it.type == AlbumType.MAIN }
            .map { it.id }
        if (names.isEmpty()) return
        // **立即**给反馈：按钮变"取消中…" + 提示条，别让用户以为没点上（真机反馈）。
        _cancellingAlbums.value = _cancellingAlbums.value + names.toSet()
        // 操作链 token：本条「正在取消接入…」与它的结果提示共享。
        val opToken = "cancel-attach:" + batchOpTokenOf(names.joinToString(","))
        notifyOp("正在取消接入…", opToken)
        val jobs = cancelAttachRunner(names)
        scope.launch(Dispatchers.IO) {
            // 最多等 10 秒：阻塞 IO 请求不响应取消，只能等其返回；卡太久也不能无限转圈。
            val finished = runCatching {
                withTimeoutOrNull(10_000) { jobs.joinAll(); true } ?: false
            }.getOrDefault(false)
            cloudInventorySync()
            refreshCloudPendingAttach()
            refreshCloudAlbumState()
            withContext(Dispatchers.Main) {
                _cancellingAlbums.value = _cancellingAlbums.value - names.toSet()
                notifyOp(
                    if (finished) "已取消接入（已上传的保留，可继续接入）"
                    else "已停止后续上传（剩余的正在收尾，已上传的保留）",
                    if (finished) opToken else null
                )
                loadAlbumData()
            }
        }
    }

    /**
     * 取消选中的相册接入云端：删除其**云端备份目录**（本地文件保留 → 退回纯本地相册）。
     * 与"删除相册"（两端都删）不同；复用 [MediaCloudActions.deleteCloudAlbumAwait]。
     */
    fun detachSelectedAlbumsFromCloud() {
        val selected = selectedAlbumsProvider().filter {
            it.type != AlbumType.MAIN &&
                (it.cloudDriveId != null || mediaContentManager.isCloudLinked(it))
        }
        if (selected.isEmpty()) {
            notify("所选相册未接入云端")
            return
        }
        scope.launch(Dispatchers.IO) {
            // **先取消在飞接入**：否则上传器会把即将被删掉的云端目录又建回来。
            val jobs = cancelAttachRunner(selected.map { it.id })
            runCatching { jobs.joinAll() }
            var ok = 0
            for (album in selected) {
                if (detachAlbumRunner(album)) ok++
            }
            // 删完刷新云端清单 + 本地列表，卡片会退回纯本地态
            cloudInventorySync()
            refreshCloudPendingAttach()
            val done = ok
            withContext(Dispatchers.Main) {
                notify(if (done > 0) "已删除 $done 个相册的云端备份（本地保留）" else "删除云端备份失败")
                // 删除已完成，此刻才清理选择态（顺序固定，勿上移）
                exitSelectionAfterDetach()
                refreshCloudAlbumState()
                loadAlbumData()
            }
        }
    }
    /** 操作链 token：标签哈希 + 时间戳，保证每批唯一，用户的"点掉一次"不误伤下一次操作。 */
    private fun batchOpTokenOf(label: String): String =
        label.hashCode().toUInt().toString(16) + "@" + System.nanoTime().toString(16)
}
