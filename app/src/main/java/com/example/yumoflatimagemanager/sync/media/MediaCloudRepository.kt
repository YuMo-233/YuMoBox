package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.R
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CloudMediaSyncConfig
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.MediaSyncStateFile
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.effectiveSortConfigFor
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import com.example.yumoflatimagemanager.media.CoverPicker
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.utils.SyncRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 云媒体仓库（阶段二 P0）：把"云端 `{ROOT}/album/` 目录树"刷成主页可见的云相册与云图。
 *
 * 职责：拉云端清单 → 写本地缓存（[MediaSyncStateFile]）→ 组装 [Album] 与 [ImageItem]（纯云态）
 * → 交给 [MediaContentManager] 并入主页列表。
 *
 * P0 只读：只拉清单与缩略图，不上传、不下载原图、不写云端。
 * 缓存先出、网络后刷——离线或未登录时仍能用上次缓存显示。
 */
class MediaCloudRepository(
    private val context: Context,
    private val mediaContentManager: MediaContentManager
) {

    /**
     * 刷新云端相册（先出缓存，再尝试网络刷新）。
     * @param force 网络刷新失败时是否仍用缓存展示（P0 恒为 true）
     */
    suspend fun refresh(config: CloudMediaSyncConfig = ConfigManager.readCloudMediaSyncConfig()) {
        // 1) 先出缓存（离线/未登录也能看到上次的云相册）
        applyCached(ConfigManager.readMediaSyncState())

        if (!config.enabled) {
            mediaContentManager.clearCloudContent()
            return
        }

        // 2) 尝试网络刷新，刷新后从缓存重建 UI
        if (refreshFromCloud()) {
            applyCached(ConfigManager.readMediaSyncState())
        }
    }

    /** 纯网络刷新：委托给无 UI 的 [MediaCloudInventory]（缓存写入逻辑单一来源）。 */
    private suspend fun refreshFromCloud(): Boolean = MediaCloudInventory.refresh(context)

    /**
     * 仅用本地缓存出图、不碰网络（供探针/离线场景）。
     * 直接写 UI（setCloudContent），用于启动后的云端刷新。
     */
    suspend fun applyCachedForProbe() = applyCached(ConfigManager.readMediaSyncState())

    /**
     * 解析本地云缓存，返回组装好的云相册列表与云图映射，**不写 UI**。
     *
     * 供启动首帧：启动流程把"本地缓存"与"云缓存"两份数据合并成同一份最终列表，
     * 只写一次 UI（[MediaContentManager.setCloudContent] 只在首帧写一次，见 StartupCoordinator）。
     * 与 [applyCachedForProbe] 共享同一份组装逻辑，避免两套口径漂移。
     */
    suspend fun prepareCachedForProbe(): Pair<List<Album>, Map<String, List<ImageItem>>> {
        val tStart = android.os.SystemClock.uptimeMillis()
        val state = ConfigManager.readMediaSyncState()
        val tState = android.os.SystemClock.uptimeMillis()
        val albums = mutableListOf<Album>()
        val imagesByAlbum = HashMap<String, List<ImageItem>>()
        // 本地已有的"相册名/文件名"集合：上传后本地与云端同名文件都在，若不过滤会同一张图
        // 既显示 local 又显示 cloud（真机实测：50 张变 100 项）。`downloadedIds` 只覆盖"下载侧"，
        // 上传侧从不写它，故必须补这层按本地实存的判定。
        // 本地已有集合须含**私密图**（allPrivateImages）：私密相册的本地文件不在 allImages 里，
        // 漏掉会让已下载的私密云图重新以云占位显示（私密卡里重复）。同时纳入 allVideos。
        val allLocal = mediaContentManager.allImages + mediaContentManager.allVideos +
            mediaContentManager.allPrivateImages
        val localKeys = if (allLocal.isEmpty()) {
            emptySet() // 本地媒体尚未加载完：退回只用 downloadedIds，避免把云端项全当"本地已有"误删
        } else {
            buildSet {
                allLocal.forEach { img ->
                    val n = img.name ?: return@forEach
                    add("${img.albumId}/$n")
                }
            }
        }
        // 账本 `downloadedIds` 只证明"曾下载"，不证明"文件现在还在"。释放空间删了文件、或下载
        // 中途失败，账没清干净时，按账本过滤会把云占位误滤掉（真机/模拟器实测：一条残留让整册
        // 只剩 1 张、成片残留则整册消失）。故过滤判据改取**事实**——落点文件确实存在才算"本地已有"。
        // 落点是 file:// 串，先经 pathKeyOf 归一成磁盘路径再判存在。账本可上百条，stat 放 IO 线程。

        // 账本校验的两次实测教训：逐条 File.exists() 串行 ~300-400ms；按核数分块并行仍是
        // ~340ms——单次 stat 的 FUSE 延迟（1.4-1.8ms）不因并发缩短，瓶颈不在 CPU。
        // 改为**按父目录分组、每目录一次 list()**：文件名在目录列举里 = 文件存在，
        // 与逐条 exists 等价，但系统调用数从"账本条数"降到"目录数"。
        // 归一不出纯路径的条目回退逐条 exists。
        val tLocal = android.os.SystemClock.uptimeMillis()
        val liveDownloaded = withContext(Dispatchers.IO) {
            // 215 条逐条 File.exists() 实测 ~290-400ms；按目录批量 list() 实测同样 ~360ms——
            // 公共存储走 FUSE，单次内核往返 ~1.4ms 且并发无法缩短，瓶颈是 syscall 数。
            // 改用 **mtime 门控**：目录 mtime 只在增删文件时变，缓存"目录→(mtime, 文件名集合)"，
            // 每次只 stat 8 个目录（~12ms），未变直接用缓存名单，变了才重新 list。
            // 文件名在目录列举里 = 文件存在，与逐条 exists 判定等价；目录不存在 → list 返回 null，
            // 走空集，账目自动失效。
            com.example.yumoflatimagemanager.sync.media.DownloadLedgerCache.liveDownloadedRemoteIdsCached(
                context, state.downloadedLocations
            ) { loc -> CloudTagLinker.pathKeyOf(context, loc) }
        }
        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
            com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log(
                "ev=cloud_cache_cost readState=${tState - tStart}" +
                    " statN=${state.downloadedLocations.size} statMs=${android.os.SystemClock.uptimeMillis() - tLocal} total=${android.os.SystemClock.uptimeMillis() - tStart}"
            )
        }
        // 云相册封面/排序读**用户生效的排序配置**：网格取数按 `sortConfigs[id] ?: 默认`，
        // 封面必须同一口径，才能"封面 == 按排序的第一张"（真机缺陷：改了排序封面不跟）。
        val savedSortConfigs = ConfigManager.readAlbumConfig().sortConfigs
        for (cached in state.albums.values) {
            val albumId = MediaCloudScanner.albumIdOf(cached.cloudDriveId)
            // 跳过本机已有同名的图：本地已有真实文件，不再显示云占位（避免重复）。
            // 跳过**删除墓碑**命中的图：本机明确删过（"删了又回来"的根治，见 MediaDeletionTomb）。
            val images = cached.images
                .filterNot { it.remoteId in liveDownloaded }
                .filterNot { "${cached.name}/${it.name}" in localKeys }
                .filterNot { MediaDeletionTomb.isTombstoned(state.deletedMedia, cached.name, it.name) }
                .map { MediaCloudScanner.toImageItem(it, cached.name) }
            imagesByAlbum[albumId] = images
            val sortConfig = effectiveSortConfigFor(savedSortConfigs, albumId)
            albums += Album(
                id = albumId,
                name = cached.name,
                coverImage = R.drawable.ic_launcher_foreground,
                // 封面：按生效排序取第一张的合成 uri，交给 Coil 的云图 Fetcher 渲染缩略图
                coverUri = CoverPicker.pickFirstCover(images, sortConfig),
                count = images.size,
                type = AlbumType.CLOUD,
                sortConfig = sortConfig,
                cloudDriveId = cached.cloudDriveId
            )
        }
        // 场景四观测（仅 chroma）：云缓存解析结果打点——回答"云卡到底是谁、重复没有"。
        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
            com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log(
                "ev=cloud_cache_parsed albums=" + albums.joinToString("|") { "${it.name}=${it.id}/${it.cloudDriveId}" }
            )
        }
        return albums to imagesByAlbum
    }

    /** 由缓存状态组装云相册与云图，并入 [MediaContentManager]。 */
    private suspend fun applyCached(state: MediaSyncStateFile) = withContext(Dispatchers.Main) {
        val (albums, imagesByAlbum) = prepareCachedForProbe()
        mediaContentManager.setCloudContent(albums, imagesByAlbum)

        // 更新 eTag 索引，供 fetcher 组缓存键
        val idToETag = HashMap<String, String>()
        state.albums.values.forEach { a -> a.images.forEach { idToETag[it.remoteId] = it.eTag } }
        if (idToETag.isNotEmpty()) CloudThumbIndex.update(idToETag)
    }

    private companion object {
        const val TAG = "MediaCloudRepository"
    }
}
