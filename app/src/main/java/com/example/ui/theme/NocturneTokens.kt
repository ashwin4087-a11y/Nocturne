package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Swiss-instrument 4dp/8dp grid design tokens shared across NOCTURNE.
 */
@Immutable
data class NocturneSpacingTokens(
    val xxs: Dp = 4.dp,
    val xs: Dp = 8.dp,
    val sm: Dp = 12.dp,
    val md: Dp = 16.dp,
    val screenMargin: Dp = 20.dp,
    val lg: Dp = 20.dp,
    val xl: Dp = 24.dp,
    val xxl: Dp = 32.dp
)

@Immutable
data class NocturneRadiusTokens(
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp,
    val lg: Dp = 16.dp,
    val xl: Dp = 20.dp,
    val full: Dp = 999.dp
)

@Immutable
data class NocturneElevationTokens(
    val none: Dp = 0.dp,
    val subtle: Dp = 1.dp,
    val floating: Dp = 6.dp,
    val sheet: Dp = 10.dp
)

@Immutable
data class NocturneBorderTokens(
    val hairline: Dp = 1.dp,
    val emphasis: Dp = 2.dp
)

@Immutable
data class NocturneSizeTokens(
    val minTouchTarget: Dp = 48.dp,
    val iconXs: Dp = 14.dp,
    val iconSm: Dp = 18.dp,
    val iconMd: Dp = 20.dp,
    val iconLg: Dp = 24.dp,
    val buttonHeight: Dp = 48.dp,
    val primaryButtonHeight: Dp = 52.dp,
    val mapControlSize: Dp = 48.dp,
    val topBarLogoSize: Dp = 28.dp
)

@Immutable
data class NocturneMotionTokens(
    val fastMs: Int = 180,
    val mediumMs: Int = 260,
    val slowMs: Int = 300,
    val cameraMoveMs: Int = 650
)

val LocalNocturneSpacing = staticCompositionLocalOf { NocturneSpacingTokens() }
val LocalNocturneRadius = staticCompositionLocalOf { NocturneRadiusTokens() }
val LocalNocturneElevation = staticCompositionLocalOf { NocturneElevationTokens() }
val LocalNocturneBorders = staticCompositionLocalOf { NocturneBorderTokens() }
val LocalNocturneSizes = staticCompositionLocalOf { NocturneSizeTokens() }
val LocalNocturneMotion = staticCompositionLocalOf { NocturneMotionTokens() }
