package com.example.yumoflatimagemanager.data.cloud

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * 多云盘数据模型的 SQLite 落地（ADR 0057「数据模型」章节）。
 *
 * 物理表名/列名一律 snake_case：cloud_accounts / logical_albums / album_landings / cloud_images /
 * duplicate_groups / album_migrations。
 *
 * 为什么单独一份库（不塞进 Room 的 AppDatabase）：这批表带**部分唯一索引**
 * （`ux_landing_primary ... WHERE role='PRIMARY'`），Room 实体注解表达不了；
 * 另起 `SQLiteOpenHelper` 可以显式写 DDL 与索引，且不动 AppDatabase 的版本/schema json。
 */
class CloudStore(context: Context, dbName: String? = DB_NAME) :
    SQLiteOpenHelper(context.applicationContext, dbName, null, DB_VERSION) {

    private val appContext: Context = context.applicationContext

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        for (sql in CREATE_STATEMENTS) db.execSQL(sql)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 版本 1 → 2（ADR 0060 D2/D3）：加主账号列；历史库把最早的可用微软账号补成主账号，
        // 保证升级后配置同步仍有唯一绑定点。
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE cloud_accounts ADD COLUMN is_primary INTEGER NOT NULL DEFAULT 0")
            db.execSQL(
                "UPDATE cloud_accounts SET is_primary = 1 WHERE id = (" +
                    "SELECT id FROM cloud_accounts WHERE provider = 'ONEDRIVE' AND status != 'REMOVED' " +
                    "ORDER BY CASE WHEN status = 'ACTIVE' THEN 0 ELSE 1 END ASC, created_at ASC, sort_order ASC, id ASC LIMIT 1)"
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS ux_account_primary ON cloud_accounts(is_primary) WHERE is_primary = 1")
        }
    }

    // ==================== cloud_accounts ==================== //
    fun insertAccount(account: CloudAccount): Boolean {
        val cv = ContentValues().apply {
            put("id", account.id)
            put("provider", account.provider.wire)
            put("provider_account_id", account.providerAccountId)
            put("display_name", account.displayName)
            put("avatar_url", account.avatarUrl)
            put("email_or_phone", account.emailOrPhone)
            put("auth_ref", account.authRef)
            account.quotaBytes?.let { put("quota_bytes", it) }
            account.usedBytes?.let { put("used_bytes", it) }
            put("status", account.status.wire)
            put("sort_order", account.sortOrder)
            put("created_at", account.createdAt)
            put("is_primary", if (account.isPrimary) 1 else 0)
        }
        return writableDatabase.insertWithOnConflict("cloud_accounts", null, cv, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    fun accountById(id: String): CloudAccount? = readableDatabase.query(
        "cloud_accounts", null, "id = ?", arrayOf(id), null, null, null
    ).use { c -> if (c.moveToFirst()) c.toAccount() else null }

    fun accountByProvider(provider: CloudProvider, providerAccountId: String): CloudAccount? =
        readableDatabase.query(
            "cloud_accounts", null, "provider = ? AND provider_account_id = ?",
            arrayOf(provider.wire, providerAccountId), null, null, null
        ).use { c -> if (c.moveToFirst()) c.toAccount() else null }

    /** 某服务商当前可用的账号（status = ACTIVE），按默认优先排序（Item 377 阶段 2b 后台任务按账号跑）。 */
    fun activeAccounts(provider: CloudProvider): List<CloudAccount> = readableDatabase.query(
        "cloud_accounts", null, "provider = ? AND status = ?",
        arrayOf(provider.wire, CloudAccountStatus.ACTIVE.wire), null, null, "sort_order ASC, created_at ASC"
    ).use { c -> buildList { while (c.moveToNext()) add(c.toAccount()) } }

    /** 云图 remote_id → 归属账号行 id（cloud_images.account_id）；未登记返回 null。 */
    fun accountIdOfCloudImage(remoteId: String): String? = readableDatabase.query(
        "cloud_images", arrayOf("account_id"), "remote_id = ?", arrayOf(remoteId), null, null, null, "1"
    ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    /** 相册名（logical_albums.name）→ 归属账号：优先 PRIMARY 落点，其次最早一条；无落点返回 null。 */
    fun primaryAccountIdOfAlbumName(name: String): String? =
        primaryAccountIdOfLanding("la.album_id IN (SELECT id FROM logical_albums WHERE name = ?)", arrayOf(name))

    /** 云端目录 id（album_landings.remote_dir_id）→ 归属账号。 */
    fun primaryAccountIdOfAlbumDrive(driveId: String): String? =
        primaryAccountIdOfLanding("la.remote_dir_id = ?", arrayOf(driveId))

    private fun primaryAccountIdOfLanding(where: String, args: Array<String>): String? = readableDatabase.query(
        "album_landings la", arrayOf("la.account_id"), where, args, null, null,
        "CASE WHEN la.role = 'PRIMARY' THEN 0 ELSE 1 END ASC, la.created_at ASC, la.id ASC", "1"
    ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    /** 认领：把临时账号的 providerAccountId 更新为登录后的稳定 id（UNIQUE(provider, provider_account_id) 前置检查由调用方做）。 */
    fun updateAccountIdentity(id: String, providerAccountId: String, status: CloudAccountStatus) {
        val cv = ContentValues().apply {
            put("provider_account_id", providerAccountId)
            put("status", status.wire)
        }
        writableDatabase.update("cloud_accounts", cv, "id = ?", arrayOf(id))
    }

    /** 登录态变化时更新账号状态（ACTIVE / NEEDS_REAUTH / REMOVED）。不删行，保留落点历史。 */
    fun updateAccountStatus(id: String, status: CloudAccountStatus) {
        val cv = ContentValues().apply { put("status", status.wire) }
        writableDatabase.update("cloud_accounts", cv, "id = ?", arrayOf(id))
        // Item 404 阶段 2g：登出（REMOVED）清掉本机哈希表缓存；权威副本在云端，重新登录会 refresh 回来。
        if (status == CloudAccountStatus.REMOVED) {
            // ADR 0060 D3：主账号登出即释放主账号位（之后要显式重设，不自动提升其它账号）。
            writableDatabase.execSQL("UPDATE cloud_accounts SET is_primary = 0 WHERE id = ?", arrayOf(id))
            runCatching {
                com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapSyncRegistry
                    .clearAccount(appContext, id)
            }
        }
    }

    /** 登录成功后刷新账号展示信息（显示名 / 邮箱）；传 null 的字段保持原值不动。 */
    fun updateAccountProfile(id: String, displayName: String?, emailOrPhone: String?) {
        val cv = ContentValues().apply {
            displayName?.let { put("display_name", it) }
            emailOrPhone?.let { put("email_or_phone", it) }
        }
        if (cv.size() == 0) return
        writableDatabase.update("cloud_accounts", cv, "id = ?", arrayOf(id))
    }

    /** 配额/已用（可空：未取到就不写）。 */
    fun updateAccountQuota(id: String, quotaBytes: Long?, usedBytes: Long?) {
        val cv = ContentValues().apply {
            quotaBytes?.let { put("quota_bytes", it) }
            usedBytes?.let { put("used_bytes", it) }
        }
        if (cv.size() == 0) return
        writableDatabase.update("cloud_accounts", cv, "id = ?", arrayOf(id))
    }

    /**
     * 待认领的遗留 OneDrive 账号行：迁移器在「未登录」时建的临时账号（providerAccountId 为空）。
     * 登录后按此找到它、补上真实 homeAccountId 并转 ACTIVE（ADR 0057「旧档迁移」）。
     * 只取一条最早创建的，认领后 providerAccountId 不再为空，因此重复调用不会重复认领（幂等）。
     */
    fun claimableOneDriveAccount(): CloudAccount? = readableDatabase.query(
        "cloud_accounts", null, "provider = ? AND provider_account_id = ?",
        arrayOf(CloudProvider.ONEDRIVE.wire, ""), null, null,
        "CASE WHEN status = 'REMOVED' THEN 0 ELSE 1 END ASC, created_at ASC, sort_order ASC"
    ).use { c -> if (c.moveToFirst()) c.toAccount() else null }

    fun accounts(): List<CloudAccount> = readableDatabase.query(
        "cloud_accounts", null, null, null, null, null, "sort_order ASC, created_at ASC"
    ).use { c -> buildList { while (c.moveToNext()) add(c.toAccount()) } }

    /**
     * 删除登录（云盘中心「删除登录」）：删该账号的相册落点 + 云图索引 + 账号行。
     * 只删本机登记，不碰云端文件；「登出」不走这里（登出只置 REMOVED、保留落点）。
     */
    fun deleteAccountAndLandings(accountId: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("album_landings", "account_id = ?", arrayOf(accountId))
            db.delete("cloud_images", "account_id = ?", arrayOf(accountId))
            db.delete("cloud_accounts", "id = ?", arrayOf(accountId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        // Item 404 阶段 2g：删账号是唯一「连本机哈希表缓存一起清」的收口（登出走 updateAccountStatus）。
        runCatching {
            com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapSyncRegistry
                .clearAccount(appContext, accountId)
        }
    }

    /** 某服务商的默认账号：优先 ACTIVE，其次最早创建。 */
    fun defaultAccount(provider: CloudProvider): CloudAccount? =
        readableDatabase.query(
            "cloud_accounts", null, "provider = ?", arrayOf(provider.wire), null, null,
            "CASE WHEN status = 'ACTIVE' THEN 0 ELSE 1 END ASC, created_at ASC, sort_order ASC"
        ).use { c -> if (c.moveToFirst()) c.toAccount() else null }

    /** 配置同步唯一绑定的主账号（ADR 0060 D2）；至多一行，没设过为 null。 */
    fun primaryAccount(): CloudAccount? =
        readableDatabase.query(
            "cloud_accounts", null, "is_primary = 1", null, null, null, null
        ).use { c -> if (c.moveToFirst()) c.toAccount() else null }

    /**
     * 设主账号（ADR 0060 D3）：配置同步唯一绑定点切换到该账号。
     * 只允许微软账号且非「已登出」的行；事务内先清旧主账号位再落新位，
     * 唯一索引 ux_account_primary 兜底保证至多一个主账号。
     * @return 行不存在 / 非微软账号 / 已登出 时返回 false。
     */
    fun setPrimaryAccount(accountId: String): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val account = db.query("cloud_accounts", null, "id = ?", arrayOf(accountId), null, null, null)
                .use { c -> if (c.moveToFirst()) c.toAccount() else null }
            if (account == null || account.provider != CloudProvider.ONEDRIVE ||
                account.status == CloudAccountStatus.REMOVED
            ) return false
            db.execSQL("UPDATE cloud_accounts SET is_primary = 0 WHERE is_primary = 1")
            db.update("cloud_accounts", ContentValues().apply { put("is_primary", 1) }, "id = ?", arrayOf(accountId))
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    // ==================== logical_albums ==================== //
    fun insertLogicalAlbum(album: LogicalAlbum): Boolean {
        val cv = ContentValues().apply {
            put("id", album.id)
            put("name", album.name)
            put("type", album.type)
            put("is_private", if (album.isPrivate) 1 else 0)
            put("sort_config", album.sortConfig)
            put("cover_uri", album.coverUri)
            put("provider", album.provider)
            put("owner_account_id", album.ownerAccountId)
            put("state", album.state)
            put("origin", album.origin)
            put("legacy_cloud_drive_id", album.legacyCloudDriveId)
            put("created_at", album.createdAt)
            put("updated_at", album.updatedAt)
        }
        return writableDatabase.insertWithOnConflict("logical_albums", null, cv, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    fun logicalAlbumById(id: String): LogicalAlbum? = readableDatabase.query(
        "logical_albums", null, "id = ?", arrayOf(id), null, null, null
    ).use { c -> if (c.moveToFirst()) c.toLogicalAlbum() else null }

    fun logicalAlbums(): List<LogicalAlbum> = readableDatabase.query(
        "logical_albums", null, null, null, null, null, "created_at ASC, id ASC"
    ).use { c -> buildList { while (c.moveToNext()) add(c.toLogicalAlbum()) } }

    // ==================== album_landings ==================== //
    /**
     * 新增落点。违反唯一约束（同账号同目录 / 同相册第二条 PRIMARY）时**抛出** SQLiteConstraintException。
     * 幂等由调用方先查询再插入保证，这里刻意不用 CONFLICT_IGNORE——约束拒绝必须可见。
     */
    fun insertLanding(landing: AlbumLanding): Long {
        val cv = ContentValues().apply {
            put("id", landing.id)
            put("album_id", landing.albumId)
            put("account_id", landing.accountId)
            put("provider", landing.provider)
            put("remote_dir_id", landing.remoteDirId)
            put("remote_name", landing.remoteName)
            put("role", landing.role)
            put("state", landing.state)
            put("delta_link", landing.deltaLink)
            landing.lastSeenAt?.let { put("last_seen_at", it) }
            landing.lastScanAt?.let { put("last_scan_at", it) }
            landing.missingSince?.let { put("missing_since", it) }
            put("created_at", landing.createdAt)
            put("updated_at", landing.updatedAt)
        }
        return writableDatabase.insertOrThrow("album_landings", null, cv)
    }

    fun landingById(id: String): AlbumLanding? = readableDatabase.query(
        "album_landings", null, "id = ?", arrayOf(id), null, null, null
    ).use { c -> if (c.moveToFirst()) c.toLanding() else null }

    fun landingForPrimary(albumId: String): AlbumLanding? = readableDatabase.query(
        "album_landings", null, "album_id = ? AND role = ?", arrayOf(albumId, LandingRole.PRIMARY.wire),
        null, null, null
    ).use { c -> if (c.moveToFirst()) c.toLanding() else null }

    fun landingByAccountRemote(accountId: String, remoteDirId: String): AlbumLanding? = readableDatabase.query(
        "album_landings", null, "account_id = ? AND remote_dir_id = ?", arrayOf(accountId, remoteDirId),
        null, null, null
    ).use { c -> if (c.moveToFirst()) c.toLanding() else null }

    fun landingsByAlbum(albumId: String): List<AlbumLanding> = readableDatabase.query(
        "album_landings", null, "album_id = ?", arrayOf(albumId), null, null, "created_at ASC"
    ).use { c -> buildList { while (c.moveToNext()) add(c.toLanding()) } }

    fun landings(): List<AlbumLanding> = readableDatabase.query(
        "album_landings", null, null, null, null, null, "created_at ASC, id ASC"
    ).use { c -> buildList { while (c.moveToNext()) add(c.toLanding()) } }

    // ==================== cloud_images ==================== //
    fun insertCloudImage(image: CloudImage): Long {
        val cv = ContentValues().apply {
            put("id", image.id)
            put("provider", image.provider)
            put("account_id", image.accountId)
            put("landing_id", image.landingId)
            put("remote_id", image.remoteId)
            put("content_hash", image.contentHash)
            put("hash_kind", image.hashKind)
            put("size_bytes", image.sizeBytes)
            put("capture_millis", image.captureMillis)
            put("capture_trusted", if (image.captureTrusted) 1 else 0)
            put("modified_millis", image.modifiedMillis)
            put("e_tag", image.eTag)
            put("mime", image.mime)
            put("is_video", if (image.isVideo) 1 else 0)
            put("name", image.name)
            put("local_state", image.localState)
        }
        return writableDatabase.insertOrThrow("cloud_images", null, cv)
    }

    fun cloudImageByAccountRemote(accountId: String, remoteId: String): CloudImage? = readableDatabase.query(
        "cloud_images", null, "account_id = ? AND remote_id = ?", arrayOf(accountId, remoteId), null, null, null
    ).use { c -> if (c.moveToFirst()) c.toCloudImage() else null }

    // ==================== duplicate_groups / album_migrations（最小读写） ==================== //
    fun insertDuplicateGroup(group: DuplicateGroup): Long {
        val cv = ContentValues().apply {
            put("id", group.id)
            put("key", group.key)
            put("member_landing_ids", group.memberLandingIds)
            put("status", group.status)
            put("created_at", group.createdAt)
        }
        return writableDatabase.insertWithOnConflict("duplicate_groups", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun duplicateGroups(): List<DuplicateGroup> = readableDatabase.query(
        "duplicate_groups", null, null, null, null, null, "created_at ASC"
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(
                DuplicateGroup(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    key = c.getString(c.getColumnIndexOrThrow("key")),
                    memberLandingIds = c.getString(c.getColumnIndexOrThrow("member_landing_ids")),
                    status = c.getString(c.getColumnIndexOrThrow("status")),
                    createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"))
                )
            )
        }
    }

    fun insertMigration(migration: AlbumMigration): Long {
        val cv = ContentValues().apply {
            put("id", migration.id)
            put("album_id", migration.albumId)
            put("source_landing_id", migration.sourceLandingId)
            put("target_account_id", migration.targetAccountId)
            put("phase", migration.phase)
            put("total", migration.total)
            put("copied", migration.copied)
            put("verified", migration.verified)
            put("manifest_json", migration.manifestJson)
            put("error", migration.error)
            put("retry_count", migration.retryCount)
            put("created_at", migration.createdAt)
            put("updated_at", migration.updatedAt)
        }
        return writableDatabase.insertWithOnConflict("album_migrations", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun migrations(): List<AlbumMigration> = readableDatabase.query(
        "album_migrations", null, null, null, null, null, "created_at ASC"
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(
                AlbumMigration(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    albumId = c.getString(c.getColumnIndexOrThrow("album_id")),
                    sourceLandingId = c.getString(c.getColumnIndexOrThrow("source_landing_id")),
                    targetAccountId = c.getString(c.getColumnIndexOrThrow("target_account_id")),
                    phase = c.getString(c.getColumnIndexOrThrow("phase")),
                    total = c.getInt(c.getColumnIndexOrThrow("total")),
                    copied = c.getInt(c.getColumnIndexOrThrow("copied")),
                    verified = c.getInt(c.getColumnIndexOrThrow("verified")),
                    manifestJson = c.getStringOrNull("manifest_json"),
                    error = c.getStringOrNull("error"),
                    retryCount = c.getInt(c.getColumnIndexOrThrow("retry_count")),
                    createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
                    updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at"))
                )
            )
        }
    }

    // ==================== 映射 ==================== //
    private fun android.database.Cursor.getStringOrNull(col: String): String? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getString(idx)
    }

    private fun android.database.Cursor.getLongOrNull(col: String): Long? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getLong(idx)
    }

    private fun android.database.Cursor.toAccount(): CloudAccount = CloudAccount(
        id = getString(getColumnIndexOrThrow("id")),
        provider = CloudProvider.parse(getString(getColumnIndexOrThrow("provider"))) ?: CloudProvider.ONEDRIVE,
        providerAccountId = getString(getColumnIndexOrThrow("provider_account_id")),
        displayName = getString(getColumnIndexOrThrow("display_name")),
        avatarUrl = getStringOrNull("avatar_url"),
        emailOrPhone = getStringOrNull("email_or_phone"),
        authRef = getString(getColumnIndexOrThrow("auth_ref")),
        quotaBytes = getLongOrNull("quota_bytes"),
        usedBytes = getLongOrNull("used_bytes"),
        status = CloudAccountStatus.parse(getString(getColumnIndexOrThrow("status"))),
        sortOrder = getInt(getColumnIndexOrThrow("sort_order")),
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
        isPrimary = getInt(getColumnIndexOrThrow("is_primary")) != 0
    )

    private fun android.database.Cursor.toLogicalAlbum(): LogicalAlbum = LogicalAlbum(
        id = getString(getColumnIndexOrThrow("id")),
        name = getString(getColumnIndexOrThrow("name")),
        type = getString(getColumnIndexOrThrow("type")),
        isPrivate = getInt(getColumnIndexOrThrow("is_private")) != 0,
        sortConfig = getStringOrNull("sort_config"),
        coverUri = getStringOrNull("cover_uri"),
        provider = getStringOrNull("provider"),
        ownerAccountId = getStringOrNull("owner_account_id"),
        state = getString(getColumnIndexOrThrow("state")),
        origin = getString(getColumnIndexOrThrow("origin")),
        legacyCloudDriveId = getStringOrNull("legacy_cloud_drive_id"),
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
        updatedAt = getLong(getColumnIndexOrThrow("updated_at"))
    )

    private fun android.database.Cursor.toLanding(): AlbumLanding = AlbumLanding(
        id = getString(getColumnIndexOrThrow("id")),
        albumId = getString(getColumnIndexOrThrow("album_id")),
        accountId = getString(getColumnIndexOrThrow("account_id")),
        provider = getString(getColumnIndexOrThrow("provider")),
        remoteDirId = getString(getColumnIndexOrThrow("remote_dir_id")),
        remoteName = getString(getColumnIndexOrThrow("remote_name")),
        role = getString(getColumnIndexOrThrow("role")),
        state = getString(getColumnIndexOrThrow("state")),
        deltaLink = getStringOrNull("delta_link"),
        lastSeenAt = getLongOrNull("last_seen_at"),
        lastScanAt = getLongOrNull("last_scan_at"),
        missingSince = getLongOrNull("missing_since"),
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
        updatedAt = getLong(getColumnIndexOrThrow("updated_at"))
    )

    private fun android.database.Cursor.toCloudImage(): CloudImage = CloudImage(
        id = getString(getColumnIndexOrThrow("id")),
        provider = getString(getColumnIndexOrThrow("provider")),
        accountId = getString(getColumnIndexOrThrow("account_id")),
        landingId = getString(getColumnIndexOrThrow("landing_id")),
        remoteId = getString(getColumnIndexOrThrow("remote_id")),
        contentHash = getStringOrNull("content_hash"),
        hashKind = getStringOrNull("hash_kind"),
        sizeBytes = getLong(getColumnIndexOrThrow("size_bytes")),
        captureMillis = getLong(getColumnIndexOrThrow("capture_millis")),
        captureTrusted = getInt(getColumnIndexOrThrow("capture_trusted")) != 0,
        modifiedMillis = getLong(getColumnIndexOrThrow("modified_millis")),
        eTag = getStringOrNull("e_tag"),
        mime = getStringOrNull("mime"),
        isVideo = getInt(getColumnIndexOrThrow("is_video")) != 0,
        name = getStringOrNull("name"),
        localState = getString(getColumnIndexOrThrow("local_state"))
    )

    // ==================== 迁移任务收尾（Item 407 阶段 A，尾部追加） ==================== //

    /** 更新一条迁移任务的进度/阶段/错误/清单（`album_migrations`，不改 schema）。 */
    fun updateMigration(migration: AlbumMigration): Int {
        val cv = ContentValues().apply {
            put("album_id", migration.albumId)
            put("source_landing_id", migration.sourceLandingId)
            put("target_account_id", migration.targetAccountId)
            put("phase", migration.phase)
            put("total", migration.total)
            put("copied", migration.copied)
            put("verified", migration.verified)
            put("manifest_json", migration.manifestJson)
            put("error", migration.error)
            put("updated_at", migration.updatedAt)
        }
        return writableDatabase.update("album_migrations", cv, "id = ?", arrayOf(migration.id))
    }

    /** 删落点行（迁移 CLEANING 成功后的源落点收尾）。 */
    fun deleteLanding(landingId: String): Int =
        writableDatabase.delete("album_landings", "id = ?", arrayOf(landingId))

    /**
     * 迁移 SWITCHING 的单事务切主（ADR 0057 D3/D11）：
     * - 源落点 state → PENDING_DELETE，role 退出 PRIMARY（部分唯一索引 ux_landing_primary 禁止同册两条 PRIMARY）；
     * - 目标落点 → role PRIMARY + state ACTIVE；
     * - logical_albums.provider / owner_account_id 改成目标账号；
     * - 已登记的 cloud_images 按迁移清单把源账号的 remoteId 改指目标账号的新 remoteId 与目标落点。
     * 事务失败整体回退，返回 false。
     */
    fun switchAlbumPrimary(
        albumId: String,
        sourceLandingId: String,
        targetLandingId: String,
        targetProvider: String,
        targetAccountId: String,
        imageRemap: List<Triple<String, String, Long>>,
        now: Long
    ): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val source = landingById(sourceLandingId) ?: return false
            val target = landingById(targetLandingId) ?: return false
            if (source.albumId != albumId || target.albumId != albumId) return false
            db.update(
                "album_landings",
                ContentValues().apply {
                    put("role", LandingRole.REPLICA.wire)
                    put("state", LandingState.PENDING_DELETE.wire)
                    put("updated_at", now)
                },
                "id = ?", arrayOf(sourceLandingId)
            )
            db.update(
                "album_landings",
                ContentValues().apply {
                    put("role", LandingRole.PRIMARY.wire)
                    put("state", LandingState.ACTIVE.wire)
                    put("remote_dir_id", target.remoteDirId)
                    put("updated_at", now)
                },
                "id = ?", arrayOf(targetLandingId)
            )
            db.update(
                "logical_albums",
                ContentValues().apply {
                    put("provider", targetProvider)
                    put("owner_account_id", targetAccountId)
                    put("updated_at", now)
                },
                "id = ?", arrayOf(albumId)
            )
            for ((sourceRemoteId, targetRemoteId, _) in imageRemap) {
                val existing = cloudImageByAccountRemote(source.accountId, sourceRemoteId) ?: continue
                db.update(
                    "cloud_images",
                    ContentValues().apply {
                        put("provider", targetProvider)
                        put("account_id", targetAccountId)
                        put("landing_id", targetLandingId)
                        put("remote_id", targetRemoteId)
                    },
                    "id = ?", arrayOf(existing.id)
                )
            }
            db.setTransactionSuccessful()
            return true
        } catch (e: Exception) {
            return false
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        const val DB_NAME = "cloud_domain.db"
        const val DB_VERSION = 2

        // 表/索引 DDL：字段照 ADR 0057「数据模型」，列名 snake_case。
        val CREATE_STATEMENTS: List<String> = listOf(
            """CREATE TABLE IF NOT EXISTS cloud_accounts (
                id TEXT PRIMARY KEY NOT NULL,
                provider TEXT NOT NULL,
                provider_account_id TEXT NOT NULL,
                display_name TEXT NOT NULL DEFAULT '',
                avatar_url TEXT,
                email_or_phone TEXT,
                auth_ref TEXT NOT NULL DEFAULT '',
                quota_bytes INTEGER,
                used_bytes INTEGER,
                status TEXT NOT NULL DEFAULT 'ACTIVE',
                sort_order INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL DEFAULT 0,
                is_primary INTEGER NOT NULL DEFAULT 0,
                UNIQUE(provider, provider_account_id)
            )""",
            """CREATE UNIQUE INDEX IF NOT EXISTS ux_account_primary ON cloud_accounts(is_primary) WHERE is_primary = 1""",
            """CREATE TABLE IF NOT EXISTS logical_albums (
                id TEXT PRIMARY KEY NOT NULL,
                name TEXT NOT NULL DEFAULT '',
                type TEXT NOT NULL DEFAULT 'LOCAL',
                is_private INTEGER NOT NULL DEFAULT 0,
                sort_config TEXT,
                cover_uri TEXT,
                provider TEXT,
                owner_account_id TEXT,
                state TEXT NOT NULL DEFAULT 'LOCAL_ONLY',
                origin TEXT NOT NULL DEFAULT 'LOCAL_BUCKET',
                legacy_cloud_drive_id TEXT,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )""",
            """CREATE TABLE IF NOT EXISTS album_landings (
                id TEXT PRIMARY KEY NOT NULL,
                album_id TEXT NOT NULL,
                account_id TEXT NOT NULL,
                provider TEXT NOT NULL,
                remote_dir_id TEXT NOT NULL,
                remote_name TEXT NOT NULL DEFAULT '',
                role TEXT NOT NULL DEFAULT 'PRIMARY',
                state TEXT NOT NULL DEFAULT 'ACTIVE',
                delta_link TEXT,
                last_seen_at INTEGER,
                last_scan_at INTEGER,
                missing_since INTEGER,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                UNIQUE(account_id, remote_dir_id)
            )""",
            // 一期「一本相册只归属一朵云」的数据库硬保证（ADR 0057 约束演进）。
            "CREATE UNIQUE INDEX IF NOT EXISTS ux_landing_primary ON album_landings(album_id) WHERE role = 'PRIMARY'",
            """CREATE TABLE IF NOT EXISTS cloud_images (
                id TEXT PRIMARY KEY NOT NULL,
                provider TEXT NOT NULL,
                account_id TEXT NOT NULL,
                landing_id TEXT NOT NULL,
                remote_id TEXT NOT NULL,
                content_hash TEXT,
                hash_kind TEXT,
                size_bytes INTEGER NOT NULL DEFAULT 0,
                capture_millis INTEGER NOT NULL DEFAULT 0,
                capture_trusted INTEGER NOT NULL DEFAULT 0,
                modified_millis INTEGER NOT NULL DEFAULT 0,
                e_tag TEXT,
                mime TEXT,
                is_video INTEGER NOT NULL DEFAULT 0,
                name TEXT,
                local_state TEXT NOT NULL DEFAULT 'ABSENT',
                UNIQUE(account_id, remote_id)
            )""",
            """CREATE TABLE IF NOT EXISTS duplicate_groups (
                id TEXT PRIMARY KEY NOT NULL,
                key TEXT NOT NULL,
                member_landing_ids TEXT NOT NULL DEFAULT '[]',
                status TEXT NOT NULL DEFAULT 'SUGGESTED',
                created_at INTEGER NOT NULL DEFAULT 0
            )""",
            """CREATE TABLE IF NOT EXISTS album_migrations (
                id TEXT PRIMARY KEY NOT NULL,
                album_id TEXT NOT NULL,
                source_landing_id TEXT NOT NULL,
                target_account_id TEXT NOT NULL,
                phase TEXT NOT NULL DEFAULT 'COPYING',
                total INTEGER NOT NULL DEFAULT 0,
                copied INTEGER NOT NULL DEFAULT 0,
                verified INTEGER NOT NULL DEFAULT 0,
                manifest_json TEXT,
                error TEXT,
                retry_count INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )"""
        )
    }
}
