package com.shoppi.feature.settings.sections

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiConfirmDialog
import com.shoppi.designsystem.components.ShoppiDestructiveButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiPasswordField
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.feature.settings.BackupUiState
import com.shoppi.feature.settings.SettingsCloudState
import com.shoppi.feature.settings.SettingsEvent
import com.shoppi.feature.settings.SettingsPendingConfirm
import com.shoppi.feature.settings.SettingsSyncState
import com.shoppi.feature.settings.SYNC_STATUS_ERROR_MESSAGE
import com.shoppi.feature.settings.SettingsUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * System section (audit D8): About + measured Storage + Sign Out only.
 * The web counts card, Clear cached data, and Refresh from Supabase are
 * omitted entirely (cloud/cache artifacts that would be dishonest on
 * local-first Android); the version is measured via the injected seam,
 * never the web's hardcoded "1.0.1", and a null storage measurement
 * renders an honest em dash.
 *
 * Backup & Restore (M20 T5) lives inside this section's existing
 * access gating (Ready admins only); the repository require() remains
 * the real gate. SAF launchers follow the Daybook/Analytics precedents:
 * the ViewModel owns the state machine and temp-file lifecycle, this
 * composable owns picker launches and stream copies on IO.
 */
@Composable
fun SystemSection(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val backupState = state.backupState
    val currentBackupState by rememberUpdatedState(backupState)

    val createDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val ready = currentBackupState as? BackupUiState.ExportReady
        if (uri == null) {
            // Picker cancel: quiet no-op via the VM (temp deleted there).
            if (ready != null) onEvent(SettingsEvent.BackupDismissed)
        } else if (ready != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val out = context.contentResolver.openOutputStream(uri)
                            ?: throw IOException("No output stream for export URI")
                        out.use { output ->
                            ready.file.inputStream().use { input ->
                                input.copyTo(output)
                            }
                        }
                    }
                    onEvent(SettingsEvent.BackupExportWritten)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onEvent(SettingsEvent.BackupExportWriteFailed)
                }
            }
        }
    }
    val openDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val picked = withContext(Dispatchers.IO) {
                        copyUriToCacheTemp(context, uri)
                    }
                    onEvent(SettingsEvent.BackupFileChosen(picked))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onEvent(SettingsEvent.BackupRestoreCopyFailed)
                }
            }
        }
    }
    LaunchedEffect(backupState) {
        val ready = backupState as? BackupUiState.ExportReady ?: return@LaunchedEffect
        createDocumentLauncher.launch(ready.suggestedName)
    }

    if (state.sync.reportOpen) {
        SyncReportSection(state = state.sync, onEvent = onEvent)
    }
    ShoppiCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("systemSection"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "System Information",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            SystemRow(
                label = "Application",
                value = "Shoppi",
                modifier = Modifier.testTag("systemApplicationRow"),
            )
            HorizontalDivider()
            SystemRow(
                label = "Version",
                value = state.appVersionName.ifBlank { "—" },
                modifier = Modifier.testTag("systemVersionRow"),
                valueTestTag = "systemVersionValue",
            )
            HorizontalDivider()
            SystemRow(
                label = "Storage",
                value = formatStorageSize(state.storageSizeBytes),
                modifier = Modifier.testTag("systemStorageRow"),
                valueTestTag = "systemStorageValue",
            )
            // Shoppi Cloud (M22 T7): hidden on unconfigured builds; the
            // admin gate already restricts this whole section to admins.
            if (state.cloud.visible) {
                HorizontalDivider()
                ShoppiCloudBlock(state = state.cloud, sync = state.sync, onEvent = onEvent)
            }
            HorizontalDivider()
            BackupRestoreBlock(
                state = backupState,
                onEvent = onEvent,
                onRestoreClicked = {
                    openDocumentLauncher.launch(arrayOf("application/zip", "*/*"))
                },
            )
            HorizontalDivider()
            ShoppiOutlinedButton(
                text = "Sign Out",
                onClick = { onEvent(SettingsEvent.SignOutRequested) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("signOutButton"),
            )
        }
    }

    if (state.usersSystemPendingConfirm == SettingsPendingConfirm.SignOut) {
        ShoppiConfirmDialog(
            title = "Sign out?",
            message = "You will need to sign in again to use Shoppi. " +
                "Biometric quick-unlock will be turned off, so you will sign in " +
                "with your password next time.",
            confirmText = "Sign out",
            onConfirm = { onEvent(SettingsEvent.ConfirmPendingConfirmed) },
            onDismiss = { onEvent(SettingsEvent.ConfirmPendingDismissed) },
            modifier = Modifier.testTag("signOutConfirmDialog"),
        )
    }

    BackupRestoreDialogs(state = backupState, onEvent = onEvent)
    state.sync.pendingConfirm?.let { confirm ->
        SyncConfirmDialog(confirm = confirm, onEvent = onEvent)
    }
}

