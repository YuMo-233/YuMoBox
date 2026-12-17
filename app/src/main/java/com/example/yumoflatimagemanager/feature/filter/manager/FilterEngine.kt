package com.example.yumoflatimagemanager.feature.filter.manager

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.feature.tag.manager.TagIdentityBackfill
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
    private val onSuspectedChanged: (List<ImageItem>) -> Unit = {},
    /**
     * 内容身份的计算入口（可注入，便于单测钉死"预筛命中时绝不触发哈希计算"）。
     * 生产默认走 [VideoIdentityUtils.identityOf]（图片 SHA-256 / 视频封面帧 dHash）。
     */
    private val identityProvider: suspend (ImageItem) -> String? = { image ->
        VideoIdentityUtils.identityOf(context, image.uri, image.isVideo, image.size)
    },
    /**
     * 内容身份的**只查不计算**入口（缓存哈希），用于大小预筛判否前先复核，防"档案大小坏→误踢真成员"。
     * 打过标签的图哈希一定在 [ImageHashCache]（`addTagToMedia` 时算过并缓存），因此这里常能命中。
     * 生产默认走 [ImageHashCache.peekHash]（内存 LRU + 持久层，不做整图解码）。
     */
    private val identityPeek: (ImageItem) -> String? = { image ->
        com.example.yumoflatimagemanager.data.cache.ImageHashCache.peekHash(image.uri.toString())
    }
) {
    /**
     * 地址命中后的判定结果（置信度阶梯的第二级），供调用方区分"判真 / 判假 / 需回填"。
     *
     * - [CONFIRMED]：地址命中且大小与档案一致 → 直接判"是"（B 快车道）；
     * - [CLOUD_CONFIRMED]：云图地址命中 → 直接判"是"（不校验大小，云图规则）；
     * - [NO_SIZE]：地址命中但档案未记大小 → 仍是成员，但要当场算哈希把大小补回档案（D 改造）；
     * - [SIZE_MISMATCH]：地址命中但大小不符（疑似地址易主）→ 交给身份定夺；
     * - [MISS]：地址未命中 → 交给大小预筛 / 身份。
     */
    internal enum class AddressVerdict { CONFIRMED, CLOUD_CONFIRMED, NO_SIZE, SIZE_MISMATCH, MISS }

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

    /**
     * 测试专用：跑一次纯过滤计算并返回本轮统计（预筛跳过/身份计算/回填条数）。
     * 生产代码不调用；让单测能对"预筛命中则零身份计算"这类不变量下断言。
     */
    @androidx.annotation.VisibleForTesting
    internal suspend fun computeForTest(
        current: List<ImageItem>,
        filters: Set<Long>,
        excludes: Set<Long> = emptySet()
    ): Pair<List<ImageItem>, FilterStats> {
        val stats = FilterStats()
        val result = computeFilteredImagesInto(current, filters, excludes, stats)
        return result to stats
    }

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
                    // 执行过滤计算（**只做过滤**：地址校准/云图补登记已移出热路径，见下，ADR 0043）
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

                // === 出图之后的后台维护（ADR 0043：不挡过滤出图，且各自内置节流）===
                // 这一段**绝不能**放在过滤计算之前：真机实测「云图补登记」每轮对全库逐张查 MediaStore，
                // 曾把点标签卡 28 秒（过滤本身只要 51ms）。用户看到图后，维护在后台慢慢做。
                if (hasActiveFilter) {
                    runCatching {
                        com.example.yumoflatimagemanager.feature.tag.manager.TagAddressReconciler.reconcileIfDue(
                            context = context,
                            media = reconcilerMediaProvider(),
                            tagRepo = tagRepo
                        )
                    }.onFailure { Log.w("MainViewModel", "地址校准失败（筛选继续，用现有地址）", it) }
                    runCatching {
                        com.example.yumoflatimagemanager.sync.media.CloudTagLinker
                            .backfillKnownLocal(context, current, tagRepo)
                    }.onFailure { Log.w("MainViewModel", "云图门牌号补登记失败（筛选继续）", it) }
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
    ): List<ImageItem> = computeFilteredImagesInto(current, filters, excludes, FilterStats())

    private suspend fun computeFilteredImagesInto(
        current: List<ImageItem>,
        filters: Set<Long>,
        excludes: Set<Long>,
        stats: FilterStats
    ): List<ImageItem> {
        var result = current
        val startMs = System.currentTimeMillis()

        // 地址 → 期望大小：地址命中后要复核大小，挡住"地址被复用/易主"造成的误配（见 ADR 0006）
        val addressToSize: Map<String, Long> =
            if (filters.isNotEmpty() || excludes.isNotEmpty()) buildAddressToSizeMap() else emptyMap()

        // 本轮筛选共享的标签快照与统计（避免逐项重复扫标签目录，并支撑预筛诊断日志）
        val allTags = tagRepo.allTagDataSnapshot()
        // 回填范围：只补本轮筛选涉及的标签（filters/excludes 去掉 -1 未分类哨兵）。
        // "未分类"涉及全部标签，此时不回填（避免把它变成一次全库写）。
        stats.scopeTagIds = if (filters.contains(-1L) || excludes.contains(-1L)) {
            emptySet()
        } else {
            (filters + excludes).mapNotNull { it.takeIf { id -> id > 0 } }.toSet()
        }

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
            Log.d("MainViewModel", "标签筛选明细：预筛跳过 ${stats.prefilterSkipped} 条，身份计算 ${stats.identityComputed} 条，内存不足跳过 ${stats.oomSkipped} 条，回填 ${stats.backfilled} 条，耗时 ${System.currentTimeMillis() - startMs}ms")
        }

        // 过滤末尾统一写盘：只写本轮真被改动过的标签（幂等，数据完整时零写盘）。
        // 这是"分级回填"的落地点——把过滤时算出的哈希/大小/地址补回档案，下次过滤走 B/缓存快车道。
        if (stats.dirtyTags.isNotEmpty()) {
            runCatching {
                for (tag in stats.dirtyTags.values) tagRepo.writeTagData(tag)
            }.onFailure { Log.w("MainViewModel", "标签回填写盘失败（过滤结果不受影响）", it) }
        }

        return result
    }

    /**
     * 地址命中后的复核（置信度阶梯的第二级）：大小一致 → 通过；大小不符 → 不采信该地址，交由身份定夺
     * （可能是地址易主，也可能是原件被改写，如"修改时间"重写 EXIF）；地址命中但档案未记大小（老数据）
     * → 走 [AddressVerdict.NO_SIZE]：仍是成员，但当场算哈希把大小补回档案（下次走快车道）。
     */
    private fun addressHitVerdict(
        image: ImageItem,
        uriSet: Set<String>,
        addressToSize: Map<String, Long>
    ): AddressVerdict = addressHitVerdictPure(image, uriSet, addressToSize)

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
        if (verdict == AddressVerdict.CONFIRMED || verdict == AddressVerdict.CLOUD_CONFIRMED) return true
        // 地址未命中且大小不在候选集 → 直接判否……除非缓存里已知哈希属于该集合（防坏大小误踢）。
        if (verdict == AddressVerdict.MISS && gate?.canSkip(image.size) == true) {
            val known = identityPeek(image)?.let { peek -> allTags.filter { identityHitsTag(it, peek, image.size) } }
            if (known.isNullOrEmpty()) {
                stats?.let { it.prefilterSkipped++ }
                return false
            }
            // 已知属于（地址变+档案大小坏的情形）：不预筛，走身份定夺并回填，把档案修好
        }

        // NO_SIZE / SIZE_MISMATCH / MISS（未预筛）：算身份定夺，顺带回填档案
        val identity = identityOrNull(image, stats, "集合判定")
        if (identity == null) {
            // 算不出身份：NO_SIZE 是"地址已命中"（合法成员，别弄丢），其余判否
            return verdict == AddressVerdict.NO_SIZE
        }
        stats?.let { it.identityComputed++ }
        val matched = allTags.filter { identityHitsTag(it, identity, image.size) }
        stats?.recordBackfill(allTags, identity, image)
        // NO_SIZE 地址已命中 → 必是成员（回填只为下次提速，不改判定）
        return if (verdict == AddressVerdict.NO_SIZE) true else matched.isNotEmpty()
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
        if (verdict == AddressVerdict.CONFIRMED || verdict == AddressVerdict.CLOUD_CONFIRMED) return true
        if (verdict == AddressVerdict.MISS && gates.any { it.canSkip(image.size) }) {
            val known = identityPeek(image)?.let { peek -> allTags.any { identityHitsTag(it, peek, image.size) } }
            if (known != true) {
                stats.prefilterSkipped++
                return false
            }
            // 已知属于（地址变+档案大小坏）：不预筛，走身份定夺并回填
        }

        val identity = identityOrNull(image, stats, "标签判定")
        if (identity == null) return verdict == AddressVerdict.NO_SIZE
        stats.identityComputed++
        // 命中的标签（按 id 索引，避免对全表重复扫）；交集语义同原实现：每个 filter 集合至少命中一个
        val matchedById = allTags.filter { identityHitsTag(it, identity, image.size) }
        stats.recordBackfill(allTags, identity, image)
        val matchedIds = matchedById.mapTo(HashSet()) { it.id }
        val inAllFilters = effectiveTagIdsPerFilter.all { tagIdSet ->
            tagIdSet.any { it in matchedIds }
        }
        return if (verdict == AddressVerdict.NO_SIZE) true else inAllFilters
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
            else identityProvider(image)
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
        val tags = tagRepo.allTagDataSnapshot()
        if (tags.isEmpty()) return emptyMap()
        val map = HashMap<String, Long>()
        for (tagData in tags) {
            for (identity in tagData.images.values) {
                val size = identity.size ?: continue
                identity.uri?.let { map[it] = size; CloudUri.canonical(it)?.let { c -> map[c] = size } }
                identity.path?.let { map[it] = size }
                // 云图地址槽：与 ImageItem.uri 的 yumocloud:// 形态逐字一致，用于云图按地址命中复核；
                // 旧单段地址与新三段地址互为别名（ADR 0057），两种写法都收
                identity.cloudId?.let { map[it] = size; CloudUri.canonical(it)?.let { c -> map[c] = size } }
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
        val allTags = tagRepo.allTagDataSnapshot()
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

    /**
     * 筛选过程的统计（诊断用：预筛跳过了多少条、真正算了多少身份、内存不足跳过多少条）
     * 并**顺带收集本轮的回填报数**（哈希确认 → 补齐档案的 size/地址槽，见 [TagIdentityBackfill]）。
     *
     * 回填范围由调用方在 [recordBackfill] 传入的命中标签限定为"本轮筛选涉及的标签"，
     * 不碰全库；数据已完整时不产生任何脏标签、不写盘（幂等）。
     */
    internal class FilterStats {
        var prefilterSkipped = 0
        var identityComputed = 0
        var oomSkipped = 0

        /** 本轮被改动的标签 id → 标签（引用同一份快照对象，改完直接写回） */
        internal val dirtyTags = LinkedHashMap<Long, TagData>()
        var backfilled = 0

        /**
         * 本轮回填允许触及的标签范围（"只补当前筛选涉及的标签"，用户拍板）。
         * 由 [computeFilteredImages] 在开跑前算好；为空则不回填任何标签。
         */
        internal var scopeTagIds: Set<Long> = emptySet()

        /**
         * 哈希确认后回填：**只要哈希在档案里存在**（= 就是这张内容），就补 `size` + 当前地址，
         * 不受大小护栏限制——否则"视频被改写导致大小不符"时，档案里的坏大小永远修不好、下次照旧搜不到
         * （用户拍板：走到哈希这一步了，覆盖大小/地址更准确）。
         *
         * 范围仅限 [scopeTagIds]（本轮筛选涉及的标签）；幂等，数据完整时不写。
         */
        internal fun recordBackfill(allTags: List<TagData>, hash: String, image: ImageItem) {
            if (allTags.isEmpty() || scopeTagIds.isEmpty()) return
            val address = image.uri.toString()
            for (tag in allTags) {
                if (tag.id !in scopeTagIds) continue
                if (tag.images[hash] == null) continue // 哈希不在该标签：不是这张内容，不碰
                if (TagIdentityBackfill.backfillConfirmed(tag, hash, image.size, address)) {
                    dirtyTags[tag.id] = tag
                    backfilled++
                }
            }
        }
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
        ): AddressVerdict {
            val uriString = image.uri.toString()
            val plainPath = uriString.removePrefix("file://")
            val cloudCanonical = if (CloudUri.isCloud(image.uri)) CloudUri.canonical(uriString) else null
            val hitKey = when {
                uriSet.contains(uriString) -> uriString
                cloudCanonical != null && uriSet.contains(cloudCanonical) -> cloudCanonical
                plainPath != uriString && uriSet.contains(plainPath) -> plainPath
                else -> return AddressVerdict.MISS
            }
            if (CloudUri.isCloud(image.uri)) return AddressVerdict.CLOUD_CONFIRMED
            // 老数据（档案没记大小）→ 命中仍算成员，但标记出来以便当场算哈希回填
            val expectedSize = addressToSize[hitKey] ?: addressToSize[uriString] ?: return AddressVerdict.NO_SIZE
            if (image.size == expectedSize) return AddressVerdict.CONFIRMED
            Log.d("MainViewModel", "地址命中但大小不符（疑似地址易主）：${image.name} uri=$uriString 期望=$expectedSize 实际=${image.size}")
            return AddressVerdict.SIZE_MISMATCH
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
