package com.example.yumoflatimagemanager.ui.drawer

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.yumoflatimagemanager.data.ThemePresets
import com.example.yumoflatimagemanager.ui.components.progress.ProgressContrast
import com.example.yumoflatimagemanager.ui.drawer.components.DrawerColors
import com.example.yumoflatimagemanager.ui.drawer.components.DrawerTokens
import com.example.yumoflatimagemanager.ui.drawer.components.drawerColorsFor
import com.example.yumoflatimagemanager.ui.theme.YuMoFlatImageManagerTheme
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.util.Collections

/**
 * 抽屉配色对比度验收：**每一套预设、明暗两态**都过 WCAG AA。
 *
 * 断言对象是 [drawerColorsFor] 真正推导出来的颜色（不是写死的十六进制），所以改预设、改主题、
 * 改推导规则都会落到这里。阈值来自 [DrawerTokens]：正文/小字 4.5:1，图标/描边/勾 3:1。
 * 背景不是白色而是 surface，所以"看起来够深"的主色也必须被 [DrawerTokens.ensure] 压过一遍。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DrawerColorContrastTest {

    @get:Rule
    val compose = createComposeRule()

    private data class Sample(val presetId: String, val dark: Boolean, val colors: DrawerColors)

    @Test
    fun `所有预设明暗两态的抽屉配色都满足对比度阈值`() {
        val samples = Collections.synchronizedList(mutableListOf<Sample>())
        compose.setContent {
            Column {
                ThemePresets.allPresets.forEach { preset ->
                    listOf(false, true).forEach { dark ->
                        key(preset.id, dark) {
                            YuMoFlatImageManagerTheme(selectedPresetId = preset.id, darkTheme = dark) {
                                val scheme = MaterialTheme.colorScheme
                                SideEffect {
                                    samples.add(Sample(preset.id, dark, drawerColorsFor(scheme)))
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()

        assertThat(samples).hasSize(ThemePresets.allPresets.size * 2)
        samples.toList().forEach { sample -> assertSample(sample) }
    }

    private fun assertSample(sample: Sample) {
        val label = "${sample.presetId}/${if (sample.dark) "dark" else "light"}"
        val c = sample.colors
        val surface = c.surface

        fun body(fg: Color, bg: Color, what: String) {
            val ratio = ProgressContrast.contrastRatio(fg, bg)
            assertWithMessage("$label 正文对比度 $what").that(ratio).isAtLeast(DrawerTokens.BodyContrast)
        }
        fun nonText(fg: Color, bg: Color, what: String) {
            val ratio = ProgressContrast.contrastRatio(fg, bg)
            assertWithMessage("$label 非文本对比度 $what").that(ratio).isAtLeast(DrawerTokens.NonTextContrast)
        }

        // ── 正文 / 小字（WCAG 1.4.3，≥4.5:1）──
        body(c.body, surface, "主文字 / 抽屉底")
        body(c.body, c.chipBg, "主文字 / 中性按钮底")
        body(c.body, c.selectedChipBg, "主文字 / 选中组底")
        body(c.secondary, surface, "次级文字 / 抽屉底")
        body(c.secondary, c.selectedChipBg, "次级文字 / 选中组底")
        body(c.secondary, c.activeRowBg, "次级文字 / 选中行底")
        body(c.secondary, c.excludedRowBg, "次级文字 / 排除行底")
        body(c.accentText, surface, "品牌文字 / 抽屉底")
        body(c.accentText, c.selectedChipBg, "品牌文字 / 选中组底")
        body(c.accentText, c.activeRowBg, "品牌文字 / 选中行底")
        body(c.accentText, c.excludedRowBg, "品牌文字 / 排除行底")
        body(c.accentText, c.chipBg, "品牌文字 / 中性按钮底")

        // ── 图标 / 描边 / 勾（WCAG 1.4.11，≥3:1）──
        nonText(c.accentFill, surface, "勾选圈实心 / 抽屉底")
        nonText(c.onAccent, c.accentFill, "勾 / 勾选圈实心")
        nonText(c.hairline, surface, "1dp 描边 / 抽屉底")
        nonText(c.neutralRing, surface, "未选勾选圈描边 / 抽屉底")
        nonText(c.danger, surface, "排除色 / 抽屉底")
        nonText(c.dangerFill, surface, "危险填充底 / 抽屉底")
        nonText(Color.White, c.dangerFill, "白图标 / 危险填充底")
    }
}