package com.example.yumoflatimagemanager.sync.engine

import com.example.yumoflatimagemanager.data.BaselineEntry
import com.example.yumoflatimagemanager.data.LocalFile
import com.example.yumoflatimagemanager.data.RemoteFile
import com.example.yumoflatimagemanager.data.SyncAction
import com.example.yumoflatimagemanager.data.SyncPlanItem
import com.example.yumoflatimagemanager.data.Tomb

/**
 * 三方比对：由「本地现状」「云端现状」「上次同步基线」算出每个文件该做什么。
 *
 * 移植 rclone bisync / naipi11 的思路（MIT）：把变更拆成"相对基线"的独立一维，
 * 只有一方相对基线变了 → 单向传播；两方都相对基线变了且不一致 → 冲突。
 *
 * **删除必须有证据（ADR 0043）**：早期版本用「基线里有该路径 + 本轮某端没有」推断删除，
 * 这是猜——云端可能只是还没索引到刚上传的文件，或该路径已被新建文件复用（标签 id 复用），
 * 于是"新建标签立刻同步就消失"。现在删除**只认墓碑**：
 * - 本地用户真删了 → 删除入口写 [Tomb.ORIGIN_LOCAL]；
 * - 云端真删了 → Graph delta 返回 `deleted` 项，引擎写 [Tomb.ORIGIN_REMOTE]。
 * 没有对应墓碑时，"某端缺失"一律按「新增」处理（上传/不删），宁可云端残留，绝不误删。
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
     * @param localTombs 本地删除证据：relPath → Tomb（origin=LOCAL）。**只有这里的路径才允许删云端**。
     * @param remoteTombs 云端删除证据：relPath → Tomb（origin=REMOTE）。**只有这里的路径才允许删本地**。
     */
    fun plan(
        local: Map<String, LocalFile>,
        remote: Map<String, RemoteFile>,
        baseline: Map<String, BaselineEntry>,
        conflictPreferLocal: (relPath: String, local: LocalFile, remote: RemoteFile) -> Boolean,
        localTombs: Map<String, Tomb> = emptyMap(),
        remoteTombs: Map<String, Tomb> = emptyMap()
    ): List<SyncPlanItem> {
        val result = mutableListOf<SyncPlanItem>()
        val allPaths = (local.keys + remote.keys + baseline.keys).toSortedSet()

        for (path in allPaths) {
            val l = local[path]
            val r = remote[path]
            val b = baseline[path]

            when {
                // 两端都在：靠 size/etag 判定，本来就是对的，删除无关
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
                    val remoteTomb = remoteTombs[path]
                    when {
                        b == null -> {
                            // 全新本地文件 → 上传
                            result.add(SyncPlanItem(path, SyncAction.UPLOAD, null, null, 0L, "新增本地→上传"))
                        }
                        remoteTomb == null -> {
                            // 基线里有、云端现在没有，但**没有任何删除证据**。
                            // 这可能只是云端还没索引到刚上传的文件（用户"建完立刻同步"的典型场景）。
                            // 绝不能删 → 按新增上传（安全失败）。
                            result.add(
                                SyncPlanItem(
                                    path, SyncAction.UPLOAD, null, null, 0L,
                                    "云端缺失但无删除证据→按新增上传"
                                )
                            )
                        }
                        // 有云端删除证据：再核对本地这份是否还是基线记录的那份。
                        // 不一致 = 扫描后被重新写过（典型：标签 id 复用，新标签占了旧路径）→ 上传，不删。
                        b.localSize != l.size || b.localMtime != l.mtime -> {
                            result.add(
                                SyncPlanItem(
                                    path, SyncAction.UPLOAD, null, null, 0L,
                                    "有云端删除证据但本地已是新内容→上传"
                                )
                            )
                        }
                        else -> {
                            result.add(
                                SyncPlanItem(
                                    path, SyncAction.DELETE_LOCAL, null, null, 0L,
                                    "云端已删（有证据）→删本地", l.size, l.mtime
                                )
                            )
                        }
                    }
                }

                // 仅云端有：本地没有
                l == null && r != null -> {
                    val localTomb = localTombs[path]
                    when {
                        b == null -> {
                            // 云端新文件 → 下载
                            result.add(SyncPlanItem(path, SyncAction.DOWNLOAD, r.id, r.etag, r.mtime, "云端新增→下载"))
                        }
                        // 有本地删除证据 → 再核对"云端这条是否就是用户删的那条"。
                        // 身份以基线的 remoteId 为准（墓碑里可能没有 id：删除入口拿不到云端 id）；
                        // 墓碑自带 id 时也接受，两处任一匹配即可。
                        localTomb != null &&
                            (b.remoteId == r.id || localTomb.remoteId == r.id) -> {
                            result.add(
                                SyncPlanItem(path, SyncAction.DELETE_REMOTE, r.id, r.etag, r.mtime, "本地已删（有证据）→删云端")
                            )
                        }
                        // 有本地删除证据但云端这条是新文件（同路径被重建）→ 下载把它拉回来
                        localTomb != null -> {
                            result.add(
                                SyncPlanItem(path, SyncAction.DOWNLOAD, r.id, r.etag, r.mtime, "本地删除证据与云端 id 不符→下载")
                            )
                        }
                        // 基线里有、本地没了，但没有删除证据（例如用户在系统文件管理器里直接删了，
                        // 或存储暂时不可读）。绝不能删云端 → 什么都不做，等下轮。
                        else -> Unit
                    }
                }
            }
        }
        return result
    }
}
