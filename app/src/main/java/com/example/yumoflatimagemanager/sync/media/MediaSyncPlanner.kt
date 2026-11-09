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
    }

    /**
     * @param local 本地图片：文件名 → 拍摄时间（毫秒）。文件名须与云端一致才能配对。
     * @param remote 云端图片：文件名 → 缓存条目。
     * @param albumReleased 该相册是否被本机标记为 RELEASED（本地释放过）。
     * @param autoDownloadCloudOnly 云端独有的图是否自动下拉（固定=是，否则=否）。
     */
    fun plan(
        local: Map<String, Long>,
        remote: Map<String, CachedCloudImage>,
        albumReleased: Boolean,
        autoDownloadCloudOnly: Boolean
    ): List<Plan> {
        val result = mutableListOf<Plan>()
        val allNames = (local.keys + remote.keys).toSortedSet()

        for (name in allNames) {
            val l = local[name]
            val r = remote[name]

            when {
                l != null && r == null -> {
                    // 仅本地有：新图 → 上传（无论是否 released，新图都应上云）
                    result.add(Plan.Upload(name, l))
                }

                l == null && r != null -> {
                    // 仅云端有：本地缺失。若相册被释放则视为"已释放"，不回拉；
                    // 否则仅在"固定/自动下载"时下拉，避免把未固定的云图都拉下来占空间。
                    if (!albumReleased && autoDownloadCloudOnly) {
                        result.add(Plan.Download(name, r.remoteId, r.captureMillis))
                    }
                }

                l != null && r != null -> {
                    // 两边都有：比时间，新者赢。相等则什么都不做（视为已同步）。
                    when {
                        l > r.captureMillis -> result.add(Plan.Upload(name, l))
                        r.captureMillis > l -> result.add(Plan.Download(name, r.remoteId, r.captureMillis))
                        else -> Unit
                    }
                }
            }
        }
        return result
    }
}
