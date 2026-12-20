package com.shoppi.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import kotlin.math.pow

/**
 * WCAG contrast pins for the strict Material 3 Expressive palette (D1).
 *
 * Ratios are computed from the token colors with the WCAG relative-luminance
 * formula over the sRGB channels, so this is a pure JVM seam on the token
 * values (no Compose runtime, no device). Normal text pairs must reach
 * >= 4.5:1; graphical boundaries (outline / outlineVariant) must reach
 * >= 3:1 against every surface they can appear on. Both schemes are checked.
 */
class ContrastPairsTest {

    private fun luminance(color: Color): Double {
        fun linearize(value: Float): Double =
            if (value <= 0.03928f) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        return 0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)
    }

    private fun ratio(foreground: Color, background: Color): Double {
        val first = luminance(foreground)
        val second = luminance(background)
        return (maxOf(first, second) + 0.05) / (minOf(first, second) + 0.05)
    }

    private fun assertRatio(name: String, foreground: Color, background: Color, minimum: Double) {
        val computed = ratio(foreground, background)
        assertWithMessage("%s ratio=%.2f:1 (required %.2f:1)".format(name, computed, minimum))
            .that(computed).isAtLeast(minimum)
    }

    private fun textPairs(scheme: ColorScheme, schemeName: String) = listOf(
        Triple("$schemeName onPrimary/primary", scheme.onPrimary, scheme.primary),
        Triple("$schemeName onSecondary/secondary", scheme.onSecondary, scheme.secondary),
        Triple("$schemeName onTertiary/tertiary", scheme.onTertiary, scheme.tertiary),
        Triple("$schemeName onError/error", scheme.onError, scheme.error),
        Triple("$schemeName onBackground/background", scheme.onBackground, scheme.background),
        Triple("$schemeName onSurface/surface", scheme.onSurface, scheme.surface),
        Triple("$schemeName onSurfaceVariant/surfaceVariant", scheme.onSurfaceVariant, scheme.surfaceVariant),
        Triple("$schemeName onPrimaryContainer/primaryContainer", scheme.onPrimaryContainer, scheme.primaryContainer),
        Triple("$schemeName onSecondaryContainer/secondaryContainer", scheme.onSecondaryContainer, scheme.secondaryContainer),
        Triple("$schemeName onTertiaryContainer/tertiaryContainer", scheme.onTertiaryContainer, scheme.tertiaryContainer),
        Triple("$schemeName onErrorContainer/errorContainer", scheme.onErrorContainer, scheme.errorContainer),
        Triple("$schemeName inverseOnSurface/inverseSurface", scheme.inverseOnSurface, scheme.inverseSurface),
        Triple("$schemeName onSurface/surfaceVariant", scheme.onSurface, scheme.surfaceVariant),
        Triple("$schemeName onSurface/surfaceContainerLowest", scheme.onSurface, scheme.surfaceContainerLowest),
        Triple("$schemeName onSurface/surfaceContainerLow", scheme.onSurface, scheme.surfaceContainerLow),
        Triple("$schemeName onSurface/surfaceContainer", scheme.onSurface, scheme.surfaceContainer),
        Triple("$schemeName onSurface/surfaceContainerHigh", scheme.onSurface, scheme.surfaceContainerHigh),
        Triple("$schemeName onSurface/surfaceContainerHighest", scheme.onSurface, scheme.surfaceContainerHighest),
        Triple("$schemeName onSurface/surfaceBright", scheme.onSurface, scheme.surfaceBright),
        Triple("$schemeName onSurface/surfaceDim", scheme.onSurface, scheme.surfaceDim),
        Triple("$schemeName onPrimaryFixed/primaryFixed", scheme.onPrimaryFixed, scheme.primaryFixed),
        Triple("$schemeName onPrimaryFixed/primaryFixedDim", scheme.onPrimaryFixed, scheme.primaryFixedDim),
        Triple("$schemeName onPrimaryFixedVariant/primaryFixed", scheme.onPrimaryFixedVariant, scheme.primaryFixed),
        Triple("$schemeName onSecondaryFixed/secondaryFixed", scheme.onSecondaryFixed, scheme.secondaryFixed),
        Triple("$schemeName onSecondaryFixed/secondaryFixedDim", scheme.onSecondaryFixed, scheme.secondaryFixedDim),
        Triple("$schemeName onSecondaryFixedVariant/secondaryFixed", scheme.onSecondaryFixedVariant, scheme.secondaryFixed),
        Triple("$schemeName onTertiaryFixed/tertiaryFixed", scheme.onTertiaryFixed, scheme.tertiaryFixed),
        Triple("$schemeName onTertiaryFixed/tertiaryFixedDim", scheme.onTertiaryFixed, scheme.tertiaryFixedDim),
        Triple("$schemeName onTertiaryFixedVariant/tertiaryFixed", scheme.onTertiaryFixedVariant, scheme.tertiaryFixed),
    )

    private fun boundaryPairs(scheme: ColorScheme, schemeName: String) = listOf(
        Triple("$schemeName outline/surface", scheme.outline, scheme.surface),
        Triple("$schemeName outline/background", scheme.outline, scheme.background),
        Triple("$schemeName outline/surfaceVariant", scheme.outline, scheme.surfaceVariant),
        Triple("$schemeName outline/surfaceContainerLow", scheme.outline, scheme.surfaceContainerLow),
        Triple("$schemeName outline/surfaceContainer", scheme.outline, scheme.surfaceContainer),
        Triple("$schemeName outline/surfaceContainerHigh", scheme.outline, scheme.surfaceContainerHigh),
        Triple("$schemeName outline/surfaceContainerHighest", scheme.outline, scheme.surfaceContainerHighest),
        Triple("$schemeName outlineVariant/surface", scheme.outlineVariant, scheme.surface),
        Triple("$schemeName outlineVariant/background", scheme.outlineVariant, scheme.background),
        Triple("$schemeName outlineVariant/surfaceVariant", scheme.outlineVariant, scheme.surfaceVariant),
        Triple("$schemeName outlineVariant/surfaceContainerLow", scheme.outlineVariant, scheme.surfaceContainerLow),
        Triple("$schemeName outlineVariant/surfaceContainer", scheme.outlineVariant, scheme.surfaceContainer),
        Triple("$schemeName outlineVariant/surfaceContainerHigh", scheme.outlineVariant, scheme.surfaceContainerHigh),
        Triple("$schemeName outlineVariant/surfaceContainerHighest", scheme.outlineVariant, scheme.surfaceContainerHighest),
    )

    @Test
    fun lightScheme_textPairsPassAa() {
        textPairs(ShoppiLightScheme, "light").forEach { (name, foreground, background) ->
            assertRatio(name, foreground, background, 4.5)
        }
    }

    @Test
    fun darkScheme_textPairsPassAa() {
        textPairs(ShoppiDarkScheme, "dark").forEach { (name, foreground, background) ->
            assertRatio(name, foreground, background, 4.5)
        }
    }

    @Test
    fun lightScheme_boundaryPairsPassThreeToOne() {
        boundaryPairs(ShoppiLightScheme, "light").forEach { (name, foreground, background) ->
            assertRatio(name, foreground, background, 3.0)
        }
    }

    @Test
    fun darkScheme_boundaryPairsPassThreeToOne() {
        boundaryPairs(ShoppiDarkScheme, "dark").forEach { (name, foreground, background) ->
            assertRatio(name, foreground, background, 3.0)
        }
    }

    @Test
    fun stockTextPairs_passAaBothThemes() {
        val lightStocks = listOf(
            "healthy" to ShoppiStockHealthyTextOnLight,
            "low" to ShoppiStockLowTextOnLight,
            "out" to ShoppiStockOutTextOnLight,
        )
        val darkStocks = listOf(
            "healthy" to ShoppiDarkStockHealthyText,
            "low" to ShoppiDarkStockLowText,
            "out" to ShoppiDarkStockOutText,
        )
        val lightBackgrounds = listOf(
            "surface" to ShoppiLightScheme.surface,
            "background" to ShoppiLightScheme.background,
            "surfaceVariant" to ShoppiLightScheme.surfaceVariant,
        )
        val darkBackgrounds = listOf(
            "surface" to ShoppiDarkScheme.surface,
            "background" to ShoppiDarkScheme.background,
            "surfaceVariant" to ShoppiDarkScheme.surfaceVariant,
        )
        lightStocks.forEach { (status, text) ->
            lightBackgrounds.forEach { (label, background) ->
                assertRatio("light stock$status/$label", text, background, 4.5)
            }
        }
        darkStocks.forEach { (status, text) ->
            darkBackgrounds.forEach { (label, background) ->
                assertRatio("dark stock$status/$label", text, background, 4.5)
            }
        }
    }
}
