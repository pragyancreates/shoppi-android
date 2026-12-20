package com.shoppi.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.theme.ShoppiLightOnPrimary
import com.shoppi.designsystem.theme.ShoppiLightPrimary
import com.shoppi.designsystem.theme.ShoppiLightStockHealthyText
import com.shoppi.designsystem.theme.ShoppiSpacing

private val AuthHeaderHeightPhone = 208.dp
private val AuthHeaderHeightTablet = 168.dp
private val AuthHeaderHeightCompact = 96.dp
private val AuthSheetRadius = 36.dp

/**
 * Presentation-only auth chrome. Callers own form state, navigation and all
 * actions. In a tall window the form scrolls above its pinned footer. In a
 * short window (including the IME) the entire page scrolls so the footer
 * cannot starve the form of height. Resizing keeps the slots in the same
 * composition so an open keyboard does not recreate the focused field.
 */
@Composable
fun ShoppiAuthScaffold(
    headerTitle: String,
    modifier: Modifier = Modifier,
    maxContentWidth: Dp = 420.dp,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val brush = Brush.linearGradient(listOf(ShoppiLightStockHealthyText, ShoppiLightPrimary))
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(brush)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding(),
    ) {
        val tablet = maxWidth >= 600.dp
        val wholePageScroll = authScrollsWholePage(maxHeight, LocalDensity.current.fontScale)
        val pageModifier = when {
            !constraints.hasBoundedHeight -> Modifier
            wholePageScroll -> Modifier.verticalScroll(rememberScrollState())
            else -> Modifier.fillMaxHeight()
        }
        val formScroll = rememberScrollState()
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = maxContentWidth)
                .fillMaxWidth()
                .then(pageModifier)
                .padding(
                    horizontal = if (tablet) ShoppiSpacing.extraLarge else 0.dp,
                    vertical = if (tablet) ShoppiSpacing.extraLarge else 0.dp,
                ),
            verticalArrangement = if (footer == null) Arrangement.Center else Arrangement.Top,
        ) {
            val headerHeight = when {
                wholePageScroll -> AuthHeaderHeightCompact
                tablet -> AuthHeaderHeightTablet
                else -> AuthHeaderHeightPhone
            }
            Box(
                modifier = Modifier.fillMaxWidth().heightIn(min = headerHeight),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.matchParentSize()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .offset(x = (-72).dp)
                            .size(196.dp)
                            .background(ShoppiLightOnPrimary.copy(alpha = 0.08f), CircleShape),
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .offset(x = 84.dp, y = 96.dp)
                            .size(224.dp)
                            .background(ShoppiLightOnPrimary.copy(alpha = 0.05f), CircleShape),
                    )
                }
                Text(
                    text = headerTitle,
                    style = MaterialTheme.typography.headlineMedium,
                    color = ShoppiLightOnPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(ShoppiSpacing.extraLarge).shoppiHeading(),
                )
            }
            Surface(
                shape = if (tablet) RoundedCornerShape(AuthSheetRadius) else {
                    RoundedCornerShape(topStart = AuthSheetRadius, topEnd = AuthSheetRadius)
                },
                color = scheme.surface,
                contentColor = scheme.onSurface,
                modifier = Modifier.fillMaxWidth()
                    .then(
                        if (footer != null && !wholePageScroll) Modifier.weight(1f)
                        else Modifier.wrapContentHeight(),
                    ),
            ) {
                Column(
                    modifier = (
                        if (footer != null && !wholePageScroll) Modifier.fillMaxSize()
                        else Modifier.fillMaxWidth()
                    )
                        .padding(ShoppiSpacing.extraLarge),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().then(
                            if (footer == null || wholePageScroll) Modifier
                            else Modifier.weight(1f).verticalScroll(formScroll),
                        ),
                        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.large),
                        content = content,
                    )
                    if (footer != null) {
                        Spacer(modifier = Modifier.height(ShoppiSpacing.large))
                        footer()
                    }
                }
            }
        }
    }
}

/** Compact height or enlarged text needs a scrollable footer as well as a scrollable form. */
internal fun authScrollsWholePage(availableHeight: Dp, fontScale: Float): Boolean =
    !availableHeight.value.isFinite() || availableHeight < 560.dp || fontScale >= 1.3f

/** Centered separator for auth methods that are actually available to the caller. */
@Composable
fun ShoppiAuthOrDivider(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(
            text = "or",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
