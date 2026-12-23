package com.shoppi.feature.settings

import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.data.backup.VerifiedBackup
import com.shoppi.data.cloud.sync.SyncConflictKind
import com.shoppi.data.cloud.sync.SyncReportRow
import com.shoppi.data.cloud.sync.classifySyncConflict
import java.io.File
import com.shoppi.data.settings.CategoryWithCount
import com.shoppi.data.settings.PresetGroupSpine
import com.shoppi.data.settings.PresetSpineItem
import com.shoppi.data.settings.ShopOwnerInput
import com.shoppi.model.auth.Role
import com.shoppi.model.auth.shellDisplayLabel
import com.shoppi.model.gst.IndianState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Settings tabs in web order (src/routes/app.settings.tsx:85-92) minus the
 * retired WhatsApp tab: shop-owner, categories, reorder-defaults, users,
 * system, presets. Labels mirror the web tab triggers verbatim. Unknown
 * `?tab=` values (including "whatsapp") fall back to [ShopOwner], mirroring
 * web `resolveSettingsTab` (app.settings.tsx:41-43).
 */
enum class SettingsTab(val label: String) {
    ShopOwner("Shop Owner Info"),
    Categories("Categories"),
    ReorderDefaults("Reorder Defaults"),
    Users("Users"),
    System("System"),
    Presets("Presets"),
}

/**
 * Mirrors web `resolveSettingsTab` (src/routes/app.settings.tsx): the
 * valid `?tab=` values resolve to their tab; the retired "whatsapp"
 * tab, unknown values, and a missing value all fall back to
 * [SettingsTab.ShopOwner].
 */
fun resolveSettingsTab(value: String?): SettingsTab = when (value) {
    "shop-owner" -> SettingsTab.ShopOwner
    "categories" -> SettingsTab.Categories
    "reorder-defaults" -> SettingsTab.ReorderDefaults
    "users" -> SettingsTab.Users
    "system" -> SettingsTab.System
    "presets" -> SettingsTab.Presets
    else -> SettingsTab.ShopOwner
}

/**
 * Access gate outcome. [Restricted] mirrors the web access-restricted page
 * (app.settings.tsx:56-74): no company data is loaded for a non-admin.
 * [NoCompany] is the honest empty outcome when the admin has no live
 * company row to edit. [Loading] covers the brief window before the
 * session/role seams resolve.
 */
enum class SettingsAccess {
    Loading,
    Ready,
    Restricted,
    NoCompany,
}

/** Save lifecycle for the shop-owner form. */
sealed interface SettingsSaveState {
    data object Idle : SettingsSaveState
    data object Saving : SettingsSaveState
    data object Saved : SettingsSaveState
    data class Error(val message: String) : SettingsSaveState
}

/**
 * Read-only cloud link snapshot (M22 Task 7). The ViewModel seam is fed by
 * :app from the encrypted session row (presence), the SDK current-user email
 * (display only) and the suspended/archived flag mirrored into sync_state by
 * the import. No cloud password or token ever reaches UI state.
 */
data class CloudLinkSnapshot(
    val configured: Boolean = false,
    val linked: Boolean = false,
    val status: String? = null,
    val email: String? = null,
)

/**
 * Settings System-section cloud block. [configured] is the only visibility
 * gate (unconfigured builds hide the block entirely); the admin gate is the
 * ViewModel's role resolution, so an inventor never receives a visible block.
 */
data class SettingsCloudState(
    val configured: Boolean = false,
    val linked: Boolean = false,
    val companyName: String = "",
    val email: String? = null,
    val suspended: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
) {
    val visible: Boolean get() = configured
}

/** Every editable shop-owner field, keyed to a [ShopOwnerInput] property. */
enum class ShopOwnerField {
    NAME,
    GSTIN,
    PHONE,
    EMAIL,
    ADDRESS_LINE_1,
    ADDRESS_LINE_2,
    CITY,
    STATE,
    STATE_CODE,
    PINCODE,
    INVOICE_PREFIX,
    BANK_NAME,
    BANK_ACCOUNT_HOLDER,
    BANK_ACCOUNT_NUMBER,
    BANK_BRANCH,
    BANK_IFSC,
}

/**
 * Settings screen state. [company] is the editable form model seeded from
 * the FULL observed company row (bank fields included) so the single
 * whole-row repository save can never blank fields this screen does not
 * own. [fieldErrors] keys mirror the web validation map (name/gstin/
 * phone/email/pincode/invoicePrefix).
 */
