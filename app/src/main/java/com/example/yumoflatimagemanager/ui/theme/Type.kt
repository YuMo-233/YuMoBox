package com.example.yumoflatimagemanager.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 标题与数字的等宽字体族。
 *
 * **刻意保留**（已确认）：这是本项目的标题视觉语言——headline* 与 titleSmall 用等宽，
 * 让「标题/计数」与正文区分开。不要"顺手统一成 Default"，那会把风格改没。
 */
private val MonoFontFamily = FontFamily.Monospace

/**
 * 排版字号表（单位 sp）。
 *
 * 抽成具名常量而不是散在每级 TextStyle 里的字面量，理由：
 * 1. 字号是"排版尺度"，集中一处才能一眼看出层级递进是否合理；
 * 2. 让「业务代码不得硬编码字号」这条规则在定义层也自洽
 *    （定义层也不出现 `fontSize = N.sp` 字面量）。
 */
private object TypeSize {
    const val displayLarge = 40
    const val displayMedium = 36
    const val displaySmall = 32
    const val headlineLarge = 32
    const val headlineMedium = 28
    const val headlineSmall = 20
    const val titleLarge = 22
    const val titleMedium = 16
    const val titleSmall = 14
    const val bodyLarge = 16
    const val bodyMedium = 14
    const val bodySmall = 12
    const val labelLarge = 14
    const val labelMedium = 12
    const val labelSmall = 11
}

val Typography = Typography(
    // 三级 display 原先缺失（走 M3 默认风格，与全局割裂）。沿用 headline 的等宽风格补齐。
    displayLarge = TextStyle(
        fontFamily = MonoFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = TypeSize.displayLarge.sp,
        lineHeight = 48.sp,
        letterSpacing = 0.sp,
    ),
    displayMedium = TextStyle(
        fontFamily = MonoFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = TypeSize.displayMedium.sp,
        lineHeight = 44.sp,
        letterSpacing = 0.sp,
    ),
    displaySmall = TextStyle(
        fontFamily = MonoFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = TypeSize.displaySmall.sp,
        lineHeight = 40.sp,
        letterSpacing = 0.sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = MonoFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = TypeSize.headlineLarge.sp,
        lineHeight = 40.sp,
        letterSpacing = 0.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = MonoFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = TypeSize.headlineMedium.sp,
        lineHeight = 36.sp,
        letterSpacing = 0.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = MonoFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = TypeSize.headlineSmall.sp,
        lineHeight = 28.sp,
        letterSpacing = 0.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = TypeSize.titleLarge.sp,
        lineHeight = 28.sp,
        letterSpacing = 0.5.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = TypeSize.titleMedium.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.15.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = MonoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = TypeSize.titleSmall.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.5.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = TypeSize.bodyLarge.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.5.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = TypeSize.bodyMedium.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.25.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = TypeSize.bodySmall.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = TypeSize.labelLarge.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = TypeSize.labelMedium.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Light,
        fontSize = TypeSize.labelSmall.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp,
    ),
)
