package com.shoppi.feature.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiConfirmDialog
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiListItem
import com.shoppi.designsystem.components.ShoppiPasswordField
import com.shoppi.designsystem.components.ShoppiSearchField
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.feature.settings.AddUserField
import com.shoppi.feature.settings.ResetPasswordDraft
import com.shoppi.feature.settings.RoleChangeDraft
import com.shoppi.feature.settings.SettingsEvent
import com.shoppi.feature.settings.SettingsPendingConfirm
import com.shoppi.feature.settings.SettingsUiState
import com.shoppi.feature.settings.SettingsUser
import com.shoppi.model.auth.Role
import com.shoppi.model.auth.shellDisplayLabel

/**
 * Users section (web UserManagement/UserList/UserDialogs parity, native
 * Material 3 presentation): search over name/username/email/role, user
 * rows, Add Store User sheet, and confirm-gated per-user actions. Role
 * change, activate/deactivate, and reset password are recorded
 * Android-only supersets (audit D1); Google/placeholder/"Primary Owner"
 * web artifacts are deferred (audit D3).
 */
@Composable
fun UsersSection(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ShoppiCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Store Team & Roles (${state.users.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Manage your store's authenticated team members. " +
                            "Each user signs in using their real email or username.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ShoppiSearchField(
                        value = state.usersSearchQuery,
                        onValueChange = { onEvent(SettingsEvent.UsersSearchChanged(it)) },
                        placeholder = "Search by name, username, email, or role...",
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("usersSearchField"),
                    )
                    ShoppiButton(
                        text = "Add Store User",
                        onClick = { onEvent(SettingsEvent.AddUserOpened) },
                        leadingIcon = ShoppiIcons.Add,
                        modifier = Modifier
                            .align(Alignment.End)
                            .testTag("addUserButton"),
                    )
                }

                val message = state.usersMessage
                if (message != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("usersMessage"),
                        )
                        ShoppiTextButton(
                            text = "Dismiss",
                            onClick = { onEvent(SettingsEvent.UsersMessageConsumed) },
                        )
                    }
                }

                if (state.visibleUsers.isEmpty()) {
                    Text(
                        text = "No users found.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .testTag("usersEmpty"),
                    )
                } else {
                    state.visibleUsers.forEachIndexed { index, user ->
                        if (index > 0) {
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        }
                        UserRow(user = user, busy = state.usersBusy, onEvent = onEvent)
                    }
                }
            }
        }
    }

    if (state.showAddUser) {
        AddUserSheet(state = state, onEvent = onEvent)
    }

    val roleDraft = state.roleChangeDraft
    if (roleDraft != null) {
        RoleChangeSheet(draft = roleDraft, busy = state.usersBusy, onEvent = onEvent)
    }

    val resetDraft = state.resetPasswordDraft
    if (resetDraft != null) {
        ResetPasswordSheet(
            draft = resetDraft,
            busy = state.usersBusy,
            onEvent = onEvent,
        )
    }

    UsersConfirmDialog(pending = state.usersSystemPendingConfirm, onEvent = onEvent)
}

@Composable
private fun UserRow(
    user: SettingsUser,
    busy: Boolean,
    onEvent: (SettingsEvent) -> Unit,
) {
    var menuExpanded by remember(user.id) { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        ShoppiListItem(
            title = user.displayName,
            supportingText = "@${user.username} · ${user.email}",
            trailingText = user.role.shellDisplayLabel(),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("userRow-${user.username}"),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!user.isActive) {
                ShoppiBadge(text = "Inactive", tone = ShoppiBadgeTone.Warning)
            }
            if (user.isSelf) {
                ShoppiBadge(text = "You", tone = ShoppiBadgeTone.Neutral)
            }
            Text(
                text = permissionsSummary(user.role),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Box {
                ShoppiIconButton(
                    icon = ShoppiIcons.MoreVert,
                    contentDescription = "More actions for @${user.username}",
                    onClick = { menuExpanded = true },
                    enabled = !busy,
                )
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    if (!user.isSelf) {
                        DropdownMenuItem(
                            text = { Text(text = "Change role") },
                            onClick = {
                                menuExpanded = false
                                onEvent(SettingsEvent.RoleChangeRequested(user.id))
                            },
                            enabled = !busy,
                        )
                        DropdownMenuItem(
                            text = { Text(text = if (user.isActive) "Deactivate" else "Activate") },
                            onClick = {
                                menuExpanded = false
                                onEvent(
                                    SettingsEvent.SetActiveRequested(user.id, !user.isActive),
                                )
                            },
                            enabled = !busy,
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(text = "Reset password") },
                        onClick = {
                            menuExpanded = false
                            onEvent(SettingsEvent.ResetPasswordRequested(user.id))
                        },
                        enabled = !busy,
                    )
                    if (!user.isSelf) {
                        DropdownMenuItem(
                            text = { Text(text = "Remove user") },
                            onClick = {
                                menuExpanded = false
                                onEvent(SettingsEvent.DeleteUserRequested(user.id))
                            },
                            enabled = !busy,
                        )
                    }
                }
            }
        }
    }
}

