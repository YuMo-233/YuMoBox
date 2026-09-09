/*
This Source Code Form is subject to the terms of the Apache Public License,
ver. 2.0. If a copy of the Apache 2.0 was not distributed with this file, You can
obtain one at

                    https://www.apache.org/licenses/LICENSE-2.0

Copyright (c) 2025 YuMo
*/
package com.example.yumoflatimagemanager.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.collection.LruCache
import java.io.File
import java.io.FileOutputStream
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch

/**
 * 统一缩略图缓存（第 1 层显示机制，见 docs/adr/0001-thumbnail-tier-progressive-loading.md）
 *
 * 为什么存在：网格/封面以前每张图都直接走 Coil 全量采样解码到格尺寸（338px 级），
 * Coil 默认内存缓存（约 25% 堆）在穿越数千张的大相册时被 LRU 逐出，滚回旧区域要重新
 * 整图解码 → "闪白/回滚丢失"。而 SimplifiedImageLoaderHelper 维护的第二套 LruCache 网格
 * 从不消费，属于孤儿缓存白占内存。
 *
 * 本类建立独立的一层：72px 自解码小图，key = uri.toString()（与页面无关，首页封面、
 * 详情网格、虚拟相册、标签网格共用同一张），单独 LruCache 常驻内存（72×72×4≈21KB/张，
 * 几千张也仅几十 MB），且与 Coil 的逐出互不干扰——小图永远秒出，清晰图到位后再淡入替换。
 *
 * 三个设计约束：
 * 1. 只把"能看的"优先喂出来：peek() 只查内存+磁盘、绝不触发解码，供 HOLD/未起动的格子
 *    顶着缩略图掠滚；ensure()/request() 才真正生成，且生成是受限并发 + 防重入，避免快滚
 *    时每格都排解码任务造成风暴。
 * 2. 磁盘里是 72px JPEG（≈5KB/张），一轮媒体库全量也就几十 MB，设 200MB 上限，超限删最旧。
 * 3. 像素画（源短边 ≤ 阈值）在渲染层特判：不生成采样小图、跳过缩略图层级（见 PixelArtImage）。
 *    本层不感知像素画，只按 uri 生成通用小图；渲染层决定用不用。
 */
object ThumbnailCache {
    private const val TAG = "ThumbnailCache"

    // 缩略图短边目标：太小放大后糊（做占位不体面），太大失去"廉价秒出"意义。72px 在
    // FilterQuality.Low 放大到 ~338px 仍清楚可辨，且代价仅是 ~21KB 内存/张。
    private const val THUMB_SIZE = 72

    // 常驻内存上限：约 1500 张小图。独立于 Coil，避开大相册 LRU 逐出的干扰。
    private const val MEMORY_CACHE_BYTES = 32 * 1024 * 1024L

    // 磁盘上限：72px JPEG ≈5KB/张，200MB 约 4 万张，覆盖数万级相册富余
    private const val DISK_MAX_BYTES = 200L * 1024 * 1024

    // 生成并发上限：大图 decode 是 IO+CPU 混合活，2 路并发足够保证首屏铺完不挤爆主加载
    private const val GENERATE_PARALLELISM = 2

    private var memoryCache: LruCache<String, Bitmap>? = null
    private var diskDir: File? = null

