package com.example.yumoflatimagemanager.data

import androidx.compose.ui.graphics.Color
import com.squareup.moshi.JsonClass

/**
 * Theme preset definitions for the macaron palette system
 */
data class ThemePreset(
    val id: String,
    val name: String,
    val primaryStrokeColor: Color,
    val secondaryStrokeColor: Color,
    val backgroundColor: Color,
    val surfaceColor: Color,
    val textColor: Color,
    val auxiliaryTextColor: Color,
    val accentColor: Color,
    val darkBackgroundColor: Color,
    val darkSurfaceColor: Color,
    val darkTextColor: Color,
    val darkAuxiliaryTextColor: Color,
    val darkPrimaryStrokeColor: Color,
    val darkSecondaryStrokeColor: Color,
    val darkAccentColor: Color,
)

/**
 * All built-in macaron theme presets
 */
object ThemePresets {
    val lavenderDream = ThemePreset(
        id = "lavender_dream",
        name = "薰衣草梦",
        primaryStrokeColor = Color(0xFFC3B1E1),
        secondaryStrokeColor = Color(0xFFF5B7B1),
        backgroundColor = Color(0xFFFAF5FF),
        surfaceColor = Color(0xFFFFFFFF),
        textColor = Color(0xFF2D3436),
        auxiliaryTextColor = Color(0xFF636E72),
        accentColor = Color(0xFF9B59B6),
        darkBackgroundColor = Color(0xFF1A1A2E),
        darkSurfaceColor = Color(0xFF16213E),
        darkTextColor = Color(0xFFDFE6E9),
        darkAuxiliaryTextColor = Color(0xFFB2BEC3),
        darkPrimaryStrokeColor = Color(0xFFA08FD0),
        darkSecondaryStrokeColor = Color(0xFFE09B94),
        darkAccentColor = Color(0xFFBB86FC),
    )

    val mintCandy = ThemePreset(
        id = "mint_candy",
        name = "薄荷奶糖",
        primaryStrokeColor = Color(0xFFA8E6CF),
        secondaryStrokeColor = Color(0xFFFFD3B6),
        backgroundColor = Color(0xFFF0FFF4),
        surfaceColor = Color(0xFFFFFFFF),
        textColor = Color(0xFF2D3436),
        auxiliaryTextColor = Color(0xFF636E72),
        accentColor = Color(0xFF2ECC71),
        darkBackgroundColor = Color(0xFF1A1A2E),
        darkSurfaceColor = Color(0xFF16213E),
        darkTextColor = Color(0xFFDFE6E9),
        darkAuxiliaryTextColor = Color(0xFFB2BEC3),
        darkPrimaryStrokeColor = Color(0xFF8FD4B6),
        darkSecondaryStrokeColor = Color(0xFFE8BD9E),
        darkAccentColor = Color(0xFF55EFC4),
    )

    val peachOolong = ThemePreset(
        id = "peach_oolong",
        name = "蜜桃乌龙",
        primaryStrokeColor = Color(0xFFF8C8DC),
        secondaryStrokeColor = Color(0xFFFFEAA7),
        backgroundColor = Color(0xFFFFF5F5),
        surfaceColor = Color(0xFFFFFFFF),
        textColor = Color(0xFF2D3436),
        auxiliaryTextColor = Color(0xFF636E72),
        accentColor = Color(0xFFE84393),
        darkBackgroundColor = Color(0xFF1A1A2E),
        darkSurfaceColor = Color(0xFF16213E),
        darkTextColor = Color(0xFFDFE6E9),
        darkAuxiliaryTextColor = Color(0xFFB2BEC3),
        darkPrimaryStrokeColor = Color(0xFFE0A8C8),
        darkSecondaryStrokeColor = Color(0xFFE8D894),
        darkAccentColor = Color(0xFFFF7EB3),
    )