data class SettingsUiState(
    val access: SettingsAccess = SettingsAccess.Loading,
    val currentUserRole: Role? = null,
    val activeTab: SettingsTab = SettingsTab.ShopOwner,
    val company: ShopOwnerInput? = null,
    val fieldErrors: Map<String, String> = emptyMap(),
    val saveState: SettingsSaveState = SettingsSaveState.Idle,
    // region ReorderPresets (Task 5)
    val companyShopType: String? = null,
    val reorderPointText: String = "",
    val leadTimeDaysText: String = "",
    val safetyMultiplierText: String = "",
    val orderQuantityText: String = "",
    val reorderErrors: Map<String, String> = emptyMap(),
    val reorderSaveState: SettingsSaveState = SettingsSaveState.Idle,
    val reorderFeedback: String? = null,
    val presetLibraryState: PresetLibraryState = PresetLibraryState.Loading,
    val presetGroups: List<PresetGroupUiState> = emptyList(),
    /** Enabled system preset keys (company_presets rows); truth since M8. */
    val presetEnabledKeys: Set<String> = emptySet(),
    val presetPendingDisable: PresetSpineItem? = null,
    val presetPendingGroupDisable: PresetGroupUiState? = null,
    val presetError: String? = null,
    val presetBusy: Boolean = false,
    /**
     * Company custom presets, active and archived (M8 Task 12):
     * feeds the Custom presets block of the Presets section, whose
     * Edit entry is the production caller for the catalog
     * custom-preset editor's edit mode (web PresetsSettings +
     * CustomPresetSection parity).
     */
    val customPresets: List<CompanyCustomPresetEntity> = emptyList(),
    // endregion ReorderPresets (Task 5)
    // region Categories (Task 4)
    val categories: List<CategoryWithCount> = emptyList(),
    val categoryEditor: CategoryEditorState? = null,
    val categoryDeleteTarget: CategoryWithCount? = null,
    /** Repository failure message for the open delete confirm; keeps it open. */
    val categoryDeleteError: String? = null,
    // endregion
    // region UsersSystem (Task 6)
    val users: List<SettingsUser> = emptyList(),
    val visibleUsers: List<SettingsUser> = emptyList(),
    val usersSearchQuery: String = "",
    val usersBusy: Boolean = false,
    val usersMessage: String? = null,
    val addUserForm: AddUserFormState = AddUserFormState(),
    val addUserFieldErrors: Map<String, String> = emptyMap(),
    val addUserError: String? = null,
    val showAddUser: Boolean = false,
    val usersSystemPendingConfirm: SettingsPendingConfirm? = null,
    val roleChangeDraft: RoleChangeDraft? = null,
    val resetPasswordDraft: ResetPasswordDraft? = null,
    val appVersionName: String = "",
    val storageSizeBytes: Long? = null,
    val signOutRequested: Boolean = false,
    // endregion UsersSystem (Task 6)
    // region BackupRestore (M20 T5)
    val backupState: BackupUiState = BackupUiState.Idle,
    // endregion BackupRestore (M20 T5)
    // region ShoppiCloud (M22 T7)
    val cloud: SettingsCloudState = SettingsCloudState(),
    /** One-shot: the host opens the Settings-replace cloud flow then consumes. */
    val cloudSignInRequested: Boolean = false,
    // endregion ShoppiCloud (M22 T7)
    // region SyncStatus (M23 T9)
    val sync: SettingsSyncState = SettingsSyncState(),
    // endregion SyncStatus (M23 T9)
)

// region SyncStatus (M23 T9)
/**
 * Settings sync status/report slice. Every field is derived from the
 * :core:data read model by the ViewModel; no row carries cloud credentials.
 */
data class SettingsSyncState(
    val linkedCompanyName: String? = null,
    val lastSyncedLabel: String = "Not synced yet",
    val lastAttemptLabel: String? = null,
    val lastResultLabel: String? = null,
    val pendingCount: Int = 0,
    val conflictCount: Int = 0,
    val suspended: Boolean = false,
    val busy: Boolean = false,
    val reportOpen: Boolean = false,
    val report: List<SyncReportRow> = emptyList(),
    val pendingConfirm: SyncPendingConfirm? = null,
    /** True when the status provider last failed; loaded gates honest fallback. */
    val statusLoaded: Boolean = false,
    val statusError: Boolean = false,
)

data class SyncPendingConfirm(
    val opId: String,
    val kind: SyncPendingConfirmKind,
    val retry: Boolean = false,
)

enum class SyncPendingConfirmKind { DISCARD, USE_CLOUD }

