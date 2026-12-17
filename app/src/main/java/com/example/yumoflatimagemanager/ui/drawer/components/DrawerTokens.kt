package com.example.yumoflatimagemanager.ui.drawer.components

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.example.yumoflatimagemanager.ui.components.progress.ProgressContrast
import com.example.yumoflatimagemanager.ui.theme.StatusColors

/**
 * 标签抽屉（标签组导航 / 组管理 / 标签行 / 搜索条）用到的颜色，全部由主题语义槽**推导**而来。
 *
 * 推导而不是写死色值的理由：
 * 1. 抽屉要在 7 套马卡龙预设 + 明暗两态下都成立，写死色值必然在某一套里掉对比度；
 * 2. 对比度是硬约束（WCAG 2.1 AA：正文 4.5:1、非文本控件 3:1），推导把"是否达标"变成
 *    可由 [DrawerTokens] 单点保证、由单测逐条断言的事情，而不是靠肉眼挑色；
 * 3. 浅底上品牌色当文字只有 4.01:1（薰衣草紫叠 12% 底），必须压深到达标——
 *    这正是 [ProgressContrast.ensureContrast] 已有的能力，复用同一套口径，别再造一套。
 */
@Immutable
data class DrawerColors(
    /** 抽屉底色。 */
    val surface: Color,
    /** 主文字：标签名、组名、抽屉标题（≥4.5:1）。 */
    val body: Color,
    /** 次级文字：计数、辅助说明（≥4.5:1，不能靠半透明降级）。 */
    val secondary: Color,
    /** 品牌色文字：计数主值、选中 chip、文字按钮（≥4.5:1）。 */
    val accentText: Color,
    /** 品牌色实心：勾选圈填充、选中 chip 描边（非文本 ≥3:1）。 */
    val accentFill: Color,
    /** 品牌实心上的勾：按对比度自动取白或取墨色（≥3:1）。 */
    val onAccent: Color,
    /** 1dp 描边：chip 未选中、搜索框、分隔线加强（≥3:1）。 */
    val hairline: Color,
    /** 勾选圈未选中描边（2dp，中性，≥3:1）。 */
    val neutralRing: Color,
    /** 排除态（非文本 ≥3:1；文字另配删除线，不靠颜色单独承载状态）。 */
    val danger: Color,
    /** 危险色**填充**底（左滑露出的「删除标签 / 移除引用」底）：白图标在其上 ≥3:1。 */
    val dangerFill: Color,
    /** 选中 chip 底：品牌色 12% 叠在 surface 上。 */
    val selectedChipBg: Color,
    /** 未选中 chip 底：中性 6% 叠在 surface 上（与描边一起表达可点）。 */
    val chipBg: Color,
    /** 选中（激活）标签行底：品牌色 8% 叠在 surface 上。 */
    val activeRowBg: Color,
    /** 排除标签行底：危险色 8% 叠在 surface 上。 */
    val excludedRowBg: Color,
    /** 分组标题下方的 1px 分隔线（装饰性，不承担信息）。 */
    val divider: Color,
)

/**
 * 抽屉配色推导规则与阈值。
 *
 * 所有阈值都是 WCAG 2.1 的硬数值，不做"看起来差不多"的调整。
 */
object DrawerTokens {
    /** 正文/小字对比度目标（WCAG 1.4.3 AA）。 */
    const val BodyContrast: Float = 4.5f

    /** 图标、描边、勾选圈等非文本控件对比度目标（WCAG 1.4.11 AA）。 */
    const val NonTextContrast: Float = 3f

    /** 选中 chip 底的品牌色透明度（设计规范要求"品牌色 12% 底"）。 */
    const val SelectedChipAlpha: Float = 0.12f

    /** 未选中 chip 底的中性墨色透明度。 */
    const val ChipInkAlpha: Float = 0.06f

    /** 激活标签行底的品牌色透明度。 */
    const val ActiveRowAlpha: Float = 0.08f

