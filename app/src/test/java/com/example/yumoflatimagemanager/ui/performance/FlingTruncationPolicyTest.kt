package com.example.yumoflatimagemanager.ui.performance

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 惯性收尾截断的判定规则。
 *
 * 为什么值得测：截断只靠一个时间+速度的条件，写错会让**每一次甩动都被硬切**（手感断裂）
 * 或**完全不起作用**（长尾照旧）。两种错误都不会崩、不会有日志，只有用户能感觉到。
 * 把判定抽成纯函数后，边界值可以精确钉住。
 */
class FlingTruncationPolicyTest {

    private fun shouldStop(
        elapsedMs: Long,
        velocity: Float,
        minMs: Long = 180L,
        maxMs: Long = 900L,
        residual: Float = 60f
    ) = FlingTruncation.shouldStop(
        elapsedMs = elapsedMs,
        velocity = velocity,
        minDurationMs = minMs,
        maxDurationMs = maxMs,
        residualVelocity = residual
    )

    @Test
    fun `保护窗内即便速度很低也不截断`() {
        // 轻甩 100ms 就停 → 这是正常短甩，不能被当作长尾切掉
        assertThat(shouldStop(elapsedMs = 100, velocity = 10f)).isFalse()
    }

    @Test
    fun `保护窗之外速度仍高时不截断`() {
        // 300ms 但还在以 2000px/s 飞 → 正当运动，不能打断
        assertThat(shouldStop(elapsedMs = 300, velocity = 2000f)).isFalse()
    }

    @Test
    fun `保护窗之外速度跌破残余阈值即截断`() {
        assertThat(shouldStop(elapsedMs = 300, velocity = 55f)).isTrue()
    }

    @Test
    fun `超过最大时长无条件截断`() {
        // 即便速度还很高，跑够 900ms 也收手（长尾上限）
        assertThat(shouldStop(elapsedMs = 900, velocity = 3000f)).isTrue()
    }

    @Test
    fun `速度阈值边界`() {
        // 恰好等于阈值：视为"已跌破"（<= 判定）
        assertThat(shouldStop(elapsedMs = 500, velocity = 60f)).isTrue()
        assertThat(shouldStop(elapsedMs = 500, velocity = 61f)).isFalse()
    }

    @Test
    fun `负速度也按绝对值判定`() {
        // 向上甩速度为负，判定必须用绝对值，否则向上甩永远不截断
        assertThat(shouldStop(elapsedMs = 500, velocity = -30f)).isTrue()
        assertThat(shouldStop(elapsedMs = 500, velocity = -2000f)).isFalse()
    }
}
