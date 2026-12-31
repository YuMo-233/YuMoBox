package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.CloudAlbumBinding
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.media.FileOperationManager
import com.example.yumoflatimagemanager.secure.SecureModeManager
import java.io.IOException
import kotlinx.coroutines.CancellationException
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.media.MediaContentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "移动"动作里**云端那一侧**的执行（真移动语义：移动后源相册云端文件也要消失）。
 *
 * 与 [MediaCloudActions]（释放/删除/接入，均为用户独立显式动作）分开：这里是"移动"的组成部分。
 *
 * 目标不同，云端动作不同（判据见 [cloudSourceDispositionFor]）：
 * - **目标是云端相册**（纯云相册，或已接入云端的本地相册）：把源云端文件用 Graph move
 *   移到目标的云端目录 —— 源云相册少、目标云相册多，全设备生效。
 * - **目标是纯本地相册**（没接入云端）：源云端文件**删除**（进 OneDrive 回收站）——
 *   源云相册这才真的少这张，与"移动"一致；本地副本已在目标相册。
 *
 * 失败只记日志、不抛：本地文件迁移已经完成，云端失败最多造成"源相册多留一份"（重复但不丢数据），
 * 由调用方把失败数写进提示（绝不静默成功）。
 */
object CloudMediaMover {

    private const val TAG = "CloudMediaMover"

    /**
     * 云端侧移动/删除的结果。
     * @param unresolved 无法确认源账号、目录和云端文件身份的数量，保留原件。
     */
    data class Outcome(
        val moved: Int,
        val deleted: Int,
        val failed: Int,
        val unresolved: Int = 0
    ) {
        val touched: Int get() = moved + deleted
    }

    /** 在下载或移动前固定来源、账号和对应的云端版本。只允许同一账号内直移。 */
    internal data class Plan(
        val targetId: String,
        val target: CloudAlbumBinding?,
        val linked: Boolean,
        val sources: Map<Pair<String, String>, CachedCloudImage>,
        val origin: Map<String, CloudAlbumBinding>
    )

    internal fun plan(
        images: List<ImageItem>, targetId: String, targetDriveId: String?, linked: Boolean,
        inventory: Map<CloudAlbumBinding, CachedCloudAlbum> = if (images.any { it.isCloudOnly || it.remoteId != null }) {
            CloudAlbumBindings.snapshots()
        } else emptyMap()
    ): Plan {
        fun find(id: String) = inventory.keys.singleOrNull { id == it.cloudAlbumId || id == it.localAlbumId }
        val target = find(targetId)?.takeIf { targetDriveId == null || it.driveId == targetDriveId }
        val sources = mutableMapOf<Pair<String, String>, CachedCloudImage>()
        val origin = mutableMapOf<String, CloudAlbumBinding>()
        val ids = images.groupBy { it.albumId }
        for ((id, chosen) in ids) {
            val binding = find(id) ?: continue
            val scope = CloudMemberScope.capture(id, binding.driveId, inventory) ?: continue
            origin[binding.cloudAlbumId] = binding
            for (image in chosen) {
                val rid = image.remoteId?.takeIf { it.isNotBlank() } ?: continue
                val cached = scope.members[rid] ?: continue
                if (image.size > 0 && cached.size > 0 && image.size != cached.size) continue
                sources[binding.cloudAlbumId to rid] = cached.copy()
            }
        }
        return Plan(targetId, target, linked || targetDriveId != null || target != null, sources, origin)
    }

    /** 同名、同路径或相同 remoteId 都不足以跨账号复用旧请求。 */
    internal fun matchesPlan(
        plan: Plan, source: CloudAlbumBinding, currentTarget: CloudAlbumBinding?, current: CachedCloudImage
    ): Boolean {
        val origin = plan.origin[source.cloudAlbumId] ?: return false
        if (origin.accountId != source.accountId || origin.driveId != source.driveId ||
            (origin.localAlbumId != null && origin.localAlbumId != source.localAlbumId) ||
            plan.sources[source.cloudAlbumId to current.remoteId] != current
        ) return false
        if (!plan.linked) return currentTarget == null
        val expected = plan.target ?: return false
        return currentTarget != null && currentTarget.cloudAlbumId == expected.cloudAlbumId &&
            currentTarget.accountId == expected.accountId && currentTarget.driveId == expected.driveId &&
            (expected.localAlbumId == null || currentTarget.localAlbumId == expected.localAlbumId) &&
            source.accountId == currentTarget.accountId && source.driveId != currentTarget.driveId
    }

