package com.shoppi.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * D4 expressive shape scale. Corners grow monotonically from 8dp to 32dp so
 * a card, field and sheet read as one family while staying M3 role-based.
 */
val ShoppiShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

/** Fully rounded expressive shape for buttons, chips and status pills. */
val ShoppiPill = RoundedCornerShape(50)

/** Bottom-sheet shape: rounded top corners, square bottom edge. */
val ShoppiSheetShape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
