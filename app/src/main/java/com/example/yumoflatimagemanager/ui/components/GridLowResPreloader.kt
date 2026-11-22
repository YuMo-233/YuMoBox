package com.example.yumoflatimagemanager.ui.components

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.media.SimpleImageEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * **低清缩略图预取器（网格通用）**——"滚入即出图"的关键一环。
 *
 * 解决什么问题：新一格滚进视口时，清晰图（Coil 解码）与低清图（loadThumbnail）都是异步的，
 * 首帧两者皆空 → 画 MediaPlaceholder 浅色块（色度验收变体下即洋红）。本预取器在可视区
 * **前方按滚动速度自适应**提前把低清读进同步缓存，滚入那一帧即可画模糊真图。
 *
 * 为什么不会重演"方向预取堵队列"（ADR 0046）：低清走系统 ContentResolver.loadThumbnail，
 * **完全不占 Coil 的解码线程池**，因此不会像 Coil.enqueue（无请求优先级）那样饿死可见格子。
 *
 * 三处关键设计（都是实测倒逼出来的）：
 * 1. **常驻单采样协程 + 并发派发**。旧实现是"单协程逐个 await"，10 路许可实际只用到 1 路，
 *    吞吐约每帧 1 格；胶囊拖动每帧换半屏（约 20 格），永远追不上。现在采样循环只负责
 *    算窗口，取图用 [rememberCoroutineScope] 并发派发（并发度由 lowResThrottle 统一限流），
 *    用 [inFlight] 去重避免同一格重复入队。
 * 2. **窗口按速度自适应**：窗口 ≈ 0.35 秒行程，下限 6 行、上限 32 行。
 * 3. **消费 [GridPrefetchHint]**：胶囊跟手期宿主写入落点分数，预取器每 tick 先把落点行
 *    前方若干行推进队列（优先级最高），让瞬跳落地时那一屏已在缓存里。
 *
 * 用量控制：每 tick 最多派发 [MAX_IN_FLIGHT] 个在途任务；可视区内的格子交给格子自己取
 * （它们自己会走低清通路，且必须优先）。
 */
@Composable
fun GridLowResPreloader(
    gridState: LazyGridState,
    images: List<ImageItem>,
    columnCount: Int
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext ?: context }
    val scope = rememberCoroutineScope()
    // 与格子加载用同一目标尺寸，保证同步缓存 key 一致（key = "$model|$targetSize"）。
    // **screenWidthDp 必须进 key**：档位按屏宽推导，转屏后 Activity 不重建（configChanges），
    // 列数也可能不变；只以 columnCount 为 key 会把旧尺寸永久记住 → 预取写进旧尺寸缓存键，
    // 与格子新尺寸对不上，预取全部白做（滚入仍空白）。
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val targetSize = remember(columnCount, screenWidthDp) { SimpleImageEngine.getGridImageSize(columnCount) }

    LaunchedEffect(gridState, images, targetSize) {
        val inFlight = ConcurrentHashMap.newKeySet<String>()
        var prevFirst = -1
        var prevSampleMs = 0L
        var speedRowsPerSec = 0f
        var lastSpdLogMs = 0L
        while (isActive) {
            val info = gridState.layoutInfo.visibleItemsInfo
            if (info.isNotEmpty()) {
                val first = info.first().index
                val last = info.last().index
                val down = prevFirst < 0 || first >= prevFirst
                val nowMs = SystemClock.uptimeMillis()
                if (prevFirst >= 0 && prevSampleMs > 0) {
                    val dtMs = (nowMs - prevSampleMs).coerceAtLeast(1L)
                    val rowsMoved = kotlin.math.abs(first - prevFirst).toFloat() / columnCount
                    val inst = rowsMoved * 1000f / dtMs.toFloat()
                    // EMA 平滑：单帧抖动（瞬跳/组合卡顿）不直接放大窗口
                    speedRowsPerSec = speedRowsPerSec * 0.6f + inst * 0.4f
                }
                prevSampleMs = nowMs
                prevFirst = first

                // 诊断（仅 CHROMA 构建）：每 250ms 报一次实测行速与窗口，用来区分
                // 「胶囊跟手（有 0.2 屏/帧上限）」与「内容惯性 fling（无上限）」。
                if (com.example.yumoflatimagemanager.BuildConfig.CHROMA &&
                    nowMs - lastSpdLogMs >= 250L
                ) {
                    lastSpdLogMs = nowMs
                    com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log(
                        "ev=spd rps=${speedRowsPerSec.toInt()} first=$first vis=${info.size}"
                    )
                }

                val totalRows = (images.size + columnCount - 1) / columnCount
                val aheadRows = (speedRowsPerSec * 0.35f).toInt().coerceIn(6, 32)
                val behindRows = 2

                // 候选按优先级入有序集合：宿主进屏提示 > 前方窗口 > 后方窗口。
                // **进屏提示优先**：胶囊跟手是离散大跳（每次 scrollByPx 换掉约半屏），
                // 只能靠 layoutInfo 事后发现的话，那半屏 20 格的首帧必然落空。
                // 宿主在调用 scrollByPx 前已确切知道哪段索引要进屏，写进 hint；
                // 这里当帧就把它排在最前。不带提示时（普通慢滚）自然退化到速度窗口。
                // 排序规则见 [buildPrefetchCandidates]（抽成纯函数以便单测，见 PrefetchOrderTest）。
                val hintRange = if (GridPrefetchHint.fresh(300L)) {
                    val hFrom = GridPrefetchHint.targetFrom.coerceIn(0, images.size - 1)
                    val hTo = GridPrefetchHint.targetTo.coerceIn(0, images.size - 1)
                    hFrom..hTo
                } else null
                val candidates = buildPrefetchCandidates(
                    down = down,
                    first = first,
                    last = last,
                    columnCount = columnCount,
                    aheadRows = aheadRows,
                    behindRows = behindRows,
                    imagesSize = images.size,
                    hintRange = hintRange,
                    hintCap = columnCount * 24,
                )

                for (idx in candidates) {
                    if (!isActive) break
                    if (inFlight.size >= MAX_IN_FLIGHT) break
                    if (idx < 0 || idx >= images.size) continue
                    if (idx in first..last) continue // 可视区交给格子自己
                    val image = images[idx]
                    val key = image.uri.toString()
                    if (!inFlight.add(key)) continue
                    scope.launch(Dispatchers.IO) {
                        try {
                            // **必须带节流**：不节流时一 tick 就派 24 路并发 loadThumbnail，
                            // MediaStore 被打爆，单张耗时从十几 ms 涨到上百 ms，可视格子反而更晚
                            // 拿到低清（实测峰值不降反升、fmin 掉到 20）。许可池与格子共用，
                            // 并发度由 lowResThrottle 统一控制。
                            preloadLowResThumbnailThrottled(appContext, image.uri, targetSize)
                        } finally {
                            inFlight.remove(key)
                        }
                    }
                }
            }
            // 滚动/甩动中用 16ms≈一帧：每次移动后立刻把窗口推到新位置，跟手不掉队。
            // 静止时降频到 200ms：此时窗口不变、候选基本都在缓存里，没必要每帧读 layoutInfo + 查缓存；
            // 既省 CPU/唤醒又不影响落点语义（窗口不动，预取结果一致）。
            delay(if (gridState.isScrollInProgress) 16L else 200L)
        }
    }
}

