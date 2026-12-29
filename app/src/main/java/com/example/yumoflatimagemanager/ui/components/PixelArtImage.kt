/*
This Source Code Form is subject to the terms of the Apache Public License,
ver. 2.0. If a copy of the Apache 2.0 was not distributed with this file, You can
obtain one at

                    https://www.apache.org/licenses/LICENSE-2.0

Copyright (c) 2025 YuMo
*/
package com.example.yumoflatimagemanager.ui.components

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.SystemClock
import androidx.collection.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.media.SizeTierTable
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.media.DecodeThrottle
import com.example.yumoflatimagemanager.media.SimpleImageEngine
import com.example.yumoflatimagemanager.ui.performance.PerfCellLog
import com.example.yumoflatimagemanager.ui.performance.ScrollLoadMode
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

// 判断长宽比"值得特判"的阈值：达到该比例后 Coil FIT 正方形解码会把短边压到显糊。
// 取 2.0：16:9/4:3 等常规照片(≤1.78)不会命中，常见整屏截图(≈2.1~2.2)会命中。
private const val STRIP_ASPECT_RATIO = 2f

// 长条图中心区域解码的小型复用缓存（Coil 只缓存 FIT 整图结果，区域解码结果需自行缓存，
// 否则反复进出屏时每格都重新 region-decode，快滚会卡）。按字节计容量，避免撑爆内存。
private val stripRegionCache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
}

// 源图最短边缓存：避免每格/每次封面都重复读文件头。key = model.toString()
private val sourceShortSideCache = LruCache<String, Int>(512)

/**
 * **已解码位图的同步缓存**——消除滚动闪白的关键。
 *
 * 为什么必须有它：本组件用 `LaunchedEffect` + `withContext(IO)` 异步取图，**首帧永远是占位**，
 * 哪怕图早已解过、就在 Coil 内存缓存里。慢速滚动每滚出一行，新格子首帧必闪一下占位。
 * Coil 官方 `AsyncImage` 无此问题，是因为它在**组合期同步**读内存缓存命中即画。
 *
 * 这里照同样思路：把解码好的 ImageBitmap 以 (model|targetSize) 为键存进一个按字节计的有界
 * LRU（约 48 张网格图容量）。组合期 `remember` 初始化时**同步**查这张表，命中则首帧直接画图，
 * 零闪。未命中才走异步解码（首次进入某区域，此时占位/低清垫底是合理的）。
 *
 * 容量取 32MB：网格格约 338px → 单张 RGBA ≈ 0.45MB，约容 70 张（覆盖当前视口 ±1 屏）。
 */
private val decodedBitmapCache = object : LruCache<String, ImageBitmap>(32 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap): Int =
        value.width * value.height * 4
}

private fun decodedCacheKey(model: Any?, targetSize: Int?): String = "$model|$targetSize"

/**
 * 把某个 model 在所有目标尺寸下的自建缓存条目全部作废。
 *
 * 删除/移动/重命名图片后必须调用：自建缓存是按 `model|targetSize` 存的，
 * 光清 Coil 那两层不够——同步缓存命中时**首帧直接出图**，会让已经删掉的图片再出现一次。
 * 只按 model 前缀扫，不依赖调用方知道当前格位用的哪个尺寸档。
 */
internal fun invalidateImageCachesFor(model: Any?) {
    if (model == null) return
    val text = model.toString()
    fun <V : Any> evictMatching(cache: LruCache<String, V>) {
        cache.snapshot().keys
            .filter { cacheKeyBelongsTo(it, text) }
            .forEach { cache.remove(it) }
    }
    evictMatching(decodedBitmapCache)
    evictMatching(thumbBitmapCache)
    evictMatching(stripRegionCache)
    sourceShortSideCache.remove(text)
}

/**
 * 某条缓存键是否属于 [modelText] 这张图（纯字符串判定，无缓存依赖，便于单测）。
 *
 * 三种键形态各有来历，改这里必须与写入侧同步：
 * - `model|size`：清晰图 / 低清缩略图（[decodedCacheKey]）
 * - `model#size`：长条图中心方形区域解码（历史写法，分隔符与上面不一致）
 * - `model`：源图短边探测（只按 model 存，不带尺寸）
 *
 * 用"前缀 + 分隔符"而不是 `startsWith(model)` 裸匹配：URI 之间有前缀包含关系
 * （`content://a/1` 与 `content://a/10`），裸匹配会把别的图的缓存一起清掉。
 */
internal fun cacheKeyBelongsTo(key: String, modelText: String): Boolean {
    if (key == modelText) return true
    if (!key.startsWith(modelText)) return false
    val sep = key.getOrNull(modelText.length)
    return sep == '|' || sep == '#'
}

/**
 * 同步读取「该图已解码好的位图」：优先清晰图缓存，其次低清缩略图缓存；都没有返回 null。
 *
 * 供极速滚动档的降级格子用（[com.example.yumoflatimagemanager.ui.components.SimplifiedImageCard]）。
 * 纯内存查表，不做 IO、不触发解码，因此可以在组合期安全调用。
 */
internal fun cachedImageFor(model: Any?, targetSize: Int?): ImageBitmap? {
    val key = decodedCacheKey(model, targetSize)
    return decodedBitmapCache.get(key) ?: thumbBitmapCache.get(key)
}

/** 大图页只借用网格缓存，不扫描整个缓存，也不回收共享位图。 */
internal fun cachedViewerPreview(uri: Uri): Bitmap? {
    for (columns in 2..8) {
        val size = SizeTierTable.gridPx(columns)
        val bitmap = cachedImageFor(uri, size)?.asAndroidBitmap() ?: continue
        // 超长图的中心裁片不代表整张照片。
        if (!bitmap.isRecycled && stripRegionCache.get("$uri#$size") !== bitmap) return bitmap
    }
    return null
}

/**
 * **低清缩略图同步缓存**——慢速滚动零闪的第二块拼图。
 *
 * 上一块（[decodedBitmapCache]）只救"看过的图"。**首次进入视口的图**首帧仍两手空空：
 * 清晰图靠 Coil 异步解码、低清图靠 loadThumbnail 异步读取，都要 1~2 帧才回来 → 那一两帧画的是
 * [MediaPlaceholder] 浅色块，即用户感知的"白一下"。
 *
 * 解法：把低清缩略图也缓存起来，并支持**预取前方一屏**。滚入瞬间若该图的低清已就绪，
 * 首帧直接画出模糊真图（观感：模糊→瞬间清晰，验收允许），彻底消除浅色块空窗。
 *
 * 容量 16MB：系统缩略图是小图（约 targetSize²，常 <200KB），可容上百张。
 */
// 56MB：3 列 405px 档单张 656KB → 约 87 张 ≈ 两屏。此前 16MB 只装得下 ~25 张，
// 而一屏 40 格——落点屏预热塞到最后会把自己先备好的挤掉（LRU 自驱逐），
// 跳过去首帧照样满屏洋红（实测洋红峰值恒 = 屏容 的根因之一）。
private val thumbBitmapCache = object : LruCache<String, ImageBitmap>(56 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
}

