package com.shoppi.designsystem.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import com.shoppi.designsystem.theme.ShoppiSpacing

private val ShoppiMinRowHeight = ShoppiSpacing.extraLarge * 2

/**
 * List row primitive (web table.tsx row parity at list granularity;
 * a full data-table is deferred - see the Task 2 mapping report).
 * Minimum 48dp height; clickable only when [onClick] is non-null.
 */
@Composable
fun ShoppiListItem(
    title: String,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    leadingIcon: ImageVector? = null,
    trailingText: String? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = ShoppiMinRowHeight)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = ShoppiSpacing.large, vertical = ShoppiSpacing.medium),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                modifier = Modifier.size(ShoppiSpacing.extraLarge),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            if (supportingText != null) {
                Text(
                    text = supportingText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (trailingText != null) {
            Text(
                text = trailingText,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Section heading row with an optional trailing action. */
@Composable
fun ShoppiSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    actionText: String? = null,
    onAction: () -> Unit = {},
) {
    Row(
        modifier = modifier.padding(vertical = ShoppiSpacing.extraSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        if (actionText != null) {
            // DS button family (M21 T3 consistency). M3's
            // minimumInteractiveComponentSize reserves a 48dp layout
            // target (touch expansion happens at the input layer);
            // semantics bounds report the 40dp visual container.
            ShoppiTextButton(text = actionText, onClick = onAction)
        }
    }
}

sealed interface ShoppiPaginationState {
    data object Loading : ShoppiPaginationState
    data object EndReached : ShoppiPaginationState
    data class Error(val message: String? = null) : ShoppiPaginationState
}

/**
 * List pagination footer: spinner row while [ShoppiPaginationState.Loading],
 * message + Retry button on [ShoppiPaginationState.Error], and a quiet
 * end label at [ShoppiPaginationState.EndReached].
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ShoppiPaginationFooter(
    state: ShoppiPaginationState,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit = {},
) {
    when (state) {
        ShoppiPaginationState.Loading -> {
            Row(
                modifier = modifier.padding(ShoppiSpacing.medium),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            ) {
                CircularWavyProgressIndicator(
                    modifier = Modifier
                        .size(ShoppiSpacing.extraLarge)
                        .semantics {
                            progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
                        },
                )
                Text(
                    text = "Loading more...",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        is ShoppiPaginationState.Error -> {
            Row(
                modifier = modifier.padding(ShoppiSpacing.medium),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.message ?: "Could not load more",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                // DS button family (M21 T3 consistency; see section header note).
                ShoppiTextButton(text = "Retry", onClick = onRetry)
            }
        }
        ShoppiPaginationState.EndReached -> {
            Text(
                text = "End reached",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = modifier.padding(ShoppiSpacing.medium),
            )
        }
    }
}