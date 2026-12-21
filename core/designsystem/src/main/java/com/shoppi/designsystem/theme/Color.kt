package com.shoppi.designsystem.theme

import androidx.compose.ui.graphics.Color

/**
 * Strict Material 3 Expressive palette (D1).
 *
 * Light is white + green-family neutrals; dark is black + greens. There is no
 * dynamic color and no purple/pink/amber/gold/orange/blue/red anywhere: error
 * and destructive states use deep-green roles plus icon/text/semantics.
 * Every role of both schemes is set explicitly in [ShoppiLightScheme] and
 * [ShoppiDarkScheme] so no Material 3 default is reachable.
 *
 * Source of truth: docs/superpowers/plans/2026-12-17-material3-expressive-redesign.md
 * "Exact strict palette". Values are used verbatim; no contrast adjustment was
 * needed (verified by ContrastPairsTest and StrictPaletteTest).
 */

// ---------------------------------------------------------------------------
// Light scheme tokens (white + green family)
// ---------------------------------------------------------------------------
internal val ShoppiLightPrimary = Color(0xFF006D3C)
internal val ShoppiLightOnPrimary = Color(0xFFFFFFFF)
internal val ShoppiLightPrimaryContainer = Color(0xFFD3F2DF)
internal val ShoppiLightOnPrimaryContainer = Color(0xFF00210F)

internal val ShoppiLightSecondary = Color(0xFF1D6A48)
internal val ShoppiLightOnSecondary = Color(0xFFFFFFFF)
internal val ShoppiLightSecondaryContainer = Color(0xFFD9F2E4)
internal val ShoppiLightOnSecondaryContainer = Color(0xFF002014)

internal val ShoppiLightTertiary = Color(0xFF35664A)
internal val ShoppiLightOnTertiary = Color(0xFFFFFFFF)
internal val ShoppiLightTertiaryContainer = Color(0xFFD8F0E0)
internal val ShoppiLightOnTertiaryContainer = Color(0xFF04200F)

internal val ShoppiLightError = Color(0xFF005A30)
internal val ShoppiLightOnError = Color(0xFFFFFFFF)
internal val ShoppiLightErrorContainer = Color(0xFFD0EAD8)
internal val ShoppiLightOnErrorContainer = Color(0xFF001A0C)

internal val ShoppiLightBackground = Color(0xFFFFFFFF)
internal val ShoppiLightOnBackground = Color(0xFF0A1F14)
internal val ShoppiLightSurface = Color(0xFFFFFFFF)
internal val ShoppiLightOnSurface = Color(0xFF0A1F14)
internal val ShoppiLightSurfaceVariant = Color(0xFFE7F3EC)
internal val ShoppiLightOnSurfaceVariant = Color(0xFF2F4A39)

internal val ShoppiLightInverseSurface = Color(0xFF0B1811)
internal val ShoppiLightInverseOnSurface = Color(0xFFE8F4EC)
internal val ShoppiLightInversePrimary = Color(0xFF7BD8A3)

internal val ShoppiLightOutline = Color(0xFF5C7866)
internal val ShoppiLightOutlineVariant = Color(0xFF6D8A77)
internal val ShoppiLightScrim = Color(0xFF000000)
internal val ShoppiLightSurfaceTint = Color(0xFF006D3C)

internal val ShoppiLightSurfaceBright = Color(0xFFFFFFFF)
internal val ShoppiLightSurfaceDim = Color(0xFFE1EFE6)
internal val ShoppiLightSurfaceContainerLowest = Color(0xFFFFFFFF)
internal val ShoppiLightSurfaceContainerLow = Color(0xFFF4FAF6)
internal val ShoppiLightSurfaceContainer = Color(0xFFEDF7F0)
internal val ShoppiLightSurfaceContainerHigh = Color(0xFFE5F2E9)
internal val ShoppiLightSurfaceContainerHighest = Color(0xFFDCEEE2)

