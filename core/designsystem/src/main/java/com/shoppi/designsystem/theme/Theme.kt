package com.shoppi.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * Strict Material 3 Expressive schemes (D1): every role is set explicitly
 * from the palette table so no Material 3 default is reachable. No dynamic
 * color, no wallpaper colors, no Material You.
 */
val ShoppiLightScheme = lightColorScheme(
    primary = ShoppiLightPrimary,
    onPrimary = ShoppiLightOnPrimary,
    primaryContainer = ShoppiLightPrimaryContainer,
    onPrimaryContainer = ShoppiLightOnPrimaryContainer,
    secondary = ShoppiLightSecondary,
    onSecondary = ShoppiLightOnSecondary,
    secondaryContainer = ShoppiLightSecondaryContainer,
    onSecondaryContainer = ShoppiLightOnSecondaryContainer,
    tertiary = ShoppiLightTertiary,
    onTertiary = ShoppiLightOnTertiary,
    tertiaryContainer = ShoppiLightTertiaryContainer,
    onTertiaryContainer = ShoppiLightOnTertiaryContainer,
    error = ShoppiLightError,
    onError = ShoppiLightOnError,
    errorContainer = ShoppiLightErrorContainer,
    onErrorContainer = ShoppiLightOnErrorContainer,
    background = ShoppiLightBackground,
    onBackground = ShoppiLightOnBackground,
    surface = ShoppiLightSurface,
    onSurface = ShoppiLightOnSurface,
    surfaceVariant = ShoppiLightSurfaceVariant,
    onSurfaceVariant = ShoppiLightOnSurfaceVariant,
    inverseSurface = ShoppiLightInverseSurface,
    inverseOnSurface = ShoppiLightInverseOnSurface,
    inversePrimary = ShoppiLightInversePrimary,
    outline = ShoppiLightOutline,
    outlineVariant = ShoppiLightOutlineVariant,
    scrim = ShoppiLightScrim,
    surfaceTint = ShoppiLightSurfaceTint,
    surfaceBright = ShoppiLightSurfaceBright,
    surfaceDim = ShoppiLightSurfaceDim,
    surfaceContainerLowest = ShoppiLightSurfaceContainerLowest,
    surfaceContainerLow = ShoppiLightSurfaceContainerLow,
    surfaceContainer = ShoppiLightSurfaceContainer,
    surfaceContainerHigh = ShoppiLightSurfaceContainerHigh,
    surfaceContainerHighest = ShoppiLightSurfaceContainerHighest,
    primaryFixed = ShoppiPrimaryFixed,
    primaryFixedDim = ShoppiPrimaryFixedDim,
    onPrimaryFixed = ShoppiOnPrimaryFixed,
    onPrimaryFixedVariant = ShoppiOnPrimaryFixedVariant,
    secondaryFixed = ShoppiSecondaryFixed,
    secondaryFixedDim = ShoppiSecondaryFixedDim,
    onSecondaryFixed = ShoppiOnSecondaryFixed,
    onSecondaryFixedVariant = ShoppiOnSecondaryFixedVariant,
    tertiaryFixed = ShoppiTertiaryFixed,
    tertiaryFixedDim = ShoppiTertiaryFixedDim,
    onTertiaryFixed = ShoppiOnTertiaryFixed,
    onTertiaryFixedVariant = ShoppiOnTertiaryFixedVariant,
)

