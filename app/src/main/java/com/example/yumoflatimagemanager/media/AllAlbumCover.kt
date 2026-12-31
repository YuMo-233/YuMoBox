package com.example.yumoflatimagemanager.media

import android.util.Log
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.defaultSortConfigFor

/**
 * 「所有」聚合相册的**拼图封面**取图规则。
 *
 * 存在理由（真机缺陷）：封面原先是 `(allImages + allVideos + allPrivateImages).take(4)`——
 * 三个列表是 MediaStore 原始扫描序（"添加时间倒序"，且图片段整体排在视频段前、私密图整段垫底），
 * 与点进相册后网格用的 `sortImages` 排序**不同源**：用户在「所有」相册里改了排序，网格跟着变、
 * 封面却纹丝不动。
 *
 * 修法：封面与网格**同源**——用同一份排序配置（`sortConfigs["all"] ?: defaultSortConfigFor("all")`）
 * 先排序再取前 [MAX_TILES] 张。纯函数，便于单测/变异测试。
 *
 * 云图（阶段二 T2）也要进封面候选：此前 `tiles` 只吃本地三表，云端图片在独立的 `allCloudImages`
 * 里，纯云/云图多的用户封面永远出不来云照片（"跳过"）。而网格的 all 分支本来就含云图——两处
 * 取图逻辑不一致。现统一走 [mergeCandidates]，封面与网格同源。
 */
object AllAlbumCover {
    /** 拼图最多 2×2 = 4 格（对齐 [com.example.yumoflatimagemanager.ui.components.AlbumCard] 的渲染）。 */
    const val MAX_TILES = 4

    /** 「所有」聚合相册的 id。 */
    const val ALL_ALBUM_ID = "all"

    /**
     * 合并「所有」相册的候选媒体。下载过渡期仅屏蔽同一绑定册内与本机匹配的占位。
     *
     * **封面与网格共用此函数**，保证两处候选集一致（消除"封面不含云图 / 网格含云图"的双数据源）。
     *
     * 拼接顺序固定为 图 → 视频 → 私密 → 云：RANDOM 排序的洗牌基于此顺序，换序会让既有随机封面
     * 结果漂移。这个去重只影响展示，不能用于删除或释放文件。
     */
    fun mergeCandidates(
        allImages: List<ImageItem>,
        allVideos: List<ImageItem>,
        allPrivateImages: List<ImageItem>,
        allCloudImages: List<ImageItem>,
    ): List<ImageItem> {
        val locals = allImages + allVideos + allPrivateImages
        if (locals.isEmpty() || allCloudImages.isEmpty()) return locals + allCloudImages
        val localKeys = locals.mapNotNullTo(hashSetOf()) { item ->
            item.name?.let { Triple(item.albumId, it, item.size) }
        }
        return locals + allCloudImages.filterNot { item ->
            item.name?.let { Triple(item.albumId, it, item.size) in localKeys } == true
        }
    }

    /**
     * 取「所有」相册拼图的封面图（已排序，最多 4 张）。
     *
     * @param allImages 所有本地图片
     * @param allVideos 所有本地视频
     * @param allPrivateImages 所有私密图
     * @param allCloudImages 所有云图（未下载，纯云态）；与网格同源，纳入候选
     * @param savedSortConfig 用户在「所有」相册里设过的排序；null 时用 [defaultSortConfigFor] 兜底
     *                        （"所有" → 修改时间倒序）
     */
    fun tiles(
        allImages: List<ImageItem>,
        allVideos: List<ImageItem>,
        allPrivateImages: List<ImageItem>,
        allCloudImages: List<ImageItem>,
        savedSortConfig: SortConfig?,
    ): List<ImageItem> {
        val picked = MediaManager.sortImages(
            mergeCandidates(allImages, allVideos, allPrivateImages, allCloudImages),
            savedSortConfig ?: defaultSortConfigFor(ALL_ALBUM_ID),
        ).take(MAX_TILES)
        // 实机验收锚点：debug 日志打出封面 4 张，agent 抓 `adb logcat -s AllAlbumCover` 即可自动判序。
        // Log.d 在 release 被 R8 -assumenosideeffects 删除，不影响正式包。
        Log.d("AllAlbumCover", "cover=[" + picked.joinToString(", ") { it.name ?: "?" } + "]")
        return picked
    }
}
