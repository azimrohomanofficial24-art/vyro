package com.supaspeed.pro.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.supaspeed.pro.settings.ThemeMode

private val VyroLightColors = lightColorScheme(
    primary = VyroRed,
    onPrimary = Color.White,
    secondary = VyroRedGlow,
    onSecondary = Color.White,
    tertiary = VyroDeepRed,
    background = Color.White,
    onBackground = Color(0xFF17142C),
    surface = Color.White,
    onSurface = Color(0xFF17142C),
    surfaceVariant = VyroElevated,
    onSurfaceVariant = VyroMuted,
    outline = VyroBorder,
    error = VyroError,
)

private val VyroDarkColors = darkColorScheme(
    primary = VyroRed,
    onPrimary = Color.White,
    secondary = VyroRedGlow,
    onSecondary = Color.White,
    tertiary = VyroDeepRed,
    background = VyroBackground,
    onBackground = VyroText,
    surface = VyroSurface,
    onSurface = VyroText,
    surfaceVariant = VyroElevated,
    onSurfaceVariant = VyroMuted,
    outline = VyroBorder,
    error = VyroError,
)

@Composable
fun VyroTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (darkTheme) VyroDarkColors else VyroLightColors,
        typography = VyroTypography,
        content = content,
    )
}

@Deprecated(
    "Use VyroTheme instead",
    ReplaceWith("VyroTheme(themeMode, content)", "com.supaspeed.pro.ui.theme.VyroTheme"),
)
@Composable
fun SupaspeedTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    VyroTheme(themeMode = themeMode, content = content)
}
