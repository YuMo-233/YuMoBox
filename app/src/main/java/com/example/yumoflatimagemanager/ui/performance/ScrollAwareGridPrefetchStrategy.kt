package com.example.yumoflatimagemanager.ui.performance

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.lazy.grid.LazyGridPrefetchScope
import androidx.compose.foundation.lazy.grid.LazyGridPrefetchStrategy
import androidx.compose.foundation.lazy.layout.LazyLayoutPrefetchState.PrefetchHandle
import androidx.compose.foundation.lazy.layout.NestedPrefetchScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/**
 * **按滚动档位收放的自定义预取策略**（对应 性能规范 §7.8「滚动期任务抑制清单」的
 * 「只准备两级 / 多限流器小配额」在 Compose 侧的等价物）。
 *
 * 背景：Compose 1.7 的 `LazyVerticalGrid` 支持通过 `rememberLazyGridState(prefetchStrategy=...)`
 * 接管预取。默认策略（`DefaultLazyGridPrefetchStrategy`）在滚动时**连续预取前方多条线**，
 * 这在图片列表里是有害的——每个被预取的格子都要走完整的组合+测量，而真正的瓶颈正是组合成本。
 *
 * 本项目此前已因为同样原因删掉了"Coil enqueue 方向预取"（ADR 0046），但**框架层默认预取一直没关**，
 * 它仍在极速滚动时为我们预组合前方内容。本策略把它也管起来：
 *
 * - **HOLD（极速）**：一条线都不预取。此时前方内容根本来不及显示，预取纯属浪费帧时间。
 * - **DEFERRED（中速）**：只预取**一条**线（即一行）。够让滚入时少一帧空白，又不会堆量。
 * - **LOAD（正常/停稳）**：交回默认行为的多线预取，保证慢滚与停下补图足够快。
 *
 * 为什么用"一条线"而不是文档里的"预载窗口跨度可配置"：Compose 的预取粒度就是行，
 * `scheduleLinePrefetch` 一次只排一行。跨度的语义在这里退化为"排几行"，故只做 0/1/默认三档。
 */
