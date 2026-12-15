package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable

private val DarkColorScheme = darkColorScheme(
    primary = NocturneAccentDark,
    onPrimary = NocturneBgDark,
    primaryContainer = NocturneNavyDeepDark,
    onPrimaryContainer = NocturneInkDark,
    secondary = NocturneWarnDark,
    onSecondary = NocturneBgDark,
    background = NocturneBgDark,
    onBackground = NocturneInkDark,
    surface = NocturneSurfaceDark,
    onSurface = NocturneInkDark,
    surfaceVariant = NocturneSurfaceSubtleDark,
    onSurfaceVariant = NocturneMutedDark,
    outline = NocturneBorderDark,
    error = NocturneDangerDark,
    onError = NocturneBgDark
)

private val LightColorScheme = lightColorScheme(
    primary = NocturneNavyDeepLight,
    onPrimary = NocturneSurfaceLight,
    primaryContainer = NocturneAccentLight,
    onPrimaryContainer = NocturneSurfaceLight,
    secondary = NocturneWarnLight,
    onSecondary = NocturneInkLight,
    background = NocturneBgLight,
    onBackground = NocturneInkLight,
    surface = NocturneSurfaceLight,
    onSurface = NocturneInkLight,
    surfaceVariant = NocturneSurfaceSubtleLight,
    onSurfaceVariant = NocturneMutedLight,
    outline = NocturneBorderLight,
    error = NocturneDangerLight,
    onError = NocturneSurfaceLight
)

object NocturneTheme {
    val colors: NocturnePalette
        @Composable
        @ReadOnlyComposable
        get() = LocalNocturnePalette.current

    val spacing: NocturneSpacingTokens
        @Composable
        @ReadOnlyComposable
        get() = LocalNocturneSpacing.current

    val radius: NocturneRadiusTokens
        @Composable
        @ReadOnlyComposable
        get() = LocalNocturneRadius.current

    val elevation: NocturneElevationTokens
        @Composable
        @ReadOnlyComposable
        get() = LocalNocturneElevation.current

    val borders: NocturneBorderTokens
        @Composable
        @ReadOnlyComposable
        get() = LocalNocturneBorders.current

    val sizes: NocturneSizeTokens
        @Composable
        @ReadOnlyComposable
        get() = LocalNocturneSizes.current

    val motion: NocturneMotionTokens
        @Composable
        @ReadOnlyComposable
        get() = LocalNocturneMotion.current
}

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val palette = if (darkTheme) DarkNocturnePalette else LightNocturnePalette
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    CompositionLocalProvider(
        LocalNocturnePalette provides palette,
        LocalNocturneSpacing provides NocturneSpacingTokens(),
        LocalNocturneRadius provides NocturneRadiusTokens(),
        LocalNocturneElevation provides NocturneElevationTokens(),
        LocalNocturneBorders provides NocturneBorderTokens(),
        LocalNocturneSizes provides NocturneSizeTokens(),
        LocalNocturneMotion provides NocturneMotionTokens()
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}