/** Verbatim web permissions summary (UserList.tsx desktop table). */
private fun permissionsSummary(role: Role): String = when (role) {
    Role.ADMIN ->
        "Full Store Access (Invoicing, Catalog, Daybook, Settings, Tally Import)"

    Role.INVENTOR ->
        "Invoicing + Stock Additions (Settings & Import Locked)"
}

@Composable
private fun AddUserSheet(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
) {
    val form = state.addUserForm
    val errors = state.addUserFieldErrors
    ShoppiAdaptiveSheet(onDismiss = { onEvent(SettingsEvent.AddUserClosed) }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Add New Store User",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Create an account for your staff or co-admin. " +
                        "A real email address is required for authentication and recovery.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val addError = state.addUserError
            if (addError != null) {
                Text(
                    text = addError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("addUserError"),
                )
            }

            ShoppiTextField(
                value = form.displayName,
                onValueChange = {
                    onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.DISPLAY_NAME, it))
                },
                label = "Full Name *",
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("addUserNameField"),
                isError = errors["displayName"] != null,
                supportingText = errors["displayName"],
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                placeholder = "e.g. Rahul Sharma",
            )
            ShoppiTextField(
                value = form.username,
                onValueChange = {
                    onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.USERNAME, it))
                },
                label = "Username *",
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("addUserUsernameField"),
                isError = errors["username"] != null,
                supportingText = errors["username"],
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                placeholder = "e.g. rahul_inventor",
            )
            ShoppiTextField(
                value = form.email,
                onValueChange = {
                    onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.EMAIL, it))
                },
                label = "Email Address *",
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("addUserEmailField"),
                isError = errors["email"] != null,
                supportingText = errors["email"],
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Next,
                ),
                placeholder = "e.g. rahul@gmail.com",
            )
            ShoppiPasswordField(
                value = form.password,
                onValueChange = {
                    onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.PASSWORD, it))
                },
                label = "Password *",
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("addUserPasswordField"),
                isError = errors["password"] != null,
                supportingText = errors["password"],
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                placeholder = "Enter a secure password",
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ShoppiDropdownField(
                    value = form.role,
                    onSelect = { onEvent(SettingsEvent.AddUserRoleSelected(it)) },
                    options = listOf(Role.INVENTOR, Role.ADMIN),
                    optionLabel = { it.shellDisplayLabel() },
                    label = "Role & Permissions *",
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("addUserRoleField"),
                )
                RoleDescription(role = form.role)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ShoppiTextButton(
                    text = "Cancel",
                    onClick = { onEvent(SettingsEvent.AddUserClosed) },
                    modifier = Modifier.testTag("addUserCancelButton"),
                )
                ShoppiButton(
                    text = if (state.usersBusy) "Creating..." else "Create User",
                    onClick = { onEvent(SettingsEvent.AddUserSubmitted) },
                    enabled = !state.usersBusy,
                    modifier = Modifier.testTag("addUserSubmitButton"),
                )
            }
        }
    }
}

@Composable
private fun RoleChangeSheet(
    draft: RoleChangeDraft,
    busy: Boolean,
    onEvent: (SettingsEvent) -> Unit,
) {
    ShoppiAdaptiveSheet(onDismiss = { onEvent(SettingsEvent.RoleChangeClosed) }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Change role for @${draft.username}",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "${draft.displayName} is currently a " +
                        draft.currentRole.shellDisplayLabel() + ".",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ShoppiDropdownField(
                    value = draft.selectedRole,
                    onSelect = { onEvent(SettingsEvent.RoleChangeRoleSelected(it)) },
                    options = listOf(Role.INVENTOR, Role.ADMIN),
                    optionLabel = { it.shellDisplayLabel() },
                    label = "Role & Permissions *",
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("roleChangeRoleField"),
                )
                RoleDescription(role = draft.selectedRole)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ShoppiTextButton(
                    text = "Cancel",
                    onClick = { onEvent(SettingsEvent.RoleChangeClosed) },
                    modifier = Modifier.testTag("roleChangeCancelButton"),
                )
                ShoppiButton(
                    text = "Change role",
                    onClick = { onEvent(SettingsEvent.RoleChangeSaveRequested) },
                    enabled = !busy && draft.selectedRole != draft.currentRole,
                    modifier = Modifier.testTag("roleChangeSaveButton"),
                )
            }
        }
    }
}