/**
 * Shoppi Cloud block (spec §6.8 + M23 T9). Unconfigured builds hide it. The
 * unlinked entry opens the Settings-hosted flow; the linked state shows link
 * facts, live sync status (counts, conflicts, Sync now) and C7 sign-out.
 * Inventors never reach this section.
 */
@Composable
private fun ShoppiCloudBlock(
    state: SettingsCloudState,
    sync: SettingsSyncState,
    onEvent: (SettingsEvent) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cloudBlock"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Shoppi Cloud",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        // Fix round 1 / Important 1: after C7 sign-out the VM flips linked=false
        // in the same update that sets this notice, so it must render in BOTH
        // branches (hoisted here) instead of only beside the linked controls.
        state.message?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("cloudOfflineNotice"),
            )
        }
        if (!state.linked) {
            Text(
                text = "Sign in to your Shoppi Cloud store to link it to this tablet. " +
                    "This tablet keeps working offline on its local copy and syncs " +
                    "with Shoppi Cloud when a connection is available.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ShoppiOutlinedButton(
                text = "Sign in to Shoppi Cloud",
                onClick = { onEvent(SettingsEvent.CloudSignInRequested) },
                enabled = !state.busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloudSignInButton"),
            )
        } else {
            SystemRow(
                label = "Store",
                value = state.companyName.ifBlank { "—" },
                modifier = Modifier.testTag("cloudCompanyRow"),
            )
            if (!state.email.isNullOrBlank()) {
                SystemRow(
                    label = "Account",
                    value = state.email,
                    modifier = Modifier.testTag("cloudEmailRow"),
                )
            }
            if (state.suspended) {
                Text(
                    text = "This store is suspended or archived on Shoppi Cloud. Your local copy " +
                        "keeps working offline; new edits stay on this tablet and uploads are " +
                        "paused until the store is active again, while cloud changes still download.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("cloudSuspendedNotice"),
                )
            }
            ShoppiCloudSyncBlock(sync = sync, onEvent = onEvent)
            Text(
                text = "This tablet works offline on its local copy and syncs with Shoppi " +
                    "Cloud when a connection is available.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ShoppiOutlinedButton(
                text = "Sign out of cloud",
                onClick = { onEvent(SettingsEvent.CloudSignOutRequested) },
                enabled = !state.busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloudSignOutButton"),
            )
        }
    }
}

