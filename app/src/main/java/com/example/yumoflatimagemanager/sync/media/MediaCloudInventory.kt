package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import com.example.yumoflatimagemanager.utils.SyncRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 云端相册清单刷新（无 UI）：拉 `{ROOT}/album/` 目录树写入 `media_sync_state.json` 缓存。
 *
 * 供两处共用：后台 Worker（P2c 周期同步，无 ViewModel/UI）与前台 [MediaCloudRepository]。
 * 只碰缓存文件与网络，不依赖 [com.example.yumoflatimagemanager.media.MediaContentManager]。
 */
object MediaCloudInventory {

    private const val TAG = "MediaCloudInventory"

    /**
     * 拉云端清单写缓存。
     * @return 是否成功刷新（false = 未登录 / config 关闭 / 网络失败，缓存保持不变）
     */
    suspend fun refresh(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (!ConfigManager.readCloudMediaSyncConfig().enabled) return@withContext false
        val token = MsalAuthManager.acquireTokenSilentSuspend() ?: run {
            Log.d(TAG, "未登录，跳过云端清单刷新")
            return@withContext false
        }
        val root = SyncRoot.ROOT_NAME
        val folders = when (val r = GraphClientManager.listAlbumFolders(token, root)) {
            is GraphResult.Ok -> r.value
            is GraphResult.Err -> {
                Log.w(TAG, "拉云端相册失败: ${r.code} ${r.message}")
                return@withContext false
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

        Log.i(TAG, "云端相册清单刷新完成：${newAlbums.size} 个相册，共 ${newAlbums.values.sumOf { it.images.size }} 张图")
        true
    }
}
