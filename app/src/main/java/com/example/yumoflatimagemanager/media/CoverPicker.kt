package com.example.yumoflatimagemanager.media

import android.net.Uri
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortConfig

/**
 * 单图封面（相册卡 / 标签卡）的**选取规则**：排序后优先取第一张非视频图，全视频则取第一张。
 *
 * 存在理由：这条规则此前在 [MediaCoverHelper.getBestCoverFromMediaList] 与
 * [com.example.yumoflatimagemanager.feature.tag.manager.TagCoverManager.getFirstMediaUriForTag]
 * 各写了一遍——同一语义两处维护、容易改一处漏一处。抽成纯函数作为单一事实源。
 *
 * **只统一"选取"，不统一"候选集构建"**：候选集（哪些图算这张卡的成员）两者的来源完全不同
 * （相册是整册媒体，标签是按地址匹配标签档案），且标签侧若改走 FilterEngine 全量三段式过滤会
 * 命中"逐卡重过滤"的性能地雷（见记忆 标签过滤性能）。故候选集仍各管各的。
 *
 * 与 [AllAlbumCover.tiles]（取前 4 张、含视频）不同：那是多格拼图，本函数是单图封面。
 */
object CoverPicker {

    /**
     * 已排序列表 → 封面条目。
     *
     * 优先非视频（图片解码快、无需抽帧）；全是视频时退回第一张（调用方再决定抽帧/占位）。
     * 空列表返回 null。
     */
    fun pickFirstImage(sorted: List<ImageItem>): ImageItem? {
        for (item in sorted) {
            if (!item.isVideo) return item
        }
        return sorted.firstOrNull()
    }

    /**
     * 已排序列表 → 封面 uri（[pickFirstImage] 的 uri 便捷版）。
     * 空列表返回 null。
     */
    fun pickFirstFromSorted(sorted: List<ImageItem>): Uri? = pickFirstImage(sorted)?.uri

    /**
     * 候选列表（未排序）→ 排序后 → 封面 uri。
     * @param sortConfig 为 null 时保持原顺序（与 [MediaCoverHelper] 旧行为一致）
     */
    fun pickFirstCover(mediaItems: List<ImageItem>, sortConfig: SortConfig?): Uri? {
        val sorted = if (sortConfig != null) MediaManager.sortImages(mediaItems, sortConfig) else mediaItems
        return pickFirstFromSorted(sorted)
    }

    /**
     * 候选列表（未排序）→ 按 [sortConfig] 排序 → 封面**条目**（非 uri）。
     *
     * 供相册卡把封面交给 [com.example.yumoflatimagemanager.ui.components.MediaThumb] 渲染用——
     * 视频需要"条目"才能走抽帧（只给 uri 的话调用方分不清图/视频，抽帧失败就黑屏）。
     * 与 [pickFirstCover] 同一套排序 + 同一条"优先非视频、全视频退首张"规则。
     */
    fun pickFirstItem(mediaItems: List<ImageItem>, sortConfig: SortConfig?): ImageItem? {
        val sorted = if (sortConfig != null) MediaManager.sortImages(mediaItems, sortConfig) else mediaItems
        return pickFirstImage(sorted)
    }
}
