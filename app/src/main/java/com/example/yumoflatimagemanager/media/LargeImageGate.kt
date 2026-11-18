package com.example.yumoflatimagemanager.media

import android.graphics.BitmapFactory
import java.io.InputStream
import kotlin.math.max

/**
 * **大图硬门槛 + 降采样基准**（对应 性能规范 §5.8「大文件硬门槛」与 §5.9 的降采样基准部分）。
 *
 * 设计意图与文档一致：**放弃显示是可控降级，OOM 被杀是不可控崩溃**。
 * 解码前先只用 `inJustDecodeBounds` 读文件头拿像素总量，超过上限就按"面积/4、倍数×2"循环
 * 算出 2 的整数次幂的降采样倍数——2 的幂可以纯移位换算坐标，没有余数误差。
 *
 * 为什么不追求与文档完全一致的阈值：文档明说它自己"多处独立实现且阈值不一致"，
 * 说明这是经验值而非硬规范。这里按 Android 堆内存的实际情况取：单张解码结果不超过
 * 堆上限的 1/8，且绝对像素量不超过 [MAX_DECODE_PIXELS]。取 1/8 是因为详情页同时可能存在
 * 预览图 + 高清图两份，再留出网格缓存与框架本身的空间。
 */
object LargeImageGate {

    /** 单张解码结果的绝对像素上限（约 64MP，按 ARGB_8888 计 ≈ 256MB，触发前一定已被比例闸拦住）。 */
    private const val MAX_DECODE_PIXELS = 64_000_000L

    /** 单张解码结果占堆上限的比例上限。 */
    private const val MAX_HEAP_FRACTION = 8

    /**
     * 纯探测：只读文件头，不分配像素内存。失败返回 null（调用方按"未知尺寸"处理）。
     */
    fun probe(source: () -> InputStream?): Size? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val stream = source() ?: return null
        return try {
            stream.use { BitmapFactory.decodeStream(it, null, opts) }
            if (opts.outWidth > 0 && opts.outHeight > 0) Size(opts.outWidth, opts.outHeight) else null
        } catch (e: Exception) {
            null
        }
    }

    data class Size(val width: Int, val height: Int) {
        val pixels: Long get() = width.toLong() * height.toLong()
    }

    /**
     * 该尺寸是否必须降采样才能安全解码。
     */
    fun needsDownsample(size: Size): Boolean {
        val budget = decodePixelBudget()
        return size.pixels > budget
    }

    /**
     * 为给定源尺寸算出 `inSampleSize`（总是 2 的整数次幂，至少为 1）。
     *
     * 循环条件与文档一致：只要"宽×高"超上限就"面积/4、倍数×2"。
     * 结果是**满足安全预算的最小倍数**（倍数越小越清晰）。
     */
    fun sampleSizeFor(size: Size): Int {
        val budget = decodePixelBudget()
        if (size.pixels <= budget) return 1
        var sample = 1
        var w = size.width.toLong()
        var h = size.height.toLong()
        while (w * h > budget && sample < MAX_SAMPLE) {
            w /= 2
            h /= 2
            sample *= 2
            if (w < 1 || h < 1) return MAX_SAMPLE
        }
        return sample
    }

    /** 安全解码预算（像素数）：同时受绝对上限与堆比例约束。 */
    private fun decodePixelBudget(): Long {
        val maxHeap = Runtime.getRuntime().maxMemory()
        // ARGB_8888 每像素 4 字节
        val byHeap = max(1L, maxHeap / MAX_HEAP_FRACTION / 4)
        return minOf(MAX_DECODE_PIXELS, byHeap)
    }

    /** 倍数上限：再大就没有显示意义了（超大扫描图）。 */
    private const val MAX_SAMPLE = 1 shl 8 // 256
}