    /** 排除标签行底的危险色透明度。 */
    const val ExcludedRowAlpha: Float = 0.08f

    /** 分隔线的不透明度（叠在 surface 上）。 */
    const val DividerAlpha: Float = 0.16f

    /** 把 [color] 朝远离 [against] 的方向推到达标；已达标原样返回。 */
    fun ensure(color: Color, against: Color, target: Float): Color =
        ProgressContrast.ensureContrast(color, against, target)

    /** 白色勾在品牌实心上是否够 3:1；不够就换墨色勾（深色主题下白勾只有 2.65:1）。 */
    fun checkMarkOn(accent: Color): Color =
        if (ProgressContrast.contrastRatio(Color.White, accent) >= NonTextContrast) {
            Color.White
        } else {
            ensure(Color.Black, accent, NonTextContrast)
        }
}

/** 按当前 [ColorScheme] 推导整套抽屉配色（纯函数，单测直接调）。 */
fun drawerColorsFor(scheme: ColorScheme): DrawerColors {
    val surface = scheme.surface
    val selectedChipBg = scheme.primary.copy(alpha = DrawerTokens.SelectedChipAlpha).compositeOver(surface)
    // 品牌实心（勾选圈填充）要做非文本控件，浅色预设里粉/黄这类主色在白底上不足 3:1，先压到 3:1
    val accentFill = DrawerTokens.ensure(scheme.primary, surface, DrawerTokens.NonTextContrast)
    // 品牌文字要同时压得住三种底：surface、选中 chip 的 12% 底、选中行的 8% 底。
    // 12% 底是最"吃"对比度的那一层（浅色下比 surface 暗、深色下比 surface 亮），对着它达标即可覆盖其余。
    val accentText = DrawerTokens.ensure(
        DrawerTokens.ensure(scheme.primary, surface, DrawerTokens.BodyContrast),
        selectedChipBg,
        DrawerTokens.BodyContrast,
    )
    // 次级文字同理：它要出现在 12% 底 / 8% 底上（计数、组行副标题），按最苛刻的 12% 底压一次
    val secondary = DrawerTokens.ensure(
        DrawerTokens.ensure(scheme.onSurfaceVariant, surface, DrawerTokens.BodyContrast),
        selectedChipBg,
        DrawerTokens.BodyContrast,
    )
    return DrawerColors(
        surface = surface,
        body = DrawerTokens.ensure(scheme.onSurface, surface, DrawerTokens.BodyContrast),
        secondary = secondary,
        accentText = accentText,
        accentFill = accentFill,
        onAccent = DrawerTokens.checkMarkOn(accentFill),
        hairline = DrawerTokens.ensure(scheme.onSurfaceVariant, surface, DrawerTokens.NonTextContrast),
        neutralRing = DrawerTokens.ensure(scheme.onSurfaceVariant, surface, DrawerTokens.NonTextContrast),
        danger = DrawerTokens.ensure(StatusColors.Danger, surface, DrawerTokens.NonTextContrast),
        dangerFill = DrawerTokens.ensure(StatusColors.Destructive, Color.White, DrawerTokens.NonTextContrast),
        selectedChipBg = selectedChipBg,
        chipBg = scheme.onSurface.copy(alpha = DrawerTokens.ChipInkAlpha).compositeOver(surface),
        activeRowBg = scheme.primary.copy(alpha = DrawerTokens.ActiveRowAlpha).compositeOver(surface),
        excludedRowBg = StatusColors.Danger.copy(alpha = DrawerTokens.ExcludedRowAlpha).compositeOver(surface),
        divider = scheme.onSurface.copy(alpha = DrawerTokens.DividerAlpha).compositeOver(surface),
    )
}

/** Compose 侧取当前主题的抽屉配色。 */
@Composable
@ReadOnlyComposable
fun drawerColors(): DrawerColors = drawerColorsFor(MaterialTheme.colorScheme)