    val seaSaltCaramel = ThemePreset(
        id = "sea_salt_caramel",
        name = "海盐焦糖",
        primaryStrokeColor = Color(0xFF81ECEC),
        secondaryStrokeColor = Color(0xFFFFEAA7),
        backgroundColor = Color(0xFFF5F0EB),
        surfaceColor = Color(0xFFFFFFFF),
        textColor = Color(0xFF2D3436),
        auxiliaryTextColor = Color(0xFF636E72),
        accentColor = Color(0xFF0984E3),
        darkBackgroundColor = Color(0xFF1A1A2E),
        darkSurfaceColor = Color(0xFF16213E),
        darkTextColor = Color(0xFFDFE6E9),
        darkAuxiliaryTextColor = Color(0xFFB2BEC3),
        darkPrimaryStrokeColor = Color(0xFF6FD8D8),
        darkSecondaryStrokeColor = Color(0xFFE8D894),
        darkAccentColor = Color(0xFF74B9FF),
    )

    val vanillaCream = ThemePreset(
        id = "vanilla_cream",
        name = "奶油香草",
        primaryStrokeColor = Color(0xFFDDA0DD),
        secondaryStrokeColor = Color(0xFF98D8C8),
        backgroundColor = Color(0xFFFFFDF7),
        surfaceColor = Color(0xFFFFFFFF),
        textColor = Color(0xFF2D3436),
        auxiliaryTextColor = Color(0xFF636E72),
        accentColor = Color(0xFF6C5CE7),
        darkBackgroundColor = Color(0xFF1A1A2E),
        darkSurfaceColor = Color(0xFF16213E),
        darkTextColor = Color(0xFFDFE6E9),
        darkAuxiliaryTextColor = Color(0xFFB2BEC3),
        darkPrimaryStrokeColor = Color(0xFFC88DC8),
        darkSecondaryStrokeColor = Color(0xFF7EC0AF),
        darkAccentColor = Color(0xFFA29BFE),
    )

    val allPresets: List<ThemePreset> = listOf(
        lavenderDream,
        mintCandy,
        peachOolong,
        seaSaltCaramel,
        vanillaCream,
    )
}

/**
 * User's current theme configuration
 */
@JsonClass(generateAdapter = true)
data class ThemeConfig(
    var selectedPresetId: String = "lavender_dream",
    // 长列表右侧的拖拽快滚胶囊是否常驻：true = 进入列表即显示、滚动后不淡出。
    // 默认 false，保持既有观感（滚动才出现、静止后淡出）。
    var persistentScrollThumb: Boolean = false,
)

/**
 * Active theme colors resolved from current preset + dark mode
 */
data class ActiveTheme(
    val primaryStrokeColor: Color,
    val secondaryStrokeColor: Color,
    val backgroundColor: Color,
    val surfaceColor: Color,
    val textColor: Color,
    val auxiliaryTextColor: Color,
    val accentColor: Color,
) {
    companion object {
        fun fromPreset(preset: ThemePreset, isDark: Boolean): ActiveTheme {
            return if (isDark) {
                ActiveTheme(
                    primaryStrokeColor = preset.darkPrimaryStrokeColor,
                    secondaryStrokeColor = preset.darkSecondaryStrokeColor,
                    backgroundColor = preset.darkBackgroundColor,
                    surfaceColor = preset.darkSurfaceColor,
                    textColor = preset.darkTextColor,
                    auxiliaryTextColor = preset.darkAuxiliaryTextColor,
                    accentColor = preset.darkAccentColor,
                )
            } else {
                ActiveTheme(
                    primaryStrokeColor = preset.primaryStrokeColor,
                    secondaryStrokeColor = preset.secondaryStrokeColor,
                    backgroundColor = preset.backgroundColor,
                    surfaceColor = preset.surfaceColor,
                    textColor = preset.textColor,
                    auxiliaryTextColor = preset.auxiliaryTextColor,
                    accentColor = preset.accentColor,
                )
            }
        }
    }
}
