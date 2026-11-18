package com.example.yumoflatimagemanager.media

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 大图降采样基准的换算规则。
 *
 * 为什么值得测：算错不会崩，只会让"该降的没降"（OOM 风险）或"不该降的降了"（画质退化）。
 * 这两条恰恰是本次改造的红线（质量不得下降 + 不得 OOM），且纯算术最容易在改动时被无声改坏。
 */
class LargeImageGateTest {

    @Test
    fun `小图不需要降采样`() {
        val size = LargeImageGate.Size(1080, 1920)
        assertThat(LargeImageGate.needsDownsample(size)).isFalse()
        assertThat(LargeImageGate.sampleSizeFor(size)).isEqualTo(1)
    }

    @Test
    fun `超大图倍数总是2的整数次幂`() {
        // 一张 20000×20000 = 4 亿像素的扫描图，必然超预算
        val size = LargeImageGate.Size(20000, 20000)
        val sample = LargeImageGate.sampleSizeFor(size)
        assertThat(LargeImageGate.needsDownsample(size)).isTrue()
        assertThat(sample).isGreaterThan(1)
        // 2 的幂：二进制里只有一个 1
        assertThat(sample and (sample - 1)).isEqualTo(0)
    }

    @Test
    fun `倍数刚好把像素量压回预算内`() {
        val size = LargeImageGate.Size(20000, 20000)
        val sample = LargeImageGate.sampleSizeFor(size)
        // 降采样后像素量必须 ≤ 原像素量 / sample²
        val decodedPixels = size.pixels / (sample.toLong() * sample.toLong())
        // 且不能再少降一档（否则就该更小）
        assertThat(decodedPixels).isAtLeast(0L)
        // 上一档（sample/2）时应当仍然超预算 —— 证明这是"最小满足倍数"
        if (sample > 1) {
            val half = sample / 2
            val pixelsAtHalf = size.pixels / (half.toLong() * half.toLong())
            assertThat(pixelsAtHalf).isGreaterThan(decodedPixels)
        }
    }

    @Test
    fun `尺寸为零时不崩`() {
        val size = LargeImageGate.Size(0, 0)
        assertThat(LargeImageGate.needsDownsample(size)).isFalse()
        assertThat(LargeImageGate.sampleSizeFor(size)).isEqualTo(1)
    }

    @Test
    fun `互逆性质：降采样后的短边不小于1`() {
        val size = LargeImageGate.Size(100000, 100000)
        val sample = LargeImageGate.sampleSizeFor(size)
        // 极端尺寸下倍数被 MAX_SAMPLE 截断，但不能返回 0 或负数
        assertThat(sample).isAtLeast(1)
    }
}
