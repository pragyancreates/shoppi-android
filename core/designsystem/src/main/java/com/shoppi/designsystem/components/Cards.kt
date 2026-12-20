package com.shoppi.designsystem.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.theme.ShoppiSecondary
import com.shoppi.designsystem.theme.ShoppiSecondaryForeground
import com.shoppi.designsystem.theme.ShoppiSpacing

// Selected-card emphasis is DS-owned: the width is named here in the
// DS (double the standard 1dp card outline) so feature code never
// passes raw border widths, and the tint alpha is likewise a named
// DS-internal constant preserving the onboarding selected tint.
private val ShoppiCardOutlineWidth = 1.dp
private val ShoppiSelectedCardBorderWidth = 2.dp
private const val ShoppiSelectedCardTintAlpha = 0.05f

/**
 * Card surface (web card.tsx parity: rounded surface container).
 * Clickable only when [onClick] is non-null; otherwise a static
 * surface. Content padding is caller-owned.
 *
 * Selection is DS-owned via [selected]: passing null (the default)
 * keeps the legacy plain rendering exactly - no border and the
 * default surface container - for every existing caller. Passing a
 * Boolean marks the card as selectable: false draws the standard
 * 1dp outline (scheme outlineVariant) on the default surface, true
 * draws the emphasized primary border over a primary-tinted surface
 * (both derived from color-scheme roles, so light and dark stay
 * correct). A selectable-list caller passes its selected Boolean
 * directly; a plain card passes nothing.
 */
@Composable
fun ShoppiCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    selected: Boolean? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val containerColor = if (selected == true) {
        scheme.primary.copy(alpha = ShoppiSelectedCardTintAlpha)
    } else {
        scheme.surface
    }
    val border = when (selected) {
        null -> null
        true -> BorderStroke(ShoppiSelectedCardBorderWidth, scheme.primary)
        false -> BorderStroke(ShoppiCardOutlineWidth, scheme.outlineVariant)
    }
    val colors = CardDefaults.cardColors(
        containerColor = containerColor,
        contentColor = scheme.onSurface,
    )
    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = modifier,
            shape = MaterialTheme.shapes.large,
            colors = colors,
            border = border,
            content = content,
        )
    } else {
        Card(
            modifier = modifier,
            shape = MaterialTheme.shapes.large,
            colors = colors,
            border = border,
            content = content,
        )
    }
}

enum class ShoppiBadgeTone { Neutral, Success, Warning, Error, Info }

/**
 * Small status pill (web badge.tsx parity). [text] is always required:
 * status is never conveyed by color alone. Tone colors reuse existing
 * scheme roles and Color.kt tokens only - no new hues (Info reuses the
 * primary brand green because the scheme has no info role and leaving
 * container roles unspecified would fall back to baseline defaults;
 * Warning reuses the existing ShoppiSecondary amber token).
 */
@Composable
fun ShoppiBadge(
    text: String,
    tone: ShoppiBadgeTone = ShoppiBadgeTone.Neutral,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val containerColor: Color
    val contentColor: Color
    when (tone) {
        ShoppiBadgeTone.Neutral -> {
            containerColor = scheme.surfaceVariant
            contentColor = scheme.onSurfaceVariant
        }
        ShoppiBadgeTone.Success -> {
            containerColor = scheme.primaryContainer
            contentColor = scheme.onPrimaryContainer
        }
        ShoppiBadgeTone.Warning -> {
            containerColor = ShoppiSecondary
            contentColor = ShoppiSecondaryForeground
        }
        ShoppiBadgeTone.Error -> {
            containerColor = scheme.error
            contentColor = scheme.onError
        }
        ShoppiBadgeTone.Info -> {
            containerColor = scheme.primary
            contentColor = scheme.onPrimary
        }
    }
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = ShoppiSpacing.small,
                vertical = ShoppiSpacing.extraSmall,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    modifier = Modifier.size(ShoppiSpacing.large),
                )
            }
            Text(text = text, style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** Material 3 filter chip (web badge/tabs-adjacent selection parity). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShoppiChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        label = { Text(text = label) },
        leadingIcon = leadingIcon?.let { icon ->
            {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(ShoppiSpacing.large),
                )
            }
        },
        shape = MaterialTheme.shapes.small,
    )
}