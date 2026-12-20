package com.shoppi.feature.cloud

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.components.ShoppiAuthScaffold
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.shoppiHeading
import com.shoppi.designsystem.theme.ShoppiSpacing

/**
 * First-run choice (spec §6.2): keep this tablet local or sign in to Shoppi Cloud.
 * The start router only shows this choice when no live company exists and cloud
 * is configured.
 */
@Composable
fun ModeChoiceScreen(
    onLocal: () -> Unit,
    onCloud: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiAuthScaffold(headerTitle = "Shoppi", modifier = modifier, maxContentWidth = 560.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
            Text(
                text = "Set up this tablet",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.shoppiHeading(),
            )
            Text(
                text = "Choose how your shop gets set up.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
            Text(
                text = "Start with a new shop",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.shoppiHeading(),
            )
            Text(
                text = "Set up a new shop here. Your data stays on this device and works offline.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ShoppiButton(
                text = "This tablet only",
                onClick = onLocal,
                modifier = Modifier.fillMaxWidth().testTag("localModeButton"),
            )
        }

        HorizontalDivider()

        Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
            Text(
                text = "Move an existing shop",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.shoppiHeading(),
            )
            Text(
                text = "Download an existing Shoppi store once, then work offline on this tablet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ShoppiOutlinedButton(
                text = "Sign in to Shoppi Cloud",
                onClick = onCloud,
                modifier = Modifier.fillMaxWidth().testTag("cloudModeButton"),
            )
        }
    }
}
