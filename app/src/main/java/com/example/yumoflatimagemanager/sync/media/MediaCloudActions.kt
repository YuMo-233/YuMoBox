package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.auth.CloudTokenSource
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.media.TimeMetadataUpdater
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.sync.forEachConcurrent
import com.example.yumoflatimagemanager.utils.SyncRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.example.yumoflatimagemanager.data.cloud.CloudIntentKeys
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapSyncRegistry

/**
 * 云媒体动作（阶段二 P2b），三个动作严格区分：
 *
 * - **释放空间**：本地删文件、**云端保留**（其他设备照常可见）。落 `localCloudState = RELEASED`。
 * - **删除**：原有的删除动作，对已接入云端的相册**同时删云端**（所有设备都看不见）。
 * - **删除云端（取消接入）**：设置页云空间面板里删除某相册的云端备份，本地保留 → 退回纯本地相册。
 *
 * **意图层（本类的存在理由）**：`RELEASED` 标记是本机意图的权威记录。未来接自动同步循环（P2c）时，
 * 除了比"本地有/无、云端有/无"，还要读这个标记——**绝不能**把"本地没了但云端有且标记为 RELEASED"
 * 判定成"本地删除 → 删云端"。那是数据真丢。配置同步那套"本地没了→删云端"的逻辑在这里**完全不适用**。
 */
