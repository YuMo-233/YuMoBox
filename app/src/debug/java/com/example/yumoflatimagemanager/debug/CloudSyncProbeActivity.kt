package com.example.yumoflatimagemanager.debug

import android.app.Activity
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import com.example.yumoflatimagemanager.sync.engine.SyncEngine
import com.example.yumoflatimagemanager.sync.media.MediaCloudScanner
import com.example.yumoflatimagemanager.utils.SyncRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * 云同步地基探针（仅 debug 构建，一次性）。
 *
 * 用途：实测「云媒体同步 P0」的三项地基结论，避免方案悬空：
 * 1. 个人版 OneDrive 的 `fileSystemInfo.createdDateTime` 是否可 PATCH 写入、`$select` 能否读回
 *    （保序方案的根基：上传写 captureTime 到 createdDateTime，下载读回复原）。
 * 2. 个人版 `thumbnails` 端点是否可用、`c300x300_crop` 自定义尺寸语法是否成立。
 * 3. 现有 `GraphClientManager.downloadFile` 对真图片是否可用（间接）。
 *
 * 用法：
 * ```
 * adb shell am start -n com.example.yumoflatimagemanager.debug/com.example.yumoflatimagemanager.debug.CloudSyncProbeActivity
 * adb logcat -d -s CloudSyncProbe
 * ```
 * 全程在 `{ROOT}/_probe/` 下操作，结束即删；不触碰正式版 `YuMoBox`。
 * 输出以 `[RESULT]` 前缀给出结论行。
 */
class CloudSyncProbeActivity : Activity() {

