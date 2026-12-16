package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.ImageItem

/**
 * 媒体删除墓碑的**纯逻辑**（key 生成与查询）。持久化承载在
 * [com.example.yumoflatimagemanager.data.MediaSyncStateFile.deletedMedia]（key → 删除时刻）。
 *
 * 为什么需要（真机缺陷"删了又回来"）：删除 = 两端都删，但云端那步可能失败/还没同步。
 * 下轮 reconcile 只看"本地无、云端有"就判云端独有 → 又下载回来；云占位也会从缓存重新显示。
 * 墓碑是"本机明确删过"的证据，据此**绝不回拉**——不是"删完补清账"的兜底，而是让危险动作消失。
 *
 * 纯函数（key 生成、TTL 清理、是否被墓碑拦截），便于单测与变异测试。
 */
object MediaDeletionTomb {

    /** 墓碑存活 7 天：足够覆盖各种同步延迟，又不会无限增长。 */
    const val DEFAULT_TTL_MS = 7L * 24 * 60 * 60 * 1000

    /** 墓碑 key：`相册名/文件名`。文件名空则不可作墓碑（无法稳定标识），返回 null。 */
    fun keyOf(albumName: String, fileName: String?): String? {
        if (fileName.isNullOrBlank()) return null
        return "$albumName/$fileName"
    }

    /** 一张图（本地或云）的墓碑 key；名字缺失返回 null。 */
    fun keyOf(image: ImageItem): String? = keyOf(image.albumId, image.name)

    /**
     * 生成墓碑表：把一批删除的图写成 `key → 删除时刻`（原地返回新 map，不改入参）。
     * 名字缺失的图跳过（无法稳定标识）。
     */
    fun extended(
        existing: Map<String, Long>,
        deleted: List<ImageItem>,
        now: Long
    ): MutableMap<String, Long> {
        val out = LinkedHashMap(existing)
        for (img in deleted) {
            val key = keyOf(img) ?: continue
            out[key] = now
        }
        return out
    }

    /** 清掉超过 [ttlMillis] 的旧墓碑，返回新 map。 */
    fun pruned(
        existing: Map<String, Long>,
        now: Long,
        ttlMillis: Long = DEFAULT_TTL_MS
    ): MutableMap<String, Long> {
        val out = LinkedHashMap<String, Long>()
        for ((k, t) in existing) {
            if (now - t <= ttlMillis) out[k] = t
        }
        return out
    }

    /** 某图是否被墓碑拦截（本机删过 → 不回拉）。 */
    fun isTombstoned(existing: Map<String, Long>, image: ImageItem): Boolean {
        val key = keyOf(image) ?: return false
        return existing.containsKey(key)
    }

    /** 按 `相册名/文件名` 是否被墓碑拦截（供 applyCached 过滤云占位）。 */
    fun isTombstoned(existing: Map<String, Long>, albumName: String, fileName: String?): Boolean {
        val key = keyOf(albumName, fileName) ?: return false
        return existing.containsKey(key)
    }

    /** 某相册下的全部被删文件名（key 前缀 `相册名/`）。供 reconcile 按册过滤"仅云端有"。 */
    fun keysForAlbum(existing: Map<String, Long>, albumName: String): Set<String> {
        val prefix = "$albumName/"
        return existing.keys.asSequence()
            .filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
            .toHashSet()
    }
}
