package com.example.yumoflatimagemanager.feature.viewer

/**
 * 详情页的**档位与进度判定**（纯函数，ADR 0039 风格：无 Android 依赖、可单测）。
 *
 * 为什么从 Activity 里搬出来：详情页原先把"该解多大""该不该继续解""进度条怎么淡出"
 * 这些规则散落在四条解码路径与若干匿名回调里，每处各写一份，改一个数字要改四个地方。
 * 抽成纯函数后，阈值可以逐值钉死，也能进变异测试。
 */
object ViewerLevelPolicy {

    /** 长条图判定：长边 / 短边 超过它就算"长条"（原 loadHighResolutionBitmap 内的 3.0）。 */
    const val LONG_IMAGE_RATIO = 3.0f

    /** 超长条门槛：长边超过它才按超长条规则给更大目标。 */
    const val VERY_LONG_EDGE = 12288

    /** 进度层淡出时长（文档 §5.4 的"约 0.2s"）。 */
    const val PROGRESS_FADE_MS = 200L

    /** 进度层淡出的终点透明度：**不降到 0**，避免末帧从半透明硬切到不可见。 */
    const val PROGRESS_FADE_END_ALPHA = 0.1f

    /**
     * 整幅打底档的目标长边。
     *
     * 这是**原有行为的原样搬运**（原方法体在 loadHighResolutionBitmap 里），不是新策略：
     * 长条图与超长条各有更大的目标，普通图 3072，超高分辨率 6144。
     * 搬迁的唯一目的是让它可测——数值改动会立刻被单测与变异测试拦下。
     */
    fun baseDecodeEdge(sourceWidth: Int, sourceHeight: Int): Int {
        if (sourceWidth <= 0 || sourceHeight <= 0) return 3072
        val maxEdge = maxOf(sourceWidth, sourceHeight)
        val minEdge = minOf(sourceWidth, sourceHeight)
        val ratio = maxEdge.toFloat() / minEdge.toFloat()
        val isLong = ratio > LONG_IMAGE_RATIO || ratio < 1f / LONG_IMAGE_RATIO
        return when {
            isLong && maxEdge > VERY_LONG_EDGE -> 8192
            isLong && maxEdge > 8192 -> 6144
            maxEdge > 8192 -> 6144
            isLong -> 4096
            else -> 3072
        }
    }

    /**
     * 进度层在淡出过程中的透明度。`fraction` 是 0→1 的动画进度。
     *
     * 线性从 1 降到 [PROGRESS_FADE_END_ALPHA]，**终点不是 0**：最后一帧仍是极淡的残影，
     * 视觉上像"自然消散"而不是"啪地消失"。这是文档 §5.4 明确要求的效果。
     */
    fun progressAlpha(fraction: Float): Float {
        val f = fraction.coerceIn(0f, 1f)
        return 1f - (1f - PROGRESS_FADE_END_ALPHA) * f
    }

    /**
     * 当前是否该放弃整幅解码、改走区域解码。
     *
     * 判据：**屏幕上每个源图像素已经被放大到超过 1 个屏幕像素**。此时整幅解码再多解细节
     * 也只会被显示器平均掉，真正缺的是"可见那一小块"的像素——正是区域解码能补的。
     * 未放大（pixelRatio ≤ 1）时整幅打底已经足够，不值得多开一条链路。
     */
    fun shouldPreferRegion(pixelRatio: Float): Boolean = pixelRatio > 1f

    /**
     * 一个已解码位图是否已经"够清晰"，不需要再解一次。
     *
     * 原判断散在两处（requestDeepDecode 里 `currentWidth >= meta.width * 0.9`）。用比例表达，
     * 因为源图尺寸与解码尺寸同量纲，比较比例比比较绝对值更稳。
     */
    fun isDecodeGoodEnough(decodedEdge: Int, sourceEdge: Int, tolerance: Float = 0.9f): Boolean {
        if (sourceEdge <= 0) return true
        return decodedEdge.toFloat() >= sourceEdge * tolerance
    }
}