/**
 * 低清缩略图（系统 [ContentResolver.loadThumbnail]）并发许可池。
 *
 * 低清与清晰图解码是两条独立成本：低清跨进程取系统已生成的小图（P50 约 10~30ms，见
 * docs/perf/image-loading.md），不占 Coil 解码线程池；清晰图是本地大图直解（P50 40~140ms）。
 * 极速滚动（HOLD）档不再给清晰解码放行，但仍允许低清并发——把"甩动时新格子画纯占位色"
 * 降级成"画模糊真图"（五级视觉降级管线的低清一级），观感远好于占位色。
 *
 * 6 路：甩动时一屏 12~20 格同时进组合，2 路会让后进队列的格子等到滚出屏幕才轮到；
 * 低清是跨进程取图（系统缩略图服务），加并发主要压的是 binder/服务端，不是本进程 CPU，
 * 实测 6 路下甩动帧率仍为 62.5fps（见 docs/perf/acceptance-report.md）。许可可取消，
 * 滚走的格子直接退队，不浪费。
 */
// 10 路：低清缩略图单张读盘/读 MediaStore 仅几 ms，10 路不会压垮 MediaStore
//（实测 30+ 路无节流才致清零 2.9s→5.7s）。6 路在胶囊瞬跳 40 格同时进屏时
// 排队尾格要等 3~4 轮，洋红峰值 ~12 格；10 路把排队压到 1~2 轮。
internal val lowResThrottle = kotlinx.coroutines.sync.Semaphore(10)

// 私密照片没有系统缩略图。单独限制采样并发，不占用可见格的清晰解码许可。
// 可视区保留一路，避免已上屏的格子排在几十个屏外预取任务之后。
private val filePrefetchPermit = kotlinx.coroutines.sync.Semaphore(1)
private val fileVisiblePermit = kotlinx.coroutines.sync.Semaphore(1)
private val filePreviewLocks = Array(16) { kotlinx.coroutines.sync.Semaphore(1) }
private val previewExtensions = setOf("jpg", "jpeg", "png", "bmp", "webp", "gif", "heic", "heif", "avif")

private fun filePhoto(model: Any?): File? {
    val uri = model as? Uri ?: return null
    if (uri.scheme != ContentResolver.SCHEME_FILE) return null
    val file = File(uri.path ?: return null)
    return file.takeIf { it.extension.lowercase() in previewExtensions }
}

/**
 * 按系统内存压力释放本文件的三张自建缓存。
 *
 * 之前这三张表只靠"满了自然淘汰"，系统内存吃紧时不交还一字节——进程内 Coil 的 25% 堆
 * 会自己响应 `onTrimMemory`，而它们不会，于是压力全落在 Coil 那边被清空，滚回时反而更闪。
 *
 * 分级原则：**只丢重建便宜的**。低清缩略图、长条区域解码结果、源短边探测都重取一次就行；
 * 清晰图缓存是"滚回闪白"的唯一防线，只在极低档才砍一半（不是清空），保住当前视口。
 *
 * @param runningCritical 系统是否已进入 RUNNING_CRITICAL 及以下（即更严重的档位）。
 */
internal fun releaseImageCachesOnTrimMemory(runningCritical: Boolean) {
    // 低清层：重建代价 = 一次系统缩略图读取，先丢
    thumbBitmapCache.evictAll()
    stripRegionCache.evictAll()
    sourceShortSideCache.evictAll()
    if (runningCritical) {
        // 清晰图：只砍一半。全清会让当前可见格立刻重解码，反而更费内存带宽
        decodedBitmapCache.trimToSize(decodedBitmapCache.size() / 2)
    }
}

/** **仅 CHROMA 验收构建**：手动清低清缓存（调试按钮用），排除缓存残留干扰。 */
internal fun clearLowResThumbnailCache() {
    thumbBitmapCache.evictAll()
}

/**
 * 清空本文件全部自建位图缓存（四张 LRU）。仅供色度验收的"清缓存后首次加载"档使用。
 *
 * 与 [releaseImageCachesOnTrimMemory] 的分级释放不同：这里是**全清**，模拟用户清缓存后的冷态。
 * 只清内存表，不删磁盘缓存——磁盘层由调用方按目录清。
 */
internal fun clearChromaImageCaches() {
    decodedBitmapCache.evictAll()
    thumbBitmapCache.evictAll()
    stripRegionCache.evictAll()
    sourceShortSideCache.evictAll()
}

/**
 * 预取一张低清缩略图进 [thumbBitmapCache]，供**即将滚入视口**的格子首帧直接命中。
 *
 * 公开图片取系统缩略图，私密文件按小尺寸采样，结果只进内存。
 *
 * 已缓存清晰图/低清图则直接跳过。必须在 IO 线程调用（内部做磁盘读取）。
 */
internal fun preloadLowResThumbnail(context: Context, model: Any?, targetSize: Int?) {
    // 云端图（yumocloud://）没有 system thumbnail 可用，但它自己有一层 300x300 的磁盘
    // 缩略图缓存（云端已生成好的小图）：命中时只需一次解码，和本地 loadThumbnail 同级代价。
    // 不接这一层，云图在重新进屏时只能等网络，回摇/重进必现长占位（实测 180-270ms）。
    if (preloadCloudLowRes(context, model, targetSize)) return
    if (targetSize == null || targetSize <= 0) return
    val photo = filePhoto(model)
    if (photo == null && !canLoadSystemThumbnail(model, targetSize)) return
    val key = decodedCacheKey(model, targetSize)
    if (decodedBitmapCache.get(key) != null) return // 清晰图已在，无需低清
    if (thumbBitmapCache.get(key) != null) return   // 低清已缓存
    // 取不到的图（云图未下载、权限、坏文件）不要在预取循环里每帧重试一次：
    // 预取器是按帧跑的，一次失败会被无限重复，白烧 binder。近期失败过就跳过。
    val failKey = "${model}_$targetSize"
    val now = SystemClock.uptimeMillis()
    val lastFail = lowResFailAt[failKey]
    if (lastFail != null && now - lastFail < LOW_RES_RETRY_BACKOFF_MS) return
    val t0 = SystemClock.uptimeMillis()
    val low = runCatching {
        if (photo != null) {
            FastLocalThumbDecoder.decodeFile(photo.path, minOf(targetSize, 160), preview = true)?.bitmap
        } else {
            context.contentResolver.loadThumbnail(model as Uri, android.util.Size(targetSize, targetSize), null)
        }
    }.getOrNull()
    if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
        // 色度验收埋点：低清取图**实测耗时**。此前"单张十几毫秒"是假设值，
        // 拖动中洋红恒满屏说明真实耗时可能高一个数量级（新图要现场生成缩略图）。
        com.example.yumoflatimagemanager.ui.performance.ChromaProbe
            .log("ev=low_ms ms=${SystemClock.uptimeMillis() - t0} ok=${low != null} size=$targetSize")
    }
    if (low == null || low.isRecycled) {
        lowResFailAt.put(failKey, now)
        return
    }
    thumbBitmapCache.put(key, low.asImageBitmap())
}

/**
 * 云端图的低清层：直接用 [CloudThumbCache] 里已下载的网格档缩略图解码。
 *
 * 只读磁盘缓存、**不发起网络请求**——预取循环是按帧跑的，任何网络动作都会把队列堵死。
 * 磁盘未命中就当作本轮没有低清，交给格子自己的正常云图路径（Coil + Graph）。
 *
 * @return true 表示已处理（命中并写入低清缓存，或该 model 不是云图之外的失败态）。
 */
/**
 * 从磁盘取云图的低清位图（只读缓存、不联网）。非云图 / 未缓存 / 解码失败返回 null。
 *
 * 与 [preloadCloudLowRes] 使用同一份 [CloudThumbCache.SIZE_GRID] 文件，保证预取与格内取到同一张图。
 */
