package com.shoppi.designsystem.components

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.shoppi.designsystem.theme.LocalShoppiReducedMotion
import com.shoppi.designsystem.theme.ShoppiMotion
import com.shoppi.designsystem.theme.ShoppiSpacing

/**
 * Full-area empty placeholder (web alert/skeleton-adjacent state
 * parity). [icon] is caller-supplied via ShoppiIcons; the optional
 * action button appears only when [actionText] is non-null.
 */
@Composable
fun ShoppiEmptyState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    actionText: String? = null,
    onAction: () -> Unit = {},
) {
    Column(
        modifier = modifier.padding(ShoppiSpacing.large),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(ShoppiSpacing.extraLarge),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (actionText != null) {
            ShoppiButton(text = actionText, onClick = onAction)
        }
    }
}

/**
 * Full-area error placeholder with a retry action (web alert.tsx
 * destructive variant parity, as a state component).
 */
@Composable
fun ShoppiErrorState(
    title: String,
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    retryText: String = "Retry",
) {
    Column(
        modifier = modifier
            .padding(ShoppiSpacing.large)
            .shoppiPoliteLiveRegion(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(ShoppiSpacing.extraLarge),
                tint = MaterialTheme.colorScheme.error,
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        ShoppiButton(text = retryText, onClick = onRetry)
    }
}

/**
 * Indeterminate loading placeholder (web progress.tsx indeterminate /
 * sonner-as-loading parity). The indicator uses the expressive wavy variant
 * and carries indeterminate progress semantics so assistive tech announces
 * the loading state. [message] overrides the default visible label.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ShoppiLoadingState(
    modifier: Modifier = Modifier,
    message: String? = null,
) {
    Column(
        modifier = modifier.padding(ShoppiSpacing.large).semantics(mergeDescendants = true) {
            progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
    ) {
        Box(Modifier.clearAndSetSemantics {}) {
            if (LocalShoppiReducedMotion.current) {
                // A still arc is a loading glyph, not a reported percentage.
                CircularProgressIndicator(progress = { 0.25f })
            } else {
                CircularWavyProgressIndicator()
            }
        }
        ProgressLabel(message ?: "Loading…")
    }
}

/**
 * Determinate expressive progress (e.g. a purchase-order line's received
 * percentage). Mirrors M3's determinate wavy linear indicator so feature
 * code never constructs a raw progress bar; all colors stay scheme roles.
 * The semantics carry the exact fraction, never an indeterminate spinner.
 */
@Composable
fun ShoppiLinearProgress(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    message: String? = null,
) {
    if (message == null) {
        ShoppiLinearProgressIndicator(progress, modifier, color, trackColor)
    } else {
        Column(
            modifier = modifier.semantics(mergeDescendants = true) {
                val fraction = progress()
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = if (fraction.isNaN()) 0f else fraction.coerceIn(0f, 1f),
                    range = 0f..1f,
                )
            },
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        ) {
            Box(Modifier.clearAndSetSemantics {}) {
                ShoppiLinearProgressIndicator(progress, Modifier, color, trackColor)
            }
            ProgressLabel(message)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ShoppiLinearProgressIndicator(
    progress: () -> Float,
    modifier: Modifier,
    color: Color,
    trackColor: Color,
) {
    if (LocalShoppiReducedMotion.current) {
        LinearProgressIndicator(progress, modifier, color, trackColor)
    } else {
        LinearWavyProgressIndicator(progress, modifier, color, trackColor)
    }
}

@Composable
private fun ProgressLabel(message: String) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

/**
 * Placeholder box (web skeleton.tsx parity): surfaceVariant fill, medium
 * shape. The caller sizes it via [modifier]; this component imposes no size
 * of its own. With motion on, its opacity breathes via [ShoppiMotion]; when
 * the system animator scale is zero it renders statically instead.
 */
@Composable
fun ShoppiSkeleton(modifier: Modifier = Modifier) {
    val containerColor = MaterialTheme.colorScheme.surfaceVariant
    if (LocalShoppiReducedMotion.current) {
        StaticSkeleton(modifier, containerColor)
    } else {
        ShimmeringSkeleton(modifier, containerColor)
    }
}

@Composable
private fun StaticSkeleton(modifier: Modifier, containerColor: Color) {
    Box(
        modifier = modifier.background(
            color = containerColor,
            shape = MaterialTheme.shapes.medium,
        ),
    )
}

@Composable
private fun ShimmeringSkeleton(modifier: Modifier, containerColor: Color) {
    // InfiniteTransition animations are flagged infinite by Compose, so the
    // shimmer does not block test idling; the repeatable duration is owned by
    // ShoppiMotion, never hardcoded here.
    val transition = rememberInfiniteTransition(label = "shoppi-skeleton-shimmer")
    val alpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = ShoppiMotion.shimmerEffectsSpec(),
        label = "shoppi-skeleton-alpha",
    )
    Box(
        modifier = modifier.background(
            color = containerColor.copy(alpha = alpha),
            shape = MaterialTheme.shapes.medium,
        ),
    )
}
