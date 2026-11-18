package com.example.yumoflatimagemanager.ui.performance

import androidx.compose.animation.SplineBasedFloatDecayAnimationSpec
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.generateDecayAnimationSpec
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlin.math.abs

/**
 * **惯性收尾截断**（对应 性能规范 §7.3「惯性收尾截断」）。
 *
 * 要解决的问题：系统默认的 fling 是样条衰减，物理上"永远趋近但不到达"，
 * 于是甩一下之后画面会以极低速度**继续挪很久**（手指早抬起，画面还在慢慢爬）。
 * 在图片网格里这段长尾毫无信息量，还持续触发组合/解码，是"快滑结束后仍在掉帧"的来源之一。
 *
 * 规范给的判据是："速度跌破较低残余值**且**已走距离 ≠ 滚动器给的最终距离时，
 * 直接把最终位置改写为当前位置"。落到实现上只有两个条件：
 *
 * 1. **残余速度**：只有速度跌破 [residualVelocityPxPerSec] 才收手。样条衰减下这个点距离自然终点
 *    只剩 1~3 像素、60~90 毫秒（各初速实测），属于肉眼不可见的蠕动。
 * 2. **前段保护窗**：前 [minDurationMs] 内一律不干预，短促轻甩的手感原样保留。
 *
 * **不能按固定时长一刀切。** 曾经的实现加过 `maxDurationMs = 900ms` 硬上限，结果实测：
 * 8000px/s 的甩动自然应滑 6501px / 2322ms，在 900ms 处仍有 2892px/s 的速度——
 * 被硬切掉 1542px（5.7 行）；12000px/s 更是丢掉 4718px。用户反馈"上下滑动没惯性"即源于此。
 * 所以时长上限已删除：只要还在动，就让它把动能走完。
 *
 * 为什么不在 `animateScrollToItem` 上做（胶囊松手落位）：那是"定点动画"不是"惯性衰减"，
 * 长度由距离决定而非速度，不存在需要截断的长尾。
 */
class TruncatingFlingBehavior(
    density: Density,
    /** 残余速度阈值（px/s）：低于它说明只剩视觉上察觉不到的蠕动。 */
    private val residualVelocityPxPerSec: Float = RESIDUAL_VELOCITY_PX_PER_SEC,
    /** 在此之前的运动一律不干预（保证短促轻甩的手感原样保留）。 */
    private val minDurationMs: Long = MIN_FLING_MS,
) : FlingBehavior {

    // Float 衰减 spec → 包一层成通用 DecayAnimationSpec<Float>，
    // 这样能配合 AnimationState 用，从 AnimationScope 里直接读到当前速度与动画时间轴。
    private val decaySpec: DecayAnimationSpec<Float> =
        SplineBasedFloatDecayAnimationSpec(density).generateDecayAnimationSpec<Float>()

    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        if (abs(initialVelocity) < 1f) return initialVelocity

        var lastValue = 0f
        val animState = AnimationState(initialValue = 0f, initialVelocity = initialVelocity)

        // 注意：这是 **AnimationState 的扩展函数**（`animState.animateDecay(spec)`），
        // 不是顶层 `animateDecay(value, velocity, floatSpec)`。写成后者会被解析到 Float spec 版本。
        animState.animateDecay(decaySpec) {
            val delta = value - lastValue
            val consumed = scrollBy(delta)
            lastValue = value

            // 撞到边界：本帧想挪一个可见量、却一像素也没挪动，立刻收手
            // （否则撞墙后动画仍会跑完剩余时长，白烧 CPU）。
            // 判据必须是"consumed 接近 0"而不是"delta 与 consumed 有差距"：
            // 卡顿帧会产生一个巨大 delta 与略微不足的 consumed（如 4500 对 4490），
            // 用差距判定会把正常滑行误判成撞边界而中途硬停。
            if (abs(delta) > 1f && abs(consumed) < 0.5f) {
                cancelAnimation()
                return@animateDecay
            }

            // 用动画自己的时间轴算已播时长，不用墙钟——避免调度抖动被误判成"跑得久"
            val elapsedMs = (lastFrameTimeNanos - startTimeNanos) / 1_000_000L
            if (FlingTruncation.shouldStop(
                    elapsedMs = elapsedMs,
                    velocity = velocity,
                    minDurationMs = minDurationMs,
                    residualVelocity = residualVelocityPxPerSec
                )
            ) {
                cancelAnimation()
            }
        }
        // 正常结束或被截断：不再向父级回传速度（顶层列表无嵌套滚动需求）
        return 0f
    }

    companion object {
        /** 残余速度阈值：低于 ~60px/s 时一帧位移不足 1px，视觉上已是静止。 */
        private const val RESIDUAL_VELOCITY_PX_PER_SEC = 60f

        /** 前段保护窗：短促轻甩（<180ms）完全不干预。 */
        private const val MIN_FLING_MS = 180L
    }
}

/**
 * 惯性截断的判定规则（纯函数，便于精确钉住边界）。
 *
 * 只有两个条件，**没有时长上限**：只要还在动就不能拦，否则就是硬刹车。
 */
internal object FlingTruncation {
    fun shouldStop(
        elapsedMs: Long,
        velocity: Float,
        minDurationMs: Long,
        residualVelocity: Float,
    ): Boolean {
        // 保护窗内一律不干预：短促轻甩的正常收尾不能被打断
        if (elapsedMs < minDurationMs) return false
        // 速度已跌破残余阈值：一帧位移不足 1px，视觉上等于静止。
        // 用绝对值——向上甩速度为负，漏了 abs 会导致向上甩永不截断。
        return abs(velocity) <= residualVelocity
    }
}

/**
 * 组合期创建惯性收尾截断行为。按屏幕密度缓存（样条曲线与密度相关）。
 */
@Composable
fun rememberTruncatingFlingBehavior(): FlingBehavior {
    val density = LocalDensity.current
    return remember(density) { TruncatingFlingBehavior(density) }
}
