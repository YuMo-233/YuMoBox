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
        val top = (device.displayHeight * 0.20f).toInt()
        val bottom = (device.displayHeight * 0.80f).toInt()
        // 来回滚 20 轮，尽量让大量不同图片进出内存缓存，逼近峰值
        repeat(20) {
            device.swipe(cx, bottom, cx, top, 6)
            device.swipe(cx, top, cx, bottom, 6)
        }
        device.waitForIdle()
    }
}
