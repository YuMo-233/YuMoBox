package com.example.yumoflatimagemanager.sync.engine

import com.example.yumoflatimagemanager.data.BaselineEntry
import com.example.yumoflatimagemanager.data.LocalFile
import com.example.yumoflatimagemanager.data.RemoteFile
import com.example.yumoflatimagemanager.data.SyncAction
import com.example.yumoflatimagemanager.data.SyncPlanItem

/**
 * 三方比对：由「本地现状」「云端现状」「上次同步基线」算出每个文件该做什么。
 *
 * 移植 rclone bisync / naipi11 的思路（MIT）：把变更拆成"相对基线"的独立一维，
 * 只有一方相对基线变了 → 单向传播；两方都相对基线变了且不一致 → 冲突。
 *
 * 纯函数、无 IO，便于单测锁死所有分支（这是同步正确性的核心）。
 */
object SyncPlanner {

    /**
     * 阶段 1 的冲突默认规则：**纯时间戳覆盖**，修改时间较新的一方赢。
     * 两端 mtime 相等时判本地赢（`>=`）——避免"完全同时"这种边界下反复横跳。
     */
    fun preferLocalOnConflict(localMtime: Long, remoteMtime: Long): Boolean =
        localMtime >= remoteMtime

    /**
     * @param local 本地现状：相对路径 → (size, mtime)
     * @param remote 云端现状：相对路径 → (id, etag, size, mtime)
     * @param baseline 上次同步基线：相对路径 → BaselineEntry
     * @param conflictPreferLocal true = 冲突时本地赢（上传），false = 云端赢（下载）。
     *   阶段 1 的"纯时间戳覆盖"由调用方按两边 mtime 决定该传什么进来。
     */
    fun plan(
        local: Map<String, LocalFile>,
        remote: Map<String, RemoteFile>,
        baseline: Map<String, BaselineEntry>,
        conflictPreferLocal: (relPath: String, local: LocalFile, remote: RemoteFile) -> Boolean
    ): List<SyncPlanItem> {
        val result = mutableListOf<SyncPlanItem>()
        val allPaths = (local.keys + remote.keys + baseline.keys).toSortedSet()

        for (path in allPaths) {
            val l = local[path]
            val r = remote[path]
            val b = baseline[path]

            when {
                // 两端都在
                l != null && r != null -> {
                    val localChanged = b == null || b.localSize != l.size || b.localMtime != l.mtime
                    val remoteChanged = b == null || b.remoteEtag != r.etag

                    when {
                        !localChanged && !remoteChanged -> Unit // 都没变，跳过
                        localChanged && !remoteChanged -> result.add(
                            SyncPlanItem(path, SyncAction.UPLOAD, r.id, r.etag, r.mtime, "仅本地变")
                        )
                        !localChanged && remoteChanged -> result.add(
                            SyncPlanItem(path, SyncAction.DOWNLOAD, r.id, r.etag, r.mtime, "仅云端变")
                        )
                        else -> {
                            // 两端都相对基线变了：阶段 1 用"纯时间戳覆盖"，新的赢。
                            val preferLocal = conflictPreferLocal(path, l, r)
                            if (preferLocal) {
                                result.add(SyncPlanItem(path, SyncAction.UPLOAD, r.id, r.etag, r.mtime, "冲突·本地较新"))
                            } else {
                                result.add(SyncPlanItem(path, SyncAction.DOWNLOAD, r.id, r.etag, r.mtime, "冲突·云端较新"))
                            }
                        }
                    }
                }

                // 仅本地有：云端没有
                l != null && r == null -> {
                    if (b == null) {
                        // 全新本地文件 → 上传
                        result.add(SyncPlanItem(path, SyncAction.UPLOAD, null, null, 0L, "新增本地→上传"))
                    } else {
                        // 基线里有、云端现在没了 → 云端侧删除 → 删本地
                        result.add(SyncPlanItem(path, SyncAction.DELETE_LOCAL, null, null, 0L, "云端已删→删本地"))
                    }
                }

                // 仅云端有：本地没有
                l == null && r != null -> {
                    if (b == null) {
                        // 云端新文件 → 下载
                        result.add(SyncPlanItem(path, SyncAction.DOWNLOAD, r.id, r.etag, r.mtime, "云端新增→下载"))
                    } else {
                        // 基线里有、本地现在没了 → 本地侧删除 → 删云端
                        result.add(SyncPlanItem(path, SyncAction.DELETE_REMOTE, r.id, r.etag, r.mtime, "本地已删→删云端"))
                    }
                }
            }
        }
        return result
    }
}
