package com.example.yumoflatimagemanager.ui.components

import com.example.yumoflatimagemanager.data.ImageItem

/**
 * 缩略图"取图来源"策略：给定一张 [ImageItem]，决定用哪种方式拿到它的封面图。
 *
 * 存在理由（真机缺陷）：
 * - 首页「所有」拼图 4 格原先统一走 `PixelArtAsyncImage`（Coil）。选到**本地视频**时，Coil 没有
 *   视频解码器（项目未引入 coil-video）→ 解不出画面 → **透明空块**（"空气"）。
 * - 相册网格里**云端视频**格走 `VideoContent` 的 `MediaMetadataRetriever`，去解 `yumocloud://`
 *   合成 uri 必然失败 → 也是空白。
 *
 * 三态划分：
 * - [CLOUD_THUMB]：纯云端（图片或视频都一样）。由 Coil 的 `CloudImageFetcher` 走 Graph
 *   `/thumbnails` 取服务端缩略图——对图片和视频都能出图（视频给的是服务端海报帧）。
 * - [LOCAL_VIDEO_FRAME]：本机有文件的视频，用 `VideoThumbnailHelper` 抽首帧。
 * - [LOCAL_IMAGE]：普通本地图片，Coil 直接解码。
 *
 * 纯函数，便于单测与变异测试。
 */
enum class ThumbSource {
    CLOUD_THUMB,
    LOCAL_VIDEO_FRAME,
    LOCAL_IMAGE,
}

object MediaThumbPolicy {
    /**
     * 判定取图来源。
     *
     * **顺序敏感**：先判 [ImageItem.isCloudOnly]，再判 `isVideo`。云视频（isCloudOnly && isVideo）
     * 必须落 [CLOUD_THUMB] 而非 [LOCAL_VIDEO_FRAME]——本机没有文件，抽帧必失败。
     */
    fun of(image: ImageItem): ThumbSource = when {
        image.isCloudOnly -> ThumbSource.CLOUD_THUMB
        image.isVideo -> ThumbSource.LOCAL_VIDEO_FRAME
        else -> ThumbSource.LOCAL_IMAGE
    }
}
