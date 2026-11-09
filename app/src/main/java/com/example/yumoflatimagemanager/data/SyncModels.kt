package com.example.yumoflatimagemanager.data

import com.squareup.moshi.JsonClass

/**
 * 配置文件双向同步的持久化模型（阶段 1）。
 *
 * 与 [CloudSyncConfig]（单向上传的断点续传进度）不同，这里是"三方比对"的基线：
 * 记录**上一次同步完成时**每个文件在本地与云端的双方状态。下一轮同步拿
 * 「本地现状」「云端现状」「基线」三方比对，判定每个文件该上传、下载、还是冲突。
 *
 * 为什么不需要"删除墓碑"：本方案用**全量枚举**（每次列全云端、扫全本地）而非 Graph delta，
 * 删除天然靠"基线里有、某一端没了"检出并传播，无需墓碑记录。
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
    var baseline: MutableMap<String, BaselineEntry> = mutableMapOf()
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
 */
data class SyncPlanItem(
    val relPath: String,
    val action: SyncAction,
    val remoteId: String? = null,
    val remoteEtag: String? = null,
    val remoteMtime: Long = 0L,
    val note: String = ""
)
