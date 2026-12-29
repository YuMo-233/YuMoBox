package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.auth.CloudTokenSource
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CloudMediaSyncConfig
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import com.example.yumoflatimagemanager.media.FileOperationManager
import com.example.yumoflatimagemanager.media.FileRenameManager
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.media.MediaManager
import com.example.yumoflatimagemanager.media.TimeMetadataUpdater
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.sync.SyncConcurrency
import com.example.yumoflatimagemanager.sync.forEachConcurrent
import com.example.yumoflatimagemanager.utils.SyncRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import com.example.yumoflatimagemanager.data.cloud.CloudIntentKeys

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
        config: CloudMediaSyncConfig = ConfigManager.readCloudMediaSyncConfig(),
        accountId: String? = null
    ): Pair<Int, Int> =
        withContext(Dispatchers.IO) {
            if (!config.enabled) return@withContext 0 to 0
            // 按账号路由（Item 377 阶段 2b）：显式传入的账号优先，否则落默认 OneDrive 账号；
            // 库里还没有账号行（旧档）时保持旧的默认 MSAL 账号口径。
            val acct = accountId ?: CloudAccountRouting.defaultOneDriveAccountId(context)
            val token = (if (acct != null) CloudTokenSource.accessTokenOrNull(acct)
                         else MsalAuthManager.acquireTokenSilentSuspend())
                ?: return@withContext 0 to 0

            // **上传通道互斥**：reconcile 是机会式后台任务，拿不到（接入/释放前上传正在传）就
            // 整轮让路、绝不等——否则会与那些上传对同一文件各建会话 → 409（真机只有大图失败）。
            if (!MediaUploadGate.tryAcquire()) {
                Log.i(TAG, "上传通道被占用（接入/手动上传中），本轮同步让路，下轮再补")
                return@withContext 0 to 0
            }
            try {

            // 先刷云端清单（写缓存）。**返回 true 才说明本轮清单权威**——只有权威时才允许
            // "云端为准→删本地"（见 P0-5），避免一次失败/降级的 delta 误删本地照片。
            val remoteAuthoritative = MediaCloudInventory.refresh(context, acct)
            val state = ConfigManager.readMediaSyncState(acct)

            // 墓碑过期清理（防无限增长）：每轮 reconcile 顺带 prune 一次。
            runCatching {
                val pruned = MediaDeletionTomb.pruned(state.deletedMedia, System.currentTimeMillis())
                if (pruned.size != state.deletedMedia.size) {
                    ConfigManager.updateMediaSyncState(acct) { st -> st.deletedMedia = pruned }
                }
            }

            val root = SyncRoot.ROOT_NAME

            var uploaded = 0
            var downloaded = 0
            // 落点收集（并发安全）：本相册处理完一次批量写盘，取代每张 2 次整份 JSON 读写。
            val locations = java.util.concurrent.ConcurrentHashMap<String, String>()

            // 云端把目录改名时（delta 记为同 id 换名），reconcile 每轮开头让本地目录跟随改名，
            // 否则本地旧名目录匹配落空 → 云图判"仅云端有" → 重复下载（审查 P0-6）。
            applyPendingRenames(acct)

            // 私密相册的本地图不在 allLocalImages 里（走独立支路 allPrivateImages）。若不补，已接入的
            // 私密相册其本地图会被误判"仅云端有" → 反复重复下载（审查 P0-1 的连带面）。
            val privateImages = runCatching {
                SecureModeManager.getPrivateAlbumIds(context).flatMap { pid ->
                    val dotDir = SecureModeManager.resolvePrivateAlbumDir(context, pid)
                    if (!dotDir.exists()) emptyList()
                    else MediaManager.loadImagesFromPrivateFolder(context, dotDir.absolutePath, pid)
                }
            }.getOrDefault(emptyList())
            val allLocal = if (privateImages.isEmpty()) allLocalImages else allLocalImages + privateImages

            // 落点表（remoteId → 本机路径键）：用于判定"本地图是否曾上云"。云端清单里没有、但这里
            // 有记录的 → 被外部删了（P0-5）。每轮读一次，上传/下载成功后增量更新。
            val locationByRemote = state.downloadedLocations
                .mapValues { (_, loc) -> CloudTagLinker.pathKeyOf(context, loc) }
            val keyToRemote = locationByRemote.entries.associate { (rid, key) -> key to rid }

            // 未完成接入的相册：**跳过**（用户决策：被杀等同取消，不自动续传）。
            // 若不跳过，Worker 每 15 分钟会因"云端已有同名目录"判成已接入而自动补传，违背用户意图。
            val pendingAttachNames = state.pendingAttach.keys.toSet()

            // 只处理已接入相册（缓存里的云端相册）。相册外层保持串行（各相册独立 plan，且要读同一 state）。
            for (cached in state.albums.values.toList()) {
                val albumName = cached.name
                if (albumName in pendingAttachNames) {
                    Log.i(TAG, "跳过未完成接入的相册：$albumName（等用户继续接入）")
                    continue
                }
                val remoteByName = cached.images.associateBy { it.name }
                // 意图键（PINNED/RELEASED）统一用相册稳定 id（cloud_<driveId>，ADR 0057）。
                val intentKey = CloudIntentKeys.canonicalAlbumKey(cached.cloudDriveId, albumName)
                val released = state.localCloudState[intentKey] == MediaCloudActions.STATE_RELEASED
                val pinned = state.localCloudState[intentKey] == MediaCloudActions.STATE_PINNED

                val localImages = allLocal.filter { it.albumId == albumName && !it.isCloudOnly }
                val localByName = localImages.mapNotNull { img ->
                    img.name?.let { it to img }
                }.toMap()
                val localCapture = localByName.mapValues { it.value.captureTime }
                // 本地文件名 → 已上云 remoteId（供 Planner 区分"新增"与"外部删除"）
                val localRemoteIds = localByName.mapNotNull { (n, img) ->
                    imgRemoteId(img, keyToRemote)?.let { n to it }
                }.toMap()

                val diskNames = localFileNamesOnDisk(albumName)
                // 删除墓碑：本相册下本机明确删过的文件名 → 绝不回拉（"删了又回来"的根治）。
                val albTombKeys = MediaDeletionTomb.keysForAlbum(state.deletedMedia, intentKey)
                val plan = MediaSyncPlanner.plan(
                    local = localCapture,
                    remote = remoteByName,
                    albumReleased = released,
                    // 相册被固定，或本机"自动下载云端独有的图"开启时才自动下拉
                    autoDownloadCloudOnly = pinned || config.autoDownloadCloudOnly,
                    localRemoteIds = localRemoteIds,
                    remoteAuthoritative = remoteAuthoritative,
                    localOnDiskNames = diskNames,
                    tombstonedNames = albTombKeys
                )
                // 诊断日志：定位"立即/后台同步为何没上传/没下载"（pinned/released 意图、plan 各动作数、清单/本地规模）。
                val planUpload = plan.count { it is MediaSyncPlanner.Plan.Upload }
                val planDownload = plan.count { it is MediaSyncPlanner.Plan.Download }
                val planDelLocal = plan.count { it is MediaSyncPlanner.Plan.DeleteLocal }
                Log.i(
                    TAG,
                    "相册[$albumName] pinned=$pinned released=$released 云端=${remoteByName.size} 本地=${localByName.size} " +
                        "磁盘=${diskNames.size} → plan: 上传$planUpload 下载$planDownload 删本地$planDelLocal " +
                        "(autoDL=${pinned || config.autoDownloadCloudOnly})"
                )

                // 相册内动作并行（下载/上传互相独立）。计数用原子量，落点收集到共享 map。
                val up = java.util.concurrent.atomic.AtomicInteger(0)
                val down = java.util.concurrent.atomic.AtomicInteger(0)
                val deletedLocal = java.util.concurrent.atomic.AtomicInteger(0)
                val uploadedLocations = java.util.concurrent.ConcurrentHashMap<String, String>()
                plan.forEachConcurrent(SyncConcurrency.RECONCILE) { action ->
                    when (action) {
                        is MediaSyncPlanner.Plan.Upload -> {
                            val img = localByName[action.name]
                            if (img != null) {
                                // 乐观锁：同名云端条目已有 eTag 时带 If-Match，云端若已被别处改则 412，
                                // 不覆盖（以云端为准，审查 P0-8）。
                                val cachedEtag = remoteByName[action.name]?.eTag?.takeIf { it.isNotBlank() }
                                uploadOne(acct, root, albumName, img, cachedEtag)?.let { newId ->
                                    up.incrementAndGet()
                                    uploadedLocations[newId] = img.uri.toString()
                                }
                            }
                        }
                        is MediaSyncPlanner.Plan.Download -> {
                            val cachedImg = remoteByName[action.name]
                            val remoteSize = cachedImg?.size ?: 0L
                            if (downloadOne(
                                    token, albumName, action.name, action.remoteId,
                                    action.remoteCaptureMillis, cachedImg?.captureTrusted == true,
                                    cachedImg?.lastModifiedMillis ?: 0, cachedImg?.isVideo == true,
                                    remoteSize, locations, acct
                                )
                            ) {
                                down.incrementAndGet()
                            }
                        }
                        is MediaSyncPlanner.Plan.DeleteLocal -> {
                            // 云端为准：云端已无此图 → 删本地副本（P0-5）
                            val img = localByName[action.name]
                            if (img != null && deleteLocalCopy(img)) deletedLocal.incrementAndGet()
                        }
                        is MediaSyncPlanner.Plan.DeleteRemote -> Unit // 自动删除暂不开放（安全）
                    }
                }
                uploaded += up.get()
                downloaded += down.get()
                if (deletedLocal.get() > 0) {
                    Log.i(TAG, "云端为准：相册 $albumName 跟随删除本地 ${deletedLocal.get()} 张")
                }
                // 上传成功的图也登记落点（与下载同表，供下轮 P0-5 判据使用）。
                locations.putAll(uploadedLocations)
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
                MediaCloudInventory.refresh(context, acct) // 结果写回缓存
            }
            uploaded to downloaded
            } finally {
                MediaUploadGate.release()
            }
        }

    /** 上传一张图；成功返回其云端 remoteId（供调用方登记落点），失败返回 null。 */
    private suspend fun uploadOne(
        accountId: String?, root: String, albumName: String, img: ImageItem, ifMatch: String? = null
    ): String? = CloudMediaUploadCore.uploadMediaItem(context, accountId, root, albumName, img, ifMatch)

    /**
     * 本地磁盘上该相册目录里实际存在的文件名（用于抑制"仅云端有→下载"的误判）。
     * **只读探测**：私密用 [SecureModeManager.resolvePrivateAlbumDir]（**不用 ensure，避免误建空目录**），
     * 公开用相册物理路径；目录不存在返回空集。排除 `.nomedia`。
     */
    private fun localFileNamesOnDisk(albumName: String): Set<String> {
        val isPrivate = SecureModeManager.isAlbumPrivate(context, albumName)
        val dir = if (isPrivate) {
            SecureModeManager.resolvePrivateAlbumDir(context, albumName)
        } else {
            File(FileOperationManager.getAlbumPhysicalPath(context, albumName, false))
        }
        if (!dir.isDirectory) return emptySet()
        return dir.listFiles()
            ?.asSequence()
            ?.filter { it.isFile && it.name != ".nomedia" }
            ?.map { it.name }
            ?.toSet()
            ?: emptySet()
    }

    /** 取某本地图片已上云的 remoteId：优先图自带 remoteId，否则用落点表按磁盘路径反查。 */
    private fun imgRemoteId(img: ImageItem, keyToRemote: Map<String, String>): String? {
        img.remoteId?.let { return it }
        val key = CloudTagLinker.pathKeyOf(context, img.uri.toString())
        return keyToRemote[key]
    }

    /** 删除本地副本（云端为准语义）。与 MediaCloudActions.deleteLocal 同口径。 */
    private fun deleteLocalCopy(img: ImageItem): Boolean = try {
        val f = if (img.uri.scheme == "file") img.uri.path?.let { File(it) } else null
        if (f != null && f.exists()) f.delete()
        else context.contentResolver.delete(img.uri, null, null) > 0
    } catch (e: Exception) {
        Log.w(TAG, "删除本地副本失败 ${img.uri}: ${e.message}")
        false
    }

    /**
     * 让本地目录跟随云端改名（P0-6）。对每个挂起的改名：
     * - 公开相册：`FileRenameManager.renameFolder`；
     * - 私密相册：改 `.旧名`→`.新名` 并同步更新私密清单（否则私密变明文）。
     * 改名失败仅记日志（下轮全量会重新纠正），不阻断 reconcile。
     */
    private suspend fun applyPendingRenames(accountId: String?) {
        val state = ConfigManager.readMediaSyncState(accountId)
        if (state.pendingRenames.isEmpty()) return
        val changed = HashMap<String, String>()
        for ((driveId, oldName) in state.pendingRenames.toMap()) {
            val cached = state.albums[driveId] ?: continue
            val newName = cached.name
            if (newName == oldName || newName.isBlank() || oldName.isBlank()) { changed[driveId] = oldName; continue }
            val isPrivate = SecureModeManager.isAlbumPrivate(context, oldName)
            val oldDir = if (isPrivate) SecureModeManager.resolvePrivateAlbumDir(context, oldName)
                         else File(FileOperationManager.getAlbumPhysicalPath(context, oldName, false))
            val newFolderName = if (isPrivate) ".$newName" else newName
            if (oldDir.exists()) {
                val ok = FileRenameManager.renameFolder(context, oldDir.absolutePath, newFolderName)
                if (ok) {
                    if (isPrivate) {
                        SecureModeManager.removePrivateAlbum(context, oldName)
                        SecureModeManager.addPrivateAlbum(context, newName)
                    }
                    changed[driveId] = oldName // 已处理
                    Log.i(TAG, "本地跟随云端改名：$oldName → $newName（私密=$isPrivate）")
                } else {
                    Log.w(TAG, "本地跟随改名失败（保留待下轮）：$oldName → $newName")
                    continue // 保留 pendingRenames，下轮重试
                }
            } else {
                changed[driveId] = oldName // 本地目录不存在 → 无需改名，标记已处理
            }
        }
        if (changed.isNotEmpty()) {
            // 事务写：只清已处理的 pendingRenames，不覆盖别的写方。
            ConfigManager.updateMediaSyncState(accountId) { st ->
                changed.keys.forEach { st.pendingRenames.remove(it) }
            }
        }
    }

    /**
     * 下载一张云图（reconcile 自动下拉）：落盘 + 时间写回 + 私密缓存，统一走 [CloudMediaDownloadCore]。
     * 用 [CloudMediaDownloadCore.DownloadPolicy.SKIP_IF_EXISTS]（本地优先，绝不覆盖；0 字节视为半截重下）。
     * @return true=本次真的下下来了（新文件）；false=已存在跳过或失败。
     */
    private suspend fun downloadOne(
        token: String, albumName: String, name: String, remoteId: String,
        captureMillis: Long, captureTrusted: Boolean, cloudModifiedMillis: Long, isVideo: Boolean,
        @Suppress("UNUSED_PARAMETER") remoteSize: Long, locations: MutableMap<String, String>,
        accountId: String? = null
    ): Boolean {
        // 私密相册的云图必须落 `.名` 目录（含 `.nomedia`）。写死 isPrivate=false 时会落 `Pictures/名`
        // （无 .nomedia，被系统图库索引）→ 私密内容外泄（审查 P0-1）。
        val (dir, isPrivate) = CloudMediaDownloadCore.albumDir(context, albumName)
        val hint = TimeMetadataUpdater.CloudTimeHint(
            takenMillis = captureMillis, takenTrusted = captureTrusted,
            modifiedMillis = cloudModifiedMillis, isVideo = isVideo
        )
        return when (val r = CloudMediaDownloadCore.downloadOne(
            context = context, token = token, remoteId = remoteId, dir = dir, fileName = name,
            hint = hint, dirIsPrivate = isPrivate, policy = CloudMediaDownloadCore.DownloadPolicy.SKIP_IF_EXISTS,
            accountId = accountId
        )) {
            is CloudMediaDownloadCore.Result.Ok -> {
                // **不在此登记 cloudId 槽**（同上传）：文件在本地靠 path 命中。
                // 记录"已下载到本机"（downloadedIds + 落点）：刷新云清单时跳过云占位，避免同图重复显示。
                // 收集到共享 map，由调用方在相册处理完后一次批量写盘。
                locations[remoteId] = CloudMediaDownloadCore.locationOf(r.sink)
                true
            }
            is CloudMediaDownloadCore.Result.Skipped -> {
                locations[remoteId] = CloudMediaDownloadCore.locationOf(r.sink)
                false
            }
            is CloudMediaDownloadCore.Result.Failed -> false
        }
    }

    private companion object {
        const val TAG = "MediaSyncReconciler"
    }
}
