package com.example.yumoflatimagemanager.data

import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.data.cloud.AlbumLanding
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.data.cloud.LandingRole
import com.example.yumoflatimagemanager.data.cloud.LandingState
import com.example.yumoflatimagemanager.media.LocalAlbumKey
import java.util.Base64

/** accountId 只在本机路由，跨设备使用服务商分配的账号身份。 */
data class CloudAlbumBinding(
    val accountId: String,
    val driveId: String,
    val cloudAlbumId: String,
    val localAlbumId: String?
) {
    val albumId: String get() = localAlbumId ?: cloudAlbumId
}

/** 各段单独编码，账号和目录中的分隔符不会造成碰撞。旧 cloud_<driveId> 不具备账号身份。 */
internal data class CloudAlbumKey(val provider: CloudProvider, val home: String, val driveId: String) {
    val id: String get() = "cloud_v2.${provider.wire}.${encode(home)}.${encode(driveId)}"

    companion object {
        private fun encode(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
        private fun decode(s: String) = String(Base64.getUrlDecoder().decode(s), Charsets.UTF_8)

        fun parse(id: String): CloudAlbumKey? {
            if (!id.startsWith("cloud_v2.")) return null
            val parts = id.split('.')
            if (parts.size != 4) return null
            val provider = CloudProvider.parse(parts[1]) ?: return null
            return runCatching {
                CloudAlbumKey(provider, decode(parts[2]), decode(parts[3])).takeIf {
                    it.home.isNotBlank() && it.driveId.isNotBlank() && it.id == id
                }
            }.getOrNull()
        }
    }
}

/** 只根据账号、目录 ID、已落盘的明确绑定查询。只读接口不认领旧分片，也不创建绑定。 */
object CloudAlbumBindings {
    private fun CloudAccount.usable() = status != CloudAccountStatus.REMOVED && providerAccountId.isNotBlank()

    private fun CloudAccount.key(driveId: String) = CloudAlbumKey(provider, providerAccountId, driveId).id

    private fun <T> query(block: (CloudStore) -> T): T? = runCatching {
        CloudStore(AppApplication.appContext).use { block(it) }
    }.getOrNull()

    internal fun account(accountId: String): CloudAccount? = query { store ->
        store.accountById(accountId)?.takeIf { it.usable() }
    }

    fun cloudId(accountId: String, driveId: String): String? {
        if (accountId.isBlank() || driveId.isBlank()) return null
        return account(accountId)?.key(driveId)
    }

    private fun AlbumLanding.activeFor(account: CloudAccount) = provider == account.provider.wire &&
        role == LandingRole.PRIMARY.wire && state == LandingState.ACTIVE.wire

    fun find(albumId: String): CloudAlbumBinding? {
        val state = ConfigManager.readAlbumBindings() ?: return null
        val id = if (albumId.startsWith("cloud_")) albumId else {
            state.localIds.entries.singleOrNull { it.value == albumId }?.key ?: return null
        }
        val key = CloudAlbumKey.parse(id) ?: return null
        return query { store ->
            val account = store.accountByProvider(key.provider, key.home)?.takeIf { it.usable() } ?: return@query null
            resolve(store, account, key.driveId, state)
        }
    }

    fun lookup(accountId: String?, driveId: String): CloudAlbumBinding? {
        if (driveId.isBlank() || accountId?.isBlank() == true) return null
        if (accountId == null) return all().singleOrNull { it.driveId == driveId }
        val state = ConfigManager.readAlbumBindings() ?: return null
        return query { store ->
            val account = store.accountById(accountId)?.takeIf { it.usable() } ?: return@query null
            resolve(store, account, driveId, state)
        }
    }

    /** 已有明确绑定时不要为一次文件提交重新解析所有账号的媒体清单。 */
    private fun resolve(
        store: CloudStore, account: CloudAccount, driveId: String, state: AlbumBindingState
    ): CloudAlbumBinding? {
        val id = account.key(driveId)
        if (id in state.detached) return null
        val route = store.landingByAccountRemote(account.id, driveId)
        if (route != null && !route.activeFor(account)) return null
        val local = state.localIds[id]
        if (local == null && route == null &&
            ConfigManager.peekMediaSyncStateRoot().albums(account)[driveId]?.cloudDriveId != driveId) return null
        return CloudAlbumBinding(account.id, driveId, id, local)
    }

    private fun MediaSyncStateRoot.albums(account: CloudAccount): Map<String, CachedCloudAlbum> {
        val home = account.providerAccountId
        return (accounts["${account.provider.wire}:$home"]
            ?: accounts[home]?.takeIf { account.provider == CloudProvider.ONEDRIVE })?.albums.orEmpty()
    }

    fun all(): List<CloudAlbumBinding> = inventory().keys.toList()

    fun snapshots(): Map<CloudAlbumBinding, CachedCloudAlbum> = buildMap {
        inventory().forEach { (binding, album) -> if (album != null) put(binding, album) }
    }

    private fun inventory(): Map<CloudAlbumBinding, CachedCloudAlbum?> {
        val state = ConfigManager.readAlbumBindings() ?: return emptyMap()
        val root = ConfigManager.peekMediaSyncStateRoot()
        return query { store ->
            val landings = store.landings().groupBy { it.accountId }
            val records = linkedMapOf<CloudAlbumBinding, CachedCloudAlbum?>()
            for (account in store.accounts().filter { it.usable() }) {
                val home = account.providerAccountId
                val albums = root.albums(account)
                val routes = landings[account.id].orEmpty().associateBy { it.remoteDirId }
                val ids = albums.keys + routes.keys + state.localIds.keys.mapNotNull { id ->
                    CloudAlbumKey.parse(id)?.takeIf { it.home == home && it.provider == account.provider }?.driveId
                }
                for (driveId in ids) {
                    if (driveId.isBlank()) continue
                    val key = account.key(driveId)
                    if (key in state.detached) continue
                    val route = routes[driveId]
                    if (route != null && !route.activeFor(account)) continue
                    val cached = albums[driveId]
                    if (cached != null && cached.cloudDriveId != driveId) continue
                    val localId = state.localIds[key]
                    records[CloudAlbumBinding(account.id, driveId, key, localId)] = cached
                }
            }
            records
        }.orEmpty()
    }

    /** 只在明确接入、首次落地时调用。旧请求不得复活已取消的目录、抢占另一本的绑定。 */
    fun bind(accountId: String, driveId: String, localAlbumId: String): Boolean {
        if (LocalAlbumKey.directory(localAlbumId) == null) return false
        if (driveId.isBlank()) return false
        val key = query { store ->
            val account = store.accountById(accountId)?.takeIf { it.usable() } ?: return@query null
            val route = store.landingByAccountRemote(accountId, driveId)
            if (route != null && !route.activeFor(account)) return@query null
            account.key(driveId)
        } ?: return false
        return ConfigManager.updateAlbumBinding(key, localAlbumId)
    }

    fun detach(accountId: String, driveId: String): Boolean {
        val key = cloudId(accountId, driveId) ?: return false
        return ConfigManager.updateAlbumBinding(key, null)
    }

    fun isDetached(accountId: String, driveId: String): Boolean {
        val key = cloudId(accountId, driveId) ?: return true
        val state = ConfigManager.readAlbumBindings() ?: return true
        return key in state.detached
    }
}
