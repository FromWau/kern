package com.fromwau.kern.crash.screen

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalTonalElevationEnabled
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color

/** A plain theme of flat greys, red for the error. It takes nothing from the app, whose theme may be what crashed. */
@Composable
internal fun CrashTheme(
    dark: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    // Elevation would tint the flat greys.
    CompositionLocalProvider(LocalTonalElevationEnabled provides false) {
        MaterialTheme(
            colorScheme = if (dark) DarkColors else LightColors,
            content = content,
        )
    }
}

internal val LightColors: ColorScheme = Palette(
    ground = Color(0xFFFAFAFA),
    raised = Color(0xFFEFEFEF),
    higher = Color(0xFFE2E2E2),
    brightest = Color(0xFFFAFAFA),
    dimmest = Color(0xFFE2E2E2),
    content = Color(0xFF1C1C1C),
    muted = Color(0xFF4A4A4A),
    edge = Color(0xFF767676),
    red = Color(0xFFB3261E),
    redContainer = Color(0xFFF9DEDC),
    onRedContainer = Color(0xFF5C1414),
).colorScheme()

internal val DarkColors: ColorScheme = Palette(
    ground = Color(0xFF1C1C1C),
    raised = Color(0xFF2A2A2A),
    higher = Color(0xFF363636),
    brightest = Color(0xFF363636),
    dimmest = Color(0xFF1C1C1C),
    content = Color(0xFFE6E6E6),
    muted = Color(0xFFB8B8B8),
    edge = Color(0xFF8A8A8A),
    red = Color(0xFFFF6B6B),
    redContainer = Color(0xFF5C1E1E),
    onRedContainer = Color(0xFFFFDAD6),
).colorScheme()

private class Palette(
    val ground: Color,
    val raised: Color,
    val higher: Color,
    val brightest: Color,
    val dimmest: Color,
    val content: Color,
    val muted: Color,
    val edge: Color,
    val red: Color,
    val redContainer: Color,
    val onRedContainer: Color,
) {
    /** The constructor without defaults, so that no role falls back to Material's tinted baseline. */
    fun colorScheme(): ColorScheme = ColorScheme(
        primary = content,
        onPrimary = ground,
        primaryContainer = higher,
        onPrimaryContainer = content,
        inversePrimary = ground,
        secondary = muted,
        onSecondary = ground,
        secondaryContainer = higher,
        onSecondaryContainer = content,
        tertiary = muted,
        onTertiary = ground,
        tertiaryContainer = higher,
        onTertiaryContainer = content,
        background = ground,
        onBackground = content,
        surface = ground,
        onSurface = content,
        surfaceVariant = raised,
        onSurfaceVariant = muted,
        surfaceTint = ground,
        inverseSurface = content,
        inverseOnSurface = ground,
        error = red,
        onError = ground,
        errorContainer = redContainer,
        onErrorContainer = onRedContainer,
        outline = edge,
        // The outline of Material's outlined button, which has to be seen.
        outlineVariant = edge,
        scrim = Color.Black,
        surfaceBright = brightest,
        surfaceDim = dimmest,
        surfaceContainer = raised,
        surfaceContainerHigh = higher,
        surfaceContainerHighest = higher,
        surfaceContainerLow = raised,
        surfaceContainerLowest = ground,
        primaryFixed = content,
        primaryFixedDim = muted,
        onPrimaryFixed = ground,
        onPrimaryFixedVariant = raised,
        secondaryFixed = content,
        secondaryFixedDim = muted,
        onSecondaryFixed = ground,
        onSecondaryFixedVariant = raised,
        tertiaryFixed = content,
        tertiaryFixedDim = muted,
        onTertiaryFixed = ground,
        onTertiaryFixedVariant = raised,
    )
}
