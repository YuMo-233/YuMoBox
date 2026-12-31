package com.example.yumoflatimagemanager.feature.cloud.manager

import android.content.Context
import android.net.Uri
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.sync.media.CloudMemberScope
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.cloud.CloudRef
import com.example.yumoflatimagemanager.sync.media.CloudDriveResult
import com.example.yumoflatimagemanager.sync.media.CloudThumbCache
import com.example.yumoflatimagemanager.sync.media.CloudThumbIndex
import com.example.yumoflatimagemanager.sync.media.CloudViewUriMap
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
    /** 仓库统一刷新活跃账号并重建内存云图表。 */
    private val cloudInventorySync: suspend () -> Unit = {
        com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(context, mediaContentManager).refresh()
    },
    /** 测试可注入单册处理。生产路径在等待其他任务前统一捕获所有成员。 */
    private val detachAlbumRunner: (suspend (Album) -> Boolean)? = null,
    /** 取消在飞接入上传：默认走 [MediaCloudUploader.cancelAttach]，返回被取消的 Job 供 join。 */
    private val cancelAttachRunner: (Collection<String>) -> List<kotlinx.coroutines.Job> = { names ->
        mediaCloudUploader.cancelAttach(names)
    },
    private val deleteBackupRunner: ((Album, String?, () -> Unit) -> Unit)? = null,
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
            val pending = runCatching {
                val accounts = com.example.yumoflatimagemanager.sync.media.MediaCloudInventory.accounts(context)
                val byAlbum = accounts.flatMap { account ->
                    ConfigManager.normalizeStaleAttachPhases(account.id)
                    ConfigManager.readPendingAttach(account.id).entries
                }.groupBy { it.key }
                byAlbum.mapNotNull { (album, rows) -> rows.singleOrNull()?.let { album to it.value } }.toMap()
            }.getOrDefault(emptyMap())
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
        _cloudAlbumStateFlow.value = ConfigManager.peekMediaSyncStateRoot().accounts.values
            .flatMap { it.localCloudState.entries }.filter { it.key.startsWith("cloud_v2.") }
            .associate { it.key to it.value }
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
            refreshMedia()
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
     * 用独立相册 ID 禁用正在操作的备份行，同名相册可独立处理。
     */
    private val _deletingBackups = MutableStateFlow<Set<String>>(emptySet())
    val deletingBackups: StateFlow<Set<String>> = _deletingBackups

    /** 删除云端备份（取消接入），设置页云空间面板用。 */
    fun deleteCloudBackup(album: Album) {
        if (album.id in _deletingBackups.value) return
        _deletingBackups.value = _deletingBackups.value + album.id
        val opToken = "del-cloud:" + batchOpTokenOf(album.id)
        AppMessageBus.showIndeterminate("正在核对「${album.name}」的本机副本…", opToken)
        val reload: () -> Unit = {
            scope.launch(Dispatchers.IO) {
                runCatching { cloudInventorySync() }
                withContext(Dispatchers.Main) {
                    _deletingBackups.value = _deletingBackups.value - album.id
                    refreshCloudAlbumState()
                    refreshCloudPendingAttach()
                    refreshMedia()
                    loadAlbumData()
                }
            }
        }
        if (deleteBackupRunner != null) {
            deleteBackupRunner.invoke(album, opToken, reload)
            return
        }
        scope.launch(Dispatchers.IO) {
            val done = runCatching {
                val target = CloudMemberScope.capture(album.id, album.cloudDriveId) ?: return@runCatching false
                cancelAttachRunner(listOf(album.id)).joinAll()
                mediaCloudActions.detachAwait(target)
            }.getOrDefault(false)
            notifyOp(if (done) "已取消接入，本机副本已保留"
                else "取消接入未完成，请核对本机和云端副本后重试", opToken)
            reload()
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
     * 放大时从缩略图反查登记时的服务商、账号和文件。
     */
    fun resolveCloudOriginal(thumbUri: Uri): java.io.File? {
        val ref = CloudViewUriMap.refOf(thumbUri.toString()) ?: return null
        return runBlocking { original(ref) }
    }

    private fun ImageItem.cloudRef(): CloudRef? = CloudUri.parse(uri)?.takeIf { it.remoteId == remoteId }

    private suspend fun original(ref: CloudRef): java.io.File? {
        val file = CloudThumbCache.originalFile(context, ref)
        if (file.isFile && file.length() > 0) return file
        val client = CloudThumbCache.clientFor(context, ref) ?: return null
        val result = client.downloadFileRanged(ref.remoteId, file)
        return file.takeIf { result is CloudDriveResult.Ok && it.isFile && it.length() > 0 }
    }

    /** 使用当前云图自己的账号获取视频直链。 */
    fun openCloudVideo(image: ImageItem, onReady: (Uri?) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val ref = image.cloudRef()
            val url = ref?.let {
                val result = CloudThumbCache.clientFor(context, it)?.getDownloadUrl(it.remoteId)
                (result as? CloudDriveResult.Ok)?.value
            }
            if (url != null) CloudViewUriMap.registerVideo(url)
            withContext(Dispatchers.Main) { onReady(url?.let { Uri.parse(it) }) }
        }
    }

    private fun previewUri(file: java.io.File, ref: CloudRef): Uri =
        Uri.fromFile(file).also { CloudViewUriMap.register(it.toString(), ref) }

    /** 只读查看器相邻页需要的缩略图，不触发网络读取。 */
    fun cachedCloudThumbUri(image: ImageItem): Uri? {
        val ref = image.cloudRef() ?: return null
        val file = CloudThumbCache.cached(context, ref, CloudThumbIndex.eTagOf(ref)) ?: return null
        return previewUri(file, ref)
    }

    fun openCloudImage(
        image: ImageItem,
        onThumb: (Uri?) -> Unit,
        onFull: (Uri?) -> Unit = {},
        wantFull: Boolean = false
    ) {
        scope.launch(Dispatchers.IO) {
            val ref = image.cloudRef()
            if (ref == null) {
                withContext(Dispatchers.Main) { onThumb(null); onFull(null) }
                return@launch
            }
            val thumb = CloudThumbCache.ensure(context, ref, CloudThumbIndex.eTagOf(ref))
                ?.let { previewUri(it, ref) }
            withContext(Dispatchers.Main) { onThumb(thumb) }
            if (wantFull) {
                val full = original(ref)?.let { Uri.fromFile(it) }
                withContext(Dispatchers.Main) { onFull(full) }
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
            val pending = mediaCloudActions.retryPendingDeletes()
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
                    else if (pending > 0) "还有 $pending 项云端删除待核对，请检查文件版本或重新取消接入"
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
     * 保留已上传文件，仍可以继续接入。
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

    /** 先核对每本相册的成员，再停止对应的接入任务。迟到的上传不能扩大清理范围。 */
    fun detachSelectedAlbumsFromCloud() {
        val selected = selectedAlbumsProvider().filter {
            it.type != AlbumType.MAIN &&
                (it.cloudDriveId != null || mediaContentManager.isCloudLinked(it))
        }
        if (selected.isEmpty()) {
            notify("所选相册未接入云端")
            return
        }
        val ids = selected.map { it.id }.toSet()
        if (_cancellingAlbums.value.any { it in ids }) return
        _cancellingAlbums.value = _cancellingAlbums.value + ids
        val token = "detach:" + batchOpTokenOf(ids.joinToString())
        AppMessageBus.showIndeterminate("正在核对并补齐本机副本…", token)
        scope.launch(Dispatchers.IO) {
            val done = runCatching {
                val cached = if (detachAlbumRunner == null) CloudAlbumBindings.snapshots() else emptyMap()
                val plans = selected.associateWith { CloudMemberScope.capture(it.id, it.cloudDriveId, cached) }
                cancelAttachRunner(ids).joinAll()
                selected.count { album ->
                    detachAlbumRunner?.invoke(album) ?: (plans[album]?.let { mediaCloudActions.detachAwait(it) } == true)
                }
            }.getOrDefault(0)
            runCatching { cloudInventorySync() }
            refreshCloudPendingAttach()
            withContext(Dispatchers.Main) {
                _cancellingAlbums.value = _cancellingAlbums.value - ids
                val pending = selected.size - done
                notifyOp(if (pending == 0) "已取消接入 $done 个相册，本机副本已保留"
                    else "已取消接入 $done 个相册，另有 $pending 个未完成，请核对副本后重试", token)
                if (pending == 0) exitSelectionAfterDetach()
                refreshCloudAlbumState()
                refreshMedia()
                loadAlbumData()
            }
        }
    }
    /** 操作链 token：标签哈希 + 时间戳，保证每批唯一，用户的"点掉一次"不误伤下一次操作。 */
    private fun batchOpTokenOf(label: String): String =
        label.hashCode().toUInt().toString(16) + "@" + System.nanoTime().toString(16)
}
