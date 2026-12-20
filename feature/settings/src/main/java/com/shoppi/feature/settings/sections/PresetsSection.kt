package com.shoppi.feature.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shoppi.data.catalog.PresetFieldCodec
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiConfirmDialog
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiSwitchRow
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.feature.settings.PresetGroupUiState
import com.shoppi.feature.settings.PresetLibraryState
import com.shoppi.feature.settings.SettingsEvent
import com.shoppi.feature.settings.SettingsUiState
import com.shoppi.model.auth.Role

/**
 * Presets section (web PresetsSettings.tsx + PresetGroupSection.tsx +
 * usePresetSettings.ts): heading and subtitle mirror the web copy;
 * disabling a preset asks for confirmation with the web title,
 * description, and confirm label verbatim (usePresetSettings.ts:63-67)
 * before anything persists, while enabling persists immediately.
 *
 * Enabled state is key membership in company_presets (M8 Task 3):
 * checked = key in state.presetEnabledKeys. Per-group counts ("X/Y
 * presets on", PresetGroupSection.tsx:97) come from the registry group
 * items — no fake item counts are shown; the web per-preset item-count
 * column (PresetGroupSection.tsx:49-51) is not rendered in this task.
 *
 * Custom presets block (M8 Task 12; web CustomPresetSection.tsx):
 * active customs carry an admin-only Edit entry into the catalog
 * custom-preset editor's EDIT mode (the editor itself is hosted by
 * the app shell; this feature does not depend on :feature:catalog),
 * archived customs carry Restore with the web toast copy handled at
 * the host. Item counts from the web rows are not shown: settings
 * has no per-preset count seam, so rows show the field count only.
 *
 * Group toggle mirrors the web header (PresetGroupSection.tsx:82-121):
 * the switch is checked only when every preset in the group is enabled
 * (a mixed group renders OFF — no indeterminate state), a "Disable group"
 * button appears while any preset is on, and toggling off asks for
 * confirmation with the verbatim toggleGroup copy
 * (usePresetSettings.ts:91-93) before every key persists disabled.
 */
@Composable
fun PresetsSection(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    onCreateCustomPreset: () -> Unit = {},
    onEditCustomPreset: (CompanyCustomPresetEntity) -> Unit = {},
    onRestoreCustomPreset: (CompanyCustomPresetEntity) -> Unit = {},
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Presets",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "What you sell and how items are classified.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Disabling a preset only hides it from Add Item and the homepage. " +
                    "Nothing is deleted, and items keep their preset.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        val presetError = state.presetError
        if (presetError != null) {
            Text(
                text = presetError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("presetErrorText"),
            )
        }

        when (val libraryState = state.presetLibraryState) {
            PresetLibraryState.Loading -> {
                ShoppiLoadingState(
                    message = "Loading presets…",
                    modifier = Modifier.testTag("presetLibraryLoading"),
                )
            }

            is PresetLibraryState.Error -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Presets could not be loaded. ${libraryState.message}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("presetLibraryError"),
                    )
                    ShoppiButton(
                        text = "Retry",
                        onClick = { onEvent(SettingsEvent.PresetLibraryRetryPressed) },
                        modifier = Modifier.testTag("presetRetryButton"),
                    )
                }
            }

            PresetLibraryState.Loaded -> {
                if (state.presetGroups.isEmpty()) {
                    Text(
                        text = "No presets available.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("presetLibraryEmpty"),
                    )
                } else {
                    state.presetGroups.forEach { groupState ->
                        PresetGroupBlock(
                            groupState = groupState,
                            state = state,
                            onEvent = onEvent,
                        )
                    }
                }
                CustomPresetsBlock(
                    state = state,
                    onCreateCustomPreset = onCreateCustomPreset,
                    onEditCustomPreset = onEditCustomPreset,
                    onRestoreCustomPreset = onRestoreCustomPreset,
                )
            }
        }
    }

    val pendingGroupDisable = state.presetPendingGroupDisable
    val pendingDisable = state.presetPendingDisable
    if (pendingGroupDisable != null) {
        val onCount = pendingGroupDisable.items.count { it.key in state.presetEnabledKeys }
        ShoppiConfirmDialog(
            title = "Disable all ${pendingGroupDisable.group.label} presets?",
            message = "${onCount} of ${pendingGroupDisable.items.size} presets in this group " +
                "are on. Items keep their presets; these presets will no longer appear in " +
                "Add Item or on the homepage.",
            confirmText = "Disable group",
            onConfirm = { onEvent(SettingsEvent.PresetGroupDisableConfirmed) },
            onDismiss = { onEvent(SettingsEvent.PresetGroupDisableDismissed) },
        )
    } else if (pendingDisable != null) {
        ShoppiConfirmDialog(
            title = "Disable ${pendingDisable.label}?",
            message = "Items keep this preset; it will no longer appear in Add Item or on " +
                "the homepage. Nothing is deleted.",
            confirmText = "Disable preset",
            onConfirm = { onEvent(SettingsEvent.PresetDisableConfirmed) },
            onDismiss = { onEvent(SettingsEvent.PresetDisableDismissed) },
        )
    }
}