private fun loadCloudLowResFromDisk(
    context: Context,
    model: Any?,
    targetSize: Int?
): android.graphics.Bitmap? {
    if (targetSize == null || targetSize <= 0) return null
    val uri = model as? Uri ?: return null
    val remoteId = CloudUri.remoteIdOf(uri) ?: return null
    val eTag = com.example.yumoflatimagemanager.sync.media.CloudThumbIndex.eTagOf(remoteId)
    val file = com.example.yumoflatimagemanager.sync.media.CloudThumbCache
        .cached(context, remoteId, eTag, com.example.yumoflatimagemanager.sync.media.CloudThumbCache.SIZE_GRID)
        ?: return null
    return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
}

private fun preloadCloudLowRes(context: Context, model: Any?, targetSize: Int?): Boolean {
    if (targetSize == null || targetSize <= 0) return false
    val uri = model as? Uri ?: return false
    val remoteId = com.example.yumoflatimagemanager.data.CloudUri.remoteIdOf(uri) ?: return false
    val key = decodedCacheKey(model, targetSize)
    if (decodedBitmapCache.get(key) != null) return true
    if (thumbBitmapCache.get(key) != null) return true
    val eTag = com.example.yumoflatimagemanager.sync.media.CloudThumbIndex.eTagOf(remoteId)
    val file = com.example.yumoflatimagemanager.sync.media.CloudThumbCache
        .cached(context, remoteId, eTag, com.example.yumoflatimagemanager.sync.media.CloudThumbCache.SIZE_GRID)
        ?: return true   // 是云图但本地没有小图：交给格子走网络，本轮不预取
    val bmp = runCatching {
        BitmapFactory.decodeFile(file.absolutePath)
    }.getOrNull() ?: return true
    if (!bmp.isRecycled) thumbBitmapCache.put(key, bmp.asImageBitmap())
    return true
}

/**
 * 低清取图失败的短期退避表（防预取循环每帧重试同一张必失败的图）。
 *
 * 容量 512 应收全部"近期失败"的图；时间窗取 30 秒：足够跨过一次甩动/一次批次，
 * 又不会把"用户刚补好权限/云图刚下载完"的图长期拉黑。
 */
private const val LOW_RES_RETRY_BACKOFF_MS = 30_000L
private val lowResFailAt = object : LruCache<String, Long>(512) {}

/**
 * 带并发限流的低清预取（供图片格之外的调用方使用：视频格、预取器）。
 *
 * 为什么必须限流：进入相册的瞬间整屏 30+ 格同时发起 `loadThumbnail`，每次都走一次
 * MediaStore 跨进程往返。不限流时对方被压垮，单次耗时从十几毫秒涨到上百毫秒，
 * 首屏反而更晚填满（实测进入视频相册的清零耗时从 2.9s 涨到 5.7s）。
 * 限流后并发数与图片格一致，先到的先出图。
 *
 * 必须在 IO 线程调用（内部直接读盘）。
 */
/**
 * 把一张已经拿到的低清位图写入低清缓存（供视频格等自带取图渠道的调用方复用同一张表）。
 *
 * 与 [preloadLowResThumbnail] 共用 key（`model|targetSize`），所以图片格与视频格
 * 能互相命中；已存在清晰图的键不再覆盖，避免把清晰图挤掉。
 */
internal fun putLowResThumbnailCache(model: Any?, targetSize: Int?, bitmap: android.graphics.Bitmap) {
    if (bitmap.isRecycled) return
    val key = decodedCacheKey(model, targetSize)
    if (decodedBitmapCache.get(key) != null) return
    thumbBitmapCache.put(key, bitmap.asImageBitmap())
}

internal suspend fun preloadLowResThumbnailThrottled(
    context: Context,
    model: Any?,
    targetSize: Int?,
    visible: Boolean = false
) {
    if ((model as? Uri)?.scheme != ContentResolver.SCHEME_FILE) {
        lowResThrottle.withPermit { preloadLowResThumbnail(context, model, targetSize) }
        return
    }
    if (cachedImageFor(model, targetSize) != null) return
    val permit = if (visible) fileVisiblePermit else filePrefetchPermit
    permit.withPermit {
        // 两路碰到同一张图时，后到者复用已写入的缓存。固定数量的锁不持有路径。
        filePreviewLocks[model.hashCode().ushr(1) % filePreviewLocks.size].withPermit {
            preloadLowResThumbnail(context, model, targetSize)
        }
    }
}

/**
 * **落点屏预热（阻塞版）**：把落点那一屏（[rowsBefore] .. [rowsAfter] 行）的低清**取完再返回**。
 *
 * 胶囊瞬跳（scrollToItem）是"落地即整屏替换"：一屏 40 格在**同一帧**全部进入未加载态，
 * 洋红峰值恒为一屏满格就是这么来的。而落点行号在跳转**之前**就已确定（fraction → 行号），
 * 不必等落地后 onGloballyPositioned 才发现——跳之前先把落点屏的低清备齐（挂起、到超时
 * 上限即放行），落地首帧即真图。低清缓存命中时格子组合期同步取到（placeholderBitmap），
 * 不进异步队列。
 *
 * 超时兜底：某张图取失败/极慢时不能让跳转无限等，到点照样跳（那几格会是占位，但不会卡死手感）。
 *
 * 必须在协程内调用（内部 withContext(Dispatchers.IO)）。
 */
/**
 * 把索引区间展开成待预取格子列表（去越界、保序、去重）。
 *
 * 抽成纯函数是为了给「精确区间模式」做单测：拖动跟手每步只进几行，
 * 调用方直接给"本步即将进屏"的区间，函数只负责把它映射成格子下标，
 * **不扩窗、不重复、不越界**——扩窗会浪费许可拖慢本步，越界会抛。
 *
 * @return 待取格子下标，按区间顺序、已过滤 0 until imagesSize 之外
 */
internal fun collectRowRangeIndexes(
    imagesSize: Int,
    columnCount: Int,
    rowRange: IntRange
): List<Int> {
    if (columnCount <= 0 || imagesSize <= 0) return emptyList()
    if (rowRange.first > rowRange.last) return emptyList()
    val out = ArrayList<Int>(rowRange.last - rowRange.first + 1)
    for (idx in rowRange) {
        if (idx in 0 until imagesSize) out.add(idx)
    }
    return out
}