// ---------------------------------------------------------------------------
// Dark scheme tokens (black + greens)
// ---------------------------------------------------------------------------
// Suffix "Token" avoids a name clash with the deprecated legacy public vals
// that keep the screen-rollout tasks compiling.
internal val ShoppiDarkPrimaryToken = Color(0xFF7AD9A3)
internal val ShoppiDarkOnPrimaryToken = Color(0xFF00391D)
internal val ShoppiDarkPrimaryContainerToken = Color(0xFF00522C)
internal val ShoppiDarkOnPrimaryContainerToken = Color(0xFFA2F4C6)

internal val ShoppiDarkSecondaryToken = Color(0xFF8CCBA8)
internal val ShoppiDarkOnSecondaryToken = Color(0xFF003823)
internal val ShoppiDarkSecondaryContainerToken = Color(0xFF0B4A30)
internal val ShoppiDarkOnSecondaryContainerToken = Color(0xFFB8E6CE)

internal val ShoppiDarkTertiaryToken = Color(0xFF9AD6B5)
internal val ShoppiDarkOnTertiaryToken = Color(0xFF003824)
internal val ShoppiDarkTertiaryContainerToken = Color(0xFF124C32)
internal val ShoppiDarkOnTertiaryContainerToken = Color(0xFFB9EFD4)

internal val ShoppiDarkErrorToken = Color(0xFF8FD3A8)
internal val ShoppiDarkOnErrorToken = Color(0xFF00210F)
internal val ShoppiDarkErrorContainerToken = Color(0xFF0F3D24)
internal val ShoppiDarkOnErrorContainerToken = Color(0xFFB7ECC9)

internal val ShoppiDarkBackgroundToken = Color(0xFF000000)
internal val ShoppiDarkOnBackgroundToken = Color(0xFFE8F4EC)
internal val ShoppiDarkSurfaceToken = Color(0xFF000000)
internal val ShoppiDarkOnSurfaceToken = Color(0xFFE8F4EC)
internal val ShoppiDarkSurfaceVariantToken = Color(0xFF102418)
internal val ShoppiDarkOnSurfaceVariantToken = Color(0xFFB4CDC0)

internal val ShoppiDarkInverseSurfaceToken = Color(0xFFE8F4EC)
internal val ShoppiDarkInverseOnSurfaceToken = Color(0xFF0B1811)
internal val ShoppiDarkInversePrimaryToken = Color(0xFF006D3C)

internal val ShoppiDarkOutlineToken = Color(0xFF8FB8A0)
internal val ShoppiDarkOutlineVariantToken = Color(0xFF4E7B60)
internal val ShoppiDarkScrimToken = Color(0xFF000000)
internal val ShoppiDarkSurfaceTintToken = Color(0xFF7AD9A3)

internal val ShoppiDarkSurfaceBrightToken = Color(0xFF1B3524)
internal val ShoppiDarkSurfaceDimToken = Color(0xFF000000)
internal val ShoppiDarkSurfaceContainerLowestToken = Color(0xFF000000)
internal val ShoppiDarkSurfaceContainerLowToken = Color(0xFF050B07)
internal val ShoppiDarkSurfaceContainerToken = Color(0xFF0A140D)
internal val ShoppiDarkSurfaceContainerHighToken = Color(0xFF101F15)
internal val ShoppiDarkSurfaceContainerHighestToken = Color(0xFF162C1D)

// ---------------------------------------------------------------------------
// Fixed roles — identical in both schemes
// ---------------------------------------------------------------------------
internal val ShoppiPrimaryFixed = Color(0xFFCFF4DE)
internal val ShoppiPrimaryFixedDim = Color(0xFF9BE4BC)
internal val ShoppiOnPrimaryFixed = Color(0xFF002110)
internal val ShoppiOnPrimaryFixedVariant = Color(0xFF00522C)

internal val ShoppiSecondaryFixed = Color(0xFFD7F2E4)
internal val ShoppiSecondaryFixedDim = Color(0xFFA5DCBF)
internal val ShoppiOnSecondaryFixed = Color(0xFF002014)
internal val ShoppiOnSecondaryFixedVariant = Color(0xFF0A4E35)

