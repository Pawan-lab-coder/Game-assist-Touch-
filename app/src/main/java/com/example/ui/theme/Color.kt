package com.example.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// [BLOCK: THEME_AND_DESIGN_SYSTEM]
/**
 * Tonal Material 3 fallback color schemes used on Android 11 and below (API < 31)
 * when system wallpaper dynamic colors (Material You) are unavailable.
 */
internal val FallbackDarkColorScheme = darkColorScheme(
    primary = Color(0xFF9ACBFF),
    onPrimary = Color(0xFF003258),
    primaryContainer = Color(0xFF00497D),
    onPrimaryContainer = Color(0xFFD0E4FF),
    secondary = Color(0xFFBAC8DB),
    onSecondary = Color(0xFF243140),
    secondaryContainer = Color(0xFF3A4858),
    onSecondaryContainer = Color(0xFFD6E4F7),
    tertiary = Color(0xFF7AD8A9),
    onTertiary = Color(0xFF003822),
    tertiaryContainer = Color(0xFF005233),
    onTertiaryContainer = Color(0xFF96F5C4),
    background = Color(0xFF101318),
    onBackground = Color(0xFFE1E2E8),
    surface = Color(0xFF101318),
    onSurface = Color(0xFFE1E2E8),
    surfaceVariant = Color(0xFF42474E),
    onSurfaceVariant = Color(0xFFC2C7CF),
    surfaceContainerLowest = Color(0xFF0B0E13),
    surfaceContainerLow = Color(0xFF181C21),
    surfaceContainer = Color(0xFF1D2025),
    surfaceContainerHigh = Color(0xFF272A30),
    surfaceContainerHighest = Color(0xFF32353B),
    outline = Color(0xFF8C9199),
    outlineVariant = Color(0xFF42474E),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6)
)

internal val FallbackLightColorScheme = lightColorScheme(
    primary = Color(0xFF1960A5),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD2E4FF),
    onPrimaryContainer = Color(0xFF001C38),
    secondary = Color(0xFF535F70),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD7E3F7),
    onSecondaryContainer = Color(0xFF101C2B),
    tertiary = Color(0xFF146C49),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFA2F2C7),
    onTertiaryContainer = Color(0xFF002113),
    background = Color(0xFFF8F9FF),
    onBackground = Color(0xFF191C20),
    surface = Color(0xFFF8F9FF),
    onSurface = Color(0xFF191C20),
    surfaceVariant = Color(0xFFDFE2EB),
    onSurfaceVariant = Color(0xFF43474E),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F3FA),
    surfaceContainer = Color(0xFFECEEF4),
    surfaceContainerHigh = Color(0xFFE6E8EE),
    surfaceContainerHighest = Color(0xFFE1E2E8),
    outline = Color(0xFF73777F),
    outlineVariant = Color(0xFFC3C6CF),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002)
)

/**
 * Pure-black dark overlay & Multi-Touch Lab holographic/neon color scheme.
 * All hex tokens live strictly in Color.kt (zero hardcoded colors in Composables).
 */
internal val HolographicOverlayColorScheme = darkColorScheme(
    primary = Color(0xFF00F0FF),
    onPrimary = Color(0xFF001A1D),
    primaryContainer = Color(0xFF003238),
    onPrimaryContainer = Color(0xFF9BF9FF),
    secondary = Color(0xFFFF0055),
    onSecondary = Color(0xFF28000C),
    secondaryContainer = Color(0xFF3E0017),
    onSecondaryContainer = Color(0xFFFFB2C4),
    tertiary = Color(0xFF00FF88),
    onTertiary = Color(0xFF002010),
    tertiaryContainer = Color(0xFF00381D),
    onTertiaryContainer = Color(0xFF9FFFD0),
    background = Color(0xFF000000),
    onBackground = Color(0xFFEAF4F8),
    surface = Color(0xFF05070A),
    onSurface = Color(0xFFEAF4F8),
    surfaceVariant = Color(0xFF141B24),
    onSurfaceVariant = Color(0xFF9AA8B8),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF080C12),
    surfaceContainer = Color(0xFF0B1018),
    surfaceContainerHigh = Color(0xFF0E1219),
    surfaceContainerHighest = Color(0xFF171E29),
    outline = Color(0xFF3B4B5C),
    outlineVariant = Color(0xFF1F2833),
    error = Color(0xFFFF3366),
    onError = Color(0xFF2B000A),
    errorContainer = Color(0xFF4A0016),
    onErrorContainer = Color(0xFFFFB3C4),
    scrim = Color(0xFF000000)
)

