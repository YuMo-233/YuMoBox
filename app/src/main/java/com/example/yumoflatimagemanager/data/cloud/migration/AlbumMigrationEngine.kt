package com.example.yumoflatimagemanager.data.cloud.migration

import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.data.cloud.AlbumLanding
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudFoundationMigrator
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.data.cloud.LandingRole
import com.example.yumoflatimagemanager.data.cloud.LandingState
import com.example.yumoflatimagemanager.sync.media.CloudDriveClient
import com.example.yumoflatimagemanager.sync.media.CloudDriveError
import com.example.yumoflatimagemanager.sync.media.CloudDriveItem
import com.example.yumoflatimagemanager.sync.media.CloudDriveResult
import com.example.yumoflatimagemanager.sync.media.describe
import com.example.yumoflatimagemanager.sync.media.isMediaFile
import com.example.yumoflatimagemanager.utils.SyncRoot
import java.io.File
import java.util.UUID

/** 引擎对外的结果：完成 / 失败（可续跑）/ 请求被拒（没建行）。 */
sealed class MigrationOutcome {
    data class Completed(val migration: AlbumMigration) : MigrationOutcome()
    data class Failed(val migration: AlbumMigration, val reason: String) : MigrationOutcome()
    data class Rejected(val reason: String) : MigrationOutcome()
}

/**
 * 整本相册迁移状态机（ADR 0057 D3/D7/D11，一期：同服务商跨账号）。
 *
 * COPYING → VERIFYING → SWITCHING → CLEANING → DONE；任一步失败进 FAILED + 原因，
 * `recover` 按失败时停在哪一步续跑，不重走已完成步骤。
 *
 * **删源顺序写死在状态机里**：删源只在 [cleanStep] 里发生，而进入 CLEANING 的唯一路径是
 * [switchStep] 切主成功；VERIFYING 不通过或 SWITCHING 失败都停在 FAILED，源云端文件一张不动（D11）。
 *
 * 依赖全部注入（取客户端、任务仓库、切主实现、时钟、临时目录），不碰界面、不直接连图。
 */
