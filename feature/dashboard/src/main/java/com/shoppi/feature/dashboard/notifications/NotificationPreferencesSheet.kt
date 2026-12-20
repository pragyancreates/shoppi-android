package com.shoppi.feature.dashboard.notifications

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.components.ShoppiSwitchRow
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.dashboard.NotificationPrefs
import com.shoppi.model.dashboard.NotificationType

private data class NotificationPrefDef(
    val type: NotificationType,
    val label: String,
    val description: String,
    val checked: (NotificationPrefs) -> Boolean,
)

// Exactly the four shipped web toggles (NotificationPreferences.tsx
// :16-21 labels/descriptions); no system toggle exists in web.
private val PREF_DEFS = listOf(
    NotificationPrefDef(
        type = NotificationType.LOW_STOCK,
        label = "Low Stock Alerts",
        description = "When an item drops below its reorder point",
    ) { it.lowStock },
    NotificationPrefDef(
        type = NotificationType.ZERO_STOCK,
        label = "Zero Stock Alerts",
        description = "When an item reaches zero stock",
    ) { it.zeroStock },
    NotificationPrefDef(
        type = NotificationType.PO_REMINDER,
        label = "PO Reminders",
        description = "When a PO delivery date is within 3 days",
    ) { it.poReminder },
    NotificationPrefDef(
        type = NotificationType.PO_OVERDUE,
        label = "PO Overdue",
        description = "When a PO passes its expected delivery date",
    ) { it.poOverdue },
)

/**
 * Notification preferences sheet (spec 5.7, web
 * NotificationPreferences.tsx parity): the four shipped toggles over
 * the DS adaptive sheet (bottom sheet on phone, side panel on
 * tablet). Toggles persist immediately (Dv9) via [onPrefToggled];
 * the web toast copy "Notification preferences saved." shows in a
 * snackbar hosted inside the sheet so it stays visible above the
 * sheet window.
 */
@Composable
fun NotificationPreferencesSheet(
    prefs: NotificationPrefs,
    savedMessage: String?,
    onPrefToggled: (NotificationType, Boolean) -> Unit,
    onSnackbarShown: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(savedMessage) {
        val message = savedMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onSnackbarShown()
    }
    ShoppiAdaptiveSheet(onDismiss = onDismiss, modifier = modifier.testTag("notification-prefs-sheet")) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Notification Preferences",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            ShoppiIconButton(
                icon = ShoppiIcons.Close,
                contentDescription = "Close notification preferences",
                onClick = onDismiss,
                modifier = Modifier.testTag("notification-prefs-close"),
            )
        }
        Column(
            modifier = Modifier.padding(top = ShoppiSpacing.medium),
        ) {
            PREF_DEFS.forEach { def ->
                ShoppiSwitchRow(
                    text = def.label,
                    supportingText = def.description,
                    checked = def.checked(prefs),
                    onCheckedChange = { enabled -> onPrefToggled(def.type, enabled) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("notification-pref-" + def.type.wireValue),
                )
            }
        }
        Spacer(modifier = Modifier.width(ShoppiSpacing.extraSmall))
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = ShoppiSpacing.medium)
                .testTag("notification-prefs-snackbar-host"),
        ) { data -> ShoppiSnackbar(text = data.visuals.message) }
    }
}