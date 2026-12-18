package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.auth.TokenOutcome
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapReconcile
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapSyncRegistry
import com.example.yumoflatimagemanager.utils.SyncRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 云端相册清单刷新（无 UI）：拉 `{ROOT}/album/` 目录树写入 `media_sync_state.json` 缓存。
 *
 * 供两处共用：后台 Worker（P2c 周期同步，无 ViewModel/UI）与前台 [MediaCloudRepository]。
 * 只碰缓存文件与网络，不依赖 [com.example.yumoflatimagemanager.media.MediaContentManager]。
 *
 * 读取路由（Item 377 阶段 4b）：有账号行时按账号 provider 取 [CloudDriveClient]；OneDrive 保留 delta
 * 增量，阿里云盘无 delta（capabilities.supportsDeltaSync=false）每次全量重建且不落 deltaLink。
 */
object MediaCloudInventory {

    private const val TAG = "MediaCloudInventory"

    /** 刷新互斥：前台触发器、Worker、手动刷新串行，避免写缓存/deltaLink 相互覆盖。 */
    private val refreshMutex = kotlinx.coroutines.sync.Mutex()

    /** 旧档单账号（库里还没有账号行）沿用默认 MSAL 令牌，行为不变。 */
    private val legacyOneDriveTokenSource = object : CloudDriveTokenSource {
        override suspend fun accessToken(accountId: String): TokenOutcome {
            val token = MsalAuthManager.acquireTokenSilentSuspend()
            return if (token != null) TokenOutcome.Success(token) else TokenOutcome.NeedsReauth
        }

        override suspend fun refreshAccessToken(accountId: String, provider: CloudProvider): TokenOutcome =
            TokenOutcome.TransientFailure("旧单账号模式不支持刷新")
    }

    /**
     * 拉云端清单写缓存。
     *
     * @param accountId cloud_accounts.id；null 时优先默认 OneDrive 账号，库里无账号行才走旧 MSAL 单账号。
     * @param clientFactory 单测可注入假客户端；默认按 provider/account 走 [CloudDriveClients]。
     * @return 是否成功刷新（false = 未登录 / config 关闭 / 网络失败，缓存保持不变）
     */
    suspend fun refresh(
        context: Context,
        accountId: String? = null,
        clientFactory: (CloudProvider, String) -> CloudDriveClient = { provider, id ->
            CloudDriveClients.forProvider(provider, id)
        }
    ): Boolean = withContext(Dispatchers.IO) {
        refreshMutex.withLock {
            if (!ConfigManager.readCloudMediaSyncConfig().enabled) return@withLock false
            val resolved = accountId ?: CloudAccountRouting.defaultOneDriveAccountId(context)
            if (resolved == null) {
                val legacy = OneDriveCloudDriveClient("", legacyOneDriveTokenSource)
                return@withLock refreshViaClient(context, null, legacy)
            }
            val provider = CloudAccountRouting.providerOf(resolved, context) ?: CloudProvider.ONEDRIVE
            val client = clientFactory(provider, resolved)
            // 状态分片仍按调用方原始口径：accountId=null 保持旧 MSAL/legacy 认领语义。
            refreshViaClient(context, accountId, client)
        }
    }

    private suspend fun refreshViaClient(
        context: Context,
        accountId: String?,
        client: CloudDriveClient
    ): Boolean {
        val root = SyncRoot.ROOT_NAME
        val supportsDelta = client.capabilities.supportsDeltaSync
        val state = ConfigManager.readMediaSyncState(accountId)
        var hadDelta = supportsDelta && !state.deltaLink.isNullOrBlank()
        val tree = when (val r = client.listAlbumTree(root, if (supportsDelta) state.deltaLink else null)) {
            is CloudDriveResult.Ok -> r.value
            is CloudDriveResult.Err -> {
                if (supportsDelta && (r.error.httpCode() == 410 || r.error.httpCode() == 404)) {
                    Log.w(TAG, "deltaLink 失效(${r.error.httpCode()})，回退全量：${r.error.describe()}")
                    hadDelta = false
                    when (val full = client.listAlbumTree(root, null)) {
                        is CloudDriveResult.Ok -> full.value
                        is CloudDriveResult.Err -> {
                            Log.w(TAG, "回退全量仍失败: ${full.error.httpCode()} ${full.error.describe()}")
                            return false
                        }
                    }
                } else {
                    Log.w(TAG, "拉取清单失败: ${r.error.httpCode()} ${r.error.describe()}")
                    return false
                }
            }
        }

        var albumsSize = 0
        var imagesSize = 0
        // 事务写：网络 await 期间其他写方可能已改同一份 state，锁内重读最新 state 只改清单字段。
        ConfigManager.updateMediaSyncState(accountId) { st ->
            val base = if (hadDelta) st.albums else LinkedHashMap()
            val detailed = MediaCloudScanner.applyDriveDeltaDetailed(base, tree.items, tree.scopeRootId)
            st.albums = LinkedHashMap(detailed.albums)
            if (detailed.renamed.isNotEmpty()) st.pendingRenames.putAll(detailed.renamed)
            // 无 delta 能力时不保留/不写入 deltaLink（marker 不是 delta 续链）。
            st.deltaLink = if (supportsDelta) tree.deltaLink ?: st.deltaLink else null
            st.lastCloudScanAt = System.currentTimeMillis()
            albumsSize = st.albums.size
            imagesSize = st.albums.values.sumOf { it.images.size }
        }

        val idToETag = HashMap<String, String>()
        ConfigManager.readMediaSyncState(accountId).albums.values.forEach { a ->
            a.images.forEach { idToETag[it.remoteId] = it.eTag }
        }
        CloudThumbIndex.update(idToETag)
        CloudThumbCache.trim(context)
        Log.i(
            TAG,
            "云端清单刷新完成（${if (hadDelta) "增量 ${tree.items.size} 项" else "全量"}）：" +
                "$albumsSize 个相册，共 $imagesSize 张图"
        )
        // Item 404 阶段 2h：清单写好之后顺手用新清单对账本地哈希映射表并清过期墓碑。
        // fire-and-forget：失败只记日志，不影响清单刷新结果。
        runCatching {
            val hashAccountId = accountId ?: CloudAccountRouting.defaultOneDriveAccountId(context)
            if (hashAccountId != null) {
                val sync = CloudHashMapSyncRegistry.forAccount(context, hashAccountId)
                if (sync != null) {
                    val freshState = ConfigManager.readMediaSyncState(accountId)
                    CloudHashMapReconcile.reconcileAndCompact(context, hashAccountId, sync, freshState)
                }
            }
        }.onFailure { Log.w(TAG, "对账哈希映射表失败", it) }
        return true
    }
}
