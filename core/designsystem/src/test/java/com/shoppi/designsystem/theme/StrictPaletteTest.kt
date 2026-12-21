package com.shoppi.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Strict Material 3 Expressive palette guard (D1).
 *
 * Every chromatic color in either scheme (saturation > 0.08 and value < 0.98,
 * i.e. anything that actually reads as a hue rather than white/black/grey)
 * must lie in the green hue range 80..170 degrees. This catches accidental
 * purple/pink/amber/gold/orange/blue/red tokens without relying on a device
 * or on reading source files from a JVM test.
 */
class StrictPaletteTest {

    private data class Hsv(val hue: Float, val saturation: Float, val value: Float)

    private fun hsv(color: Color): Hsv {
        val r = color.red
        val g = color.green
        val b = color.blue
        val maxC = maxOf(r, g, b)
        val minC = minOf(r, g, b)
        val delta = maxC - minC
        val hue = when {
            delta == 0f -> 0f
            maxC == r -> ((g - b) / delta) % 6f
            maxC == g -> (b - r) / delta + 2f
            else -> (r - g) / delta + 4f
        }.let { if (it < 0f) it + 6f else it } * 60f
        val saturation = if (maxC == 0f) 0f else delta / maxC
        return Hsv(hue, saturation, maxC)
    }

    private fun assertGreen(name: String, color: Color) {
        val (hue, saturation, value) = hsv(color)
        if (saturation > 0.08f && value < 0.98f) {
            assertWithMessage("%s hue=%.1f saturation=%.2f value=%.2f".format(name, hue, saturation, value))
                .that(hue).isAtLeast(80f)
            assertWithMessage("%s hue=%.1f saturation=%.2f value=%.2f".format(name, hue, saturation, value))
                .that(hue).isAtMost(170f)
        }
    }

    private fun schemeColors(name: String, scheme: ColorScheme): List<Pair<String, Color>> = listOf(
        "$name primary" to scheme.primary,
        "$name onPrimary" to scheme.onPrimary,
        "$name primaryContainer" to scheme.primaryContainer,
        "$name onPrimaryContainer" to scheme.onPrimaryContainer,
        "$name secondary" to scheme.secondary,
        "$name onSecondary" to scheme.onSecondary,
        "$name secondaryContainer" to scheme.secondaryContainer,
        "$name onSecondaryContainer" to scheme.onSecondaryContainer,
        "$name tertiary" to scheme.tertiary,
        "$name onTertiary" to scheme.onTertiary,
        "$name tertiaryContainer" to scheme.tertiaryContainer,
        "$name onTertiaryContainer" to scheme.onTertiaryContainer,
        "$name error" to scheme.error,
        "$name onError" to scheme.onError,
        "$name errorContainer" to scheme.errorContainer,
        "$name onErrorContainer" to scheme.onErrorContainer,
        "$name background" to scheme.background,
        "$name onBackground" to scheme.onBackground,
        "$name surface" to scheme.surface,
        "$name onSurface" to scheme.onSurface,
        "$name surfaceVariant" to scheme.surfaceVariant,
        "$name onSurfaceVariant" to scheme.onSurfaceVariant,
        "$name inverseSurface" to scheme.inverseSurface,
        "$name inverseOnSurface" to scheme.inverseOnSurface,
        "$name inversePrimary" to scheme.inversePrimary,
        "$name outline" to scheme.outline,
        "$name outlineVariant" to scheme.outlineVariant,
        "$name scrim" to scheme.scrim,
        "$name surfaceTint" to scheme.surfaceTint,
        "$name surfaceBright" to scheme.surfaceBright,
        "$name surfaceDim" to scheme.surfaceDim,
        "$name surfaceContainerLowest" to scheme.surfaceContainerLowest,
        "$name surfaceContainerLow" to scheme.surfaceContainerLow,
        "$name surfaceContainer" to scheme.surfaceContainer,
        "$name surfaceContainerHigh" to scheme.surfaceContainerHigh,
        "$name surfaceContainerHighest" to scheme.surfaceContainerHighest,
        "$name primaryFixed" to scheme.primaryFixed,
        "$name primaryFixedDim" to scheme.primaryFixedDim,
        "$name onPrimaryFixed" to scheme.onPrimaryFixed,
        "$name onPrimaryFixedVariant" to scheme.onPrimaryFixedVariant,
        "$name secondaryFixed" to scheme.secondaryFixed,
        "$name secondaryFixedDim" to scheme.secondaryFixedDim,
        "$name onSecondaryFixed" to scheme.onSecondaryFixed,
        "$name onSecondaryFixedVariant" to scheme.onSecondaryFixedVariant,
        "$name tertiaryFixed" to scheme.tertiaryFixed,
        "$name tertiaryFixedDim" to scheme.tertiaryFixedDim,
        "$name onTertiaryFixed" to scheme.onTertiaryFixed,
        "$name onTertiaryFixedVariant" to scheme.onTertiaryFixedVariant,
    )

    @Test
    fun lightScheme_chromaticColors_areAllInGreenHueRange() {
        schemeColors("light", ShoppiLightScheme).forEach { (name, color) -> assertGreen(name, color) }
    }