/** Row actions are derived from the verbatim server message (no merge UI v1). */
enum class SyncRowAction { RETRY, DISCARD, RENUMBER, USE_CLOUD }

fun syncRowActions(row: SyncReportRow): List<SyncRowAction> =
    when (classifySyncConflict(row.message)) {
        SyncConflictKind.FINGERPRINT -> listOf(SyncRowAction.RETRY, SyncRowAction.DISCARD)
        // Spec 6.6: invoices are immutable after push - delete and recreate.
        SyncConflictKind.POST_PUSH_EDIT -> listOf(SyncRowAction.DISCARD)
        SyncConflictKind.INVOICE_NUMBER -> listOf(
            SyncRowAction.RENUMBER, SyncRowAction.RETRY, SyncRowAction.DISCARD,
        )
        // Accepting the cloud copy already supersedes retry/discard semantics.
        SyncConflictKind.VERSION -> listOf(SyncRowAction.USE_CLOUD)
        SyncConflictKind.OTHER -> listOf(SyncRowAction.RETRY, SyncRowAction.DISCARD)
    }

/** Same device-zone date convention as the settings backup block. */
internal fun syncTimeLabel(epochMillis: Long): String =
    Instant.ofEpochMilli(epochMillis)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT))

internal const val SYNC_STATUS_ERROR_MESSAGE = "Couldn't check sync status"

/** Engine result codes -> honest user copy (pinned by SettingsViewModelSyncTest). */
internal fun syncResultCopy(raw: String?): String? = when (raw) {
    "OK" -> "Last sync finished"
    "RUNNING" -> "Sync started"
    "PUSH_FAILED" -> "Couldn't upload all changes — will retry"
    "PARTIAL" -> "Some changes still need to sync"
    "TIMEOUT", "SYNC_ERROR" -> "Sync interrupted — will retry"
    "PULL_FAILED" -> "Couldn't download the latest changes — will retry"
    "REPAIR_INCOMPLETE" -> "Full check incomplete — will retry"
    "COVERAGE_ERROR", "PULL_ERROR" ->
        "Sync paused by a problem on this tablet — will retry"
    else -> null
}
// endregion SyncStatus (M23 T9)
// region BackupRestore (M20 T5)

/** Pinned backup copy (spec 5.6 + Task 5 brief). */
internal const val BACKUP_EXPORT_SUCCESS_MESSAGE = "Backup exported"
internal const val BACKUP_EXPORT_FAILURE_MESSAGE = "Could not export the backup. Please try again."
internal const val BACKUP_RESTORE_FAILURE_MESSAGE =
    "Could not restore the backup. Your current data is unchanged."

/** C7: honest offline-revoke notice; the local unlink still happened. */
internal const val CLOUD_OFFLINE_SIGNOUT_NOTICE =
    "Signed out of cloud on this tablet. The cloud server could not be reached " +
        "to revoke its session."

/**
 * Backup & Restore state machine (M20 design 5.2/5.3): export
 * passphrase -> exporting -> ready-for-SAF -> exported message;
 * restore pick -> passphrase -> confirm -> working -> restart.
 * [RestoreConfirm.passphrase] lives only in memory for phase 2.
 */
sealed interface BackupUiState {
    data object Idle : BackupUiState

    data class ExportPassphrase(val error: String?) : BackupUiState

    data object Exporting : BackupUiState

    data class ExportReady(
        val file: File,
        val suggestedName: String,
        val authorize: suspend () -> Unit = { error("Missing export authority") },
    ) : BackupUiState

    data class RestorePassphrase(val file: File, val error: String?) : BackupUiState

    data class RestoreConfirm(
        val verified: VerifiedBackup,
        val passphrase: String,
        val replaceWarning: Boolean,
    ) : BackupUiState

    data object Working : BackupUiState

    data class Message(val text: String) : BackupUiState
}

// endregion BackupRestore (M20 T5)

/**
 * Categories editor sheet state (Task 4): non-null while the adaptive-sheet
 * editor is open. [editingCategoryId] null means add mode; otherwise the
 * tapped category is being renamed. [error] carries the repository result
 * message verbatim (web "Name is required" / "Category already exists").
 */
data class CategoryEditorState(
    val editingCategoryId: String? = null,
    val draftName: String = "",
    val error: String? = null,
    val saving: Boolean = false,
)

// region ReorderPresets (Task 5)

/** Every editable reorder-defaults field, keyed to a web ReorderDefaults property. */
enum class ReorderField {
    REORDER_POINT,
    LEAD_TIME_DAYS,
    SAFETY_MULTIPLIER,
    ORDER_QUANTITY,
}

