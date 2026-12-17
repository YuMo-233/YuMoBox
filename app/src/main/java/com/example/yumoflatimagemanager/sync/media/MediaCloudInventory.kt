package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.auth.CloudTokenSource
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import com.example.yumoflatimagemanager.utils.SyncRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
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
     * 刷新互斥。**存在理由（真机实测）**：前台触发器、Worker、手动刷新可能并发调用；
     * 两个 delta 请求同时跑会重复写缓存、并让 deltaLink 相互覆盖（后跑的用旧链）。串行化即可。
     */
    private val refreshMutex = kotlinx.coroutines.sync.Mutex()

    /**
     * 拉云端清单写缓存（**delta 增量**）。
     *
     * 有 deltaLink → 只拉变更（增/改/删）并应用到现有缓存；
     * 无 deltaLink（首轮）或 deltaLink 过期（410）→ 全量拉一次建立基线并落新 deltaLink。
     * 这样 1 万张的稳态刷新从"约 50 次分页"降到"通常 1 次请求只拿变更"。
     *
    * @return 是否成功刷新（false = 未登录 / config 关闭 / 网络失败，缓存保持不变）
    */
    suspend fun refresh(context: Context, accountId: String? = null): Boolean = withContext(Dispatchers.IO) {
      refreshMutex.withLock {
        if (!ConfigManager.readCloudMediaSyncConfig().enabled) return@withLock false
        // 有账号走按账号令牌源；无账号行（旧档单账号）保持旧的默认 MSAL 账号口径。
        val token = (if (accountId.isNullOrBlank()) MsalAuthManager.acquireTokenSilentSuspend()
                     else CloudTokenSource.accessTokenOrNull(accountId)) ?: run {
            Log.d(TAG, "账号 $accountId 无可用令牌，跳过云端清单刷新")
            return@withLock false
        }
        val root = SyncRoot.ROOT_NAME
        val state = ConfigManager.readMediaSyncState(accountId)
        val hadDelta = !state.deltaLink.isNullOrBlank()

        var page = when (val r = GraphClientManager.listAlbumDelta(token, root, state.deltaLink)) {
            is GraphResult.Ok -> r.value
            is GraphResult.Err -> {
                // 410/404：deltaLink 过期 → 清链回退首轮全量
                if (r.code == 410 || r.code == 404) {
                    Log.w(TAG, "deltaLink 失效(${r.code})，回退全量：${r.message}")
                    state.deltaLink = null
                    when (val full = GraphClientManager.listAlbumDelta(token, root, null)) {
                        is GraphResult.Ok -> full.value
                        is GraphResult.Err -> {
                            Log.w(TAG, "回退全量仍失败: ${full.code} ${full.message}")
                            return@withLock false
                        }
                    }
                } else {
                    Log.w(TAG, "delta 拉取失败: ${r.code} ${r.message}")
                    return@withLock false
                }
            }
        }

        // 首轮（原来无链）时现有缓存可能为空；有链时基于现有缓存做增量应用。
        // 注意：首轮 page.items 是"当前全量"，delta 应用逻辑对同一 id 会覆盖，等价重建。
        //
        // **事务写**：网络 await 期间别的写方（接入进度、落点登记）可能已改了同一份文件。
        // 因此关键在锁内**重读最新 state** 再算 delta、只改清单相关字段，绝不拿网络前的旧快照覆盖
        // （否则会把中途写入的 pendingAttach/downloadedLocations 抹掉——真机 bug 的一半就在这里）。
        var albumsSize = 0
        var imagesSize = 0
        ConfigManager.updateMediaSyncState(accountId) { st ->
            val base = if (hadDelta) st.albums else LinkedHashMap()
            val detailed = MediaCloudScanner.applyDeltaDetailed(base, page.items, page.scopeRootId)
            st.albums = LinkedHashMap(detailed.albums)
            // 目录改名挂起：交给 reconcile 让本地目录跟随（审查 P0-6）。
            if (detailed.renamed.isNotEmpty()) st.pendingRenames.putAll(detailed.renamed)
            st.deltaLink = page.deltaLink ?: st.deltaLink
            st.lastCloudScanAt = System.currentTimeMillis()
            albumsSize = st.albums.size
            imagesSize = st.albums.values.sumOf { it.images.size }
        }

        // 缩略图索引与缓存清理基于落盘后的权威清单。
        val idToETag = HashMap<String, String>()
        ConfigManager.readMediaSyncState(accountId).albums.values.forEach { a ->
            a.images.forEach { idToETag[it.remoteId] = it.eTag }
        }
        CloudThumbIndex.update(idToETag)
        CloudThumbCache.trim(context)

        Log.i(
            TAG,
            "云端清单刷新完成（${if (hadDelta) "delta ${page.items.size} 项" else "全量"}）：" +
                "$albumsSize 个相册，共 $imagesSize 张图"
        )
        true
      }
    }
}
