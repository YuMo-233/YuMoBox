package com.example.yumoflatimagemanager.feature.viewer

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 把一张缩略图处理成"模糊占位图"（性能规范 §5.1 第二级 + §6.2 先缩后糊）。
 *
 * **顺序不可颠倒**：先按 [BlurPolicy.blurTargetEdge] 缩到约 300px，再在缩小的图上做模糊，
 * 最后交给 ImageView 去放大。反过来（先糊再缩，或对整幅图糊）开销按像素数平方级上涨，
 * 观感却完全一样 —— 因为最终都要被放大插值。
 *
 * **为什么手写盒式模糊而不用 RenderScript**：`RenderScript` 在 API 31 起废弃，且首次调用
 * 要加载驱动、有几十毫秒到上百毫秒的固定开销 —— 对"要在几十毫秒内垫底"的占位图完全不合适。
 * 三次盒式模糊（横向 + 纵向各三遍）在 300px 量级上是纯整数运算、几百 KB 内存、几毫秒完成，
 * 视觉上已经足够接近高斯。
 *
 * **必须在后台线程调用**：即便只有几毫秒，也不该占用 bind 的那一帧。
 */
internal object PlaceholderBlur {

    /**
     * 生成模糊占位图。
     *
     * @param source 系统缩略图（调用方保留所有权，本方法不 recycle 它）。
     * @param displayEdge 占位框短边（屏幕像素）。
     * @return 模糊后的位图；尺寸非法或处理失败时返回 null，调用方直接用原缩略图。
     */
    fun blurForPlaceholder(source: Bitmap, displayEdge: Int): Bitmap? {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
        if (displayEdge <= 0) return null
        // HARDWARE 位图既不能读像素也不能 createScaledBitmap：先软件化再处理
        var working = source
        if (source.config == Bitmap.Config.HARDWARE) {
            working = try {
                source.copy(Bitmap.Config.ARGB_8888, false)
            } catch (e: Exception) {
                null
            } catch (e: OutOfMemoryError) {
                null
            } ?: return null
        }
        if (working !== source) {
            return try {
                blurInternal(working, displayEdge)
            } finally {
                if (!working.isRecycled) working.recycle()
            }
        }
        return blurInternal(working, displayEdge)
    }

    private fun blurInternal(source: Bitmap, displayEdge: Int): Bitmap? {
        val shortSide = minOf(source.width, source.height)
        if (!BlurPolicy.shouldBlur(shortSide, displayEdge)) return null

        val target = BlurPolicy.blurTargetEdge(shortSide)
        val scaled = scaleShortSideTo(source, target) ?: return null
        // 缩放没发生（本来就比目标小）时 scaled 就是 source，不能 recycle；
        // 而 createScaledBitmap 的产物不保证可写，所以模糊一律产出**新位图**。
        val ownsScaled = scaled !== source
        return try {
            val radius = BlurPolicy.blurRadius(shortSide, displayEdge)
            val blurred = boxBlur(scaled, radius)
            if (ownsScaled) scaled.recycle()
            blurred
        } catch (e: OutOfMemoryError) {
            if (ownsScaled) scaled.recycle()
            null
        } catch (e: Exception) {
            if (ownsScaled) scaled.recycle()
            null
        }
    }

    /** 把短边缩到 [target]；本来就不大于目标时原样返回（**只缩不放**）。 */
    private fun scaleShortSideTo(source: Bitmap, target: Int): Bitmap? {
        val shortSide = minOf(source.width, source.height)
        if (shortSide <= target) return source
        val factor = target.toFloat() / shortSide
        val w = max(1, (source.width * factor).roundToInt())
        val h = max(1, (source.height * factor).roundToInt())
        return try {
            Bitmap.createScaledBitmap(source, w, h, true)
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 三次盒式模糊，**产出新位图**（不改写入参）。
     *
     * 三次方波卷积在视觉上已经非常接近高斯核（中心极限定理），而每次卷积都是滑动窗口
     * 累加，与半径大小无关，是 O(像素数) 而不是 O(像素数 × 半径)。
     */
    private fun boxBlur(source: Bitmap, radius: Int): Bitmap {
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        if (radius > 0) {
            repeat(3) {
                blurPass(pixels, w, h, radius, horizontal = true)
                blurPass(pixels, w, h, radius, horizontal = false)
            }
        }
        // 与源同配置：ARGB_8888 才有无损 alpha，RGB_565 的缩略图保持 RGB_565 更省内存。
        // HARDWARE 位图不能从像素数组构造（也不可读像素），退回 ARGB_8888。
        val config = when (source.config) {
            Bitmap.Config.RGB_565 -> Bitmap.Config.RGB_565
            else -> Bitmap.Config.ARGB_8888
        }
        return Bitmap.createBitmap(pixels, w, h, config)
    }

    /**
     * 单方向滑动窗口均值。
     *
     * 窗口宽度为 `2 * radius + 1`，边缘按"复制端点像素"处理（而不是补零），
     * 否则图片四周会出现一圈明显的变暗。
     */
    private fun blurPass(pixels: IntArray, w: Int, h: Int, radius: Int, horizontal: Boolean) {
        val lineCount = if (horizontal) h else w
        val lineLength = if (horizontal) w else h
        val window = radius * 2 + 1
        val line = IntArray(lineLength)
        for (i in 0 until lineCount) {
            // 取一行（或一列）到临时数组
            for (j in 0 until lineLength) {
                line[j] = if (horizontal) pixels[i * w + j] else pixels[j * w + i]
            }
            // 初始窗口和：左右各取端点值补齐
            var sumA = 0
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -radius..radius) {
                val p = line[k.coerceIn(0, lineLength - 1)]
                sumA += (p ushr 24) and 0xFF
                sumR += (p ushr 16) and 0xFF
                sumG += (p ushr 8) and 0xFF
                sumB += p and 0xFF
            }
            for (j in 0 until lineLength) {
                val out = ((sumA / window shl 24) or
                    (sumR / window shl 16) or
                    (sumG / window shl 8) or
                    (sumB / window))
                if (horizontal) pixels[i * w + j] = out else pixels[j * w + i] = out
                // 窗口右移一格：加上右侧新进入的像素，减去左侧离开的像素
                val addIdx = (j + radius + 1).coerceIn(0, lineLength - 1)
                val subIdx = (j - radius).coerceIn(0, lineLength - 1)
                val add = line[addIdx]
                val sub = line[subIdx]
                sumA += ((add ushr 24) and 0xFF) - ((sub ushr 24) and 0xFF)
                sumR += ((add ushr 16) and 0xFF) - ((sub ushr 16) and 0xFF)
                sumG += ((add ushr 8) and 0xFF) - ((sub ushr 8) and 0xFF)
                sumB += (add and 0xFF) - (sub and 0xFF)
            }
        }
    }
}
