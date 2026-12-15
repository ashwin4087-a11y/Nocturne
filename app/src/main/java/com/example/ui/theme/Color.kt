package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Light Theme Tokens — NOCTURNE Editorial Travel Intelligence × Swiss Instrument
val NocturneBgLight = Color(0xFFF4F7FA)
val NocturneGridLineLight = Color(0x80D5DFE9)
val NocturneSurfaceLight = Color(0xFFFFFFFF)
val NocturneSurfaceSubtleLight = Color(0xFFEBF0F5)
val NocturneInkLight = Color(0xFF0F1A26)
val NocturneMutedLight = Color(0xFF556B82)
val NocturneBorderLight = Color(0xFFD5DFE9)
val NocturneAccentLight = Color(0xFF2F6FAE)
val NocturneNavyLight = Color(0xFF2F6FAE)
val NocturneNavyDeepLight = Color(0xFF0C2A47)
val NocturnePrimaryActionBgLight = Color(0xFF0C2A47)
val NocturnePrimaryActionFgLight = Color(0xFFFFFFFF)
val NocturneChamberLight = Color(0xFF081D33)
val NocturneChamberEdgeLight = Color(0xFF061526)
val NocturneOkLight = Color(0xFF56A67A)
val NocturneOkTextLight = Color(0xFF1E6B43)
val NocturneOkBgLight = Color(0xFFEAF6EF)
val NocturneWarnLight = Color(0xFFF4B942)
val NocturneWarnTextLight = Color(0xFF8A5A00)
val NocturneWarnBgLight = Color(0xFFFEF7EA)
val NocturneDangerLight = Color(0xFFC95C5C)
val NocturneDangerTextLight = Color(0xFF9F2D2D)
val NocturneDangerBgLight = Color(0xFFFDF2F2)
val NocturneInfoBgLight = Color(0xFFE8EEF5)
val NocturneHatchLight = Color(0xFF8C3B3B)
val NocturneShadowInkLight = Color(0x1A0C2A47)

// Dark Theme Tokens — NOCTURNE Midnight Instrument Palette (preserved)
val NocturneBgDark = Color(0xFF0A1522)
val NocturneGridLineDark = Color(0x99162A40)
val NocturneSurfaceDark = Color(0xFF0F2236)
val NocturneSurfaceSubtleDark = Color(0xFF152C44)
val NocturneInkDark = Color(0xFFE8EEF4)
val NocturneMutedDark = Color(0xFF9DB0C4)
val NocturneBorderDark = Color(0xFF24405C)
val NocturneAccentDark = Color(0xFF5E8DBD)
val NocturneNavyDark = Color(0xFF5E8DBD)
val NocturneNavyDeepDark = Color(0xFF0C2A47)
val NocturnePrimaryActionBgDark = Color(0xFFE8EEF4)
val NocturnePrimaryActionFgDark = Color(0xFF0A1522)
val NocturneChamberDark = Color(0xFF050E19)
val NocturneChamberEdgeDark = Color(0xFF030911)
val NocturneOkDark = Color(0xFF56A67A)
val NocturneOkTextDark = Color(0xFF7FD1A3)
val NocturneOkBgDark = Color(0xFF143026)
val NocturneWarnDark = Color(0xFFF4B942)
val NocturneWarnTextDark = Color(0xFFF4B942)
val NocturneWarnBgDark = Color(0xFF2B2212)
val NocturneDangerDark = Color(0xFFE07A7A)
val NocturneDangerTextDark = Color(0xFFF2A5A5)
val NocturneDangerBgDark = Color(0xFF2B161A)
val NocturneInfoBgDark = Color(0xFF13283E)
val NocturneHatchDark = Color(0xFF081D33)
val NocturneShadowInkDark = Color(0x4D000000)

@Immutable
data class NocturnePalette(
    val bg: Color,
    val gridLine: Color,
    val surface: Color,
    val surfaceSubtle: Color,
    val ink: Color,
    val muted: Color,
    val border: Color,
    val accent: Color,
    val navy: Color,
    val navyDeep: Color,
    val primaryActionBg: Color,
    val primaryActionFg: Color,
    val chamber: Color,
    val chamberEdge: Color,
    val ok: Color,
    val okText: Color,
    val okBg: Color,
    val warn: Color,
    val warnText: Color,
    val warnBg: Color,
    val danger: Color,
    val dangerText: Color,
    val dangerBg: Color,
    val infoBg: Color,
    val hatch: Color,
    val shadowInk: Color,
    val isDark: Boolean
)

val LightNocturnePalette = NocturnePalette(
    bg = NocturneBgLight,
    gridLine = NocturneGridLineLight,
    surface = NocturneSurfaceLight,
    surfaceSubtle = NocturneSurfaceSubtleLight,
    ink = NocturneInkLight,
    muted = NocturneMutedLight,
    border = NocturneBorderLight,
    accent = NocturneAccentLight,
    navy = NocturneNavyLight,
    navyDeep = NocturneNavyDeepLight,
    primaryActionBg = NocturnePrimaryActionBgLight,
    primaryActionFg = NocturnePrimaryActionFgLight,
    chamber = NocturneChamberLight,
    chamberEdge = NocturneChamberEdgeLight,
    ok = NocturneOkLight,
    okText = NocturneOkTextLight,
    okBg = NocturneOkBgLight,
    warn = NocturneWarnLight,
    warnText = NocturneWarnTextLight,
    warnBg = NocturneWarnBgLight,
    danger = NocturneDangerLight,
    dangerText = NocturneDangerTextLight,
    dangerBg = NocturneDangerBgLight,
    infoBg = NocturneInfoBgLight,
    hatch = NocturneHatchLight,
    shadowInk = NocturneShadowInkLight,
    isDark = false
)

val DarkNocturnePalette = NocturnePalette(
    bg = NocturneBgDark,
    gridLine = NocturneGridLineDark,
    surface = NocturneSurfaceDark,
    surfaceSubtle = NocturneSurfaceSubtleDark,
    ink = NocturneInkDark,
    muted = NocturneMutedDark,
    border = NocturneBorderDark,
    accent = NocturneAccentDark,
    navy = NocturneNavyDark,
    navyDeep = NocturneNavyDeepDark,
    primaryActionBg = NocturnePrimaryActionBgDark,
    primaryActionFg = NocturnePrimaryActionFgDark,
    chamber = NocturneChamberDark,
    chamberEdge = NocturneChamberEdgeDark,
    ok = NocturneOkDark,
    okText = NocturneOkTextDark,
    okBg = NocturneOkBgDark,
    warn = NocturneWarnDark,
    warnText = NocturneWarnTextDark,
    warnBg = NocturneWarnBgDark,
    danger = NocturneDangerDark,
    dangerText = NocturneDangerTextDark,
    dangerBg = NocturneDangerBgDark,
    infoBg = NocturneInfoBgDark,
    hatch = NocturneHatchDark,
    shadowInk = NocturneShadowInkDark,
    isDark = true
)

val LocalNocturnePalette = staticCompositionLocalOf { LightNocturnePalette }