val ShoppiDarkScheme = darkColorScheme(
    primary = ShoppiDarkPrimaryToken,
    onPrimary = ShoppiDarkOnPrimaryToken,
    primaryContainer = ShoppiDarkPrimaryContainerToken,
    onPrimaryContainer = ShoppiDarkOnPrimaryContainerToken,
    secondary = ShoppiDarkSecondaryToken,
    onSecondary = ShoppiDarkOnSecondaryToken,
    secondaryContainer = ShoppiDarkSecondaryContainerToken,
    onSecondaryContainer = ShoppiDarkOnSecondaryContainerToken,
    tertiary = ShoppiDarkTertiaryToken,
    onTertiary = ShoppiDarkOnTertiaryToken,
    tertiaryContainer = ShoppiDarkTertiaryContainerToken,
    onTertiaryContainer = ShoppiDarkOnTertiaryContainerToken,
    error = ShoppiDarkErrorToken,
    onError = ShoppiDarkOnErrorToken,
    errorContainer = ShoppiDarkErrorContainerToken,
    onErrorContainer = ShoppiDarkOnErrorContainerToken,
    background = ShoppiDarkBackgroundToken,
    onBackground = ShoppiDarkOnBackgroundToken,
    surface = ShoppiDarkSurfaceToken,
    onSurface = ShoppiDarkOnSurfaceToken,
    surfaceVariant = ShoppiDarkSurfaceVariantToken,
    onSurfaceVariant = ShoppiDarkOnSurfaceVariantToken,
    inverseSurface = ShoppiDarkInverseSurfaceToken,
    inverseOnSurface = ShoppiDarkInverseOnSurfaceToken,
    inversePrimary = ShoppiDarkInversePrimaryToken,
    outline = ShoppiDarkOutlineToken,
    outlineVariant = ShoppiDarkOutlineVariantToken,
    scrim = ShoppiDarkScrimToken,
    surfaceTint = ShoppiDarkSurfaceTintToken,
    surfaceBright = ShoppiDarkSurfaceBrightToken,
    surfaceDim = ShoppiDarkSurfaceDimToken,
    surfaceContainerLowest = ShoppiDarkSurfaceContainerLowestToken,
    surfaceContainerLow = ShoppiDarkSurfaceContainerLowToken,
    surfaceContainer = ShoppiDarkSurfaceContainerToken,
    surfaceContainerHigh = ShoppiDarkSurfaceContainerHighToken,
    surfaceContainerHighest = ShoppiDarkSurfaceContainerHighestToken,
    primaryFixed = ShoppiPrimaryFixed,
    primaryFixedDim = ShoppiPrimaryFixedDim,
    onPrimaryFixed = ShoppiOnPrimaryFixed,
    onPrimaryFixedVariant = ShoppiOnPrimaryFixedVariant,
    secondaryFixed = ShoppiSecondaryFixed,
    secondaryFixedDim = ShoppiSecondaryFixedDim,
    onSecondaryFixed = ShoppiOnSecondaryFixed,
    onSecondaryFixedVariant = ShoppiOnSecondaryFixedVariant,
    tertiaryFixed = ShoppiTertiaryFixed,
    tertiaryFixedDim = ShoppiTertiaryFixedDim,
    onTertiaryFixed = ShoppiOnTertiaryFixed,
    onTertiaryFixedVariant = ShoppiOnTertiaryFixedVariant,
)

/**
 * Strict green-only chart palette (D8). Charts consume the exact plan tokens
 * instead of scheme roles so no error/secondary role can drift into a chart
 * hue. Negative/outlier series must use sign/text/hatching, never a hue.
 */
fun chartColors(isDark: Boolean): List<Color> =
    if (isDark) ShoppiDarkChartColors else ShoppiLightChartColors

/** Scheme-graded [chartColors] for composables. */
@Composable
fun ShoppiChartColors(): List<Color> =
    chartColors(MaterialTheme.colorScheme.background.luminance() < 0.5f)

/**
 * Theme-graded stock *text* colors (D1/M21 T3): pick the light- or
 * dark-surface variant by the scheme background luminance so the
 * pairing passes WCAG AA normal text in both schemes. Graphical
 * stock uses the green-only ShoppiStock* tokens in Color.kt.
 */
@Composable
fun ShoppiStockHealthyTextColor(): Color =
    shoppiStockTextColor(ShoppiLightStockHealthyText, ShoppiDarkStockHealthy)

@Composable
fun ShoppiStockLowTextColor(): Color =
    shoppiStockTextColor(ShoppiLightStockLowText, ShoppiDarkStockLow)

@Composable
fun ShoppiStockOutTextColor(): Color =
    shoppiStockTextColor(ShoppiLightStockOutText, ShoppiDarkStockOut)

@Composable
private fun shoppiStockTextColor(onLight: Color, onDark: Color): Color =
    if (MaterialTheme.colorScheme.background.luminance() < 0.5f) onDark else onLight

/**
 * Shoppi theme entry point. [LocalShoppiReducedMotion] is supplied by the
 * live animator-duration-scale observer so every [ShoppiMotion] spec snaps
 * when the system turns animations off.
 */
@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun ShoppiTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalShoppiReducedMotion provides rememberShoppiReducedMotion(),
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) ShoppiDarkScheme else ShoppiLightScheme,
            motionScheme = remember { MotionScheme.expressive() },
            typography = ShoppiTypography,
            shapes = ShoppiShapes,
            content = content,
        )
    }
}
