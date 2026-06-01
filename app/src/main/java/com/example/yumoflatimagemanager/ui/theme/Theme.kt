package com.example.yumoflatimagemanager.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val LightColorScheme = lightColorScheme(
    primary = MacaronLightAccent,
    secondary = MacaronLightPrimaryStroke,
    tertiary = MacaronLightSecondaryStroke,
    background = MacaronLightBackground,
    surface = MacaronLightSurface,
    onPrimary = Color.White,
    onSecondary = MacaronLightText,
    onTertiary = MacaronLightText,
    onBackground = MacaronLightText,
    onSurface = MacaronLightText,
    surfaceVariant = MacaronLightBackground.copy(alpha = 0.8f),
    onSurfaceVariant = MacaronLightAuxiliaryText,
    outline = MacaronLightPrimaryStroke,
)

private val DarkColorScheme = darkColorScheme(
    primary = MacaronDarkAccent,
    secondary = MacaronDarkPrimaryStroke,
    tertiary = MacaronDarkSecondaryStroke,
    background = MacaronDarkBackground,
    surface = MacaronDarkSurface,
    onPrimary = Color.White,
    onSecondary = MacaronDarkText,
    onTertiary = MacaronDarkText,
    onBackground = MacaronDarkText,
    onSurface = MacaronDarkText,
    surfaceVariant = MacaronDarkSurface.copy(alpha = 0.8f),
    onSurfaceVariant = MacaronDarkAuxiliaryText,
    outline = MacaronDarkPrimaryStroke,
)

@Composable
fun YuMoFlatImageManagerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