internal suspend fun prewarmRowsBlocking(
    context: Context,
    images: List<Any>,
    columnCount: Int,
    targetRow: Int,
    rowsBefore: Int = 1,
    rowsAfter: Int = 10,
    timeoutMs: Long = 260L,
    rowRange: IntRange? = null
) {
    if (columnCount <= 0 || images.isEmpty()) return
    val targetSize = SimpleImageEngine.getGridImageSize(columnCount)
    val totalRows = (images.size + columnCount - 1) / columnCount
    if (rowRange != null) {
        // **精确区间模式**：调用方（拖动跟手 preparePx）直接给出"本步即将进屏"的
        // 索引区间，不再按行窗口推算——拖动每步只进几行，按大窗口推算会把
        // 远处的格子也备一遍，浪费许可拖慢本步。
        val t0 = android.os.SystemClock.uptimeMillis()
        val prepared = java.util.concurrent.atomic.AtomicInteger(0)
        val dup = java.util.concurrent.atomic.AtomicInteger(0)
        withContext(Dispatchers.IO) {
            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                coroutineScope {
                    val jobs = ArrayList<Job>(64)
                    for (idx in collectRowRangeIndexes(images.size, columnCount, rowRange)) {
                        val item = images[idx]
                        val uri = (item as? com.example.yumoflatimagemanager.data.ImageItem)?.uri ?: item
                        jobs += launch {
                            val k = decodedCacheKey(uri, targetSize)
                            val fresh = thumbBitmapCache.get(k) == null && decodedBitmapCache.get(k) == null
                            preloadLowResThumbnailThrottled(context, uri, targetSize)
                            if (thumbBitmapCache.get(k) != null || decodedBitmapCache.get(k) != null) {
                                if (fresh) prepared.incrementAndGet() else dup.incrementAndGet()
                            }
                        }
                    }
                    jobs.forEach { it.join() }
                }
            }
        }
        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
            com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log(
                "ev=prep rows=${rowRange.last - rowRange.first + 1} prepared=${prepared.get()} dup=${dup.get()} ms=${android.os.SystemClock.uptimeMillis() - t0} idx=${rowRange.first}-${rowRange.last}"
            )
        }
        return
    }
    // **落点被列表尾部夹住时要往前补**：scrollToItem 落到末尾时 Lazy 无法把目标行顶到
    // 屏幕最上，实际可见的是「末尾往上 N 行」。若仍按 targetRow..targetRow+N 预热，
    // 末尾几轮只备到 1~2 行，落地照样满屏洋红（实测峰值恒 40 就是这个原因）。
    val clampedRow = targetRow.coerceIn(0, totalRows - 1)
    val wantRows = rowsBefore + rowsAfter + 1
    var fromRow = (clampedRow - rowsBefore).coerceAtLeast(0)
    var toRow = (clampedRow + rowsAfter).coerceAtMost(totalRows - 1)
    if (toRow - fromRow + 1 < wantRows) {
        // 顶部/尾部夹取后窗口不足一屏：整体朝有空间的一侧补齐
        val missing = wantRows - (toRow - fromRow + 1)
        val roomAfter = totalRows - 1 - toRow
        val roomBefore = fromRow
        if (roomAfter >= missing) toRow += missing
        else if (roomBefore >= missing) fromRow -= missing
        else {
            toRow = (fromRow + wantRows - 1).coerceAtMost(totalRows - 1)
            fromRow = (toRow - wantRows + 1).coerceAtLeast(0)
        }
    }
    if (fromRow > toRow) return
    val t0 = android.os.SystemClock.uptimeMillis()
    var prepared = 0
    var dup = 0
    withContext(Dispatchers.IO) {
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            // **并发派发**，不能串行 await：单张低清实测 p50=8ms，但一屏 30~40 格串行
            // 就要 260~320ms，必然撞超时——只备完小半屏就放行跳转，落地照样满屏洋红。
            // 并发后由 lowResThrottle(10 路) 统一限流，总耗时 ≈ 屏容/10 × 8ms ≈ 32ms。
            coroutineScope {
                val jobs = ArrayList<Job>(64)
                for (row in fromRow..toRow) {
                    val base = row * columnCount
                    for (c in 0 until columnCount) {
                        val item = images.getOrNull(base + c) ?: continue
                        val uri = (item as? com.example.yumoflatimagemanager.data.ImageItem)?.uri ?: item
                        jobs += launch {
                            val k = decodedCacheKey(uri, targetSize)
                            val fresh = thumbBitmapCache.get(k) == null && decodedBitmapCache.get(k) == null
                            preloadLowResThumbnailThrottled(context, uri, targetSize)
                            if (thumbBitmapCache.get(k) != null || decodedBitmapCache.get(k) != null) {
                                if (fresh) prepared++ else dup++
                            }
                        }
                    }
                }
                jobs.forEach { it.join() }
            }
        }
    }
    if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
        com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log(
            "ev=prep rows=${toRow - fromRow + 1} prepared=${prepared} dup=${dup} ms=${android.os.SystemClock.uptimeMillis() - t0} idx=${fromRow * columnCount}-${toRow * columnCount + columnCount - 1}"
        )
    }
}

/**
 * 把一个 model 在 [targetSize] 下的清晰图解好写进 [decodedBitmapCache]，供**组合期同步命中**。
 *
 * 唯一用途是冷启动首屏封面预热（见 [prewarmFirstScreenCovers]）：网格组合时缓存已在，
 * 封面与首帧同帧落地，省掉"组合完才开始解码、解完再等一帧"的尾巴。
 *
 * 与 [PixelArtAsyncImage] 内解码路径刻意保持的三点一致：
 * - 同样走 [FastLocalThumbDecoder]（本地 scheme、采样率、EXIF 旋转都相同，缓存内容等价）；
 * - 极端长条图**不入缓存**：组合期会为它补一次中心方形区域解码，预热版是整体压缩的
 *   低分辨率结果，写进去会让长条封面变糊——留给正常路径处理；
 * - 源短边一并预热，省掉组合期那次跨进程探测。
 *
 * @return 是否真的写入（已缓存、非本地 scheme、解不出来、极端长条都返回 false）
 */
internal fun prewarmDecodedCover(context: Context, model: Any?, targetSize: Int): Boolean {
    if (model == null || targetSize <= 0) return false
    val key = decodedCacheKey(model, targetSize)
    if (decodedBitmapCache.get(key) != null) return false
    val fast = FastLocalThumbDecoder.decode(context, model, targetSize) ?: return false
    val bitmap = fast.bitmap
    if (bitmap.isRecycled || isExtremeStrip(bitmap)) {
        if (!bitmap.isRecycled) bitmap.recycle()
        return false
    }
    if (fast.sourceShortSide > 0) sourceShortSideCache.put(model.toString(), fast.sourceShortSide)
    decodedBitmapCache.put(key, bitmap.asImageBitmap())
    return true
}

// 渐进显示（路线 A）：滚入即取系统低清缩略图垫底（延迟 0）。
// 用 0 而非延迟：快滚时格子只停留几十 ms，任何延迟都会让低清来不及出现、只剩偏白的静态底，
// 观感就是"白→图"。立刻取系统缩略图（走系统缓存，通常十几 ms）→ 滚入即有真实缩略图，清晰图随后淡入。
// 代价：缓存命中的图会"低清一闪再清晰"；但低清也是真图（非白底），观感远好于空白。
private const val LOW_RES_PLACEHOLDER_DELAY_MS = 0L
// 低清占位 → 清晰图 的交叉淡入时长（验收要求"200ms 内换清晰图"）。
private const val CLEAR_FADE_MS = 180

/**
 * 能否为该 model 取系统低清缩略图：仅本地 content:// 图片（API 29+ 才有 loadThumbnail），
 * 且已知目标尺寸。云图（yumocloud:// 由 CloudThumbCache 自管）、file://、无尺寸的大图预览一律不走。
 */
private fun canLoadSystemThumbnail(model: Any?, targetSize: Int?): Boolean {
    if (targetSize == null || targetSize <= 0) return false
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return false
    val uri = model as? Uri ?: return false
    return uri.scheme == ContentResolver.SCHEME_CONTENT
}

