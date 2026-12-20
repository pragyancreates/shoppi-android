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
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.theme.ShoppiPill
import com.shoppi.designsystem.theme.ShoppiSpacing

// Selected emphasis is DS-owned: widths are named here (the standard 1dp
// outline and the 2dp selected border) so feature code never passes raw
// border widths. Every tint comes from a color-scheme role, never a literal.
private val ShoppiCardOutlineWidth = 1.dp
private val ShoppiSelectedCardBorderWidth = 2.dp

/**
 * Card surface (web card.tsx parity: rounded surface container).
 * Clickable only when [onClick] is non-null; otherwise a static
 * surface. Content padding is caller-owned. The expressive 24dp shape comes
 * from [MaterialTheme.shapes] (D4).
 *
 * Selection is DS-owned via [selected]: passing null (the default) keeps the
 * legacy plain rendering - no border and the default surface - for every
 * existing caller. Passing a Boolean marks the card as selectable and
 * publishes [selected] semantics: false draws the standard outline on the
 * default surface, true draws a secondaryContainer surface with a secondary
 * border. A selectable-list caller passes its selected Boolean directly.
 */
@Composable
fun ShoppiCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    selected: Boolean? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val isSelected = selected == true
    val (containerColor, contentColor, border) = when (selected) {
        null -> Triple(scheme.surface, scheme.onSurface, null)
        true -> Triple(
            scheme.secondaryContainer,
            scheme.onSecondaryContainer,
            BorderStroke(ShoppiSelectedCardBorderWidth, scheme.secondary),
        )
        false -> Triple(
            scheme.surface,
            scheme.onSurface,
            BorderStroke(ShoppiCardOutlineWidth, scheme.outlineVariant),
        )
    }
    val colors = CardDefaults.cardColors(
        containerColor = containerColor,
        contentColor = contentColor,
    )
    val cardModifier = if (selected != null) {
        modifier.semantics { set(SemanticsProperties.Selected, isSelected) }
    } else {
        modifier
    }
    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = cardModifier,
            shape = MaterialTheme.shapes.large,
            colors = colors,
            border = border,
            content = content,
        )
    } else {
        Card(
            modifier = cardModifier,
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
 * status is never conveyed by color alone, and Success/Warning/Error tones
 * carry an icon even when the caller does not supply one. All colors are
 * color-scheme roles; Neutral is distinguished by an outline rather than a
 * competing hue, Warning uses the green/moss secondary roles.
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
            containerColor = scheme.secondaryContainer
            contentColor = scheme.onSecondaryContainer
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
    val icon = leadingIcon ?: when (tone) {
        ShoppiBadgeTone.Success -> ShoppiIcons.Check
        ShoppiBadgeTone.Warning -> ShoppiIcons.Warning
        ShoppiBadgeTone.Error -> ShoppiIcons.Error
        ShoppiBadgeTone.Neutral, ShoppiBadgeTone.Info -> null
    }
    val outline = if (tone == ShoppiBadgeTone.Neutral) {
        BorderStroke(ShoppiCardOutlineWidth, scheme.outlineVariant)
    } else {
        null
    }
    Surface(
        modifier = modifier,
        shape = ShoppiPill,
        color = containerColor,
        contentColor = contentColor,
        border = outline,
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = ShoppiSpacing.small,
                vertical = ShoppiSpacing.extraSmall,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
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
    val scheme = MaterialTheme.colorScheme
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
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = scheme.secondaryContainer,
            containerColor = scheme.surfaceContainerLow,
            iconColor = scheme.onSurfaceVariant,
            disabledContainerColor = scheme.surfaceContainerLowest,
            disabledLabelColor = scheme.onSurfaceVariant,
            disabledLeadingIconColor = scheme.onSurfaceVariant,
            disabledTrailingIconColor = scheme.onSurfaceVariant,
            disabledSelectedContainerColor = scheme.surfaceContainer,
            selectedLabelColor = scheme.onSecondaryContainer,
            selectedLeadingIconColor = scheme.onSecondaryContainer,
            selectedTrailingIconColor = scheme.onSecondaryContainer,
            labelColor = scheme.onSurface,
        ),
    )
}
