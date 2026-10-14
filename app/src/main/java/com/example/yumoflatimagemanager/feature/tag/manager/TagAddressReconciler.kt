package com.example.yumoflatimagemanager.feature.tag.manager

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.cache.ImageHashCache
import com.example.yumoflatimagemanager.data.model.TagFileManager

/**
 * 媒体地址校准（Media Address Reconciliation）：用标签记录的内容身份与文件大小，
 * 把标签的地址记录与当前媒体库重新对上。
 *
 * 地址只是可随时重建的缓存，因此这一步全自动、没有用户入口（见 ADR 0006）。
 * 判定顺序走置信度阶梯的廉价侧：按大小找候选 → 唯一候选直接认领（大小相等是很强的约束，
 * 且换机/安全模式这类"换了地方没换内容"的场景下必然相等）→ 多候选才算哈希确认。
 * 找不到候选（图片真的不在了）时什么都不做，交给删除档案/复活窗口那条线。
 */
object TagAddressReconciler {

    private const val TAG = "TagAddressReconciler"

    /** 两次全量校准之间的最小间隔（进程内），避免媒体刷新时反复全量比对 */
    private const val MIN_INTERVAL_MS = 5 * 60 * 1000L

    @Volatile
    private var lastRunAt = 0L

    /**
     * 带节流的入口：媒体库就绪/刷新后被调用，距上次不足间隔则直接返回。
     * @return 本次认领的地址条数
     */
    suspend fun reconcileIfDue(context: Context, media: List<ImageItem>): Int {
        val now = System.currentTimeMillis()
        if (now - lastRunAt < MIN_INTERVAL_MS) return 0
        lastRunAt = now
        return reconcile(context, media)
    }

    /**
     * 全量校准一次
     * @param media 当前媒体库（图片 + 视频 + 私密图），地址形态不限
     */
    suspend fun reconcile(context: Context, media: List<ImageItem>): Int {
        val allTags = TagFileManager.getAllTags()
        if (allTags.isEmpty()) return 0

        // 存活地址 → 大小；同时作为"地址是否仍然可用"的判定依据
        val uriToSize = HashMap<String, Long>(media.size * 2)
        val sizeIndex = HashMap<Long, MutableList<ImageItem>>()
        for (item in media) {
            val uriString = item.uri.toString()
            uriToSize[uriString] = item.size
            if (item.size > 0) {
                sizeIndex.getOrPut(item.size) { mutableListOf() }.add(item)
            }
        }
        if (sizeIndex.isEmpty()) return 0

        val claimed = HashSet<String>()
        var fixedTags = 0
        var claimedAddresses = 0

        for (tagData in allTags) {
            var changed = false
            for (hash in tagData.imageHashes.toList()) {
                val size = tagData.hashToFileSizeMap[hash] ?: continue

                // 现有地址仍有效（命中且大小一致）→ 无需处理
                val current = tagData.addressesOf(hash)
                if (current.any { uriToSize[it] == size }) {
                    claimed.addAll(current)
                    continue
                }

                val candidates = sizeIndex[size] ?: continue
                val target: ImageItem? = if (candidates.size == 1 && candidates[0].uri.toString() !in claimed) {
                    // 唯一候选：直接认领（大小相等已是很强的约束）
                    candidates[0]
                } else {
                    // 多候选或已被认领：算身份确认，绝不靠猜
                    candidates.firstOrNull { candidate ->
                        val candidateUri = candidate.uri.toString()
                        if (candidateUri in claimed) return@firstOrNull false
                        // 视频身份（封面帧 dHash，16 位）走取帧；图片身份（SHA-256，64 位）走像素哈希
                        val identity =
                            if (com.example.yumoflatimagemanager.utils.VideoIdentityUtils.isVideoIdentity(hash)) {
                                com.example.yumoflatimagemanager.utils.VideoIdentityUtils
                                    .computeFrameDHash(context, candidate.uri)
                            } else {
                                ImageHashCache.getOrComputeHash(context, candidate.uri)
                            }
                        identity == hash
                    }
                }

                if (target != null) {
                    val targetUri = target.uri.toString()
                    tagData.recordAddress(hash, targetUri)
                    claimed.add(targetUri)
                    claimedAddresses++
                    changed = true
                }
            }
            if (changed) {
                TagFileManager.writeTag(tagData)
                fixedTags++
            }
        }

        if (claimedAddresses > 0) {
            Log.i(TAG, "地址校准完成：修正标签 $fixedTags 个，认领地址 $claimedAddresses 条")
        } else {
            Log.d(TAG, "地址校准完成：无需修正")
        }
        return claimedAddresses
    }
}
