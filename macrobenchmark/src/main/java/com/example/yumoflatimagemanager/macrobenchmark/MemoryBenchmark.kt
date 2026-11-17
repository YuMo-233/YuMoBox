package com.example.yumoflatimagemanager.macrobenchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 内存峰值度量（验收「加载多图时内存峰值 ≤ 基线 120%」）。
 *
 * [MemoryUsageMetric] Mode.Max 采集操作期间的峰值（HeapSize / RssAnon 等），比手看 Profiler 更可复现。
 * 用「反复来回滚动大相册」制造缓存压力峰值（对应「1000 张不同图片」的极端场景）。
 *
 * 注意：实验性 API（@ExperimentalMetricApi），需要 API 33+ 的 Swap 子项在本机（API 34）可用。
 */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
class MemoryBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun memoryPeakDuringScroll() = rule.measureRepeated(
        packageName = Targets.PACKAGE,
        metrics = listOf(MemoryUsageMetric(MemoryUsageMetric.Mode.Max)),
        iterations = 5,
        startupMode = StartupMode.COLD,
        compilationMode = CompilationMode.DEFAULT,
    ) {
        pressHome()
        startActivityAndWait()
        device.waitForIdle()

        device.findObject(By.text(Targets.ALL_ALBUM_LABEL))?.click()
        device.wait(Until.hasObject(By.pkg(Targets.PACKAGE)), 5_000)
        device.waitForIdle()

        val cx = device.displayWidth / 2
        val bottom = (device.displayHeight * 0.92f).toInt()
        val top = (device.displayHeight * 0.08f).toInt()
        // 快速甩动：每次 swipe 时长压到很短（快 fling），从顶部一路甩到底部，
        // 目标 ~3s 内滑完整个相册（1000+ 张）。反复 swipe 到末尾只是不再滚动，不报错。
        repeat(150) {
            device.swipe(cx, bottom, cx, top, 10)
        }
        device.waitForIdle()
    }
}
