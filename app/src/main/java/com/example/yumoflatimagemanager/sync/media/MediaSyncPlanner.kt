package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.CachedCloudImage

/**
 * 自动双向 reconcile 的纯逻辑（阶段二 P3a）。
 *
 * 按**文件名**（相册内唯一）对比"本地现状"与"云端现状"，产出每张图要做什么：
 * - 只在本地有 → 上传；
 * - 只在云端有 → 下拉（但受意图层约束：RELEASED 的相册/图片**不自动回拉**，避免"刚释放又下回来"）；
 * - 两边都有但时间不同 → **时间新者赢**（captureMillis 大的一方覆盖另一方）。
 *
 * **意图层（核心安全约束）**：RELEASED 表示本机主动释放了本地文件、云端保留。此时：
 * - 只有本地、云端没有 → 仍然上传（新图应同步）；
 * - 只有云端、本地没有 → **不自动下载**（这是释放的结果，不是缺失）；
 * - 两边都有 → 正常时间比对。
 *
 * 纯函数、无 IO，便于把每条分支锁死在单测里。只做图片（P0 约定）。
 */
object MediaSyncPlanner {

    /** 一条待执行的媒体同步动作。 */
    sealed class Plan {
        /** 上传本地文件到云端（本地新图，或冲突且本地较新）。 */
        data class Upload(val name: String, val localCaptureMillis: Long) : Plan()
        /** 从云端下拉（云端新图，或冲突且云端较新）。 */
        data class Download(val name: String, val remoteId: String, val remoteCaptureMillis: Long) : Plan()
        /** 需要删除云端（本地删了、且不是释放意图；当前只在显式删除时走，不在此自动删）。 */
        data class DeleteRemote(val name: String, val remoteId: String) : Plan()
        /**
         * 删除本地副本（云端已无该图——外部删除，本地跟随）。**云端为准**语义，
         * 只在云端清单权威时产出（审查 P0-5）。
         */
        data class DeleteLocal(val name: String, val remoteId: String) : Plan()
    }

    /**
     * @param local 本地图片：文件名 → 拍摄时间（毫秒）。文件名须与云端一致才能配对。
     * @param remote 云端图片：文件名 → 缓存条目。
     * @param albumReleased 该相册是否被本机标记为 RELEASED（本地释放过）。
     * @param autoDownloadCloudOnly 云端独有的图是否自动下拉（固定=是，否则=否）。
     * @param localRemoteIds 本地文件名 → 该文件**已上云**的 remoteId（来自落点表）。
     *        用于区分"本地新增图（该上传）"与"云端被外部删了（该删本地）"。
     * @param remoteAuthoritative 本轮云端清单是否权威（刷新成功且未回退失败）。
     *        false 时禁用 [Plan.DeleteLocal]，避免一次失败的 delta 误删本地图。
     */
    fun plan(
        local: Map<String, Long>,
        remote: Map<String, CachedCloudImage>,
        albumReleased: Boolean,
        autoDownloadCloudOnly: Boolean,
        localRemoteIds: Map<String, String> = emptyMap(),
        remoteAuthoritative: Boolean = false,
        /**
         * 本地磁盘上确实存在的文件名集合（含私密 `.名` 目录、刚下载未被 MediaStore 索引的图）。
         * 只为解决"MediaStore 快照看不到本地文件 → 误判仅云端有 → 重复下载覆盖本地"。
         * 仅用于**抑制下载**，不参与上传判定（否则会把同一张图重复上传）。
         */
        localOnDiskNames: Set<String> = emptySet(),
        /**
         * 本机**明确删除过**的文件名（删除墓碑，见
         * [com.example.yumoflatimagemanager.sync.media.MediaDeletionTomb]）。
         * "仅云端有"但命中墓碑 → **绝不下载**：这是用户删的，不是"云端独有该补回"
         * （真机缺陷"删了又回来"的根治手段）。
         */
        tombstonedNames: Set<String> = emptySet()
    ): List<Plan> {
        val result = mutableListOf<Plan>()
        val allNames = (local.keys + remote.keys).toSortedSet()

        for (name in allNames) {
            val l = local[name]
            val r = remote[name]
            // 磁盘上有真身即视为"本地已有"，即便 MediaStore 快照还没收录。
            val onDisk = name in localOnDiskNames

            when {
                l != null && r == null -> {
                    // 仅本地有：两种含义——
                    // ① 该文件曾上云（有 remoteId）而云端现在没有 → 被外部删除，本地跟随删（云端为准）；
                    // ② 真·本地新增图 → 上传。
                    val knownRemoteId = localRemoteIds[name]
                    when {
                        knownRemoteId == null -> result.add(Plan.Upload(name, l)) // 真·新增图
                        remoteAuthoritative -> result.add(Plan.DeleteLocal(name, knownRemoteId)) // 外部删除→本地跟随
                        // 曾上云但清单不权威（刷新失败/降级）：不删也不重传（重传会覆盖/重复），保留待下轮。
                        else -> Unit
                    }
                }

                l == null && r != null -> {
                    // 仅云端有：**磁盘上其实也有 → 不下载**（MediaStore 没收录但文件在，绝不能覆盖）。
                    // **命中删除墓碑 → 不下载**（这是用户删的，云端那份迟早也会没/已被删，绝不回拉）。
                    // 若相册被释放则视为"已释放"，不回拉；否则仅在"固定/自动下载"时下拉。
                    if (!onDisk && !albumReleased && autoDownloadCloudOnly && name !in tombstonedNames) {
                        result.add(Plan.Download(name, r.remoteId, r.captureMillis))
                    }
                }

                l != null && r != null -> {
                    // 两边都有：**本地优先，绝不下拉覆盖**（真机 bug：云端时间常是错误的上传时间，
                    // 按"时间新者赢"会把本地好图覆盖成云端旧版）。只在本地更新时上传。
                    if (l > r.captureMillis) result.add(Plan.Upload(name, l))
                    else Unit
                }
            }
        }
        return result
    }
}