    // 生成并发受限的 IO 池：大图 decode 是 IO+CPU 混合活，2 路并发足够铺完首屏、
    // 又不挤占网格自身的主加载（Coil/Glide 各自的调度不冲突）。
    // 项目 coroutines 版本低于 1.6（无 Dispatchers.IO.limitParallelism），用固定线程池等效。
    private val scope = CoroutineScope(
        SupervisorJob() + Executors.newFixedThreadPool(GENERATE_PARALLELISM) { r ->
            Thread(r, "thumb-gen").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    )
    // 防重入：同一 uri 只排一次生成任务，避免快滚反复经过同一张图时重复入队
    private val pendingUris = ConcurrentHashMap.newKeySet<String>()

    // 时长缓存：MediaStore 元数据每次 query 有成本，滚动中每格重复读是视频格子"露出最慢"的
    // 来源之一，故一并缓存。内存表 + 惰性落盘（重启后首次慢一次可接受）。
    private val durationCache = ConcurrentHashMap<String, Long>()
    private val durationFile = "durations.properties"

    // 统计（供调试面板）
    @Volatile var statsMemHits = 0L
        private set
    @Volatile var statsMemMisses = 0L
        private set
    @Volatile var statsDiskHits = 0L
        private set
    @Volatile var statsGenerated = 0L
        private set
    @Volatile var statsDiskBytes = 0L
        private set

    data class Stats(
        val memHits: Long,
        val memMisses: Long,
        val diskHits: Long,
        val generated: Long,
        val diskBytes: Long
    )

    fun stats(): Stats = Stats(
        memHits = statsMemHits,
        memMisses = statsMemMisses,
        diskHits = statsDiskHits,
        generated = statsGenerated,
        diskBytes = statsDiskBytes
    )

    fun initialize(context: Context) {
        if (memoryCache != null) return
        memoryCache = object : LruCache<String, Bitmap>((MEMORY_CACHE_BYTES).toInt()) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.toInt()
        }
        diskDir = File(context.cacheDir, "thumb_cache").apply { mkdirs() }
        loadDurations(context)
        trimDiskIfNeeded()
    }

    private fun cacheKey(uri: String) = uri

    // ---------------- 查询（不触发生成） ----------------

    /** 只查内存+磁盘，miss 返回 null 且不排队生成。HOLD/未起动格子用它顶着缩略图。 */
    fun peek(uri: String): Bitmap? {
        val mem = memoryCache ?: return null
        mem.get(cacheKey(uri))?.let {
            if (!it.isRecycled) {
                statsMemHits++
                return it
            }
        }
        statsMemMisses++
        val disk = readFromDisk(uri) ?: return null
        statsDiskHits++
        if (!disk.isRecycled) {
            mem.put(cacheKey(uri), disk)
            return disk
        }
        return null
    }

    // ---------------- 生成（受限并发 + 防重入） ----------------

    /**
     * 批量确保缩略图存在（进详情页/静止预加载入口）。已存在的不重复生成。
     * items: (uri, isVideo)
     */
    fun ensure(context: Context, items: List<Pair<String, Boolean>>) {
        if (items.isEmpty()) return
        val mem = memoryCache ?: return
        items.forEach { (uri, isVideo) ->
            if (pendingUris.contains(uri)) return@forEach
            if (mem.get(cacheKey(uri)) != null) return@forEach
            if (readFromDisk(uri) != null) {
                // 磁盘命中，补进内存即可
                peek(uri)
                return@forEach
            }
            pendingUris.add(uri)
            scope.launch {
                try {
                    val bmp = decodeThumb(context, uri, isVideo)
                    if (bmp != null) {
                        memoryCache?.put(cacheKey(uri), bmp)
                        writeToDisk(uri, bmp)
                        statsGenerated++
                    }
                } finally {
                    pendingUris.remove(uri)
                }
            }
        }
    }

    /** 单张优先生成，完成后回调。miss 的 LOAD 格子用它兜底（不阻塞清晰图流程）。 */
    fun request(context: Context, uri: String, isVideo: Boolean, onResult: (Bitmap?) -> Unit) {
        peek(uri)?.let { onResult(it); return }
        if (pendingUris.contains(uri)) return
        pendingUris.add(uri)
        scope.launch {
            try {
                val bmp = decodeThumb(context, uri, isVideo)
                if (bmp != null) {
                    memoryCache?.put(cacheKey(uri), bmp)
                    writeToDisk(uri, bmp)
                    statsGenerated++
                }
                kotlinx.coroutines.withContext(Dispatchers.Main) { onResult(bmp) }
            } finally {
                pendingUris.remove(uri)
            }
        }
    }

    // ---------------- 失效 ----------------

    fun invalidateAll(context: Context) {
        memoryCache?.evictAll()
        diskDir?.let {
            if (it.exists()) {
                it.deleteRecursively()
                it.mkdirs()
            }
        }
    }

    // ---------------- 时长缓存 ----------------

    fun getDurationMs(uri: String): Long? = durationCache[uri]

    fun putDurationMs(uri: String, ms: Long) {
        durationCache[uri] = ms
        // 惰性落盘：只写一条也全量重写磁盘小文件，频率低（媒体库变化才换 uri），开销可忽略
        val dir = diskDir ?: return
        try {
            val props = Properties()
            durationCache.forEach { (k, v) -> props.setProperty(k, v.toString()) }
            FileOutputStream(File(dir, durationFile)).use { props.store(it, "thumb durations") }
        } catch (e: Exception) {
            // 落盘失败忽略：纯加速手段，丢了不影响正确性
        }
    }

