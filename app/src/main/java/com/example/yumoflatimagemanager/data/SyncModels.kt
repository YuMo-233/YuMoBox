package com.example.yumoflatimagemanager.data

import com.squareup.moshi.JsonClass

/**
 * 配置文件双向同步的持久化模型（阶段 1）。
 *
 * 与 [CloudSyncConfig]（单向上传的断点续传进度）不同，这里是"三方比对"的基线：
 * 记录**上一次同步完成时**每个文件在本地与云端的双方状态。下一轮同步拿
 * 「本地现状」「云端现状」「基线」三方比对，判定每个文件该上传、下载、还是冲突。
 *
 * **删除需要墓碑（ADR 0044，修正早期取舍）**：早期版本认为"全量枚举即可靠某端缺失检出删除，
 * 无需墓碑"。这是错的——"某端没有"既可能是被删，也可能只是还没索引到，或路径被新文件复用。
 * 删除证据改由 [com.example.yumoflatimagemanager.data.DeleteJournal] 独立记录（本地删除入口写
 * LOCAL、Graph delta 的 `deleted` 项写 REMOTE），本文件的基线只负责"内容是否变过"。
 *
 * 持久化到 `config/sync_state.json`。**该文件绝不上传**（见 UploadTargets 的 config 排除）。
 */

/**
 * 一条基线记录：上次同步后某文件的两端状态。
 *
 * @param localSize 上次同步后本地文件大小
 * @param localMtime 上次同步后本地文件修改时间（毫秒）
 * @param remoteEtag 上次同步后云端 eTag（用于发现"云端是否变了"）
 * @param remoteId 云端 item id（同步按 id 跟踪，而非路径——路径会因重命名失效）
 */
@JsonClass(generateAdapter = true)
data class BaselineEntry(
    var localSize: Long = 0,
    var localMtime: Long = 0,
    var remoteEtag: String = "",
    var remoteId: String = ""
)

/** 同步状态文件。 */
@JsonClass(generateAdapter = true)
data class SyncStateFile(
    /** 上次同步完成时间（毫秒）。 */
    var lastRunAt: Long = 0,
    /** 相对路径（如 "config/tag.json"）→ 基线记录。 */
    var baseline: MutableMap<String, BaselineEntry> = mutableMapOf(),
    /**
     * 各同步子目录的 delta 续链：`dirName → @odata.deltaLink`（ADR 0044）。
     *
     * 首轮没有链 → 全量列举并落链；之后带链只取变更。链过期（410/404）时由引擎清掉该键、
     * 回退全量——回退那一轮拿不到删除事件，因此不产生任何 REMOTE 墓碑，是安全的降级。
     */
    var deltaLinks: MutableMap<String, String> = mutableMapOf()
)

/** 本地某文件的现状。 */
data class LocalFile(val size: Long, val mtime: Long)

/** 云端某文件的现状。 */
data class RemoteFile(val id: String, val etag: String, val size: Long, val mtime: Long)

/** 一个待同步条目的最终动作。 */
enum class SyncAction { UPLOAD, DOWNLOAD, DELETE_LOCAL, DELETE_REMOTE }

/**
 * 三方比对得出的一个计划项。
 *
 * @param relPath 同步根下的相对路径（如 "config/tag.json"）
 * @param action 该条目要执行的动作
 * @param remoteId 云端 id（删除/下载需要）
 * @param remoteEtag 云端当前 eTag（上传做 If-Match 用；null 表示云端原本没有）
 * @param remoteMtime 云端 lastModifiedDateTime（毫秒）；下载后用它设本地 mtime，使两端可比
 * @param note 人类可读的判定说明（日志/调试用）
 * @param localSize 规划时的本地文件大小快照；`DELETE_LOCAL` 执行前用它复核，
 *   防"规划→执行"之间文件被改写（ADR 0044）。
 * @param localMtime 规划时的本地文件修改时间快照，用途同上。
 */
data class SyncPlanItem(
    val relPath: String,
    val action: SyncAction,
    val remoteId: String? = null,
    val remoteEtag: String? = null,
    val remoteMtime: Long = 0L,
    val note: String = "",
    val localSize: Long = -1L,
    val localMtime: Long = -1L
)
