package com.example.yumoflatimagemanager.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ThemePresets

@Composable
fun YuMoFlatImageManagerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    selectedPresetId: String = ConfigManager.readThemeConfig().selectedPresetId,
    content: @Composable () -> Unit
) {
    val preset = ThemePresets.allPresets.find { it.id == selectedPresetId }
        ?: ThemePresets.lavenderDream
    
    val activeTheme = remember(selectedPresetId, darkTheme) {
        com.example.yumoflatimagemanager.data.ActiveTheme.fromPreset(preset, darkTheme)
    }
    
    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = activeTheme.accentColor,
            secondary = activeTheme.primaryStrokeColor,
            tertiary = activeTheme.secondaryStrokeColor,
            background = activeTheme.backgroundColor,
            surface = activeTheme.surfaceColor,
            onPrimary = Color.White,
            onSecondary = activeTheme.textColor,
            onTertiary = activeTheme.textColor,
            onBackground = activeTheme.textColor,
            onSurface = activeTheme.textColor,
            surfaceVariant = activeTheme.backgroundColor.copy(alpha = 0.8f),
            onSurfaceVariant = activeTheme.auxiliaryTextColor,
            outline = activeTheme.primaryStrokeColor,
            primaryContainer = activeTheme.accentColor.copy(alpha = 0.3f),
            onPrimaryContainer = Color.White,
        )
    } else {
        lightColorScheme(
            primary = activeTheme.accentColor,
            secondary = activeTheme.primaryStrokeColor,
            tertiary = activeTheme.secondaryStrokeColor,
            background = activeTheme.backgroundColor,
            surface = activeTheme.surfaceColor,
            onPrimary = Color.White,
            onSecondary = activeTheme.textColor,
            onTertiary = activeTheme.textColor,
            onBackground = activeTheme.textColor,
            onSurface = activeTheme.textColor,
            surfaceVariant = activeTheme.backgroundColor.copy(alpha = 0.8f),
            onSurfaceVariant = activeTheme.auxiliaryTextColor,
            outline = activeTheme.primaryStrokeColor,
            primaryContainer = activeTheme.accentColor.copy(alpha = 0.15f),
            onPrimaryContainer = activeTheme.accentColor,
        )
    }
    
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