class MediaCloudActions(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mediaContentManager: MediaContentManager,
    /** 标签仓库（cloudId 槽登记经它读写，业务层不直连 TagFileManager，见 ADR 0039）。 */
    private val tagRepo: com.example.yumoflatimagemanager.data.repo.TagRepository
    ) {

    /** 取某账号的令牌：显式账号走 [CloudTokenSource]（按账号缓存），无账号走默认账号口径。 */
    private suspend fun tokenFor(accountId: String?): String? =
        if (accountId == null) MsalAuthManager.acquireTokenSilentSuspend()
        else CloudTokenSource.accessTokenOrNull(accountId)

    /** 相册 → 归属账号（cloud_accounts.id）；解析不到返回 null（走默认账号口径）。 */
    private fun accountIdOfAlbum(album: Album): String? =
        CloudAccountRouting.accountIdForAlbum(album.name, album.cloudDriveId)

    /** 相册名 → 归属账号（云端目录 id 未知时按名字查落点表）。 */
    private fun accountIdOfAlbumName(albumName: String?): String? =
        CloudAccountRouting.accountIdForAlbum(albumName, null)

    /** 只查云端相册目录 id；失败按既有口径当 null（调用方跳过/判失败）。 */
    private suspend fun albumFolderIdOf(client: CloudDriveClient, albumName: String): String? =
        when (val r = client.findAlbumFolderId(albumName)) {
            is CloudDriveResult.Ok -> r.value
            is CloudDriveResult.Err -> {
                Log.w(TAG, "解析云端相册目录失败 $albumName: ${r.error.describe()}")
                null
            }
        }

    companion object {
        const val STATE_RELEASED = "RELEASED"
        /** 固定到本机：该相册自动下载云端内容并保持同步。 */
        const val STATE_PINNED = "PINNED"
        private const val TAG = "MediaCloudActions"

        /** 释放判定的结果：可删（云端确认有）与需保留（本机有但没上云）。 */
        data class ReleasePartition(val releasable: List<ImageItem>, val notUploaded: List<ImageItem>)

        /**
         * 判断云端某个子项是否该被删除（纯函数，便于单测与变异测试）。
         *
         * 规则：**只要本批有任何 remoteId，就只认 remoteId**，绝不因为名字撞上就删
         * （同名不同图是真实存在的：改名、重导入、跨相册同名）。一个 remoteId 都没有时
         * （纯本地图 / 从未上云）才退回按名字匹配。
         */
        fun shouldDeleteCloudChild(
            childId: String,
            childName: String?,
            names: Set<String>,
            remoteIds: Set<String>
        ): Boolean = when {
            remoteIds.isNotEmpty() -> childId in remoteIds
            else -> childName != null && childName in names
        }

        /**
         * 把待释放的本地图分成"可删"与"必须保留"。
         *
         * **红线（真机数据丢失风险）**：释放空间 = 删本地、云端保留。若这张图**根本没上云**
         * （接入传一半、或单张上传失败），删了就本地云端都没有 → 永久丢失。故只删"确认云端有"的：
         * - 图自带 `remoteId`（已下载/已登记云端身份），或
         * - 名字命中云端相册清单 `remoteByName`（attach 上传成功的图在这里），或
         * - 命中落点表 `keyToRemote`（曾下载过的图）。
         * 其余（本机有但云端无）一律**保留**。纯函数，便于单测与变异测试。
         */
        fun partitionReleasable(
            locals: List<ImageItem>,
            remoteByName: Set<String>,
            keyToRemote: Map<String, String>,
            pathKeyOf: (String) -> String
        ): ReleasePartition {
            val releasable = ArrayList<ImageItem>()
            val notUploaded = ArrayList<ImageItem>()
            for (img in locals) {
                val onCloud = img.remoteId != null ||
                    (img.name != null && img.name in remoteByName) ||
                    pathKeyOf(img.uri.toString()) in keyToRemote
                if (onCloud) releasable.add(img) else notUploaded.add(img)
            }
            return ReleasePartition(releasable, notUploaded)
        }

        /**
         * "先上传再释放"的重新划分（纯函数）：本来就能释放的 [alreadyReleasable]，叠上本次
         * **上传成功**（id 在 [uploadedOkIds]）的，合并为可释放；上传失败的仍归"保留"。
         *
         * **红线**：只有确实上传成功的才可释放——上传失败的必须留在保留区，否则本地删了云端又没有 = 永久丢失。
         */
        fun partitionsAfterUpload(
            alreadyReleasable: List<ImageItem>,
            notUploaded: List<ImageItem>,
            uploadedOkIds: Set<String>
        ): ReleasePartition {
            val releasable = ArrayList<ImageItem>(alreadyReleasable)
            val stillLocal = ArrayList<ImageItem>()
            for (img in notUploaded) {
                if (img.id in uploadedOkIds) releasable.add(img) else stillLocal.add(img)
            }
            return ReleasePartition(releasable, stillLocal)
        }
    }

    /**
     * 释放前把"本机有、云端无"的图**先上传**（用户诉求：别弹"尚未上传"，直接传上去再删本地）。
     *
     * 逐张走 [CloudMediaUploadCore.uploadMediaItem]（`ifMatch=null`，以本地为准覆盖）。返回
     * **上传成功**的图的 `id → remoteId`（供登记落点与清账）。失败的图不返回 → 调用方必须保留本地。
     * 上传耗时耗流量，调用方负责 `showIndeterminate`。
     *
     * @param albumNameOf 取某图所属相册名（=云端目录名），用于解析/创建目标云目录。
     */
    private suspend fun uploadPendingBeforeRelease(
        pending: List<ImageItem>,
        albumNameOf: (ImageItem) -> String
    ): Map<String, String> {
        if (pending.isEmpty()) return emptyMap()
        val uploaded = HashMap<String, String>(pending.size)
        val folderIdByAlbum = HashMap<String, String?>()
        // 逐相册按归属账号路由客户端（Item 377 阶段 4c：同一批里不同相册可能属不同账号/服务商）。
        val activityId = "release_upload_${pending.size}_${pending.first().id}"
        MediaActivityTracker.begin(activityId, MediaActivityTracker.Kind.RELEASE, pending.size)
        var processed = 0
        // 上传通道互斥：释放前上传是用户显式动作，挂起等 reconcile（若在传）收尾再传，避免同文件 409。
        MediaUploadGate.acquire()
        try {
        for (img in pending) {
            val albumName = albumNameOf(img)
            val albumAcct = accountIdOfAlbumName(albumName)
            val client = CloudDriveClients.forAccount(albumAcct, context)
            val folderId = folderIdByAlbum.getOrPut(albumName) {
                when (val r = client.ensureAlbumFolderId(albumName)) {
                    is CloudDriveResult.Ok -> r.value
                    is CloudDriveResult.Err -> {
                        Log.w(TAG, "上传前释放：无法解析/创建云端目录 $albumName: ${r.error.describe()}")
                        null
                    }
                }
            }
            if (folderId == null) {
                Log.w(TAG, "上传前释放：无法解析/创建云端目录 $albumName，跳过 ${img.name}")
                continue
            }
            val rid = CloudMediaUploadCore.uploadMediaItem(
                context = context,
                accountId = albumAcct,
                root = SyncRoot.ROOT_NAME,
                albumName = albumName,
                img = img,
                ifMatch = null,
                clientFactory = { _, _ -> client }
            )
            if (rid != null) uploaded[img.id] = rid
            MediaActivityTracker.progress(activityId, ++processed)
        }
        } finally {
            MediaActivityTracker.finish(activityId)
            MediaUploadGate.release()
        }
        return uploaded
    }

    /**
     * 取某相册的云端文件名集合（用于释放前核对"这张图确实上云了"）。无云端目录返回空集。
     * 相册用 `album.name` 匹配云端缓存的相册名（与意图键同口径）。
     * @param accountId 相册归属账号（cloud_accounts.id）；null 走旧的默认账号分片。
     */
    private fun cloudNamesOf(albumName: String, accountId: String?): Set<String> =
        ConfigManager.readMediaSyncState(accountId).albums.values
            .firstOrNull { it.name == albumName }
            ?.images?.mapNotNull { it.name }?.toSet()
            ?: emptySet()

    /**
     * 释放空间（**图片级**）：删除选中图片的本地文件、云端保留。
     *
     * 与相册级 [releaseSpace] 的区别：**不写相册级 RELEASED**——那是"整册不回拉"的意图；
     * 单张释放只是腾空间，之后再打开该图应能重新下载。故只清 `downloadedIds/downloadedLocations`
     * （否则刷新清单会当作"本地已有"跳过，图片既不本地也不云而彻底消失）。
     *
     * **红线**：只删"确认已上云"的图；本机有但没上传的**先上传再删**，上传失败的保留（见 [partitionReleasable]
     * 与 [partitionsAfterUpload]）。
     */
    fun releaseImages(images: List<ImageItem>, onDone: () -> Unit) {
        val locals = images.filterNot { it.isCloudOnly }
        if (locals.isEmpty()) {
            AppMessageBus.show("选中的图片本机没有文件可释放")
            return
        }
        // 操作链 token：本条「正在上传 N 张后释放…」与它的结果提示共享，用户点掉前者后者不再出现。
        val opToken = "release-img:" + releaseBatchToken(locals, "img")
        scope.launch(Dispatchers.IO) {
            // **先建"本次要清的 remoteId 集合"，再删文件**——顺序不能反：
            // deleteLocal 会移除 MediaStore 记录，之后 `pathKeyOf(content://…)` 反查不到路径，
            // 落点表匹配失败 → remoteId 清不掉 → 刷新云清单时被 downloadedIds 过滤 → 云占位不显示
            // （真机实测：释放 50 张后相册里只剩 1 张云图占位，本应 50 张）。
            // 选中图可能跨相册（甚至跨账号）：读时合并各账号清单，写时逐账号清账（remove 不存在的键是空操作）。
            val accountIds = locals.map { CloudAccountRouting.accountIdForAlbum(it.albumId, null) }.distinct()
            val states = accountIds.map { ConfigManager.readMediaSyncState(it) }
            val keyToRemote = states.flatMap { it.downloadedLocations.entries }
                .associate { (rid, loc) -> CloudTagLinker.pathKeyOf(context, loc) to rid }

            // **只删"确认已上云"的图**（同 releaseSpace 红线）。选中图可能跨多个相册，
            // 故按 image.albumId（=本地相册名）逐张取该相册的云端文件名集合来核对。
            val cloudNamesByAlbum = states.flatMap { it.albums.values }
                .associate { it.name to (it.images.mapNotNull { im -> im.name }.toSet()) }
            val initialReleasable = ArrayList<ImageItem>()
            val notUploaded = ArrayList<ImageItem>()
            for (img in locals) {
                val onCloud = img.remoteId != null ||
                    (img.name != null && img.name in (cloudNamesByAlbum[img.albumId] ?: emptySet())) ||
                    CloudTagLinker.pathKeyOf(context, img.uri.toString()) in keyToRemote
                if (onCloud) initialReleasable.add(img) else notUploaded.add(img)
            }

            // **先上传再释放**（用户诉求）：本机有、云端没有的图，先传上云再删本地，而不是弹提示取消。
            // 传失败的保留本地（红线：绝不能本地删了云端又没有）。选中图可跨相册，按 image.albumId 归目录。
            val keyToRemotePlus = HashMap(keyToRemote)
            val part = if (notUploaded.isEmpty()) {
                ReleasePartition(initialReleasable, emptyList())
            } else {
                withContext(Dispatchers.Main) {
                    AppMessageBus.showIndeterminate("正在上传 ${notUploaded.size} 张后释放…", opToken = opToken)
                }
                val uploaded = try {
                    uploadPendingBeforeRelease(notUploaded) { it.albumId }
                } finally {
                    withContext(Dispatchers.Main) { AppMessageBus.dismiss() }
                }
                // 新上传的 remoteId 登记进落点表副本：供下面零哈希登记标签槽 + 清账时反查。
                uploaded.forEach { (imgId, rid) ->
                    notUploaded.firstOrNull { it.id == imgId }?.let { img ->
                        keyToRemotePlus[CloudTagLinker.pathKeyOf(context, img.uri.toString())] = rid
                    }
                }
                partitionsAfterUpload(initialReleasable, notUploaded, uploaded.keys)
            }
            val releasable = part.releasable
            if (releasable.isEmpty()) {
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("所选图片上传失败，未释放（本地文件已保留）")
                    onDone()
                }
                return@launch
            }
            val uploadedNow = notUploaded.size - part.notUploaded.size
            val remoteIdsToClear = releasable.mapNotNull { img ->
                img.remoteId ?: keyToRemotePlus[CloudTagLinker.pathKeyOf(context, img.uri.toString())]
            }.toSet()

            // **删文件前**登记 cloudId 槽：本地文件还在（最后时机）。文件删掉后内容哈希算不出、
            // 落点表也即将被清，就再也补不上。零哈希——remoteId 已由上一行反查得到。
            linkBeforeRelease(releasable, keyToRemotePlus)

            var deleted = 0
            for (img in releasable) {
                if (deleteLocal(img)) deleted++
            }

            // 事务写：只清本批 remoteId 的落点，不覆盖别的写方。
            for (acct in accountIds) {
                ConfigManager.updateMediaSyncState(acct) { st ->
                    remoteIdsToClear.forEach {
                        st.downloadedIds.remove(it)
                        st.downloadedLocations.remove(it)
                    }
                }
            }
            val skipped = part.notUploaded.size
            withContext(Dispatchers.Main) {
                // 同 releaseSpace：立即从内存摘掉刚释放的图，避免 applyCached 的 localKeys
                // 仍认为本地有而过滤掉云占位（释放后图片暂时消失、需手动刷新）。
                mediaContentManager.removeImages(releasable.map { it.id }.toSet())
                AppMessageBus.show(opToken = if (skipped == 0) opToken else null, message = buildString {
                    append("已释放 $deleted 张图片的本地文件（云端保留）")
                    if (uploadedNow > 0) append("；$uploadedNow 张先上传后释放")
                    if (skipped > 0) append("；$skipped 张上传失败，已保留")
                })
                onDone()
            }
            Log.i(TAG, "释放图片级：本地删除=$deleted 先上传=$uploadedNow 保留上传失败=$skipped 清理云占位记录=${remoteIdsToClear.size}")
        }
    }

    /**
     * 释放空间（相册级）：删除该相册的**本地文件**，云端保留，并标记相册 RELEASED。
     */
    fun releaseSpace(album: Album, localImages: List<ImageItem>, chainToken: String? = null, onDone: () -> Unit) {
        val locals = localImages.filterNot { it.isCloudOnly }
        if (locals.isEmpty()) {
            AppMessageBus.show("该相册没有本地文件可释放")
            return
        }
        // 操作链 token：本条「正在上传 N 张后释放…」与它的结果提示共享（与图片级各自独立）。
        val opToken = chainToken ?: ("release-album:" + releaseBatchToken(locals, album.name))
        scope.launch(Dispatchers.IO) {
            // 同 releaseImages：**先反查 remoteId 再删文件**（删文件后 MediaStore 记录消失、
            // pathKeyOf 反查失败，会漏清 downloadedIds → 云占位不显示）。
            // 该相册归属哪个云账号，这一整条链路（令牌 / 同步状态）就用哪个账号的（Item 377 阶段 2b）。
            val acct = accountIdOfAlbum(album)
            val state = ConfigManager.readMediaSyncState(acct)
            val keyToRemote = state.downloadedLocations.entries
                .associate { (rid, loc) -> CloudTagLinker.pathKeyOf(context, loc) to rid }

            // **只删"确认已上云"的图**：接入传一半时，未上传的本地图不能删（否则本地云端都没有=永久丢失）。
            val remoteByName = cloudNamesOf(album.name, acct)
            val initial = partitionReleasable(
                locals, remoteByName, keyToRemote,
                pathKeyOf = { CloudTagLinker.pathKeyOf(context, it) }
            )
            // **先上传再释放**（用户诉求）：本机有、云端没有的图先传上云再删本地，不弹提示取消。
            val keyToRemotePlus = HashMap(keyToRemote)
            val part = if (initial.notUploaded.isEmpty()) {
                initial
            } else {
                withContext(Dispatchers.Main) {
                    AppMessageBus.showIndeterminate("正在上传 ${initial.notUploaded.size} 张后释放…", opToken = opToken)
                }
                val uploaded = try {
                    uploadPendingBeforeRelease(initial.notUploaded) { album.name }
                } finally {
                    withContext(Dispatchers.Main) { AppMessageBus.dismiss() }
                }
                uploaded.forEach { (imgId, rid) ->
                    initial.notUploaded.firstOrNull { it.id == imgId }?.let { img ->
                        keyToRemotePlus[CloudTagLinker.pathKeyOf(context, img.uri.toString())] = rid
                    }
                }
                partitionsAfterUpload(initial.releasable, initial.notUploaded, uploaded.keys)
            }
            val releasable = part.releasable
            if (releasable.isEmpty()) {
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("该相册的图片上传失败，未释放（本地文件已保留）")
                    onDone()
                }
                return@launch
            }
            val uploadedNow = initial.notUploaded.size - part.notUploaded.size
            val remoteIdsToClear = releasable.mapNotNull { img ->
                img.remoteId ?: keyToRemotePlus[CloudTagLinker.pathKeyOf(context, img.uri.toString())]
            }.toSet()

            // 同 releaseImages：**删文件前**登记 cloudId 槽（零哈希），文件删后无法再补。
            linkBeforeRelease(releasable, keyToRemotePlus)

            var deleted = 0
            for (img in releasable) {
                if (deleteLocal(img)) deleted++
            }

            // 事务写：清落点 + 记 RELEASED，不覆盖别的写方。
            ConfigManager.updateMediaSyncState(acct) { st ->
                remoteIdsToClear.forEach {
                    st.downloadedIds.remove(it)
                    st.downloadedLocations.remove(it)
                }
                st.localCloudState[CloudIntentKeys.intentKeyOf(album)] = STATE_RELEASED
            }

            val skipped = part.notUploaded.size
            withContext(Dispatchers.Main) {
                // **立即从内存移除刚释放的图**：删文件走的是 File/ContentResolver.delete，不触发
                // MediaStore 重扫，allImages 仍是旧快照；若不摘掉，applyCached 的 localKeys 会继续
                // 认为"本地还有"而过滤掉云占位 → 释放后相册暂时空/消失，得手动刷新才回来（真机反馈）。
                // 只摘**真删掉**的那些，未上传的仍留在本地、不该摘。
                mediaContentManager.removeImages(releasable.map { it.id }.toSet())
                AppMessageBus.show(opToken = if (skipped == 0) opToken else null, message = buildString {
                    append("已释放 $deleted 个本地文件（云端保留）")
                    if (uploadedNow > 0) append("；$uploadedNow 张先上传后释放")
                    if (skipped > 0) append("；$skipped 张上传失败，已保留")
                })
                onDone()
            }
            Log.i(TAG, "释放空间：相册=${album.name} 本地删除=$deleted 先上传=$uploadedNow 保留上传失败=$skipped")
        }
    }

    /**
     * 固定到本机（相册级）：标记 PINNED 并立即下载该相册的全部云端图片到本地；之后 reconcile
     * 会持续把云端新增图下拉到本机。与"释放空间"相反（RELEASED 不回拉，PINNED 一定回拉）。
     */
    /**
     * **取消固定到设备**：清除相册的 PINNED 标记（reconcile 不再自动回拉云端新增图）。
     *
     * 与"释放空间"的区别：**不删本地文件**——只解除"持续保留 + 自动下拉"的意图，已下载的文件留着。
     * 想同时腾空间，用户可再点"释放空间"。
     */
    fun unpinAlbum(album: Album, opToken: String? = null, onDone: () -> Unit) {
        scope.launch(Dispatchers.IO) {
            val key = CloudIntentKeys.intentKeyOf(album)
            ConfigManager.updateMediaSyncState(accountIdOfAlbum(album)) { st -> st.localCloudState.remove(key) }
            withContext(Dispatchers.Main) {
                AppMessageBus.show("已取消固定（本地文件保留）", opToken = opToken)
                onDone()
            }
            Log.i(TAG, "取消固定：相册=${album.name}")
        }
    }

    fun pinAlbum(album: Album, onPinned: () -> Unit = {}, opToken: String? = null, onDone: () -> Unit) {
        scope.launch(Dispatchers.IO) {
            val acct = accountIdOfAlbum(album)
            val token = tokenFor(acct)
            if (token == null) {
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("请先登录 Microsoft 账户")
                }
                return@launch
            }
            // 1) 标记 PINNED（reconcile 读它决定回拉）。键=相册稳定 id（ADR 0057，与读侧同口径）。
            val key = CloudIntentKeys.intentKeyOf(album)
            ConfigManager.updateMediaSyncState(acct) { st -> st.localCloudState[key] = STATE_PINNED }
            val state = ConfigManager.readMediaSyncState(acct)
            // 写盘后立即回调（下载开始前）→ UI 按钮当场变"取消固定"，不必等整册下载完。
            withContext(Dispatchers.Main) { onPinned() }

            // 2) 立即下载该相册全部云图
            val cached = state.albums[album.cloudDriveId]
                ?: state.albums.values.firstOrNull { it.name == album.name }
            val ok = java.util.concurrent.atomic.AtomicInteger(0)
            if (cached != null) {
                // 私密相册落 `.名`（否则落 Pictures/名 泄漏，审查 P0-1）。
                val (dir, isPrivate) = CloudMediaDownloadCore.albumDir(context, cached.name)
                // 落点收集后一次批量写盘；removeCloudImage 非线程安全，循环后主线程串行。
                val locations = java.util.concurrent.ConcurrentHashMap<String, String>()
                val removedIds = java.util.concurrent.ConcurrentLinkedQueue<String>()
                // 媒体活动：设置页进度条显示"固定 X/Y"。
                val activityId = "pin_${album.name}"
                MediaActivityTracker.begin(activityId, MediaActivityTracker.Kind.PIN, cached.images.size)
                val processed = java.util.concurrent.atomic.AtomicInteger(0)
                try {
                cached.images.forEachConcurrent(com.example.yumoflatimagemanager.sync.SyncConcurrency.MEDIA_DOWNLOAD) { img ->
                    // 时间保真：拍摄/修改时间各自对齐（runOnce 同款口径）。
                    val hint = TimeMetadataUpdater.CloudTimeHint(
                        takenMillis = img.captureMillis, takenTrusted = img.captureTrusted,
                        modifiedMillis = img.lastModifiedMillis, isVideo = img.isVideo
                    )
                    // 固定：本地已有非空文件则跳过、绝不覆盖（本地优先）；0 字节视为需重下的半截。
                    val r = CloudMediaDownloadCore.downloadOne(
                        context = context, token = token, remoteId = img.remoteId, dir = dir,
                        fileName = img.name, hint = hint, dirIsPrivate = isPrivate,
                        policy = CloudMediaDownloadCore.DownloadPolicy.SKIP_IF_EXISTS,
                        accountId = acct
                    )
                    when (r) {
                        is CloudMediaDownloadCore.Result.Skipped -> {
                            ok.incrementAndGet()
                        }
                        is CloudMediaDownloadCore.Result.Ok -> {
                            // **不在此登记 cloudId 槽**：固定=下载，文件落在本地靠 path 命中；
                            // 登记只在"释放空间"删文件前做。这里只记录落点。
                            locations[img.remoteId] = CloudMediaDownloadCore.locationOf(r.sink)
                            removedIds.add(img.remoteId)
                            ok.incrementAndGet()
                        }
                        is CloudMediaDownloadCore.Result.Failed -> Unit
                    }
                    MediaActivityTracker.progress(activityId, processed.incrementAndGet())
                }
                } finally {
                    MediaActivityTracker.finish(activityId)
                }
                if (locations.isNotEmpty()) {
                    runCatching { CloudTagLinker.rememberDownloadLocations(locations.toMap()) }
                        .onFailure { Log.w(TAG, "批量记落点失败（固定已完成）", it) }
                }
                // **移出内存云清单**：下载后本地已有真实文件，云占位必须当场消失，否则详情页
                // 同一张图既有本地又有云（真机复现：释放→固定→打开相册，50 张全重复）。
                // 与按需下载 MediaCloudDownloader 同源处理（那边一直有这步，固定这条路漏了）。
                withContext(Dispatchers.Main) {
                    while (true) {
                        val id = removedIds.poll() ?: break
                        mediaContentManager.removeCloudImage(id)
                    }
                }
            }
            val okN = ok.get()
            withContext(Dispatchers.Main) {
                AppMessageBus.show("已固定到本机，下载 $okN 张云图", opToken = opToken)
                onDone()
            }
            Log.i(TAG, "固定到本机：相册=${album.name} 下载=$okN")
        }
    }

    /**
     * 删除云端（取消接入）：删除该相册的**云端目录**（含其内全部文件），本地保留。
     * 用于设置页云空间面板。
     */
    fun deleteCloudAlbum(album: Album, onDone: () -> Unit, opToken: String? = null) {
        scope.launch(Dispatchers.IO) {
            val acct = accountIdOfAlbum(album)
            val token = tokenFor(acct)
            if (token == null) {
                withContext(Dispatchers.Main) {
                    AppMessageBus.show("请先登录 Microsoft 账户")
                }
                return@launch
            }
            val client = CloudDriveClients.forAccount(acct, context)
            val driveId = album.cloudDriveId ?: albumFolderIdOf(client, album.name)
            val ok = driveId != null && client.delete(driveId) is CloudDriveResult.Ok
            if (ok) {
                // Item 404 阶段 2g：清 synced 记录之前先记下整册 remoteId，删完写哈希墓碑。
                val rids = driveId?.let { id ->
                    ConfigManager.readMediaSyncState(acct).albums[id]?.images
                        ?.mapNotNull { it.remoteId }
                        ?.filter { it.isNotBlank() }
                } ?: emptyList()
                ConfigManager.updateMediaSyncState(acct) { st ->
                    st.localCloudState.remove(CloudIntentKeys.intentKeyOf(album)) // 意图键=相册 id（ADR 0057）
                    st.albums.remove(driveId)
                    st.pendingAttach.remove(album.id)   // 删云端备份 → 未完成接入一并清掉（键=相册 id）
                }
                runCatching {
                    val albumAcct = acct
                    if (albumAcct != null && rids.isNotEmpty()) {
                        val hashSync = CloudHashMapSyncRegistry.forAccount(context, albumAcct)
                        if (hashSync != null) {
                            rids.forEach { hashSync.markDeleted(it) }
                            hashSync.scheduleFlush()
                        }
                    }
                }.onFailure { Log.w(TAG, "写哈希墓碑失败（整册）${album.name}", it) }
            }
            withContext(Dispatchers.Main) {
                // 成功提示与上游「正在删除…的云端备份…」共享 token：用户点掉进行中，结果不再出现。
                // 失败提示永不被抑制，故不带 token。
                AppMessageBus.show(
                    if (ok) "已删除云端备份（本地保留）" else "删除云端失败",
                    opToken = if (ok) opToken else null
                )
                // **失败也要回调**：调用方靠 onDone 清掉"删除中…"态，否则按钮永久卡住。
                onDone()
            }
            Log.i(TAG, "删除云端：相册=${album.name} ok=$ok")
        }
    }

    /**
     * 供"删除"动作调用：删除一批本地图片**在云端的对应文件**。
     *
     * **身份优先按 remoteId**（ADR 0044 顺带修）：文件名在相册内虽唯一，但用户可能
     * 改名/重导入/跨相册同名，只按名字删会误删"同名不同图"。有 remoteId 时只删 id 命中的那一条；
     * 没有 remoteId（纯本地图、从未上云）才退回按名字匹配。
     *
     * 已接入云端的相册才会命中；纯本地相册无动作。失败不抛出，仅记日志。
     */
    suspend fun deleteCloudCounterparts(albumName: String, names: Set<String>) {
        deleteCloudCounterparts(albumName, names, remoteIds = emptySet())
    }

    /**
     * @param remoteIds 这批图已知的云端 id。命中即删；不传则退化为按名字匹配。
     */
    suspend fun deleteCloudCounterparts(
        albumName: String,
        names: Set<String>,
        remoteIds: Set<String>
    ) {
        if (names.isEmpty() && remoteIds.isEmpty()) return
        // 相册名 → 归属账号（Item 377 阶段 4c）：删的是哪个账号的云端目录就用哪个账号/服务商客户端。
        val client = CloudDriveClients.forAccount(accountIdOfAlbumName(albumName), context)
        val folderId = albumFolderIdOf(client, albumName) ?: return
        val children = when (val r = client.listChildren("${SyncRoot.ROOT_NAME}/album/$albumName")) {
            is CloudDriveResult.Ok -> r.value.items
            is CloudDriveResult.Err -> return
        }
        var deleted = 0
        val deletedIds = mutableListOf<String>()
        for (c in children) {
            val id = c.id
            if (id.isBlank()) continue
            if (MediaCloudActions.shouldDeleteCloudChild(id, c.name, names, remoteIds)) {
                if (client.delete(id) is CloudDriveResult.Ok) deletedIds.add(id)
                deleted++
            }
        }
        // Item 404 阶段 2g：删云端成功后给哈希映射表写墓碑（失败只记日志，不影响删除语义）。
        runCatching {
            val acctName = accountIdOfAlbumName(albumName)
            if (acctName != null && deletedIds.isNotEmpty()) {
                val sync = CloudHashMapSyncRegistry.forAccount(context, acctName)
                if (sync != null) {
                    deletedIds.forEach { sync.markDeleted(it) }
                    sync.scheduleFlush()
                }
            }
        }.onFailure { Log.w(TAG, "写哈希墓碑失败 $albumName", it) }
        Log.i(TAG, "删除：云端 $albumName 删了 $deleted 个对应文件（folder=$folderId）")
    }

    /**
     * 删除选中图片的**云端对应文件**（"删除=两端都删"，审查 P0-4）。按 albumId（=相册名）归组，
     * 逐组调 [deleteCloudCounterparts]。身份优先用 remoteId，没有的才按名字匹配。
     * 归档/删本地由调用方负责；这里只删云端。
     *
     * **顺序刻意如此（真机缺陷"删了又回来"）**：
     * 1) 先写**删除墓碑**并清账（磁盘 `media_sync_state.json` 的云清单 + 下载账本），
     * 2) 再清内存云占位，
     * 3) 最后才删云端（失败也不回滚——墓碑已保证不回拉）。
     * 若反过来先删云端、网络失败就没留下任何"删过"的证据，下轮 reconcile 看到
     * "本地无、云端有"又会下载回来，云占位也会从缓存重新冒出来。
     */
    suspend fun deleteCloudFilesForImages(images: List<ImageItem>) {
        val targets = images.filter { !it.name.isNullOrBlank() || it.remoteId != null }
        if (targets.isEmpty()) return
        val now = System.currentTimeMillis()

        // 1) 墓碑 + 清账（磁盘）：删完即便云端那步失败，也不再回拉 / 不再从缓存显示。
        runCatching {
            // 选中图可能跨相册（甚至跨账号）：逐账号写各自那一片（Item 377 阶段 2b）。
            val accountIds = targets.map { CloudAccountRouting.accountIdForAlbum(it.albumId, null) }.distinct()
            for (acct in accountIds)
            ConfigManager.updateMediaSyncState(acct) { st ->
                // 墓碑键的相册段统一成稳定意图键（cloud_<driveId>），与 reconcile/仓库读侧同口径。
                val keyByName = st.albums.values
                    .filter { it.cloudDriveId.isNotBlank() }
                    .associate { it.name to MediaCloudScanner.albumIdOf(it.cloudDriveId) }
                val keyedTargets = targets.map { img ->
                    val k = keyByName[img.albumId] ?: img.albumId
                    if (k == img.albumId) img else img.copy(albumId = k)
                }
                st.deletedMedia = MediaDeletionTomb.extended(st.deletedMedia, keyedTargets, now)
                targets.forEach { img ->
                    val name = img.name
                    if (name != null) {
                        // 与相册名一致的云相册缓存里，按文件名移除该条（云端图名与本地名一致）
                        st.albums.values.forEach { a ->
                            if (a.name == img.albumId) {
                                a.images = a.images.filterNot { it.name == name }.toMutableList()
                            }
                        }
                    }
                    img.remoteId?.let { rid ->
                        st.downloadedIds.remove(rid)
                        st.downloadedLocations.remove(rid)
                    }
                }
            }
        }.onFailure { Log.w(TAG, "写删除墓碑/清账失败（仍继续删云端）", it) }

        // 2) 清内存云占位（纯云图删除后立即从网格消失，不等下次刷新）
        withContext(Dispatchers.Main) {
            targets.forEach { img -> img.remoteId?.let { mediaContentManager.removeCloudImage(it) } }
        }

        // 3) 删云端（失败仅记日志，墓碑已兜住"不回拉"）
        val byAlbum = targets.groupBy { it.albumId }
        for ((albumName, imgs) in byAlbum) {
            val names = imgs.mapNotNull { it.name }.toSet()
            val remoteIds = imgs.mapNotNull { it.remoteId }.toSet()
            runCatching { deleteCloudCounterparts(albumName, names, remoteIds) }
                .onFailure { Log.w(TAG, "删除云端失败 $albumName（本地删除照常）", it) }
        }
    }

    /** 已接入相册改名：走 Graph 改名接口（PATCH name，id 不变），并更新本地缓存的相册名。 */
    suspend fun renameCloudAlbumAwait(album: Album, newName: String): Boolean = withContext(Dispatchers.IO) {
        val acct = accountIdOfAlbum(album)
        val token = tokenFor(acct) ?: return@withContext false
        val client = CloudDriveClients.forAccount(acct, context)
        val driveId = album.cloudDriveId ?: albumFolderIdOf(client, album.name) ?: return@withContext false
        val ok = client.rename(driveId, newName) is CloudDriveResult.Ok
        if (ok) {
            ConfigManager.updateMediaSyncState(acct) { st ->
                st.albums[driveId]?.let { a -> a.name = newName }
                // 意图键/接入键都已是相册 id（ADR 0057），改名不影响键，无需迁移。
            }
        }
        Log.i(TAG, "云端改名：${album.name} → $newName ok=$ok")
        ok
    }

    /**
     * 挂起版"删云端备份"，供相册删除流程内联调用（不弹自己的 toast，由上层统一提示）。
     * @return 是否删掉了云端目录
     */
    suspend fun deleteCloudAlbumAwait(album: Album): Boolean = withContext(Dispatchers.IO) {
        val acct = accountIdOfAlbum(album)
        val token = tokenFor(acct) ?: return@withContext false
        val client = CloudDriveClients.forAccount(acct, context)
        val driveId = album.cloudDriveId ?: albumFolderIdOf(client, album.name) ?: return@withContext false
        val ok = client.delete(driveId) is CloudDriveResult.Ok
        if (ok) {
            ConfigManager.updateMediaSyncState(acct) { st ->
                st.localCloudState.remove(CloudIntentKeys.intentKeyOf(album)) // 意图键=相册 id（ADR 0057）
                st.albums.remove(driveId)
                st.pendingAttach.remove(album.id)   // 删云端备份 → 未完成接入一并清掉（键=相册 id）
            }
        }
        Log.i(TAG, "删除（含云端）：相册=${album.name} ok=$ok")
        ok
    }

    // 相册名→云端目录 id 统一走 CloudDriveClient.findAlbumFolderId（只查）/ensureAlbumFolderId（查+建），
    // 原私有 findCloudFolderId 已删（重复实现）。

    /**
     * 释放前零哈希登记 cloudId 槽：用 `(磁盘路径键 → remoteId)` 的**本机确定对应**批量写标签档案。
     * 必须在删文件前调用（文件删后算不出哈希、落点表即将清空）。失败不抛出，仅记日志——不能因为
     * 标签登记失败就放弃释放（释放是用户明确动作）。
     */
    private suspend fun linkBeforeRelease(locals: List<ImageItem>, keyToRemote: Map<String, String>) {
        runCatching {
            val links = HashMap<String, String>(locals.size)
            for (img in locals) {
                val key = CloudTagLinker.pathKeyOf(context, img.uri.toString())
                val rid = img.remoteId ?: keyToRemote[key] ?: continue
                links[key] = rid
            }
            CloudTagLinker.linkByPathKeys(context, links, tagRepo)
        }.onFailure { Log.w(TAG, "释放前 cloudId 登记失败（继续释放）", it) }
    }

    /**
     * 释放空间用的**单文件删除**：只删本地、云端保留。
     *
     * 刻意不并入 [com.example.yumoflatimagemanager.feature.mediaops.manager.MediaDeletion]：
     * 「释放空间」与「删除」是不同动作（见 CONTEXT），前者不归档标签、不删云端、无需刷新口径统一。
     */
    private fun deleteLocal(img: ImageItem): Boolean {
        val f = if (img.uri.scheme == "file") img.uri.path?.let { File(it) } else null
        return try {
            if (f != null && f.exists()) f.delete()
            else context.contentResolver.delete(img.uri, null, null) > 0
        } catch (e: Exception) {
            Log.w(TAG, "删除本地失败 ${img.uri}: ${e.message}")
            false
        }
    }

    /**
     * 释放链路的批次标识：图片 id 排序哈希 + 前缀 + 时间戳。
     * 不同批次（哪怕图与相册完全相同）绝不重复，用户的"点掉一次"不会误伤下一次操作。
     */
    private fun releaseBatchToken(images: List<ImageItem>, label: String): String {
        val ids = images.map { it.id }.sorted().joinToString(",")
        var hash = -0x340d631b7bdddcdbL
        for (ch in "${images.size}:$ids:$label") {
            hash = hash xor ch.code.toLong()
            hash *= 0x100000001b3L
        }
        return hash.toULong().toString(16) + "@" + System.nanoTime().toString(16)
    }
}
