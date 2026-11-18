package com.example.yumoflatimagemanager.macrobenchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingGfxInfoMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 相册内网格滚动帧时长度量（验收「快速滑动无卡顿/无空白」）。
 *
 * **用 [FrameTimingGfxInfoMetric] 而不是 [FrameTimingMetric]**：后者依赖 perfetto 的
 * `android.surfaceflinger.frametimeline` 数据源，而本机模拟器抓出来的 trace 里一条帧切片都没有
 * （手动 `atrace gfx` 能抓到 Choreographer/doFrame，说明设备本身能抓帧，是 FrameTimeline 数据源缺失）。
 * 结果是整轮测量采到 0 帧、报 `At least one result is necessary, 0 found for frameDurationCpuMs`。
 * gfxinfo 走 `dumpsys gfxinfo` 的帧统计，不依赖 perfetto，实测可用。
 *
 * **导航必须放在 setupBlock 里**，不能放测量块：
 * 1. 进相册那一步本来就不该计入滚动指标；
 * 2. 更要紧的是它用的 UiAutomator 查询会持续占用 UiAutomation 通道，测量块里跑它会让
 *    帧指标一帧都采不到，最后报 `0 found for frameDurationCpuMs`——
 *    看起来像"没帧"，实际是测量通道被自己堵死了。
 *
 * 测量块里只做滑动。滚动用固定次数 swipe 复现，不精确对齐「10 行/秒」，够做前后对比。
 * 真机/模拟器上的"是否出现空白"需另用录屏目视确认（无法用单测/指标自动判定）。
 */
@RunWith(AndroidJUnit4::class)
class ScrollBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @OptIn(ExperimentalMetricApi::class)
    @Test
    fun albumGridFastScroll() = rule.measureRepeated(
        packageName = Targets.PACKAGE,
        metrics = listOf(FrameTimingGfxInfoMetric()),
        iterations = 5,
        startupMode = StartupMode.WARM,
        compilationMode = CompilationMode.DEFAULT,
        setupBlock = {
            // 重装会清掉媒体权限；不补的话测的是空网格。见 Permissions.kt。
            grantMediaPermissions()
            startActivityAndWait()
            device.waitForIdle()
            // 进「所有」大相册（内容最多、最能暴露滚动空白），并确认真的进到了网格
            openAllAlbum()
        },
    ) {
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
