package com.shoppi.designsystem.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle

/** Announces transient error/save/snackbar surfaces politely (Task D10). */
fun Modifier.shoppiPoliteLiveRegion(): Modifier = semantics {
    liveRegion = LiveRegionMode.Polite
}

/** Marks a screen/step title as a heading for screen-reader navigation. */
fun Modifier.shoppiHeading(): Modifier = semantics { heading() }

/** Enforces the shared 48dp minimum on any clickable row or link. */
fun Modifier.shoppiMinTouchTarget(): Modifier =
    defaultMinSize(minHeight = ShoppiMinTouchTarget)

/**
 * Clickable text link with a 48dp touch target and a Button role. Use this
 * instead of a bare `Text(Modifier.clickable)` for navigation links so assistive
 * tech can find and activate them with a single swipe.
 */
@Composable
fun ShoppiTextLink(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.labelMedium,
    color: Color = MaterialTheme.colorScheme.primary,
    contentDescription: String? = null,
) {
    Text(
        text = text,
        style = style,
        color = color,
        modifier = modifier
            .shoppiMinTouchTarget()
            .clickable(role = Role.Button, onClick = onClick)
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else {
                    Modifier
                },
            ),
    )
}