@OptIn(ExperimentalFoundationApi::class)
class ScrollAwareGridPrefetchStrategy(
    /** 返回当前滚动是否处于"高负载"（HOLD）。不预取。 */
    private val isHold: () -> Boolean,
    /** 返回当前是否为中速（DEFERRED）。只预取一行。 */
    private val isDeferred: () -> Boolean
) : LazyGridPrefetchStrategy {

    // 已排出的预取句柄：切换方向/停稳时统一取消，避免陈旧预取占着组合资源。
    private val activeHandles = mutableListOf<PrefetchHandle>()

    // 上一轮排出的锚点（item 索引）与方向。仅当"跨到新的一行/换方向"时才重排，
    // 否则每帧 onScroll 都取消重排会把尚未组合完的预取反复掐断，等于没预取。
    private var lastAnchorIndex = Int.MIN_VALUE
    private var lastForward = true

    // 注意：接口这三个方法都是「以 scope 为接收者的成员扩展函数」，
    // 因此必须写成 `override fun LazyGridPrefetchScope.onScroll(...)` 的形式。
    override fun LazyGridPrefetchScope.onScroll(
        delta: Float,
        layoutInfo: LazyGridLayoutInfo
    ) {
        if (isHold()) {
            cancelAll()
            lastAnchorIndex = Int.MIN_VALUE
            return
        }

        val visible = layoutInfo.visibleItemsInfo
        val anchorIndex = if (delta >= 0f) {
            visible.lastOrNull()?.index ?: return
        } else {
            visible.firstOrNull()?.index ?: return
        }
        val forward = delta >= 0f

        // 同一行内的小幅移动不重排；只有跨行或换方向才刷新预取窗口。
        if (forward == lastForward && anchorIndex == lastAnchorIndex && activeHandles.isNotEmpty()) {
            return
        }

        cancelAll()
        lastForward = forward
        lastAnchorIndex = anchorIndex
        scheduleNext(layoutInfo, delta, maxLines = if (isDeferred()) 1 else DEFAULT_PREFETCH_LINES)
    }

    override fun LazyGridPrefetchScope.onVisibleItemsUpdated(layoutInfo: LazyGridLayoutInfo) {
        // 可见项变化（滚入/滚出）时不额外排——交给 onScroll 按速度决定，避免停下后还在预取。
    }

    override fun NestedPrefetchScope.onNestedPrefetch(firstVisibleItemIndex: Int) {
        // 嵌套预取（如外层滚动容器带动）直接不管：图片列表不需要。
    }

    /**
     * 排出前方若干行的预取。
     *
     * 行号换算：网格里一"行" = [slotsPerLine] 个 item。`scheduleLinePrefetch(index)` 的语义是
     * "预取 index 所在那一行"，因此跨一行要按 item 索引加/减 [slotsPerLine]，落点落在目标行内即可。
     */
    private fun LazyGridPrefetchScope.scheduleNext(
        layoutInfo: LazyGridLayoutInfo,
        delta: Float,
        maxLines: Int
    ) {
        val last = layoutInfo.visibleItemsInfo.lastOrNull() ?: return
        val first = layoutInfo.visibleItemsInfo.firstOrNull() ?: return
        val slots = slotsPerLine(layoutInfo)
        // 向下滚（delta > 0）预取末尾之后；向上滚预取开头之前。
        val anchorIndex = if (delta >= 0f) last.index else first.index
        val forward = delta >= 0f
        val step = if (forward) slots else -slots
        // 目标索引 = 锚点 + 行步长 × 行序。向下越界时 scheduleLinePrefetch 自身会忽略，这里只防负数。
        for (line in 1..maxLines) {
            val target = (anchorIndex + step * line).coerceAtLeast(0)
            activeHandles += scheduleLinePrefetch(target)
        }
    }

    /**
     * 每行槽位数。
     *
     * 不能用 `visibleItemsInfo.size`——那是一屏可见的**总格子数**（4 列 × 6 行 = 24），
     * 拿它当行步长会把"向前预取一行"排到 6 行之后，目标行反而没预取到，白付组合成本。
     * 同一行的格子 y 偏移必然相同，故按 y 分组取最大组大小即列数；一屏只有一行时也成立。
     * （本项目只有纵向网格；若将来出现横向网格需改成按 x 分组。）
     */
    private fun slotsPerLine(layoutInfo: LazyGridLayoutInfo): Int =
        slotsPerVisibleLine(layoutInfo.visibleItemsInfo.map { it.offset.y })

    private fun cancelAll() {
        activeHandles.forEach { runCatching { it.cancel() } }
        activeHandles.clear()
    }

    companion object {
        /**
         * 正常档预取行数。
         *
         * 取 2 而不是框架默认的更多：图片格子组合成本高，2 行足够覆盖滚入前的一帧空窗，
         * 再多就会在"刚停稳"时和真实可见格子的解码抢资源（这正是 ADR 0046 记录的饥饿模式）。
         */
        private const val DEFAULT_PREFETCH_LINES = 2
    }
}

/**
 * 一屏可见项里**每一行有几个格子**（即列数）。
 *
 * 抽成顶层纯函数是为了能脱离 Compose 布局信息单测——这里曾有过一个真实缺陷：
 * 用 `visibleItemsInfo.size`（一屏总格子数，4 列 × 6 行 = 24）当行步长，
 * 于是"向前预取一行"实际排到了 6 行之后，目标行反而没预取。纯数学错误，
 * 只有直接对输入列表断言才测得出来。
 *
 * 同一行的格子 y 偏移必然相同，故按 y 分组取最大组大小即列数。
 * 只有一行可见时返回该行格子数；空列表返回 1（调用方保证非空，此处仅兜底）。
 * **仅适用于纵向网格**：横向网格的同行判定要看 x。
 */
internal fun slotsPerVisibleLine(offsetsY: List<Int>): Int {
    if (offsetsY.isEmpty()) return 1
    return offsetsY.groupingBy { it }.eachCount().values.max()
}

/**
 * 组合期创建与当前滚动档位绑定的预取策略。
 *
 * [modeProvider] 在每次预取回调时读取最新档位（不走 state 订阅，避免预取回调触发重组）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberScrollAwarePrefetchStrategy(
    modeProvider: () -> ScrollLoadMode
): LazyGridPrefetchStrategy {
    // 关键：策略对象必须**只创建一次且长期稳定**。`LazyGridState` 在首次构造时读取
    // prefetchStrategy，之后即使 Composable 传入新对象也不会替换（内部是 rememberSaveable）。
    // 因此这里用 rememberUpdatedState 让闭包始终读到最新档位，而策略实例本身保持不变。
    val latestProvider = rememberUpdatedState(modeProvider)
    return remember {
        ScrollAwareGridPrefetchStrategy(
            isHold = { latestProvider.value() == ScrollLoadMode.HOLD },
            isDeferred = { latestProvider.value() == ScrollLoadMode.DEFERRED }
        )
    }
}