    @Test
    fun darkScheme_chromaticColors_areAllInGreenHueRange() {
        schemeColors("dark", ShoppiDarkScheme).forEach { (name, color) -> assertGreen(name, color) }
    }

    @Test
    fun fixedColors_areAllInGreenHueRange() {
        listOf<Pair<String, Color>>(
            "primaryFixed" to ShoppiPrimaryFixed,
            "primaryFixedDim" to ShoppiPrimaryFixedDim,
            "onPrimaryFixed" to ShoppiOnPrimaryFixed,
            "onPrimaryFixedVariant" to ShoppiOnPrimaryFixedVariant,
            "secondaryFixed" to ShoppiSecondaryFixed,
            "secondaryFixedDim" to ShoppiSecondaryFixedDim,
            "onSecondaryFixed" to ShoppiOnSecondaryFixed,
            "onSecondaryFixedVariant" to ShoppiOnSecondaryFixedVariant,
            "tertiaryFixed" to ShoppiTertiaryFixed,
            "tertiaryFixedDim" to ShoppiTertiaryFixedDim,
            "onTertiaryFixed" to ShoppiOnTertiaryFixed,
            "onTertiaryFixedVariant" to ShoppiOnTertiaryFixedVariant,
        ).forEach { (name, color) -> assertGreen(name, color) }
    }

    @Test
    fun legacyColorAliases_areGreenOnly() {
        listOf<Pair<String, Color>>(
            "ShoppiBackground" to ShoppiBackground,
            "ShoppiForeground" to ShoppiForeground,
            "ShoppiCard" to ShoppiCard,
            "ShoppiPrimary" to ShoppiPrimary,
            "ShoppiPrimaryForeground" to ShoppiPrimaryForeground,
            "ShoppiSecondary" to ShoppiSecondary,
            "ShoppiSecondaryForeground" to ShoppiSecondaryForeground,
            "ShoppiMuted" to ShoppiMuted,
            "ShoppiMutedForeground" to ShoppiMutedForeground,
            "ShoppiDestructive" to ShoppiDestructive,
            "ShoppiDestructiveForeground" to ShoppiDestructiveForeground,
            "ShoppiBorder" to ShoppiBorder,
            "ShoppiInput" to ShoppiInput,
            "ShoppiSidebar" to ShoppiSidebar,
            "ShoppiSidebarForeground" to ShoppiSidebarForeground,
            "ShoppiSidebarPrimary" to ShoppiSidebarPrimary,
            "ShoppiSidebarAccent" to ShoppiSidebarAccent,
            "ShoppiStockHealthy" to ShoppiStockHealthy,
            "ShoppiStockLow" to ShoppiStockLow,
            "ShoppiStockOut" to ShoppiStockOut,
            "ShoppiStockHealthyTextOnLight" to ShoppiStockHealthyTextOnLight,
            "ShoppiStockLowTextOnLight" to ShoppiStockLowTextOnLight,
            "ShoppiStockOutTextOnLight" to ShoppiStockOutTextOnLight,
            "ShoppiDarkStockHealthyText" to ShoppiDarkStockHealthyText,
            "ShoppiDarkStockLowText" to ShoppiDarkStockLowText,
            "ShoppiDarkStockOutText" to ShoppiDarkStockOutText,
            "ShoppiBrandGreen" to ShoppiBrandGreen,
            "ShoppiDarkBackground" to ShoppiDarkBackground,
            "ShoppiDarkOnBackground" to ShoppiDarkOnBackground,
            "ShoppiDarkSurface" to ShoppiDarkSurface,
            "ShoppiDarkSurfaceVariant" to ShoppiDarkSurfaceVariant,
            "ShoppiDarkOnSurfaceVariant" to ShoppiDarkOnSurfaceVariant,
            "ShoppiDarkPrimaryContainer" to ShoppiDarkPrimaryContainer,
            "ShoppiDarkOnPrimaryContainer" to ShoppiDarkOnPrimaryContainer,
            "ShoppiDarkError" to ShoppiDarkError,
            "ShoppiDarkOnError" to ShoppiDarkOnError,
            "ShoppiDarkOutline" to ShoppiDarkOutline,
            "ShoppiDarkOutlineVariant" to ShoppiDarkOutlineVariant,
        ).forEach { (name, color) -> assertGreen(name, color) }
    }

    @Test
    fun backdrops_areStrictWhiteAndBlack() {
        assertWithMessage("light background").that(ShoppiLightScheme.background).isEqualTo(Color.White)
        assertWithMessage("light surface").that(ShoppiLightScheme.surface).isEqualTo(Color.White)
        assertWithMessage("dark background").that(ShoppiDarkScheme.background).isEqualTo(Color.Black)
        assertWithMessage("dark surface").that(ShoppiDarkScheme.surface).isEqualTo(Color.Black)
    }

    @Test
    fun primaryRoles_areGreenAndContrasting() {
        assertWithMessage("light primary").that(ShoppiLightScheme.primary)
            .isEqualTo(Color(0xFF006D3C))
        assertWithMessage("dark primary").that(ShoppiDarkScheme.primary)
            .isEqualTo(Color(0xFF7AD9A3))
    }
}