/** 一次解码流水线的产出。它在 IO 线程里被填好，整体搬回主线程一次，避免每项都回主线程一趟。 */
private class DecodeOutcome(
    val first: Bitmap?,
    val strip: Bitmap?,
    val sourceShort: Int?,
    val permitMs: Long,
    val decodeMs: Long,
    /** [first] 是否由本组件自己解出（true）还是 Coil 缓存持有（false）——只有自己解出的才能回收。 */
    val firstOwned: Boolean,
)

/**
 * 读取源图最短边（像素画判定要用"源图真实尺寸"，不能用解码后尺寸：
 * 16×16 像素画若被 Coil 放大解码到格尺寸，短边会越过阈值被判成普通照片→平滑模糊）。
 * 读取失败返回 null，调用方回退用解码后尺寸。
 */
private fun querySourceShortSide(context: Context, model: Any?): Int? {
    if (model == null) return null
    val key = model.toString()
    sourceShortSideCache.get(key)?.let { return it }
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    try {
        when (model) {
            is Uri -> when (model.scheme) {
                ContentResolver.SCHEME_CONTENT ->
                    context.contentResolver.openInputStream(model)?.use {
                        BitmapFactory.decodeStream(it, null, opts)
                    }
                ContentResolver.SCHEME_FILE -> BitmapFactory.decodeFile(model.path, opts)
                else -> null
            }
            is File -> BitmapFactory.decodeFile(model.absolutePath, opts)
            else -> null
        }
    } catch (e: Exception) {
        // 忽略：读不到源尺寸时按解码后尺寸判定
    }
    val short = if (opts.outWidth > 0 && opts.outHeight > 0) {
        min(opts.outWidth, opts.outHeight)
    } else null
    if (short != null) sourceShortSideCache.put(key, short)
    return short
}

/** 解码出的位图是否属于"极端长条"（Crop 正方形格时 Coil FIT 已把短边压没）。 */
private fun isExtremeStrip(bitmap: Bitmap): Boolean {
    val long = maxOf(bitmap.width, bitmap.height)
    val short = minOf(bitmap.width, bitmap.height)
    return short > 0 && long / short.toFloat() >= STRIP_ASPECT_RATIO
}

/**
 * 对极端长条图只解码"中心正方形区域"（Crop 到正方形网格时实际可见的就是这一块），
 * 让短边分辨率≈目标格尺寸，而不是把整条图 FIT 进小方块（短边只剩几像素→模糊）。
 *
 * 需要原图可 seek（文件/content fd）才能 region-decode；不可用则返回 null 走 Coil 兜底。
 * 注意：不处理 EXIF 旋转。竖拍照片多是 4:3 短条不会命中；能命中极端长条的（超长截图/长图）
 * 通常无 EXIF 方向，因此可忽略旋转差异。
 */
