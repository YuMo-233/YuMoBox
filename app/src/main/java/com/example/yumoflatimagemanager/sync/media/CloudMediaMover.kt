package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.GraphResult
import com.example.yumoflatimagemanager.media.MediaContentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "移动"动作里**云端那一侧**的执行（真移动语义：移动后源相册云端文件也要消失）。
 *
 * 与 [MediaCloudActions]（释放/删除/接入，均为用户独立显式动作）分开：这里是"移动"的组成部分。
 *
 * 目标不同，云端动作不同：
 * - **目标是云端相册**（纯云相册，或已接入云端的本地相册）：把源云端文件用 Graph move
 *   移到目标的云端目录 —— 源云相册少、目标云相册多，全设备生效。
 * - **目标是纯本地相册**（没接入云端）：源云端文件**删除**（进 OneDrive 回收站）——
 *   源云相册这才真的少这张，与"移动"一致；本地副本已在目标相册。
 *
 * 失败只记日志、不抛：本地文件迁移已经完成，云端失败最多造成"源相册多留一份"（重复但不丢数据），
 * 由下次 reconcile/手动处理收敛。
 */
object CloudMediaMover {

    private const val TAG = "CloudMediaMover"

    /** 云端侧移动/删除的结果。 */
    data class Outcome(val moved: Int, val deleted: Int, val failed: Int) {
        val touched: Int get() = moved + deleted
    }

    /**
     * 本地搬完后，处理这批图**源相册的云端那份**。
     *
     * @param snapshot 移动前的原始选中项（可含纯云项；用它们定位云端 remoteId）。
     * @param sourceAlbumNames 选中项所属的源相册名集合（按名回查云端清单兜底）。
     * @param targetAlbumName 目标相册名（云端目录按它解析/创建）。
     * @param targetCloudLinked 目标是否为云端相册：true=云端 move 到目标目录；false=删除源云端文件。
     */
    suspend fun applyCloudSideAfterMove(
        context: Context,
        mediaContentManager: MediaContentManager,
        snapshot: List<ImageItem>,
        sourceAlbumNames: Set<String>,
        targetAlbumName: String,
        targetCloudLinked: Boolean
    ): Outcome = withContext(Dispatchers.IO) {
        val token = MsalAuthManager.acquireTokenSilentSuspend()
            ?: return@withContext Outcome(0, 0, snapshot.size)
        val state = ConfigManager.readMediaSyncState()
        val keyToRemote = state.downloadedLocations.entries.associate { (rid, loc) ->
            CloudTagLinker.pathKeyOf(context, loc) to rid
        }
        // 只按**源相册**的云端清单按名回查，避免同名文件跨相册误配。
        val remoteByName = state.albums.values
            .filter { it.name in sourceAlbumNames }
            .flatMap { it.images }
            .mapNotNull { im -> im.name?.let { it to im.remoteId } }
            .toMap()
        val resolved = resolveCloudItems(snapshot, { CloudTagLinker.pathKeyOf(context, it) }, keyToRemote, remoteByName)
        if (resolved.isEmpty()) {
            Log.i(TAG, "移动：选中项在云端不存在，无需处理云端（${snapshot.size} 张）")
            return@withContext Outcome(0, 0, 0)
        }

        var moved = 0
        var deleted = 0
        var failed = 0
        val doneIds = mutableSetOf<String>()

        if (targetCloudLinked) {
            val targetFolderId = GraphClientManager.ensureAlbumFolderId(token, targetAlbumName)
            if (targetFolderId == null) {
                Log.w(TAG, "无法解析/创建目标云端目录 $targetAlbumName，云端移动全失败")
                return@withContext Outcome(0, 0, resolved.size)
            }
            val taken = state.albums.values.firstOrNull { it.name == targetAlbumName }
                ?.images?.mapNotNull { it.name }?.toMutableSet() ?: mutableSetOf()
            // 云端原始时间（remoteId 全局唯一，跨相册取）：Graph move 会把 lastModifiedDateTime
            // 刷成"移动时刻"，移动成功后必须按原值回写，否则修改时间失真（真机反馈）。
            val cachedById = state.albums.values.flatMap { it.images }.associateBy { it.remoteId }
            // 媒体活动：设置页进度条显示"移动 X/Y"（云相册间云端直移较慢时可见）。
            val activityId = "cloud_move_${targetAlbumName}_${resolved.size}"
            MediaActivityTracker.begin(activityId, MediaActivityTracker.Kind.MOVE, resolved.size)
            var processed = 0
            try {
            for ((img, remoteId) in resolved) {
                val baseName = img.name ?: "moved_${remoteId.hashCode()}.jpg"
                val finalName = uniqueName(baseName, taken)
                when (val r = GraphClientManager.moveItem(
                    token, remoteId, targetFolderId, newName = finalName.takeIf { it != baseName }
                )) {
                    is GraphResult.Ok -> {
                        taken.add(finalName); doneIds.add(remoteId); moved++
                        restoreTimesAfterMove(token, remoteId, cachedById[remoteId])
                    }
                    is GraphResult.Err -> { Log.w(TAG, "云端移动失败 $remoteId: ${r.code} ${r.message}"); failed++ }
                }
                MediaActivityTracker.progress(activityId, ++processed)
            }
            } finally {
                MediaActivityTracker.finish(activityId)
            }
        } else {
            for ((_, remoteId) in resolved) {
                when (val r = GraphClientManager.deleteItem(token, remoteId)) {
                    is GraphResult.Ok -> { doneIds.add(remoteId); deleted++ } // 404 也算成功
                    is GraphResult.Err -> { Log.w(TAG, "删除源云端文件失败 $remoteId: ${r.code} ${r.message}"); failed++ }
                }
            }
        }

        if (doneIds.isNotEmpty()) {
            // 源相册这几张已不再属于本机源：清落点记录，并摘内存占位；刷新清单/仓储重建两侧。
            ConfigManager.updateMediaSyncState { st ->
                doneIds.forEach { st.downloadedIds.remove(it); st.downloadedLocations.remove(it) }
            }
            withContext(Dispatchers.Main) { doneIds.forEach { mediaContentManager.removeCloudImage(it) } }
            runCatching { MediaCloudInventory.refresh(context) }
            runCatching { MediaCloudRepository(context, mediaContentManager).refresh() }
        }
        Log.i(TAG, "云端侧完成：移动 $moved，删除 $deleted，失败 $failed（目标 $targetAlbumName，linked=$targetCloudLinked）")
        Outcome(moved, deleted, failed)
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
            ?.let { GraphClientManager.mtimeMillisToIso(it) },
        modifiedIso = lastModifiedMillis.takeIf { it > 0 }
            ?.let { GraphClientManager.mtimeMillisToIso(it) }
    )