    // ---------------- 内部 ----------------

    private fun loadDurations(context: Context) {
        val dir = diskDir ?: return
        try {
            val f = File(dir, durationFile)
            if (f.exists()) {
                val props = Properties()
                java.io.FileInputStream(f).use { props.load(it) }
                props.stringPropertyNames().forEach { key ->
                    durationCache[key] = props.getProperty(key)?.toLongOrNull() ?: return@forEach
                }
            }
        } catch (e: Exception) {
            // 读坏忽略：降级为无时长缓存
        }
    }

    /**
     * 生成缩略图：按 2 的幂采样到≈[THUMB_SIZE]短边。
     * API 28+ 用 ImageDecoder（自动应用 EXIF 旋转，避免竖拍图横着）；更低版本退化用
     * BitmapFactory（不处理 EXIF，竖拍缩略图可能横 90°，但清晰图几百毫秒内即会淡入覆盖，
     * 肉眼几乎不可感；API<28 设备占比已很低）。
     */
    private fun decodeThumb(context: Context, uri: String, isVideo: Boolean): Bitmap? {
        return try {
            if (isVideo) {
                // 视频走系统缩略图（VideoThumbnailHelper），复用现有能力
                val bitmap = VideoThumbnailHelper.getVideoThumbnail(context, Uri.parse(uri))
                if (bitmap != null) Bitmap.createScaledBitmap(bitmap, THUMB_SIZE, THUMB_SIZE, true)
                else null
            } else if (Build.VERSION.SDK_INT >= 28) {
                val source = ImageDecoder.createSource(context.contentResolver, Uri.parse(uri))
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    // 在 header 解码回调里用真实尺寸算采样率，省一次额外开流
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE // 缩略图要落盘压缩，禁止硬件位图
                    val short = min(info.size.width, info.size.height)
                    var sample = 1
                    while (short / (sample * 2) >= THUMB_SIZE && sample * 2 <= 256) sample *= 2
                    decoder.setTargetSampleSize(sample)
                }
            } else {
                // API<28：BitmapFactory + inSampleSize，忽略 EXIF（见函数注释）
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(Uri.parse(uri))?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
                val short = min(opts.outWidth, opts.outHeight)
                if (short <= 0) return null
                var sample = 1
                while (short / (sample * 2) >= THUMB_SIZE && sample * 2 <= 256) sample *= 2
                val full = BitmapFactory.Options().apply { inSampleSize = sample }
                context.contentResolver.openInputStream(Uri.parse(uri))?.use {
                    BitmapFactory.decodeStream(it, null, full)
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "decode thumb failed: $uri ${e.message}")
            null
        }
    }

    private fun thumbFile(uri: String): File? {
        val dir = diskDir ?: return null
        return File(dir, Integer.toHexString(uri.hashCode()) + ".jpg")
    }

    private fun readFromDisk(uri: String): Bitmap? {
        return try {
            val f = thumbFile(uri) ?: return null
            if (!f.exists()) return null
            BitmapFactory.decodeFile(f.absolutePath)
        } catch (e: Exception) {
            null
        }
    }

    @Synchronized
    private fun writeToDisk(uri: String, bitmap: Bitmap) {
        try {
            val f = thumbFile(uri) ?: return
            FileOutputStream(f).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
            }
            trimDiskIfNeeded()
        } catch (e: Exception) {
            Log.d(TAG, "write thumb failed: $uri")
        }
    }

    private fun trimDiskIfNeeded() {
        val dir = diskDir ?: return
        val files = dir.listFiles { f -> f.extension == "jpg" } ?: return
        var total = files.sumOf { it.length() }
        if (total <= DISK_MAX_BYTES) {
            statsDiskBytes = total
            return
        }
        total = 0
        // 内置的 Properties 文件不算 jpg，不会被统计删除
        files.sortedWith(compareBy { it.lastModified() }).forEach { f ->
            if (total + f.length() > DISK_MAX_BYTES) f.delete()
            else total += f.length()
        }
        statsDiskBytes = total
    }
}