internal val ShoppiTertiaryFixed = Color(0xFFD8F0E0)
internal val ShoppiTertiaryFixedDim = Color(0xFFA7D9BD)
internal val ShoppiOnTertiaryFixed = Color(0xFF04200F)
internal val ShoppiOnTertiaryFixedVariant = Color(0xFF1E4D34)

// ---------------------------------------------------------------------------
// Stock tokens — green-only, always paired with an icon + text/semantics.
// Text variants are pinned >= 4.5:1 on their surfaces by ContrastPairsTest.
// ---------------------------------------------------------------------------
internal val ShoppiLightStockHealthyText = Color(0xFF0B5D32)
internal val ShoppiLightStockLowText = Color(0xFF3D6B2A)
internal val ShoppiLightStockOutText = Color(0xFF0A1F14)
internal val ShoppiDarkStockHealthy = Color(0xFF7AD9A3)
internal val ShoppiDarkStockLow = Color(0xFFB4D98E)
internal val ShoppiDarkStockOut = Color(0xFFE8F4EC)

// ---------------------------------------------------------------------------
// Chart palette — green-only; negative/outlier charts use hatching/markers
// and a text sign instead of red/amber.
// ---------------------------------------------------------------------------
val ShoppiLightChartColors = listOf(
    Color(0xFF006D3C), Color(0xFF1D6A48), Color(0xFF4E8C6B),
    Color(0xFF7FB89A), Color(0xFFB9DEC9),
)
val ShoppiDarkChartColors = listOf(
    Color(0xFF7AD9A3), Color(0xFF5EB889), Color(0xFF3E8F67),
    Color(0xFF2B6B4C), Color(0xFF184D35),
)

// ---------------------------------------------------------------------------
// Legacy public names — deprecated aliases kept only so screen-rollout tasks
// still compile. They point at the new strict green values; no amber/red
// remains. Remove these in the cleanup task after rollout.
// ---------------------------------------------------------------------------
@Deprecated("Use the strict M3 role tokens; removed after screen rollout.")
val ShoppiBackground: Color get() = ShoppiLightBackground

@Deprecated("Use the strict M3 role tokens; removed after screen rollout.")
val ShoppiForeground: Color get() = ShoppiLightOnSurface

@Deprecated("Use the strict M3 role tokens; removed after screen rollout.")
val ShoppiCard: Color get() = ShoppiLightSurface

@Deprecated("Use the strict M3 role tokens; removed after screen rollout.")
val ShoppiPrimary: Color get() = ShoppiLightPrimary

@Deprecated("Use the strict M3 role tokens; removed after screen rollout.")
val ShoppiPrimaryForeground: Color get() = ShoppiLightOnPrimary

@Deprecated("Use the strict M3 role tokens; removed after screen rollout.")
val ShoppiSecondary: Color get() = ShoppiLightSecondary

@Deprecated("Use the strict M3 role tokens; removed after screen rollout.")
val ShoppiSecondaryForeground: Color get() = ShoppiLightOnSecondary

@Deprecated("Use the strict M3 role tokens; removed after screen rollout.")
val ShoppiMuted: Color get() = ShoppiLightSurfaceVariant

@Deprecated("Use the strict M3 role tokens; removed after screen rollout.")
val ShoppiMutedForeground: Color get() = ShoppiLightOnSurfaceVariant

@Deprecated("Use the strict M3 error role instead of a red token.")
val ShoppiDestructive: Color get() = ShoppiLightError

@Deprecated("Use the strict M3 error role instead of a red token.")
val ShoppiDestructiveForeground: Color get() = ShoppiLightOnError

@Deprecated("Use the strict M3 outlineVariant role.")
val ShoppiBorder: Color get() = ShoppiLightOutlineVariant

@Deprecated("Use the strict M3 outline role.")
val ShoppiInput: Color get() = ShoppiLightOutline

@Deprecated("Use the strict M3 inverseSurface role.")
val ShoppiSidebar: Color get() = ShoppiLightInverseSurface

