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
 */
object AllAlbumCover {
    /** 拼图最多 2×2 = 4 格（对齐 [com.example.yumoflatimagemanager.ui.components.AlbumCard] 的渲染）。 */
    const val MAX_TILES = 4

    /** 「所有」聚合相册的 id。 */
    const val ALL_ALBUM_ID = "all"

    /**
     * 取「所有」相册拼图的封面图（已排序，最多 4 张）。
     *
     * @param allImages 所有本地图片
     * @param allVideos 所有本地视频
     * @param allPrivateImages 所有私密图
     * @param savedSortConfig 用户在「所有」相册里设过的排序；null 时用 [defaultSortConfigFor] 兜底
     *                        （"所有" → 修改时间倒序）
     */
    fun tiles(
        allImages: List<ImageItem>,
        allVideos: List<ImageItem>,
        allPrivateImages: List<ImageItem>,
        savedSortConfig: SortConfig?,
    ): List<ImageItem> {
        val picked = MediaManager.sortImages(
            allImages + allVideos + allPrivateImages,
            savedSortConfig ?: defaultSortConfigFor(ALL_ALBUM_ID),
        ).take(MAX_TILES)
        // 实机验收锚点：debug 日志打出封面 4 张，agent 抓 `adb logcat -s AllAlbumCover` 即可自动判序。
        // Log.d 在 release 被 R8 -assumenosideeffects 删除，不影响正式包。
        Log.d("AllAlbumCover", "cover=[" + picked.joinToString(", ") { it.name ?: "?" } + "]")
        return picked
    }
}