    /**
     * 移动成功后按缓存原值回写云端时间：Graph move 会把 lastModifiedDateTime 刷成移动时刻，
     * 不回写则"修改时间"失真。失败只记日志（时间已失真但不丢数据，下轮可补）。
     * @param cached 该 remoteId 的云端缓存条目（含移动前的时间）；null（缓存无）则跳过。
     */
    private suspend fun restoreTimesAfterMove(
        token: String,
        remoteId: String,
        cached: com.example.yumoflatimagemanager.data.CachedCloudImage?
    ) {
        if (cached == null) return
        val t = timesToRestoreAfterMove(cached.captureMillis, cached.captureTrusted, cached.lastModifiedMillis)
        if (t.createdIso == null && t.modifiedIso == null) return
        val r = GraphClientManager.patchItemFileSystem(
            token, remoteId, createdDateTime = t.createdIso, lastModifiedDateTime = t.modifiedIso
        )
        if (r is GraphResult.Err) {
            Log.w(TAG, "移动后时间回写失败（修改时间可能失真）$remoteId: ${r.code} ${r.message}")
        }
    }

    /**
     * 把 [images] 里能定位到云端 remoteId 的挑出来，附 remoteId。
     * 顺序：图自带 remoteId → 落点表（按磁盘路径键）→ 云端清单按文件名回查。都对不上则跳过。
     */
    internal fun resolveCloudItems(
        images: List<ImageItem>,
        keyOf: (String) -> String,
        keyToRemote: Map<String, String>,
        remoteByName: Map<String, String>
    ): List<Pair<ImageItem, String>> = images.mapNotNull { img ->
        val rid = img.remoteId
            ?: keyToRemote[keyOf(img.uri.toString())]
            ?: img.name?.let { remoteByName[it] }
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
