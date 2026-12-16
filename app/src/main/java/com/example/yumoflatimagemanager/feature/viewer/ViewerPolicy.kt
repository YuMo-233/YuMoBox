package com.example.yumoflatimagemanager.feature.viewer

/**
 * 查看器的**纯策略**模块（ADR 0039）：把"该显示哪一档 / 要不要自动播放 / 要不要深解码"
 * 这些判定从 2870 行的 Activity 里抽出来，变成无 Android 依赖、可单测的纯函数。
 *
 * 只搬**判定**，不搬渲染/手势/播放器；Activity 仍持有状态（sourceMeta/pixelMode 等），
 * 调用这里得到结论。
 */
object ViewerPolicy {

    /** 高分辨率阈值：任一边超过即走高分辨率加载路径（原字面量 2048）。 */
    const val HIGH_RESOLUTION_EDGE = 2048

    /** 超高分辨率阈值：任一边超过即标记 ultra（原字面量 4096）。 */
    const val ULTRA_HIGH_RESOLUTION_EDGE = 4096

    /** 内存使用率低于该值才按大档初始尺寸加载（原字面量 0.8）。 */
    const val MEMORY_HIGH_RES_RATIO = 0.8f

    /** 深解码护栏：解码大小超过它就不再追求原图（128MB，见 CONTEXT「解码大小」）。 */
    const val DEEP_DECODE_MAX_BYTES = 128L * 1024 * 1024

    /** 深解码降采样目标边长（超过护栏时）。 */
    const val DEEP_DECODE_TARGET_SIZE = 8192

    /** 像素化过渡带起点（捏合硬上限的百分比）。 */
    const val PIXEL_FADE_FROM_RATIO = 0.50f

    /** 像素化过渡带终点（捏合硬上限的百分比），到此完全方块化。 */
    const val PIXEL_FADE_TO_RATIO = 0.65f

    /** 深解触摸发点：scale 超过 fadeStart 的这个比例就提前解码（原字面量 0.95）。 */
    const val DEEP_DECODE_TRIGGER_RATIO = 0.95f

    // ==================== 档位 ====================

    /** 是否高分辨率（任一边 > 2048）→ 走渐进式加载路径。 */
    fun isHighResolution(width: Int, height: Int): Boolean =
        width > HIGH_RESOLUTION_EDGE || height > HIGH_RESOLUTION_EDGE

    /** 是否超高分辨率（任一边 > 4096）→ 影响 JPEG 质量档。 */
    fun isUltraHighResolution(width: Int, height: Int): Boolean =
        width > ULTRA_HIGH_RESOLUTION_EDGE || height > ULTRA_HIGH_RESOLUTION_EDGE

    /** 内存充裕时按大档初始尺寸 1024，否则 512。 */
    fun initialDecodeSize(memoryUsage: Float): Int =
        if (memoryUsage < MEMORY_HIGH_RES_RATIO) 1024 else 512

    // ==================== 深解码 ====================

    /**
     * 深解码的降采样倍数：解码大小（宽×高×4，见 CONTEXT「解码大小」）不超过 [maxBytes]
     * 时返回 1（不降采样）；超过则翻倍到最长边 ≤ [DEEP_DECODE_TARGET_SIZE]。
     */
    fun deepDecodeSampleSize(
        width: Int,
        height: Int,
        maxBytes: Long = DEEP_DECODE_MAX_BYTES,
        targetSize: Int = DEEP_DECODE_TARGET_SIZE,
    ): Int {
        val decodedBytes = width.toLong() * height.toLong() * 4L
        if (decodedBytes <= maxBytes) return 1
        var sampleSize = 1
        val maxDimension = maxOf(width, height)
        while (maxDimension / sampleSize > targetSize) {
            sampleSize *= 2
        }
        return sampleSize
    }

    // ==================== 像素化过渡 ====================

    /** 像素化混合度：0 = 平滑，1 = 完全方块。scale 落在 [fadeStart, fadeEnd] 之间线性插值。 */
    fun pixelMix(scale: Float, ceiling: Float): Float {
        val fadeStart = ceiling * PIXEL_FADE_FROM_RATIO
        val fadeEnd = ceiling * PIXEL_FADE_TO_RATIO
        val span = (fadeEnd - fadeStart).coerceAtLeast(0.001f)
        return ((scale - fadeStart) / span).coerceIn(0f, 1f)
    }

    /**
     * 整幅图该用的最近邻混合度（含"像素画"不变量）。
     *
     * 像素画（[isPixelArt]）本就恒定最近邻，**不参与**过渡带——直接满档，任何缩放都保持方块，
     * 不能跟着普通照片走"平滑→方块"的渐变（CONTEXT「像素画」语义）。
     */
    fun pixelMixFor(isPixelArt: Boolean, scale: Float, ceiling: Float): Float =
        if (isPixelArt) 1f else pixelMix(scale, ceiling)

    /** 是否接近过渡带（提前触发深解码，让换图发生在方块观感变化之前）。 */
    fun shouldDeepDecode(scale: Float, fadeStart: Float): Boolean =
        scale > fadeStart * DEEP_DECODE_TRIGGER_RATIO

    // ==================== 自动播放（CONTEXT「入场页」） ====================

    /**
     * 是否应自动播放：**仅入场页**且从未滑离过入场页时播放，严格一次。
     * 滑离入场页后，任何视频页（含滑回入场页）都不再播放。
     */
    fun shouldAutoPlay(position: Int, entryPageIndex: Int, hasLeftEntryPage: Boolean): Boolean =
        position == entryPageIndex && !hasLeftEntryPage
}
