package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.Album

/**
 * 忙态（接入/下载进行中）的**按目标隔离**纯逻辑。
 *
 * **存在理由（真机实测缺陷）**：忙态此前是全局单值 `(已处理, 总数)`，UI 只判「非空 → 本页在忙」。
 * 结果给甲相册接入时，选中的**任何一个**相册（甚至无关的云相册）的「接入云端」按钮都变灰并显示甲的
 * 进度；下载同理（给 DL2 下载时，xp 的「下载」按钮显示「下载中 16/20」且不可点）。
 *
 * 这里把「忙不忙」收敛为**选中项与进行中目标求交集**：无交集即不忙、按钮可点、不显示进度。
 * 纯函数，便于单测与变异测试。
 */

/** 单个相册的接入进度。 */
data class AttachProgress(val done: Int, val total: Int)

/** 一批下载（一次用户点击产生的目标集合）的进度。 */
data class DownloadBatch(val targets: Set<String>, val done: Int, val total: Int)

/**
 * 供 UI 直接消费的忙态视图。
 * @param cancelMode 忙态按钮点下去是"取消"而非"再次发起"（接入中=可取消）。
 */
data class BusyUi(
    val busy: Boolean,
    val done: Int,
    val total: Int,
    val enabled: Boolean,
    val cancelMode: Boolean = false
)

/**
 * 相册的稳定身份键。**统一用相册名**：接入进度表、意图键（PINNED/RELEASED）都以相册名为 key。
 * 此前用 `cloudDriveId ?: name`，已吸收 driveId 的相册与进度表的 key 对不上 → 接入中按钮显示不出进度
 * （真机缺陷）。角标/下载忙态不依赖此函数（下载用 remoteId 集合）。
 */
fun albumKeyOf(album: Album): String = album.name

/**
 * 该相册**能否接入云端**（纯函数，UI 与编排共用）：
 * - 主要相册（所有/视频）不可接入；
 * - 纯云相册（本机无本地目录）不可接入——它已经在云端了；
 * - 系统虚拟相册（相机/截图/录屏）不可接入（阶段二 P0 规格：按目录名收口）。
 *
 * 存在理由：此前"接入云端"按钮对主相册也亮着，点了才弹提示（真机反馈：应该直接变灰）。
 */
fun isAttachable(album: Album): Boolean =
    album.type != com.example.yumoflatimagemanager.data.AlbumType.MAIN &&
        !album.isCloudOnly &&
        !com.example.yumoflatimagemanager.media.AlbumProjection.isSystemVirtualAlbum(album.name)

/**
 * 选中相册集合中**至少有一个**可接入 → 接入按钮可点。
 * 空集返回 false（没有可接入对象）。
 * 多选时混入主相册不阻挡：只要有自定义相册能接入即可点（真机确认口径）。
 */
fun hasAttachable(albums: Collection<Album>): Boolean = albums.any { isAttachable(it) }

/**
 * 选中相册的接入忙态。
 * @param progress 正在接入的相册 key → 进度
 * @param selectedKeys 当前选中相册的 key 集合
 *
 * **接入中按钮可点**（enabled=true, cancelMode=true）：点它就是"取消接入 X/Y"，用于打断上传。
 */
fun attachUiFor(progress: Map<String, AttachProgress>, selectedKeys: Collection<String>): BusyUi {
    val hits = selectedKeys.filter { it in progress }
    if (hits.isEmpty()) return BusyUi(busy = false, done = 0, total = 0, enabled = true)
    return BusyUi(
        busy = true,
        done = hits.sumOf { progress.getValue(it).done },
        total = hits.sumOf { progress.getValue(it).total },
        enabled = true,
        cancelMode = true
    )
}

/**
 * 选中相册的"未完成接入"视图（用于按钮显示"继续接入 X/Y"）。
 * @return null = 选中相册没有未完成接入
 */
fun pendingAttachUiFor(
    pending: Map<String, com.example.yumoflatimagemanager.data.PendingAttach>,
    selectedNames: Collection<String>
): BusyUi? {
    val hits = selectedNames.mapNotNull { pending[it] }
    if (hits.isEmpty()) return null
    return BusyUi(
        busy = false,
        done = hits.sumOf { it.done },
        total = hits.sumOf { it.total },
        enabled = true,
        cancelMode = false
    )
}

/**
 * 选中图片的下载忙态。
 * @param batches 进行中的下载批次
 * @param selectedRemoteIds 当前选中图片的 remoteId 集合
 *
 * enabled 语义：只要**还有未在下载的选中项**就可点（允许对新目标追加下载）；全部选中项都在下载
 * 中时禁用（重复点击无意义）。
 */
fun downloadUiFor(batches: List<DownloadBatch>, selectedRemoteIds: Collection<String>): BusyUi {
    if (selectedRemoteIds.isEmpty()) return BusyUi(busy = false, done = 0, total = 0, enabled = true)
    val inFlight = batches.flatMapTo(HashSet()) { it.targets }
    val selectedInFlight = selectedRemoteIds.filter { it in inFlight }
    if (selectedInFlight.isEmpty()) return BusyUi(busy = false, done = 0, total = 0, enabled = true)

    val relevant = batches.filter { b -> b.targets.any { it in selectedRemoteIds } }
    return BusyUi(
        busy = true,
        done = relevant.sumOf { it.done },
        total = relevant.sumOf { it.total },
        // 全部选中项都在下载中 → 禁用；仍有新目标可选 → 允许追加
        enabled = selectedInFlight.size < selectedRemoteIds.size
    )
}

/** 从下载批次派生「正在下载的 remoteId 集合」（供图片角标精确命中）。 */
fun downloadingIdsOf(batches: List<DownloadBatch>): Set<String> =
    if (batches.isEmpty()) emptySet() else batches.flatMapTo(HashSet()) { it.targets }

/** 过滤出可接受的新下载目标（剔除已在下下载中的，避免同一目标重复排队）。 */
fun freshDownloadTargets(remoteIds: Collection<String>, inFlight: Set<String>): List<String> =
    remoteIds.filter { it !in inFlight }
