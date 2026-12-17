package com.example.yumoflatimagemanager.data.cloud

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.data.cloud.LogicalAlbum
import com.example.yumoflatimagemanager.sync.media.MediaCloudScanner
import java.security.MessageDigest

/**
 * 一次性、幂等、可重入的旧档迁移（ADR 0057「旧存档迁移」）。
 *
 * 做四件事（全部按确定性 id + 存在性判断，重跑不重复建行）：
 * 1. 同步分片 key 裸 `homeAccountId` → `<provider>:<providerAccountId>`；
 * 2. 生成/承接默认 OneDrive [CloudAccount]（旧档没登录时建 status=REMOVED 的临时账号）；
 * 3. 每个缓存的云端相册（旧 `Album.cloudDriveId`）→ [LogicalAlbum] + [AlbumLanding]（PRIMARY/ACTIVE）；
 * 4. 意图键从相册名迁成相册 id（见 [CloudIntentKeys]）。
 *
 * 迁移标记存 `cloud_migration.json`（可重入）；即便标记被清掉，重跑结果也一致（idempotent）。
 */
object CloudFoundationMigrator {

    private const val TAG = "CloudFoundationMigrator"
    const val MARKER_VERSION = 1

    /** 启动入口：已迁移则跳过。失败不抛出（不阻塞启动），下次冷启动再试。 */
    fun runIfNeeded(context: Context): Boolean =
        runCatching {
            if (ConfigManager.isCloudFoundationMigrated()) return false
            migrate(context, System.currentTimeMillis())
            ConfigManager.markCloudFoundationMigrated(System.currentTimeMillis())
            true
        }.onFailure { Log.w(TAG, "旧档迁移失败（下次启动重试）", it) }.getOrDefault(false)

    /**
     * 执行迁移（不读写标记，供启动入口与单测直接调用）。可重复调用。
     * @param dbName 测试可指定独立库名；null = 内存库
     */
    fun migrate(context: Context, now: Long = System.currentTimeMillis(), dbName: String? = CloudStore.DB_NAME) {
        val store = CloudStore(context, dbName)
        try {
            val root = ConfigManager.readMediaSyncStateRootForCloudMigration()
            var changed = false

            // 1) 分片 key：裸 accountId → ONEDRIVE:<accountId>（旧裸 key 迁走后不再保留；读侧另有一次性兼容）
            val keys = root.accounts.keys.toList()
            for (key in keys) {
                if (key == ConfigManager.LEGACY_ACCOUNT_ID) continue
                if (key.contains(':')) continue
                val newKey = "${CloudProvider.ONEDRIVE.wire}:$key"
                if (!root.accounts.containsKey(newKey)) {
                    root.accounts.remove(key)?.let { root.accounts[newKey] = it }
                    changed = true
                }
            }
            // currentAccountId 同规则归一（哨兵键保持原样，等首次登录认领）
            root.currentAccountId?.let { cur ->
                if (cur != ConfigManager.LEGACY_ACCOUNT_ID && !cur.contains(':')) {
                    root.currentAccountId = "${CloudProvider.ONEDRIVE.wire}:$cur"
                    changed = true
                }
            }

            // 2) 默认 OneDrive 账号（承接旧档与旧格式 URI）
            val loggedHome = runCatching { MsalAuthManager.currentAccountIdSync() }.getOrNull()
            val defaultAccountId = ensureDefaultOneDriveAccount(store, loggedHome, now)

            // 3) 逐分片：账号承接 + 落点 + 意图键
            for ((shardKey, shard) in root.accounts) {
                val accountId = resolveAccountId(store, shardKey, defaultAccountId, now)
                for (cached in shard.albums.values) {
                    val driveId = cached.cloudDriveId
                    if (driveId.isBlank()) continue
                    val albumId = MediaCloudScanner.albumIdOf(driveId)
                    if (store.logicalAlbumById(albumId) == null) {
                        store.insertLogicalAlbum(
                            LogicalAlbum(
                                id = albumId,
                                name = cached.name,
                                type = "CLOUD",
                                provider = CloudProvider.ONEDRIVE.wire,
                                ownerAccountId = accountId,
                                state = LogicalAlbumState.SYNCED.wire,
                                origin = LogicalAlbumOrigin.CLOUD_DISCOVERED.wire,
                                legacyCloudDriveId = driveId,
                                createdAt = now,
                                updatedAt = now
                            )
                        )
                    }
                    val existingByRemote = store.landingByAccountRemote(accountId, driveId)
                    val existingPrimary = store.landingForPrimary(albumId)
                    if (existingByRemote == null && existingPrimary == null) {
                        store.insertLanding(
                            AlbumLanding(
                                id = landingId(albumId, accountId, driveId),
                                albumId = albumId,
                                accountId = accountId,
                                provider = CloudProvider.ONEDRIVE.wire,
                                remoteDirId = driveId,
                                remoteName = cached.name,
                                role = LandingRole.PRIMARY.wire,
                                state = LandingState.ACTIVE.wire,
                                createdAt = now,
                                updatedAt = now
                            )
                        )
                    }
                }
                if (CloudIntentKeys.migrateShard(shard)) changed = true
            }

            if (changed) ConfigManager.writeMediaSyncStateRootForCloudMigration(root)
        } finally {
            store.close()
        }
    }

