package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.media.TimeMetadataUpdater

/**
 * 云图按需下载的**目标解析**（纯数据、不联网）。`remoteId` 就是下载句柄，文件名/相册名/时间线索
 * 从条目自身与本地缓存清单取——**绝不先列云端目录再按名字反查**。
 *
 * 为什么必须这么定（真机缺陷）：旧实现把 `ImageItem.albumId`（= 云端相册**名**，见
 * [MediaCloudScanner.toImageItem]）当路径段拼成 `{ROOT}/album/<名>`，重新列一遍目录，再在列出的
 * 子项里按 remoteId 找 dto；列失败或找不到就 `failCount++`——**整批每张都失败**，而 remoteId
 * 明明就在手上。名字→路径这一层翻译对任何偏差（云端改名未同步、名字含 URL 保留字符、目录不在
 * `album/` 顶层）都零容忍。固定到本机（[MediaCloudActions.pinAlbum]）与周期 reconcile
 * （[MediaSyncReconciler]）都直接吃缓存清单 + remoteId，所以同一批图在那边能成。
 */
object CloudDownloadPlan {

    /** 一张云图的下载计划。 */
    data class Target(
        val remoteId: String,
        /** 落点相册名（决定本地目录；缓存清单里的真名优先）。 */
        val albumName: String,
        /** 期望文件名。 */
        val fileName: String,
        val hint: TimeMetadataUpdater.CloudTimeHint
    )

    /**
     * 缓存清单 → 索引：remoteId → (所属相册名, 缓存条目)。
     * 一张图只属于一个相册；空白 remoteId 不入索引。
     */
    fun index(albums: Map<String, CachedCloudAlbum>): Map<String, Pair<String, CachedCloudImage>> {
        val out = HashMap<String, Pair<String, CachedCloudImage>>()
        albums.values.forEach { album ->
            album.images.forEach { img ->
                if (img.remoteId.isNotBlank()) out[img.remoteId] = album.name to img
            }
        }
        return out
    }

    /**
     * 解析下载计划。
     * @param remoteId 权威下载句柄（调用方已保证非空）
     * @param cached [index] 里同 id 的条目，可为 null；有则用它的文件名/相册名/可信拍摄时间
     */
    fun of(item: ImageItem, remoteId: String, cached: Pair<String, CachedCloudImage>?): Target {
        val img = cached?.second
        val albumName = cached?.first?.takeIf { it.isNotBlank() } ?: item.albumId
        val fileName = img?.name?.takeIf { it.isNotBlank() } ?: item.name?.takeIf { it.isNotBlank() }
            ?: "cloud_$remoteId"
        val hint = if (img != null) CloudMediaDownloadCore.hintOf(img)
        else CloudMediaDownloadCore.hintOf(item)
        return Target(remoteId, albumName, fileName, hint)
    }
}