@Composable
private fun ShoppiCloudSyncBlock(
    sync: SettingsSyncState,
    onEvent: (SettingsEvent) -> Unit,
) {
    // F1: once per appearance (Unit key survives recomposition; leaving and
    // re-entering the System tab re-runs it) so live counts are never stale.
    LaunchedEffect(Unit) {
        onEvent(SettingsEvent.SyncSectionAppeared)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("syncStatusBlock"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Shoppi Cloud synced",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.testTag("syncStatusHeading"),
        )
        if (sync.statusError && !sync.statusLoaded) {
            Text(
                text = SYNC_STATUS_ERROR_MESSAGE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("syncStatusError"),
            )
        } else {
            SystemRow(
                label = "Last synced",
                value = sync.lastSyncedLabel,
                modifier = Modifier.testTag("syncLastSyncedRow"),
                valueTestTag = "syncLastSyncedValue",
            )
            sync.lastResultLabel?.let { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("syncLastResult"),
                )
            }
            Text(
                text = if (sync.pendingCount == 0) {
                    "All changes uploaded"
                } else {
                    sync.pendingCount.toString() +
                        if (sync.pendingCount == 1) " change waiting to upload" else " changes waiting to upload"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("syncPendingLine"),
            )
            if (sync.conflictCount > 0) {
                ShoppiTextButton(
                    text = if (sync.conflictCount == 1) {
                        "1 sync problem needs attention"
                    } else {
                        sync.conflictCount.toString() + " sync problems need attention"
                    },
                    onClick = { onEvent(SettingsEvent.SyncReportOpened) },
                    modifier = Modifier.testTag("syncConflictsButton"),
                )
            }
        }
        if (sync.suspended) {
            Text(
                text = "Uploads are paused while this store is suspended or archived on " +
                    "Shoppi Cloud. Changes you make are saved on this tablet and upload once " +
                    "the store is active again; cloud changes still download.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("syncSuspendedNotice"),
            )
        }
        ShoppiOutlinedButton(
            text = "Sync now",
            onClick = { onEvent(SettingsEvent.SyncNowPressed) },
            enabled = !sync.busy,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("syncNowButton"),
        )
    }
}
@Composable
private fun BackupRestoreBlock(
    state: BackupUiState,
    onEvent: (SettingsEvent) -> Unit,
    onRestoreClicked: () -> Unit,
) {
    val buttonsEnabled = state is BackupUiState.Idle || state is BackupUiState.Message
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("systemBackupSection"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Backup & Restore",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = "Export an encrypted backup you can keep anywhere, " +
                "or restore this device from a backup file.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ShoppiOutlinedButton(
            text = "Export backup",
            onClick = { onEvent(SettingsEvent.BackupExportClicked) },
            enabled = buttonsEnabled,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("backupExportButton"),
        )
        ShoppiOutlinedButton(
            text = "Restore backup",
            onClick = {
                onEvent(SettingsEvent.BackupRestoreClicked)
                onRestoreClicked()
            },
            enabled = buttonsEnabled,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("backupRestoreButton"),
        )
        if (state is BackupUiState.Message) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = state.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { onEvent(SettingsEvent.BackupMessageConsumed) }) {
                    Icon(
                        imageVector = ShoppiIcons.Close,
                        contentDescription = "Dismiss backup message",
                    )
                }
            }
        }
    }
}

