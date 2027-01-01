package com.fromwau.kern.crash.screen

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals

class CrashThemeTest {
    @Test
    fun `text is readable on every role of the light colours`() {
        assertEquals(emptyMap(), LightColors.textPairs().below(READABLE_TEXT))
    }

    @Test
    fun `text is readable on every role of the dark colours`() {
        assertEquals(emptyMap(), DarkColors.textPairs().below(READABLE_TEXT))
    }

    @Test
    fun `outlines are visible in both`() {
        assertEquals(emptyMap(), LightColors.outlinePairs().below(VISIBLE_EDGE))
        assertEquals(emptyMap(), DarkColors.outlinePairs().below(VISIBLE_EDGE))
    }

    private fun ColorScheme.textPairs(): Map<String, Contrast> = mapOf(
        "primary" to Contrast(onPrimary, primary),
        "primaryContainer" to Contrast(onPrimaryContainer, primaryContainer),
        "secondary" to Contrast(onSecondary, secondary),
        "secondaryContainer" to Contrast(onSecondaryContainer, secondaryContainer),
        "tertiary" to Contrast(onTertiary, tertiary),
        "tertiaryContainer" to Contrast(onTertiaryContainer, tertiaryContainer),
        "background" to Contrast(onBackground, background),
        "surface" to Contrast(onSurface, surface),
        "surfaceVariant" to Contrast(onSurfaceVariant, surfaceVariant),
        "onSurfaceVariant on surface" to Contrast(onSurfaceVariant, surface),
        "surfaceContainerHighest" to Contrast(onSurfaceVariant, surfaceContainerHighest),
        "inverseSurface" to Contrast(inverseOnSurface, inverseSurface),
        "inversePrimary" to Contrast(inversePrimary, inverseSurface),
        "error" to Contrast(onError, error),
        "error on background" to Contrast(error, background),
        "errorContainer" to Contrast(onErrorContainer, errorContainer),
        "primaryFixed" to Contrast(onPrimaryFixed, primaryFixed),
        "primaryFixedDim" to Contrast(onPrimaryFixedVariant, primaryFixedDim),
    )

    private fun ColorScheme.outlinePairs(): Map<String, Contrast> = mapOf(
        "outline" to Contrast(outline, background),
        "outlineVariant" to Contrast(outlineVariant, background),
    )

    private fun Map<String, Contrast>.below(ratio: Float): Map<String, Float> = this
        .mapValues { it.value.ratio() }
        .filterValues { it < ratio }

    private data class Contrast(val front: Color, val back: Color) {
        /** The contrast ratio as WCAG defines it. */
        fun ratio(): Float {
            val lighter = maxOf(front.luminance(), back.luminance())
            val darker = minOf(front.luminance(), back.luminance())
            return (lighter + 0.05f) / (darker + 0.05f)
        }
    }

    private companion object {
        /** WCAG AA for text and for the edges of controls. */
        const val READABLE_TEXT = 4.5f
        const val VISIBLE_EDGE = 3f
    }
}