private fun decodeStripCenterSquare(context: Context, model: Any?, targetSize: Int): Bitmap? {
    if (targetSize <= 0) return null
    val cacheKey = (model?.toString().orEmpty()) + "#$targetSize"
    stripRegionCache.get(cacheKey)?.let { if (!it.isRecycled) return it }
    return try {
        val pfd = when (model) {
            is Uri -> when (model.scheme) {
                ContentResolver.SCHEME_CONTENT -> context.contentResolver.openFileDescriptor(model, "r")
                ContentResolver.SCHEME_FILE -> File(model.path.orEmpty()).takeIf { it.exists() }?.let {
                    android.os.ParcelFileDescriptor.open(it, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                }
                else -> null
            }
            is File -> android.os.ParcelFileDescriptor.open(model, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            else -> null
        } ?: return null

        try {
            val decoder = BitmapRegionDecoder.newInstance(pfd.fileDescriptor, false) ?: return null
            try {
                val w = decoder.width
                val h = decoder.height
                if (w <= 0 || h <= 0) return null
                // 中心正方形的边长 = 原图短边；格是正方形 + Crop，只显示这一块
                val side = min(w, h)
                // 目标解码边长 targetSize：inSampleSize 取 2 的幂，使 side/sample 尽量接近 targetSize 且不超 2 倍
                var sample = 1
                while (side / (sample * 2) >= targetSize && sample * 2 <= 256) sample *= 2
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val rect = Rect(
                    (w - side) / 2,
                    (h - side) / 2,
                    (w - side) / 2 + side,
                    (h - side) / 2 + side
                )
                val decoded = decoder.decodeRegion(rect, options)
                if (decoded != null && !decoded.isRecycled) {
                    stripRegionCache.put(cacheKey, decoded)
                }
                decoded
            } finally {
                decoder.recycle()
            }
        } finally {
            pfd.close()
        }
    } catch (e: Exception) {
        null
    }
}

fun isPixelArt(shortestSide: Int): Boolean {
    val threshold = ConfigManager.readAlbumConfig().pixelArtThreshold
    if (threshold < 0) return false
    if (threshold == 0) return true
    return shortestSide <= threshold
}

/**
 * 像素画兼容图片。
 *
 * 性能要点：刻意不用 SubcomposeAsyncImage —— 它在网格/封面高频进出时每次都要做一次
 * subcomposition（Compose 官方列为滚动列表反模式）。这里改用 Coil 的 [ImageRequest.execute]
 * 在 IO 线程直接拿解码结果，再按"是否像素画"在 Canvas 自绘：
 * - 像素画（源图最短边 ≤ 阈值，见 [querySourceShortSide] 说明）：FilterQuality.None（最近邻，无抗锯齿），
 *   小图放大后保留清晰像素格子（锯齿）；
 * - 普通图：FilterQuality.Low 平滑绘制，几何（Fit/Crop 居中）与原实现一致。
 *
 * 注意：像素画判定一律以源图真实短边为准，网格/封面各处一致，不再提供 forceSmooth 开关——
 * 之前封面用 forceSmooth=true 无条件禁用像素画，导致用户设置的像素画封面被平滑变糊。
 *
 * 加载中/出错/非 BitmapDrawable（如动图，网格滚动中开动画本就是卡顿源）留空占位。
 * 加载协程随 [LaunchedEffect] 取消而取消，不泄漏。
 */
@Composable
fun PixelArtAsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    targetSize: Int? = null,
    onLoaded: (() -> Unit)? = null,
    /**
     * 加载**结束**回调：无论解码成功还是最终失败都恰好触发一次（缓存命中即刻触发）。
     *
     * 与 [onLoaded] 的区别：[onLoaded] 只在**成功**时触发（预取器与 HOLD 档要把"已解码"当准入条件，
     * 不能被失败污染）；而这个回调给"等这张图落定"的调用方用——封面完成度埋点、拼图四格计数。
     * 没有它的话，一张解码失败的图会让"等全部封面"的一方永远等不到，只能靠超时兜底，
     * 指标就变成兜底时长而不是真实就位时长。
     *
     * 参数是**是否成功**：调用方要据此把失败格换成兜底图，否则那块永远是灰的，
     * 而"落定"又被算成已完成——指标好看、画面却没东西。
     *
     * HOLD 档（[allowNewDecode]=false）不发起解码，属"推迟"而非"结束"，不触发本回调。
     */
    onSettled: ((success: Boolean) -> Unit)? = null,
    // 磁盘缓存策略：默认 ENABLED（保持全量读写，兼容老调用方）；
    // 网格小图可传 READ_ONLY（不写磁盘，只读已有缓存），避免本地小图重复写盘放大 I/O
    diskCachePolicy: CachePolicy = CachePolicy.ENABLED,
    /**
     * 是否允许**发起新的解码**（默认允许）。
     *
     * 极速滚动（HOLD 档）时网格传 false：已解码的图（同步缓存命中）照常首帧直出，
     * 但**不再为没缓存的格子发起 Coil 解码 / 系统缩略图读取**。原因见 ADR 0047：
     * 极速滚过时一帧要进出几十格，每格都排一次解码会让 UI 线程与解码线程互相抢，
     * 帧时间被拉长 → 卡顿。滚动停稳（LOAD）后自动恢复 true，正常出图，不影响观感。
     * 这不是"跳过加载"——只是把加载推迟到停稳后，画质与最终结果完全一致。
     */
    allowNewDecode: Boolean = true,
    /**
     * 当前滚动档位，仅用于**解码并发限流**（[com.example.yumoflatimagemanager.media.DecodeThrottle]）。
     *
     * 与 [allowNewDecode] 的区别：`allowNewDecode` 是"要不要解"的开关（HOLD 直接不解），
     * 这个是"允许同时解几个"的配额。两者互补：停稳回落 LOAD 的那一瞬间十几格会同时想解，
     * 光靠开关挡不住，需要配额把并发压住，否则帧时间会被解码线程抢占。
     */
    decodeMode: ScrollLoadMode = ScrollLoadMode.LOAD
) {
    val context = LocalContext.current
    // **同步首帧**：组合期先查已解码缓存（命中即首帧出图，不闪）；未命中才 null → 走异步+占位。
    // 这是消除"滚动出来先白一下"的关键：此前首帧恒为 null（异步取图），每滚出一行必闪一次。
    var bitmap by remember(model, targetSize) {
        mutableStateOf(decodedBitmapCache.get(decodedCacheKey(model, targetSize)))
    }
    // 源图最短边：像素画判定基准。解码前后都可能触发重组，须作为 state 参与判定的正确性
    var sourceShortSide by remember(model, targetSize) { mutableStateOf<Int?>(null) }
    var loaded by remember(model, targetSize) { mutableStateOf(false) }
    var settled by remember(model, targetSize) { mutableStateOf(false) }
    // 渐进显示：清晰图未到时先垫一张系统低清缩略图（仅慢路径才产生，见下方说明）。
    // **同步首帧命中**：组合期直接查低清缓存，命中即首帧画模糊真图，不再闪浅色占位。
    var placeholderBitmap by remember(model, targetSize) {
        mutableStateOf(
            if (decodedBitmapCache.get(decodedCacheKey(model, targetSize)) == null)
                thumbBitmapCache.get(decodedCacheKey(model, targetSize)) else null
        )
    }
    // CHROMA 取证：组合期缓存命中情况（key 与预热侧同公式，若预热后落地仍洋红，
    // 这里能看出是 size 不一致还是时机问题）。
    if (com.example.yumoflatimagemanager.BuildConfig.CHROMA && bitmap == null && placeholderBitmap == null) {
        com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log(
            "ev=miss key=${model.toString().takeLast(28)} size=$targetSize"
        )
    }
    // 清晰图淡入透明度：默认 1（直接显示）；仅当此前垫过低清占位时从 0 淡入（crossfade）。
    // 用普通 state 而非 Animatable 的暂停/恢复，避免每格常驻一个可动画对象；见下方 LaunchedEffect。
    var clearAlpha by remember(model, targetSize) {
        mutableStateOf(if (bitmap == null && placeholderBitmap != null) 0f else 1f)
    }

    // ---- 验收埋点（默认关闭，`adb shell setprop log.tag.PerfCell DEBUG` 打开）----
    // enterAt 取"该格开始进入组合"的时刻。LazyGrid 会略微预组合视口外的行，所以这个起点
    // 比"像素真正出现在屏幕上"稍早，量出来偏保守（偏大），不会美化结果。
    val enterAt = remember(model, targetSize) { SystemClock.uptimeMillis() }
    // 首次进入组合时是否处于"极速滚动不发起新解码"的档位。这一档的等待主要是等滚动停稳，
    // 与"解码慢"是两回事，统计时必须分开，否则会把设计意图当成缺陷。
    val enteredDeferred = remember(model, targetSize) { !allowNewDecode }
    // 低清占位已在首帧就位（同步缓存命中）时，占位起点就等于进入组合的时刻。
    var placeholderShownAt by remember(model, targetSize) {
        mutableStateOf(if (placeholderBitmap != null) enterAt else 0L)
    }
    // 极速滚动档下"重新允许解码"的时刻。验收要求是'停稳后 300ms 内换清晰图'，
    // 拿进入组合的时刻当起点会把剩余滚动时间算进去，量出来虚高，所以单独记这一条。
    var decodeResumedAt by remember(model, targetSize) { mutableStateOf(0L) }
    LaunchedEffect(allowNewDecode) {
        if (allowNewDecode) decodeResumedAt = SystemClock.uptimeMillis()
    }
    // 每格只记一次：allowNewDecode 在 HOLD↔LOAD 之间来回切会让 LaunchedEffect 重启，
    // 重启时若清晰图已在缓存就会走进"命中分支"再打一条，同一格被记很多次，
    // 统计时把样本数放大成假的。首条即"用户第一次看到清晰图"，后续重复对验收无意义。
    var sharpLogged by remember(model, targetSize) { mutableStateOf(false) }
    // 排队等许可 vs 真正解码各花多久。两者混在一起看只能得出"慢"，分开才知道该动许可数
    // 还是动解码本身。permit_ms = 拿到限流许可耗时，decode_ms = 拿到许可到出图的耗时。
    var permitWaitMs by remember(model, targetSize) { mutableStateOf(-1L) }
    var decodeCostMs by remember(model, targetSize) { mutableStateOf(-1L) }
    // 「进入组合 → LaunchedEffect 协程真正开始执行」的延迟。滚动时主线程忙于组合/绘制，
    // 协程要排队才被调度；这一段既不是排队等许可也不是解码，不单独量就会在 ph_ms 里留下
    // 无法归因的空洞。多次重启时保留最后一次（即真正出图那次）的值。
    var schedMs by remember(model, targetSize) { mutableStateOf(-1L) }
    // 「该格真正被放置到屏幕上」的时刻。LazyGrid 会提前组合（预取）视口外的行，`enterAt`
    // 因此可能比用户看见这一格早几百毫秒；不区分就会把"还没上屏"的时间算成"占位停留"。
    // 放置只发生在真正参与布局时，故这个回调是可靠的"已上屏"信号。
    var placedAt by remember(model, targetSize) { mutableStateOf(0L) }
    fun logSharpArrival() {
        if (sharpLogged) return
        sharpLogged = true
        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
            com.example.yumoflatimagemanager.ui.performance.ChromaProbe.onCellSharp(model)
        }
        PerfCellLog.log {
            val now = SystemClock.uptimeMillis()
            val ph = if (placeholderShownAt > 0L) now - placeholderShownAt else -1L
            val settle = if (enteredDeferred && decodeResumedAt > 0L) now - decodeResumedAt else -1L
            val vis = if (placedAt > 0L) placedAt - enterAt else -1L
            val afterVis = if (placedAt > 0L) now - placedAt else -1L
            "cell_sharp_ms=${now - enterAt} ph_ms=$ph settle_ms=$settle " +
                "sched_ms=$schedMs permit_ms=$permitWaitMs decode_ms=$decodeCostMs " +
                "vis_ms=$vis after_vis_ms=$afterVis " +
                "deferred=$enteredDeferred size=$targetSize"
        }
    }

    LaunchedEffect(model, targetSize, allowNewDecode) {
        // 协程真正开始执行（滚动时主线程忙，排队到这里才算调度完成）。
        schedMs = SystemClock.uptimeMillis() - enterAt
        // 同步缓存已命中（首帧已出图）：无需再解码，只补发一次 onLoaded 后返回。
        if (bitmap != null) {
            logSharpArrival()
            if (!loaded) {
                loaded = true
                onLoaded?.invoke()
            }
            if (!settled) {
                settled = true
                onSettled?.invoke(true)
            }
            return@LaunchedEffect
        }

        // 极速滚动档（allowNewDecode=false）：不发起新解码，留在低清/占位，等停稳后本 effect
        // 因 allowNewDecode 变 true 而重启，届时再正常解码出清晰图。见 ADR 0047。
        if (!allowNewDecode) return@LaunchedEffect

        // 整条解码流水线只做**一次** IO 派发，理由见下方注释。
        val permitT0 = SystemClock.uptimeMillis()
        val outcome = withContext(Dispatchers.IO) {
            var waitMs = -1L
            var costMs = -1L
            var fastSourceShort: Int? = null
            // 限流许可只圈住"解码"这一段：补探测源短边、补细长图区域解码都在许可外，
            // 否则慢的那些会一直占着名额，把排队的其他格子饿死。
            val first = DecodeThrottle.withDecodePermit(decodeMode) {
                waitMs = SystemClock.uptimeMillis() - permitT0
                val decodeT0 = SystemClock.uptimeMillis()
                // 先走本地直解快路径：网格封面只要"格宽"级别的小图，通用加载库在这条链路上
                // 要付请求构建/缓存键/拦截器/调度/变换的整套代价。实测同一张 1080×1440 的
                // JPEG，直解 10~140ms、通用链路 0.5~3s。走不通（云图/超大图/格式不认）就回落。
                val fast = FastLocalThumbDecoder.decode(context, model, targetSize)
                val decoded = if (fast != null) {
                    fastSourceShort = fast.sourceShortSide
                    fast.bitmap
                } else {
                    val request = ImageRequest.Builder(context).apply {
                        data(model)
                        if (targetSize != null) {
                            size(targetSize)
                            // 关键：不允许 Coil 把"小于目标的源图"放大到目标尺寸。
                            // 像素画源图(如16×16)若被放大解码到338，短边会越过阈值 256 被当普通照片平滑；
                            // INEXACT 让解码保持源图原尺寸，普通大图仍正常缩放到 targetSize。
                            precision(coil.size.Precision.INEXACT)
                        }
                        // 硬件位图：纹理由 GPU 常驻，Canvas 每帧 draw 不再逐帧上传软件位图（快滚卡顿的关键缓解）
                        allowHardware(true)
                        diskCachePolicy(if ((model as? Uri)?.scheme == ContentResolver.SCHEME_FILE) {
                            CachePolicy.DISABLED
                        } else diskCachePolicy)
                        crossfade(false)
                    }.build()
                    val d = runCatching { context.imageLoader.execute(request).drawable }
                        .getOrNull() as? BitmapDrawable
                    d?.bitmap?.takeIf { !it.isRecycled }
                }
                costMs = SystemClock.uptimeMillis() - decodeT0
                decoded
            }

            // 以下两项都在 IO 线程、许可外完成，仍在同一次派发里，不再回主线程。
            val resolvedShort = fastSourceShort ?: querySourceShortSide(context, model)
            // 网格/封面用 Crop 显示正方形区域时，Coil 的 `.size(正方形)` 默认按 FIT 采样：
            // 长条图被整体压缩进正方形框，短边只剩几像素，再放大铺满格 → 越长条越糊。
            // 这里在解码结果确实极端细长时才补一次中心方形区域解码，短边分辨率≈目标格，
            // 内存也不随条长增长（普通图仍走上方快速路径，不受影响）。
            val strip = if (contentScale == ContentScale.Crop && targetSize != null &&
                first != null && isExtremeStrip(first)
            ) {
                decodeStripCenterSquare(context, model, targetSize)
            } else null

            DecodeOutcome(first, strip, resolvedShort, waitMs, costMs, firstOwned = fastSourceShort != null)
        }

        permitWaitMs = outcome.permitMs
        decodeCostMs = outcome.decodeMs
        sourceShortSide = outcome.sourceShort

        // 长条图改用中心区域解码结果时，整图位图就用不上了。只有直解快路径产出的那张
        // 归本次调用所有，可以立刻回收（否则要等 GC，多占一份内存）；
        // Coil 路径的位图归 Coil 内存缓存持有，别处可能正在用，绝不能在这里回收。
        val discardable = outcome.first
        if (outcome.strip != null && outcome.firstOwned && discardable != null &&
            discardable !== outcome.strip && !discardable.isRecycled
        ) {
            discardable.recycle()
        }

        val bmp = (outcome.strip ?: outcome.first)
        if (bmp != null && !bmp.isRecycled) {
            val imageBitmap = bmp.asImageBitmap()
            // 存入同步缓存：下次滚回/慢滚出同行时首帧即可命中，不再闪占位。
            decodedBitmapCache.put(decodedCacheKey(model, targetSize), imageBitmap)
            bitmap = imageBitmap
            logSharpArrival()
            if (!loaded) {
                loaded = true
                onLoaded?.invoke()
            }
        }
        // 两条分支（成功 / 失败）都在这里收口：失败时 bitmap 仍为 null，但"这张图已有定论"，
        // 必须让等它的一方继续走，否则整批等待只能靠超时。
        if (!settled) {
            settled = true
            onSettled?.invoke(bmp != null && !bmp.isRecycled)
        }
    }

    // 渐进低清占位（路线 A，成熟方案）：仅当清晰图**没能很快到位**（≈内存缓存未命中/大图慢）时，
    // 才用系统 ContentResolver.loadThumbnail 在 IO 线程取一张低清小图垫底，清晰图到位后淡入替换。
    // 刻意延迟 LOW_RES_PLACEHOLDER_DELAY_MS 再取：缓存命中的图清晰图会先到，直接跳过低清（不双份解码）。
    // 这是 ADR 0001 回退教训的反面：低清只在慢路径、且全程 IO 线程，绝不在主线程同步读盘。
    LaunchedEffect(model, targetSize, allowNewDecode) {
        if (bitmap == null && placeholderBitmap == null && (model as? Uri)?.scheme == ContentResolver.SCHEME_FILE) {
            // 快速滚动暂停清晰图解码时，仍可用内存预览垫底。正常显示时不重复读原文件。
            if (!allowNewDecode) {
                withContext(Dispatchers.IO) { preloadLowResThumbnailThrottled(context, model, targetSize, visible = true) }
            }
            thumbBitmapCache.get(decodedCacheKey(model, targetSize))?.let { preview ->
                if (bitmap == null) {
                    clearAlpha = 0f
                    placeholderBitmap = preview
                    placeholderShownAt = SystemClock.uptimeMillis()
                }
            }
            return@LaunchedEffect
        }
        // 云图：磁盘上已有 300x300 小图就直接垫底（只解码、不联网）。这是云端格子在
        // "首次可见但清晰图还没到"时的唯一低清来源——没有它，回摇/重进只能等网络往返。
        if (bitmap == null && placeholderBitmap == null && (model as? Uri)?.let(CloudUri::remoteIdOf) != null) {
            val cloudLow = withContext(Dispatchers.IO) { loadCloudLowResFromDisk(context, model, targetSize) }
            if (cloudLow != null && !cloudLow.isRecycled && bitmap == null) {
                val lowImage = cloudLow.asImageBitmap()
                thumbBitmapCache.put(decodedCacheKey(model, targetSize), lowImage)
                clearAlpha = 0f
                placeholderBitmap = lowImage
                placeholderShownAt = SystemClock.uptimeMillis()
            }
        }
        if (!canLoadSystemThumbnail(model, targetSize)) return@LaunchedEffect
        if (bitmap != null) return@LaunchedEffect       // 清晰图已在（同步缓存命中）→ 无需低清
        if (placeholderBitmap != null) return@LaunchedEffect // 低清已由缓存提供（预取/回看）→ 无需再取
        delay(LOW_RES_PLACEHOLDER_DELAY_MS)
        if (bitmap != null) return@LaunchedEffect // 清晰图先到了 → 不需要低清
        val uri = model as Uri
        val signal = android.os.CancellationSignal()
        // 随组合销毁/切换 model 取消系统缩略图请求
        currentCoroutineContext()[Job]?.invokeOnCompletion { signal.cancel() }
        val low = withContext(Dispatchers.IO) {
            // **极速滚动档（allowNewDecode=false）也取低清**：低清只是系统缩略图（极小、跨进程取图，
            // 不占 Coil 解码池），与"清晰图解码"是两回事。此前 HOLD 档连低清都不取，甩动时新格子
            // 只能画纯占位色；降级到低清（五级降级管线里的低清一级）比降级到空占位更符合预期，
            // 也不会像清晰解码那样抢 UI 线程。用小配额 2 路限流，避免甩动时几十格同时取图。
            // **可视区优先（两层限速的第二层）**：格子自己已经在屏上了，它的低清
            // 请求不能和预取一起排队——预取窗口吃满 10 路许可时，屏上格子要等
            // 一整轮预取（每轮可达 8~40 行）才轮到自己，洋红窗口被拉长。
            // 这里是"已上屏"路径，天然只发生在可见的那几十格上，直读不会打爆
            // MediaStore；预取（未上屏）走低一级的 lowResThrottle。
            runCatching {
                context.contentResolver.loadThumbnail(
                    uri, android.util.Size(targetSize!!, targetSize!!), signal
                )
            }.getOrNull()
        }
        // 只在清晰图仍未到、且 !recycled 时采用；一旦采用，清晰图将从 0 淡入（crossfade）
        if (low != null && !low.isRecycled) {
            val lowImage = low.asImageBitmap()
            // 回写低清缓存：下次滚回该图时首帧即可命中，不必再等异步
            thumbBitmapCache.put(decodedCacheKey(model, targetSize), lowImage)
            if (bitmap == null) {
                clearAlpha = 0f
                placeholderBitmap = lowImage
                placeholderShownAt = SystemClock.uptimeMillis()
            }
        }
    }

    if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
        // 色度验收：模糊占位首次上屏即记 t_blur（同格只记第一次，状态抖动不重复计时）。
        // 放在状态层而非 draw lambda：每帧 draw 里做查表是无谓开销。
        LaunchedEffect(placeholderBitmap) {
            if (placeholderBitmap != null && bitmap == null) {
                com.example.yumoflatimagemanager.ui.performance.ChromaProbe.onCellBlurShown(model)
            }
        }
    }

    if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
        // 色度验收：本格离开组合时从探针表里剔除，否则滚出屏幕的洋红格会把"清零"时刻无限推迟。
        androidx.compose.runtime.DisposableEffect(model) {
            onDispose {
                com.example.yumoflatimagemanager.ui.performance.ChromaProbe.onCellGone(model)
            }
        }
    }

    // 清晰图到位后：若此前垫过低清占位则淡入，否则直接显示（常见快路径，不做逐格动画）。
    LaunchedEffect(bitmap) {
        if (bitmap != null && placeholderBitmap != null) {
            androidx.compose.animation.core.animate(
                initialValue = 0f, targetValue = 1f,
                animationSpec = androidx.compose.animation.core.tween(CLEAR_FADE_MS)
            ) { v, _ -> clearAlpha = v }
        }
    }

    val bmp = bitmap
    val placeholder = placeholderBitmap
    if (bmp == null && placeholder == null) {
        // 加载中 / 出错：中性静态占位（不再是透明空盒 → 消除"空白"）。
        // 刻意 loading=false：一屏几十格，逐格 shimmer 动画会压主线程。
        MediaPlaceholder(modifier = modifier.fillMaxSize(), loading = false)
        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
            // 色度验收：这一格此刻没有内容，回传洋红态让探针能判定"未加载"。
            com.example.yumoflatimagemanager.ui.performance.ChromaProbe
                .onCellDraw(model, "grid", true)
        }
        return
    }
    if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
        // 这一格已有内容（模糊或清晰），不再是未加载态。
        com.example.yumoflatimagemanager.ui.performance.ChromaProbe
            .onCellDraw(model, "grid", false)
    }

    // 像素画判定优先用源图真实短边；读不到源尺寸时退回解码后短边兜底
    val isPixel = bmp != null && isPixelArt(sourceShortSide ?: min(bmp.width, bmp.height))
    Canvas(
        modifier = modifier
            .fillMaxSize()
            // 记录"本格真正被放置到屏幕上"的时刻（验收埋点用，见上方 placedAt 注释）。
                .onGloballyPositioned {
                    if (placedAt == 0L) placedAt = SystemClock.uptimeMillis()
                    if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                        // 色度验收：上报本格窗口坐标，宿主脚本据此随机点选。
                        val b = it.boundsInWindow()
                        com.example.yumoflatimagemanager.ui.performance.ChromaProbe.onCellBounds(
                            model,
                            b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt(),
                        )
                    }
                }
            // 裁剪到本组件边界：Crop 会把细长图放大到远超画布，不裁剪会“溢出”到相邻元素/封面上
            .clipToBounds()
            .then(
                // 保留无障碍语义，便于辅助功能/AI 元素树识别该图片（自绘无系统 ImageView 时需手动补）
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else Modifier
            )
    ) {
        // 画一张图（按 contentScale 计算 Fit/Crop 几何）
        fun drawScaled(img: ImageBitmap, alpha: Float, filter: FilterQuality) {
            val scale = when (contentScale) {
                ContentScale.Fit -> minOf(size.width / img.width, size.height / img.height)
                else -> maxOf(size.width / img.width, size.height / img.height)
            }
            val dstW = (img.width * scale).roundToInt()
            val dstH = (img.height * scale).roundToInt()
            val ox = ((size.width - dstW) / 2f).roundToInt()
            val oy = ((size.height - dstH) / 2f).roundToInt()
            drawImage(
                image = img,
                dstOffset = IntOffset(ox, oy),
                dstSize = IntSize(dstW, dstH),
                alpha = alpha,
                filterQuality = filter
            )
        }
        // 低清占位垫底（平滑绘制，系统缩略图本就小）
        placeholder?.let { drawScaled(it, 1f, FilterQuality.Low) }
        // 清晰图叠加：像素画用最近邻（保留锯齿），普通图平滑；有占位时按 clearAlpha 淡入
        bmp?.let { drawScaled(it, if (placeholder != null) clearAlpha else 1f, if (isPixel) FilterQuality.None else FilterQuality.Low) }
    }
}
