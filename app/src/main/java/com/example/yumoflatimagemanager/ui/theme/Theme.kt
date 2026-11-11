package com.example.yumoflatimagemanager.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.example.yumoflatimagemanager.data.ActiveTheme
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ThemePresets

/**
 * 当前生效的主题色（7 色）。
 *
 * 为什么需要：M3 的语义槽装不下本项目自研配色的全部语义
 * （`secondaryStrokeColor` / `auxiliaryTextColor` 等没有对应槽位）。
 * 组件需要直接取这 7 色时用 `LocalActiveTheme.current`，不要写死色值。
 */
val LocalActiveTheme = staticCompositionLocalOf<ActiveTheme> {
    error("LocalActiveTheme 未提供：请用 YuMoFlatImageManagerTheme 包裹内容")
}

/** 固定统一错误红：不随预设 / 明暗派生（已确认决策）。 */
private val ErrorRed = Color(0xFFB3261E)
private val ErrorContainerLight = Color(0xFFF9DEDC)
private val OnErrorContainerLight = Color(0xFF410E0B)
private val ErrorContainerDark = Color(0xFF8C1D18)

@Composable
fun YuMoFlatImageManagerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    selectedPresetId: String = ConfigManager.readThemeConfig().selectedPresetId,
    content: @Composable () -> Unit
) {
    val preset = ThemePresets.allPresets.find { it.id == selectedPresetId }
        ?: ThemePresets.lavenderDream

    val activeTheme = remember(selectedPresetId, darkTheme) {
        ActiveTheme.fromPreset(preset, darkTheme)
    }

    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = activeTheme.accentColor,
            onPrimary = Color.White,
            primaryContainer = activeTheme.accentColor.copy(alpha = 0.3f),
            onPrimaryContainer = Color.White,
            inversePrimary = activeTheme.accentColor,
            secondary = activeTheme.primaryStrokeColor,
            onSecondary = activeTheme.textColor,
            secondaryContainer = activeTheme.primaryStrokeColor.copy(alpha = 0.24f),
            onSecondaryContainer = activeTheme.textColor,
            tertiary = activeTheme.secondaryStrokeColor,
            onTertiary = activeTheme.textColor,
            tertiaryContainer = activeTheme.secondaryStrokeColor.copy(alpha = 0.22f),
            onTertiaryContainer = activeTheme.textColor,
            background = activeTheme.backgroundColor,
            onBackground = activeTheme.textColor,
            surface = activeTheme.surfaceColor,
            onSurface = activeTheme.textColor,
            surfaceVariant = activeTheme.backgroundColor.copy(alpha = 0.8f),
            onSurfaceVariant = activeTheme.auxiliaryTextColor,
            surfaceTint = activeTheme.accentColor,
            inverseSurface = activeTheme.textColor,
            inverseOnSurface = activeTheme.backgroundColor,
            error = ErrorRed,
            onError = Color.White,
            errorContainer = ErrorContainerDark,
            onErrorContainer = ErrorContainerLight,
            outline = activeTheme.primaryStrokeColor,
            outlineVariant = activeTheme.primaryStrokeColor.copy(alpha = 0.4f),
            scrim = Color.Black,
            surfaceBright = activeTheme.surfaceColor,
            surfaceDim = activeTheme.backgroundColor,
            surfaceContainerLowest = activeTheme.surfaceColor,
            surfaceContainerLow = activeTheme.backgroundColor,
            surfaceContainer = activeTheme.backgroundColor,
            surfaceContainerHigh = lerp(activeTheme.backgroundColor, activeTheme.primaryStrokeColor, 0.08f),
            surfaceContainerHighest = lerp(activeTheme.backgroundColor, activeTheme.primaryStrokeColor, 0.16f),
        )
    } else {
        lightColorScheme(
            primary = activeTheme.accentColor,
            onPrimary = Color.White,
            primaryContainer = activeTheme.accentColor.copy(alpha = 0.15f),
            onPrimaryContainer = activeTheme.accentColor,
            inversePrimary = activeTheme.accentColor,
            secondary = activeTheme.primaryStrokeColor,
            onSecondary = activeTheme.textColor,
            secondaryContainer = activeTheme.primaryStrokeColor.copy(alpha = 0.20f),
            onSecondaryContainer = activeTheme.textColor,
            tertiary = activeTheme.secondaryStrokeColor,
            onTertiary = activeTheme.textColor,
            tertiaryContainer = activeTheme.secondaryStrokeColor.copy(alpha = 0.18f),
            onTertiaryContainer = activeTheme.textColor,
            background = activeTheme.backgroundColor,
            onBackground = activeTheme.textColor,
            surface = activeTheme.surfaceColor,
            onSurface = activeTheme.textColor,
            surfaceVariant = activeTheme.backgroundColor.copy(alpha = 0.8f),
            onSurfaceVariant = activeTheme.auxiliaryTextColor,
            surfaceTint = activeTheme.accentColor,
            inverseSurface = activeTheme.textColor,
            inverseOnSurface = activeTheme.backgroundColor,
            error = ErrorRed,
            onError = Color.White,
            errorContainer = ErrorContainerLight,
            onErrorContainer = OnErrorContainerLight,
            outline = activeTheme.primaryStrokeColor,
            outlineVariant = activeTheme.primaryStrokeColor.copy(alpha = 0.4f),
            scrim = Color.Black,
            surfaceBright = activeTheme.surfaceColor,
            surfaceDim = activeTheme.backgroundColor,
            surfaceContainerLowest = activeTheme.surfaceColor,
            surfaceContainerLow = activeTheme.backgroundColor,
            surfaceContainer = activeTheme.backgroundColor,
            surfaceContainerHigh = lerp(activeTheme.backgroundColor, activeTheme.primaryStrokeColor, 0.08f),
            surfaceContainerHighest = lerp(activeTheme.backgroundColor, activeTheme.primaryStrokeColor, 0.16f),
        )
    }

    CompositionLocalProvider(LocalActiveTheme provides activeTheme) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}
