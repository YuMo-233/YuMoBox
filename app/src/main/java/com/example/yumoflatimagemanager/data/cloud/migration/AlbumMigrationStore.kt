package com.example.yumoflatimagemanager.data.cloud.migration

import com.example.yumoflatimagemanager.data.cloud.AlbumLanding
import com.example.yumoflatimagemanager.data.cloud.AlbumMigration as AlbumMigrationEntity
import com.example.yumoflatimagemanager.data.cloud.CloudStore

/**
 * 迁移任务与落点的读写口（引擎只依赖这个接口，单测用内存实现）。
 *
 * 任务本体落 `album_migrations`（phase 列存 [MigrationState]），附加锚点与逐图清单落 manifest_json，
 * 一期不改 schema（ADR 0057 D14）。落点读写复用 `album_landings` 仓库方法。
 */
interface AlbumMigrationStore {
    fun insertMigration(record: AlbumMigrationRecord): Boolean

    fun updateMigration(record: AlbumMigrationRecord)

    fun migration(id: String): AlbumMigrationRecord?

    fun migrations(): List<AlbumMigrationRecord>

    fun landingForAccountRemote(accountId: String, remoteDirId: String): AlbumLanding?

    fun insertLanding(landing: AlbumLanding)

    fun deleteLanding(landingId: String)
}

/** `album_migrations` + `album_landings` 的 SQLite 实现。 */
class CloudStoreAlbumMigrationStore(private val store: CloudStore) : AlbumMigrationStore {

    override fun insertMigration(record: AlbumMigrationRecord): Boolean =
        store.insertMigration(toEntity(record)) != -1L

    override fun updateMigration(record: AlbumMigrationRecord) {
        store.updateMigration(toEntity(record))
    }

    override fun migration(id: String): AlbumMigrationRecord? =
        store.migrations().firstOrNull { it.id == id }?.let { toRecord(it) }

    override fun migrations(): List<AlbumMigrationRecord> =
        store.migrations().mapNotNull { toRecord(it) }

    override fun landingForAccountRemote(accountId: String, remoteDirId: String): AlbumLanding? =
        store.landingByAccountRemote(accountId, remoteDirId)

    override fun insertLanding(landing: AlbumLanding) {
        store.insertLanding(landing)
    }

    override fun deleteLanding(landingId: String) {
        store.deleteLanding(landingId)
    }

    private fun toEntity(record: AlbumMigrationRecord): AlbumMigrationEntity {
        val migration = record.migration
        return AlbumMigrationEntity(
            id = migration.id,
            albumId = record.manifest.albumId.ifBlank { migration.albumName },
            sourceLandingId = record.manifest.sourceLandingId,
            targetAccountId = migration.targetAccountId,
            phase = migration.state.name,
            total = migration.totalCount,
            copied = migration.copiedCount,
            verified = migration.verifiedCount,
            manifestJson = MigrationManifestCodec.encode(record.manifest, migration.albumName),
            error = migration.error,
            createdAt = migration.createdAt,
            updatedAt = migration.updatedAt
        )
    }

    private fun toRecord(entity: AlbumMigrationEntity): AlbumMigrationRecord? {
        val decoded = MigrationManifestCodec.decode(entity.manifestJson)
        val manifest = (decoded?.manifest ?: MigrationManifest(albumId = entity.albumId))
            .copy(albumId = entity.albumId)
        val state = MigrationState.parse(entity.phase) ?: MigrationState.FAILED
        val albumName = decoded?.albumName?.takeIf { it.isNotBlank() } ?: entity.albumId
        return AlbumMigrationRecord(
            migration = AlbumMigration(
                id = entity.id,
                sourceAccountId = manifest.sourceAccountId,
                targetAccountId = entity.targetAccountId,
                provider = manifest.provider,
                albumName = albumName,
                state = state,
                totalCount = entity.total,
                copiedCount = entity.copied,
                verifiedCount = entity.verified,
                error = entity.error,
                createdAt = entity.createdAt,
                updatedAt = entity.updatedAt
            ),
            manifest = manifest
        )
    }
}
