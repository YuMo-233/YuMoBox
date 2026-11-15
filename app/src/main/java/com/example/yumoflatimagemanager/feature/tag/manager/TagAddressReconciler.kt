package com.example.yumoflatimagemanager.feature.tag.manager

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.cache.ImageHashCache
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.utils.MediaAddressUtils
import com.example.yumoflatimagemanager.utils.VideoIdentityUtils

/**
 * 媒体地址校准（Media Address Reconciliation）：用标签记录的内容身份与文件大小，
 * 把标签的地址记录与当前媒体库重新对上，并**回填缺失槽、替换死槽、修正错尺寸**。
 *
 * 地址只是可随时重建的缓存，因此这一步全自动、没有用户入口（见 ADR 0006）。
 * 自愈矩阵（ADR 0011 验收规格）——身份体系里：媒体ID/文件路径是高速公路，
 * 大小是双重验证保险，哈希是唯一身份码（最后裁决，并负责重建高速公路）：
 * 1. 有活地址 + 大小一致 → 健康顺检：补缺失槽、换死槽（媒体ID⇒文件路径单向必达；
 *    文件路径⇒媒体ID经 MediaStore `_data` 反查，仅索引文件可达）。
 * 2. 有活地址但大小缺失**或可疑**（没有任何活地址的大小与记录一致）→ 哈希确认一条活地址
 *    → 修正大小 + 刷新槽位。大小"错误"比"缺失"更毒：视频会因大小不符被判非成员。
 * 3. 无活地址 + 有大小 → 按大小找候选 → 唯一直接认领 / 多候选哈希确认 → 认领 + 刷新槽位。
 * 4. 无活地址 + 无大小 → 无锚点，不可解，保持残缺（ADR 0010 的"残缺身份"语义）。
 *
 * 判定顺序走置信度阶梯的廉价侧：大小相等是很强的约束（换机/安全模式这类
 * "换了地方没换内容"的场景下必然相等），多候选或大小可疑才升级到哈希确认，绝不靠猜。
 */
object TagAddressReconciler {

    private const val TAG = "TagAddressReconciler"

    /** 两次全量校准之间的最小间隔（进程内），避免媒体刷新时反复全量比对 */
    private const val MIN_INTERVAL_MS = 5 * 60 * 1000L

    @Volatile
    private var lastRunAt = 0L

    /**
     * 带节流的入口：过滤流程/统计更新后被调用，距上次不足间隔则直接返回。
     * 媒体列表未就绪（空）时不消耗节流窗口——否则启动早期的空转会把
     * 稍后过滤流程的真正校准拦在门外，校准就再也不跑了。
     * @return 本次认领或回填的地址条数
     */
    suspend fun reconcileIfDue(context: Context, media: List<ImageItem>, tagRepo: TagRepository): Int {
        val now = System.currentTimeMillis()
        if (media.isEmpty()) return 0
        if (now - lastRunAt < MIN_INTERVAL_MS) return 0
        lastRunAt = now
        return reconcile(context, media, tagRepo)
    }

