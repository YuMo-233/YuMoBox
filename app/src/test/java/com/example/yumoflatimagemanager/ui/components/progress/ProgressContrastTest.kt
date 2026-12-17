package com.example.yumoflatimagemanager.ui.components.progress

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 非文本对比验收（WCAG 2.1 1.4.11）。
 *
 * 判定口径（报告里写明了取舍原因）：
 * - 硬断言：**填充 vs 轨道 >= 3:1** —— 进度的“状态”靠填充传达，这才是 1.4.11 的适用对象；
 * - 硬断言：轨道 vs 背景 >= TrackVisibilityMinimum —— 保证轨道不是隐形的；
 * - 说明：把轨道也硬拉到 3:1 会让浅色主题的填充必须接近纯黑（白底 3:1 的轨道亮度已 0.283，
 *   再要求填充与它 3:1，填充亮度只能 <= 0.05，即近黑），品牌色就没法用了，与“好看”目标冲突，故不做。
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class ProgressContrastTest {

    @get:Rule
    val compose = createComposeRule()

    private class Snapshot(val surface: Color, val colors: ProgressColors)

    private fun snapshot(scheme: ColorScheme): Snapshot {
        var out: Snapshot? = null
        compose.setContent {
            CompositionLocalProvider(LocalProgressMotionOverride provides false) {
                MaterialTheme(colorScheme = scheme) {
                    out = Snapshot(
                        surface = MaterialTheme.colorScheme.surface,
                        colors = progressColorsFor(ProgressStatus.Active),
                    )
                }
            }
        }
        compose.waitForIdle()
        return out ?: error("组合未产出快照")
    }

    @Test
    fun `浅色主题_填充对轨道与轨道对背景都达标`() {
        // 用最苛刻的浅绿当主色：它在白底上只有 2.1:1，必须被压成同色相 ink 才合格。
        val s = snapshot(lightColorScheme(primary = Color(0xFF2ECC71), surface = Color(0xFFFFFFFF)))
        val fillVsTrack = ProgressContrast.contrastRatio(s.colors.fill, s.colors.track)
        val trackVsSurface = ProgressContrast.contrastRatio(s.colors.track, s.surface)
        assertTrue("填充 vs 轨道 = $fillVsTrack 应 >= 3", fillVsTrack >= 3f)
        assertTrue(
            "轨道 vs 背景 = $trackVsSurface 应 >= ${ProgressContrast.TrackVisibilityMinimum}",
            trackVsSurface >= ProgressContrast.TrackVisibilityMinimum,
        )
        val fillVsSurface = ProgressContrast.contrastRatio(s.colors.fill, s.surface)
        assertTrue("填充 vs 背景 = $fillVsSurface 应 >= 4.5", fillVsSurface >= 4.5f)
    }

    @Test
    fun `深色主题_填充对轨道与轨道对背景都达标`() {
        val s = snapshot(darkColorScheme(primary = Color(0xFF2ECC71), surface = Color(0xFF16213E)))
        val fillVsTrack = ProgressContrast.contrastRatio(s.colors.fill, s.colors.track)
        val trackVsSurface = ProgressContrast.contrastRatio(s.colors.track, s.surface)
        assertTrue("填充 vs 轨道 = $fillVsTrack 应 >= 3", fillVsTrack >= 3f)
        assertTrue(
            "轨道 vs 背景 = $trackVsSurface 应 >= ${ProgressContrast.TrackVisibilityMinimum}",
            trackVsSurface >= ProgressContrast.TrackVisibilityMinimum,
        )
    }

    @Test
    fun `WCAG对比度公式黑对白为21比1`() {
        assertEquals(21f, ProgressContrast.contrastRatio(Color.Black, Color.White), 0.01f)
        assertEquals(1f, ProgressContrast.contrastRatio(Color.White, Color.White), 0.001f)
    }

    @Test
    fun `ensureContrast达不到就推导到达标`() {
        val mint = Color(0xFF2ECC71)
        assertTrue(ProgressContrast.contrastRatio(mint, Color.White) < 3f)
        val fixed = ProgressContrast.ensureContrast(mint, Color.White, 4.5f)
        assertTrue(ProgressContrast.contrastRatio(fixed, Color.White) >= 4.5f)
    }

    @Test
    fun `已达标的颜色不被改动`() {
        val deep = Color(0xFF1E874B)
        val same = ProgressContrast.ensureContrast(deep, Color.White, 4.5f)
        assertEquals(deep, same)
    }
}