@Composable
private fun ResetPasswordSheet(
    draft: ResetPasswordDraft,
    busy: Boolean,
    onEvent: (SettingsEvent) -> Unit,
) {
    ShoppiAdaptiveSheet(onDismiss = { onEvent(SettingsEvent.ResetPasswordClosed) }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Reset Password for @${draft.username}",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "The user will use this new password to sign in. " +
                        "Resetting also unlocks the account if it was locked.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ShoppiPasswordField(
                value = draft.password,
                onValueChange = { onEvent(SettingsEvent.ResetPasswordFieldChanged(it)) },
                label = "New password *",
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("resetPasswordField"),
                isError = draft.error != null,
                supportingText = draft.error,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                placeholder = "Enter a secure password",
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ShoppiTextButton(
                    text = "Cancel",
                    onClick = { onEvent(SettingsEvent.ResetPasswordClosed) },
                    modifier = Modifier.testTag("resetPasswordCancelButton"),
                )
                ShoppiButton(
                    text = "Reset password",
                    onClick = { onEvent(SettingsEvent.ResetPasswordSubmitted) },
                    enabled = !busy,
                    modifier = Modifier.testTag("resetPasswordSubmitButton"),
                )
            }
        }
    }
}

/** Verbatim web role option copy (UserDialogs.tsx select items). */
@Composable
private fun RoleDescription(role: Role) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = when (role) {
                Role.ADMIN -> "Store Admin (Full Control)"
                Role.INVENTOR -> "Inventor (Recommended for Staff)"
            },
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = when (role) {
                Role.ADMIN ->
                    "Full access to Settings, User Management, Tally Import, and All Records."

                Role.INVENTOR ->
                    "Can make invoices, add products. Cannot touch Settings or Tally Import."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun UsersConfirmDialog(
    pending: SettingsPendingConfirm?,
    onEvent: (SettingsEvent) -> Unit,
) {
    val confirm: () -> Unit = { onEvent(SettingsEvent.ConfirmPendingConfirmed) }
    val dismiss: () -> Unit = { onEvent(SettingsEvent.ConfirmPendingDismissed) }
    when (pending) {
        is SettingsPendingConfirm.DeleteUser -> ShoppiConfirmDialog(
            title = "Remove User @${pending.username}?",
            message = "Are you sure you want to remove ${pending.displayName}? " +
                "They will no longer be able to log in to Shoppi on this device. " +
                "This removes the user from this device only; " +
                "it does not delete their store records.",
            confirmText = "Yes, Remove User",
            onConfirm = confirm,
            onDismiss = dismiss,
            modifier = Modifier.testTag("deleteUserConfirmDialog"),
            destructive = true,
        )

        is SettingsPendingConfirm.SetActive -> if (pending.active) {
            ShoppiConfirmDialog(
                title = "Activate @${pending.username}?",
                message = "Are you sure you want to activate ${pending.displayName}? " +
                    "They will be able to sign in again with their existing password.",
                confirmText = "Activate",
                onConfirm = confirm,
                onDismiss = dismiss,
                modifier = Modifier.testTag("activateUserConfirmDialog"),
            )
        } else {
            ShoppiConfirmDialog(
                title = "Deactivate @${pending.username}?",
                message = "Are you sure you want to deactivate ${pending.displayName}? " +
                    "They cannot sign in while inactive. " +
                    "Their store records are not deleted.",
                confirmText = "Deactivate",
                onConfirm = confirm,
                onDismiss = dismiss,
                modifier = Modifier.testTag("deactivateUserConfirmDialog"),
                destructive = true,
            )
        }

        is SettingsPendingConfirm.RoleChange -> ShoppiConfirmDialog(
            title = "Change role for @${pending.username}?",
            message = if (pending.newRole == Role.ADMIN) {
                "${pending.displayName} will become a Store Admin with full access " +
                    "to Settings, user management, and all records."
            } else {
                "${pending.displayName} will become an Inventor and will lose access " +
                    "to Settings and user management."
            },
            confirmText = "Change role",
            onConfirm = confirm,
            onDismiss = dismiss,
            modifier = Modifier.testTag("roleChangeConfirmDialog"),
            destructive = pending.newRole == Role.INVENTOR,
        )

        SettingsPendingConfirm.SignOut,
        null,
        -> Unit
    }
}
