package com.shoppi.designsystem.components

import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import com.shoppi.designsystem.theme.ShoppiPill
import com.shoppi.designsystem.theme.ShoppiSpacing

// 24dp * 2 = 48dp, the M3 minimum interactive target. Kept as a DS-owned
// token so every button in the family shares one touch-target contract.
val ShoppiMinTouchTarget = ShoppiSpacing.extraLarge * 2

/**
 * Filled button (expressive pill). State layers, elevation and colors stay
 * on Material 3 defaults so light/dark schemes drive every visual.
 */
@Composable
fun ShoppiButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    shape: Shape? = null,
    containerColor: Color? = null,
    contentColor: Color? = null,
) {
    Button(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = ShoppiMinTouchTarget),
        enabled = enabled,
        shape = shape ?: ShoppiPill,
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor ?: Color.Unspecified,
            contentColor = contentColor ?: Color.Unspecified,
        ),
    ) {
        if (leadingIcon != null) {
            Icon(imageVector = leadingIcon, contentDescription = null)
        }
        Text(text = text)
    }
}

/** Outlined button (expressive pill, scheme-driven state layer/outline). */
@Composable
fun ShoppiOutlinedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    shape: Shape? = null,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = ShoppiMinTouchTarget),
        enabled = enabled,
        shape = shape ?: ShoppiPill,
    ) {
        if (leadingIcon != null) {
            Icon(imageVector = leadingIcon, contentDescription = null)
        }
        Text(text = text)
    }
}

/** Text button (expressive pill, scheme-driven state layer). */
@Composable
fun ShoppiTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = ShoppiMinTouchTarget),
        enabled = enabled,
        shape = ShoppiPill,
    ) {
        Text(text = text)
    }
}

/** Destructive action styled from the scheme's green-dark error roles. */
@Composable
fun ShoppiDestructiveButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
) {
    Button(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = ShoppiMinTouchTarget),
        enabled = enabled,
        shape = ShoppiPill,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        if (leadingIcon != null) {
            Icon(imageVector = leadingIcon, contentDescription = null)
        }
        Text(text = text)
    }
}

/** Icon-only button; M3's interactive size already reserves 48dp. */
@Composable
fun ShoppiIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    IconButton(
        onClick = onClick,
        modifier = modifier.defaultMinSize(
            minWidth = ShoppiMinTouchTarget,
            minHeight = ShoppiMinTouchTarget,
        ),
        enabled = enabled,
    ) {
        Icon(imageVector = icon, contentDescription = contentDescription)
    }
}