/**
 * 同时在途的低清预取上限。
 *
 * 实际并发由 [lowResThrottle] 的许可数统一限流；这里只防止"窗口很大 + 取图很慢"时
 * 一下子堆出几百个协程对象。24 ≈ 两屏多的储备，足够覆盖一次瞬跳落点。
 */
private const val MAX_IN_FLIGHT = 24

/**
 * 低清预取候选格子的**排序纯函数**（从 [GridLowResPreloader] 抽出以便单测，见 PrefetchOrderTest）。
 *
 * 候选按优先级入有序集合，方向无关地"距视口由近及远"：
 * 1. **进屏提示优先**：宿主在 scrollByPx 前写的落点区间当帧排在最前（胶囊跟手是离散大跳）。
 * 2. **前方窗口**：向下滚 = 可见末行之下 [aheadRows] 行；向上滚 = 可见首行之上 [aheadRows] 行。
 *    入队方向保证近端在队首——固定升序会让向上滚的队首变成窗口最远端，真正下一帧进屏的行
 *    落在 MAX_IN_FLIGHT 截断线之外（实测上甩洋红峰值 18 > 下甩 11 的来源）。
 * 3. **后方窗口**：已滚过的行，方向同理。
 *
 * 越界索引（< 0 或 ≥ [imagesSize]）被过滤，可视区内的格子由调用方自行排除（不进候选）。
 */
internal fun buildPrefetchCandidates(
    down: Boolean,
    first: Int,
    last: Int,
    columnCount: Int,
    aheadRows: Int,
    behindRows: Int,
    imagesSize: Int,
    hintRange: IntRange? = null,
    hintCap: Int = columnCount * 24,
): List<Int> {
    val candidates = LinkedHashSet<Int>()
    if (hintRange != null) {
        // 最多取 hintCap 个，防止异常大区间把许可全吃掉
        var n = 0
        for (idx in hintRange) {
            if (n++ >= hintCap) break
            candidates += idx
        }
    }
    val aheadStartRow = if (down) last / columnCount + 1 else first / columnCount - aheadRows
    val aheadEndRow = if (down) last / columnCount + aheadRows else first / columnCount - 1
    if (down) {
        for (row in aheadStartRow..aheadEndRow) {
            val base = row * columnCount
            for (c in 0 until columnCount) candidates += base + c
        }
    } else {
        for (row in aheadEndRow downTo aheadStartRow) {
            val base = row * columnCount
            for (c in 0 until columnCount) candidates += base + c
        }
    }
    val behindStartRow = if (down) first / columnCount - behindRows else last / columnCount + 1
    val behindEndRow = if (down) first / columnCount - 1 else last / columnCount + behindRows
    if (down) {
        for (row in behindEndRow downTo behindStartRow) {
            val base = row * columnCount
            for (c in 0 until columnCount) candidates += base + c
        }
    } else {
        for (row in behindStartRow..behindEndRow) {
            val base = row * columnCount
            for (c in 0 until columnCount) candidates += base + c
        }
    }
    return candidates.filter { it >= 0 && it < imagesSize }.toList()
}