@Deprecated("Use the strict M3 inverseOnSurface role.")
val ShoppiSidebarForeground: Color get() = ShoppiLightInverseOnSurface

@Deprecated("Use the strict M3 inversePrimary role.")
val ShoppiSidebarPrimary: Color get() = ShoppiLightInversePrimary

@Deprecated("Use the strict M3 dark surfaceContainer role.")
val ShoppiSidebarAccent: Color get() = ShoppiDarkSurfaceContainerToken

@Deprecated("Use the green-only stock text token; stock is icon/text distinguished.")
val ShoppiStockHealthy: Color get() = ShoppiLightStockHealthyText

@Deprecated("Use the green-only stock text token; stock is icon/text distinguished.")
val ShoppiStockLow: Color get() = ShoppiLightStockLowText

@Deprecated("Use the green-only stock text token; stock is icon/text distinguished.")
val ShoppiStockOut: Color get() = ShoppiLightStockOutText

@Deprecated("Use ShoppiLightStockHealthyText via ShoppiStockHealthyTextColor().")
val ShoppiStockHealthyTextOnLight: Color get() = ShoppiLightStockHealthyText

@Deprecated("Use ShoppiLightStockLowText via ShoppiStockLowTextColor().")
val ShoppiStockLowTextOnLight: Color get() = ShoppiLightStockLowText

@Deprecated("Use ShoppiLightStockOutText via ShoppiStockOutTextColor().")
val ShoppiStockOutTextOnLight: Color get() = ShoppiLightStockOutText

@Deprecated("Use ShoppiDarkStockHealthy via ShoppiStockHealthyTextColor().")
val ShoppiDarkStockHealthyText: Color get() = ShoppiDarkStockHealthy

@Deprecated("Use ShoppiDarkStockLow via ShoppiStockLowTextColor().")
val ShoppiDarkStockLowText: Color get() = ShoppiDarkStockLow

@Deprecated("Use ShoppiDarkStockOut via ShoppiStockOutTextColor().")
val ShoppiDarkStockOutText: Color get() = ShoppiDarkStockOut

@Deprecated("Use the strict M3 primary role.")
val ShoppiBrandGreen: Color get() = ShoppiLightPrimary

@Deprecated("Use the strict M3 dark background role.")
val ShoppiDarkBackground: Color get() = ShoppiDarkBackgroundToken

@Deprecated("Use the strict M3 dark onBackground role.")
val ShoppiDarkOnBackground: Color get() = ShoppiDarkOnBackgroundToken

@Deprecated("Use the strict M3 dark surface role.")
val ShoppiDarkSurface: Color get() = ShoppiDarkSurfaceToken

@Deprecated("Use the strict M3 dark surfaceVariant role.")
val ShoppiDarkSurfaceVariant: Color get() = ShoppiDarkSurfaceVariantToken

@Deprecated("Use the strict M3 dark onSurfaceVariant role.")
val ShoppiDarkOnSurfaceVariant: Color get() = ShoppiDarkOnSurfaceVariantToken

@Deprecated("Use the strict M3 dark primaryContainer role.")
val ShoppiDarkPrimaryContainer: Color get() = ShoppiDarkPrimaryContainerToken

@Deprecated("Use the strict M3 dark onPrimaryContainer role.")
val ShoppiDarkOnPrimaryContainer: Color get() = ShoppiDarkOnPrimaryContainerToken

@Deprecated("Use the strict M3 dark error role.")
val ShoppiDarkError: Color get() = ShoppiDarkErrorToken

@Deprecated("Use the strict M3 dark onError role.")
val ShoppiDarkOnError: Color get() = ShoppiDarkOnErrorToken

@Deprecated("Use the strict M3 dark outline role.")
val ShoppiDarkOutline: Color get() = ShoppiDarkOutlineToken

@Deprecated("Use the strict M3 dark outlineVariant role.")
val ShoppiDarkOutlineVariant: Color get() = ShoppiDarkOutlineVariantToken
