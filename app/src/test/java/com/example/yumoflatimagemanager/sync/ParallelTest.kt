package com.example.yumoflatimagemanager.sync

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * 并发工具 [mapConcurrent]/[forEachConcurrent] 的回归：
 * 1) 绝不超过并发度上限（否则限流/内存都会失控）；
 * 2) 返回结果**与输入同序**（保序红线依赖此性质）。
 */
class ParallelTest {

    @Test
    fun `并发度不超过上限`() = runTest {
        val peak = AtomicInteger(0)
        val current = AtomicInteger(0)
        (1..50).mapConcurrent(4) {
            val now = current.incrementAndGet()
            peak.updateAndGet { p -> maxOf(p, now) }
            delay(5)
            current.decrementAndGet()
            it
        }
        assertThat(peak.get()).isAtMost(4)
        // 也验证确实用满了并发（否则删掉 Semaphore 的变异可能悄悄退化为串行）
        assertThat(peak.get()).isAtLeast(2)
    }

    @Test
    fun `并发度 1 等价串行`() = runTest {
        val peak = AtomicInteger(0)
        val current = AtomicInteger(0)
        (1..20).mapConcurrent(1) {
            val now = current.incrementAndGet()
            peak.updateAndGet { p -> maxOf(p, now) }
            delay(1)
            current.decrementAndGet()
            it
        }
        assertThat(peak.get()).isEqualTo(1)
    }

    @Test
    fun `结果与输入同序`() = runTest {
        // 故意让先处理的项更慢：若实现按完成顺序收集，顺序就会乱。
        val input = (1..20).toList()
        val out = input.mapConcurrent(4) { n ->
            delay((20 - n).toLong())
            n * 10
        }
        assertThat(out).isEqualTo(input.map { it * 10 })
    }

    @Test
    fun `forEachConcurrent 全部执行`() = runTest {
        val counter = AtomicInteger(0)
        (1..30).forEachConcurrent(5) { counter.incrementAndGet() }
        assertThat(counter.get()).isEqualTo(30)
    }

    @Test
    fun `空输入返回空`() = runTest {
        assertThat(emptyList<Int>().mapConcurrent(4) { it }).isEmpty()
        emptyList<Int>().forEachConcurrent(4) { }
    }
}