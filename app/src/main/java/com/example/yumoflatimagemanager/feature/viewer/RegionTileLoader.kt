package com.example.yumoflatimagemanager.feature.viewer

import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.util.Log
import android.util.LruCache
import java.util.Collections

/**
 * 区域解码（按需解可见块，不在主线程整幅解）。
 *
 * **为什么要有它**：整幅解码时，即便用户只看得到一屏里的百分之一，也要把整张图按采样解出来。
 * 对一张 8000×6000 的照片，放大到看单个人脸时，整幅解码要么被内存护栏拒绝（`LargeImageGate`），
 * 要么解出一个 128MB 的大位图。区域解码只解"可见那几块"，同样的清晰度只需要几 MB。
 *
 * **一个取舍**：自绘引擎可以把瓦片解码交给厂商私有解码器以复用可写位图缓冲。本项目
 * 只能用系统 `BitmapRegionDecoder`，所以每个瓦片仍是新分配位图；作为补偿，这里用按字节计的
 * 有界 LRU 缓存已解出的瓦片，反复拖动同一区域时直接命中、不再重解。
 *
 * **不支持的格式自动退回整幅**：HEIF 等格式 `BitmapRegionDecoder.newInstance` 会抛异常，
 * 此时返回 null，调用方保持整幅打底的现状即可 —— 不报错、不降质，只是没享受到加速。
 */
object RegionTileLoader {

    private const val TAG = "RegionTileLoader"

    /** 瓦片缓存预算。约等于 24 块 512×512 ARGB_8888，够盖住一屏并留一屏余量。 */
    private const val CACHE_BYTES = 24 * 1024 * 1024

    /** 同时保留的解码器数量上限（每个对应一张图）。超出按最久未用淘汰。 */
    private const val MAX_DECODERS = 4

    /**
     * 一个已打开的解码器句柄。`close` 由本对象在淘汰时调用；调用方不要自己关。
     */
    class DecoderHandle internal constructor(
        internal val decoder: BitmapRegionDecoder,
        private val onClose: () -> Unit,
    ) {
        internal fun close() {
            try {
                decoder.recycle()
            } catch (_: Exception) {
            }
            try {
                onClose()
            } catch (_: Exception) {
            }
        }
    }

    private class SourceEntry(val handle: DecoderHandle, val width: Int, val height: Int)

    /** sourceKey → 已打开的解码器。accessOrder=true 实现最久未用淘汰。 */
    private val sources = object : LinkedHashMap<String, SourceEntry>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SourceEntry>): Boolean {
            if (size <= MAX_DECODERS) return false
            eldest.value.handle.close()
            dropTilesOf(eldest.key)
            return true
        }
    }

    private val tileCache = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    /** 正在解、尚未回填的瓦片键，避免同一块被重复投递。 */
    private val inFlight: MutableSet<String> = Collections.synchronizedSet(HashSet())

    fun cacheKey(sourceKey: String, tile: TileKey): String =
        "$sourceKey#${tile.level}:${tile.row}:${tile.col}"

    fun cached(sourceKey: String, tile: TileKey): Bitmap? = tileCache.get(cacheKey(sourceKey, tile))

    /** 已经打开过、且尺寸可用的解码器；没有则返回 null（需要先 [registerSource]）。 */
    private fun sourceFor(sourceKey: String): SourceEntry? = synchronized(sources) { sources[sourceKey] }

    fun hasSource(sourceKey: String): Boolean = sourceFor(sourceKey) != null

    /**
     * 打开并登记解码器（**必须在后台线程**：打开要读文件头）。已登记则直接返回 true。
     * @param open 真正打开的动作，由调用方提供（它才知道 uri / 云端原图如何解析）。
     */
    fun openSource(sourceKey: String, open: () -> BitmapRegionDecoder?): Boolean {
        if (hasSource(sourceKey)) return true
        val decoder = try {
            open()
        } catch (e: Exception) {
            Log.w(TAG, "openSource failed for $sourceKey: ${e.message}")
            null
        } ?: return false
        // registerSource 内部会关闭多余句柄，这里不需要再管
        return registerSource(sourceKey, DecoderHandle(decoder) { }) != null
    }

    /**
     * 登记一个已打开的解码器。由调用方在**后台线程**完成打开动作（打开要读文件头，不能上主线程）。
     * @return 该源图的真实尺寸；若该源已有尺寸相同的解码器则复用并关闭新句柄。
     */
    fun registerSource(sourceKey: String, handle: DecoderHandle): Pair<Int, Int>? {
        val w = handle.decoder.width
        val h = handle.decoder.height
        if (w <= 0 || h <= 0) {
            handle.close()
            return null
        }
        synchronized(sources) {
            val existing = sources[sourceKey]
            if (existing != null) {
                handle.close()
                return existing.width to existing.height
            }
            sources[sourceKey] = SourceEntry(handle, w, h)
        }
        return w to h
    }

    private fun dropTilesOf(sourceKey: String) {
        val prefix = "$sourceKey#"
        synchronized(tileCache) {
            tileCache.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { tileCache.remove(it) }
        }
    }

    fun release(sourceKey: String) {
        synchronized(sources) {
            sources.remove(sourceKey)?.handle?.close()
        }
        dropTilesOf(sourceKey)
    }

    fun releaseAll() {
        synchronized(sources) {
            sources.values.forEach { it.handle.close() }
            sources.clear()
        }
        tileCache.evictAll()
        inFlight.clear()
    }

    /**
     * 解一块瓦片。**必须在后台线程调用**（`ViewerDecodeQueue.submit` 的 task 里）。
     *
     * @param sourceKey 源图标识（通常 uri 字符串），解码器与缓存都按它分组。
     * @param tile 瓦片坐标。
     * @param srcRect 由 [TileGeometry.tileSrcRect] 得到，`[left, top, right, bottom]`。
     * @return 解出的位图；缓存命中时直接返回缓存里的那张（**不要 recycle 它**）。
     */
    internal fun decodeTile(
        sourceKey: String, tile: TileKey, srcRect: IntArray, orientation: ViewerOrientation? = null,
    ): Bitmap? {
        val key = cacheKey(sourceKey, tile)
        tileCache.get(key)?.let { return it }
        if (!inFlight.add(key)) return null
        try {
            tileCache.get(key)?.let { return it }
            val entry = sourceFor(sourceKey) ?: run {
                Log.w(TAG, "no decoder registered for $sourceKey")
                return null
            }
            val options = android.graphics.BitmapFactory.Options().apply {
                inSampleSize = tile.level.coerceIn(1, TileGeometry.MAX_LEVEL)
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inDither = true
            }
            val rect = android.graphics.Rect(srcRect[0], srcRect[1], srcRect[2], srcRect[3])
            val bitmap = try {
                val raw = entry.handle.decoder.decodeRegion(orientation?.fileRect(rect) ?: rect, options)
                if (raw == null) null else orientation?.orient(raw) ?: raw
            } catch (e: Exception) {
                // HEIF / 云端直链等格式不支持区域解码：安静地失败，调用方保持整幅打底
                Log.w(TAG, "decodeRegion failed for $key: ${e.message}")
                null
            }
            if (bitmap != null) tileCache.put(key, bitmap)
            return bitmap
        } finally {
            inFlight.remove(key)
        }
    }
}
