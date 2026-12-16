package com.example.yumoflatimagemanager.macrobenchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 冷/热启动度量。
 *
 * 指标：
 * - [StartupTimingMetric]：timeToInitialDisplayMs / timeToFullDisplayMs（后者由 App 侧
 *   `reportFullyDrawn()` 触发，我们已在首屏封面全显示时调用，见 HomeCoverMilestone）。
 * - [TraceSectionMetric] `yumo_snapshot_to_covers`：开屏快照淡出 → 首屏封面全显示 的毫秒数
 *   （本次核心自定义指标，目标 ≤500ms）。需要 benchmark 变体的 profileable 清单。
 *
 * iterations = 5：对应验收要求的「连续测试 5 次取均值」。
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    /** 冷启动（进程被杀后从图标启动）。 */
    @OptIn(ExperimentalMetricApi::class)
    @Test
    fun coldStartup() = rule.measureRepeated(
        packageName = Targets.PACKAGE,
        metrics = listOf(
            StartupTimingMetric(),
            TraceSectionMetric("yumo_snapshot_to_covers", TraceSectionMetric.Mode.First),
        ),
        iterations = 5,
        startupMode = StartupMode.COLD,
        // DEFAULT = Partial（UseIfAvailable），无需 root；被杀进程依赖 profileinstaller（已在 app 依赖）。
        compilationMode = androidx.benchmark.macro.CompilationMode.DEFAULT,
        setupBlock = { primeHomeSnapshot() },
    ) {
        pressHome()
        startActivityAndWait()
        waitForFirstScreenCovers()
    }

    /**
     * 后台→前台（Activity 不重建的 resume）首帧耗时：验收「热启动返回首页 ≤100ms」的真实路径。
     * 用 Trace 段 `yumo_resume_to_frame`（CheckAndRequestPermissions 的 RESUMED 入口埋点）。
     */
    @OptIn(ExperimentalMetricApi::class)
    @Test
    fun resumeFromBackground() = rule.measureRepeated(
        packageName = Targets.PACKAGE,
        metrics = listOf(TraceSectionMetric("yumo_resume_to_frame", TraceSectionMetric.Mode.First)),
        iterations = 5,
        startupMode = StartupMode.WARM,
        compilationMode = androidx.benchmark.macro.CompilationMode.DEFAULT,
        setupBlock = { primeHomeSnapshot() },
    ) {
        pressHome()
        device.waitForIdle()
        startActivityAndWait()
        device.waitForIdle()
    }

    /** 热启动 / 后台回前台（对应「从后台切回首页」）。 */
    @Test
    fun warmStartup() = rule.measureRepeated(
        packageName = Targets.PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        iterations = 5,
        startupMode = StartupMode.WARM,
        compilationMode = androidx.benchmark.macro.CompilationMode.DEFAULT,
        setupBlock = { primeHomeSnapshot() },
    ) {
        pressHome()
        startActivityAndWait()
        device.waitForIdle()
    }
}

/**
 * 造出「下次冷启动用到的首页快照」：先正常进入一次首页（App 会在 onPause 且有相册时截屏保存），
 * 再退到后台触发截屏。没有快照时冷启动不会走开屏淡出，`yumo_snapshot_to_covers` 段就不成立。
 */
internal fun MacrobenchmarkScope.primeHomeSnapshot() {
    // 重装会清掉媒体权限。没有权限时首页 0 个相册，也就没有"首页封面"可测，
    // 冷启动数字会低得毫无意义。见 Permissions.kt。
    grantMediaPermissions()
    pressHome()
    startActivityAndWait()
    // 等首屏封面完成（reportFullyDrawn 已触发），确保相册数据已就绪
    device.waitForIdle()
    // 回到桌面：触发 MainActivity.onPause → 截屏保存首页快照
    pressHome()
    device.waitForIdle()
}

/** 等待首屏封面完成（App 内 reportFullyDrawn 已触发）。简单以空闲 + 轮询兜底，不做像素断言。 */
internal fun MacrobenchmarkScope.waitForFirstScreenCovers() {
    device.waitForIdle()
}
