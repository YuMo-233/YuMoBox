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

/** 供 UI 直接消费的忙态视图。 */
data class BusyUi(val busy: Boolean, val done: Int, val total: Int, val enabled: Boolean)

/** 相册的稳定身份键：已接入用 cloudDriveId，否则用名字（与相册卡片角标口径一致）。 */
fun albumKeyOf(album: Album): String = album.cloudDriveId ?: album.name

/**
 * 选中相册的接入忙态。
 * @param progress 正在接入的相册 key → 进度
 * @param selectedKeys 当前选中相册的 key 集合
 */
fun attachUiFor(progress: Map<String, AttachProgress>, selectedKeys: Collection<String>): BusyUi {
    val hits = selectedKeys.filter { it in progress }
    if (hits.isEmpty()) return BusyUi(busy = false, done = 0, total = 0, enabled = true)
    return BusyUi(
        busy = true,
        done = hits.sumOf { progress.getValue(it).done },
        total = hits.sumOf { progress.getValue(it).total },
        enabled = false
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
