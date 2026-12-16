package com.example.yumoflatimagemanager.ui.components

import android.content.Context
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.media.DecodeThrottle
import com.example.yumoflatimagemanager.ui.performance.PerfCellLog
import com.example.yumoflatimagemanager.ui.performance.ScrollLoadMode
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.roundToInt

/**
 * 首页封面格的目标尺寸算式（预热与布局共用同一套常量）。
 *
 * 为什么需要它：封面预热要赶在网格组合**之前**开始解码，那时 [AlbumCard] 里的
 * `BoxWithConstraints` 还没跑，拿不到实测约束，只能按屏幕尺寸反推格子大小。
 * 而缓存键是 `model|targetSize` —— 反推值只要与布局实测值差 1px，键就对不上、预热全部白做。
 * 所以下面四个常量与 AlbumCard / AlbumsScreen 的布局参数必须同步修改：
 * 卡片固定高 160dp，封面区与文字区 0.65 / 0.35 分；网格左右各 16dp 内边距、列间距 12dp。
 *
 * 校验方式：`setprop log.tag.PerfCell DEBUG` 后冷启动，日志里
 * `cover_prewarm ... target=…` 应与 `cell_sharp_ms ... size=…` 的 size 相同。
 */
internal object AlbumCoverMetrics {
    private const val CARD_HEIGHT_DP = 160f
    private const val COVER_WEIGHT = 0.65f
    private const val GRID_H_PADDING_DP = 16f
    private const val GRID_SPACING_DP = 12f

    fun coverTargetPx(spanCount: Int, widthPx: Int, density: Float): Int {
        val span = spanCount.coerceAtLeast(1)
        val usable = widthPx - GRID_H_PADDING_DP * 2f * density
        val cellPx = (usable - GRID_SPACING_DP * (span - 1) * density) / span
        val coverHeightPx = CARD_HEIGHT_DP * COVER_WEIGHT * density
        return maxOf(cellPx, coverHeightPx).roundToInt().coerceAtLeast(1)
    }
}

/**
 * 冷启动首屏封面预热：在网格组合开始前，把首屏那几张封面先解出来塞进同步缓存。
 *
 * 为什么值得单独做：冷启动时主线程被首帧组合独占约 0.4s，封面格自己的解码要等组合完
 * 才开始，也就是"组合 → 解码 → 再等一帧"三段串行。这段时间线里主线程与 IO 是空转的，
 * 预热把解码搬到主线程背后的 IO 线程上跑，网格组合时 [PixelArtAsyncImage] 的同步缓存
 * 直接命中 → 封面与首帧同帧落地，省掉尾部那一段。
 *
 * 只预热"确定会出现在首屏"的图：首屏 = 主要相册（MAIN/GROUPED）前两行，取
 * `spanCount * 2` 张。"所有"相册卡（拼图）与"视频"卡（抽帧）不在此路径上，跳过；
 * 极端长条图由 [prewarmDecodedCover] 内部跳过（留给组合期的区域解码，避免画质退化）。
 *
 * 失败一律静默：预热只是抢时间，没抢到就退回原来的异步路径，行为与预热前完全一致。
 */
internal suspend fun prewarmFirstScreenCovers(
    context: Context,
    albums: List<Album>,
    spanCount: Int,
) {
    val metrics = context.resources.displayMetrics
    val targetPx = AlbumCoverMetrics.coverTargetPx(
        spanCount = spanCount,
        widthPx = metrics.widthPixels,
        density = metrics.density,
    )
    // 首屏顺序 = 网格顺序 = 主要相册（MAIN/GROUPED）在前、自定义/云相册（CUSTOM/CLOUD）在后，
    // 与 AlbumLoadManager.updateAlbumsFromCache 的分组一致。**必须含自定义相册**：
    // 实测首屏最后一排恰恰是自定义相册，它们只能排在宽档许可的第二波才解出来，
    // 是"等全部封面"最晚到位的那批。
    val ordered = albums.filter { it.type == AlbumType.MAIN || it.type == AlbumType.GROUPED } +
        albums.filter { it.type == AlbumType.CUSTOM || it.type == AlbumType.CLOUD }
    val wanted = spanCount.coerceAtLeast(1) * 2
    val withCover = albums.count { it.coverUri != null }
    val covers = ordered.asSequence()
        // "所有"是 2×2 拼图（取的是图片列表前 4 张）、"视频"要抽首帧，都不是普通封面解码路径
        .filter { it.id != "all" && it.id != "video" }
        .mapNotNull { album -> album.coverUri?.takeIf { FastLocalThumbDecoder.isLocalScheme(it.scheme) } }
        .take(wanted)
        .toList()
    if (covers.isEmpty()) return

    val startedAt = android.os.SystemClock.uptimeMillis()
    // 计数走「每路返回自己的结果 + 汇总」，不用共享变量自增：这里跑在 `Dispatchers.IO`
    // 上（调用方是 `launch(Dispatchers.IO)`），多个线程同时 `done += 1` 会丢计数，
    // 日志里的 done 会低于真实预热张数——排查"预热是否生效"时那个数字就是唯一的凭据。
    val done = coroutineScope {
        covers.map { uri ->
            async {
                // 与网格共用同一套宽档许可：预热不额外放大并发，避免把 IO/解码线程占满后
                // 反而拖慢马上要跑的首帧组合。
                runCatching {
                    DecodeThrottle.withDecodePermit(ScrollLoadMode.LOAD) {
                        prewarmDecodedCover(context, uri, targetPx)
                    }
                }.getOrDefault(false)
            }
        }.awaitAll().count { it }
    }
    PerfCellLog.log {
        "cover_prewarm target=$targetPx albums=${albums.size} withCover=$withCover " +
            "wanted=${covers.size} done=$done cost=${android.os.SystemClock.uptimeMillis() - startedAt}"
    }
}
