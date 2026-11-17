package com.example.yumoflatimagemanager.macrobenchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 相册内网格滚动帧时长度量（验收「快速滑动无卡顿/无空白」）。用 [FrameTimingMetric] 的
 * frameDurationCpuMs（P90/P95）与 frameOverrunMs 判回归。
 *
 * 注意：滚动用固定次数 swipe 复现，不精确对齐「10 行/秒」，但足够做前后对比。
 * 真机/模拟器上的"是否出现空白"需另用录屏目视确认（无法用单测/指标自动判定）。
 */
@RunWith(AndroidJUnit4::class)
class ScrollBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun albumGridFastScroll() = rule.measureRepeated(
        packageName = Targets.PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        iterations = 5,
        startupMode = StartupMode.WARM,
        compilationMode = CompilationMode.DEFAULT,
    ) {
        pressHome()
        startActivityAndWait()
        // 进入「所有」大相册（内容最多、最能暴露滚动空白）
        device.findObject(By.text(Targets.ALL_ALBUM_LABEL))?.click()
        device.wait(Until.hasObject(By.pkg(Targets.PACKAGE)), 5_000)
        device.waitForIdle()

        // 快速上下滑动，制造连续出图压力
        val cx = device.displayWidth / 2
        val bottom = (device.displayHeight * 0.92f).toInt()
        val top = (device.displayHeight * 0.08f).toInt()
        // 快速甩动从头滑到尾，测快速滑动时新图进场的真实帧时长。
        // 15 次足以快速滑完整个网格；再多只是末尾空滑、显著拉长单轮耗时。
        repeat(15) {
            device.swipe(cx, bottom, cx, top, 10)
        }
        device.waitForIdle()
    }
}