    /**
     * 全量校准一次
     * @param media 当前媒体库（图片 + 视频 + 私密图），地址形态不限
     */
    suspend fun reconcile(context: Context, media: List<ImageItem>, tagRepo: TagRepository): Int {
        val allTags = tagRepo.getAllTagData()
        if (allTags.isEmpty()) return 0

        // 排除云图：其 uri 是合成协议（yumocloud://），不是可用的媒体地址——若参与校准，
        // 会被"按大小找候选"认领并写进标签档案，把合成 uri 污染到标签文件里。
        // 云图与标签的关系另走"云图 id 地址槽"（P1），不在本校准职责内。
        val localMedia = media.filterNot { it.isCloudOnly }

        // 存活地址 → 大小；同时作为"地址是否仍然可用"的判定依据
        val uriToSize = HashMap<String, Long>(localMedia.size * 2)
        val sizeIndex = HashMap<Long, MutableList<ImageItem>>()
        for (item in localMedia) {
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
        var slotsRefreshed = 0
        var sizesFixed = 0

        // 裸路径 → 媒体ID 的反查缓存（一次校准内复用；_data 精确匹配，单条 DB 查询很便宜）
        val mediaIdByPath = HashMap<String, String?>()

        /** 裸路径对应的媒体ID（带缓存）；索引文件才查得到，隐藏目录返回 null */
        fun mediaIdOf(path: String): String? {
            val clean = path.removePrefix("file://")
            if (!mediaIdByPath.containsKey(clean)) {
                mediaIdByPath[clean] = MediaAddressUtils.resolveMediaId(context, clean)
            }
            return mediaIdByPath[clean]
        }

        for (tagData in allTags) {
            var changed = false
            for (hash in tagData.imageHashes.toList()) {
                val identity = tagData.images.getOrPut(hash) { TagData.ImageIdentity() }
                val size = identity.size
                val currentAddresses = tagData.addressesOf(hash)
                val alive = currentAddresses.filter { isAlive(it, uriToSize, ::mediaIdOf) }

                if (alive.isNotEmpty()) {
                    val sizeConsistent = size != null && alive.any { sizeOf(it, uriToSize, ::mediaIdOf) == size }
                    if (!sizeConsistent) {
                        // ── 路径2：大小缺失或可疑 → 哈希确认活地址 → 修正大小 + 刷新槽位 ──
                        val confirmed = alive.firstOrNull {
                            identityOf(context, Uri.parse(normalize(it)), hash) == hash
                        } ?: continue // 身份对不上活地址：地址疑似易主，保守不动，交给删除档案线
                        val realSize = sizeOf(confirmed, uriToSize, ::mediaIdOf) ?: continue
                        // size 写入收口到单一事实源（与过滤热路径同一条规则：观测到真值即覆盖坏值）
                        if (TagIdentityBackfill.writeSize(identity, realSize)) {
                            sizesFixed++
                            changed = true
                        }
                        if (refreshSlots(context, identity, alive, uriToSize, ::mediaIdOf)) {
                            slotsRefreshed++
                            changed = true
                        }
                        claimed.add(confirmed)
                    } else {
                        // ── 路径1：健康顺检 → 补缺失槽、换死槽 ──
                        claimed.addAll(alive)
                        if (refreshSlots(context, identity, alive, uriToSize, ::mediaIdOf)) {
                            slotsRefreshed++
                            changed = true
                        }
                    }
                    continue
                }

                // ── 路径3：全部地址失效 → 大小找候选 →（必要时）哈希确认 → 认领 ──
                if (size == null) continue // 无活地址也无大小：无锚点，不可解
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
                    if (refreshSlots(context, identity, listOf(targetUri), uriToSize, ::mediaIdOf)) slotsRefreshed++
                    claimed.add(targetUri)
                    claimedAddresses++
                    changed = true
                }
            }
            if (changed) {
                tagRepo.writeTagData(tagData)
                fixedTags++
            }
        }

        if (claimedAddresses > 0 || slotsRefreshed > 0 || sizesFixed > 0) {
            Log.w(TAG, "地址校准完成：认领 $claimedAddresses 条，刷新槽位 $slotsRefreshed 条，修正大小 $sizesFixed 条（修正标签 $fixedTags 个）")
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
     * 按地址取当前媒体大小：content:// / file:// 直接对列表；
     * 裸路径先归一成 file:// 对列表，再退到 `_data` 反查媒体ID后对列表。
     * 裸路径本身永远不是 uriToSize 的键——所有"按地址查大小"都必须走这里。
     */
    internal fun sizeOf(
        address: String,
        uriToSize: Map<String, Long>,
        mediaIdOf: (String) -> String?
    ): Long? =
        uriToSize[address]
            ?: uriToSize["file://$address"]
            ?: mediaIdOf(address)?.let { uriToSize[it] }

    /**
     * 地址是否仍然存活：
     * - content:// / file:// 形态：直接对媒体列表；
     * - 裸路径形态：列表里没有裸路径键，按 `_data` 反查媒体ID后对列表（隐藏目录查不到 → 死）。
     */
    internal fun isAlive(
        address: String,
        uriToSize: Map<String, Long>,
        mediaIdOf: (String) -> String?
    ): Boolean = sizeOf(address, uriToSize, mediaIdOf) != null

    /** file:// 地址/裸路径统一成 file:// 形态，用于哈希确认时的流打开 */
    internal fun normalize(address: String): String =
        if (address.startsWith("file://") || address.startsWith("content://")) address else "file://$address"

    /**
     * 刷新某身份的两个地址槽：缺失的补上、死掉的换新（媒体ID⇒文件路径单向必达；
     * 文件路径⇒媒体ID经 `_data` 反查，隐藏目录查不到时保留原值不动）。
     * 只在身份已确认（大小一致或哈希确认）后调用。
     * @return 是否发生了写入
     */
    private fun refreshSlots(
        context: Context,
        identity: TagData.ImageIdentity,
        confirmedAlive: List<String>,
        uriToSize: Map<String, Long>,
        mediaIdOf: (String) -> String?
    ): Boolean {
        val mediaIdAddr = confirmedAlive.firstOrNull { it.startsWith("content://") }
            ?: confirmedAlive.firstOrNull { !it.startsWith("content://") }?.let { mediaIdOf(it) }
        val filePathAddr = confirmedAlive
            .firstOrNull { !it.startsWith("content://") }
            ?.removePrefix("file://")
            ?: mediaIdAddr?.let { MediaAddressUtils.resolveFilePath(context, Uri.parse(it)) }

        var changed = false

        // ── 媒体ID槽：缺失或死槽 → 换新 ──
        val curMediaId = identity.uri
        if (mediaIdAddr != null && (curMediaId == null || !uriToSize.containsKey(curMediaId))) {
            if (curMediaId != mediaIdAddr) {
                identity.uri = mediaIdAddr
                changed = true
            }
        }

        // ── 文件路径槽：缺失或死槽 → 换新 ──
        val curFilePath = identity.path
        val curAlive = curFilePath != null && (
            uriToSize.containsKey(curFilePath) ||
                uriToSize.containsKey("file://$curFilePath") ||
                mediaIdOf(curFilePath)?.let { uriToSize.containsKey(it) } == true
            )
        if (!curAlive && filePathAddr != null && filePathAddr != curFilePath) {
            identity.path = filePathAddr
            changed = true
        }
        return changed
    }
}