/** Preset library load lifecycle; Error carries the loader failure message. */
sealed interface PresetLibraryState {
    data object Loading : PresetLibraryState
    data object Loaded : PresetLibraryState
    data class Error(val message: String) : PresetLibraryState
}

/** One ordered preset group with its spine items, for the Presets section. */
data class PresetGroupUiState(
    val group: PresetGroupSpine,
    val items: List<PresetSpineItem>,
)

// endregion ReorderPresets (Task 5)

sealed interface SettingsEvent {
    data class TabSelected(val tab: SettingsTab) : SettingsEvent

    data class FieldChanged(val field: ShopOwnerField, val value: String) : SettingsEvent

    /** Canonical state selection: sets both the state name and its code. */
    data class StateSelected(val state: IndianState) : SettingsEvent

    data object SavePressed : SettingsEvent

    /** The Saved snackbar was shown; return the save state to Idle. */
    data object SaveMessageConsumed : SettingsEvent

    // region ReorderPresets (Task 5)
    data class ReorderFieldChanged(val field: ReorderField, val value: String) : SettingsEvent

    data object ReorderSavePressed : SettingsEvent

    data object ReorderResetPressed : SettingsEvent

    data object PresetLibraryRetryPressed : SettingsEvent

    data class PresetToggleRequested(
        val item: PresetSpineItem,
        val enabled: Boolean,
    ) : SettingsEvent

    data object PresetDisableConfirmed : SettingsEvent

    data object PresetDisableDismissed : SettingsEvent

    data class PresetGroupToggleRequested(
        val group: PresetGroupUiState,
        val enabled: Boolean,
    ) : SettingsEvent

    data object PresetGroupDisableConfirmed : SettingsEvent

    data object PresetGroupDisableDismissed : SettingsEvent
    // endregion ReorderPresets (Task 5)

    // region Categories (Task 4)
    data object CategoryAddPressed : SettingsEvent

    data class CategoryEditPressed(val categoryId: String) : SettingsEvent

    data class CategoryNameChanged(val value: String) : SettingsEvent

    data object CategorySavePressed : SettingsEvent

    data object CategoryEditorDismissed : SettingsEvent

    data class CategoryDeletePressed(val categoryId: String) : SettingsEvent

    data object CategoryDeleteConfirmed : SettingsEvent

    data object CategoryDeleteDismissed : SettingsEvent
    // endregion
    // region UsersSystem (Task 6)
    data class UsersSearchChanged(val query: String) : SettingsEvent

    data object UsersMessageConsumed : SettingsEvent

    data object AddUserOpened : SettingsEvent

    data object AddUserClosed : SettingsEvent

    data class AddUserFieldChanged(val field: AddUserField, val value: String) : SettingsEvent

    data class AddUserRoleSelected(val role: Role) : SettingsEvent

    data object AddUserSubmitted : SettingsEvent

    data class DeleteUserRequested(val userId: String) : SettingsEvent

    data class SetActiveRequested(val userId: String, val active: Boolean) : SettingsEvent

    data class RoleChangeRequested(val userId: String) : SettingsEvent

    data class RoleChangeRoleSelected(val role: Role) : SettingsEvent

    data object RoleChangeSaveRequested : SettingsEvent

    data object RoleChangeClosed : SettingsEvent

    data class ResetPasswordRequested(val userId: String) : SettingsEvent

    data class ResetPasswordFieldChanged(val value: String) : SettingsEvent

    data object ResetPasswordSubmitted : SettingsEvent

    data object ResetPasswordClosed : SettingsEvent

    data object ConfirmPendingConfirmed : SettingsEvent

    data object ConfirmPendingDismissed : SettingsEvent

    data object SignOutRequested : SettingsEvent

    /** The route consumed the one-shot sign-out request. */
    data object SignOutConsumed : SettingsEvent
    // endregion UsersSystem (Task 6)
    // region BackupRestore (M20 T5)
    data object BackupExportClicked : SettingsEvent

    data class BackupExportPassphraseConfirmed(
        val passphrase: String,
        val confirmation: String,
    ) : SettingsEvent

    data object BackupRestoreClicked : SettingsEvent

    data class BackupFileChosen(val file: File) : SettingsEvent

    data class BackupPassphraseConfirmed(val passphrase: String) : SettingsEvent

    data object BackupInstallConfirmed : SettingsEvent

    data object BackupDismissed : SettingsEvent

    data object BackupMessageConsumed : SettingsEvent

