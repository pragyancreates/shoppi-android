package com.shoppi.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

private val ShoppiLightScheme = lightColorScheme(
    primary = ShoppiPrimary,
    onPrimary = ShoppiPrimaryForeground,
    primaryContainer = ShoppiMuted,
    onPrimaryContainer = ShoppiForeground,
    secondary = ShoppiSecondary,
    onSecondary = ShoppiSecondaryForeground,
    background = ShoppiBackground,
    onBackground = ShoppiForeground,
    surface = ShoppiCard,
    onSurface = ShoppiForeground,
    surfaceVariant = ShoppiMuted,
    onSurfaceVariant = ShoppiMutedForeground,
    error = ShoppiDestructive,
    onError = ShoppiDestructiveForeground,
    outline = ShoppiBorder,
    outlineVariant = ShoppiInput,
)

val ShoppiDarkScheme = darkColorScheme(
    primary = ShoppiSidebarPrimary,
    onPrimary = ShoppiSidebar,
    primaryContainer = ShoppiDarkPrimaryContainer,
    onPrimaryContainer = ShoppiDarkOnPrimaryContainer,
    secondary = ShoppiSecondary,
    onSecondary = ShoppiSecondaryForeground,
    background = ShoppiDarkBackground,
    onBackground = ShoppiDarkOnBackground,
    surface = ShoppiDarkSurface,
    onSurface = ShoppiDarkOnBackground,
    surfaceVariant = ShoppiDarkSurfaceVariant,
    onSurfaceVariant = ShoppiDarkOnSurfaceVariant,
    error = ShoppiDarkError,
    onError = ShoppiDarkOnError,
    outline = ShoppiDarkOutline,
    outlineVariant = ShoppiDarkOutlineVariant,
)

/**
 * Theme-graded stock *text* colors (M21 T3): pick the light- or
 * dark-surface variant by the scheme background luminance so the
 * pairing passes WCAG AA normal text in both schemes. Graphical
 * stock uses keep the plain ShoppiStock* tokens in Color.kt.
 */
@Composable
fun ShoppiStockHealthyTextColor(): Color =
    shoppiStockTextColor(ShoppiStockHealthyTextOnLight, ShoppiDarkStockHealthyText)

@Composable
fun ShoppiStockLowTextColor(): Color =
    shoppiStockTextColor(ShoppiStockLowTextOnLight, ShoppiDarkStockLowText)

@Composable
fun ShoppiStockOutTextColor(): Color =
    shoppiStockTextColor(ShoppiStockOutTextOnLight, ShoppiDarkStockOutText)

@Composable
private fun shoppiStockTextColor(onLight: Color, onDark: Color): Color =
    if (MaterialTheme.colorScheme.background.luminance() < 0.5f) onDark else onLight

@Composable
fun ShoppiTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalShoppiReducedMotion provides rememberShoppiReducedMotion(),
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) ShoppiDarkScheme else ShoppiLightScheme,
            typography = ShoppiTypography,
            shapes = ShoppiShapes,
            content = content,
        )
    }
}
