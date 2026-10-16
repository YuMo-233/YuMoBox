package com.example.yumoflatimagemanager.feature.tag.manager

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.cache.ImageHashCache
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.model.TagFileManager
import com.example.yumoflatimagemanager.utils.MediaAddressUtils
import com.example.yumoflatimagemanager.utils.VideoIdentityUtils

/**
 * 媒体地址校准（Media Address Reconciliation）：用标签记录的内容身份与文件大小，
 * 把标签的地址记录与当前媒体库重新对上，并**回填缺失的地址槽与尺寸**。
 *
 * 地址只是可随时重建的缓存，因此这一步全自动、没有用户入口（见 ADR 0006）。
 * 三条回填路径（ADR 0011 验收规格）：
 * 1. 有媒体ID + 大小（现地址有效）→ 顺带反解并回填缺失的文件路径槽（媒体ID ⇒ 文件路径，单向可推）；
 * 2. 有媒体ID（仍可用）无大小 + 哈希 → 算一次哈希确认 → 回填大小 + 文件路径；
 *    地址已死且无大小无路径时不可解（无锚点），保持残缺（ADR 0010 的"残缺身份"语义）。
 * 3. 有大小 + 哈希（地址失效）→ 按大小找候选 → 唯一直接认领 / 多候选哈希确认 → 回填地址。
 *
 * 判定顺序走置信度阶梯的廉价侧：大小相等是很强的约束（换机/安全模式这类
 * "换了地方没换内容"的场景下必然相等），多候选才升级到哈希确认，绝不靠猜。
 */
object TagAddressReconciler {

    private const val TAG = "TagAddressReconciler"

    /** 两次全量校准之间的最小间隔（进程内），避免媒体刷新时反复全量比对 */
    private const val MIN_INTERVAL_MS = 5 * 60 * 1000L

    @Volatile
    private var lastRunAt = 0L

    /**
     * 带节流的入口：过滤流程/统计更新后被调用，距上次不足间隔则直接返回。
     * @return 本次认领或回填的地址条数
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
        if (uriToSize.isEmpty()) return 0

        val claimed = HashSet<String>()
        var fixedTags = 0
        var claimedAddresses = 0
        var pathFilled = 0
        var sizeRecovered = 0

        for (tagData in allTags) {
            var changed = false
            for (hash in tagData.imageHashes.toList()) {
                val size = tagData.hashToFileSizeMap[hash]
                val currentAddresses = tagData.addressesOf(hash)

                if (size != null) {
                    // ── 路径1：现地址有效 → 顺带补齐缺失的文件路径槽 ──
                    val valid = currentAddresses.filter { uriToSize[it] == size }
                    if (valid.isNotEmpty()) {
                        claimed.addAll(currentAddresses)
                        if (backfillComplement(context, tagData, hash, valid)) {
                            pathFilled++
                            changed = true
                        }
                        continue
                    }

                    // ── 路径3：地址失效 → 大小找候选 →（必要时）哈希确认 → 认领 ──
                    val candidates = sizeIndex[size] ?: continue
                    val target: ImageItem? = if (candidates.size == 1 && candidates[0].uri.toString() !in claimed) {
                        // 唯一候选：直接认领（大小相等已是很强的约束）
                        candidates[0]
                    } else {
                        // 多候选或已被认领：算身份确认，绝不靠猜
                        candidates.firstOrNull { candidate ->
                            val candidateUri = candidate.uri.toString()
                            if (candidateUri in claimed) return@firstOrNull false
                            identityOf(context, candidate.uri, hash) == hash
                        }
                    }

                    if (target != null) {
                        val targetUri = target.uri.toString()
                        tagData.recordAddress(hash, targetUri)
                        if (backfillComplement(context, tagData, hash, listOf(targetUri))) pathFilled++
                        claimed.add(targetUri)
                        claimedAddresses++
                        changed = true
                    }
                } else {
                    // ── 路径2：无大小、有哈希 → 现地址仍可用则哈希确认 → 回填大小 + 文件路径 ──
                    val live = currentAddresses.filter { it in uriToSize }
                    if (live.isEmpty()) continue // 地址已死且无大小：无锚点，不可解
                    val confirmed = live.firstOrNull { address ->
                        identityOf(context, Uri.parse(address), hash) == hash
                    } ?: continue
                    val confirmedSize = uriToSize[confirmed] ?: continue
                    tagData.hashToFileSizeMap[hash] = confirmedSize
                    tagData.recordAddress(hash, confirmed)
                    backfillComplement(context, tagData, hash, listOf(confirmed))
                    claimed.add(confirmed)
                    claimedAddresses++
                    sizeRecovered++
                    changed = true
                }
            }
            if (changed) {
                TagFileManager.writeTag(tagData)
                fixedTags++
            }
        }

        if (claimedAddresses > 0 || pathFilled > 0 || sizeRecovered > 0) {
            Log.w(TAG, "地址校准完成：认领地址 $claimedAddresses 条，补路径槽 $pathFilled 条，补尺寸 $sizeRecovered 条（修正标签 $fixedTags 个）")
        } else {
            Log.i(TAG, "地址校准完成：无需修正")
        }
        return claimedAddresses
    }

    /** 按身份类型取内容身份：视频走封面帧 dHash，图片走像素哈希 */
    private suspend fun identityOf(context: Context, uri: Uri, expectedHash: String): String? =
        if (VideoIdentityUtils.isVideoIdentity(expectedHash)) {
            VideoIdentityUtils.computeFrameDHash(context, uri)
        } else {
            ImageHashCache.getOrComputeHash(context, uri)
        }

    /**
     * 补齐某身份缺失的地址槽：两槽（媒体ID / 文件路径）尽量都满。
     * 媒体ID可经 MediaStore `_data` 反解出文件路径；反向（文件路径⇒媒体ID）推不出（隐藏目录不被索引）。
     * @return 是否发生了写入
     */
    private fun backfillComplement(
        context: Context,
        tagData: TagData,
        hash: String,
        validAddresses: List<String>
    ): Boolean {
        val hasMediaId = tagData.hashToPathMap.containsKey(hash)
        val hasFilePath = tagData.hashToFilePathMap.containsKey(hash)
        if (hasMediaId && hasFilePath) return false

        val mediaIdAddr = validAddresses.firstOrNull { it.startsWith("content://") }
        val filePathAddr = validAddresses.firstOrNull { !it.startsWith("content://") }
        var changed = false

        if (!hasMediaId && mediaIdAddr != null) {
            tagData.hashToPathMap[hash] = mediaIdAddr
            changed = true
        }
        if (!hasFilePath) {
            val resolved = filePathAddr
                ?: mediaIdAddr?.let { MediaAddressUtils.resolveFilePath(context, Uri.parse(it)) }
            if (resolved != null) {
                tagData.hashToFilePathMap[hash] = resolved
                changed = true
            }
        }
        return changed
    }
}