@Composable
private fun BackupRestoreDialogs(
    state: BackupUiState,
    onEvent: (SettingsEvent) -> Unit,
) {
    if (state is BackupUiState.ExportPassphrase) {
        var passphrase by remember { mutableStateOf("") }
        var confirmation by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { onEvent(SettingsEvent.BackupDismissed) },
            modifier = Modifier.testTag("backupExportDialog"),
            title = { Text(text = "Export backup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "If you forget this passphrase, nobody can restore " +
                            "this backup. Shoppi cannot recover it for you.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ShoppiPasswordField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = "Passphrase",
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("backupExportPassphraseField"),
                        isError = state.error != null,
                    )
                    ShoppiPasswordField(
                        value = confirmation,
                        onValueChange = { confirmation = it },
                        label = "Confirm passphrase",
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("backupExportConfirmField"),
                        isError = state.error != null,
                    )
                    state.error?.let { error ->
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("backupExportError"),
                        )
                    }
                }
            },
            confirmButton = {
                ShoppiButton(
                    text = "Export",
                    onClick = {
                        onEvent(
                            SettingsEvent.BackupExportPassphraseConfirmed(
                                passphrase,
                                confirmation,
                            ),
                        )
                    },
                    modifier = Modifier.testTag("backupExportConfirmButton"),
                )
            },
            dismissButton = {
                ShoppiTextButton(
                    text = "Cancel",
                    onClick = { onEvent(SettingsEvent.BackupDismissed) },
                )
            },
        )
    }

    if (state is BackupUiState.Exporting) {
        AlertDialog(
            onDismissRequest = {},
            modifier = Modifier.testTag("backupExportingDialog"),
            title = { Text(text = "Preparing backup") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Spacer(modifier = Modifier.width(16.dp))
                    Text(text = "Preparing your backup…")
                }
            },
            confirmButton = {},
        )
    }

    if (state is BackupUiState.RestorePassphrase) {
        var passphrase by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { onEvent(SettingsEvent.BackupDismissed) },
            modifier = Modifier.testTag("backupRestorePassphraseDialog"),
            title = { Text(text = "Restore backup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Enter the passphrase for this backup.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ShoppiPasswordField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = "Passphrase",
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("backupRestorePassphraseField"),
                        isError = state.error != null,
                    )
                    state.error?.let { error ->
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("backupRestoreError"),
                        )
                    }
                }
            },
            confirmButton = {
                ShoppiButton(
                    text = "Continue",
                    onClick = {
                        onEvent(SettingsEvent.BackupPassphraseConfirmed(passphrase))
                    },
                    modifier = Modifier.testTag("backupRestorePassphraseConfirmButton"),
                )
            },
            dismissButton = {
                ShoppiTextButton(
                    text = "Cancel",
                    onClick = { onEvent(SettingsEvent.BackupDismissed) },
                )
            },
        )
    }

    if (state is BackupUiState.RestoreConfirm) {
        val identified =
            "the backup from ${state.verified.companyName} " +
                "(${backupDateLabel(state.verified.createdAtEpochMillis)})"
        AlertDialog(
            onDismissRequest = { onEvent(SettingsEvent.BackupDismissed) },
            modifier = Modifier.testTag("backupRestoreConfirmDialog"),
            title = {
                Text(
                    text = if (state.replaceWarning) {
                        "Replace current shop data?"
                    } else {
                        "Restore this backup?"
                    },
                )
            },
            text = {
                Text(
                    text = if (state.replaceWarning) {
                        "The data currently on this device will be replaced by " +
                            "$identified. This cannot be undone."
                    } else {
                        "This will restore $identified."
                    },
                )
            },
            confirmButton = {
                if (state.replaceWarning) {
                    ShoppiDestructiveButton(
                        text = "Replace data",
                        onClick = { onEvent(SettingsEvent.BackupInstallConfirmed) },
                        modifier = Modifier.testTag("backupRestoreInstallButton"),
                    )
                } else {
                    ShoppiButton(
                        text = "Restore backup",
                        onClick = { onEvent(SettingsEvent.BackupInstallConfirmed) },
                        modifier = Modifier.testTag("backupRestoreInstallButton"),
                    )
                }
            },
            dismissButton = {
                ShoppiTextButton(
                    text = "Cancel",
                    onClick = { onEvent(SettingsEvent.BackupDismissed) },
                )
            },
        )
    }

    if (state is BackupUiState.Working) {
        AlertDialog(
            onDismissRequest = {},
            modifier = Modifier.testTag("backupWorkingDialog"),
            title = { Text(text = "Restoring backup") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Spacer(modifier = Modifier.width(16.dp))
                    Text(text = "Restoring your backup…")
                }
            },
            confirmButton = {},
        )
    }
}

/** Stream-copy a picked Uri to a cacheDir temp on the caller thread (IO). */
private fun copyUriToCacheTemp(context: Context, uri: Uri): File {
    val dest = File(context.cacheDir, "shoppi-backup-pick-" + UUID.randomUUID() + ".zip")
    val input = context.contentResolver.openInputStream(uri)
        ?: throw IOException("No input stream for picked backup")
    input.use { stream ->
        dest.outputStream().use { out -> stream.copyTo(out) }
    }
    return dest
}

/** Backup identifying date (yyyy-MM-dd in the device zone). */
internal fun backupDateLabel(createdAtEpochMillis: Long): String =
    Instant.ofEpochMilli(createdAtEpochMillis)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT))

@Composable
private fun SystemRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueTestTag: String? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = valueTestTag?.let { Modifier.testTag(it) } ?: Modifier,
        )
    }
}

/** Measured-size formatting; null/unknown measurement is never fabricated. */
internal fun formatStorageSize(bytes: Long?): String = when {
    bytes == null || bytes < 0 -> "—"
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> formatOneDecimal(bytes / 1024.0) + " KB"
    bytes < 1024L * 1024L * 1024L -> formatOneDecimal(bytes / (1024.0 * 1024.0)) + " MB"
    else -> formatOneDecimal(bytes / (1024.0 * 1024.0 * 1024.0)) + " GB"
}

private fun formatOneDecimal(value: Double): String =
    String.format(Locale.ROOT, "%.1f", value)