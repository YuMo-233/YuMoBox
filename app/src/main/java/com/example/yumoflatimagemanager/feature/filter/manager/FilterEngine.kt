package com.example.yumoflatimagemanager.feature.filter.manager

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.model.TagFileManager
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.ui.SelectionManager
import com.example.yumoflatimagemanager.utils.VideoIdentityUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 网格标签筛选引擎（ADR 0015 三段式：地址含大小复核 → 大小预筛 → 内容身份）。
 *
 * 职责：过滤缓存键、异步过滤调度、三段式判定、筛选诊断统计。
 * 结果与"正在过滤"状态通过回调交给持有 StateFlow 的一方（MainViewModel）发布。
 *
 * 日志 tag 刻意保持 "MainViewModel"：沿用既有 `adb logcat -s MainViewModel` 排查习惯。
 */
class FilterEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val tagRepo: TagRepository,
    private val selectionManager: SelectionManager,
    private val imagesProvider: () -> List<ImageItem>,
    private val activeFilterIdsProvider: () -> Set<Long>,
    private val excludedIdsProvider: () -> Set<Long>,
    private val reconcilerMediaProvider: () -> List<ImageItem>,
    private val currentResultProvider: () -> List<ImageItem>,
    private val onResult: (List<ImageItem>) -> Unit,
    private val onFilteringChanged: (Boolean) -> Unit,
    /**
     * 疑似云图回调（阶段二 T6）：云图的大小落在标签候选尺寸内、但因无 cloudId 且算不出内容哈希
     * 而**无法判定归属**。这些**不算正式成员**，单独交给 UI 做"疑似"分区展示。空列表表示无。
     */
    private val onSuspectedChanged: (List<ImageItem>) -> Unit = {}
) {
    /** 过滤缓存键，避免重复计算 */
    private var lastFilterState: String = ""

    /** 使缓存失效（等价于旧代码里的 lastFilterState = ""） */
    fun invalidateCache() {
        lastFilterState = ""
    }

    /**
     * 供外部调用方复用的三段式筛选（统一匹配，ADR 0015）：
     * 标签虚拟相册与网格标签筛选共用同一套判定，保证两个入口看到同一批图。
     */
    suspend fun filterByTags(
        current: List<ImageItem>,
        filters: Set<Long>,
        excludes: Set<Long> = emptySet()
    ): List<ImageItem> = computeFilteredImages(current, filters, excludes)

    // 清理过滤缓存并触发重新过滤
    fun clearFilterCache() {
        lastFilterState = ""
        // 异步触发过滤更新
        triggerFilterUpdate()
    }

    /**
     * 异步触发过滤更新 - 在后台线程执行，不阻塞主线程
     */
    fun triggerFilterUpdate() {
        scope.launch(Dispatchers.IO) {
            try {
                val current = imagesProvider()
                val filters = activeFilterIdsProvider()
                val excludes = excludedIdsProvider()
                val hasActiveFilter = filters.isNotEmpty() || excludes.isNotEmpty()

                // 构建当前过滤状态键
                val currentFilterState = "${filters.sorted()}_${excludes.sorted()}_${current.size}"

                // 如果状态未变化且已有缓存，直接返回
                if (currentFilterState == lastFilterState && currentResultProvider().isNotEmpty()) {
                    return@launch
                }

                // 标记正在过滤
                onFilteringChanged(true)

                // 如果没有激活的过滤和排除，返回全部图片
                val result = if (!hasActiveFilter) {
                    current
                } else {
                    // 筛选名单永远以当前相册已显示的列表为界（"怎么样都只过滤本相册的图片"）：
                    // "所有"等聚合相册的列表本身已含私密图（见 getImagesByAlbumId），
                    // 私密相册的列表只含本相册私密图，普通相册则完全不含——
                    // 因此不再并入全量私密图（废止 ADR 0011 Q4a，见 ADR 0014）。

                    // 地址校准（大小找候选 → 多候选哈希确认 → 回填地址槽）挂在过滤流程上：
                    // 安全模式切换/换机后地址变化，这里顺带回填文件路径槽等新地址；内置 5 分钟节流。
                    runCatching {
                        com.example.yumoflatimagemanager.feature.tag.manager.TagAddressReconciler.reconcileIfDue(
                            context = context,
                            media = reconcilerMediaProvider()
                        )
                    }.onFailure { Log.w("MainViewModel", "地址校准失败（筛选继续，用现有地址）", it) }

                    // 云图门牌号补登记：只对"已下载落点仍在当前列表"的已知一一对应补 cloudId 槽
                    // （禁名/禁大小猜，见 CloudTagLinker）。让先前下载的图在标签档案里补齐云图槽。
                    runCatching {
                        com.example.yumoflatimagemanager.sync.media.CloudTagLinker
                            .backfillKnownLocal(context, current)
                    }.onFailure { Log.w("MainViewModel", "云图门牌号补登记失败（筛选继续）", it) }

                    // 执行过滤计算
                    computeFilteredImages(current, filters, excludes)
                }

                // 疑似云图（不改正式结果）：仅在有激活过滤时计算——无法判定的云图不该"消失得无声无息"
                val suspected: List<ImageItem> = if (hasActiveFilter) {
                    gatherSuspectedCloud(current, filters, excludes)
                } else {
                    emptyList()
                }

                // 诊断日志：筛选输出条数（便于排查"标签筛不出图/筛出不该有的图"）
                if (filters.isNotEmpty() || excludes.isNotEmpty()) {
                    Log.d("MainViewModel", "标签筛选结束：输入 ${current.size} 条 → 输出 ${result.size} 条（筛选=$filters 排除=$excludes）")
                }

                // 更新过滤结果
                withContext(Dispatchers.Main) {
                    var finalResult = result
                    // 过滤后确保选中项始终可见，除非手动取消
                    if (selectionManager.isSelectionMode) {
                        val selectedIds = selectionManager.selectedImages.map { it.id }.toHashSet()
                        if (selectedIds.isNotEmpty()) {
                            val missingSelected = selectionManager.selectedImages.filter { sel ->
                                result.none { r -> r.id == sel.id }
                            }
                            if (missingSelected.isNotEmpty()) {
                                finalResult = result + missingSelected
                            }
                        }
                    }
                    onResult(finalResult)
                    onSuspectedChanged(suspected)
                    lastFilterState = currentFilterState
                    onFilteringChanged(false)
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "过滤失败: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    onFilteringChanged(false)
                    // 发生错误时，至少保持当前图片列表可访问
                    if (currentResultProvider().isEmpty()) {
                        onResult(imagesProvider())
                    }
                }
            }
        }
    }

    /**
     * 计算过滤后的图片列表（避免主线程阻塞）
     */
    private suspend fun computeFilteredImages(
        current: List<ImageItem>,
        filters: Set<Long>,
        excludes: Set<Long>
    ): List<ImageItem> {
        var result = current
        val startMs = System.currentTimeMillis()

        // 地址 → 期望大小：地址命中后要复核大小，挡住"地址被复用/易主"造成的误配（见 ADR 0006）
        val addressToSize: Map<String, Long> =
            if (filters.isNotEmpty() || excludes.isNotEmpty()) buildAddressToSizeMap() else emptyMap()

        // 本轮筛选共享的标签快照与统计（避免逐项重复扫标签目录，并支撑预筛诊断日志）
        val allTags = TagFileManager.getAllTags()
        val stats = FilterStats()

        // 诊断日志：筛选输入/输出条数（便于排查"标签筛不出图"类问题）
        if (filters.isNotEmpty() || excludes.isNotEmpty()) {
            Log.d("MainViewModel", "标签筛选开始：输入 ${current.size} 条，筛选=$filters 排除=$excludes")
        }

        // 处理标签过滤逻辑
        if (filters.isNotEmpty() || excludes.isNotEmpty()) {
            // 情况1：只有激活过滤（正常交集过滤）
            if (filters.isNotEmpty() && excludes.isEmpty()) {
                // 未分类过滤：显示未被任何标签打上的图片
                if (filters.contains(-1L) && filters.size == 1) {
                    val taggedPaths = tagRepo.getAllTaggedMediaPaths()
                    val taggedPathSet = taggedPaths.toHashSet()
                    val gate = buildSizeGate(allTags.map { it.id }.toSet(), allTags)
                    result = result.filter { !isUriInTagSet(it, taggedPathSet, addressToSize, allTags, gate, stats) }
                } else {
                    // 对每个选中标签，取 该标签 ∪ 所有子孙（含引用） 的媒体路径集合
                    val effectiveTagIdsPerFilter: List<Set<Long>> = filters
                        .filter { it != -1L }
                        .map { tagId ->
                            val descendants = tagRepo.getDescendantTagIds(tagId)
                            (descendants + tagId).toSet()
                        }

                    if (effectiveTagIdsPerFilter.isNotEmpty()) {
                        var intersection: Set<String>? = null
                        for (tagIdSet in effectiveTagIdsPerFilter) {
                            val paths = tagRepo.getMediaPathsByAnyTag(tagIdSet.toList())
                            val pathSet = paths.toHashSet()
                            intersection = if (intersection == null) pathSet else intersection!!.intersect(pathSet)
                            if (intersection!!.isEmpty()) break
                        }

                        val finalSet = intersection ?: emptySet()
                        val gates = effectiveTagIdsPerFilter.map { buildSizeGate(it, allTags) }
                        result = result.filter { matchesTagPath(it, finalSet, effectiveTagIdsPerFilter, addressToSize, allTags, gates, stats) }
                    }
                }
            }
            // 情况2：只有排除过滤（所有选中标签都是排除模式）
            else if (filters.isEmpty() && excludes.isNotEmpty()) {
                val excludedPaths = mutableSetOf<String>()
                val involvedTagIds = mutableSetOf<Long>()
                var unclassifiedOnly = false

                for (excludeTagId in excludes) {
                    if (excludeTagId == -1L) {
                        // 排除未分类 = 只保留有标签的图片
                        unclassifiedOnly = true
                        continue
                    }
                    val descendants = tagRepo.getDescendantTagIds(excludeTagId)
                    val allExcludeTagIds = (descendants + excludeTagId).toSet()
                    val paths = tagRepo.getMediaPathsByAnyTag(allExcludeTagIds.toList())
                    excludedPaths.addAll(paths)
                    involvedTagIds.addAll(allExcludeTagIds)
                }

                if (unclassifiedOnly) {
                    val taggedPaths = tagRepo.getAllTaggedMediaPaths()
                    val taggedPathSet = taggedPaths.toHashSet()
                    val gate = buildSizeGate(allTags.map { it.id }.toSet(), allTags)
                    result = result.filter { isUriInTagSet(it, taggedPathSet, addressToSize, allTags, gate, stats) }
                }
                if (involvedTagIds.isNotEmpty()) {
                    val gate = buildSizeGate(involvedTagIds, allTags)
                    result = result.filter { !isUriInTagSet(it, excludedPaths, addressToSize, allTags, gate, stats) }
                }
            }
            // 情况3：同时有激活过滤和排除过滤
            else if (filters.isNotEmpty() && excludes.isNotEmpty()) {
                // 先处理激活过滤
                if (filters.contains(-1L) && filters.size == 1) {
                    val taggedPaths = tagRepo.getAllTaggedMediaPaths()
                    val taggedPathSet = taggedPaths.toHashSet()
                    val gate = buildSizeGate(allTags.map { it.id }.toSet(), allTags)
                    result = result.filter { !isUriInTagSet(it, taggedPathSet, addressToSize, allTags, gate, stats) }
                } else {
                    val effectiveTagIdsPerFilter: List<Set<Long>> = filters
                        .filter { it != -1L }
                        .map { tagId ->
                            val descendants = tagRepo.getDescendantTagIds(tagId)
                            (descendants + tagId).toSet()
                        }

                    if (effectiveTagIdsPerFilter.isNotEmpty()) {
                        var intersection: Set<String>? = null
                        for (tagIdSet in effectiveTagIdsPerFilter) {
                            val paths = tagRepo.getMediaPathsByAnyTag(tagIdSet.toList())
                            val pathSet = paths.toHashSet()
                            intersection = if (intersection == null) pathSet else intersection!!.intersect(pathSet)
                            if (intersection!!.isEmpty()) break
                        }

                        val finalSet = intersection ?: emptySet()
                        val gates = effectiveTagIdsPerFilter.map { buildSizeGate(it, allTags) }
                        result = result.filter { matchesTagPath(it, finalSet, effectiveTagIdsPerFilter, addressToSize, allTags, gates, stats) }
                    }
                }

                // 再处理排除模式
                val excludedPaths = mutableSetOf<String>()
                val involvedTagIds = mutableSetOf<Long>()
                var unclassifiedOnly = false
                for (excludeTagId in excludes) {
                    if (excludeTagId == -1L) {
                        // 排除未分类 = 只保留有标签的图片（在已过滤结果上再过滤）
                        unclassifiedOnly = true
                        continue
                    }
                    val descendants = tagRepo.getDescendantTagIds(excludeTagId)
                    val allExcludeTagIds = (descendants + excludeTagId).toSet()
                    val paths = tagRepo.getMediaPathsByAnyTag(allExcludeTagIds.toList())
                    excludedPaths.addAll(paths)
                    involvedTagIds.addAll(allExcludeTagIds)
                }
                if (unclassifiedOnly) {
                    val taggedPaths = tagRepo.getAllTaggedMediaPaths()
                    val taggedPathSet = taggedPaths.toHashSet()
                    val gate = buildSizeGate(allTags.map { it.id }.toSet(), allTags)
                    result = result.filter { isUriInTagSet(it, taggedPathSet, addressToSize, allTags, gate, stats) }
                }
                if (involvedTagIds.isNotEmpty()) {
                    val gate = buildSizeGate(involvedTagIds, allTags)
                    result = result.filter { !isUriInTagSet(it, excludedPaths, addressToSize, allTags, gate, stats) }
                }
            }
        }

        // 诊断日志：预筛跳过与身份计算明细（含耗时），便于一眼判断慢在哪个环节
        if (filters.isNotEmpty() || excludes.isNotEmpty()) {
            Log.d("MainViewModel", "标签筛选明细：预筛跳过 ${stats.prefilterSkipped} 条，身份计算 ${stats.identityComputed} 条，内存不足跳过 ${stats.oomSkipped} 条，耗时 ${System.currentTimeMillis() - startMs}ms")
        }

        return result
    }

    /**
     * 地址命中后的复核（置信度阶梯的第二级）：大小一致 → 通过；大小不符 → 不采信该地址，交由身份定夺
     * （可能是地址易主，也可能是原件被改写，如"修改时间"重写 EXIF）；地址未记录大小（老数据）→ 保守通过。
     * 返回 null 表示"地址未命中"，交给身份找回。
     */
    private fun addressHitVerdict(
        image: ImageItem,
        uriSet: Set<String>,
        addressToSize: Map<String, Long>
    ): Boolean? = addressHitVerdictPure(image, uriSet, addressToSize)

    /**
     * 检查图片 URI 是否在标签路径集合中：地址（含大小复核）→ 大小预筛 → 内容身份，三段式。
     * 预筛只用于"地址未命中"的条目：大小不在候选集 → 直接判定"不可能是集合成员"，跳过昂贵的身份计算。
     * （图片 SHA-256 / 视频封面帧 dHash；不再限定 file://，安全模式两个方向都覆盖）
     */
    private suspend fun isUriInTagSet(
        image: ImageItem,
        uriSet: Set<String>,
        addressToSize: Map<String, Long>,
        allTags: List<TagData>,
        gate: SizeGate?,
        stats: FilterStats?
    ): Boolean {
        val verdict = addressHitVerdict(image, uriSet, addressToSize)
        if (verdict == true) return true
        // verdict == false：地址不可信，仍走身份定夺（保留"原件被改写"的兜底）
        if (verdict == null && gate?.canSkip(image.size) == true) {
            stats?.let { it.prefilterSkipped++ }
            return false
        }

        val identity = identityOrNull(image, stats, "集合判定") ?: return false
        stats?.let { it.identityComputed++ }
        return allTags.any { tagData -> identityHitsTag(tagData, identity, image.size) }
    }

    /**
     * 标签筛选的判定：地址（含大小复核）→ 大小预筛 → 内容身份，三段式；与地址形态变化（安全模式、换机）无关。
     * 预筛命中任一集合"不可能包含"即跳过（交集必为空）；"地址命中但大小不符"不预筛，仍由身份定夺。
     */
    private suspend fun matchesTagPath(
        image: ImageItem,
        uriSet: Set<String>,
        effectiveTagIdsPerFilter: List<Set<Long>>,
        addressToSize: Map<String, Long>,
        allTags: List<TagData>,
        gates: List<SizeGate>,
        stats: FilterStats
    ): Boolean {
        val verdict = addressHitVerdict(image, uriSet, addressToSize)
        if (verdict == true) return true
        if (verdict == null && gates.any { it.canSkip(image.size) }) {
            stats.prefilterSkipped++
            return false
        }

        val identity = identityOrNull(image, stats, "标签判定") ?: return false
        stats.identityComputed++
        return effectiveTagIdsPerFilter.all { tagIdSet ->
            tagIdSet.any { tagId ->
                allTags.any { it.id == tagId && identityHitsTag(it, identity, image.size) }
            }
        }
    }

    /**
     * 计算条目身份；内存不足时**可见地**跳过（返回 null，调用方按"不是成员"处理），其它异常照抛。
     *
     * 只降级 `OutOfMemoryError`：它是 Error，`catch (Exception)` 接不住，而这正是
     * "点标签没反应 → 闪退"的直接机制。不捕 `CancellationException`——吞掉它会让协程取消失效。
     * 降级必须可见：`Log.w` + 计入统计，不静默。
     */
    private suspend fun identityOrNull(image: ImageItem, stats: FilterStats?, where: String): String? =
        try {
            // 云图（合成 uri）本机无文件、没有 provider，算不出内容哈希。按"不可判定"返回 null，
            // 而不是让它抛异常穿透调用方——那样只要相册里混入一张无 cloudId 的云图，
            // 整个标签筛选就会崩（"所有"聚合相册含云图后必现）。
            if (image.isCloudOnly) null
            else VideoIdentityUtils.identityOf(context, image.uri, image.isVideo, image.size)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (e is OutOfMemoryError) {
                if (stats != null) stats.oomSkipped++
                Log.w("MainViewModel", "内存不足，跳过 1 条（$where）：${e.message}")
                null
            } else throw e
        }

    /** 收集标签集合的候选尺寸（只收完整身份） */
    private fun buildSizeGate(tagIds: Set<Long>, allTags: List<TagData>): SizeGate {
        val (sizes, incomplete) = collectCandidateSizes(tagIds, allTags)
        if (sizes.isEmpty()) {
            if (incomplete > 0) {
                Log.w(
                    "MainViewModel",
                    "大小预筛：标签集合 $tagIds 的 $incomplete 条身份全部残缺（无尺寸）→ 门作废，本集合无法预筛"
                )
            }
            return SizeGate(emptySet(), false)
        }
        if (incomplete > 0) {
            // 缺口可见：不静默兜底，明确告知有多少条被降级为"只靠地址"
            Log.w(
                "MainViewModel",
                "大小预筛：标签集合 $tagIds 有 $incomplete 条残缺身份被忽略（完整候选尺寸 ${sizes.size} 个）"
            )
        }
        return SizeGate(sizes, true)
    }

    /**
     * 构建"地址 → 期望大小"映射，供地址命中后的复核使用。
     * 从标签文件缓存读取；没有大小记录的地址会退化为"命中即通过"。
     */
    private fun buildAddressToSizeMap(): Map<String, Long> {
        val tags = TagFileManager.getAllTags()
        if (tags.isEmpty()) return emptyMap()
        val map = HashMap<String, Long>()
        for (tagData in tags) {
            for (identity in tagData.images.values) {
                val size = identity.size ?: continue
                identity.uri?.let { map[it] = size }
                identity.path?.let { map[it] = size }
                // 云图地址槽：与 ImageItem.uri 的 yumocloud:// 形态逐字一致，用于云图按地址命中复核
                identity.cloudId?.let { map[it] = size }
            }
        }
        return map
    }

    /** 集合疑似云图：无法判定归属、但大小与候选尺寸相符的云图（阶段二 T6）。 */
    private suspend fun gatherSuspectedCloud(
        current: List<ImageItem>,
        filters: Set<Long>,
        excludes: Set<Long>
    ): List<ImageItem> {
        if (filters.isEmpty()) return emptyList() // 仅排除模式无"疑似"语义
        val allTags = TagFileManager.getAllTags()
        val positiveFilters = filters.filter { it != -1L }
        if (positiveFilters.isEmpty()) return emptyList()
        val effectiveTagIds = positiveFilters.flatMap { tagId ->
            tagRepo.getDescendantTagIds(tagId) + tagId
        }.toSet()
        val candidateSizes = collectCandidateSizes(effectiveTagIds, allTags).first
        if (candidateSizes.isEmpty()) return emptyList()
        val cloudItems = current.filter { it.isCloudOnly }
        return suspectedCloudOf(cloudItems, candidateSizes)
    }

    /** 筛选过程的统计（诊断用：预筛跳过了多少条、真正算了多少身份、内存不足跳过多少条） */
    internal class FilterStats {
        var prefilterSkipped = 0
        var identityComputed = 0
        var oomSkipped = 0
    }

    /**
     * 大小预筛门：判定"该条目在尺寸上不可能属于该标签集合"，用于跳过身份计算。
     * 前提是"同内容必同大小"（ADR 0006）。
     *
     * **残缺身份不参与候选**（ADR 0010）：缺尺寸的身份（原件已删除、或安全模式打标签时取不到大小）
     * 只保留"地址"这一级能力，不进候选尺寸集。早期实现是"任一身份缺尺寸 → 整门作废"，真机上
     * 48/173 个标签被 171 条残缺记录一举击穿，退化成对全库逐项算身份（分钟级 + OOM）。
     * 只有当一条完整身份都没有时才作废——那时确实没有可用的候选尺寸。
     */
    internal class SizeGate(private val sizes: Set<Long>, private val complete: Boolean) {
        fun canSkip(itemSize: Long): Boolean =
            complete && itemSize > 0 && itemSize !in sizes
    }

    companion object {
        /**
         * 地址命中后的复核（纯函数，便于单测）。
         *
         * 云图（`yumocloud://`）命中**直接放行、不做大小复核**：driveItem.id 全局唯一且不可变、
         * 不会易主；且档案 size 来自本地（写 EXIF 后膨胀）、云图 size 来自云端原始字节，两者必然不等，
         * 复核只会把对的判成错的（云图又算不出哈希兜底）。
         */
        internal fun addressHitVerdictPure(
            image: ImageItem,
            uriSet: Set<String>,
            addressToSize: Map<String, Long>
        ): Boolean? {
            val uriString = image.uri.toString()
            val plainPath = uriString.removePrefix("file://")
            val hitKey = when {
                uriSet.contains(uriString) -> uriString
                plainPath != uriString && uriSet.contains(plainPath) -> plainPath
                else -> return null
            }
            if (CloudUri.isCloud(image.uri)) return true
            val expectedSize = addressToSize[hitKey] ?: addressToSize[uriString] ?: return true
            if (image.size == expectedSize) return true
            Log.d("MainViewModel", "地址命中但大小不符（疑似地址易主）：${image.name} uri=$uriString 期望=$expectedSize 实际=${image.size}")
            return false
        }

        /**
         * 纯函数：从云图里挑出"疑似属于该标签"的项。
         *
         * 判定：云图大小**命中**候选尺寸集（大小上不能排除）、且其 uri 是合成云图协议（无 cloudId 地址，
         * 不可算内容哈希）。这些无法确认，**不是正式成员**，只作疑似展示。
         * 大小 <= 0（未知）不判疑似——无从谈起。
         */
        internal fun suspectedCloudOf(
            cloudItems: List<ImageItem>,
            candidateSizes: Set<Long>
        ): List<ImageItem> = cloudItems.filter { item ->
            item.isCloudOnly &&
                item.size > 0 &&
                item.size in candidateSizes
        }

        /**
         * 收集候选尺寸与残缺身份条数（纯函数，便于单测锁定 ADR 0010 的"残缺身份不参与候选"）。
         * @return first = 完整身份的候选尺寸集合；second = 缺尺寸的残缺身份条数
         */
        internal fun collectCandidateSizes(
            tagIds: Set<Long>,
            allTags: List<TagData>
        ): Pair<Set<Long>, Int> {
            if (tagIds.isEmpty()) return emptySet<Long>() to 0
            val sizes = HashSet<Long>()
            var incomplete = 0
            for (tag in allTags) {
                if (tag.id !in tagIds) continue
                for (hash in tag.imageHashes) {
                    val size = tag.images[hash]?.size
                    if (size == null || size <= 0) {
                        incomplete++
                        continue
                    }
                    sizes.add(size)
                }
            }
            return sizes to incomplete
        }

        /**
         * 身份是否命中某个标签（纯函数，便于单测）。
         */
        internal fun identityHitsTag(tagData: TagData, identity: String, itemSize: Long): Boolean {
            if (!tagData.imageHashes.contains(identity)) return false
            if (!VideoIdentityUtils.isVideoIdentity(identity)) return true
            val recorded = tagData.images[identity]?.size ?: return true
            return itemSize <= 0 || recorded == itemSize
        }
    }
}
