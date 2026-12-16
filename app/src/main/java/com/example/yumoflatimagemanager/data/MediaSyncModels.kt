package com.example.yumoflatimagemanager.data

import com.squareup.moshi.JsonClass

/**
 * 云媒体的本地缓存与状态（阶段二，仅图片）。
 *
 * 目的：避免每次进主页都重新拉 Graph（列 `album/` 目录 + 每图缩略图元数据）。缓存"云端目录树
 * 与每图基准信息"，进页面先用缓存秒开，再后台刷新。
 *
 * 两份文件，都必须**永不上传**（不在 UploadTargets 的 CONFIG_SYNC_WHITELIST 内）：
 * - `media_sync_state.json`：云端目录/图片清单缓存（本 [MediaSyncStateFile]）。
 * - `media_sync.json`：用户可见的媒体同步开关（[CloudMediaSyncConfig]）。
 *
 * `localCloudState` 是**每设备独立**的本地意图标记（固定/释放），绝不能跨设备传播——
 * 否则 A 设备"释放空间"会被 B 设备理解成"云端被删"。因此它只存本地、只进本文件。
 */

/** 云端一张图片的缓存条目。 */
@JsonClass(generateAdapter = true)
data class CachedCloudImage(
    /** Graph driveItem id（云图身份，不可变）。 */
    var remoteId: String = "",
    var name: String = "",
    var size: Long = 0,
    var eTag: String = "",
    /**
     * 基准时间（毫秒）——即照片的"拍摄时间"，取自云端 `fileSystemInfo.createdDateTime`
     * （上传时写入，见 ADR 0031）。用于网格排序与下载后保序写回。
     * 缺失（上传时未写）时回退到 `lastModifiedDateTime`。
     */
    var captureMillis: Long = 0,
    /**
     * `captureMillis` 是否**可信**（真来自 `createdDateTime`）。
     *
     * true = 云端确实记着拍摄时间；false = 命中的是 `lastModifiedDateTime`（OneDrive 上传时刻），
     * 只是"占位排序值"，**绝不可拿去覆盖下载文件的 EXIF**，否则就把上传时间写成了拍摄时间
     * （真机 bug：下载后日期变上传时间）。默认 false（保守，旧缓存不会被误信）。
     */
    var captureTrusted: Boolean = false,
    /**
     * 云端 `lastModifiedDateTime` 的毫秒值——即照片的"修改时间"，上传时由本机回写（=本地真实 mtime）。
     * 下载回本地时用它作 mtime 目标（最保真）；0 = 旧缓存/未回写，交给下载收尾逻辑兜底。
     *
     * 非空 + 默认 0：Moshi codegen 适配器对 JSON 里缺失的字段应用 Kotlin 默认值（ADR 0009），
     * 旧缓存读出来是 0，不会炸。**必须放在构造器里**（类体属性不被 codegen 序列化）。
     */
    var lastModifiedMillis: Long = 0
) {
    /** 是否视频（按 MIME 判定，mimeType 以 video/ 开头）。P3 起云端视频可在线流播。 */
    var isVideo: Boolean = false
}

/** 云端一个相册（`{ROOT}/album/<名>/`）的缓存条目。 */
@JsonClass(generateAdapter = true)
data class CachedCloudAlbum(
    /** 云端目录的 Graph driveItem id（云相册身份，不可变；改名不变）。 */
    var cloudDriveId: String = "",
    var name: String = "",
    var childCount: Int = 0,
    var images: MutableList<CachedCloudImage> = mutableListOf()
)

/**
 * 媒体同步状态文件的**外层**（持久化到 `media_sync_state.json`）：按账号分片存储。
 *
 * 为什么分片（审查 P0-9）：切 Microsoft 账号后，若沿用旧 deltaLink/缓存相册，会把 A 账号的云相册
 * 显示给 B，并把 B 的本地图按 A 的相册名上传。按 `homeAccountId` 分片后，各账号只读自己的那片，
 * **结构上不可能串号**，也为未来「多账号号池」铺好地基。
 */
@JsonClass(generateAdapter = true)
data class MediaSyncStateRoot(
    /** 最近一次活动账号的 homeAccountId（登出不清；用于离线展示回退）。 */
    var currentAccountId: String? = null,
    /** homeAccountId → 该账号的整份同步状态。 */
    var accounts: MutableMap<String, MediaSyncStateFile> = mutableMapOf()
)