class AlbumMigrationEngine(
    private val clientFor: (String) -> CloudDriveClient,
    private val store: AlbumMigrationStore,
    private val switcher: AlbumOwnershipSwitcher,
    private val clock: () -> Long,
    private val workDir: File,
    private val providerOf: (String) -> CloudProvider? = { id -> CloudAccountRouting.providerOf(id) },
    private val accountOf: (String) -> CloudAccount? = { id ->
        runCatching {
            val cloudStore = CloudStore(AppApplication.appContext)
            try { cloudStore.accountById(id) } finally { runCatching { cloudStore.close() } }
        }.getOrNull()
    },
    private val rootName: String = SyncRoot.ROOT_NAME,
    private val newLandingId: (String, String, String) -> String = { albumId, accountId, remoteDirId ->
        CloudFoundationMigrator.landingId(albumId, accountId, remoteDirId)
    }
) {

    /**
     * 发起一次整本相册迁移并同步跑完状态机。
     * 校验不过直接 Rejected（不建行、不碰任何文件）；进入流程后建 album_migrations 行（COPYING）再跑。
     */
    suspend fun start(sourceAccountId: String, targetAccountId: String, albumName: String): MigrationOutcome {
        val album = albumName.trim()
        if (album.isEmpty()) return MigrationOutcome.Rejected("相册名为空，无法迁移")
        val validation = validateMigrationAccounts(sourceAccountId, targetAccountId, providerOf)
        val provider = when (validation) {
            is MigrationValidation.Rejected -> return MigrationOutcome.Rejected(validation.reason)
            is MigrationValidation.Ok -> validation.provider
        }
        val sourceAccount = accountOf(sourceAccountId.trim())
        if (sourceAccount == null || sourceAccount.status != CloudAccountStatus.ACTIVE) {
            return MigrationOutcome.Rejected("源账号不可用（未接入或已移除）：$sourceAccountId")
        }
        val targetAccount = accountOf(targetAccountId.trim())
        if (targetAccount == null || targetAccount.status != CloudAccountStatus.ACTIVE) {
            return MigrationOutcome.Rejected("目标账号未接入或不可用：$targetAccountId")
        }
        // 源相册必须存在：列 {ROOT}/album 找同名目录。
        val sourceClient = clientFor(sourceAccountId.trim())
        val sourceFolder = when (val listed = listFolder(sourceClient, "$rootName/album", includeFolders = true)) {
            is CloudDriveResult.Err -> return MigrationOutcome.Rejected("列出源云端相册目录失败：${listed.error.describe()}")
            is CloudDriveResult.Ok -> listed.value.singleOrNull { it.isFolder && it.name == album }
        }
        if (sourceFolder == null) return MigrationOutcome.Rejected("源账号上没有相册：$album")
        val sourceLanding = store.landingForAccountRemote(sourceAccountId.trim(), sourceFolder.id)
        if (sourceLanding == null || sourceLanding.albumId.isBlank() ||
            sourceLanding.role != LandingRole.PRIMARY.wire || sourceLanding.state != LandingState.ACTIVE.wire ||
            sourceLanding.provider != provider.wire || sourceLanding.remoteDirId != sourceFolder.id
        ) return MigrationOutcome.Rejected("无法确认源相册归属，保留原副本")
        val albumId = sourceLanding.albumId
        val now = clock()
        val migration = AlbumMigration(
            id = newMigrationId(),
            sourceAccountId = sourceAccountId.trim(),
            targetAccountId = targetAccountId.trim(),
            provider = provider,
            albumName = album,
            state = MigrationState.COPYING,
            createdAt = now,
            updatedAt = now
        )
        val record = AlbumMigrationRecord(
            migration = migration,
            manifest = MigrationManifest(
                albumId = albumId,
                provider = provider,
                sourceAccountId = sourceAccountId.trim(),
                sourceLandingId = sourceLanding.id,
                sourceRemoteDirId = sourceFolder.id
            )
        )
        store.insertMigration(record)
        return drive(record)
    }

    /**
     * 从 FAILED 恢复续跑：按失败时停在哪一步继续（COPYING 续传 / VERIFYING 重验 /
     * SWITCHING 重切 / CLEANING 重删），不重走已完成步骤。
     * 不是 FAILED/DONE 的任务拒绝恢复，避免并发乱序。
     */
    suspend fun recover(migrationId: String): MigrationOutcome {
        val record = store.migration(migrationId)
            ?: return MigrationOutcome.Rejected("迁移任务不存在：$migrationId")
        when (record.migration.state) {
            MigrationState.DONE -> return MigrationOutcome.Completed(record.migration)
            MigrationState.FAILED -> Unit
            else -> return MigrationOutcome.Rejected("任务当前处于 ${record.migration.state}，无需恢复")
        }
        // 切主失败后的旧校验结果已失效，重试必须再次确认两端身份与版本。
        val resumeState = when (val stopped = record.manifest.failedState) {
            MigrationState.SWITCHING -> MigrationState.VERIFYING
            null -> MigrationState.COPYING
            else -> stopped
        }
        val resumed = record.copy(
            migration = record.migration.copy(state = resumeState, error = null, updatedAt = clock()),
            manifest = record.manifest.copy(failedState = null)
        )
        store.updateMigration(resumed)
        return drive(resumed)
    }

    // ==================== 状态机 ==================== //

    private data class StepResult(val record: AlbumMigrationRecord, val failed: MigrationOutcome? = null)

    private suspend fun drive(start: AlbumMigrationRecord): MigrationOutcome {
        var record = start
        while (true) {
            val step = when (record.migration.state) {
                MigrationState.COPYING -> copyStep(record)
                MigrationState.VERIFYING -> verifyStep(record)
                MigrationState.SWITCHING -> switchStep(record)
                MigrationState.CLEANING -> cleanStep(record)
                MigrationState.DONE -> return MigrationOutcome.Completed(record.migration)
                MigrationState.FAILED -> return MigrationOutcome.Failed(
                    record.migration,
                    record.migration.error ?: "迁移失败"
                )
            }
            step.failed?.let { return it }
            record = step.record
        }
    }

    /** 失败落库：保留失败时所在阶段到 manifest.failedState，供 recover 续跑。 */
    private fun fail(record: AlbumMigrationRecord, reason: String): StepResult {
        val failedState = when (record.migration.state) {
            MigrationState.COPYING,
            MigrationState.VERIFYING,
            MigrationState.SWITCHING,
            MigrationState.CLEANING -> record.migration.state
            else -> record.manifest.failedState
        }
        val updated = record.copy(
            migration = record.migration.copy(
                state = MigrationState.FAILED,
                error = reason,
                updatedAt = clock()
            ),
            manifest = record.manifest.copy(failedState = failedState)
        )
        store.updateMigration(updated)
        return StepResult(updated, MigrationOutcome.Failed(updated.migration, reason))
    }

    // ---------- COPYING ---------- //

    private suspend fun copyStep(record0: AlbumMigrationRecord): StepResult {
        var record = record0
        val album = record.migration.albumName
        val albumPath = albumPath(album)
        val source = clientFor(record.migration.sourceAccountId)
        val target = clientFor(record.migration.targetAccountId)
        val sourceFiles = when (val listed = listFolder(source, albumPath)) {
            is CloudDriveResult.Err -> return fail(record, "列出源相册文件失败：${listed.error.describe()}")
            is CloudDriveResult.Ok -> listed.value
        }
        if (sourceFiles.isEmpty()) return fail(record, "源相册为空或已不存在：$album")
        if (sourceFiles.any { !it.isMediaFile() || it.parentId != record.manifest.sourceRemoteDirId ||
                it.eTag.isNullOrBlank() || it.eTag.trim() == "*" }) {
            return fail(record, "源目录含未确认的媒体或其他文件，保留原副本")
        }

        // 目标端建目录（幂等）并拿目录 id
        val ensured = ensureAlbumFolder(target, album)
        if (ensured != null) return fail(record, ensured)
        val targetDirId = when (val parent = listFolder(target, "$rootName/album", includeFolders = true)) {
            is CloudDriveResult.Err -> return fail(record, "列出目标相册目录失败：${parent.error.describe()}")
            is CloudDriveResult.Ok -> parent.value.singleOrNull { it.isFolder && it.name == album }?.id
        }
        if (targetDirId.isNullOrBlank()) return fail(record, "目标相册目录未就绪：$albumPath")
        if (record.manifest.targetRemoteDirId?.let { it != targetDirId } == true) {
            return fail(record, "目标相册目录已变化，保留源文件")
        }

        // 目标落点：REPLICA + STAGING（源仍是 PRIMARY，部分唯一索引不允许两条 PRIMARY）
        val albumId = record.manifest.albumId.ifBlank { album }
        val targetLanding = store.landingForAccountRemote(record.migration.targetAccountId, targetDirId)
            ?: AlbumLanding(
                id = newLandingId(albumId, record.migration.targetAccountId, targetDirId),
                albumId = albumId,
                accountId = record.migration.targetAccountId,
                provider = record.migration.provider.wire,
                remoteDirId = targetDirId,
                remoteName = album,
                role = LandingRole.REPLICA.wire,
                state = LandingState.STAGING.wire,
                createdAt = clock(),
                updatedAt = clock()
            ).also { store.insertLanding(it) }
        if (targetLanding.albumId != albumId || targetLanding.role != LandingRole.REPLICA.wire ||
            targetLanding.state != LandingState.STAGING.wire || targetLanding.provider != record.migration.provider.wire
        ) return fail(record, "目标相册已被占用，保留源文件")

        // 只接受本次任务的上传回执。即使同名同大小也不能覆盖、认领其他副本。
        val targetExisting = when (val listed = listFolder(target, albumPath)) {
            is CloudDriveResult.Ok -> listed.value.associateBy { it.name }
            is CloudDriveResult.Err -> return fail(record, "无法确认目标目录现有内容，保留源文件")
        }
        val previous = record.manifest.items.associateBy { it.sourceRemoteId }
        var items = sourceFiles.map { item ->
            val known = previous[item.id]
            val existing = targetExisting[item.name]
            if (existing != null || known?.targetRemoteId != null) {
                if (known == null || !known.uploadAcknowledged || existing == null ||
                    existing.id != known.targetRemoteId || known.sizeBytes != item.sizeBytes ||
                    known.sourceVersion != item.eTag || known.targetVersion != null && known.targetVersion != existing.eTag
                ) return fail(record, "无法确认迁移副本，保留源文件：${item.name}")
                return@map known
            }
            MigrationItem(
                name = item.name,
                sizeBytes = item.sizeBytes,
                sourceRemoteId = item.id,
                sourceVersion = item.eTag
            )
        }
        record = record.copy(
            migration = record.migration.copy(totalCount = items.size, updatedAt = clock()),
            manifest = record.manifest.copy(
                albumId = albumId,
                targetLandingId = targetLanding.id,
                targetRemoteDirId = targetDirId,
                items = items
            )
        )
        store.updateMigration(record)

        // 逐个下载 → 上传 → 删临时文件；每成功一张落库一次（断点续跑）
        for (index in items.indices) {
            val item = items[index]
            if (!item.targetRemoteId.isNullOrBlank()) continue
            val temp = File(workDir, "mig_${record.migration.id}_$index.tmp")
            val copied: CloudDriveItem
            try {
                workDir.mkdirs()
                when (val downloaded = source.downloadFile(item.sourceRemoteId, temp)) {
                    is CloudDriveResult.Err ->
                        return fail(record, "下载源文件失败：${item.name}：${downloaded.error.describe()}")
                    is CloudDriveResult.Ok -> Unit
                }
                if (temp.length() != item.sizeBytes) return fail(record, "源文件下载不完整，保留原副本")
                val uploaded = target.uploadIntoFolder(targetDirId, item.name, temp)
                when (uploaded) {
                    is CloudDriveResult.Err ->
                        return fail(record, "上传到目标账号失败：${item.name}：${uploaded.error.describe()}")
                    is CloudDriveResult.Ok -> copied = uploaded.value
                }
            } finally {
                runCatching { if (temp.exists()) temp.delete() }
            }
            items = items.toMutableList().also {
                it[index] = item.copy(targetRemoteId = copied.id, uploadAcknowledged = copied.id.isNotBlank(),
                    targetVersion = copied.eTag)
            }
            record = record.copy(
                migration = record.migration.copy(
                    copiedCount = items.count { !it.targetRemoteId.isNullOrBlank() },
                    updatedAt = clock()
                ),
                manifest = record.manifest.copy(items = items)
            )
            store.updateMigration(record)
        }

        val verified = record.copy(
            migration = record.migration.copy(
                state = MigrationState.VERIFYING,
                totalCount = items.size,
                copiedCount = items.count { !it.targetRemoteId.isNullOrBlank() },
                updatedAt = clock()
            ),
            manifest = record.manifest.copy(failedState = null, items = items)
        )
        store.updateMigration(verified)
        return StepResult(verified)
    }

    // ---------- VERIFYING ---------- //

    private suspend fun verifyStep(record: AlbumMigrationRecord): StepResult {
        val album = record.migration.albumName
        val albumPath = albumPath(album)
        val source = clientFor(record.migration.sourceAccountId)
        val target = clientFor(record.migration.targetAccountId)
        val expected = when (val listed = listFolder(source, albumPath)) {
            is CloudDriveResult.Err -> return fail(record, "校验失败：列不出源相册（${listed.error.describe()}）")
            is CloudDriveResult.Ok -> listed.value
        }
        if (expected.isEmpty()) return fail(record, "校验失败：源相册为空或已不存在")
        val actual = when (val listed = listFolder(target, albumPath)) {
            is CloudDriveResult.Err -> return fail(record, "校验失败：列不出目标相册（${listed.error.describe()}）")
            is CloudDriveResult.Ok -> listed.value
        }
        val expectedSizes = expected.associate { it.name to it.sizeBytes }
        val actualSizes = actual.associate { it.name to it.sizeBytes }
        if (expectedSizes.size != actualSizes.size) {
            return fail(
                record,
                "校验失败：数量不一致（源 ${expectedSizes.size} 张，目标 ${actualSizes.size} 张）"
            )
        }
        for ((name, size) in expectedSizes) {
            val targetSize = actualSizes[name]
                ?: return fail(record, "校验失败：目标缺少文件 $name")
            if (targetSize != size) {
                return fail(record, "校验失败：$name 大小不一致（源 $size，目标 $targetSize）")
            }
        }
        val sources = expected.associateBy { it.id }
        val targets = actual.associateBy { it.id }
        val items = record.manifest.items
        if (items.size != expected.size || items.size != actual.size ||
            items.any { item ->
                val original = sources[item.sourceRemoteId]
                val copy = targets[item.targetRemoteId]
                !item.uploadAcknowledged || original == null || copy == null ||
                    original.sizeBytes != item.sizeBytes || copy.sizeBytes != item.sizeBytes ||
                    original.eTag != item.sourceVersion || item.targetVersion != null && item.targetVersion != copy.eTag ||
                    !original.isMediaFile() || !copy.isMediaFile() || item.sourceVersion.isNullOrBlank() ||
                    item.targetVersion.isNullOrBlank() || item.targetVersion.trim() == "*" ||
                    original.parentId != record.manifest.sourceRemoteDirId ||
                    copy.parentId != record.manifest.targetRemoteDirId
            }) return fail(record, "校验失败：文件身份、版本或所属目录已变化，保留源文件")
        val verified = record.copy(
            migration = record.migration.copy(
                state = MigrationState.SWITCHING,
                verifiedCount = expectedSizes.size,
                updatedAt = clock()
            ),
            manifest = record.manifest.copy(failedState = null)
        )
        store.updateMigration(verified)
        return StepResult(verified)
    }

    // ---------- SWITCHING ---------- //

    private suspend fun switchStep(record: AlbumMigrationRecord): StepResult {
        if (record.manifest.items.any { !it.uploadAcknowledged }) {
            return fail(record, "缺少目标副本上传回执，无法切主，保留源文件")
        }
        val targetLandingId = record.manifest.targetLandingId?.takeIf { it.isNotBlank() }
            ?: return fail(record, "切主失败：目标落点未建立")
        val request = AlbumSwitchRequest(
            albumId = record.manifest.albumId.ifBlank { record.migration.albumName },
            provider = record.migration.provider,
            albumName = record.migration.albumName,
            sourceAccountId = record.migration.sourceAccountId,
            targetAccountId = record.migration.targetAccountId,
            sourceLandingId = record.manifest.sourceLandingId,
            sourceRemoteDirId = record.manifest.sourceRemoteDirId,
            targetLandingId = targetLandingId,
            targetRemoteDirId = record.manifest.targetRemoteDirId.orEmpty(),
            items = record.manifest.items,
            now = clock()
        )
        val result = switcher.switch(request)
        if (!result.switched) {
            return fail(record, "切主失败：${result.reason ?: "未知原因"}")
        }
        val switched = record.copy(
            migration = record.migration.copy(
                state = MigrationState.CLEANING,
                error = null,
                updatedAt = clock()
            ),
            manifest = record.manifest.copy(failedState = null)
        )
        store.updateMigration(switched)
        return StepResult(switched)
    }

    // ---------- CLEANING（切主成功后才可能走到这里） ---------- //

    private fun stillSwitched(record: AlbumMigrationRecord): Boolean {
        val migration = record.migration
        val manifest = record.manifest
        val old = store.landingForAccountRemote(migration.sourceAccountId, manifest.sourceRemoteDirId) ?: return false
        val targetId = manifest.targetRemoteDirId ?: return false
        val active = store.landingForAccountRemote(migration.targetAccountId, targetId) ?: return false
        return old.id == manifest.sourceLandingId && active.id == manifest.targetLandingId &&
            old.albumId == manifest.albumId && active.albumId == manifest.albumId &&
            old.provider == migration.provider.wire && active.provider == migration.provider.wire &&
            old.role == LandingRole.REPLICA.wire && old.state == LandingState.PENDING_DELETE.wire &&
            active.role == LandingRole.PRIMARY.wire && active.state == LandingState.ACTIVE.wire
    }

    private fun CloudDriveItem.matchesCopy(id: String, directory: String, version: String, size: Long): Boolean =
        this.id == id && parentId == directory && !deleted && !isFolder && sizeBytes == size &&
            isMediaFile() && eTag == version && version.isNotBlank() && version.trim() != "*"

    private suspend fun cleanStep(record: AlbumMigrationRecord): StepResult {
        if (record.migration.state != MigrationState.CLEANING || record.manifest.items.isEmpty() ||
            record.manifest.items.any { !it.uploadAcknowledged || it.targetRemoteId.isNullOrBlank() }) {
            return fail(record, "切主尚未成功，禁止删除源云端文件")
        }
        val source = clientFor(record.migration.sourceAccountId)
        val target = clientFor(record.migration.targetAccountId)
        val targetDir = record.manifest.targetRemoteDirId ?: return fail(record, "无法确认迁移目标")
        val failures = mutableListOf<String>()
        for (item in record.manifest.items) {
            val version = item.sourceVersion ?: return fail(record, "缺少源文件版本，保留原副本")
            val remote = item.targetRemoteId ?: return fail(record, "缺少目标文件身份")
            val copied = (target.itemById(remote) as? CloudDriveResult.Ok)?.value
            if (copied?.matchesCopy(remote, targetDir, item.targetVersion.orEmpty(), item.sizeBytes) != true) {
                return fail(record, "迁移目标已变化或不可用，保留源文件 ${item.name}")
            }
            val original = when (val current = source.itemById(item.sourceRemoteId)) {
                is CloudDriveResult.Err -> if (current.error is CloudDriveError.NotFound) continue
                    else return fail(record, "无法核对原文件 ${item.name}")
                is CloudDriveResult.Ok -> current.value
            }
            if (!original.matchesCopy(item.sourceRemoteId, record.manifest.sourceRemoteDirId, version, item.sizeBytes) ||
                !stillSwitched(record)) return fail(record, "原文件或账号归属已变化，保留 ${item.name}")
            when (val deleted = source.deleteVersion(item.sourceRemoteId, version)) {
                is CloudDriveResult.Ok -> Unit
                is CloudDriveResult.Err -> {
                    if (deleted.error !is CloudDriveError.NotFound) {
                        failures.add("${item.name}: ${deleted.error.describe()}")
                    }
                }
            }
        }
        if (failures.isNotEmpty()) {
            return fail(record, "删除源云端文件失败：${failures.joinToString("；")}")
        }
        if (!stillSwitched(record)) return fail(record, "相册归属已变化，保留原关联")
        record.manifest.sourceLandingId.takeIf { it.isNotBlank() }?.let { store.deleteLanding(it) }
        val done = record.copy(
            migration = record.migration.copy(
                state = MigrationState.DONE,
                error = null,
                updatedAt = clock()
            ),
            manifest = record.manifest.copy(failedState = null)
        )
        store.updateMigration(done)
        return StepResult(done)
    }

    // ==================== 工具 ==================== //

    private fun albumPath(albumName: String): String = "$rootName/album/$albumName"

    /** 列目录（默认只取文件；[includeFolders] 时连子目录一起返回），翻完所有页。 */
    private suspend fun listFolder(
        client: CloudDriveClient,
        folderPath: String,
        includeFolders: Boolean = false
    ): CloudDriveResult<List<CloudDriveItem>> {
        val items = mutableListOf<CloudDriveItem>()
        var cursor: String? = null
        do {
            when (val page = client.listChildren(folderPath, cursor, PAGE_SIZE)) {
                is CloudDriveResult.Err -> return CloudDriveResult.Err(page.error)
                is CloudDriveResult.Ok -> {
                    items.addAll(
                        page.value.items.filter { !it.deleted && (includeFolders || !it.isFolder) }
                    )
                    cursor = page.value.nextCursor
                }
            }
        } while (!cursor.isNullOrBlank())
        return CloudDriveResult.Ok(items)
    }

    /** 确保 `{ROOT}/album/<name>` 目录存在；返回 null 表示就绪，否则是错误原因。 */
    private suspend fun ensureAlbumFolder(client: CloudDriveClient, albumName: String): String? {
        val steps = listOf("" to rootName, rootName to "album", "$rootName/album" to albumName)
        for ((parent, name) in steps) {
            when (val ensured = client.ensureFolder(parent, name)) {
                is CloudDriveResult.Err -> return "目标相册目录创建失败（$name）：${ensured.error.describe()}"
                is CloudDriveResult.Ok -> Unit
            }
        }
        return null
    }

    private fun newMigrationId(): String =
        "mig_" + UUID.randomUUID().toString().replace("-", "").take(12)

    companion object {
        private const val PAGE_SIZE = 200
    }
}
