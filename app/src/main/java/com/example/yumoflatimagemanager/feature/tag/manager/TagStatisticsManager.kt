package com.example.yumoflatimagemanager.feature.tag.manager

import android.util.Log
import com.example.yumoflatimagemanager.data.local.TagStatistics
import com.example.yumoflatimagemanager.data.model.TagFileManager
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.feature.tag.state.TagState
import com.example.yumoflatimagemanager.media.MediaContentManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 标签统计管理器
 * 负责标签统计信息的计算、缓存和批量更新。
 *
 * 失效机制（ADR 0014）：事件驱动——任何标签数据落盘（仓库落盘（writeTagData / deleteTag /
 * clearCache 都会 emit tagChanges）即作废全部统计缓存，并重算"当前可见"的标签
 * （以 TagState 中已有统计数字的标签为可见性代理），不做全量预计算。
 * 缓存仅承担去抖/去重职责，不再是真相的来源；手动 clear 各变更点逐个补救的旧模式已废除。
 *
 * 统计口径（ADR 0014）：一律按内容哈希计数，地址只是哈希的映射线索，遗留 mediaPaths 不参与。
 */
class TagStatisticsManager(
    private val tagRepo: TagRepository,
    private val mediaContentManager: MediaContentManager,
    private val tagState: TagState,
    private val scope: CoroutineScope
) {
    // 统计缓存：仅作去抖/去重（去重 = 避免对同一标签并发重复计算），真相以事件驱动的重算为准
    private val tagStatisticsCache = mutableMapOf<Long, TagStatistics>()
    private val statisticsUpdateJobs = mutableMapOf<Long, Job>()

    init {
        startObservingTagChanges()
    }

    // ==================== 事件驱动失效（ADR 0014） ====================

    /**
     * 订阅标签数据落盘通知：数据一变，缓存作废、可见标签重算。
     * debounce 合并批量写盘（一次批量打标会产生一串 writeTag 事件）。
     */
    private fun startObservingTagChanges() {
        scope.launch {
            tagRepo.tagChanges
                .debounce(300)
                .collect {
                    // 在途计算一并作废，防止把变更前的旧值写回 TagState（旧双缓存互踩的根因）
                    statisticsUpdateJobs.values.forEach { it.cancel() }
                    statisticsUpdateJobs.clear()
                    tagStatisticsCache.clear()

                    // 只重算可见标签：TagState 中已有统计数字的标签 = 正在被 UI 展示的标签；未分类恒算
                    val visibleIds = (tagState.tagStatistics.keys + listOf(-1L)).distinct()
                    updateTagStatisticsBatch(visibleIds)
                }
        }
    }

    // ==================== 统计信息更新 ====================

    /**
     * 更新标签统计信息（缓存命中则直接回填，未命中才计算；缓存作废只由 tagChanges 事件驱动）
     */
    fun updateTagStatistics(tagId: Long) {
        // 取消之前的更新任务，避免重复计算
        statisticsUpdateJobs[tagId]?.cancel()

        // 缓存去重：已有结果直接回填 TagState（不重算）
        val cachedStats = tagStatisticsCache[tagId]
        if (cachedStats != null) {
            tagState.updateTagStatistic(tagId, cachedStats)
            return
        }

        // 对于未分类标签，确保媒体内容已加载
        if (tagId == -1L) {
            mediaContentManager.loadAllMedia()
        }

        // 异步计算统计信息
        val job = scope.launch(Dispatchers.IO) {
            try {
                val statistics = if (tagId == -1L) {
                    // 为"未分类"标签创建虚拟统计
                    calculateUntaggedStatistics()
                } else {
                    tagRepo.getTagStatistics(tagId)
                }

                // 更新缓存
                tagStatisticsCache[tagId] = statistics

                // 在主线程更新UI
                withContext(Dispatchers.Main) {
                    tagState.updateTagStatistic(tagId, statistics)
                }
            } catch (e: Exception) {
                // 只在非取消异常时记录错误日志
                if (e !is kotlinx.coroutines.CancellationException) {
                    Log.e("TagStatisticsManager", "更新标签统计信息失败：$tagId", e)
                }
                // 取消异常是正常行为，不需要记录
            } finally {
                statisticsUpdateJobs.remove(tagId)
            }
        }

        statisticsUpdateJobs[tagId] = job
    }

    /**
     * 计算未分类标签的统计信息
     */
    private suspend fun calculateUntaggedStatistics(): TagStatistics {
        // 必须转 HashSet：getAllTaggedMediaPaths() 返回 List（真机可达 8000+ 地址），
        // 下面用它做逐张 membership 判断。List.contains 是 O(n) 线性扫描，
        // 与 9000+ 张图相乘 = 数千万次字符串比较（实测单次「未分类」重算 239 秒，
        // 霸占 IO 线程池拖垮后续所有过滤）。HashSet 降到 O(1)，整体 O(n+m)。
        val taggedPathSet = tagRepo.getAllTaggedMediaPaths().toHashSet()
        // 获取所有媒体内容，而不仅仅是当前相册的图片
        val allMediaImages = mediaContentManager.allImages + mediaContentManager.allVideos
        val allImagePaths = allMediaImages.map { it.uri.toString() }
        val untaggedPaths = allImagePaths.filter { it !in taggedPathSet }
        return TagStatistics(
            tagId = -1L,
            directImageCount = untaggedPaths.size,
            totalImageCount = untaggedPaths.size,
            referencedCount = 0
        )
    }

    /**
     * 批量更新标签统计信息。
     *
     * 旧实现是「每 5 个 delay(100)」+「每个标签单独回写 TagState」：
     * 174 个标签光排队就要 3.4 秒，写回又触发 174 轮抽屉重组。
     * 现在改为：顺序计算（共享同一份标签快照，单次遍历），最后一次写回。
     */
    fun updateTagStatisticsBatch(tagIds: List<Long>) {
        scope.launch(Dispatchers.IO) {
            val computed = mutableMapOf<Long, TagStatistics>()

            for (tagId in tagIds.distinct()) {
                if (!isActive) return@launch

                val cachedStats = tagStatisticsCache[tagId]
                if (cachedStats != null) {
                    computed[tagId] = cachedStats
                    continue
                }

                if (tagId == -1L) {
                    mediaContentManager.loadAllMedia()
                }

                try {
                    val statistics = if (tagId == -1L) {
                        calculateUntaggedStatistics()
                    } else {
                        tagRepo.getTagStatistics(tagId)
                    }
                    tagStatisticsCache[tagId] = statistics
                    computed[tagId] = statistics
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("TagStatisticsManager", "更新标签统计信息失败：$tagId", e)
                }
            }

            if (computed.isNotEmpty()) {
                // 一次合并写回：只触发一轮重组
                withContext(Dispatchers.Main) {
                    tagState.updateTagStatistics(tagState.tagStatistics + computed)
                }
            }
        }
    }

    /**
     * 智能批量更新标签统计信息 - 只更新未缓存的（进页面的兜底重算入口）
     */
    fun updateTagStatisticsBatchIfNeeded(tagIds: List<Long>) {
        scope.launch(Dispatchers.IO) {
            // 过滤出未缓存的标签ID
            val uncachedTagIds = tagIds.filter { tagId ->
                !tagStatisticsCache.containsKey(tagId) && !statisticsUpdateJobs.containsKey(tagId)
            }

            if (uncachedTagIds.isNotEmpty()) {
                Log.d("TagStatisticsManager", "需要更新 ${uncachedTagIds.size} 个标签的统计信息")
                updateTagStatisticsBatch(uncachedTagIds)
            } else {
                Log.d("TagStatisticsManager", "所有标签统计信息已缓存，跳过更新")
            }
        }
    }

    /**
     * 更新所有标签的统计信息
     */
    fun updateAllTagStatistics() {
        scope.launch(Dispatchers.IO) {
            try {
                // 惰性回收检查：顺带处理过期删除档案（图片复活则保留标签，确认消失则解绑）
                runCatching {
                    com.example.yumoflatimagemanager.data.model.TagRecycleManager.performLazyRecycleCheck(
                        tagRepo = tagRepo,
                        liveMedia = (mediaContentManager.allImages + mediaContentManager.allVideos + mediaContentManager.allPrivateImages)
                            .map { com.example.yumoflatimagemanager.data.model.TagRecycleManager.LiveMedia(it.uri.toString(), it.size) }
                    )
                }

                // 获取所有标签ID
                val allTags = tagRepo.getAllTags().first()
                val allTagIds = allTags.map { it.id } + listOf(-1L) // 包括未分类标签

                // 批量更新统计信息
                updateTagStatisticsBatch(allTagIds)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /**
     * 清理统计信息缓存（整体重置用；常规失效走 tagChanges 事件，不需要手动调用）
     */
    fun clearTagStatisticsCache() {
        tagStatisticsCache.clear()
        statisticsUpdateJobs.values.forEach { it.cancel() }
        statisticsUpdateJobs.clear()
    }

    /**
     * 清理特定标签的统计信息缓存并级联父标签（保守兜底入口；常规失效走 tagChanges 事件）
     */
    fun clearTagStatisticsCacheForTag(tagId: Long) {
        tagStatisticsCache.remove(tagId)
        statisticsUpdateJobs[tagId]?.cancel()
        statisticsUpdateJobs.remove(tagId)

        // 立即重新计算该标签的统计信息
        updateTagStatistics(tagId)

        // 异步更新所有父标签的统计信息（包括引用父标签）
        scope.launch(Dispatchers.IO) {
            try {
                // 获取所有父标签ID（包括直接父标签和引用父标签）
                val parentTagIds = tagRepo.getParentTagIds(tagId)

                // 递归更新所有父标签的统计信息
                parentTagIds.forEach { parentTagId ->
                    // 清除父标签的缓存
                    tagStatisticsCache.remove(parentTagId)
                    statisticsUpdateJobs[parentTagId]?.cancel()
                    statisticsUpdateJobs.remove(parentTagId)

                    // 重新计算父标签的统计信息
                    updateTagStatistics(parentTagId)
                }
            } catch (e: Exception) {
                Log.e("TagStatisticsManager", "更新父标签统计信息失败", e)
            }
        }
    }
}