/** 媒体同步缓存的整体结构（某个账号的**一份**状态；存进 [MediaSyncStateRoot.accounts] 的某片）。 */
@JsonClass(generateAdapter = true)
data class MediaSyncStateFile(
    /** 上次刷新云端清单的时间（毫秒）。 */
    var lastCloudScanAt: Long = 0,
    /** 云端相册 id → 缓存。 */
    var albums: MutableMap<String, CachedCloudAlbum> = mutableMapOf(),
    /**
     * 本机对某相册/图片的意图标记（"固定"/"释放"）。**每设备独立、绝不上传**。
     * key = cloudDriveId（相册级）或 remoteId（图片级），value = 标记字符串。
     */
    var localCloudState: MutableMap<String, String> = mutableMapOf(),
    /**
     * 已按需下载到本机的云图 id 集合。刷新云清单时跳过它们，避免与本地文件重复出现。
     * 也是"这个 cloudId 已经落地"的判据（P2 上传去重可复用）。
     */
    var downloadedIds: MutableSet<String> = mutableSetOf(),
    /**
     * remoteId → 本机下载落点（MediaStore uri 或 file:// 路径）。
     *
     * 用途：**过滤启动时的 cloudId 补登记**。`downloadedIds` 只存 id、不存落点，刷新后本地
     * [com.example.yumoflatimagemanager.data.ImageItem] 的 remoteId 为空，无从补登；此表让"已知对应"
     * 真正可用（仅一一对应，不按名/大小猜）。与 [downloadedIds] 同步维护。
     */
    var downloadedLocations: MutableMap<String, String> = mutableMapOf(),
    /**
     * Graph delta 续链（`@odata.deltaLink`）。首轮全量后落此值；后续刷新带上它只拿变更。
     * 410（过期）时清空并回退首轮全量。**每设备独立**（与账号在同一设备上的同步状态绑定）。
     */
    var deltaLink: String? = null,
    /**
     * 待处理的云端目录改名：driveId → 旧名。delta 发现同 id 换名时落此值，
     * reconcile 下一轮让本地目录跟随改名后清除（审查 P0-6）。空 map 表示无挂起改名。
     */
    var pendingRenames: MutableMap<String, String> = mutableMapOf(),
    /**
     * 未完成的接入进度：相册名 → 进度。**存在理由（真机 bug）**：接入原本全程只在内存里跑，
     * 传一半被杀进程后没有任何痕迹，重启时"云端有同名目录"就被判为"已接入成功"，
     * 既不续传也看不出没传完。落盘后 UI 能显示"继续接入 X/Y"，且 reconcile 会跳过这些相册
     * （用户决策：被杀等同取消，不自动续传）。每设备 + 每账号，与 [localCloudState] 同性质，不入上传白名单。
     */
    var pendingAttach: MutableMap<String, PendingAttach> = mutableMapOf(),
    /**
     * 媒体删除墓碑：本机**明确删除过**的媒体（key = `"相册名/文件名"`，见
     * [com.example.yumoflatimagemanager.sync.media.MediaDeletionTomb]），value = 删除时刻毫秒。
     *
     * 存在理由（真机缺陷"删了又回来"）：删除=两端都删，但若云端那步没删成/还没同步，
     * 下轮 reconcile 看到"本地无、云端有"就当"云端独有"**又下载回来**；`applyCached` 也会把
     * 内存云占位重新显示。墓碑是"有人明确说删了"的**证据**，据此**绝不回拉**（消除危险动作，
     * 而非"删完再补清账"）。每设备独立、不入上传白名单，TTL 到期自动清理。
     */
    var deletedMedia: MutableMap<String, Long> = mutableMapOf()
)

/**
 * 一个相册的接入进度（持久化）。
 *
 * phase 只有两种：UPLOADING（正在传，进程内有效）/ PAUSED（未完成，等用户继续）。
 * 完成的相册直接从 map 里删除，不留 DONE 态。进程被杀遗留的 UPLOADING 在启动时归一为 PAUSED。
 */
@JsonClass(generateAdapter = true)
data class PendingAttach(
    var phase: String = PHASE_PAUSED,
    /** 相册总张数。 */
    var total: Int = 0,
    /** 已处理张数（含上传成功与"云端已有→跳过"）。 */
    var done: Int = 0,
    var updatedAt: Long = 0
) {
    companion object {
        const val PHASE_UPLOADING = "UPLOADING"
        const val PHASE_PAUSED = "PAUSED"
    }
}

/** 媒体同步的开关配置（持久化到 `media_sync.json`，不进上传白名单）。 */
@JsonClass(generateAdapter = true)
data class CloudMediaSyncConfig(
    /** 是否启用云媒体同步（拉取云端相册清单/缩略图）。 */
    var enabled: Boolean = true,
    /** 仅 Wi-Fi 下同步（预算/流量友好）。 */
    var wifiOnly: Boolean = true,
    /** 是否自动上传本机相册（P2 起生效）。 */
    var autoUpload: Boolean = false,
    /** 是否自动下载"云端独有的图"（默认关；固定到本机的相册不受此限制）。 */
    var autoDownloadCloudOnly: Boolean = false
)
