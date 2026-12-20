package com.shoppi.designsystem.theme

import androidx.compose.ui.graphics.Color
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import kotlin.math.pow

/**
 * WCAG AA normal-text contrast pin (M21 T3, spec section 6): every
 * design-system text/background token pair used on key surfaces must
 * compute to >= 4.5:1. Ratios are computed from the token colors with
 * the WCAG relative-luminance formula over the sRGB channels, so the
 * test is a pure JVM seam on the token vals (no Compose runtime).
 * The full pair table with values lives in docs/verification/phase-21.md.
 * Excluded by design (not normal-text pairs): ShoppiBrandGreen (used
 * only as 32sp bold large text, AA large floor 3:1),
 * ShoppiSidebarPrimary on ShoppiSidebarAccent (selected-nav icon only;
 * the text pairing there is SidebarForeground/SidebarAccent, pinned
 * below), and the graphical ShoppiStock* fills (dots/chart slices;
 * stock *text* uses the theme-graded variants pinned in
 * stockTextPairsPassAaBothThemes).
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

    private fun assertAa(name: String, foreground: Color, background: Color) {
        val computed = ratio(foreground, background)
        assertWithMessage(name + " ratio=" + "%.2f".format(computed) + ":1")
            .that(computed).isAtLeast(4.5)
    }

    @Test
    fun lightSchemeNormalTextPairsPassAa() {
        assertAa("light onBackground/background", ShoppiForeground, ShoppiBackground)
        assertAa("light onSurface/surface", ShoppiForeground, ShoppiCard)
        assertAa("light onSurfaceVariant/surface", ShoppiMutedForeground, ShoppiCard)
        assertAa("light onSurfaceVariant/background", ShoppiMutedForeground, ShoppiBackground)
        assertAa("light onSurfaceVariant/surfaceVariant", ShoppiMutedForeground, ShoppiMuted)
        assertAa("light onPrimary/primary", ShoppiPrimaryForeground, ShoppiPrimary)
        assertAa("light onSecondary/secondary", ShoppiSecondaryForeground, ShoppiSecondary)
        assertAa("light onPrimaryContainer/primaryContainer", ShoppiForeground, ShoppiMuted)
        assertAa("light onError/error", ShoppiDestructiveForeground, ShoppiDestructive)
        assertAa("light error-text/surface", ShoppiDestructive, ShoppiCard)
        assertAa("light error-text/background", ShoppiDestructive, ShoppiBackground)
        assertAa("light primary-text/surface", ShoppiPrimary, ShoppiCard)
        assertAa("light primary-text/background", ShoppiPrimary, ShoppiBackground)
        assertAa("light sidebar text/sidebar", ShoppiSidebarForeground, ShoppiSidebar)
        assertAa("light sidebar text/sidebarAccent", ShoppiSidebarForeground, ShoppiSidebarAccent)
    }

    @Test
    fun darkSchemeNormalTextPairsPassAa() {
        assertAa("dark onBackground/background", ShoppiDarkOnBackground, ShoppiDarkBackground)
        assertAa("dark onSurface/surface", ShoppiDarkOnBackground, ShoppiDarkSurface)
        assertAa("dark onSurfaceVariant/surface", ShoppiDarkOnSurfaceVariant, ShoppiDarkSurface)
        assertAa("dark onSurfaceVariant/surfaceVariant", ShoppiDarkOnSurfaceVariant, ShoppiDarkSurfaceVariant)
        assertAa("dark onSurfaceVariant/background", ShoppiDarkOnSurfaceVariant, ShoppiDarkBackground)
        assertAa("dark onPrimary/primary", ShoppiSidebar, ShoppiSidebarPrimary)
        assertAa("dark onSecondary/secondary", ShoppiSecondaryForeground, ShoppiSecondary)
        assertAa("dark onPrimaryContainer/primaryContainer", ShoppiDarkOnPrimaryContainer, ShoppiDarkPrimaryContainer)
        assertAa("dark onError/error", ShoppiDarkOnError, ShoppiDarkError)
        assertAa("dark error-text/surface", ShoppiDarkError, ShoppiDarkSurface)
        assertAa("dark error-text/background", ShoppiDarkError, ShoppiDarkBackground)
        assertAa("dark primary-text/surface", ShoppiSidebarPrimary, ShoppiDarkSurface)
        assertAa("dark primary-text/background", ShoppiSidebarPrimary, ShoppiDarkBackground)
    }

    @Test
    fun stockTextPairsPassAaBothThemes() {
        val lightBackgrounds = listOf(ShoppiCard to "surface", ShoppiBackground to "background")
        for ((background, label) in lightBackgrounds) {
            assertAa("light stockHealthyText/$label", ShoppiStockHealthyTextOnLight, background)
            assertAa("light stockLowText/$label", ShoppiStockLowTextOnLight, background)
            assertAa("light stockOutText/$label", ShoppiStockOutTextOnLight, background)
        }
        val darkBackgrounds = listOf(
            ShoppiDarkSurface to "surface",
            ShoppiDarkBackground to "background",
            ShoppiDarkSurfaceVariant to "surfaceVariant",
        )
        for ((background, label) in darkBackgrounds) {
            assertAa("dark stockHealthyText/$label", ShoppiDarkStockHealthyText, background)
            assertAa("dark stockLowText/$label", ShoppiDarkStockLowText, background)
            assertAa("dark stockOutText/$label", ShoppiDarkStockOutText, background)
        }
    }
}
