package com.example.yumoflatimagemanager.data.cloud

/** 账号登录/授权状态（cloud_accounts.status）。 */
enum class CloudAccountStatus(val wire: String) {
    ACTIVE("ACTIVE"), NEEDS_REAUTH("NEEDS_REAUTH"), REMOVED("REMOVED");
    companion object { fun parse(raw: String?): CloudAccountStatus = entries.firstOrNull { it.wire == raw } ?: ACTIVE }
}

/** 相册落点角色（album_landings.role）：一期恒为 PRIMARY，二期才有 REPLICA。 */
enum class LandingRole(val wire: String) { PRIMARY("PRIMARY"), REPLICA("REPLICA") }

/** 相册落点状态（album_landings.state）。 */
enum class LandingState(val wire: String) {
    ACTIVE("ACTIVE"), STAGING("STAGING"), PENDING_DELETE("PENDING_DELETE"), ORPHAN("ORPHAN")
}

/** 逻辑相册状态（logical_albums.state）。 */
enum class LogicalAlbumState(val wire: String) {
    LOCAL_ONLY("LOCAL_ONLY"), SYNCED("SYNCED"), CLOUD_ONLY("CLOUD_ONLY"), MIGRATING("MIGRATING"), ORPHANED("ORPHANED")
}

/** 逻辑相册来源（logical_albums.origin）。 */
enum class LogicalAlbumOrigin(val wire: String) {
    LOCAL_BUCKET("LOCAL_BUCKET"), CLOUD_DISCOVERED("CLOUD_DISCOVERED"), MERGED_DUPLICATE("MERGED_DUPLICATE")
}

/** 迁移任务阶段（album_migrations.phase）。 */
enum class MigrationPhase(val wire: String) {
    COPYING("COPYING"), VERIFYING("VERIFYING"), SWITCHING("SWITCHING"), CLEANING("CLEANING"),
    DONE("DONE"), FAILED("FAILED"), CANCELED("CANCELED")
}

/** 云图本机状态（cloud_images.local_state）。 */
enum class CloudImageLocalState(val wire: String) { PRESENT("PRESENT"), RELEASED("RELEASED"), ABSENT("ABSENT") }

/** 云盘账号（表 `cloud_accounts`）。 */
data class CloudAccount(
    val id: String,
    val provider: CloudProvider,
    val providerAccountId: String,
    val displayName: String = "",
    val avatarUrl: String? = null,
    val emailOrPhone: String? = null,
    val authRef: String = "",
    val quotaBytes: Long? = null,
    val usedBytes: Long? = null,
    val status: CloudAccountStatus = CloudAccountStatus.ACTIVE,
    val sortOrder: Int = 0,
    val createdAt: Long = 0,
    /** 配置同步唯一绑定的主账号（ADR 0060 D2/D3）；库里至多一行为 true。 */
    val isPrimary: Boolean = false,
)

/** 逻辑相册（表 `logical_albums`）。 */
data class LogicalAlbum(
    val id: String,
    val name: String,
    val type: String = "LOCAL",
    val isPrivate: Boolean = false,
    val sortConfig: String? = null,
    val coverUri: String? = null,
    val provider: String? = null,
    val ownerAccountId: String? = null,
    val state: String = LogicalAlbumState.LOCAL_ONLY.wire,
    val origin: String = LogicalAlbumOrigin.LOCAL_BUCKET.wire,
    val legacyCloudDriveId: String? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0
)

/** 相册落点（表 `album_landings`）：一本相册在某账号上的云端目录。 */
data class AlbumLanding(
    val id: String,
    val albumId: String,
    val accountId: String,
    val provider: String,
    val remoteDirId: String,
    val remoteName: String = "",
    val role: String = LandingRole.PRIMARY.wire,
    val state: String = LandingState.ACTIVE.wire,
    val deltaLink: String? = null,
    val lastSeenAt: Long? = null,
    val lastScanAt: Long? = null,
    val missingSince: Long? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0
)

/** 云图（表 `cloud_images`）。 */
data class CloudImage(
    val id: String,
    val provider: String,
    val accountId: String,
    val landingId: String,
    val remoteId: String,
    val contentHash: String? = null,
    val hashKind: String? = null,
    val sizeBytes: Long = 0,
    val captureMillis: Long = 0,
    val captureTrusted: Boolean = false,
    val modifiedMillis: Long = 0,
    val eTag: String? = null,
    val mime: String? = null,
    val isVideo: Boolean = false,
    val name: String? = null,
    val localState: String = CloudImageLocalState.ABSENT.wire
)

/** 去重组（表 `duplicate_groups`）。只是提示记录，不充当主键约束。 */
data class DuplicateGroup(
    val id: String,
    val key: String,
    val memberLandingIds: String = "[]",
    val status: String = "SUGGESTED",
    val createdAt: Long = 0
)

/** 迁移任务（表 `album_migrations`）。 */
data class AlbumMigration(
    val id: String,
    val albumId: String,
    val sourceLandingId: String,
    val targetAccountId: String,
    val phase: String = MigrationPhase.COPYING.wire,
    val total: Int = 0,
    val copied: Int = 0,
    val verified: Int = 0,
    val manifestJson: String? = null,
    val error: String? = null,
    val retryCount: Int = 0,
    val createdAt: Long = 0,
    val updatedAt: Long = 0
)