    // region ShoppiCloud (M22 T7)
    data object CloudSignInRequested : SettingsEvent
    data object CloudSignInConsumed : SettingsEvent
    data object CloudSignOutRequested : SettingsEvent
    // endregion ShoppiCloud (M22 T7)
    // region SyncStatus (M23 T9)
    data object SyncSectionAppeared : SettingsEvent
    data object SyncNowPressed : SettingsEvent
    data object SyncReportOpened : SettingsEvent
    data object SyncReportClosed : SettingsEvent
    data object SyncConfirmConfirmed : SettingsEvent
    data object SyncConfirmDismissed : SettingsEvent
    data class SyncConflictRetryPressed(val opId: String) : SettingsEvent
    data class SyncConflictDiscardRequested(val opId: String) : SettingsEvent
    data class SyncConflictUseCloudRequested(val opId: String) : SettingsEvent
    data class SyncConflictRenumberPressed(val opId: String) : SettingsEvent
    // endregion SyncStatus (M23 T9)

    // Screen-completion seams (builder-pinned): the SAF write/copy
    // outcomes the ViewModel cannot perform itself (plan Task 5
    // then written -> success message).
    data object BackupExportWritten : SettingsEvent

    data object BackupExportWriteFailed : SettingsEvent

    data object BackupRestoreCopyFailed : SettingsEvent
    // endregion BackupRestore (M20 T5)
}

// region UsersSystem (Task 6)

/**
 * Hash-free user row for the Users section (audit D6): mapped from the
 * repository entity at the ViewModel boundary, so password material
 * (hash/salt/params) never enters UI state.
 */
data class SettingsUser(
    val id: String,
    val displayName: String,
    val username: String,
    val email: String,
    val role: Role,
    val isActive: Boolean,
    val isSelf: Boolean,
) {
    /** Storage value ("admin"/"inventor") used by search like the web filter. */
    val roleStorageValue: String get() = role.name.lowercase(Locale.ROOT)
}

/** Add-user form fields, in web dialog order (UserDialogs.tsx). */
enum class AddUserField {
    DISPLAY_NAME,
    USERNAME,
    EMAIL,
    PASSWORD,
}

/**
 * Add-user form state. [role] defaults to Inventor, mirroring the web
 * EMPTY_FORM (`role: "inventor"`, UserManagement.tsx). The password lives
 * in UI state as a String, following the onboarding precedent, is never
 * logged or persisted, and is wiped from the CharArray copy after use.
 */
data class AddUserFormState(
    val displayName: String = "",
    val username: String = "",
    val email: String = "",
    val password: String = "",
    val role: Role = Role.INVENTOR,
)

/** Open role-change sheet (Android-only superset, audit D1). */
data class RoleChangeDraft(
    val userId: String,
    val displayName: String,
    val username: String,
    val currentRole: Role,
    val selectedRole: Role,
)

/** Open reset-password sheet (Android-only superset, audit D1). */
data class ResetPasswordDraft(
    val userId: String,
    val displayName: String,
    val username: String,
    val password: String = "",
    val error: String? = null,
)

/** Confirm-gated action awaiting the user's confirmation (audit section 4a.8). */
sealed interface SettingsPendingConfirm {
    data class DeleteUser(
        val userId: String,
        val displayName: String,
        val username: String,
    ) : SettingsPendingConfirm

    data class SetActive(
        val userId: String,
        val displayName: String,
        val username: String,
        val active: Boolean,
    ) : SettingsPendingConfirm

    data class RoleChange(
        val userId: String,
        val displayName: String,
        val username: String,
        val newRole: Role,
    ) : SettingsPendingConfirm

    data object SignOut : SettingsPendingConfirm
}

/**
 * Client-side user search (audit D7, superset of web UserManagement
 * filtering): case-insensitive contains over display name, username,
 * email, the role storage value, and the role display label
 * ("Store Admin"/"Inventor"). Web matches storage only; the label match
 * is the recorded Android addition.
 */
fun filterSettingsUsers(users: List<SettingsUser>, query: String): List<SettingsUser> {
    val needle = query.trim().lowercase(Locale.ROOT)
    if (needle.isEmpty()) return users
    return users.filter { user ->
        user.displayName.lowercase(Locale.ROOT).contains(needle) ||
            user.username.lowercase(Locale.ROOT).contains(needle) ||
            user.email.lowercase(Locale.ROOT).contains(needle) ||
            user.roleStorageValue.contains(needle) ||
            user.role.shellDisplayLabel().lowercase(Locale.ROOT).contains(needle)
    }
}

// endregion UsersSystem (Task 6)