    internal fun sameRemoteVersion(cached: CachedCloudImage, driveId: String, live: CloudDriveItem): Boolean =
        live.isMediaFile() && live.id == cached.remoteId && live.parentId == driveId &&
            cached.eTag.isNotBlank() && cached.eTag != "*" && cached.eTag == live.versionKey()

    internal suspend fun applyCloudSideAfterMove(
        context: Context,
        mediaContentManager: MediaContentManager,
        snapshot: List<ImageItem>,
        plan: Plan,
        receipts: Map<String, FileOperationManager.MoveReceipt> = emptyMap(),
        gateway: CloudMoveGateway? = null
    ): Outcome = withContext(Dispatchers.IO) {
        val candidates = snapshot.filter { it.isCloudOnly || it.remoteId != null }
        if (candidates.isEmpty()) return@withContext Outcome(0, 0, 0)
        val tokens = mutableMapOf<String, Pair<CloudMoveGateway, String>>()
        val touched = mutableSetOf<String>()
        val taken = mutableSetOf<String>()
        val activityId = "cloud_move_${plan.targetId}_${System.nanoTime()}"
        MediaActivityTracker.begin(activityId, MediaActivityTracker.Kind.MOVE, candidates.size)
        var moved = 0
        var deleted = 0
        var failed = 0
        var unresolved = 0
        try {
            for ((index, image) in candidates.withIndex()) {
                try {
                    val rid = image.remoteId?.takeIf { it.isNotBlank() }
                    val source = CloudAlbumBindings.find(image.albumId)
                    if (rid == null || source == null || plan.sources[source.cloudAlbumId to rid] == null) {
                        unresolved++
                        continue
                    }
                    val acct = source.accountId
                    val provider = CloudAccountRouting.providerOf(acct, context) ?: throw IOException("来源账号已变更")
                    if (image.isCloudOnly) {
                        val ref = CloudUri.parse(image.uri)
                        if (ref == null || ref.accountId != acct || ref.provider != provider || ref.remoteId != rid) {
                            unresolved++
                            continue
                        }
                    }
                    val (client, token) = tokens[acct] ?: run {
                        val client = gateway ?: CloudDriveMoveGateway(acct, context)
                        val token = client.acquireToken() ?: throw IOException("账号已失效")
                        (client to token).also { tokens[acct] = it }
                    }
                    // 确认版本和云目录。网络请求和读取文件内容都在相册锁外进行。
                    val generationBeforeLookup = CloudTransferGuard.snapshot()
                    val remote = CloudDriveClients.forAccountWithToken(acct, token, context)
                    val approved = plan.sources.getValue(source.cloudAlbumId to rid)
                    val receipt = receipts[image.id]
                    if (!image.isCloudOnly) {
                        val file = receipt?.currentFile(context)
                        if (receipt == null || file == null || receipt.sourceRemoteId != rid || receipt.sourceAlbum != source ||
                            !CloudReplicaVersions.matches(acct, source.driveId, rid, approved.eTag, file)
                        ) {
                            failed++
                            continue
                        }
                    }
                    val live = (remote.itemById(rid) as? CloudDriveResult.Ok)?.value
                    val state = ConfigManager.readMediaSyncState(acct)
                    val cached = state.albums[source.driveId]?.images?.singleOrNull { it.remoteId == rid }
                    val target = CloudAlbumBindings.find(plan.targetId)
                    if (cached == null || live == null || !sameRemoteVersion(cached, source.driveId, live) ||
                        !matchesPlan(plan, source, target, cached) ||
                        CloudAlbumBindings.find(image.albumId) != source ||
                        !CloudTransferGuard.isCurrent(acct, rid, generationBeforeLookup) ||
                        CloudRemovalLedger.isDeleting(acct, source.driveId, rid) ||
                        (image.isCloudOnly && target == null) ||
                        (!image.isCloudOnly && (receipt == null || receipt.currentFile(context) == null ||
                            receipt.albumId != (target?.localAlbumId ?: plan.targetId)))
                    ) {
                        failed++
                        continue
                    }
                    val to = target?.driveId
                    if (to != null) state.albums[to]?.images?.mapTo(taken) { it.name }
                    val generation = CloudTransferGuard.commit(acct, rid, generationBeforeLookup) {
                        if (CloudRemovalLedger.isDeleting(acct, source.driveId, rid)) return@commit null
                        CloudTransferGuard.invalidate(acct, listOf(rid))
                        CloudTransferGuard.snapshot()
                    }
                    if (generation == null) {
                        failed++
                        continue
                    }
                    // 请求发出后即使答复丢失也要刷新本账号的清单。
                    touched.add(acct)
                    val result = executeCloudSide(
                        resolved = listOf(image to rid), targetAlbumName = plan.targetId,
                        disposition = cloudSourceDispositionFor(isCopy = false, targetCloudLinked = plan.linked),
                        targetFolderId = to, gateway = client, token = token, taken = taken,
                        cachedById = mapOf(rid to cached)
                    )
                    if (rid !in result.doneIds) {
                        failed++
                        continue
                    }
                    // 已发出的请求可能成功。确认仍属本次动作才改本机关联，最后重新拉取清单。
                    if (CloudAlbumBindings.find(image.albumId) != source || CloudAlbumBindings.find(plan.targetId) != target) {
                        failed++
                        continue
                    }
                    // 云端同目录改名可能刷新版本。重新读取新目录中的真实版本后才登记本机落点。
                    val relocated = if (to != null) {
                        val current = (remote.itemById(rid) as? CloudDriveResult.Ok)?.value
                        if (current == null || current.id != rid || current.parentId != to ||
                            !current.isMediaFile() || current.versionKey().isBlank()
                        ) {
                            failed++
                            continue
                        }
                        current.versionKey()
                    } else null
                    val success = commitLocation(context, source, target, cached, generation,
                        receipt, relocated, state.downloadedLocations[rid])
                    if (success) {
                        moved += result.moved
                        deleted += result.deleted
                    } else failed++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "云端移动未完成", e)
                    failed++
                } finally {
                    MediaActivityTracker.progress(activityId, index + 1)
                }
            }
        } finally {
            MediaActivityTracker.finish(activityId)
        }
        for (acct in touched) runCatching { MediaCloudInventory.refresh(context, acct) }
        if (touched.isNotEmpty()) runCatching { MediaCloudRepository(context, mediaContentManager).refresh() }
        Outcome(moved, deleted, failed, unresolved)
    }

    private fun commitLocation(
        context: Context, source: CloudAlbumBinding, target: CloudAlbumBinding?, cached: CachedCloudImage,
        generation: Long, receipt: FileOperationManager.MoveReceipt?, movedVersion: String?, previous: String?
    ): Boolean {
        val rid = cached.remoteId
        val acct = source.accountId
        val digest = if (receipt != null && target != null) {
            CloudReplicaVersions.digest(receipt.currentFile(context) ?: return false)
        } else null
        fun applyLocation(): Boolean {
            if (CloudAlbumBindings.find(source.albumId) != source ||
                (target != null && CloudAlbumBindings.find(target.albumId) != target)
            ) return false
            val file = receipt?.currentFile(context)
            if (receipt != null && file == null) return false
            return CloudTransferGuard.commit(acct, rid, generation) {
                if (CloudRemovalLedger.isDeleting(acct, source.driveId, rid)) return@commit false
                var updated = false
                val written = ConfigManager.updateMediaSyncState(acct) { state ->
                    val current = state.albums[source.driveId]?.images?.singleOrNull { it.remoteId == rid }
                    if (current != cached || state.downloadedLocations[rid] != previous) return@updateMediaSyncState
                    if (target != null && file != null) {
                        if (digest == null || movedVersion == null ||
                            !CloudReplicaVersions.record(acct, target.driveId, rid, movedVersion, file, digest)
                        ) return@updateMediaSyncState
                        state.downloadedIds.add(rid)
                        state.downloadedLocations[rid] = CloudMediaDownloadCore.locationOf(file)
                    } else {
                        state.downloadedIds.remove(rid)
                        state.downloadedLocations.remove(rid)
                    }
                    updated = true
                }
                written && updated
            } == true
        }
        return if (receipt == null) applyLocation() else SecureModeManager.withAlbumLock(receipt.albumId) { applyLocation() }
    }

    // ── 纯函数（单测/变异测试） ─────────────────────────────────────────

    /**
     * 移动后要回写的时间（PATCH fileSystemInfo 的两个 ISO 值；null = 该字段不回写）。
     * **红线**：`captureTrusted=false` 时**绝不写 createdDateTime**——那会把"上传时刻"当成拍摄时间
     * 写进云端（旧 bug：下载后日期变上传时间）。lastModified 无此顾虑（缓存里就是原始修改时间，
     * 0 = 未记录，不回写）。纯函数，便于单测/变异。
     */
    internal data class TimesToRestore(val createdIso: String?, val modifiedIso: String?)

    internal fun timesToRestoreAfterMove(
        captureMillis: Long,
        captureTrusted: Boolean,
        lastModifiedMillis: Long
    ): TimesToRestore = TimesToRestore(
        createdIso = captureMillis.takeIf { captureTrusted && it > 0 }
            ?.let { cloudMillisToIso(it) },
        modifiedIso = lastModifiedMillis.takeIf { it > 0 }
            ?.let { cloudMillisToIso(it) }
    )

    /**
     * 移动成功后按缓存原值回写云端时间：Graph move 会把 lastModifiedDateTime 刷成移动时刻，
     * 不回写则"修改时间"失真。失败只记日志（时间已失真但不丢数据，下轮可补）。
     * @param cached 该 remoteId 的云端缓存条目（含移动前的时间）；null（缓存无）则跳过。
     */
    internal suspend fun restoreTimesAfterMove(
        gateway: CloudMoveGateway,
        token: String,
        remoteId: String,
        cached: com.example.yumoflatimagemanager.data.CachedCloudImage?
    ) {
        if (cached == null) return
        val created = cached.captureMillis.takeIf { cached.captureTrusted && it > 0 }
        val modified = cached.lastModifiedMillis.takeIf { it > 0 }
        if (created == null && modified == null) return
        val r = gateway.restoreTimes(
            token, remoteId, created, modified
        )
        if (!r.ok) {
            Log.w(TAG, "移动后时间回写失败（修改时间可能失真）$remoteId: ${r.code} ${r.message}")
        }
    }

    /**
     * 把 [images] 里能定位到云端 remoteId 的挑出来，附 remoteId。
     * 顺序：图自带非空 remoteId → 落点表（按磁盘路径键精确命中）。都对不上则跳过。
     *
     * **没有第三级「按文件名回查云端清单」**：那是猜——remoteId 缺失时同名文件会被认成同一张，
     * 移动的删源分支据此会删掉别的图（且 remoteByName 用 toMap() 建表，同名只留一个）。
     * 宁可少删（源云端多留一份，用户看得见、能再操作），也不能删错。
     */
    internal fun resolveCloudItems(
        images: List<ImageItem>,
        keyOf: (String) -> String,
        keyToRemote: Map<String, String>
    ): List<Pair<ImageItem, String>> = images.mapNotNull { img ->
        val rid = img.remoteId?.takeIf { it.isNotBlank() }
            ?: keyToRemote[keyOf(img.uri.toString())]
        rid?.let { img to it }
    }

    /**
     * 纯函数：在"已占用名" [taken] 下给 [baseName] 找不冲突的名字。
     * 无冲突返回原名；冲突则在扩展名前加 ` (n)`（与本地 generateUniqueFileName 口径一致）。
     */
    internal fun uniqueName(baseName: String, taken: MutableSet<String>): String {
        if (baseName !in taken) return baseName
        val dot = baseName.lastIndexOf('.')
        val stem = if (dot > 0) baseName.substring(0, dot) else baseName
        val ext = if (dot > 0) baseName.substring(dot) else ""
        var i = 1
        while ("$stem ($i)$ext" in taken) i++
        return "$stem ($i)$ext"
    }
}
