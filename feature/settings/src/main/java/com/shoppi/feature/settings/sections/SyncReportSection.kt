package com.shoppi.feature.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.shoppi.data.cloud.sync.SyncConflictKind
import com.shoppi.data.cloud.sync.SyncReportRow
import com.shoppi.data.cloud.sync.classifySyncConflict
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiConfirmDialog
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.shoppiHeading
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.feature.settings.SettingsEvent
import com.shoppi.feature.settings.SettingsSyncState
import com.shoppi.feature.settings.SyncPendingConfirm
import com.shoppi.feature.settings.SyncPendingConfirmKind
import com.shoppi.feature.settings.SyncRowAction
import com.shoppi.feature.settings.syncRowActions
import com.shoppi.feature.settings.syncTimeLabel

/** Headlines are pinned by the Task 9 kind/action matrix (spec 6.5 + C9). */
internal fun syncConflictHeadline(kind: SyncConflictKind): String = when (kind) {
    SyncConflictKind.FINGERPRINT -> "Different from the cloud copy"
    SyncConflictKind.POST_PUSH_EDIT -> "Edits to a synced invoice can't be uploaded"
    SyncConflictKind.INVOICE_NUMBER -> "Invoice number already used in Shoppi Cloud"
    SyncConflictKind.VERSION -> "Changed in Shoppi Cloud since your last sync"
    SyncConflictKind.OTHER -> "Couldn't upload this change"
}

internal const val POST_PUSH_EDIT_GUIDANCE =
    "Delete this invoice and create a new one in Shoppi. Discarding the upload " +
        "restores the cloud copy on the next sync."

internal const val INVOICE_NUMBER_GUIDANCE =
    "Open the invoice and edit its number, then retry here."

/** Report screen, hosted in the System tab (no new nav graph). */
@Composable
fun SyncReportSection(
    state: SettingsSyncState,
    onEvent: (SettingsEvent) -> Unit,
) {
    ShoppiCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("syncReportSection"),
    ) {
        Column(
            modifier = Modifier.padding(ShoppiSpacing.large),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Sync problems",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).shoppiHeading(),
                )
                ShoppiTextButton(
                    text = "Back",
                    onClick = { onEvent(SettingsEvent.SyncReportClosed) },
                    modifier = Modifier.testTag("syncReportBack"),
                )
            }
            if (state.report.isEmpty()) {
                Text(
                    text = "No sync problems.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("syncReportEmpty"),
                )
            } else {
                state.report.forEach { row ->
                    key(row.opId) {
                        HorizontalDivider()
                        SyncReportRowCard(row = row, onEvent = onEvent)
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncReportRowCard(
    row: SyncReportRow,
    onEvent: (SettingsEvent) -> Unit,
) {
    val kind = classifySyncConflict(row.message)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("syncReportRow-${row.opId}"),
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
    ) {
        Text(
            text = row.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.shoppiHeading(),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = ShoppiIcons.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
            )
            Text(
                text = syncConflictHeadline(kind),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("syncRowHeadline-${row.opId}"),
            )
        }
        if (kind == SyncConflictKind.POST_PUSH_EDIT) {
            Text(
                text = POST_PUSH_EDIT_GUIDANCE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("syncRowGuidance-${row.opId}"),
            )
        }
        if (kind == SyncConflictKind.INVOICE_NUMBER) {
            Text(
                text = INVOICE_NUMBER_GUIDANCE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("syncRowRenumberGuidance-" + row.opId),
            )
        }
        if (row.message.isNotBlank()) {
            Text(
                text = row.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("syncRowMessage-${row.opId}"),
            )
        }
        Text(
            text = syncTimeLabel(row.createdAtMillis),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
        ) {
            syncRowActions(row).forEach { action ->
                when (action) {
                    SyncRowAction.RETRY -> ShoppiOutlinedButton(
                        text = "Retry",
                        onClick = { onEvent(SettingsEvent.SyncConflictRetryPressed(row.opId)) },
                        modifier = Modifier.testTag("syncRowRetry-${row.opId}"),
                    )
                    SyncRowAction.DISCARD -> ShoppiTextButton(
                        text = "Discard upload",
                        onClick = { onEvent(SettingsEvent.SyncConflictDiscardRequested(row.opId)) },
                        modifier = Modifier.testTag("syncRowDiscard-${row.opId}"),
                    )
                    SyncRowAction.RENUMBER -> ShoppiButton(
                        text = "Find invoice",
                        onClick = { onEvent(SettingsEvent.SyncConflictRenumberPressed(row.opId)) },
                        modifier = Modifier.testTag("syncRowRenumber-${row.opId}"),
                    )
                    SyncRowAction.USE_CLOUD -> ShoppiButton(
                        text = "Use cloud copy",
                        onClick = { onEvent(SettingsEvent.SyncConflictUseCloudRequested(row.opId)) },
                        modifier = Modifier.testTag("syncRowUseCloud-${row.opId}"),
                    )
                }
            }
        }
    }
}

/** Destructive confirm shared by Discard upload and Use cloud copy. */
@Composable
fun SyncConfirmDialog(
    confirm: SyncPendingConfirm,
    onEvent: (SettingsEvent) -> Unit,
) {
    val useCloud = confirm.kind == SyncPendingConfirmKind.USE_CLOUD
    ShoppiConfirmDialog(
        title = if (useCloud) "Use the cloud copy?" else "Discard upload?",
        message = when {
            confirm.retry -> "Couldn’t apply the cloud copy. Check your connection and any pending edits, then try again."
            useCloud -> "Replace this record with the cloud copy, or remove it if the cloud confirms it was deleted?"
            else -> "Discard this upload and its related changes? A record deleted on this tablet may come back on the next sync."
        },
        confirmText = if (useCloud) "Use cloud copy" else "Discard upload",
        destructive = true,
        onConfirm = { onEvent(SettingsEvent.SyncConfirmConfirmed) },
        onDismiss = { onEvent(SettingsEvent.SyncConfirmDismissed) },
        modifier = Modifier.testTag("syncConfirmDialog"),
    )
}