    /** 默认 OneDrive 账号：id 固定 `od_default`（与旧 URI 解析落点一致）；登录后补齐 providerAccountId 并转 ACTIVE。 */
    private fun ensureDefaultOneDriveAccount(store: CloudStore, loggedHome: String?, now: Long): String {
        if (!loggedHome.isNullOrBlank()) {
            store.accountByProvider(CloudProvider.ONEDRIVE, loggedHome)?.let { return it.id }
        }
        val existing = store.accountById(com.example.yumoflatimagemanager.data.CloudUri.DEFAULT_ONEDRIVE_ACCOUNT_ID)
        if (existing != null) {
            if (!loggedHome.isNullOrBlank() && existing.providerAccountId.isBlank()) {
                store.updateAccountIdentity(existing.id, loggedHome, CloudAccountStatus.ACTIVE)
            }
            return existing.id
        }
        val account = CloudAccount(
            id = com.example.yumoflatimagemanager.data.CloudUri.DEFAULT_ONEDRIVE_ACCOUNT_ID,
            provider = CloudProvider.ONEDRIVE,
            providerAccountId = loggedHome.orEmpty(),
            displayName = "OneDrive",
            authRef = "msal",
            status = if (loggedHome.isNullOrBlank()) CloudAccountStatus.REMOVED else CloudAccountStatus.ACTIVE,
            createdAt = now
        )
        store.insertAccount(account)
        return account.id
    }

    /** 分片 key（`<provider>:<providerAccountId>` 或 legacy 哨兵）→ 该账号的本地 id。 */
    private fun resolveAccountId(store: CloudStore, shardKey: String, defaultAccountId: String, now: Long): String {
        if (shardKey == ConfigManager.LEGACY_ACCOUNT_ID) return defaultAccountId
        val sep = shardKey.indexOf(':')
        if (sep <= 0) return defaultAccountId
        val provider = CloudProvider.parse(shardKey.substring(0, sep)) ?: return defaultAccountId
        val providerAccountId = shardKey.substring(sep + 1)
        store.accountByProvider(provider, providerAccountId)?.let { return it.id }
        if (provider == CloudProvider.ONEDRIVE) return defaultAccountId
        val id = "ali_" + shortHash(providerAccountId)
        store.insertAccount(
            CloudAccount(
                id = id,
                provider = provider,
                providerAccountId = providerAccountId,
                displayName = provider.wire,
                authRef = provider.wire.lowercase(),
                createdAt = now
            )
        )
        return id
    }

    /** 落点 id 确定性派生（重跑得到同一 id，不重复建行）。 */
    fun landingId(albumId: String, accountId: String, remoteDirId: String): String =
        "ld_" + shortHash("$albumId|$accountId|$remoteDirId", length = 16)

    fun shortHash(text: String, length: Int = 12): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(length)
    }
}