@Composable
private fun PresetGroupBlock(
    groupState: PresetGroupUiState,
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
) {
    // Web header semantics (PresetGroupSection.tsx:82-84): the group switch
    // is checked only when ALL presets in the group are enabled; a mixed
    // group renders OFF. There is no indeterminate treatment on the web.
    val enabledCount = groupState.items.count { it.key in state.presetEnabledKeys }
    val allEnabled = groupState.items.isNotEmpty() && enabledCount == groupState.items.size
    ShoppiCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("presetGroup_${groupState.group.key}"),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = groupState.group.label,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${enabledCount}/${groupState.items.size} presets on",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (enabledCount > 0) {
                    ShoppiTextButton(
                        text = "Disable group",
                        onClick = {
                            onEvent(
                                SettingsEvent.PresetGroupToggleRequested(
                                    groupState,
                                    enabled = false,
                                ),
                            )
                        },
                        modifier = Modifier.testTag("presetGroupDisable_${groupState.group.key}"),
                        enabled = !state.presetBusy,
                    )
                }
                Switch(
                    checked = allEnabled,
                    onCheckedChange = { enabled ->
                        onEvent(SettingsEvent.PresetGroupToggleRequested(groupState, enabled))
                    },
                    modifier = Modifier
                        .testTag("presetGroupSwitch_${groupState.group.key}")
                        .semantics {
                            contentDescription =
                                "${if (allEnabled) "Disable" else "Enable"} all " +
                                    "${groupState.group.label} presets"
                        },
                    enabled = !state.presetBusy,
                )
            }
            HorizontalDivider()
            groupState.items.forEachIndexed { index, item ->
                if (index > 0) {
                    HorizontalDivider()
                }
                ShoppiSwitchRow(
                    text = item.label,
                    checked = item.key in state.presetEnabledKeys,
                    onCheckedChange = { enabled ->
                        onEvent(SettingsEvent.PresetToggleRequested(item, enabled))
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("presetSwitch_${item.key}"),
                    enabled = !state.presetBusy,
                )
            }
        }
    }
}
/**
 * Custom presets block (web CustomPresetSection.tsx): heading and
 * subtitle verbatim, active rows with a "Custom" badge and field
 * count, archived rows under an "Archived" heading with the web
 * explanatory note. Edit/Restore/Create are admin-only (web
 * canManage = isAdmin; settings content only renders for admins,
 * and the callbacks are the app shell's editor host).
 */
@Composable
private fun CustomPresetsBlock(
    state: SettingsUiState,
    onCreateCustomPreset: () -> Unit,
    onEditCustomPreset: (CompanyCustomPresetEntity) -> Unit,
    onRestoreCustomPreset: (CompanyCustomPresetEntity) -> Unit,
) {
    val isAdmin = state.currentUserRole == Role.ADMIN
    val active = state.customPresets.filter { it.isActive }
    val archived = state.customPresets.filter { !it.isActive }
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.testTag("customPresetsSection"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Custom presets",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Your own presets, including ones cloned from the library.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (isAdmin) {
                ShoppiButton(
                    text = "Create custom preset",
                    onClick = onCreateCustomPreset,
                    modifier = Modifier.testTag("createCustomPresetButton"),
                )
            }
        }
        if (active.isEmpty()) {
            Text(
                text = "No custom presets yet. Create one, or clone a library preset and adjust it.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("customPresetsEmpty"),
            )
        } else {
            ShoppiCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    active.forEachIndexed { index, custom ->
                        if (index > 0) {
                            HorizontalDivider()
                        }
                        CustomPresetRow(
                            custom = custom,
                            archived = false,
                            isAdmin = isAdmin,
                            onEdit = onEditCustomPreset,
                            onRestore = onRestoreCustomPreset,
                        )
                    }
                }
            }
        }
        if (archived.isNotEmpty()) {
            Text(
                text = "Archived",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ShoppiCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    archived.forEachIndexed { index, custom ->
                        if (index > 0) {
                            HorizontalDivider()
                        }
                        CustomPresetRow(
                            custom = custom,
                            archived = true,
                            isAdmin = isAdmin,
                            onEdit = onEditCustomPreset,
                            onRestore = onRestoreCustomPreset,
                        )
                    }
                }
            }
            Text(
                text = "Archived presets are hidden from Add Item. Items that already use one keep their fields and still open normally.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CustomPresetRow(
    custom: CompanyCustomPresetEntity,
    archived: Boolean,
    isAdmin: Boolean,
    onEdit: (CompanyCustomPresetEntity) -> Unit,
    onRestore: (CompanyCustomPresetEntity) -> Unit,
) {
    // Field count only (web also shows the item count; settings has
    // no per-preset count seam - see the PresetsSection KDoc).
    val fieldCount = runCatching { PresetFieldCodec.decode(custom.fieldsJson).size }
        .getOrDefault(0)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = custom.label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = if (archived) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
                ShoppiBadge(
                    text = if (archived) "Custom (archived)" else "Custom",
                    tone = ShoppiBadgeTone.Neutral,
                )
            }
            Text(
                text = fieldCount.toString() + " field" + if (fieldCount == 1) "" else "s",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (isAdmin) {
            if (archived) {
                ShoppiTextButton(
                    text = "Restore",
                    onClick = { onRestore(custom) },
                    modifier = Modifier
                        .testTag("restoreCustomPreset_" + custom.key)
                        .semantics { contentDescription = "Restore " + custom.label },
                )
            } else {
                ShoppiTextButton(
                    text = "Edit",
                    onClick = { onEdit(custom) },
                    modifier = Modifier
                        .testTag("editCustomPreset_" + custom.key)
                        .semantics { contentDescription = "Edit " + custom.label },
                )
            }
        }
    }
}
