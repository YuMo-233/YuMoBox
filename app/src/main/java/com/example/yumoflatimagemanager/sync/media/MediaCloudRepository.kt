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
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.utils.SyncRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

        // 2) 尝试网络刷新
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.d(TAG, "未登录，仅展示云端缓存")
            return
        }
        val root = SyncRoot.ROOT_NAME
        val folders = when (val r = GraphClientManager.listAlbumFolders(token, root)) {
            is GraphResult.Ok -> r.value
            is GraphResult.Err -> {
                Log.w(TAG, "拉云端相册失败: ${r.code} ${r.message}")
                return
            }
        }

        val state = ConfigManager.readMediaSyncState()
        val newAlbums = LinkedHashMap<String, CachedCloudAlbum>()
        val idToETag = HashMap<String, String>()
        for (f in folders) {
            val albumRef = MediaCloudScanner.toCachedAlbum(f) ?: continue
            val children = when (val r = GraphClientManager.listChildrenExpanded(
                token, "$root/album/${albumRef.name}"
            )) {
                is GraphResult.Ok -> r.value
                is GraphResult.Err -> {
                    Log.w(TAG, "拉相册内容失败 ${albumRef.name}: ${r.code} ${r.message}")
                    continue
                }
            }
            val imgs = MediaCloudScanner.buildAlbumImages(children).toMutableList()
            imgs.forEach { idToETag[it.remoteId] = it.eTag }
            newAlbums[albumRef.cloudDriveId] = albumRef.copy(images = imgs)
        }

        state.albums = newAlbums
        state.lastCloudScanAt = System.currentTimeMillis()
        ConfigManager.writeMediaSyncState(state)
        CloudThumbIndex.update(idToETag)
        CloudThumbCache.trim(context)

        applyCached(state)
        Log.i(TAG, "云端相册刷新完成：${newAlbums.size} 个相册，共 ${newAlbums.values.sumOf { it.images.size }} 张图")
    }

    /** 由缓存状态组装云相册与云图，并入 [MediaContentManager]。 */
    private suspend fun applyCached(state: MediaSyncStateFile) = withContext(Dispatchers.Main) {
        val albums = mutableListOf<Album>()
        val imagesByAlbum = HashMap<String, List<ImageItem>>()
        for (cached in state.albums.values) {
            val albumId = MediaCloudScanner.albumIdOf(cached.cloudDriveId)
            // 跳过已按需下载到本机的图：本地已有真实文件，不再显示云占位（避免重复）
            val images = cached.images
                .filterNot { it.remoteId in state.downloadedIds }
                .map { MediaCloudScanner.toImageItem(it, cached.name) }
            imagesByAlbum[albumId] = images
            albums += Album(
                id = albumId,
                name = cached.name,
                coverImage = R.drawable.ic_launcher_foreground,
                // 封面：取第一张云图的合成 uri，交给 Coil 的云图 Fetcher 渲染缩略图
                coverUri = images.firstOrNull()?.uri,
                count = images.size,
                type = AlbumType.CLOUD,
                sortConfig = SortConfig(),
                cloudDriveId = cached.cloudDriveId
            )
        }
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
