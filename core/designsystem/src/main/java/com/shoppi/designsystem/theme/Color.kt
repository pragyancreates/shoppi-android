package com.shoppi.designsystem.theme

import androidx.compose.ui.graphics.Color

val ShoppiBackground = Color(0xFFF8F6F5)
val ShoppiForeground = Color(0xFF0E1913)
val ShoppiCard = Color(0xFFFEFDFC)
val ShoppiPrimary = Color(0xFF007444)
val ShoppiPrimaryForeground = Color(0xFFFAF8F5)
val ShoppiSecondary = Color(0xFFD09945)
val ShoppiSecondaryForeground = Color(0xFF0E1913)
val ShoppiMuted = Color(0xFFF4F1EE)
val ShoppiMutedForeground = Color(0xFF626C66)
// Darkened from 0xFFDE4D52 (M21 T3 contrast audit): the old value gave
// 3.75:1 with on-error text and 3.91:1 as text on surface; 0xFFBF4247
// passes WCAG AA normal text on every light pairing (see phase-21).
val ShoppiDestructive = Color(0xFFBF4247)
val ShoppiDestructiveForeground = Color(0xFFFAF8F5)
val ShoppiBorder = Color(0xFFE9E7E5)
val ShoppiInput = Color(0xFFEAE7E3)
val ShoppiSidebar = Color(0xFF0A1811)
val ShoppiSidebarForeground = Color(0xFFDAD7D2)
val ShoppiSidebarPrimary = Color(0xFF469974)
val ShoppiSidebarAccent = Color(0xFF1D2822)
val ShoppiStockHealthy = Color(0xFF0E9254)
val ShoppiStockLow = Color(0xFFD09945)
val ShoppiStockOut = Color(0xFFDE4D52)
// Text-grade stock colors (M21 T3): the three tokens above are graphical
// fills/tints (dots, chart slices, icon tints). Normal-size stock *text*
// fails AA with them on light surfaces (healthy 3.93:1, low 2.48:1, out
// 3.91:1), and no single value passes on both light and dark surfaces, so
// text call sites use these theme-graded variants via the
// ShoppiStock*TextColor() composables in Theme.kt. Every pairing below is
// pinned >=4.5:1 by ContrastPairsTest.
val ShoppiStockHealthyTextOnLight = Color(0xFF0C7C47)
val ShoppiStockLowTextOnLight = Color(0xFF87632D)
val ShoppiStockOutTextOnLight = Color(0xFFBF4247)
val ShoppiDarkStockHealthyText = Color(0xFF56B387)
val ShoppiDarkStockLowText = Color(0xFFD09945)
val ShoppiDarkStockOutText = Color(0xFFF59195)
val ShoppiBrandGreen = Color(0xFF008A4B)
val ShoppiDarkBackground = Color(0xFF0E2016)
val ShoppiDarkOnBackground = Color(0xFFE9E7E2)
val ShoppiDarkSurface = Color(0xFF14271B)
val ShoppiDarkSurfaceVariant = Color(0xFF21362A)
val ShoppiDarkOnSurfaceVariant = Color(0xFFA3B0A7)
val ShoppiDarkPrimaryContainer = Color(0xFF123B28)
val ShoppiDarkOnPrimaryContainer = Color(0xFFD7EBDD)
val ShoppiDarkError = Color(0xFFF26D72)
val ShoppiDarkOnError = Color(0xFF330B0D)
val ShoppiDarkOutline = Color(0xFF4A5D52)
val ShoppiDarkOutlineVariant = Color(0xFF33473B)
