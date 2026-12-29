package com.example.yumoflatimagemanager.ui.components.progress

import kotlin.math.floor

/**
 * 进度组件的**纯计算层**：不碰 Compose，可被普通 JVM 单测覆盖，也是变异测试的靶点。
 *
 * 这里只放「数值 → 视觉参数」的映射规则；凡是业务逻辑（谁在推进度、推进到哪）都不在这里。
 */
object ProgressMetrics {

    /**
     * 非零进度的最小可绘制比例。
     *
     * 为什么需要：0.4% 的进度画在 4dp 圆角轨道上会退化成 0 宽圆角矩形（看得见"没有"），
     * 或者干脆被裁掉，用户以为卡住了。给一个可见下限，保证"开始了"这件事有视觉证据。
     */
    const val MinVisibleFraction: Float = 0.015f

    /** 完成态保持满格的时长（毫秒）：先让用户看清 100%，再淡出。 */
    const val CompletionHoldMillis: Long = 400L

    /** 完成态淡出时长（毫秒）。 */
    const val FadeOutMillis: Long = 200L

    /** 进度变化的补间时长（毫秒）：150~250ms 区间，线性或轻微 ease，不许弹簧。 */
    const val ChangeDurationMillis: Int = 200

    /** indeterminate 一个循环的时长（毫秒）：匀速推进，不弹跳。 */
    const val IndeterminatePeriodMillis: Int = 1500

    /** 百分比到达多少才认为"完成"（浮点容差，避免 0.9999 永远差一点）。 */
    const val CompleteEpsilon: Float = 1e-4f

    /** 把任意浮点进度夹到 [0, 1]；NaN 视作 0（防上游除零漏出来把整条画崩）。 */
    fun clampFraction(value: Float): Float {
        if (value.isNaN()) return 0f
        return value.coerceIn(0f, 1f)
    }

    /** `已完成 / 总数` → 0..1 比例；总数非正时返回 0，不做除法。 */
    fun fraction(done: Int, total: Int): Float {
        if (total <= 0) return 0f
        return clampFraction(done.toFloat() / total.toFloat())
    }

    /**
     * 进度 → **填充宽度比例**（0..1）。这是「百分比映射」的唯一出口。
     *
     * 规则：0 就是 0（不留底），非 0 至少给 [MinVisibleFraction]。
     */
    fun fillFraction(progress: Float): Float {
        val clamped = clampFraction(progress)
        if (clamped <= 0f) return 0f
        if (clamped >= 1f) return 1f
        return clamped.coerceAtLeast(MinVisibleFraction)
    }

    /** 是否已经跑满。 */
    fun isComplete(progress: Float): Boolean = clampFraction(progress) >= (1f - CompleteEpsilon)

    /**
     * 进度 → 显示的整数百分比。
     *
     * 关键规则：**未跑满时最大只显示 99**。否则进度 99.6% 会被四舍五入成"100%"，
     * 而进度条还差一小截 —— 用户看到"100% 卡住不动"，是最典型的进度条丑点。
     */
    fun percentValue(progress: Float): Int {
        val clamped = clampFraction(progress)
        if (clamped >= 1f) return 100
        if (clamped <= 0f) return 0
        return minOf(99, floor(clamped * 100f).toInt())
    }

    /** 百分比文案（含 % 号），与 [percentValue] 同源，避免文案与图形不一致。 */
    fun percentText(progress: Float): String = "${percentValue(progress)}%"

    /**
     * 完成态整体透明度：先保满格 [CompletionHoldMillis]，再在 [FadeOutMillis] 内线性淡到 0。
     *
     * 用线性而非 ease：淡出是"退场"，不需要加速感；线性最不容易被看成抖动。
     */
    fun completionAlpha(elapsedMillis: Long): Float {
        if (elapsedMillis <= CompletionHoldMillis) return 1f
        val fadeElapsed = elapsedMillis - CompletionHoldMillis
        if (fadeElapsed >= FadeOutMillis) return 0f
        return 1f - (fadeElapsed.toFloat() / FadeOutMillis.toFloat())
    }

    /**
     * 系统是否要求「减少动效」。
     *
     * Android 的开发者选项「动画程序时长缩放」设成 0 时，Compose 的 MotionDurationScale 会变成 0；
     * 我们据此退化为静态表达，而不是照常播动画。
     */
    fun isReducedMotion(durationScale: Float): Boolean = durationScale <= 0f

    /**
     * 减少动效时 indeterminate 的静态替代：固定在第 10% 处的一段，宽度 = [IndeterminateSegmentFraction]。
     *
     * 不进动画、不闪，用户仍能看出"有一条正在进行的任务"。
     */
    fun staticIndeterminateStart(): Float = 0.10f

    /** indeterminate 滑动段的宽度比例（近似 M3 的单段推进视觉重量）。 */
    const val IndeterminateSegmentFraction: Float = 0.35f
}
