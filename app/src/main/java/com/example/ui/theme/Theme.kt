package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

// [BLOCK: THEME_AND_DESIGN_SYSTEM]
val GameAssistShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

/**
 * Adaptive Material 3 (Material You) theme using cached ColorScheme instances via `remember`
 * so overlay recompositions never allocate ColorSchemes per frame or tear down the composition tree.
 */
@Composable
fun GameAssistTouchTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    themeEpoch: Int = 0,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = remember(themeEpoch, darkTheme, dynamicColor, context) {
        when {
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
            darkTheme -> FallbackDarkColorScheme
            else -> FallbackLightColorScheme
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = AppTypography,
        shapes = GameAssistShapes,
        content = content
    )
}

/**
 * High-contrast pure-black holographic/neon theme used by floating overlays and
 * the Multi-Touch & Release Lab. Uses a cached static ColorScheme for zero per-frame allocations.
 */
@Composable
fun GameAssistOverlayTheme(
    themeEpoch: Int = 0,
    content: @Composable () -> Unit
) {
    val overlayScheme = remember(themeEpoch) { HolographicOverlayColorScheme }
    MaterialTheme(
        colorScheme = overlayScheme,
        typography = AppTypography,
        shapes = GameAssistShapes,
        content = content
    )
}

