package com.example.yumoflatimagemanager.macrobenchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 「相册详情 → 返回首页」耗时（验收「返回首页封面零等待 ≤50ms」）。
 *
 * 指标 = Trace 段 `yumo_back_to_home`（MainActivity 内埋点：状态切回 Albums → 下一帧渲染完成）。
 * 返回是纯状态翻转、不重载数据，封面位图在内存缓存里 → 预期为单帧级。
 */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
class BackToHomeBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun backToHomeFromAlbum() = rule.measureRepeated(
        packageName = Targets.PACKAGE,
        metrics = listOf(TraceSectionMetric("yumo_back_to_home", TraceSectionMetric.Mode.First)),
        iterations = 5,
        startupMode = StartupMode.WARM,
        compilationMode = CompilationMode.DEFAULT,
    ) {
        pressHome()
        startActivityAndWait()
        device.waitForIdle()
        // 进「所有」相册
        device.findObject(By.text(Targets.ALL_ALBUM_LABEL))?.click()
        device.wait(Until.hasObject(By.pkg(Targets.PACKAGE)), 5_000)
        device.waitForIdle()
        // 按返回键回首页（触发 yumo_back_to_home 段）
        device.pressBack()
        device.waitForIdle()
    }
}