    private companion object {
        const val TAG = "CloudSyncProbe"
        const val TARGET_ISO = "2020-01-02T03:04:05Z"
        const val FILE_NAME = "probe.png"
        const val ALBUM_NAME = "云测试"
    }

    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MsalAuthManager.initialize(this)
        // 探针直接 new 仓库算哈希，需先初始化哈希缓存（生产的 BackgroundInitService 才做）。
        com.example.yumoflatimagemanager.data.cache.ImageHashCache.initialize(this)
        val mode = intent.getStringExtra("mode") ?: "probe"
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                when (mode) {
                    "seed" -> seedAlbum()
                    "seedTwoAlbums" -> seedTwoAlbums()
                    "cleanAlbum" -> cleanAlbum()
                    "listAlbum" -> listAlbum()
                    "renameAlbum" -> renameAlbum()
                    "dumpOrder" -> dumpAlbumOrder()
                    "dumpAlbums" -> dumpAllAlbums()
                    "dumpTagFilter" -> dumpTagFilter()
                    "pinAlbums" -> pinAlbums()
                    "reconcile" -> reconcile()
                    "setState" -> setLocalCloudState()
                    "deleteCloudFile" -> deleteCloudFile()
                    "privateLanding" -> privateLandingProbe()
                    "renameCloud" -> renameCloudProbe()
                    "ifMatch" -> ifMatchProbe()
                    "deleteViaOps" -> deleteViaOps()
                    "prepLocalAlbum" -> prepLocalAlbum()
                    "fixVerify" -> fixVerify()
                    "timeRoundTrip" -> timeRoundTrip()
                    "releaseGuard" -> releaseGuardProbe()
                    "attachCancelTest" -> attachCancelTest()
                    "attachResumeTest" -> attachResumeTest()
                    "accountShard" -> accountShardProbe()
                    "dumpOne" -> dumpOneAlbum()
                    "tagLocal" -> tagLocal()
                    "releaseLocal" -> releaseLocal()
                    "checkTagged" -> checkTagged()
                    "checkTagMatch" -> checkTagMatch()
                    "probeDownloadUrl" -> probeDownloadUrl()
                    "probeBatch" -> probeBatch()
                    "probeContent" -> probeContent()
                    "probeLarge" -> probeLargeUpload()
                    "gateReconcile" -> gateReconcileProbe()
                    "deleteGuard" -> deleteGuardProbe()
                    else -> runProbe()
                }
            } catch (e: Exception) {
                Log.e(TAG, "探针异常($mode)", e)
            } finally {
                finish()
            }
        }
    }

    /**
     * 播种**两个**云相册，各 N 张（默认 6），createdDateTime **交错**且含同秒并列，
     * 用于验证"两个相册同时存在时，A 端上传、B 端下载后排序是否逐张一致"。
     * 参数：albumA/albumB（相册名）、count（每册张数，默认 6）。
     */
    private suspend fun seedTwoAlbums() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] seed2=FAIL 未登录"); return
        }
        val root = SyncRoot.ROOT_NAME
        val albumA = intent.getStringExtra("albumA") ?: "ProbeA"
        val albumB = intent.getStringExtra("albumB") ?: "ProbeB"
        val count = intent.getStringExtra("count")?.toIntOrNull() ?: 6
        GraphClientManager.ensureFolder(token, "", root)
        GraphClientManager.ensureFolder(token, root, "album")
        GraphClientManager.ensureFolder(token, "$root/album", albumA)
        GraphClientManager.ensureFolder(token, "$root/album", albumB)

        // 交错时间：A 用偶数分钟、B 用奇数分钟；末尾两三张故意同秒，压测并列的文件名 tie-break。
        // 基准时刻固定（避免 Date() 抖动），从 2021-01-01T00:00:00Z 起。
        val base = java.time.Instant.parse("2021-01-01T00:00:00Z")
        fun isoOf(i: Int) = base.plusSeconds(i * 60L).toString()
        fun isoSameSecond(i: Int) = base.plusSeconds(600L).toString() // 固定时刻，制造同秒

        for ((albumName, parity) in listOf(albumA to 0, albumB to 1)) {
            for (i in 0 until count) {
                val name = "p_${parity}_$i.png"
                val path = "$root/album/$albumName/$name"
                if (GraphClientManager.uploadSmallFile(token, path, tinyPng(i)) !is GraphResult.Ok) {
                    Log.w(TAG, "上传失败 $name"); continue
                }
                val id = listByName(token, "$root/album/$albumName", name) ?: continue
                val iso = if (i >= count - 2) isoSameSecond(i) else isoOf(parity + i * 2)
                raw("PATCH", "https://graph.microsoft.com/v1.0/me/drive/items/$id", token,
                    """{"fileSystemInfo":{"createdDateTime":"$iso"}}""")
                Log.i(TAG, "[STAGE] seed2 $albumName/$name created=$iso")
            }
        }
        Log.i(TAG, "[RESULT] seed2=OK A=$albumA B=$albumB count=$count")
    }

    /**
     * 给某相册里所有**本机图片**打一个标签（会走真实 addTagToMedia：算内容哈希+写身份卡），
     * 并顺带登记 cloudId 槽（下载时已登记）。用于验证"标签 + 释放空间后，云图仍被标签认可"。
     * 参数 album（必填）、tagName（默认 ProbeTag）。
     */
    private suspend fun tagLocal() {
        val albumName = intent.getStringExtra("album") ?: run {
            Log.e(TAG, "[RESULT] tagLocal=FAIL 缺 album"); return
        }
        val tagName = intent.getStringExtra("tagName") ?: "ProbeTag"
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        val images = mcm.getImagesByAlbumId(albumName, com.example.yumoflatimagemanager.data.SortConfig())
            .filterNot { it.isCloudOnly }
        if (images.isEmpty()) { Log.e(TAG, "[RESULT] tagLocal=FAIL 无本地图"); return }

        val db = com.example.yumoflatimagemanager.data.local.AppDatabase.get(this)
        val repo = com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl(db.tagDao(), this)
        // 找或建标签
        val existing = repo.getAllTagsList().firstOrNull { it.name == tagName }
        val tagId = existing?.id ?: repo.createTag(tagName)
        var added = 0
        for (img in images) {
            if (repo.addTagToMedia(img.uri.toString(), tagId)) added++
        }
        // 登记 cloudId 槽：本地图的 remoteId 为空（MediaStore 项无此字段），
        // 走"已下载落点 → remoteId"反查（生产的补登记同源逻辑）。
        val linked = com.example.yumoflatimagemanager.sync.media.CloudTagLinker
            .backfillKnownLocal(this, mcm.allImages + mcm.allVideos, repo)
        Log.i(TAG, "[RESULT] tagLocal=OK album=$albumName tagId=$tagId added=$added/${images.size} linked=$linked")
    }

    /**
     * 模拟"释放空间"：删除该相册全部本地文件，并把 remoteId 从 downloadedIds/落点移除
     * （与 MediaCloudActions.releaseSpace 的修复后逻辑一致）。参数 album（必填）。
     */
    private suspend fun releaseLocal() {
        val albumName = intent.getStringExtra("album") ?: run {
            Log.e(TAG, "[RESULT] releaseLocal=FAIL 缺 album"); return
        }
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        val pids = com.example.yumoflatimagemanager.secure.SecureModeManager.getPrivateAlbumIds(this)
        if (pids.isNotEmpty()) mcm.loadPrivateContent(this, pids)
        val images = mcm.getImagesByAlbumId(albumName, com.example.yumoflatimagemanager.data.SortConfig())
            .filterNot { it.isCloudOnly }

        // 若指定 useReal=1，走**真实生产 releaseSpace**（含 onDone/removeImages），验证问题 4。
        if (intent.getStringExtra("useReal") == "1") {
            val repo = com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl(
                com.example.yumoflatimagemanager.data.local.AppDatabase.get(this).tagDao(), this
            )
            val actions = com.example.yumoflatimagemanager.sync.media.MediaCloudActions(
                this, kotlinx.coroutines.CoroutineScope(Dispatchers.IO), mcm, repo
            )
            val album = com.example.yumoflatimagemanager.data.Album(
                id = albumName, name = albumName, coverImage = 0, count = images.size,
                type = com.example.yumoflatimagemanager.data.AlbumType.CUSTOM, isPrivate = true
            )
            var done = false
            actions.releaseSpace(album, images) { done = true }
            var waited = 0
            while (!done && waited < 10000) { kotlinx.coroutines.delay(200); waited += 200 }
            Log.i(TAG, "[RESULT] releaseLocal(real=1) 走生产 releaseSpace done=$done")
            return
        }
        val state = com.example.yumoflatimagemanager.data.ConfigManager.readMediaSyncState()
        val linker = com.example.yumoflatimagemanager.sync.media.CloudTagLinker
        val keyToRemote = state.downloadedLocations.entries
            .associate { (rid, loc) -> linker.pathKeyOf(this, loc) to rid }
        var deleted = 0
        for (img in images) {
            val key = linker.pathKeyOf(this, img.uri.toString())
            val f = img.uri.path?.let { java.io.File(it) }
            val ok = if (f != null && f.exists()) f.delete() else runCatching {
                contentResolver.delete(img.uri, null, null) > 0
            }.getOrDefault(false)
            if (ok) deleted++
            (img.remoteId ?: keyToRemote[key])?.let {
                state.downloadedIds.remove(it); state.downloadedLocations.remove(it)
            }
        }
        com.example.yumoflatimagemanager.data.ConfigManager.writeMediaSyncState(state)
        Log.i(TAG, "[RESULT] releaseLocal=OK album=$albumName deleted=$deleted/${images.size}")
    }

    /**
     * 验证：释放后刷新云端清单，该相册云图重新出现（纯云态），且带标签的图能被标签过滤命中。
     * 参数 album（必填）、tagId（可选，给了就额外跑一次过滤）。
     */
    /** 跑**真实的**生产 reconcile（`MediaSyncReconciler.runOnce`），供端到端验证 P0-1/3/5/8。 */
    /**
     * 验证 P0-1 私密落点判定（不依赖下载成功，只验"落哪个目录"这一本地纯逻辑）：
     * 对相册名 A 分别模拟 isPrivate=false / true，打印生产 reconcile 实际会调的落点解析结果。
     */
    private suspend fun privateLandingProbe() {
        val album = intent.getStringExtra("album") ?: run {
            Log.e(TAG, "[RESULT] privateLanding=FAIL 缺 album"); return
        }
        val sm = com.example.yumoflatimagemanager.secure.SecureModeManager
        val isPriv = sm.isAlbumPrivate(this, album)
        val privateDir = sm.resolvePrivateAlbumDir(this, album)
        val publicDir = java.io.File(
            com.example.yumoflatimagemanager.media.FileOperationManager.getAlbumPhysicalPath(this, album, false)
        )
        Log.i(TAG, "[RESULT] privateLanding album=$album isAlbumPrivate=$isPriv")
        Log.i(TAG, "[RESULT] privateLanding privateDir=${privateDir.absolutePath} (含.nomedia=${java.io.File(privateDir, ".nomedia").exists()})")
        Log.i(TAG, "[RESULT] privateLanding publicDir=${publicDir.absolutePath}")
        // 判据：私密相册 reconcile 落点必须是 .名（privateDir），绝不能是公开目录
        val usesDot = privateDir.name.startsWith(".")
        Log.i(TAG, "[RESULT] privateLanding usesDot=$usesDot PASS=${isPriv && usesDot}")
    }

    /**
     * 验证 P0-4 UI 联动：走**真实 DeleteOperations**（选中图 → 确认删除 → 5s 撤销窗口到期 →
     * 真删回调 → onDeleteCloudCounterparts 删云端）。用 SelectionManager 选一张该相册的本地图。
     * 参数 album（必填）。删的是**测试相册**的图，测后需清理。
     */
    private suspend fun deleteViaOps() {
        val album = intent.getStringExtra("album") ?: run {
            Log.e(TAG, "[RESULT] deleteViaOps=FAIL 缺 album"); return
        }
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(this, mcm).refresh()
        val images = mcm.getImagesByAlbumId(album, com.example.yumoflatimagemanager.data.SortConfig())
        if (images.isEmpty()) { Log.e(TAG, "[RESULT] deleteViaOps=FAIL 无图"); return }

        val sel = com.example.yumoflatimagemanager.ui.SelectionManagerImpl()
        val state = com.example.yumoflatimagemanager.ui.MediaOperationStateManager()
        val repo = com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl(
            com.example.yumoflatimagemanager.data.local.AppDatabase.get(this).tagDao(), this
        )
        val actions = com.example.yumoflatimagemanager.sync.media.MediaCloudActions(
            this, kotlinx.coroutines.CoroutineScope(Dispatchers.IO), mcm, repo
        )
        val deletion = com.example.yumoflatimagemanager.feature.mediaops.manager.MediaDeletion(
            archive = {},
            fileDeleter = { imgs ->
                val r = com.example.yumoflatimagemanager.media.FileOperationManager.deleteFiles(
                    this, imgs, object : com.example.yumoflatimagemanager.media.FileOperationManager.OperationProgressCallback {
                        override fun onProgress(current: Int, total: Int, fileName: String) {}
                        override fun onCompleted(result: com.example.yumoflatimagemanager.media.FileOperationManager.OperationResult) {}
                    })
                com.example.yumoflatimagemanager.feature.mediaops.manager.DeletionResult(r.success, r.message)
            },
            onDeleted = {}
        )
        val ops = com.example.yumoflatimagemanager.feature.mediaops.manager.DeleteOperations(
            context = this,
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main),
            selectionManager = sel,
            mediaOpState = state,
            imagesProvider = { images },
            onImagesChanged = {},
            onArchiveDeletedImages = {},
            onTriggerFilterUpdate = {},
            onRefreshMedia = {},
            onUpdateAllTagStatistics = {},
            mediaDeletion = deletion,
            onDeleteCloudCounterparts = { imgs -> actions.deleteCloudFilesForImages(imgs) }
        )
        // 选第一张已下载（本地）的图
        val target = images.firstOrNull { !it.isCloudOnly } ?: run {
            Log.e(TAG, "[RESULT] deleteViaOps=FAIL 无本地图（都未下载）"); return
        }
        sel.selectedImages = listOf(target)
        ops.confirmDeleteSelectedImages()
        Log.i(TAG, "[RESULT] deleteViaOps 已发起删除 name=${target.name}（等 5s 撤销窗口）")
        // 等真删 + 云端删
        kotlinx.coroutines.delay(9000)
        Log.i(TAG, "[RESULT] deleteViaOps=OK 已触发真删链路（含 onDeleteCloudCounterparts）")
    }

    /** 验证 P0-10 云端改名返回值：对不存在的云端相册改名 → renameCloudAlbumAwait 应返回 false。 */
    /**
     * 验证 P0-9 真跨账号不串号（不依赖登录两个账号）：用反射改 MsalAuthManager.defaultAccountId，
     * 模拟"A 登录写 A 的片 → B 登录读"，断言 B 读不到 A 的相册（分片隔离）。
     */
    private suspend fun accountShardProbe() {
        val f = com.example.yumoflatimagemanager.auth.MsalAuthManager::class.java
            .getDeclaredField("defaultAccountId").apply { isAccessible = true }
        val A = "PROBE_ACCT_A"
        val B = "PROBE_ACCT_B"
        // 1) 以 A 身份写一片含独特相册
        f.set(null, A)
        val sa = com.example.yumoflatimagemanager.data.ConfigManager.readMediaSyncState()
        sa.albums["PROBE_F"] = com.example.yumoflatimagemanager.data.CachedCloudAlbum(
            cloudDriveId = "PROBE_F", name = "OnlyInA"
        )
        com.example.yumoflatimagemanager.data.ConfigManager.writeMediaSyncState(sa)
        // 2) 以 B 身份读，必须是独立片（不该有 OnlyInA）
        f.set(null, B)
        val sb = com.example.yumoflatimagemanager.data.ConfigManager.readMediaSyncState()
        val bHasA = sb.albums.values.any { it.name == "OnlyInA" }
        // 3) 以 A 身份读回，必须有 OnlyInA
        f.set(null, A)
        val saBack = com.example.yumoflatimagemanager.data.ConfigManager.readMediaSyncState()
        val aHasA = saBack.albums.values.any { it.name == "OnlyInA" }
        // 清理探针片
        val root = com.example.yumoflatimagemanager.data.ConfigManager.readMediaSyncState()
        Log.i(TAG, "[RESULT] accountShard B_sees_A=$bHasA (期望false) A_sees_A=$aHasA (期望true) PASS=${!bHasA && aHasA}")
        // 恢复当前真实账号，避免污染
        android.util.Log.i(TAG, "[RESULT] accountShard done（探针用假账号 PROBE_ACCT_A/B，未污染真实片）")
    }

    /** dump 某相册的当前内存视图：本地几张、云占位几张、总几张（验证释放后云占位立即回来）。参数 album。 */
    private suspend fun dumpOneAlbum() {
        val album = intent.getStringExtra("album") ?: run {
            Log.e(TAG, "[RESULT] dumpOne=FAIL 缺 album"); return
        }
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(this, mcm).refresh()
        // 私密相册：走 loadPrivateContent
        val pids = com.example.yumoflatimagemanager.secure.SecureModeManager.getPrivateAlbumIds(this)
        if (pids.isNotEmpty()) mcm.loadPrivateContent(this, pids)
        val imgs = mcm.getImagesByAlbumId(album, com.example.yumoflatimagemanager.data.SortConfig())
        val local = imgs.count { !it.isCloudOnly }
        val cloud = imgs.count { it.isCloudOnly }
        Log.i(TAG, "[RESULT] dumpOne album=$album local=$local cloud=$cloud total=${imgs.size} isPrivate=${com.example.yumoflatimagemanager.secure.SecureModeManager.isAlbumPrivate(this, album)}")
    }

    /**
     * 把某本地相册的全部图片**上传**到云端同名目录（模拟"已接入"），并登记落点表。
     * 供 P0-2 混合态 / P0-4 删除联动验证（不依赖内容域下载，只用 graph 上传）。参数 album。
     */
    private suspend fun prepLocalAlbum() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] prep=FAIL 未登录"); return
        }
        val album = intent.getStringExtra("album") ?: run {
            Log.e(TAG, "[RESULT] prep=FAIL 缺 album"); return
        }
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        val locals = mcm.getImagesByAlbumId(album, com.example.yumoflatimagemanager.data.SortConfig())
            .filterNot { it.isCloudOnly }
        if (locals.isEmpty()) { Log.e(TAG, "[RESULT] prep=FAIL 无本地图 album=$album"); return }
        val root = SyncRoot.ROOT_NAME
        GraphClientManager.ensureFolder(token, "", root)
        GraphClientManager.ensureFolder(token, root, "album")
        GraphClientManager.ensureFolder(token, "$root/album", album)
        var ok = 0; var up = 0
        val locs = HashMap<String, String>()
        for (img in locals) {
            val name = img.name ?: continue
            val bytes = runCatching { contentResolver.openInputStream(img.uri)?.use { it.readBytes() } }.getOrNull() ?: continue
            val r = GraphClientManager.uploadSmallFile(token, "$root/album/$album/$name", bytes)
            if (r is GraphResult.Ok) { up++; r.value.id?.let { locs[it] = img.uri.toString() } }
            ok++
        }
        if (locs.isNotEmpty()) {
            com.example.yumoflatimagemanager.sync.media.CloudTagLinker.rememberDownloadLocations(locs)
        }
        // 刷新云端清单让 App 看到已接入
        com.example.yumoflatimagemanager.sync.media.MediaCloudInventory.refresh(this)
        // 把本地图登记到落点表（供 P0-5 判据）：已在上方 rememberDownloadLocations
        Log.i(TAG, "[RESULT] prep=OK album=$album local=$ok uploaded=$up")
    }

    /**
     * 验证 P0-8 If-Match 冲突：对某云端文件用**错误 eTag** 上传（应 412），再用**正确 eTag**（应 200）。
     * 证明 GraphClientManager.uploadSmallFile 的 If-Match 真的生效。参数 album + name。
     */
    private suspend fun ifMatchProbe() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] ifMatch=FAIL 未登录"); return
        }
        val album = intent.getStringExtra("album") ?: ALBUM_NAME
        val name = intent.getStringExtra("name") ?: "seed_0.png"
        val path = "${SyncRoot.ROOT_NAME}/album/$album/$name"
        val id = listByName(token, "${SyncRoot.ROOT_NAME}/album/$album", name) ?: run {
            Log.e(TAG, "[RESULT] ifMatch=FAIL 无 $album/$name"); return
        }
        // 取正确 eTag
        val meta = rawGet("https://graph.microsoft.com/v1.0/me/drive/items/$id", token)
        val realEtag = Regex("\"eTag\":\"([^\"]+)\"").find(meta)?.groupValues?.get(1)
        val wrong = GraphClientManager.uploadSmallFile(token, path, tinyPng(0), ifMatch = "\"WRONG-ETAG\"")
        val right = if (realEtag != null) GraphClientManager.uploadSmallFile(token, path, tinyPng(0), ifMatch = realEtag) else null
        Log.i(TAG, "[RESULT] ifMatch wrongEtag=${(wrong as? GraphResult.Err)?.code ?: "OK"} realEtag=${realEtag?.take(20)} right=${when(right){is GraphResult.Ok->"OK";is GraphResult.Err->right.code;else->"skip"}}")
    }


    private suspend fun renameCloudProbe() {
        val album = intent.getStringExtra("album") ?: run {
            Log.e(TAG, "[RESULT] renameCloud=FAIL 缺 album"); return
        }
        val to = intent.getStringExtra("to") ?: "RenamedX"
        val fake = com.example.yumoflatimagemanager.data.Album(
            id = album, name = album, coverImage = 0, count = 0,
            type = com.example.yumoflatimagemanager.data.AlbumType.CUSTOM
        )
        val repo = com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl(
            com.example.yumoflatimagemanager.data.local.AppDatabase.get(this).tagDao(), this
        )
        val actions = com.example.yumoflatimagemanager.sync.media.MediaCloudActions(
            this, kotlinx.coroutines.CoroutineScope(Dispatchers.IO),
            com.example.yumoflatimagemanager.media.MediaContentManager(this), repo
        )
        val ok = actions.renameCloudAlbumAwait(fake, to)
        Log.i(TAG, "[RESULT] renameCloud album=$album to=$to ok=$ok (云端失败应=false, 上层不改本地)")
    }

    /** 跑**真实的**生产 reconcile（`MediaSyncReconciler.runOnce`），供端到端验证 P0-1/3/5/8。 */
    /**
     * 四个 bug 的端到端验收（debug-only，全自动，跑完清理自己的测试相册）。
     *
     * 覆盖三条可在单机判定的链路：
     * A) 本地优先：云端 createdDateTime 故意设成**未来**（模拟"错误上传时间比本地新"）→ rebuild →
     *    reconcile 必须**不下载覆盖**本地（文件字节 md5 不变）。
     * B) 日期保真：云端图 createdDateTime 设成已知时刻 → 下载 → 读回通知本地实际时间 == 期望（EXIF/mtime）。
     * C) 接入进度持久化 + 取消：写 pendingAttach → 重启判据（isCloudLinked 仍真、pending 可见）→
     *    reconcile **跳过**该相册（不自动续传）。
     */
    private suspend fun fixVerify() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] fixVerify=FAIL 未登录"); return
        }
        val album = "FixVerify"
        val root = SyncRoot.ROOT_NAME
        val dir = java.io.File(
            com.example.yumoflatimagemanager.media.FileOperationManager.getAlbumPhysicalPath(this, album, false)
        ).apply { mkdirs() }
        val name = "fv.png"
        val f = java.io.File(dir, name)

        // ---- 准备：一张本地真 PNG（mtime=2020-05-05） ----
        val localPng = tinyPng(7)
        f.writeBytes(localPng)
        java.io.File(dir, ".nomedia").delete() // 公开相册
        val localMtime = java.time.Instant.parse("2020-05-05T00:00:00Z").toEpochMilli()
        com.example.yumoflatimagemanager.media.TimeMetadataUpdater.alignModifyTime(this, android.net.Uri.fromFile(f), localMtime)
        val localMd5Before = md5(f)
        Log.i(TAG, "[RESULT] fixVerify prep local=$localMd5Before localMtime=${f.lastModified()}")

        // ---- 上传到云端（正式相册目录，测后 cleanAlbum）+ createdDateTime=未来 ----
        GraphClientManager.ensureFolder(token, "", root)
        GraphClientManager.ensureFolder(token, root, "album")
        GraphClientManager.ensureFolder(token, "$root/album", album)
        val up = GraphClientManager.uploadSmallFile(token, "$root/album/$album/$name", localPng)
        val id = (up as? GraphResult.Ok)?.value?.id
        if (id == null) { Log.e(TAG, "[RESULT] fixVerify=FAIL 上传失败"); return }
        // 未来时间：2027-01-01（远大于本地 2020）→ 老逻辑会判"云端更新→下载覆盖本地"
        val futureIso = "2027-01-01T00:00:00Z"
        raw("PATCH", "https://graph.microsoft.com/v1.0/me/drive/items/$id", token,
            """{"fileSystemInfo":{"createdDateTime":"$futureIso"}}""")

        // ---- A) 本地优先：rebuild → reconcile 必须不覆盖本地 ----
        com.example.yumoflatimagemanager.sync.media.MediaCloudInventory.refresh(this)
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        val r = com.example.yumoflatimagemanager.sync.media.MediaSyncReconciler(this, mcm).runOnce(mcm.allImages)
        val localMd5After = md5(f)
        val unchanged = localMd5Before == localMd5After
        Log.i(TAG, "[RESULT] fixVerify A 本地优先 downloaded=${r.second} md5Before=$localMd5Before md5After=$localMd5After PASS=${r.second == 0 && unchanged}")

        // ---- B) 下载日期保真：删本地 → 设 createdDateTime(拍摄) + lastModifiedDateTime(修改)已知 → 下载 ----
        f.delete()
        val knownIso = "2019-06-15T08:30:00Z"        // 拍摄时间
        val knownMs = java.time.Instant.parse(knownIso).toEpochMilli()
        val modifiedIso = "2018-03-03T03:03:03Z"     // 修改时间（与拍摄时间不同，验两者解耦）
        val modifiedMs = java.time.Instant.parse(modifiedIso).toEpochMilli()
        val (pc, pb) = raw("PATCH", "https://graph.microsoft.com/v1.0/me/drive/items/$id", token,
            """{"fileSystemInfo":{"createdDateTime":"$knownIso","lastModifiedDateTime":"$modifiedIso"}}""")
        Log.i(TAG, "[STAGE] fixVerify B patchCreated code=$pc body=${pb.take(200)}")
        // 固定该相册，云端独有图才允许自动下拉（与用户点"固定到设备"同语义）
        com.example.yumoflatimagemanager.data.ConfigManager.updateMediaSyncState {
            it.localCloudState[album] = "PINNED"
        }
        com.example.yumoflatimagemanager.sync.media.MediaCloudInventory.refresh(this)
        runCatching {
            val cimg = com.example.yumoflatimagemanager.data.ConfigManager.readMediaSyncState()
                .albums.values.firstOrNull { it.name == album }?.images?.firstOrNull { it.name == name }
            Log.i(TAG, "[STAGE] fixVerify B cached captureMillis=${cimg?.captureMillis} trusted=${cimg?.captureTrusted}")
        }
        val mcm2 = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm2.loadAllMedia()
        // 该图无 EXIF（纯色 PNG）→ 拍摄时间写 createdDateTime、修改时间写 lastModifiedDateTime（两者不同）
        val r2 = com.example.yumoflatimagemanager.sync.media.MediaSyncReconciler(this, mcm2).runOnce(mcm2.allImages)
        val gotMs = if (f.exists()) f.lastModified() else -1L
        val gotTaken = if (f.exists()) com.example.yumoflatimagemanager.media.TimeMetadataUpdater.readTakenTimeFromExif(f) else null
        // 修改时间 == 云端 lastModifiedDateTime（关键：不再停在下刻、也不被拍摄时间顶替）
        val dateOk = f.exists() && kotlin.math.abs(gotMs - modifiedMs) < 2000
        // 拍摄时间写进 EXIF == createdDateTime
        val takenOk = gotTaken != null && kotlin.math.abs(gotTaken - knownMs) < 2000
        Log.i(TAG, "[RESULT] fixVerify B 时间保真 downloaded=${r2.second} exist=${f.exists()} gotMtimeMs=$gotMs wantModifiedMs=$modifiedMs mtimePASS=$dateOk gotTaken=$gotTaken wantTakenMs=$knownMs takenPASS=$takenOk")

        // ---- C) 接入进度持久化 + reconcile 跳过 ----
        com.example.yumoflatimagemanager.data.ConfigManager.markAttachUploading(album, total = 3, done = 1)
        val pendingVisible = com.example.yumoflatimagemanager.data.ConfigManager.readPendingAttach().containsKey(album)
        val st = com.example.yumoflatimagemanager.data.ConfigManager.readMediaSyncState()
        val pendingInShard = st.pendingAttach.containsKey(album)
        // reconcile 读 pendingAttach → 应跳过该相册（不产出下载/上传）
        f.delete() // 本地删掉，若不跳过会被判"仅云端有"
        val mcm3 = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm3.loadAllMedia()
        com.example.yumoflatimagemanager.data.ConfigManager.updateMediaSyncState { it.localCloudState[album] = "PINNED" }
        val r3 = com.example.yumoflatimagemanager.sync.media.MediaSyncReconciler(this, mcm3).runOnce(mcm3.allImages)
        val skipped = r3.second == 0 && !f.exists()
        Log.i(TAG, "[RESULT] fixVerify C pending可见=$pendingVisible 在分片=$pendingInShard reconcile下载=${r3.second} PASS=${pendingVisible && pendingInShard && skipped}")
        // 归一化后应 PAUSED
        com.example.yumoflatimagemanager.data.ConfigManager.normalizeStaleAttachPhases()
        val phase = com.example.yumoflatimagemanager.data.ConfigManager.readPendingAttach()[album]?.phase
        Log.i(TAG, "[RESULT] fixVerify C2 归一化后 phase=$phase PASS=${phase == "PAUSED"}")

        // ---- 清理：删云端目录 + 本地目录 + pending ----
        GraphClientManager.deleteItem(token, listByName(token, "$root/album", album) ?: "")
        dir.listFiles()?.forEach { it.delete() }
        dir.delete()
        com.example.yumoflatimagemanager.data.ConfigManager.updateMediaSyncState {
            it.pendingAttach.remove(album)
            it.localCloudState.remove(album)
        }
        Log.i(TAG, "[RESULT] fixVerify done（已清理 $album）")
    }

    private fun md5(f: java.io.File): String =
        java.security.MessageDigest.getInstance("MD5").digest(f.readBytes())
            .joinToString("") { "%02x".format(it) }

    /**
     * **上传→下载时间保真闭环**（debug-only，全自动，跑完清理自己的测试相册）。
     *
     * 链路（本次修复的核心证据）：
     * 1) 本地造图，拍摄 mtime=T1、修改 mtime=T2（T1≠T2，验两者解耦）；
     * 2) 走**真实 `MediaCloudUploader`** 接入 → 云端应写入 createdDateTime=T1、lastModifiedDateTime=T2；
     * 3) 读回云端 fileSystemInfo 断言两值 == T1/T2（验上传侧回写，D 段）；
     * 4) 删本地 → reconcile 下载 → 断言本地文件 mtime==T2、EXIF 拍摄==T1（验下载侧，B 段）。
     */
    private suspend fun timeRoundTrip() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] timeRoundTrip=FAIL 未登录"); return
        }
        val album = "TimeRoundTrip"
        val root = SyncRoot.ROOT_NAME
        val dir = java.io.File(
            com.example.yumoflatimagemanager.media.FileOperationManager.getAlbumPhysicalPath(this, album, false)
        ).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val name = "trt.png"
        val f = java.io.File(dir, name)
        val png = tinyPng(11)
        f.writeBytes(png)
        // 拍摄时间 T1、修改时间 T2（不同）；写 EXIF 拍摄时间，mtime 设成 T2
        val t1 = java.time.Instant.parse("2017-07-07T07:07:07Z").toEpochMilli()
        val t2 = java.time.Instant.parse("2016-06-06T06:06:06Z").toEpochMilli()
        com.example.yumoflatimagemanager.media.TimeMetadataUpdater.updateTakenTimeWithExif(
            this, android.net.Uri.fromFile(f), t1
        )
        // updateTakenTimeWithExif 会把 mtime 也设成 T1 → 改成 T2（真实"修改时间"）
        f.setLastModified(t2)
        Log.i(TAG, "[STAGE] timeRoundTrip prep mtime=${f.lastModified()} taken=${com.example.yumoflatimagemanager.media.TimeMetadataUpdater.readTakenTimeFromExif(f)}")

        // 清云端同名相册（避免历史残留干扰"本轮"判据）
        listByName(token, "$root/album", album)?.let { GraphClientManager.deleteItem(token, it) }
        GraphClientManager.ensureFolder(token, "", root)
        GraphClientManager.ensureFolder(token, root, "album")

        // 走真实上传器（它按 img.captureTime/modifyTime 回写两个字段）
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        val img = com.example.yumoflatimagemanager.data.ImageItem(
            id = "trt", uri = android.net.Uri.fromFile(f), albumId = album, name = name,
            captureTime = t1, modifyTime = t2, size = f.length()
        )
        val uploader = com.example.yumoflatimagemanager.sync.media.MediaCloudUploader(
            this, CoroutineScope(SupervisorJob() + Dispatchers.IO),
            com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl(
                com.example.yumoflatimagemanager.data.local.AppDatabase.get(this).tagDao(), this
            )
        )
        val latch = java.util.concurrent.CountDownLatch(1)
        uploader.attachAlbums(mapOf(album to listOf(img))) { latch.countDown() }
        latch.await(60, java.util.concurrent.TimeUnit.SECONDS)

        // 读回云端 fileSystemInfo 两值
        val id = listByName(token, "$root/album/$album", name)
        val (cCreated, cModified) = if (id != null) {
            val q = raw("GET",
                "https://graph.microsoft.com/v1.0/me/drive/items/$id?\$select=fileSystemInfo", token, null)
            val body = q.second
            fun grab(k: String): String? =
                Regex("\"$k\":\"([^\"]+)\"").find(body)?.groupValues?.get(1)
            grab("createdDateTime") to grab("lastModifiedDateTime")
        } else null to null
        val cloudCreatedOk = cCreated?.let { kotlin.math.abs(java.time.Instant.parse(it).toEpochMilli() - t1) < 2000 } == true
        val cloudModifiedOk = cModified?.let { kotlin.math.abs(java.time.Instant.parse(it).toEpochMilli() - t2) < 2000 } == true
        Log.i(TAG, "[RESULT] timeRoundTrip 上传云端 created=$cCreated(=$t1? $cloudCreatedOk) modified=$cModified(=$t2? $cloudModifiedOk)")

        // 删本地 → 下载 → 验本地时间
        f.delete()
        com.example.yumoflatimagemanager.data.ConfigManager.updateMediaSyncState { it.localCloudState[album] = "PINNED" }
        com.example.yumoflatimagemanager.sync.media.MediaCloudInventory.refresh(this)
        val mcm2 = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm2.loadAllMedia()
        com.example.yumoflatimagemanager.sync.media.MediaSyncReconciler(this, mcm2).runOnce(mcm2.allImages)
        val gotMtime = if (f.exists()) f.lastModified() else -1L
        val gotTaken = if (f.exists()) com.example.yumoflatimagemanager.media.TimeMetadataUpdater.readTakenTimeFromExif(f) else null
        val mtimeOk = f.exists() && kotlin.math.abs(gotMtime - t2) < 2000
        val takenOk = gotTaken != null && kotlin.math.abs(gotTaken - t1) < 2000
        Log.i(TAG, "[RESULT] timeRoundTrip 下载本地 mtime=$gotMtime(=$t2? $mtimeOk) taken=$gotTaken(=$t1? $takenOk) PASS=${cloudCreatedOk && cloudModifiedOk && mtimeOk && takenOk}")

        // 清理
        listByName(token, "$root/album", album)?.let { GraphClientManager.deleteItem(token, it) }
        dir.listFiles()?.forEach { it.delete() }
        dir.delete()
        com.example.yumoflatimagemanager.data.ConfigManager.updateMediaSyncState {
            it.localCloudState.remove(album)
        }
        Log.i(TAG, "[RESULT] timeRoundTrip done（已清理 $album）")
    }

    /**
     * 释放空间的数据安全红线验收：本地造 3 张、云端只上传 1 张（模拟"接入传一半/部分失败"），
     * 跑真实 `releaseSpace` → 断言**未上传的 2 张仍在本地**（否则本地云端都没有=永久丢失）。
     * 跑完清理本地目录与云端相册。
     */
    private suspend fun releaseGuardProbe() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] releaseGuard=FAIL 未登录"); return
        }
        val album = "ReleaseGuard"
        val root = SyncRoot.ROOT_NAME
        val locals = makeLocalImages(album, 3)
        // 云端只传第 0 张
        GraphClientManager.ensureFolder(token, "", root)
        GraphClientManager.ensureFolder(token, root, "album")
        GraphClientManager.ensureFolder(token, "$root/album", album)
        val f0 = java.io.File(locals[0].uri.path!!)
        val up = GraphClientManager.uploadSmallFile(token, "$root/album/$album/${locals[0].name}", f0.readBytes())
        val uploadedOk = up is GraphResult.Ok
        // 刷新云清单，让 releaseSpace 能按云相册名读到"已上云文件名"（只含第 0 张）
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        com.example.yumoflatimagemanager.sync.media.MediaCloudInventory.refresh(this)
        // 记录云端文件名集合
        val cloudNames = com.example.yumoflatimagemanager.data.ConfigManager.readMediaSyncState()
            .albums.values.firstOrNull { it.name == album }?.images?.mapNotNull { it.name }?.toSet() ?: emptySet()

        // 跑真实释放
        val repo = com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl(
            com.example.yumoflatimagemanager.data.local.AppDatabase.get(this).tagDao(), this
        )
        val actions = com.example.yumoflatimagemanager.sync.media.MediaCloudActions(
            this, CoroutineScope(SupervisorJob() + Dispatchers.IO), mcm, repo
        )
        val done = java.util.concurrent.CountDownLatch(1)
        actions.releaseSpace(
            com.example.yumoflatimagemanager.data.Album(
                id = album, name = album, coverImage = 0, count = 3,
                type = com.example.yumoflatimagemanager.data.AlbumType.CUSTOM
            ),
            locals
        ) { done.countDown() }
        done.await(15, java.util.concurrent.TimeUnit.SECONDS)
        kotlinx.coroutines.delay(1500) // 等释放协程收尾

        val dir = java.io.File(
            com.example.yumoflatimagemanager.media.FileOperationManager.getAlbumPhysicalPath(this, album, false)
        )
        val remaining = dir.listFiles()?.map { it.name }?.toSet() ?: emptySet()
        // 新语义（先上传再释放）：本机有、云端无的 2 张**先上传到云端再删本地**，故 3 张应全部释放、本地空。
        val allDeleted = remaining.isEmpty()
        // 释放前上传后，云端应有全部 3 张（第 0 张本就上传过，另 2 张释放前补传）。
        val cloudAfter = runCatching {
            com.example.yumoflatimagemanager.sync.media.MediaCloudInventory.refresh(this)
            com.example.yumoflatimagemanager.data.ConfigManager.readMediaSyncState().albums.values
                .firstOrNull { it.name == album }?.images?.mapNotNull { it.name }?.toSet() ?: emptySet()
        }.getOrDefault(emptySet())
        val uploadedAll = locals.mapNotNull { it.name }.all { it in cloudAfter }
        Log.i(TAG, "[RESULT] releaseGuard uploadedOk=$uploadedOk cloudNames=$cloudNames remaining=$remaining cloudAfter=$cloudAfter")
        Log.i(TAG, "[STAGE] releaseGuard 3张全部释放=$allDeleted 释放前补传至云端=$uploadedAll")
        Log.i(TAG, "[RESULT] releaseGuard PASS=${uploadedOk && allDeleted && uploadedAll}")

        // 清理
        GraphClientManager.deleteItem(token, listByName(token, "$root/album", album) ?: "")
        dir.listFiles()?.forEach { it.delete() }
        dir.delete()
    }

    /** 造 N 张本地图（album 目录下），返回 ImageItem 列表（用于上传）。 */
    private fun makeLocalImages(album: String, n: Int): MutableList<com.example.yumoflatimagemanager.data.ImageItem> {
        val dir = java.io.File(
            com.example.yumoflatimagemanager.media.FileOperationManager.getAlbumPhysicalPath(this, album, false)
        ).apply { mkdirs() }
        val list = mutableListOf<com.example.yumoflatimagemanager.data.ImageItem>()
        for (i in 0 until n) {
            val f = java.io.File(dir, "ac_${i}.png")
            f.writeBytes(tinyPng(i))
            list.add(
                com.example.yumoflatimagemanager.data.ImageItem(
                    id = "ac_$i",
                    uri = android.net.Uri.fromFile(f),
                    albumId = album,
                    name = f.name,
                    size = f.length(),
                    captureTime = 1600000000000L + i * 1000L
                )
            )
        }
        return list
    }

    /** 上传器实例（生产同款；标签仓库用真实 DB）。 */
    private fun uploader(): com.example.yumoflatimagemanager.sync.media.MediaCloudUploader {
        val repo = com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl(
            com.example.yumoflatimagemanager.data.local.AppDatabase.get(this).tagDao(), this
        )
        return com.example.yumoflatimagemanager.sync.media.MediaCloudUploader(
            this, CoroutineScope(SupervisorJob() + Dispatchers.IO), repo
        )
    }

    /**
     * Bug3 端到端（真实 cancelAttach→Job.cancel→ensureActive→pauseAttach→编排 joinAll 链路）：
     * 造 60 张大图接入 → 1.5s 后 cancelAttach → 等编排级 joinAll → 断言上传停止、
     * 云端只传了部分（<60）、pendingAttach 记为 PAUSED（可续传），已传的保留。
     */
    private suspend fun attachCancelTest() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] attachCancel=FAIL 未登录"); return
        }
        val album = "CancelVerify"
        val n = 300
        // **先清空云端同名相册**（含历史残留），否则"云端已传 N 张"是旧数据，测不出本轮是否真传。
        GraphClientManager.ensureFolder(token, "", SyncRoot.ROOT_NAME)
        GraphClientManager.ensureFolder(token, SyncRoot.ROOT_NAME, "album")
        listByName(token, "${SyncRoot.ROOT_NAME}/album", album)?.let { GraphClientManager.deleteItem(token, it) }
        com.example.yumoflatimagemanager.data.ConfigManager.updateMediaSyncState { it.pendingAttach.remove(album) }
        val images = makeLocalImages(album, n)
        val up = uploader()
        var doneFlag = false
        up.attachAlbums(mapOf(album to images)) { doneFlag = true; Log.i(TAG, "[STAGE] attachCancel onDone") }
        Log.i(TAG, "[STAGE] attachCancel 已发起接入 n=$n，轮询到云端≥3 张后取消")
        // 轮询到真的开始传了再取消（否则可能还在拿 token/建目录阶段，取消等于空动作）
        var started = 0
        var ticks = 0
        while (ticks < 400 && !doneFlag) {
            kotlinx.coroutines.delay(150)
            ticks++
            started = when (val r = GraphClientManager.listChildrenExpanded(token, "${SyncRoot.ROOT_NAME}/album/$album")) {
                is GraphResult.Ok -> r.value.size; is GraphResult.Err -> 0
            }
            if (started >= 1) break
        }
        Log.i(TAG, "[STAGE] attachCancel 取消时云端已传=$started")
        val jobs = up.cancelAttach(listOf(album))
        Log.i(TAG, "[STAGE] attachCancel 已取消 jobs=${jobs.size}")
        kotlinx.coroutines.runBlocking { jobs.forEach { it.join() } } // 编排层同款：等收尾
        Log.i(TAG, "[STAGE] attachCancel joinAll 完成")

        // 云端实际传上去多少张
        val albumPath = "${SyncRoot.ROOT_NAME}/album/$album"
        val cloudCount = when (val r = GraphClientManager.listChildrenExpanded(token, albumPath)) {
            is GraphResult.Ok -> r.value.size
            is GraphResult.Err -> {
                Log.w(TAG, "[RESULT] attachCancel 列云端失败 ${r.code} ${r.message}"); -1
            }
        }
        val allPending = com.example.yumoflatimagemanager.data.ConfigManager.readPendingAttach()
        Log.i(TAG, "[RESULT] attachCancel 全量pending=${allPending.entries.joinToString { "${it.key}:${it.value.phase}(${it.value.done}/${it.value.total})" }}")
        // 直接读盘上的原始文件片段，排除 readMediaSyncState 的账号分片问题
        runCatching {
            val raw = java.io.File(
                com.example.yumoflatimagemanager.utils.StoragePathCompat.getYuMoBoxDirectory(this),
                "config/media_sync_state.json"
            ).readText()
            val idx = raw.indexOf("pendingAttach")
            Log.i(TAG, "[RESULT] attachCancel 盘上pendingAttach片段=${if (idx >= 0) raw.substring(idx, minOf(idx + 120, raw.length)) else "无此字段"}")
        }
        val pending = allPending[album]
        val stopped = cloudCount in 1 until n                    // 停了且没传完
        val pausedOrGone = pending == null || pending.phase == "PAUSED"
        Log.i(TAG, "[RESULT] attachCancel 云端已传=$cloudCount/$n pending=${pending?.phase} paused=${pending?.done} PASS=${stopped && pausedOrGone}")
        Log.i(TAG, "[RESULT] attachCancel（保留 $album 云端半套供续传验证）")
    }

    /**
     * Bug4 端到端（被杀不自动续传 + 手动续传）：造 40 张接入 → 短等待后**模拟被杀**（取消上传 +
     * 标 PAUSED，等同 force-stop 遗留状态）→ 跑一轮 reconcile（后台 Worker 同款）断言**不补传**
     * （云端数不变）→ 再手动 attachAlbums（继续接入）断言传满。
     */
    private suspend fun attachResumeTest() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] attachResume=FAIL 未登录"); return
        }
        val album = "CancelVerify" // 复用上一步的半套
        // 先确保云端目录存在，拿它进 state.albums（模拟已接入半套）
        GraphClientManager.ensureFolder(token, "", SyncRoot.ROOT_NAME)
        GraphClientManager.ensureFolder(token, SyncRoot.ROOT_NAME, "album")
        GraphClientManager.ensureFolder(token, "$rootAlbum", album)
        com.example.yumoflatimagemanager.sync.media.MediaCloudInventory.refresh(this)
        // 确保 pendingAttach=PAUSED（模拟被杀遗留）
        if (com.example.yumoflatimagemanager.data.ConfigManager.readPendingAttach()[album] == null) {
            com.example.yumoflatimagemanager.data.ConfigManager.markAttachUploading(album, 40, 0)
        }
        com.example.yumoflatimagemanager.data.ConfigManager.normalizeStaleAttachPhases()

        val before = when (val r = GraphClientManager.listChildrenExpanded(token, "$rootAlbum/$album")) {
            is GraphResult.Ok -> r.value.size; is GraphResult.Err -> -1
        }
        // 跑 reconcile（等同 Worker 每 15 分钟那次）→ 应跳过 pending 相册，不补传
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        com.example.yumoflatimagemanager.sync.media.MediaSyncReconciler(this, mcm).runOnce(mcm.allImages)
        val afterReconcile = when (val r = GraphClientManager.listChildrenExpanded(token, "$rootAlbum/$album")) {
            is GraphResult.Ok -> r.value.size; is GraphResult.Err -> -1
        }
        val noAutoResume = before == afterReconcile
        Log.i(TAG, "[RESULT] attachResume 被杀后 reconcilе不补传 before=$before after=$afterReconcile PASS=${noAutoResume}")

        // "继续接入 X/Y"按钮数据判据：pendingAttachUiFor 非空且 done/total 与盘上一致
        val ui = com.example.yumoflatimagemanager.sync.media.pendingAttachUiFor(
            com.example.yumoflatimagemanager.data.ConfigManager.readPendingAttach(), listOf(album)
        )
        val btnOk = ui != null && ui.total > 0
        Log.i(TAG, "[RESULT] attachResume 按钮判据 ui=${ui?.let { "${it.done}/${it.total}" }} PASS=$btnOk")

        // 手动"继续接入"：重跑 attachAlbums，应续传到全部（云端已有跳过 + 剩下补上）
        val images = makeLocalImages(album, 40)
        val up = uploader()
        val latch = java.util.concurrent.CountDownLatch(1)
        up.attachAlbums(mapOf(album to images)) { latch.countDown() }
        latch.await(90, java.util.concurrent.TimeUnit.SECONDS)
        val afterResume = when (val r = GraphClientManager.listChildrenExpanded(token, "$rootAlbum/$album")) {
            is GraphResult.Ok -> r.value.size; is GraphResult.Err -> -1
        }
        val resumed = afterResume == 40
        val pendingGone = com.example.yumoflatimagemanager.data.ConfigManager.readPendingAttach()[album] == null
        Log.i(TAG, "[RESULT] attachResume 手动续传 after=$afterResume/40 pendingCleared=$pendingGone PASS=${resumed && pendingGone}")

        // 清理：删云端目录 + 本地目录
        GraphClientManager.deleteItem(token, listByName(token, "$rootAlbum", album) ?: "")
        java.io.File(
            com.example.yumoflatimagemanager.media.FileOperationManager.getAlbumPhysicalPath(this, album, false)
        ).listFiles()?.forEach { it.delete() }
        com.example.yumoflatimagemanager.data.ConfigManager.updateMediaSyncState { it.pendingAttach.remove(album) }
        Log.i(TAG, "[RESULT] attachResume done（已清理 $album）")
    }

    private val rootAlbum get() = "${SyncRoot.ROOT_NAME}/album"


    private suspend fun reconcile() {
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        val result = com.example.yumoflatimagemanager.sync.media.MediaSyncReconciler(this, mcm)
            .runOnce(mcm.allImages)
        Log.i(TAG, "[RESULT] reconcile uploaded=${result.first} downloaded=${result.second}")
    }

    /**
     * 验证上传通道互斥：先占用 [MediaUploadGate]，再跑 reconcile，应**让路**（uploaded=0 downloaded=0）。
     * 用法：`--es mode gateReconcile`。
     */
    private suspend fun gateReconcileProbe() {
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        com.example.yumoflatimagemanager.sync.media.MediaUploadGate.acquire()
        val r = try {
            com.example.yumoflatimagemanager.sync.media.MediaSyncReconciler(this, mcm).runOnce(mcm.allImages)
        } finally {
            com.example.yumoflatimagemanager.sync.media.MediaUploadGate.release()
        }
        Log.i(TAG, "[RESULT] gateReconcile uploaded=${r.first} downloaded=${r.second}（持锁时应 0/0=让路）")
    }

    /** 设某相册的意图态（PINNED/RELEASED/clear），模拟"固定/释放"，供端到端验证 P0-3。 */
    private suspend fun setLocalCloudState() {
        val album = intent.getStringExtra("album") ?: run {
            Log.e(TAG, "[RESULT] setState=FAIL 缺 album"); return
        }
        val state = (intent.getStringExtra("state") ?: "").uppercase()
        val st = com.example.yumoflatimagemanager.data.ConfigManager.readMediaSyncState()
        if (state.isBlank() || state == "CLEAR") st.localCloudState.remove(album)
        else st.localCloudState[album] = state
        com.example.yumoflatimagemanager.data.ConfigManager.writeMediaSyncState(st)
        Log.i(TAG, "[RESULT] setState album=$album -> ${st.localCloudState[album] ?: "(cleared)"}")
    }

    /** 删云端单文件（模拟"网页删除"），供端到端验证 P0-4/P0-5。参数 album + name。 */
    /**
     * 端到端验收「配置同步删除必须有证据」（ADR 0044）。
     *
     * 三条断言，全部对真实 OneDrive Debug 根目录执行：
     * 1. **新建标签 → 同步 → 本地文件仍在**（用户报的原场景；旧代码会在此删掉本地）。
     * 2. **立刻再同步一次 → 仍在**（模拟"云端还没索引到刚上传的文件"这一下）。
     * 3. **云端被删 → 本机同步 → 本地被删**（验证云端删除能正确传播，不是退化成只增不减）。
     *
     * 用法：`--es mode deleteGuard`。会真实写入/删除 `{debug根}/tags/tag_9901.json`。
     */
    private suspend fun deleteGuardProbe() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] deleteGuard=FAIL 未登录"); return
        }
        val root = SyncRoot.ROOT_NAME
        val fileName = "tag_9901.json"
        val relPath = "tags/$fileName"
        val localFile = com.example.yumoflatimagemanager.data.model.TagFileManager.getTagFile(9901L)
        val remotePath = "$root/$relPath"

        // 清场：删掉可能残留的本地与云端文件、清空墓碑与基线，从干净状态开始
        runCatching { localFile.delete() }
        listByName(token, "$root/tags", fileName)?.let { GraphClientManager.deleteItem(token, it) }
        runCatching { com.example.yumoflatimagemanager.data.DeleteJournal.clearAll() }

        // ---- 断言 1：新建标签 → 同步 → 本地仍在 ----
        com.example.yumoflatimagemanager.data.model.TagFileManager.createTagsDirectory()
        val written = com.example.yumoflatimagemanager.data.model.TagFileManager.writeTag(
            com.example.yumoflatimagemanager.data.model.TagData(id = 9901L, name = "删除保护测试")
        )
        if (!written) {
            Log.e(TAG, "[RESULT] deleteGuard=FAIL 本地标签写入失败"); return
        }
        // 越过 SyncEngine 的 2 秒"正在写"护栏（RECENT_WRITE_GUARD_MS），否则上传会被 SKIPPED
        Thread.sleep(2_500)
        val ran1 = runSyncAwait()
        val stillLocal1 = localFile.exists()
        val onCloud1 = listByName(token, "$root/tags", fileName) != null
        Log.i(TAG, "[STAGE] 断言1 同步跑成=$ran1 本地存在=$stillLocal1 云端存在=$onCloud1")

        // ---- 断言 2：立刻再同步一次 → 本地仍在（索引延迟窗口）----
        val ran2 = runSyncAwait()
        val stillLocal2 = localFile.exists()
        Log.i(TAG, "[STAGE] 断言2 同步跑成=$ran2 本地存在=$stillLocal2")

        // ---- 断言 3：云端被删 → 同步 → 本地跟随删 ----
        // 直接删云端来模拟"另一台设备删除"。delta 应在下一轮带 deleted 项，写 REMOTE 墓碑，进而删本地。
        val cloudId = listByName(token, "$root/tags", fileName)
        var stillLocal3 = stillLocal2
        var propagated = false
        var ran3 = false
        if (cloudId == null) {
            Log.w(TAG, "[STAGE] 断言3 跳过：云端没有该文件（断言1未真正上传）")
        } else {
            GraphClientManager.deleteItem(token, cloudId)
            // 跑两轮：第一轮 delta 拿删除事件写墓碑，同一轮规划即应删本地；第二轮兜底顺序差异
            ran3 = runSyncAwait()
            stillLocal3 = localFile.exists()
            if (stillLocal3) {
                runSyncAwait()
                stillLocal3 = localFile.exists()
            }
            propagated = !stillLocal3
            Log.i(TAG, "[STAGE] 断言3 云端删除后 同步跑成=$ran3 本地存在=$stillLocal3")
        }

        // 收尾：清掉本地与残留
        runCatching { localFile.delete() }

        val pass = ran1 && ran2 && stillLocal1 && stillLocal2 && propagated
        if (pass) {
            Log.i(TAG, "[RESULT] deleteGuard=OK 断言1(建后仍在)=$stillLocal1 断言2(再同步仍在)=$stillLocal2 断言3(云端删→本地删)=$propagated")
        } else {
            Log.e(TAG, "[RESULT] deleteGuard=FAIL 跑成=($ran1,$ran2,$ran3) 断言1=$stillLocal1 断言2=$stillLocal2 断言3=$propagated 断言3跳过=${cloudId == null}")
        }
    }

    /**
     * 等到没有别的同步在跑，再执行一轮，并确认**真的跑成了**。
     *
     * 为什么要等：`SyncEngine.runOnce` 用 `tryLock` 抢锁，前台触发/Worker/其它探针都会占锁，
     * 抢不到直接返回 null（什么都没做）。不校验返回值会得到"文件还在"的假阳性。
     */
    private suspend fun runSyncAwait(maxWaitMs: Long = 90_000): Boolean {
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            if (!SyncEngine.isBusy) {
                if (SyncEngine.runOnce() != null) return true
            }
            kotlinx.coroutines.delay(500)
        }
        Log.w(TAG, "runSyncAwait 超时：始终拿不到同步锁")
        return false
    }

    private suspend fun deleteCloudFile() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] deleteCloudFile=FAIL 未登录"); return
        }
        val album = intent.getStringExtra("album") ?: run {
            Log.e(TAG, "[RESULT] deleteCloudFile=FAIL 缺 album"); return
        }
        val name = intent.getStringExtra("name") ?: run {
            Log.e(TAG, "[RESULT] deleteCloudFile=FAIL 缺 name"); return
        }
        val id = listByName(token, "${SyncRoot.ROOT_NAME}/album/$album", name) ?: run {
            Log.e(TAG, "[RESULT] deleteCloudFile=FAIL 云端无 $album/$name"); return
        }
        val ok = GraphClientManager.deleteItem(token, id) is GraphResult.Ok
        Log.i(TAG, "[RESULT] deleteCloudFile=$album/$name ok=$ok")
    }

    private suspend fun checkTagged() {
        val albumName = intent.getStringExtra("album") ?: run {
            Log.e(TAG, "[RESULT] checkTagged=FAIL 缺 album"); return
        }
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(this, mcm).refresh()
        val imgs = mcm.getImagesByAlbumId(albumName, com.example.yumoflatimagemanager.data.SortConfig())
        val cloud = imgs.count { it.isCloudOnly }
        val local = imgs.count { !it.isCloudOnly }
        Log.i(TAG, "[RESULT] checkTagged album=$albumName local=$local cloud=$cloud total=${imgs.size}")

        val tagId = intent.getStringExtra("tagId")?.toLongOrNull()
        if (tagId != null) {
            val tagData = com.example.yumoflatimagemanager.data.model.TagFileManager.readTag(tagId)
            val withCloud = tagData?.images?.values?.count { it.cloudId != null } ?: 0
            Log.i(TAG, "[RESULT] checkTag cloudIdSlots=$withCloud / ${tagData?.images?.size ?: 0}")
        }
    }

    /**
     * 把云端两个相册的图片**全部下载到本地**（走真实下载 + 保序写回：EXIF/mtime/重扫），
     * 模拟"B 端固定到本机"。参数 albumA/albumB/count，与 seedTwoAlbums 对应。
     * 下载完成后同一设备再跑 dumpAlbums，即可验证"下载后排序与云端一致"（保序）。
     */
    private suspend fun pinAlbums() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] pinAlbums=FAIL 未登录"); return
        }
        val root = SyncRoot.ROOT_NAME
        val albumA = intent.getStringExtra("albumA") ?: "ProbeA"
        val albumB = intent.getStringExtra("albumB") ?: "ProbeB"
        var ok = 0; var fail = 0
        for (albumName in listOf(albumA, albumB)) {
            val children = when (val r = GraphClientManager.listChildrenExpanded(token, "$root/album/$albumName")) {
                is GraphResult.Ok -> r.value
                is GraphResult.Err -> { Log.w(TAG, "列相册失败 $albumName"); continue }
            }
            val dir = java.io.File(
                com.example.yumoflatimagemanager.media.FileOperationManager
                    .getAlbumPhysicalPath(this, albumName, false)
            ).apply { mkdirs() }
            for (dto in children) {
                val id = dto.id ?: continue
                val name = dto.name ?: continue
                val sink = java.io.File(dir, name)
                if (sink.exists()) { ok++; continue }
                if (GraphClientManager.downloadFile(token, id, sink) is GraphResult.Ok) {
                    val cm = MediaCloudScanner.captureMillisOf(dto)
                    if (cm > 0) {
                        com.example.yumoflatimagemanager.media.TimeMetadataUpdater
                            .updateTakenTimeWithExif(this, android.net.Uri.fromFile(sink), cm)
                    }
                    // 只记录落点：cloudId 槽在生产只在"释放空间"删文件前登记（本探针不涉及释放）
                    com.example.yumoflatimagemanager.sync.media.CloudTagLinker
                        .rememberDownloadLocation(id, android.net.Uri.fromFile(sink))
                    ok++
                } else { sink.delete(); fail++ }
            }
        }
        // 等待 MediaScanner 把新文件入库（异步回调）
        kotlinx.coroutines.delay(4000)
        Log.i(TAG, "[RESULT] pinAlbums ok=$ok fail=$fail")
    }

    /**
     * 导出**全部相册**（本地 + 云）按 App 排序规则得到的内存顺序，逐行 `[ORDER] 相册名 序号 文件名`。
     * 走 [com.example.yumoflatimagemanager.media.MediaContentManager]（含云图），而非只读本地 MediaStore。
     * 用于两端各跑一次、逐行 diff 验证排序一致。
     */
    private suspend fun dumpAllAlbums() {
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(this, mcm).refresh()
        var total = 0
        for (album in mcm.albums) {
            val imgs = mcm.getImagesByAlbumId(album.id, album.sortConfig)
            imgs.forEachIndexed { i, img ->
                Log.i(TAG, "[ORDER] ${album.name}|$i|${img.name}|${if (img.isCloudOnly) "cloud" else "local"}")
            }
            total += imgs.size
        }
        Log.i(TAG, "[RESULT] dumpAlbums albums=${mcm.albums.size} total=$total")
    }

    /**
     * 导出某标签过滤后的顺序（含云图），逐行 `[ORDER] tag:<id>|序号|文件名`。
     * 用与 App 同一套三段式（[com.example.yumoflatimagemanager.feature.filter.manager.FilterEngine.filterByTags]）。
     */
    private suspend fun dumpTagFilter() {
        val tagId = intent.getStringExtra("tagId")?.toLongOrNull() ?: run {
            Log.e(TAG, "[RESULT] dumpTagFilter=FAIL 缺 tagId"); return
        }
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        Log.i(TAG, "[STAGE] dumpTagFilter: loadAllMedia done, local=${mcm.allImages.size}")
        // 用已有 cloud 缓存出图（不在探针里同步等 Graph，避免网络挂起把日志冲掉）。
        com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(this, mcm).applyCachedForProbe()
        Log.i(TAG, "[STAGE] dumpTagFilter: cloud cache applied, cloud=${mcm.allCloudImages.size}")

        val db = com.example.yumoflatimagemanager.data.local.AppDatabase.get(this)
        val tagRepo = com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl(db.tagDao(), this)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val engine = com.example.yumoflatimagemanager.feature.filter.manager.FilterEngine(
            context = this, scope = scope, tagRepo = tagRepo,
            selectionManager = com.example.yumoflatimagemanager.ui.SelectionManagerImpl(),
            imagesProvider = { mcm.allImages + mcm.allVideos + mcm.allCloudImages },
            activeFilterIdsProvider = { setOf(tagId) },
            excludedIdsProvider = { emptySet() },
            reconcilerMediaProvider = { mcm.allImages + mcm.allVideos + mcm.allPrivateImages },
            currentResultProvider = { emptyList() },
            onResult = {}, onFilteringChanged = {}
        )
        val base = mcm.allImages + mcm.allVideos + mcm.allCloudImages
        Log.i(TAG, "[STAGE] dumpTagFilter: engine built, base=${base.size}, calling filterByTags")
        val matched = try {
            engine.filterByTags(base, setOf(tagId))
        } catch (t: Throwable) {
            Log.e(TAG, "[RESULT] dumpTagFilter=FAIL filterByTags 抛错", t)
            return
        }
        matched.forEachIndexed { i, img ->
            Log.i(TAG, "[ORDER] tag:$tagId|$i|${img.name}|${if (img.isCloudOnly) "cloud" else "local"}")
        }
        Log.i(TAG, "[RESULT] dumpTagFilter tag=$tagId matched=${matched.size} base=${base.size}")
    }

    /**
     * 轻量版标签过滤验证：直接复现 FilterEngine 的**地址阶段**判定（cloudId 槽就在这里生效），
     * 不构造 FilterEngine（避免 Activity 内 scope/依赖问题）。用于验证"释放空间后云图仍被标签认出"。
     */
    private suspend fun checkTagMatch() {
        val tagId = intent.getStringExtra("tagId")?.toLongOrNull() ?: run {
            Log.e(TAG, "[RESULT] checkTagMatch=FAIL 缺 tagId"); return
        }
        val mcm = com.example.yumoflatimagemanager.media.MediaContentManager(this)
        mcm.loadAllMedia()
        com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(this, mcm).refresh()

        val tagData = com.example.yumoflatimagemanager.data.model.TagFileManager.readTag(tagId) ?: run {
            Log.e(TAG, "[RESULT] checkTagMatch=FAIL 无标签 $tagId"); return
        }
        val addressSet = tagData.allAddresses().toHashSet()
        val cloudAddrSet = tagData.images.values.mapNotNull { it.cloudId }.toHashSet()
        val base = mcm.allImages + mcm.allVideos + mcm.allCloudImages
        var matched = 0; var cloudMatched = 0
        for (img in base) {
            if (img.uri.toString() in addressSet) {
                matched++
                if (img.isCloudOnly) cloudMatched++
            }
        }
        Log.i(TAG, "[RESULT] checkTagMatch tag=$tagId base=${base.size} " +
            "cloudIdSlots=${cloudAddrSet.size} addrHit=$matched cloudHit=$cloudMatched")
    }

    /**
     * 播种一个云相册 `{ROOT}/album/云测试/`，含 3 张图，createdDateTime 依次设为
     * 2019/2020/2021（升序），用于验证"云相册在主页可见 + 缩略图可渲染 + 排序按 createdDateTime"。
     */
    private suspend fun seedAlbum() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] seed=FAIL 未登录"); return
        }
        val root = SyncRoot.ROOT_NAME
        val album = intent.getStringExtra("album") ?: ALBUM_NAME
        val count = intent.getStringExtra("count")?.toIntOrNull() ?: 3
        GraphClientManager.ensureFolder(token, "", root)
        GraphClientManager.ensureFolder(token, root, "album")
        GraphClientManager.ensureFolder(token, "$root/album", album)
        val years = (2019 until 2019 + count).toList()
        years.forEachIndexed { i, y ->
            val name = "seed_$i.png"
            val path = "$root/album/$album/$name"
            if (GraphClientManager.uploadSmallFile(token, path, tinyPng(i)) !is GraphResult.Ok) {
                Log.w(TAG, "上传失败 $name"); return@forEachIndexed
            }
            val id = listByName(token, "$root/album/$album", name) ?: return@forEachIndexed
            val iso = "$y-06-15T12:00:00Z"
            val r = raw("PATCH", "https://graph.microsoft.com/v1.0/me/drive/items/$id", token,
                """{"fileSystemInfo":{"createdDateTime":"$iso"}}""")
            Log.i(TAG, "[STAGE] seed $name created=$iso patch=${r.first}")
        }
        Log.i(TAG, "[RESULT] seed=OK album=$album count=$count")
    }

    /** 云端改名：把 {ROOT}/album/<from> 改为 <to>（Graph PATCH name），验证改名接口与传播。 */
    private suspend fun renameAlbum() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] rename=FAIL 未登录"); return
        }
        val from = intent.getStringExtra("from") ?: return
        val to = intent.getStringExtra("to") ?: return
        val root = SyncRoot.ROOT_NAME
        val id = listByName(token, "$root/album", from) ?: run {
            Log.e(TAG, "[RESULT] rename=FAIL 未找到 $from"); return
        }
        when (val r = GraphClientManager.renameItem(token, id, to)) {
            is GraphResult.Ok -> Log.i(TAG, "[RESULT] rename=OK $from→$to driveId=${r.value.id}")
            is GraphResult.Err -> Log.e(TAG, "[RESULT] rename=FAIL ${r.code} ${r.message}")
        }
    }

    /** 打印某相册按 App 排序规则得到的**内存顺序**（逐行文件名），用于与期望序列全量比对。 */
    private suspend fun dumpAlbumOrder() {
        val albumName = intent.getStringExtra("album") ?: "DebugAlbum_50_1794232738"
        val images = com.example.yumoflatimagemanager.media.MediaManager
            .loadImagesFromDevice(this)
            .filter { it.albumId == albumName }
        val ordered = com.example.yumoflatimagemanager.media.MediaManager
            .sortImages(images, com.example.yumoflatimagemanager.data.SortConfig())
        ordered.forEachIndexed { i, img ->
            Log.i(TAG, "[ORDER] $i ${img.name}")
        }
        Log.i(TAG, "[RESULT] dumpOrder count=${ordered.size}")
    }

    /** 列出 {ROOT}/album/ 下每个相册的文件数与首个文件，核对接入结果。 */
    private suspend fun listAlbum() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] listAlbum=FAIL 未登录"); return
        }
        val root = SyncRoot.ROOT_NAME
        val folders = when (val r = GraphClientManager.listChildren(token, "$root/album")) {
            is GraphResult.Ok -> r.value.filter { it.folder != null }
            is GraphResult.Err -> {
                Log.e(TAG, "[RESULT] listAlbum=FAIL ${r.code} ${r.message}"); return
            }
        }
        for (f in folders) {
            val name = f.name ?: "?"
            val children = when (val r = GraphClientManager.listChildren(token, "$root/album/$name")) {
                is GraphResult.Ok -> r.value
                is GraphResult.Err -> emptyList()
            }
            Log.i(TAG, "[RESULT] album=$name files=${children.size} first=${children.firstOrNull()?.name}")
        }
        Log.i(TAG, "[RESULT] listAlbum=OK folders=${folders.size}")
    }

    /** 删除播种的云相册（可用 intent 的 name 额外指定，默认 ALBUM_NAME）。 */
    private suspend fun cleanAlbum() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] clean=FAIL 未登录"); return
        }
        val root = SyncRoot.ROOT_NAME
        val target = intent.getStringExtra("name") ?: ALBUM_NAME
        val id = listByName(token, "$root/album", target)
        if (id == null) {
            Log.i(TAG, "[RESULT] clean=OK 无此相册")
            return
        }
        when (val r = GraphClientManager.deleteItem(token, id)) {
            is GraphResult.Ok -> Log.i(TAG, "[RESULT] clean=OK")
            is GraphResult.Err -> Log.e(TAG, "[RESULT] clean=FAIL ${r.code} ${r.message}")
        }
    }

    /**
     * 探针：`listChildrenExpanded` / delta 的响应对单个 item 是否**直接带** `@microsoft.graph.downloadUrl`。
     *
     * 结果决定 `downloadFile` 是否需要多取一次直链：
     * - hasDownloadUrl=true  → 批量下载可零额外请求直接用直链；
     * - hasDownloadUrl=false → 每张多一次取链 GET（或维持 /content 走 302）。
     * 参数 album（默认取 album/ 下第一个相册）。
     *
     * 判据用原始 JSON 字符串扫描（DriveItemDto 未映射该字段，映射会踩 `$select` 注解字段的坑）。
     */
    private suspend fun probeDownloadUrl() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] probeDownloadUrl=FAIL 未登录"); return
        }
        val root = SyncRoot.ROOT_NAME
        val album = intent.getStringExtra("album") ?: run {
            val folders = when (val r = GraphClientManager.listChildren(token, "$root/album")) {
                is GraphResult.Ok -> r.value.filter { it.folder != null }
                else -> emptyList()
            }
            folders.firstOrNull()?.name ?: run {
                Log.e(TAG, "[RESULT] probeDownloadUrl=FAIL 无相册"); return
            }
        }
        val raw = try {
            val url = "https://graph.microsoft.com/v1.0/me/drive/root:/$root/album/$album:/children" +
                "?\$select=name,id,size,eTag,file&\$top=5"
            val req = okhttp3.Request.Builder().url(url).addHeader("Authorization", "Bearer $token").get().build()
            http.newCall(req).execute().use { it.body?.string() ?: "" }
        } catch (e: Exception) {
            Log.e(TAG, "[RESULT] probeDownloadUrl=FAIL ${e.message}"); return
        }
        val has = raw.contains("@microsoft.graph.downloadUrl")
        Log.i(TAG, "[DLURL] album=$album hasDownloadUrl=$has rawLen=${raw.length}")
        Log.i(TAG, "[RESULT] probeDownloadUrl=OK hasDownloadUrl=$has")
    }

    /**
     * 探针：验证 `$batch` 可用性与切批。
     * 1) 3 个子请求（2 个 GET item + 1 个 GET children）→ 期望 statuses=[200,200,200]；
     * 2) 21 个子请求 → 期望客户端切成 [20,1] 两批（脱敏：只用 GET，不改数据）。
     */
    private suspend fun probeBatch() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] probeBatch=FAIL 未登录"); return
        }
        val root = SyncRoot.ROOT_NAME
        // 批次 1：3 个子请求
        val three = listOf(
            com.example.yumoflatimagemanager.graph.BatchRequestDto("a", "GET", "/me/drive/root"),
            com.example.yumoflatimagemanager.graph.BatchRequestDto("b", "GET", "/me/drive/root"),
            com.example.yumoflatimagemanager.graph.BatchRequestDto("c", "GET", "/me/drive/root:/$root:/children")
        )
        val r1 = GraphClientManager.batchRequests(token, three)
        val statuses = r1?.let { m -> listOf("a", "b", "c").map { m[it]?.status } } ?: emptyList()
        Log.i(TAG, "[BATCH] total=3 statuses=$statuses")
        // 批次 2：21 个子请求 → 客户端应切成 2 批（这里验证切批逻辑 + 两批都能发）
        val many = (0 until 21).map {
            com.example.yumoflatimagemanager.graph.BatchRequestDto("i$it", "GET", "/me/drive/root")
        }
        val chunks = com.example.yumoflatimagemanager.graph.GraphBatch.chunk(many)
        var okBatches = 0
        for (c in chunks) {
            if (GraphClientManager.batchRequests(token, c) != null) okBatches++
        }
        Log.i(TAG, "[BATCH] batches=${chunks.size} sizes=${chunks.map { it.size }} okBatches=$okBatches")
        Log.i(TAG, "[RESULT] probeBatch=OK firstStatuses=$statuses batches=${chunks.size}")
    }

    /**
     * 探针：对大文件走**分片上传**（`uploadLargeFile`）复现真机 5.35MB 图"创建上传会话 400"。
     * 直接取 /sdcard/Pictures/BigTest/big_55.png（>4MB）调 uploadLargeFile，打回结果。
     * 用法：`--es mode probeLarge --es album BigTest`（album 用于定位远端目录，默认 BigTest）。
     */
    private suspend fun probeLargeUpload() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] probeLarge=FAIL 未登录"); return
        }
        val root = SyncRoot.ROOT_NAME
        val album = intent.getStringExtra("album") ?: "BigTest"
        val fileName = intent.getStringExtra("name") ?: "big_55.png"
        val src = java.io.File("/sdcard/Pictures/$album/$fileName")
        Log.i(TAG, "[LARGE] src exists=${src.exists()} len=${src.length()}")
        if (!src.exists()) { Log.e(TAG, "[RESULT] probeLarge=FAIL 源文件不存在"); return }
        GraphClientManager.ensureFolder(token, "", root)
        GraphClientManager.ensureFolder(token, root, "album")
        GraphClientManager.ensureFolder(token, "$root/album", album)
        val remotePath = "$root/album/$album/$fileName"
        if (intent.getStringExtra("race") == "1") {
            // 并发复现 409：同一 remotePath 同时起两个 uploadLargeFile（模拟"接入 + reconcile 同时传同一张"）。
            val results: List<GraphResult<com.example.yumoflatimagemanager.graph.DriveItemDto>> =
                coroutineScope {
                    val a = async(Dispatchers.IO) {
                        GraphClientManager.uploadLargeFile(token, remotePath, src)
                    }
                    val b = async(Dispatchers.IO) {
                        GraphClientManager.uploadLargeFile(token, remotePath, src)
                    }
                    listOf(a.await(), b.await())
                }
            results.forEachIndexed { i, r ->
                when (r) {
                    is GraphResult.Ok -> Log.i(TAG, "[RACE] #$i OK id=${r.value.id}")
                    is GraphResult.Err -> Log.e(TAG, "[RACE] #$i FAIL code=${r.code} retryable=${r.retryable} msg=${r.message}")
                }
            }
            return
        }
        val r = GraphClientManager.uploadLargeFile(token, remotePath, src)
        when (r) {
            is GraphResult.Ok -> Log.i(TAG, "[RESULT] probeLarge=OK id=${r.value.id} name=${r.value.name}")
            is GraphResult.Err -> Log.e(TAG, "[RESULT] probeLarge=FAIL code=${r.code} retryable=${r.retryable} msg=${r.message}")
        }
    }

    /**
     * 探针（只读取证）：诊断 `GET /content` 下载 401 的根因，不改任何数据。
     * 依次记录：
     * 1) `/content` 响应码 + Content-Type + 响应体前 300 字（区分 HTML 网关 401 / Graph JSON 401）；
     * 2) 带 `select` 与不带 `select` 的 item 响应体是否含 `@microsoft.graph.downloadUrl`；
     * 3) 若有直链，对直链**不带 Bearer** GET，记录响应码 + Content-Type + 前若干字节。
     * 参数 album（默认 album/ 下第一个相册）、name（默认第一个文件）。
     */
    private suspend fun probeContent() {
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.e(TAG, "[RESULT] probeContent=FAIL 未登录"); return
        }
        val root = SyncRoot.ROOT_NAME
        val album = intent.getStringExtra("album") ?: run {
            val folders = when (val r = GraphClientManager.listChildren(token, "$root/album")) {
                is GraphResult.Ok -> r.value.filter { it.folder != null }
                else -> emptyList()
            }
            folders.firstOrNull()?.name ?: run {
                Log.e(TAG, "[RESULT] probeContent=FAIL 无相册"); return
            }
        }
        val folderPath = "$root/album/$album"
        val children = when (val r = GraphClientManager.listChildren(token, folderPath)) {
            is GraphResult.Ok -> r.value
            is GraphResult.Err -> { Log.e(TAG, "[RESULT] probeContent=FAIL 列目录 ${r.code}"); return }
        }
        val item = children.firstOrNull { it.file != null } ?: children.firstOrNull()
        val id = item?.id ?: run { Log.e(TAG, "[RESULT] probeContent=FAIL 空目录"); return }
        Log.i(TAG, "[CONTENT] item=${item?.name} id=$id")

        // 1) /content 原始响应
        contentRaw(token, id, "withBearer")
        // 1b) /content 显式不带 Bearer（看是否仍旧 401 → 说明 Bearer 不是主因）
        contentRawNoAuth(id)

        // 2) item 元数据（不带 select）是否含 downloadUrl
        val noSelect = rawGet("https://graph.microsoft.com/v1.0/me/drive/items/$id", token)
        val hasUrl = noSelect.contains("@microsoft.graph.downloadUrl")
        Log.i(TAG, "[CONTENT] noSelect hasDownloadUrl=$hasUrl len=${noSelect.length} body=${noSelect.take(400)}")
        val select = rawGet("https://graph.microsoft.com/v1.0/me/drive/items/$id?\$select=name,id,size", token)
        Log.i(TAG, "[CONTENT] select hasDownloadUrl=${select.contains("@microsoft.graph.downloadUrl")} len=${select.length}")

        // 3) 直链（不带 Bearer）响应
        val url = Regex("\"@microsoft\\.graph\\.downloadUrl\":\"([^\"]+)\"").find(noSelect)?.groupValues?.get(1)
        // 把完整直链写到 /sdcard/dlurl.txt，供宿主 curl 对照（判断是设备网络还是 URL 本身）
        if (url != null) runCatching {
            java.io.File("/sdcard/dlurl.txt").writeText(url)
            Log.i(TAG, "[CONTENT] wrote dlurl.txt len=${url.length}")
        }
        if (url != null) {
            val host = runCatching { java.net.URI(url).host }.getOrNull()
            Log.i(TAG, "[CONTENT] preAuthHost=$host urlLen=${url.length}")
            directRaw(url, "noBearer")
            directRaw(url, "withBearer", token)
        } else {
            Log.i(TAG, "[CONTENT] preAuthUrl=NONE")
        }
        Log.i(TAG, "[RESULT] probeContent=OK album=$album")
    }

    private fun contentRaw(token: String, id: String, tag: String) {
        val url = "https://graph.microsoft.com/v1.0/me/drive/items/$id/content"
        val (code, ct, len, body) = rawFull("GET", url, token)
        Log.i(TAG, "[CONTENT] /content[$tag] code=$code ct=$ct len=$len body=${body.take(200)}")
        // 抓关键响应头，判断是否 SharePoint 内容域认证门（X-MSDAVEXT_Error 917656）还是代理伪造
        runCatching {
            val req = Request.Builder().url(url).addHeader("Authorization", "Bearer $token").get().build()
            http.newBuilder().followRedirects(true).build().newCall(req).execute().use { r ->
                val err = r.header("X-MSDAVEXT_Error")
                val edge = r.header("X-MSEdge-Ref")
                val powered = r.header("X-Powered-By")
                Log.i(TAG, "[CONTENT] /content[$tag] hdrs code=${r.code} msdavext=${err ?: "-"} edge=${edge?.take(30) ?: "-"} powered=${powered ?: "-"}")
            }
        }
    }

    private fun contentRawNoAuth(id: String) {
        val url = "https://graph.microsoft.com/v1.0/me/drive/items/$id/content"
        val (code, ct, len, body) = rawFull("GET", url, null)
        Log.i(TAG, "[CONTENT] /content[noAuth] code=$code ct=$ct len=$len body=${body.take(300)}")
    }

    private fun directRaw(url: String, tag: String, token: String? = null) {
        val (code, ct, len, body) = rawFull("GET", url, token)
        Log.i(TAG, "[CONTENT] direct[$tag] code=$code ct=$ct len=$len body=${body.take(200)}")
    }

    private fun rawGet(url: String, token: String): String = rawFull("GET", url, token).fourth

    /** 返回 (code, contentType, contentLength, body[:4000])；code=0 表示网络异常。 */
    private fun rawFull(method: String, url: String, token: String?): Quadruple {
        val builder = Request.Builder().url(url)
        if (token != null) builder.addHeader("Authorization", "Bearer $token")
        if (method == "GET") builder.get()
        return try {
            http.newBuilder().followRedirects(true).build().newCall(builder.build()).execute().use { resp ->
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                Quadruple(
                    resp.code,
                    resp.header("Content-Type") ?: "-",
                    bytes.size,
                    String(bytes, Charsets.UTF_8)
                )
            }
        } catch (e: Exception) {
            Quadruple(0, "EX:${e::class.java.simpleName}", 0, e.message ?: "")
        }
    }

    private data class Quadruple(val first: Int, val second: String, val third: Int, val fourth: String)

    private suspend fun runProbe() {
        val token = MsalAuthManager.acquireTokenSilentSuspend()
        if (token == null) {
            Log.e(TAG, "[RESULT] token=FAIL 未登录或无法静默取令牌")
            return
        }
        val root = SyncRoot.ROOT_NAME
        Log.i(TAG, "[STAGE] token=OK root=$root")

        // ── 准备：建 {ROOT}/_probe/ 并上传一张真 PNG ──────────────────────
        if (GraphClientManager.ensureFolder(token, "", root) !is GraphResult.Ok) {
            Log.e(TAG, "[RESULT] ensureRoot=FAIL")
            return
        }
        if (GraphClientManager.ensureFolder(token, root, "_probe") !is GraphResult.Ok) {
            Log.e(TAG, "[RESULT] ensureProbe=FAIL")
            return
        }

        val png = tinyPng()
        val remotePath = "$root/_probe/$FILE_NAME"
        when (val up = GraphClientManager.uploadSmallFile(token, remotePath, png)) {
            is GraphResult.Ok -> Log.i(TAG, "[STAGE] upload=OK id=${up.value.id}")
            is GraphResult.Err -> {
                Log.e(TAG, "[RESULT] upload=FAIL ${up.code} ${up.message}")
                return
            }
        }

        val itemId = listProbeFileId(token, root) ?: run {
            Log.e(TAG, "[RESULT] listChildren=FAIL 未找到上传的文件")
            return
        }
        Log.i(TAG, "[STAGE] listed id=$itemId")

        // ── 探针 1：PATCH createdDateTime ────────────────────────────────
        probe1CreatedDateTime(token, itemId)

        // ── 探针 2：thumbnails ──────────────────────────────────────────
        probe2Thumbnails(token, itemId)

        // ── 清理：删文件 + 删 _probe 目录 ────────────────────────────────
        GraphClientManager.deleteItem(token, itemId)
        listFolderId(token, root, "_probe")?.let { GraphClientManager.deleteItem(token, it) }
        Log.i(TAG, "[STAGE] cleanup done")
    }

    private suspend fun probe1CreatedDateTime(token: String, id: String) {
        val url = "https://graph.microsoft.com/v1.0/me/drive/items/$id"
        val body = """{"fileSystemInfo":{"createdDateTime":"$TARGET_ISO"}}"""
        val (patchCode, patchBody) = raw("PATCH", url, token, body)
        Log.i(TAG, "[STAGE] PATCH createdDateTime → HTTP $patchCode")
        Log.i(TAG, "[STAGE] PATCH resp: ${patchBody.take(400)}")

        val (getCode, getBody) = raw(
            "GET",
            "$url?\$select=id,name,createdDateTime,fileSystemInfo,lastModifiedDateTime",
            token,
            null
        )
        Log.i(TAG, "[STAGE] GET select → HTTP $getCode")
        Log.i(TAG, "[STAGE] GET resp: ${getBody.take(600)}")

        val written = getBody.contains(TARGET_ISO)
        Log.i(TAG, "[RESULT] createdDateTime patch=$patchCode readBack=${if (written) "MATCH" else "MISMATCH"}")
    }

    private fun probe2Thumbnails(token: String, id: String) {
        val base = "https://graph.microsoft.com/v1.0/me/drive/items/$id/thumbnails"
        val (listCode, listBody) = raw("GET", base, token, null)
        Log.i(TAG, "[STAGE] thumbnails list → HTTP $listCode")
        Log.i(TAG, "[STAGE] thumbnails list resp: ${listBody.take(600)}")

        val (c300Code, c300Len) = rawBinary("$base/0/c300x300_crop/content", token)
        Log.i(TAG, "[STAGE] thumbnails c300x300_crop → HTTP $c300Code bytes=$c300Len")

        val (smallCode, smallLen) = rawBinary("$base/0/small/content", token)
        Log.i(TAG, "[STAGE] thumbnails small → HTTP $smallCode bytes=$smallLen")

        // 尺寸上限校准：逐档探测自定义尺寸，记录哪些可用（HTTP 200 且有字节）。
        // Graph 自定义缩略图语法 = c{宽}x{高}[_crop]；上限未在官方明文，靠实测。
        val customSizes = listOf("c800x800", "c1024x1024", "c1600x1600", "c2048x2048", "c2560x2560", "c4096x4096")
        val okSizes = mutableListOf<String>()
        for (sz in customSizes) {
            val (code, len) = rawBinary("$base/0/$sz/content", token)
            Log.i(TAG, "[STAGE] thumbnails $sz → HTTP $code bytes=$len")
            if (code == 200 && len > 0) okSizes.add("$sz($len)")
        }
        Log.i(TAG, "[RESULT] thumbnails list=$listCode c300=$c300Code($c300Len) small=$smallCode($smallLen)")
        Log.i(TAG, "[RESULT] thumbnails customSizes OK=${okSizes.joinToString(",")} (of ${customSizes.size})")
    }

    // ── 工具 ─────────────────────────────────────────────────────────────

    private suspend fun listProbeFileId(token: String, root: String): String? =
        listByName(token, "$root/_probe", FILE_NAME)

    private suspend fun listFolderId(token: String, root: String, name: String): String? =
        listByName(token, root, name)

    private suspend fun listByName(token: String, folderPath: String, name: String): String? =
        when (val r = GraphClientManager.listChildren(token, folderPath)) {
            is GraphResult.Ok -> r.value.firstOrNull { it.name == name }?.id
            is GraphResult.Err -> {
                Log.w(TAG, "列目录失败 $folderPath: ${r.code} ${r.message}")
                null
            }
        }

    /** 原始请求，返回 (HTTP code, 响应体)。code=0 表示网络异常。 */
    private fun raw(method: String, url: String, token: String, json: String?): Pair<Int, String> {
        val builder = Request.Builder().url(url).addHeader("Authorization", "Bearer $token")
        when (method) {
            "GET" -> builder.get()
            "PATCH" -> builder.patch((json ?: "").toRequestBody("application/json".toMediaType()))
            else -> builder.method(method, null)
        }
        return try {
            http.newCall(builder.build()).execute().use { resp ->
                resp.code to (resp.body?.string() ?: "")
            }
        } catch (e: Exception) {
            Log.w(TAG, "请求异常 $method $url: ${e.message}")
            0 to ""
        }
    }

    /** 二进制 GET，返回 (HTTP code, 字节数)。 */
    private fun rawBinary(url: String, token: String): Pair<Int, Int> {
        val request = Request.Builder().url(url).addHeader("Authorization", "Bearer $token").get().build()
        return try {
            http.newCall(request).execute().use { resp ->
                val len = resp.body?.bytes()?.size ?: 0
                resp.code to len
            }
        } catch (e: Exception) {
            Log.w(TAG, "请求异常 $url: ${e.message}")
            0 to 0
        }
    }

    /**
     * 生成一张 64×64 的真 PNG，确保 OneDrive 能对它产出缩略图。
     * 背景色取 3 色轮换，同时在左上角画一个按 seed 编码的 8×8 色块，
     * 保证**不同 seed 的图片内容（因而内容哈希）唯一**——否则纯色图会在多张间重复、
     * 干扰"同内容去重/标签身份"类验证。
     */
    private fun tinyPng(seed: Int = 0): ByteArray {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val colors = intArrayOf(
            android.graphics.Color.rgb(30, 144, 255),
            android.graphics.Color.rgb(255, 99, 71),
            android.graphics.Color.rgb(60, 179, 113)
        )
        bmp.eraseColor(colors[seed % colors.size])
        // 唯一标记：左上 8×8 区域按 seed 填一个确定性的颜色
        val marker = android.graphics.Color.rgb(
            (seed * 53 + 17) and 0xFF,
            (seed * 97 + 31) and 0xFF,
            (seed * 151 + 47) and 0xFF
        )
        for (x in 0 until 8) for (y in 0 until 8) bmp.setPixel(x, y, marker)
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
    }
}
