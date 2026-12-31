package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.CloudAlbumKey
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.MediaSyncStateFile
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapReconcile
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapSyncRegistry
import com.example.yumoflatimagemanager.secure.DirectMedia
import com.example.yumoflatimagemanager.utils.SyncRoot
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 前台与 Worker 共用清单。网络期间不持有媒体状态文件锁，也不改变本机路径和下载记录。 */
object MediaCloudInventory {
    private const val TAG = "MediaCloudInventory"
    private val refreshLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    internal fun accounts(context: Context): List<CloudAccount> =
        CloudStore(context).use { it.accounts() }.filter {
            it.status != CloudAccountStatus.REMOVED && it.providerAccountId.isNotBlank()
        }

    /** 只向能确定服务商和归属的分片写入。旧档等待账号迁移，不能把响应记给刷新结束时的默认账号。 */
    suspend fun refresh(
        context: Context,
        accountId: String? = null,
        clientFactory: (CloudProvider, String) -> CloudDriveClient = { provider, id -> CloudDriveClients.forProvider(provider, id) }
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            if (!ConfigManager.readCloudMediaSyncConfig().enabled) return@withContext false
            val id = accountId ?: accounts(context).firstOrNull {
                it.status == CloudAccountStatus.ACTIVE && it.provider == CloudProvider.ONEDRIVE
            }?.id ?: return@withContext false
            // 只串行化同一分片的续链。另一账号的慢请求或重试不阻塞本账号。
            refreshLocks.computeIfAbsent(id) { Mutex() }.withLock {
                val account = CloudAlbumBindings.account(id)?.takeIf { it.status == CloudAccountStatus.ACTIVE }
                    ?: return@withLock false
                val client = clientFactory(account.provider, id)
                client.provider == account.provider && refreshViaClient(context, account, client)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Log.w(TAG, "云清单刷新失败", error)
            false
        }
    }

    private suspend fun refreshViaClient(
        context: Context,
        account: CloudAccount,
        client: CloudDriveClient
    ): Boolean {
        val accountId = account.id
        val state = ConfigManager.readMediaSyncState(accountId)
        val supportsDelta = client.capabilities.supportsDeltaSync
        val cursor = state.deltaLink?.takeIf { supportsDelta && it.isNotBlank() }
        var incremental = cursor != null
        var result = client.listAlbumTree(SyncRoot.ROOT_NAME, cursor)
        if (incremental && result is CloudDriveResult.Err && result.error.httpCode() in listOf(404, 410)) {
            incremental = false
            result = client.listAlbumTree(SyncRoot.ROOT_NAME, null)
        }
        val tree = when (result) {
            is CloudDriveResult.Err -> {
                Log.w(TAG, "拉取清单失败 ${result.error.httpCode()} ${result.error.describe()}")
                return false
            }
            is CloudDriveResult.Ok -> result.value
        }
        if (!complete(tree, supportsDelta, incremental)) {
            Log.w(TAG, "清单分页不全，保留上次缓存和续链")
            return false
        }
        val base = if (incremental) state.albums else emptyMap()
        val scanned = MediaCloudScanner.applyDriveDeltaDetailed(base, tree.items, tree.scopeRootId)
        if (!ConfigManager.readCloudMediaSyncConfig().enabled) return false
        var committed = false
        val saved = ConfigManager.updateMediaSyncState(accountId) { current ->
            val active = CloudAlbumBindings.account(accountId)
            if (active?.status != CloudAccountStatus.ACTIVE || active.provider != account.provider ||
                active.providerAccountId != account.providerAccountId || !sameListing(state, current)) {
                return@updateMediaSyncState
            }
            // 归属记录损坏时不能把所有目录误认为已取消，亦不能推进续链。
            val bindings = ConfigManager.readAlbumBindings() ?: return@updateMediaSyncState
            val accepted = linkedMapOf<String, CachedCloudAlbum>()
            for ((driveId, album) in scanned.albums) {
                // 已在事务内确认账号，一次读取该批目录的取消标记，避免持锁逐册打开数据库。
                val key = CloudAlbumKey(account.provider, account.providerAccountId, driveId)
                if (key.id in bindings.detached) continue
                album.images.removeAll { image ->
                    !isMedia(image.name) || CloudRemovalLedger.wasDeleted(accountId, driveId, image.remoteId)
                }
                // 保留空目录的 ID 供增量中仅含新文件的下一页找到父目录；展示和接入不能只看目录存在。
                accepted[driveId] = album
            }
            current.albums = accepted
            current.deltaLink = tree.deltaLink.takeIf { supportsDelta }
            current.lastCloudScanAt = System.currentTimeMillis()
            // 云端改名只改缓存显示名，不产生本机目录改名请求。
            current.pendingRenames.clear()
            committed = true
        }
        if (!saved || !committed) return false

        val fresh = ConfigManager.readMediaSyncState(accountId)
        indexThumbnails(account, fresh.albums.values)
        CloudThumbCache.trim(context)
        try {
            CloudHashMapSyncRegistry.forAccount(context, accountId)?.let { sync ->
                CloudHashMapReconcile.reconcileAndCompact(context, accountId, sync, fresh)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Log.w(TAG, "对账哈希映射表失败", error)
        }
        return true
    }

    internal fun indexThumbnails(account: CloudAccount, albums: Collection<CachedCloudAlbum>) {
        val tags = HashMap<String, String>()
        for (album in albums) for (image in album.images) tags[image.remoteId] = image.eTag
        CloudThumbIndex.update(account.provider, account.id, tags)
    }

    internal fun isMedia(name: String): Boolean =
        name.isNotBlank() && !name.contains('/') && !name.contains('\\') && DirectMedia.isMediaName(File(name))

    /** 上传或删除已更新清单时，迟到的网络快照不能覆盖它。其他本机字段由事务保留。 */
    internal fun sameListing(before: MediaSyncStateFile, now: MediaSyncStateFile): Boolean =
        before.deltaLink == now.deltaLink && before.lastCloudScanAt == now.lastCloudScanAt && before.albums == now.albums

    internal fun complete(tree: CloudDriveAlbumTree, supportsDelta: Boolean, incremental: Boolean): Boolean {
        // Graph 最后一页必须给出下一次增量续链。阿里云盘由适配器检查游标是否走到末尾。
        if (supportsDelta && tree.deltaLink.isNullOrBlank()) return false
        if (tree.items.any { it.id.isBlank() || (!it.deleted && it.name.isBlank()) }) return false
        if (incremental) return true
        val live = tree.items.associateBy { it.id }.values.filterNot { it.deleted }
        val children = live.groupingBy { it.parentId }.eachCount()
        return live.none { it.isFolder && (it.childCount ?: 0) > (children[it.id] ?: 0) }
    }
}
