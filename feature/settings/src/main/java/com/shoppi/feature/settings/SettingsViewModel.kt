package com.shoppi.feature.settings

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.auth.SessionState
import com.shoppi.data.backup.BackupException
import com.shoppi.data.backup.BackupRepository
import com.shoppi.data.backup.InstallOutcome
import com.shoppi.data.backup.VerifiedBackup
import com.shoppi.data.cloud.sync.SyncReportRow
import com.shoppi.data.cloud.sync.SyncStatusSnapshot
import com.shoppi.data.settings.CategoryFailure
import com.shoppi.data.settings.CategoryRepository
import com.shoppi.data.settings.CategoryResult
import com.shoppi.data.settings.CategoryWithCount
import com.shoppi.data.settings.CompanyDetailsValidation
import com.shoppi.data.settings.CompanySettingsRepository
import com.shoppi.data.settings.PresetLibrary
import com.shoppi.data.catalog.CatalogResult
import com.shoppi.data.catalog.CompanyPresetRepository
import com.shoppi.data.catalog.CustomPresetRepository
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.data.settings.PresetSpineItem
import com.shoppi.data.settings.ReorderDefaults
import com.shoppi.data.settings.ReorderDefaultsRepository
import com.shoppi.data.settings.SettingsResult
import com.shoppi.data.settings.ShopOwnerInput
import com.shoppi.data.user.PermissionDeniedException
import com.shoppi.data.user.RolePermissions
import com.shoppi.data.user.UserDraft
import com.shoppi.data.user.UserFailure
import com.shoppi.data.user.UserMutationResult
import com.shoppi.data.user.UserRepository
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.model.auth.Permission
import com.shoppi.model.backup.BackupManifest
import com.shoppi.model.backup.backupFileName
import com.shoppi.model.backup.backupPassphraseError
import com.shoppi.model.auth.Role
import com.shoppi.model.gst.IndianState
import com.shoppi.model.gst.IndianStates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * ViewModel for the tabbed Settings screen (M7 T3 scaffold + Shop Owner).
 *
 * The public constructor takes the [CompanySettingsRepository] per the
 * onboarding/login pattern; [CompanySettingsRepository] is final and needs
 * a real encrypted database, so tests cannot substitute a fake repository.
 * The internal primary constructor therefore takes load/observe/save
 * lambdas and the public constructor delegates with repository references.
 *
 * Role guard (defense-in-depth; the shell destination gate is primary):
 * the session actor's role is loaded via [loadRole] and must hold
 * [Permission.MANAGE_SETTINGS] (admin-only in [RolePermissions], mirroring
 * web `can("access_settings")`). A null role, a locked session, or a
 * denied role yields [SettingsAccess.Restricted] and the company seams
 * ([loadCompanyId]/[observeCompany]/save) are NEVER called — the web
 * access-restricted semantics (app.settings.tsx:56-74).
 *
 * Seeding: the form is seeded from the FULL observed [CompanyEntity]
 * (every [ShopOwnerInput] field incl. bank fields), because the single
 * repository save writes the whole company row. A canonical state name
 * owns its code on seed (stale stored codes are corrected), mirroring web
 * CompanyAddressFields recovery. While the state is canonical, direct
 * state-code edits are ignored (web readOnly code field).
 *
 * Save: validated purely via [CompanyDetailsValidation] (web
 * validateCompanyDetails); on success the trimmed input is sent to the
 * repository. Field edits clear that field's error and reset a
 * Saved/Error save state (web CompanyDetailsForm update behaviour).
 */
class SettingsViewModel internal constructor(
    private val sessionManager: SessionManager,
    private val loadCompanyId: suspend () -> String?,
    private val loadRole: suspend (String) -> Role?,
    private val observeCompany: (String) -> Flow<CompanyEntity?>,
    private val saveShopOwner: suspend (String, ShopOwnerInput) -> SettingsResult,
    // region ReorderPresets (Task 5) seams; defaults keep earlier tests compiling.
    private val loadReorderDefaults: suspend () -> ReorderDefaults = { ReorderDefaults.FACTORY },
    private val saveReorderDefaults: suspend (ReorderDefaults) -> Boolean = { true },
    private val loadPresetLibrary: suspend () -> List<PresetSpineItem> = { emptyList() },
    private val ensurePresetsSeeded: suspend (String) -> CatalogResult =
        { CatalogResult.Success() },
    private val observePresetEnabledKeys: (String) -> Flow<Set<String>> = { flowOf(emptySet()) },
    private val setPresetEnabled: suspend (String, Role, String, Boolean) -> CatalogResult =
        { _, _, _, _ -> CatalogResult.Success() },
    // Custom presets seam (M8 Task 12): the Presets section's Custom
    // presets block. Default keeps earlier tests compiling; the
    // public constructor delegates to CustomPresetRepository.
    private val observeCustomPresets: (String) -> Flow<List<CompanyCustomPresetEntity>> =
        { flowOf(emptyList()) },
    // endregion ReorderPresets (Task 5)
    // region Categories (Task 4)
    private val observeCategories: (String) -> Flow<List<CategoryWithCount>> =
        { flowOf(emptyList()) },
    private val createCategory: suspend (String, String) -> CategoryResult =
        { _, _ ->
            CategoryResult.Failure(
                CategoryFailure.STORAGE,
                "Could not save category. Please try again.",
            )
        },
    private val renameCategory: suspend (String, String, String) -> CategoryResult =
        { _, _, _ ->
            CategoryResult.Failure(
                CategoryFailure.STORAGE,
                "Could not save category. Please try again.",
            )
        },
    private val deleteCategory: suspend (String, String) -> CategoryResult =
        { _, _ ->
            CategoryResult.Failure(
                CategoryFailure.STORAGE,
                "Could not delete category. Please try again.",
            )
        },
    // endregion
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
    // region UsersSystem (Task 6)
    private val listUserEntities: suspend (String) -> Flow<List<LocalUserEntity>> =
        { emptyFlow() },
    private val addUser: suspend (String, UserDraft, CharArray) -> UserMutationResult =
        { _, _, _ -> storageUserFailure() },
    private val updateUserRole: suspend (String, String, Role) -> UserMutationResult =
        { _, _, _ -> storageUserFailure() },
    private val setUserActive: suspend (String, String, Boolean) -> UserMutationResult =
        { _, _, _ -> storageUserFailure() },
    private val resetUserPassword: suspend (String, String, CharArray) -> UserMutationResult =
        { _, _, _ -> storageUserFailure() },
    private val deleteUserByActor: suspend (String, String) -> UserMutationResult =
        { _, _ -> storageUserFailure() },
    private val loadVersionName: () -> String = { "" },
    private val loadStorageSizeBytes: suspend () -> Long? = { null },
// endregion UsersSystem (Task 6)
    // region BackupRestore (M20 T5) seams; defaults keep earlier tests compiling.
    private val backupExport: suspend (Role, String, File) -> BackupManifest =
        { _, _, _ -> throw BackupException.InvalidBackup() },
    private val backupInspect: suspend (File, String) -> VerifiedBackup =
        { _, _ -> throw BackupException.InvalidBackup() },
    private val backupInstall: suspend (VerifiedBackup, String, Role?) -> InstallOutcome =
        { _, _, _ -> throw BackupException.InvalidBackup() },
    private val backupDiscard: (VerifiedBackup) -> Unit = {},
    private val consumeBackupNotice: suspend () -> String? = { null },
    private val backupTempFile: () -> File =
        { File.createTempFile("shoppi-backup-", ".shoppi-backup") },
    // endregion BackupRestore (M20 T5)
    // region ShoppiCloud (M22 T7): read-only link snapshot + C7 sign-out seam.
    private val loadCloudLink: suspend () -> CloudLinkSnapshot = { CloudLinkSnapshot() },
    private val cloudSignOut: suspend () -> Boolean = { true },
    // endregion ShoppiCloud (M22 T7)
    // region SyncStatus (M23 T9): lambda seams, CloudViewModel precedent.
    private val syncStatus: suspend () -> SyncStatusSnapshot = {
        SyncStatusSnapshot(null, null, null, 0, 0, false)
    },
    private val syncConflicts: suspend () -> List<SyncReportRow> = { emptyList() },
    private val syncNow: suspend () -> Unit = {},
    private val retryOp: suspend (String) -> Unit = {},
    private val discardUpload: suspend (String) -> Unit = {},
    private val resolveVersionConflict: suspend (String) -> Boolean = { false },
    private val openInvoiceRenumber: (String) -> Unit = {},
    // endregion SyncStatus (M23 T9)
    // Deep-link seed (Task 7): used only when the saved-state handle
    // carries no (valid) restored tab, so a restored user selection
    // always wins over the launch-intent tab.
    private val initialTab: SettingsTab? = null,
) : ViewModel() {

    constructor(
        sessionManager: SessionManager,
        loadCompanyId: suspend () -> String?,
        loadRole: suspend (String) -> Role?,
        companySettingsRepository: CompanySettingsRepository,
        // region ReorderPresets (Task 5)
        reorderDefaultsRepository: ReorderDefaultsRepository,
        companyPresetRepository: CompanyPresetRepository,
        loadPresetLibrary: suspend () -> List<PresetSpineItem>,
        // endregion ReorderPresets (Task 5)
        // region Categories (Task 4)
        categoryRepository: CategoryRepository,
        // endregion
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
        // region UsersSystem (Task 6)
        userRepository: UserRepository? = null,
        loadVersionName: () -> String = { "" },
        loadStorageSizeBytes: suspend () -> Long? = { null },
        // endregion UsersSystem (Task 6)
        // Optional (M8 Task 12): when present, the Presets section
        // observes company custom presets for its Custom presets block.
        customPresetRepository: CustomPresetRepository? = null,
        initialTab: SettingsTab? = null,
        // region BackupRestore (M20 T5)
        backupRepository: BackupRepository? = null,
        backupTempFile: () -> File =
            { File.createTempFile("shoppi-backup-", ".shoppi-backup") },
        // endregion BackupRestore (M20 T5)
        // region ShoppiCloud (M22 T7)
        loadCloudLink: suspend () -> CloudLinkSnapshot = { CloudLinkSnapshot() },
        cloudSignOut: suspend () -> Boolean = { true },
        // endregion ShoppiCloud (M22 T7)
        // region SyncStatus (M23 T9)
        syncStatus: suspend () -> SyncStatusSnapshot = {
            SyncStatusSnapshot(null, null, null, 0, 0, false)
        },
        syncConflicts: suspend () -> List<SyncReportRow> = { emptyList() },
        syncNow: suspend () -> Unit = {},
        retryOp: suspend (String) -> Unit = {},
        discardUpload: suspend (String) -> Unit = {},
        resolveVersionConflict: suspend (String) -> Boolean = { false },
        openInvoiceRenumber: (String) -> Unit = {},
        // endregion SyncStatus (M23 T9)
    ) : this(
        sessionManager = sessionManager,
        loadCompanyId = loadCompanyId,
        loadRole = loadRole,
        observeCompany = companySettingsRepository::observeCompany,
        saveShopOwner = companySettingsRepository::saveShopOwner,
        // region ReorderPresets (Task 5)
        loadReorderDefaults = reorderDefaultsRepository::load,
        saveReorderDefaults = reorderDefaultsRepository::save,
        loadPresetLibrary = loadPresetLibrary,
        ensurePresetsSeeded = companyPresetRepository::ensureSeeded,
        observePresetEnabledKeys = companyPresetRepository::observeEnabledKeys,
        setPresetEnabled = { companyId, role, key, enabled ->
            if (enabled) {
                companyPresetRepository.enableSystemPreset(companyId, role, key)
            } else {
                companyPresetRepository.disablePreset(companyId, role, key)
            }
        },
        // endregion ReorderPresets (Task 5)
        // region Categories (Task 4)
        observeCategories = categoryRepository::observeCategoriesWithCounts,
        createCategory = categoryRepository::createCategory,
        renameCategory = categoryRepository::renameCategory,
        deleteCategory = categoryRepository::deleteCategory,
        // endregion
        savedStateHandle = savedStateHandle,
        // region UsersSystem (Task 6)
        listUserEntities = userRepository?.let { repo -> repo::listUsers } ?: { emptyFlow() },
        addUser = userRepository?.let { repo -> repo::addUser } ?: { _, _, _ -> storageUserFailure() },
        updateUserRole = userRepository?.let { repo -> repo::updateRole }
            ?: { _, _, _ -> storageUserFailure() },
        setUserActive = userRepository?.let { repo -> repo::setActive }
            ?: { _, _, _ -> storageUserFailure() },
        resetUserPassword = userRepository?.let { repo -> repo::resetPassword }
            ?: { _, _, _ -> storageUserFailure() },
        deleteUserByActor = userRepository?.let { repo -> repo::deleteUser }
            ?: { _, _ -> storageUserFailure() },
        loadVersionName = loadVersionName,
        loadStorageSizeBytes = loadStorageSizeBytes,
        // endregion UsersSystem (Task 6)
        observeCustomPresets = customPresetRepository?.let { repo ->
            { companyId -> repo.observeCustomPresets(companyId, includeArchived = true) }
        } ?: { flowOf(emptyList()) },
        initialTab = initialTab,
        // region BackupRestore (M20 T5)
        backupExport = backupRepository?.let { repo ->
            { role, passphrase, destFile -> repo.exportBackup(role, passphrase, destFile) }
        } ?: { _, _, _ -> throw BackupException.InvalidBackup() },
        backupInspect = backupRepository?.let { repo -> repo::inspectBackup }
            ?: { _, _ -> throw BackupException.InvalidBackup() },
        backupInstall = backupRepository?.let { repo -> repo::installVerifiedBackup }
            ?: { _, _, _ -> throw BackupException.InvalidBackup() },
        backupDiscard = backupRepository?.let { repo -> repo::discardCandidate } ?: {},
        consumeBackupNotice = backupRepository?.let { repo -> repo::consumePendingRestoreNotice }
            ?: { null },
        backupTempFile = backupTempFile,
        // endregion BackupRestore (M20 T5)
        // region ShoppiCloud (M22 T7)
        loadCloudLink = loadCloudLink,
        cloudSignOut = cloudSignOut,
        // endregion ShoppiCloud (M22 T7)
        // region SyncStatus (M23 T9)
        syncStatus = syncStatus,
        syncConflicts = syncConflicts,
        syncNow = syncNow,
        retryOp = retryOp,
        discardUpload = discardUpload,
        resolveVersionConflict = resolveVersionConflict,
        openInvoiceRenumber = openInvoiceRenumber,
        // endregion SyncStatus (M23 T9)
    )

    private val _uiState = MutableStateFlow(
        SettingsUiState(activeTab = restoredTab()),
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private var companyJob: Job? = null
    private var loadedCompanyId: String? = null

    // C8 draft hygiene: fields typed since the last seed. A company
    // emission refreshes only pristine fields so a background write
    // cannot clobber in-progress edits or inline errors. Generation
    // and owner ids make a stale observe job a no-op after a session
    // or company transition.
    private val dirtyCompanyFields = mutableSetOf<ShopOwnerField>()
    /** Last local edit generation per field; lets a save clear only the
     * edits it actually persisted, preserving mid-save typing. */
    private val fieldGenerationAtEdit = mutableMapOf<ShopOwnerField, Int>()
    private var fieldEditSequence = 0
    private var dirtyForUserId: String? = null
    private var dirtyForCompanyId: String? = null
    private var companySeedGeneration = 0

    // region UsersSystem (Task 6)
    private var usersJob: Job? = null
    private var systemInfoJob: Job? = null
    private var cloudJob: Job? = null
    private var syncJob: Job? = null
    private var currentActorId: String? = null
    private var requireAdmin: suspend () -> Unit = { error("No active settings session") }
    // endregion UsersSystem (Task 6)

    // region BackupRestore (M20 T5)
    private var backupJob: Job? = null
    private var pendingPickFile: File? = null
    // endregion BackupRestore (M20 T5)

    init {
        viewModelScope.launch {
            sessionManager.state.collect { session ->
                cancelSectionJobs()
                requireAdmin = sessionManager.adminCheck(loadRole)
                when (session) {
                    is SessionState.Locked -> {
                        cleanupBackupForAccessTransition()
                        clearDraftSeed()
                        _uiState.update {
                            it.clearedForAccess(SettingsAccess.Restricted, null)
                        }
                    }

                    is SessionState.Unlocked -> {
                        // Clear even on Unlocked: a rapid lock->unlock-as-other
                        // can be conflated by the StateFlow collector, skipping
                        // the Locked emission entirely.
                        cleanupBackupForAccessTransition()
                        _uiState.update {
                            it.clearedForAccess(SettingsAccess.Loading, null)
                        }
                        companyJob = viewModelScope.launch {
                            loadForUser(session.userId)
                        }
                    }
                }
            }
        }
        // region BackupRestore (M20 T5): one-shot post-restart notice,
        // consumed exactly once here; never clobbers an active flow.
        viewModelScope.launch {
            val notice = try {
                consumeBackupNotice()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (notice != null) {
                _uiState.update { current ->
                    if (current.backupState is BackupUiState.Idle) {
                        current.copy(backupState = BackupUiState.Message(notice))
                    } else {
                        current
                    }
                }
            }
        }
        // endregion BackupRestore (M20 T5)
    }

    fun onEvent(event: SettingsEvent) {
        when (event) {
            is SettingsEvent.TabSelected -> tabSelected(event.tab)
            is SettingsEvent.FieldChanged -> fieldChanged(event.field, event.value)
            is SettingsEvent.StateSelected -> stateSelected(event.state)
            SettingsEvent.SavePressed -> savePressed()
            SettingsEvent.SaveMessageConsumed -> {
                _uiState.update {
                    if (it.saveState == SettingsSaveState.Saved) {
                        it.copy(saveState = SettingsSaveState.Idle)
                    } else {
                        it
                    }
                }
            }

            // region ReorderPresets (Task 5)
            is SettingsEvent.ReorderFieldChanged -> reorderFieldChanged(event.field, event.value)
            SettingsEvent.ReorderSavePressed -> reorderSavePressed()
            SettingsEvent.ReorderResetPressed -> reorderResetPressed()
            SettingsEvent.PresetLibraryRetryPressed -> presetLibraryRetryPressed()
            is SettingsEvent.PresetToggleRequested -> presetToggleRequested(event.item, event.enabled)
            SettingsEvent.PresetDisableConfirmed -> presetDisableConfirmed()
            SettingsEvent.PresetDisableDismissed -> presetDisableDismissed()
            is SettingsEvent.PresetGroupToggleRequested ->
                presetGroupToggleRequested(event.group, event.enabled)
            SettingsEvent.PresetGroupDisableConfirmed -> presetGroupDisableConfirmed()
            SettingsEvent.PresetGroupDisableDismissed -> presetGroupDisableDismissed()
            // endregion ReorderPresets (Task 5)

            // region Categories (Task 4)
            SettingsEvent.CategoryAddPressed -> categoryAddPressed()
            is SettingsEvent.CategoryEditPressed -> categoryEditPressed(event.categoryId)
            is SettingsEvent.CategoryNameChanged -> categoryNameChanged(event.value)
            SettingsEvent.CategorySavePressed -> categorySavePressed()
            SettingsEvent.CategoryEditorDismissed -> categoryEditorDismissed()
            is SettingsEvent.CategoryDeletePressed -> categoryDeletePressed(event.categoryId)
            SettingsEvent.CategoryDeleteConfirmed -> categoryDeleteConfirmed()
            SettingsEvent.CategoryDeleteDismissed -> categoryDeleteDismissed()
            // endregion
            // region UsersSystem (Task 6)
            is SettingsEvent.UsersSearchChanged -> usersSearchChanged(event.query)
            SettingsEvent.UsersMessageConsumed -> {
                _uiState.update { it.copy(usersMessage = null) }
            }

            SettingsEvent.AddUserOpened -> addUserOpened()
            SettingsEvent.AddUserClosed -> addUserClosed()
            is SettingsEvent.AddUserFieldChanged -> addUserFieldChanged(event.field, event.value)
            is SettingsEvent.AddUserRoleSelected -> addUserRoleSelected(event.role)
            SettingsEvent.AddUserSubmitted -> addUserSubmitted()
            is SettingsEvent.DeleteUserRequested -> deleteUserRequested(event.userId)
            is SettingsEvent.SetActiveRequested -> setActiveRequested(event.userId, event.active)
            is SettingsEvent.RoleChangeRequested -> roleChangeRequested(event.userId)
            is SettingsEvent.RoleChangeRoleSelected -> roleChangeRoleSelected(event.role)
            SettingsEvent.RoleChangeSaveRequested -> roleChangeSaveRequested()
            SettingsEvent.RoleChangeClosed -> {
                _uiState.update { it.copy(roleChangeDraft = null) }
            }

            is SettingsEvent.ResetPasswordRequested -> resetPasswordRequested(event.userId)
            is SettingsEvent.ResetPasswordFieldChanged -> {
                _uiState.update { current ->
                    current.resetPasswordDraft?.let { draft ->
                        current.copy(
                            resetPasswordDraft = draft.copy(password = event.value, error = null),
                        )
                    } ?: current
                }
            }

            SettingsEvent.ResetPasswordSubmitted -> resetPasswordSubmitted()
            SettingsEvent.ResetPasswordClosed -> {
                _uiState.update { it.copy(resetPasswordDraft = null) }
            }

            SettingsEvent.ConfirmPendingConfirmed -> confirmPendingConfirmed()
            SettingsEvent.ConfirmPendingDismissed -> confirmPendingDismissed()
            SettingsEvent.SignOutRequested -> signOutRequested()
            SettingsEvent.SignOutConsumed -> {
                _uiState.update { it.copy(signOutRequested = false) }
            }
            // endregion UsersSystem (Task 6)
            // region ShoppiCloud (M22 T7)
            SettingsEvent.CloudSignInRequested -> cloudSignInRequested()
            SettingsEvent.CloudSignInConsumed -> {
                _uiState.update { it.copy(cloudSignInRequested = false) }
            }
            SettingsEvent.CloudSignOutRequested -> cloudSignOutRequested()
            // endregion ShoppiCloud (M22 T7)
            // region SyncStatus (M23 T9)
            SettingsEvent.SyncSectionAppeared -> refreshSync()
            SettingsEvent.SyncNowPressed -> syncNowPressed()
            SettingsEvent.SyncReportOpened -> {
                _uiState.update { it.copy(sync = it.sync.copy(reportOpen = true)) }
                refreshSync()
            }
            SettingsEvent.SyncReportClosed -> {
                _uiState.update { it.copy(sync = it.sync.copy(reportOpen = false)) }
            }
            is SettingsEvent.SyncConflictRetryPressed -> runSyncAction { retryOp(event.opId) }
            is SettingsEvent.SyncConflictDiscardRequested ->
                requestSyncConfirm(event.opId, SyncPendingConfirmKind.DISCARD)
            is SettingsEvent.SyncConflictUseCloudRequested ->
                requestSyncConfirm(event.opId, SyncPendingConfirmKind.USE_CLOUD)
            is SettingsEvent.SyncConflictRenumberPressed -> syncRenumberPressed(event.opId)
            SettingsEvent.SyncConfirmConfirmed -> syncConfirmConfirmed()
            SettingsEvent.SyncConfirmDismissed -> {
                _uiState.update { it.copy(sync = it.sync.copy(pendingConfirm = null)) }
            }
            // endregion SyncStatus (M23 T9)
            // region BackupRestore (M20 T5)
            SettingsEvent.BackupExportClicked -> backupExportClicked()
            is SettingsEvent.BackupExportPassphraseConfirmed ->
                backupExportPassphraseConfirmed(event.passphrase, event.confirmation)

            SettingsEvent.BackupRestoreClicked -> backupRestoreClicked()
            is SettingsEvent.BackupFileChosen -> backupFileChosen(event.file)
            is SettingsEvent.BackupPassphraseConfirmed ->
                backupPassphraseConfirmed(event.passphrase)

            SettingsEvent.BackupInstallConfirmed -> backupInstallConfirmed()
            SettingsEvent.BackupDismissed -> backupDismissed()
            SettingsEvent.BackupMessageConsumed -> {
                _uiState.update { current ->
                    if (current.backupState is BackupUiState.Message) {
                        current.copy(backupState = BackupUiState.Idle)
                    } else {
                        current
                    }
                }
            }

            SettingsEvent.BackupExportWritten -> backupExportWritten()
            SettingsEvent.BackupExportWriteFailed -> backupExportWriteFailed()
            SettingsEvent.BackupRestoreCopyFailed -> backupRestoreCopyFailed()
            // endregion BackupRestore (M20 T5)
        }
    }

    private fun tabSelected(tab: SettingsTab) {
        savedStateHandle[TAB_KEY] = tab.name
        _uiState.update { it.copy(activeTab = tab) }
    }

    private fun restoredTab(): SettingsTab {
        val saved: String? = savedStateHandle[TAB_KEY]
        return saved?.let { name ->
            SettingsTab.entries.firstOrNull { it.name == name }
        } ?: initialTab ?: SettingsTab.ShopOwner
    }

    private suspend fun loadForUser(userId: String) {
        cancelSectionJobs(exceptCompanyJob = true)
        currentActorId = userId
        // region UsersSystem (Task 6)
        loadSystemInfo(userId)
        // endregion UsersSystem (Task 6)
        val role = try {
            loadRole(userId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (!isStillSessionUser(userId)) return

        if (role == null || !RolePermissions.allows(role, Permission.MANAGE_SETTINGS)) {
            cancelSectionJobs(exceptCompanyJob = true)
            _uiState.update { it.clearedForAccess(SettingsAccess.Restricted, role) }
            return
        }

        val companyId = try {
            loadCompanyId()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (!isStillSessionUser(userId)) return

        if (companyId == null) {
            cancelSectionJobs(exceptCompanyJob = true)
            _uiState.update { it.clearedForAccess(SettingsAccess.NoCompany, role) }
            return
        }

        loadedCompanyId = companyId
        resetDraftSeed(userId, companyId)
        val seedGeneration = companySeedGeneration
        // region Categories (Task 4)
        startCategoriesObservation(companyId = companyId, userId = userId)
        // endregion
        // region UsersSystem (Task 6)
        startUsersLoad(userId, role, companyId)
        // endregion UsersSystem (Task 6)
        // region ShoppiCloud (M22 T7): admin-and-company-gated, like users/system.
        loadCloudState(userId)
        // endregion ShoppiCloud (M22 T7)
        observeCompany(companyId).collect { entity ->
            if (!isStillSessionUser(userId)) return@collect
            if (seedGeneration != companySeedGeneration) return@collect
            if (entity == null) {
                cancelSectionJobs(exceptCompanyJob = true)
                _uiState.update { it.clearedForAccess(SettingsAccess.NoCompany, role) }
            } else {
                loadedCompanyId = companyId
                // Restart any section cancelled by an intervening null
                // (NoCompany) emission so a recreated company reloads truth.
                if (categoriesJob == null) {
                    startCategoriesObservation(companyId = companyId, userId = userId)
                }
                if (usersJob == null) {
                    startUsersLoad(userId, role, companyId)
                }
                if (systemInfoJob == null) {
                    currentActorId = userId
                    loadSystemInfo(userId)
                }
                if (cloudJob == null) loadCloudState(userId)
                _uiState.update {
                    it.copy(
                        access = SettingsAccess.Ready,
                        currentUserRole = role,
                        // C8: only pristine fields refresh; typed edits
                        // and inline errors survive a background emission.
                        company = mergeSeededCompany(it, entity),
                        cloud = it.cloud.copy(companyName = entity.name),
                    )
                }
                onCompanyReadyForReorderPresets(entity)
            }
        }
    }

    private fun isStillSessionUser(userId: String): Boolean {
        val current = sessionManager.state.value
        return current is SessionState.Unlocked && current.userId == userId
    }

    private fun launchingUserId(): String? =
        (sessionManager.state.value as? SessionState.Unlocked)?.userId

    /**
     * Merge hygiene: every access transition (Locked/Restricted/NoCompany)
     * resets EVERY section slice to defaults so drafts/dialogs from a prior
     * session user can never resurrect for the next admin in this same
     * ViewModel. [activeTab] is kept (tab choice is not sensitive).
     */
    private fun SettingsUiState.clearedForAccess(
        access: SettingsAccess,
        role: Role?,
    ): SettingsUiState = copy(
        access = access,
        currentUserRole = role,
        company = null,
        fieldErrors = emptyMap(),
        saveState = SettingsSaveState.Idle,
        // ReorderPresets
        companyShopType = null,
        reorderPointText = "",
        leadTimeDaysText = "",
        safetyMultiplierText = "",
        orderQuantityText = "",
        reorderErrors = emptyMap(),
        reorderSaveState = SettingsSaveState.Idle,
        reorderFeedback = null,
        presetLibraryState = PresetLibraryState.Loading,
        presetGroups = emptyList(),
        presetEnabledKeys = emptySet(),
        presetPendingDisable = null,
        presetPendingGroupDisable = null,
        presetError = null,
        presetBusy = false,
        customPresets = emptyList(),
        // Categories
        categories = emptyList(),
        categoryEditor = null,
        categoryDeleteTarget = null,
        categoryDeleteError = null,
        // UsersSystem
        users = emptyList(),
        visibleUsers = emptyList(),
        usersSearchQuery = "",
        usersBusy = false,
        usersMessage = null,
        addUserForm = AddUserFormState(),
        addUserFieldErrors = emptyMap(),
        addUserError = null,
        showAddUser = false,
        usersSystemPendingConfirm = null,
        roleChangeDraft = null,
        resetPasswordDraft = null,
        appVersionName = "",
        storageSizeBytes = null,
        signOutRequested = false,
        backupState = BackupUiState.Idle,
        // ShoppiCloud (M22 T7)
        cloud = SettingsCloudState(),
        cloudSignInRequested = false,
        sync = SettingsSyncState(),
    )

    /**
     * Single place that cancels every section job and resets the internal
     * section trackers on a session/access transition. Callers inside
     * [loadForUser] pass [exceptCompanyJob] because companyJob IS the
     * currently running coroutine.
     */
    private fun cancelSectionJobs(exceptCompanyJob: Boolean = false) {
        if (!exceptCompanyJob) {
            companyJob?.cancel()
            companyJob = null
        }
        categoriesJob?.cancel()
        categoriesJob = null
        usersJob?.cancel()
        usersJob = null
        systemInfoJob?.cancel()
        systemInfoJob = null
        cloudJob?.cancel()
        cloudJob = null
        syncJob?.cancel()
        syncJob = null
        backupJob?.cancel()
        backupJob = null
        // region ReorderPresets (Task 5)
        presetLibraryJob?.cancel()
        presetLibraryJob = null
        presetEnabledKeysJob?.cancel()
        presetEnabledKeysJob = null
        customPresetsJob?.cancel()
        customPresetsJob = null
        customPresetsCompanyId = null
        presetSeededCompanyId = null
        reorderPresetsCompanyId = null
        loadedPresetItems = emptyList()
        // endregion ReorderPresets (Task 5)
        loadedCompanyId = null
        currentActorId = null
    }

    private fun fieldChanged(field: ShopOwnerField, value: String) {
        val current = _uiState.value
        val input = current.company ?: return

        if (field == ShopOwnerField.STATE_CODE &&
            IndianStates.codeForState(input.state.orEmpty()) != null
        ) {
            // Canonical state owns the code (web readOnly state-code field).
            return
        }

        val updated = when (field) {
            ShopOwnerField.NAME -> input.copy(name = value)
            ShopOwnerField.GSTIN -> input.copy(gstin = value)
            ShopOwnerField.PHONE -> input.copy(phone = value)
            ShopOwnerField.EMAIL -> input.copy(email = value)
            ShopOwnerField.ADDRESS_LINE_1 -> input.copy(addressLine1 = value)
            ShopOwnerField.ADDRESS_LINE_2 -> input.copy(addressLine2 = value)
            ShopOwnerField.CITY -> input.copy(city = value)
            ShopOwnerField.STATE -> {
                val canonicalCode = IndianStates.codeForState(value)
                input.copy(
                    state = value,
                    stateCode = canonicalCode ?: input.stateCode,
                )
            }

            ShopOwnerField.STATE_CODE -> input.copy(stateCode = value)
            ShopOwnerField.PINCODE -> input.copy(pincode = value)
            ShopOwnerField.INVOICE_PREFIX -> input.copy(invoicePrefix = value)
            ShopOwnerField.BANK_NAME -> input.copy(bankName = value)
            ShopOwnerField.BANK_ACCOUNT_HOLDER -> input.copy(bankAccountHolder = value)
            ShopOwnerField.BANK_ACCOUNT_NUMBER -> input.copy(bankAccountNumber = value)
            ShopOwnerField.BANK_BRANCH -> input.copy(bankBranch = value)
            ShopOwnerField.BANK_IFSC -> input.copy(bankIfsc = value)
        }

        dirtyCompanyFields += field
        fieldGenerationAtEdit[field] = ++fieldEditSequence
        val errorKey = fieldErrorKey(field)
        _uiState.update {
            it.copy(
                company = updated,
                fieldErrors = if (errorKey != null) {
                    it.fieldErrors - errorKey
                } else {
                    it.fieldErrors
                },
                saveState = if (it.saveState == SettingsSaveState.Saving) {
                    SettingsSaveState.Saving
                } else {
                    SettingsSaveState.Idle
                },
            )
        }
    }

    private fun stateSelected(state: IndianState) {
        val input = _uiState.value.company ?: return
        // Canonical selection owns both name and code; keep both dirty.
        val generation = ++fieldEditSequence
        dirtyCompanyFields += ShopOwnerField.STATE
        dirtyCompanyFields += ShopOwnerField.STATE_CODE
        fieldGenerationAtEdit[ShopOwnerField.STATE] = generation
        fieldGenerationAtEdit[ShopOwnerField.STATE_CODE] = generation
        _uiState.update {
            it.copy(
                company = input.copy(state = state.name, stateCode = state.code),
                saveState = if (it.saveState == SettingsSaveState.Saving) {
                    SettingsSaveState.Saving
                } else {
                    SettingsSaveState.Idle
                },
            )
        }
    }

    private fun savePressed() {
        val current = _uiState.value
        if (current.access != SettingsAccess.Ready) return
        val input = current.company ?: return
        val companyId = loadedCompanyId ?: return
        if (current.saveState == SettingsSaveState.Saving) return

        val validation = CompanyDetailsValidation.validate(input)
        if (!validation.ok) {
            _uiState.update {
                it.copy(
                    fieldErrors = validation.errors,
                    saveState = SettingsSaveState.Idle,
                )
            }
            return
        }

        val trimmed = input.trimmed()
        val launchingUserId = launchingUserId() ?: return
        // Fields stay enabled while Saving; snapshot which local edits
        // this save actually persists so mid-save typing survives the
        // post-save company emission.
        val persistedGenerations = fieldGenerationAtEdit.toMap()
        _uiState.update {
            it.copy(saveState = SettingsSaveState.Saving, fieldErrors = emptyMap())
        }
        viewModelScope.launch {
            val result = try {
                requireAdmin()
                saveShopOwner(companyId, trimmed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isStillSessionUser(launchingUserId) ||
                    loadedCompanyId != companyId
                ) {
                    return@launch
                }
                _uiState.update {
                    it.copy(saveState = SettingsSaveState.Error(GENERIC_SAVE_ERROR))
                }
                return@launch
            }
            if (!isStillSessionUser(launchingUserId) || loadedCompanyId != companyId) {
                return@launch
            }
            when (result) {
                is SettingsResult.Success -> {
                    // Only drop dirty fields whose edit was persisted;
                    // any field edited after the save snapshot stays
                    // dirty and survives the repo emission.
                    persistedGenerations.forEach { (field, generation) ->
                        if (fieldGenerationAtEdit[field] == generation) {
                            dirtyCompanyFields.remove(field)
                        }
                    }
                    _uiState.update {
                        it.copy(
                            saveState = SettingsSaveState.Saved,
                            fieldErrors = emptyMap(),
                        )
                    }
                }

                is SettingsResult.Failure -> {
                    if (result.fieldErrors.isNotEmpty()) {
                        _uiState.update {
                            it.copy(
                                fieldErrors = result.fieldErrors,
                                saveState = SettingsSaveState.Idle,
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(saveState = SettingsSaveState.Error(result.message))
                        }
                    }
                }
            }
        }
    }

    /** Access loss / lock drops every in-progress edit. */
    private fun clearDraftSeed() {
        dirtyCompanyFields.clear()
        fieldGenerationAtEdit.clear()
        dirtyForUserId = null
        dirtyForCompanyId = null
        reorderPresetsCompanyId = null
        companySeedGeneration++
    }

    /** A new session/company re-seeds the form: typed fields are dropped. */
    private fun resetDraftSeed(userId: String, companyId: String) {
        if (dirtyForUserId != userId || dirtyForCompanyId != companyId) {
            dirtyCompanyFields.clear()
            fieldGenerationAtEdit.clear()
            dirtyForUserId = userId
            dirtyForCompanyId = companyId
            reorderPresetsCompanyId = null
            companySeedGeneration++
        }
    }

    /**
     * Merge an observed company row into the editable form: pristine
     * fields take the repository value, dirty fields keep the user's
     * in-progress text. The canonical state owns its code, so a dirty
     * STATE keeps both name and code from the typed draft.
     */
    private fun mergeSeededCompany(
        state: SettingsUiState,
        entity: CompanyEntity,
    ): ShopOwnerInput {
        val seeded = entity.toShopOwnerInput()
        if (dirtyCompanyFields.isEmpty()) return seeded
        val typed = state.company ?: return seeded
        return seeded.copy(
            name = typed.name.takeIf { ShopOwnerField.NAME in dirtyCompanyFields } ?: seeded.name,
            gstin = typed.gstin.takeIf { ShopOwnerField.GSTIN in dirtyCompanyFields } ?: seeded.gstin,
            phone = typed.phone.takeIf { ShopOwnerField.PHONE in dirtyCompanyFields } ?: seeded.phone,
            email = typed.email.takeIf { ShopOwnerField.EMAIL in dirtyCompanyFields } ?: seeded.email,
            addressLine1 = typed.addressLine1.takeIf { ShopOwnerField.ADDRESS_LINE_1 in dirtyCompanyFields } ?: seeded.addressLine1,
            addressLine2 = typed.addressLine2.takeIf { ShopOwnerField.ADDRESS_LINE_2 in dirtyCompanyFields } ?: seeded.addressLine2,
            city = typed.city.takeIf { ShopOwnerField.CITY in dirtyCompanyFields } ?: seeded.city,
            state = typed.state.takeIf { ShopOwnerField.STATE in dirtyCompanyFields } ?: seeded.state,
            stateCode = when {
                ShopOwnerField.STATE in dirtyCompanyFields -> typed.stateCode
                ShopOwnerField.STATE_CODE in dirtyCompanyFields -> typed.stateCode
                else -> seeded.stateCode
            },
            pincode = typed.pincode.takeIf { ShopOwnerField.PINCODE in dirtyCompanyFields } ?: seeded.pincode,
            invoicePrefix = typed.invoicePrefix.takeIf { ShopOwnerField.INVOICE_PREFIX in dirtyCompanyFields } ?: seeded.invoicePrefix,
            bankName = typed.bankName.takeIf { ShopOwnerField.BANK_NAME in dirtyCompanyFields } ?: seeded.bankName,
            bankAccountHolder = typed.bankAccountHolder.takeIf { ShopOwnerField.BANK_ACCOUNT_HOLDER in dirtyCompanyFields } ?: seeded.bankAccountHolder,
            bankAccountNumber = typed.bankAccountNumber.takeIf { ShopOwnerField.BANK_ACCOUNT_NUMBER in dirtyCompanyFields } ?: seeded.bankAccountNumber,
            bankBranch = typed.bankBranch.takeIf { ShopOwnerField.BANK_BRANCH in dirtyCompanyFields } ?: seeded.bankBranch,
            bankIfsc = typed.bankIfsc.takeIf { ShopOwnerField.BANK_IFSC in dirtyCompanyFields } ?: seeded.bankIfsc,
        )
    }

    private fun CompanyEntity.toShopOwnerInput(): ShopOwnerInput {
        val canonicalCode = state?.let { IndianStates.codeForState(it) }
        return ShopOwnerInput(
            name = name,
            gstin = gstin,
            phone = phone,
            email = email,
            addressLine1 = addressLine1,
            addressLine2 = addressLine2,
            city = city,
            state = state,
            stateCode = canonicalCode ?: stateCode,
            pincode = pincode,
            invoicePrefix = invoicePrefix,
            bankName = bankName,
            bankAccountHolder = bankAccountHolder,
            bankAccountNumber = bankAccountNumber,
            bankBranch = bankBranch,
            bankIfsc = bankIfsc,
        )
    }

    private fun ShopOwnerInput.trimmed(): ShopOwnerInput = copy(
        name = name.trim(),
        gstin = gstin?.trim()?.uppercase(Locale.ROOT),
        phone = phone?.trim(),
        email = email?.trim(),
        addressLine1 = addressLine1?.trim(),
        addressLine2 = addressLine2?.trim(),
        city = city?.trim(),
        state = state?.trim(),
        stateCode = stateCode?.trim(),
        pincode = pincode?.trim(),
        invoicePrefix = invoicePrefix?.trim()?.uppercase(Locale.ROOT),
        bankName = bankName?.trim(),
        bankAccountHolder = bankAccountHolder?.trim(),
        bankAccountNumber = bankAccountNumber?.trim(),
        bankBranch = bankBranch?.trim(),
        bankIfsc = bankIfsc?.trim(),
    )

    private fun fieldErrorKey(field: ShopOwnerField): String? = when (field) {
        ShopOwnerField.NAME -> "name"
        ShopOwnerField.GSTIN -> "gstin"
        ShopOwnerField.PHONE -> "phone"
        ShopOwnerField.EMAIL -> "email"
        ShopOwnerField.PINCODE -> "pincode"
        ShopOwnerField.INVOICE_PREFIX -> "invoicePrefix"
        else -> null
    }

    // region ReorderPresets (Task 5)

    private var reorderPresetsCompanyId: String? = null
    private var loadedPresetItems: List<PresetSpineItem> = emptyList()
    private var presetLibraryJob: Job? = null
    private var presetEnabledKeysJob: Job? = null
    // Custom presets (M8 Task 12): observed per company alongside
    // the enabled-keys stream; cleared with every access transition.
    private var customPresetsJob: Job? = null
    private var customPresetsCompanyId: String? = null

    /**
     * Company whose preset seeding last succeeded. Set ONLY on seed
     * success (fix round 1): a failed seed leaves this null so the next
     * Ready company emission retries instead of treating the failed
     * (wrong/empty) set as seeded forever.
     */
    private var presetSeededCompanyId: String? = null

    /**
     * Called on every Ready company emission. Records the company shop
     * type for preset ordering (recomputing groups when it changes) and,
     * once per company, loads the reorder defaults, the preset library
     * via the fail-loud loader seam, and the disabled-keys stream.
     * Only reached for admins with a live company (loadForUser gate).
     */
    private fun onCompanyReadyForReorderPresets(entity: CompanyEntity) {
        val shopType = entity.shopType
        _uiState.update { state ->
            if (state.companyShopType == shopType) {
                state
            } else if (state.presetLibraryState == PresetLibraryState.Loaded) {
                state.copy(
                    companyShopType = shopType,
                    presetGroups = presetGroupsFor(loadedPresetItems, shopType),
                )
            } else {
                state.copy(companyShopType = shopType)
            }
        }
        if (reorderPresetsCompanyId != entity.id) {
            // Guard is set ONLY after a successful defaults load: a
            // failure resets it so the next Ready emission retries.
            loadReorderDefaultsIntoFields(entity.id)
            loadPresetLibraryItems()
        }
        if (customPresetsCompanyId != entity.id) {
            customPresetsCompanyId = entity.id
            startCustomPresetsObserve(entity.id)
        }
        // Seed guard is separate from the reorder/library guard above and
        // is marked done only on seed success (fix round 1): a failed seed
        // retries on the next Ready emission instead of seeding the wrong
        // set permanently.
        if (presetSeededCompanyId == entity.id) return
        startPresetSeedAndObserve(entity.id)
    }

    /**
     * Observes company custom presets (active + archived) for the
     * Presets section's Custom presets block. No seeding here: the
     * observe flow itself never seeds (Task 3 ruling); enablement
     * seeding stays in [startPresetSeedAndObserve].
     */
    private fun startCustomPresetsObserve(companyId: String) {
        customPresetsJob?.cancel()
        val launchingUserId = launchingUserId()
        customPresetsJob = viewModelScope.launch {
            try {
                observeCustomPresets(companyId).collect { customs ->
                    if (launchingUserId != null && !isStillSessionUser(launchingUserId)) {
                        return@collect
                    }
                    _uiState.update { it.copy(customPresets = customs) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Flow died with the database (lock/teardown race): stop
                // quietly, mirroring the item-form observers.
            }
        }
    }

    private fun startPresetSeedAndObserve(companyId: String) {
        presetEnabledKeysJob?.cancel()
        val launchingUserId = launchingUserId()
        presetEnabledKeysJob = viewModelScope.launch {
            try {
                // Explicit seeding entry point (M8 Task 3): settings init
                // seeds company_presets before observing; the observe flow
                // itself never seeds.
                when (val seedResult = ensurePresetsSeeded(companyId)) {
                    is CatalogResult.Success -> {
                        if (launchingUserId == null || !isStillSessionUser(launchingUserId)) {
                            return@launch
                        }
                        presetSeededCompanyId = companyId
                        _uiState.update { it.copy(presetError = null) }
                    }

                    is CatalogResult.Failure -> {
                        if (launchingUserId == null || !isStillSessionUser(launchingUserId)) {
                            return@launch
                        }
                        _uiState.update {
                            it.copy(
                                presetError = seedResult.message.takeIf { message ->
                                    message.isNotBlank()
                                } ?: "Could not load preset preferences.",
                            )
                        }
                    }
                }
                observePresetEnabledKeys(companyId).collect { keys ->
                    // Non-null here: both seed branches above returned
                    // early when the launching user was missing/stale.
                    if (!isStillSessionUser(launchingUserId)) {
                        return@collect
                    }
                    _uiState.update { it.copy(presetEnabledKeys = keys) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (launchingUserId == null || !isStillSessionUser(launchingUserId)) {
                    return@launch
                }
                _uiState.update {
                    it.copy(
                        presetError = e.message?.takeIf { message -> message.isNotBlank() }
                            ?: "Could not load preset preferences.",
                    )
                }
            }
        }
    }

    private fun loadReorderDefaultsIntoFields(companyId: String) {
        val launchingUserId = launchingUserId() ?: return
        viewModelScope.launch {
            val defaults = try {
                loadReorderDefaults()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isStillSessionUser(launchingUserId)) return@launch
                // Mirror presetSeededCompanyId: a failed load leaves the
                // guard unset so the next Ready emission retries.
                if (reorderPresetsCompanyId == companyId) {
                    reorderPresetsCompanyId = null
                }
                val factory = ReorderDefaults.FACTORY
                _uiState.update {
                    it.copy(
                        reorderPointText = formatReorderValue(factory.reorderPoint),
                        leadTimeDaysText = factory.leadTimeDays.toString(),
                        safetyMultiplierText = formatReorderValue(factory.safetyMultiplier),
                        orderQuantityText = formatReorderValue(factory.orderQuantity),
                        reorderSaveState = SettingsSaveState.Error(
                            "Could not load reorder defaults. Please try again.",
                        ),
                    )
                }
                return@launch
            }
            if (!isStillSessionUser(launchingUserId)) return@launch
            reorderPresetsCompanyId = companyId
            _uiState.update {
                it.copy(
                    reorderPointText = formatReorderValue(defaults.reorderPoint),
                    leadTimeDaysText = defaults.leadTimeDays.toString(),
                    safetyMultiplierText = formatReorderValue(defaults.safetyMultiplier),
                    orderQuantityText = formatReorderValue(defaults.orderQuantity),
                    // Clear the load error ONLY here: loaded values are now
                    // trustworthy, so Save can be re-enabled.
                    reorderSaveState = SettingsSaveState.Idle,
                )
            }
        }
    }

    private fun loadPresetLibraryItems() {
        presetLibraryJob?.cancel()
        val launchingUserId = launchingUserId()
        presetLibraryJob = viewModelScope.launch {
            _uiState.update { it.copy(presetLibraryState = PresetLibraryState.Loading) }
            val items = try {
                loadPresetLibrary()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (launchingUserId == null || !isStillSessionUser(launchingUserId)) {
                    return@launch
                }
                _uiState.update {
                    it.copy(
                        presetLibraryState = PresetLibraryState.Error(
                            e.message?.takeIf { message -> message.isNotBlank() }
                                ?: "Preset library could not be loaded.",
                        ),
                        presetGroups = emptyList(),
                    )
                }
                return@launch
            }
            if (launchingUserId == null || !isStillSessionUser(launchingUserId)) {
                return@launch
            }
            loadedPresetItems = items
            _uiState.update { state ->
                state.copy(
                    presetLibraryState = PresetLibraryState.Loaded,
                    presetGroups = presetGroupsFor(items, state.companyShopType),
                )
            }
        }
    }

    private fun presetLibraryRetryPressed() {
        if (_uiState.value.presetLibraryState !is PresetLibraryState.Error) return
        loadPresetLibraryItems()
    }

    /** Web orderedGroups semantics (usePresetSettings.ts:29-35) over the spine. */
    private fun presetGroupsFor(
        items: List<PresetSpineItem>,
        shopType: String?,
    ): List<PresetGroupUiState> {
        val orderedItems = PresetLibrary.orderedForShopType(items, shopType)
        return PresetLibrary.orderedGroups(shopType).mapNotNull { group ->
            val inGroup = orderedItems.filter { item -> item.group == group.key }
            if (inGroup.isEmpty()) null else PresetGroupUiState(group = group, items = inGroup)
        }
    }

    private fun reorderFieldChanged(field: ReorderField, value: String) {
        val errorKey = when (field) {
            ReorderField.REORDER_POINT -> "reorderPoint"
            ReorderField.LEAD_TIME_DAYS -> "leadTimeDays"
            ReorderField.SAFETY_MULTIPLIER -> "safetyMultiplier"
            ReorderField.ORDER_QUANTITY -> "orderQuantity"
        }
        _uiState.update { state ->
            val updated = when (field) {
                ReorderField.REORDER_POINT -> state.copy(reorderPointText = value)
                ReorderField.LEAD_TIME_DAYS -> state.copy(leadTimeDaysText = value)
                ReorderField.SAFETY_MULTIPLIER -> state.copy(safetyMultiplierText = value)
                ReorderField.ORDER_QUANTITY -> state.copy(orderQuantityText = value)
            }
            updated.copy(
                reorderErrors = updated.reorderErrors - errorKey,
                reorderFeedback = null,
                // Editing does NOT clear a load Error: the four fields
                // were seeded from factory values, so saving after an
                // unloaded default would persist values the user never saw
                // as truth. Only a successful load clears it.
                reorderSaveState = when (state.reorderSaveState) {
                    is SettingsSaveState.Error -> state.reorderSaveState
                    SettingsSaveState.Saving -> SettingsSaveState.Saving
                    else -> SettingsSaveState.Idle
                },
            )
        }
    }

    private fun reorderSavePressed() {
        val state = _uiState.value
        if (state.access != SettingsAccess.Ready) return
        if (state.reorderSaveState == SettingsSaveState.Saving) return
        // VM-level gate (not just the disabled UI button): never persist
        // factory-seeded values from a failed load.
        if (state.reorderSaveState is SettingsSaveState.Error) return

        // Web parse semantics (ReorderDefaults.tsx:22): Number(v) || 0.
        val reorderPoint = parseWebNumber(state.reorderPointText)
        val leadTimeRaw = parseWebNumber(state.leadTimeDaysText)
        val safetyMultiplier = parseWebNumber(state.safetyMultiplierText)
        val orderQuantity = parseWebNumber(state.orderQuantityText)

        // Web bounds (ReorderDefaults.tsx:26); inline errors, no repo call.
        val errors = mutableMapOf<String, String>()
        if (!reorderPoint.isFinite() || reorderPoint < 0) {
            errors["reorderPoint"] = "Must be 0 or more."
        }
        if (!leadTimeRaw.isFinite() || leadTimeRaw % 1.0 != 0.0) {
            errors["leadTimeDays"] = "Enter a whole number of days."
        } else if (leadTimeRaw < 1) {
            errors["leadTimeDays"] = "Must be 1 or more."
        }
        if (!safetyMultiplier.isFinite() || safetyMultiplier < 1) {
            errors["safetyMultiplier"] = "Must be 1 or more."
        }
        if (!orderQuantity.isFinite() || orderQuantity < 1) {
            errors["orderQuantity"] = "Must be 1 or more."
        }
        if (errors.isNotEmpty()) {
            _uiState.update {
                it.copy(
                    reorderErrors = errors,
                    reorderSaveState = SettingsSaveState.Idle,
                    reorderFeedback = null,
                )
            }
            return
        }

        val defaults = ReorderDefaults(
            reorderPoint = reorderPoint,
            leadTimeDays = leadTimeRaw.toInt(),
            safetyMultiplier = safetyMultiplier,
            orderQuantity = orderQuantity,
        )
        persistReorderDefaults(defaults, successFeedback = "Reorder defaults saved")
    }

    private fun reorderResetPressed() {
        val state = _uiState.value
        if (state.access != SettingsAccess.Ready) return
        if (state.reorderSaveState == SettingsSaveState.Saving) return
        if (state.reorderSaveState is SettingsSaveState.Error) return
        persistReorderDefaults(ReorderDefaults.FACTORY, successFeedback = "Defaults restored")
    }

    private fun persistReorderDefaults(defaults: ReorderDefaults, successFeedback: String) {
        val launchingUserId = launchingUserId()
        _uiState.update {
            it.copy(
                reorderPointText = formatReorderValue(defaults.reorderPoint),
                leadTimeDaysText = defaults.leadTimeDays.toString(),
                safetyMultiplierText = formatReorderValue(defaults.safetyMultiplier),
                orderQuantityText = formatReorderValue(defaults.orderQuantity),
                reorderErrors = emptyMap(),
                reorderSaveState = SettingsSaveState.Saving,
                reorderFeedback = null,
            )
        }
        viewModelScope.launch {
            val saved = try {
                requireAdmin()
                saveReorderDefaults(defaults)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (launchingUserId == null || !isStillSessionUser(launchingUserId)) {
                    return@launch
                }
                _uiState.update {
                    it.copy(
                        reorderSaveState = SettingsSaveState.Error(
                            "Could not save reorder defaults. Please try again.",
                        ),
                    )
                }
                return@launch
            }
            if (launchingUserId == null || !isStillSessionUser(launchingUserId)) {
                return@launch
            }
            if (saved) {
                _uiState.update {
                    it.copy(
                        reorderSaveState = SettingsSaveState.Saved,
                        reorderFeedback = successFeedback,
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        reorderSaveState = SettingsSaveState.Error(
                            "Could not save reorder defaults. Please try again.",
                        ),
                    )
                }
            }
        }
    }

    private fun presetToggleRequested(item: PresetSpineItem, enabled: Boolean) {
        if (!enabled) {
            // Web: disabling asks for confirmation first (usePresetSettings.ts:61-74).
            _uiState.update { it.copy(presetPendingDisable = item, presetError = null) }
            return
        }
        persistPresetEnabled(key = item.key, enabled = true, fromDisableConfirm = false)
    }

    private fun presetDisableConfirmed() {
        val item = _uiState.value.presetPendingDisable ?: return
        _uiState.update { it.copy(presetPendingDisable = null) }
        persistPresetEnabled(key = item.key, enabled = false, fromDisableConfirm = true)
    }

    private fun presetDisableDismissed() {
        // Fires on cancel/scrim and right after confirm (dialog contract);
        // a no-op once the confirm handler has cleared the pending target.
        _uiState.update {
            if (it.presetPendingDisable == null) it else it.copy(presetPendingDisable = null)
        }
    }

    private fun presetGroupToggleRequested(group: PresetGroupUiState, enabled: Boolean) {
        if (_uiState.value.presetBusy) return
        if (!enabled) {
            // Web toggleGroup (usePresetSettings.ts:86-110): disabling a group
            // asks for confirmation first; enabling persists immediately.
            _uiState.update { it.copy(presetPendingGroupDisable = group, presetError = null) }
            return
        }
        persistPresetGroupEnabled(group = group, enabled = true, fromDisableConfirm = false)
    }

    private fun presetGroupDisableConfirmed() {
        val group = _uiState.value.presetPendingGroupDisable ?: return
        _uiState.update { it.copy(presetPendingGroupDisable = null) }
        persistPresetGroupEnabled(group = group, enabled = false, fromDisableConfirm = true)
    }

    private fun presetGroupDisableDismissed() {
        // Same dialog contract as presetDisableDismissed: a no-op once the
        // confirm handler has cleared the pending target.
        _uiState.update {
            if (it.presetPendingGroupDisable == null) {
                it
            } else {
                it.copy(presetPendingGroupDisable = null)
            }
        }
    }

    /**
     * Persists every key in [group] sequentially through the per-key
     * [setPresetEnabled] seam (company_presets rows, M8). On failure the
     * loop stops at the failing key: keys already persisted are applied
     * to the enabled set, the rest are left untouched, so state reflects
     * the persisted truth (the observed enabled-keys flow reconciles to
     * the same set) and the failure surfaces as
     * [SettingsUiState.presetError] - never a false all-applied claim.
     */
    private fun persistPresetGroupEnabled(
        group: PresetGroupUiState,
        enabled: Boolean,
        fromDisableConfirm: Boolean,
    ) {
        if (_uiState.value.presetBusy) return
        val launchingUserId = launchingUserId()
        val companyId = loadedCompanyId
        val role = _uiState.value.currentUserRole
        _uiState.update { it.copy(presetBusy = true) }
        viewModelScope.launch {
            val fallbackMessage = if (fromDisableConfirm) {
                "That change could not be saved."
            } else {
                "Could not enable this group."
            }
            if (companyId == null || role == null) {
                _uiState.update {
                    it.copy(presetBusy = false, presetError = fallbackMessage)
                }
                return@launch
            }
            val persistedKeys = mutableListOf<String>()
            var failureMessage: String? = null
            for (item in group.items) {
                val result = try {
                    requireAdmin()
                    setPresetEnabled(companyId, role, item.key, enabled)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failureMessage = e.message?.takeIf { message -> message.isNotBlank() }
                        ?: fallbackMessage
                    break
                }
                when (result) {
                    is CatalogResult.Success -> persistedKeys += item.key
                    is CatalogResult.Failure -> {
                        failureMessage = result.message.takeIf { it.isNotBlank() }
                            ?: fallbackMessage
                        break
                    }
                }
            }
            if (launchingUserId == null || !isStillSessionUser(launchingUserId)) {
                return@launch
            }
            _uiState.update { state ->
                val keys = persistedKeys.fold(state.presetEnabledKeys) { acc, key ->
                    if (enabled) acc + key else acc - key
                }
                state.copy(
                    presetBusy = false,
                    presetEnabledKeys = keys,
                    presetError = failureMessage,
                )
            }
        }
    }

    private fun persistPresetEnabled(key: String, enabled: Boolean, fromDisableConfirm: Boolean) {
        if (_uiState.value.presetBusy) return
        val launchingUserId = launchingUserId()
        val companyId = loadedCompanyId
        val role = _uiState.value.currentUserRole
        val fallbackMessage = if (fromDisableConfirm) {
            "That change could not be saved."
        } else {
            "Could not enable this preset."
        }
        if (companyId == null || role == null) {
            _uiState.update { it.copy(presetError = fallbackMessage) }
            return
        }
        _uiState.update { it.copy(presetBusy = true) }
        viewModelScope.launch {
            val result = try {
                requireAdmin()
                setPresetEnabled(companyId, role, key, enabled)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (launchingUserId == null || !isStillSessionUser(launchingUserId)) {
                    return@launch
                }
                _uiState.update {
                    it.copy(
                        presetBusy = false,
                        presetError = e.message?.takeIf { message -> message.isNotBlank() }
                            ?: fallbackMessage,
                    )
                }
                return@launch
            }
            if (launchingUserId == null || !isStillSessionUser(launchingUserId)) {
                return@launch
            }
            when (result) {
                is CatalogResult.Success -> {
                    _uiState.update { state ->
                        val keys = if (enabled) {
                            state.presetEnabledKeys + key
                        } else {
                            state.presetEnabledKeys - key
                        }
                        state.copy(presetBusy = false, presetEnabledKeys = keys, presetError = null)
                    }
                }
                is CatalogResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            presetBusy = false,
                            presetError = result.message.takeIf { message -> message.isNotBlank() }
                                ?: fallbackMessage,
                        )
                    }
                }
            }
        }
    }

    /** Web setter semantics (ReorderDefaults.tsx:22): Number(v) || 0. */
    private fun parseWebNumber(text: String): Double = text.trim().toDoubleOrNull() ?: 0.0

    /** Web number-input rendering: integral doubles print without a fraction. */
    private fun formatReorderValue(value: Double): String =
        if (value.isFinite() && value % 1.0 == 0.0) {
            value.toLong().toString()
        } else {
            value.toString()
        }

    // endregion ReorderPresets (Task 5)

    // region Categories (Task 4)
    private var categoriesJob: Job? = null

    /**
     * Collects the session company's categories. Started only from the
     * admin-and-company-known path in [loadForUser] (the ShopOwner role
     * guard), so a Restricted session never invokes the seam. Emissions
     * stop updating state once the session user changes.
     */
    private fun startCategoriesObservation(companyId: String, userId: String) {
        categoriesJob?.cancel()
        categoriesJob = viewModelScope.launch {
            observeCategories(companyId).collect { categories ->
                if (!isStillSessionUser(userId)) {
                    categoriesJob?.cancel()
                    return@collect
                }
                _uiState.update { it.copy(categories = categories) }
            }
        }
    }

    private fun categoryAddPressed() {
        val current = _uiState.value
        if (current.access != SettingsAccess.Ready) return
        if (loadedCompanyId == null) return
        _uiState.update {
            it.copy(categoryEditor = CategoryEditorState())
        }
    }

    private fun categoryEditPressed(categoryId: String) {
        val current = _uiState.value
        if (current.access != SettingsAccess.Ready) return
        val target = current.categories.firstOrNull { it.category.id == categoryId } ?: return
        _uiState.update {
            it.copy(
                categoryEditor = CategoryEditorState(
                    editingCategoryId = target.category.id,
                    draftName = target.category.name,
                ),
            )
        }
    }

    private fun categoryNameChanged(value: String) {
        _uiState.update { state ->
            val editor = state.categoryEditor ?: return@update state
            // Web clears the inline error on every keystroke (CategoryManager).
            state.copy(categoryEditor = editor.copy(draftName = value, error = null))
        }
    }

    private fun categorySavePressed() {
        val current = _uiState.value
        if (current.access != SettingsAccess.Ready) return
        val editor = current.categoryEditor ?: return
        if (editor.saving) return
        val companyId = loadedCompanyId ?: return

        val launchingUserId = launchingUserId() ?: return
        _uiState.update {
            it.copy(categoryEditor = editor.copy(saving = true, error = null))
        }
        viewModelScope.launch {
            val editingId = editor.editingCategoryId
            val draftName = editor.draftName
            val result = try {
                requireAdmin()
                if (editingId == null) {
                    createCategory(companyId, draftName)
                } else {
                    renameCategory(companyId, editingId, draftName)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CategoryResult.Failure(
                    CategoryFailure.STORAGE,
                    "Could not save category. Please try again.",
                )
            }
            if (!isStillSessionUser(launchingUserId) || loadedCompanyId != companyId) {
                return@launch
            }
            when (result) {
                is CategoryResult.Success -> {
                    _uiState.update { it.copy(categoryEditor = null) }
                }

                is CategoryResult.Failure -> {
                    _uiState.update { state ->
                        val openEditor = state.categoryEditor ?: return@update state
                        state.copy(
                            categoryEditor = openEditor.copy(
                                saving = false,
                                error = result.message,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun categoryEditorDismissed() {
        _uiState.update { it.copy(categoryEditor = null) }
    }

    private fun categoryDeletePressed(categoryId: String) {
        val current = _uiState.value
        if (current.access != SettingsAccess.Ready) return
        val target = current.categories.firstOrNull { it.category.id == categoryId } ?: return
        _uiState.update { it.copy(categoryDeleteTarget = target, categoryDeleteError = null) }
    }

    private fun categoryDeleteConfirmed() {
        val current = _uiState.value
        if (current.access != SettingsAccess.Ready) return
        // Capture before launch: the confirm dialog fires its dismiss
        // callback right after onConfirm (DS contract), which clears
        // categoryDeleteTarget while this delete is in flight.
        val target = current.categoryDeleteTarget ?: return
        val companyId = loadedCompanyId ?: return
        val launchingUserId = launchingUserId() ?: return
        viewModelScope.launch {
            val result = try {
                requireAdmin()
                deleteCategory(companyId, target.category.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CategoryResult.Failure(
                    CategoryFailure.STORAGE,
                    "Could not delete category. Please try again.",
                )
            }
            if (!isStillSessionUser(launchingUserId) || loadedCompanyId != companyId) {
                return@launch
            }
            when (result) {
                is CategoryResult.Success -> {
                    _uiState.update { state ->
                        state.copy(
                            categoryDeleteTarget = null,
                            categoryDeleteError = null,
                            categoryEditor = if (
                                state.categoryEditor?.editingCategoryId == target.category.id
                            ) {
                                null
                            } else {
                                state.categoryEditor
                            },
                        )
                    }
                }

                is CategoryResult.Failure -> {
                    // Web keeps the confirm open and renders the repository
                    // message so the user can retry or dismiss knowingly.
                    _uiState.update {
                        it.copy(
                            categoryDeleteTarget = target,
                            categoryDeleteError = result.message,
                        )
                    }
                }
            }
        }
    }

    private fun categoryDeleteDismissed() {
        _uiState.update { it.copy(categoryDeleteTarget = null, categoryDeleteError = null) }
    }
    // endregion

    // region UsersSystem (Task 6)

    /**
     * Users + System handlers (audit section 4). Repository failures
     * surface verbatim from [UserMutationResult.Failure]; only
     * [PermissionDeniedException] is remapped to friendly copy, since
     * its raw message is internal jargon. Passwords are never trimmed
     * (audit row 24) and CharArray copies are wiped after use,
     * mirroring onboarding.
     */
    private fun loadSystemInfo(userId: String) {
        systemInfoJob = viewModelScope.launch {
            val version = try {
                loadVersionName()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ""
            }
            val size = try {
                loadStorageSizeBytes()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (!isStillSessionUser(userId)) return@launch
            _uiState.update {
                it.copy(appVersionName = version, storageSizeBytes = size)
            }
        }
    }

    private fun startUsersLoad(userId: String, role: Role, companyId: String) {
        // D6: gate on an actor holding MANAGE_USERS (the Settings gate
        // already requires MANAGE_SETTINGS; both are admin-only). The
        // actor-less listUsers seam is additionally checked against the
        // mapped actor below, and entities are mapped to hash-free DTOs
        // immediately - never held in UI state or logged.
        if (!RolePermissions.allows(role, Permission.MANAGE_USERS)) return
        usersJob = viewModelScope.launch {
            try {
                listUserEntities(companyId).collect { entities ->
                    if (!isStillSessionUser(userId)) return@collect
                    if (loadedCompanyId != companyId) return@collect
                    val mapped = entities.mapNotNull { entity -> entity.toSettingsUser(userId) }
                    val actor = mapped.firstOrNull { it.id == userId }
                    if (actor == null || !actor.isActive || actor.role != Role.ADMIN) {
                        _uiState.update {
                            it.copy(
                                users = emptyList(),
                                visibleUsers = emptyList(),
                                usersMessage = PERMISSION_DENIED_MESSAGE,
                            )
                        }
                    } else {
                        _uiState.update { current ->
                            current.copy(
                                users = mapped,
                                visibleUsers = filterSettingsUsers(
                                    mapped,
                                    current.usersSearchQuery,
                                ),
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PermissionDeniedException) {
                if (isStillSessionUser(userId)) {
                    _uiState.update {
                        it.copy(
                            users = emptyList(),
                            visibleUsers = emptyList(),
                            usersMessage = PERMISSION_DENIED_MESSAGE,
                        )
                    }
                }
            } catch (e: Exception) {
                if (isStillSessionUser(userId)) {
                    _uiState.update { it.copy(usersMessage = USERS_LOAD_ERROR) }
                }
            }
        }
    }

    private fun LocalUserEntity.toSettingsUser(actorId: String): SettingsUser? {
        val parsedRole = try {
            Role.fromStorage(role)
        } catch (e: IllegalArgumentException) {
            // Unknown stored role (audit row 2): skip the row, never crash.
            return null
        }
        return SettingsUser(
            id = id,
            displayName = displayName,
            username = username,
            email = email,
            role = parsedRole,
            isActive = isActive,
            isSelf = id == actorId,
        )
    }

    private fun usersSearchChanged(query: String) {
        _uiState.update { current ->
            current.copy(
                usersSearchQuery = query,
                visibleUsers = filterSettingsUsers(current.users, query),
            )
        }
    }

    private fun findSettingsUser(userId: String): SettingsUser? =
        _uiState.value.users.firstOrNull { it.id == userId }

    private fun usersActorId(): String? {
        val session = sessionManager.state.value as? SessionState.Unlocked ?: return null
        return session.userId.takeIf { it == currentActorId }
    }

    private fun addUserOpened() {
        if (_uiState.value.usersBusy) return
        _uiState.update {
            it.copy(
                showAddUser = true,
                addUserFieldErrors = emptyMap(),
                addUserError = null,
            )
        }
    }

    private fun addUserClosed() {
        if (_uiState.value.usersBusy) return
        _uiState.update {
            it.copy(
                showAddUser = false,
                addUserForm = AddUserFormState(),
                addUserFieldErrors = emptyMap(),
                addUserError = null,
            )
        }
    }

    private fun addUserFieldChanged(field: AddUserField, value: String) {
        _uiState.update { current ->
            val form = current.addUserForm
            val updated = when (field) {
                AddUserField.DISPLAY_NAME -> form.copy(displayName = value)
                AddUserField.USERNAME -> form.copy(username = normalizeUsername(value))
                AddUserField.EMAIL -> form.copy(email = value)
                AddUserField.PASSWORD -> form.copy(password = value)
            }
            val errorKey = when (field) {
                AddUserField.DISPLAY_NAME -> "displayName"
                AddUserField.USERNAME -> "username"
                AddUserField.EMAIL -> "email"
                AddUserField.PASSWORD -> "password"
            }
            current.copy(
                addUserForm = updated,
                addUserFieldErrors = current.addUserFieldErrors - errorKey,
                addUserError = null,
            )
        }
    }

    private fun addUserRoleSelected(role: Role) {
        _uiState.update { it.copy(addUserForm = it.addUserForm.copy(role = role)) }
    }

    private fun addUserSubmitted() {
        val current = _uiState.value
        if (current.usersBusy || !current.showAddUser) return
        val form = current.addUserForm
        val username = normalizeUsername(form.username)
        val email = form.email.trim().lowercase(Locale.ROOT)
        // VM validation (audit section 4d) pre-empts the repository
        // blank-field require()s, which must never fire from the UI.
        val errors = mutableMapOf<String, String>()
        if (form.displayName.isBlank()) {
            errors["displayName"] = "Full name is required."
        }
        if (username.isEmpty()) {
            errors["username"] = "Username is required."
        }
        if (email.isEmpty()) {
            errors["email"] = "Email is required."
        } else if (!EMAIL_PATTERN.matches(email)) {
            errors["email"] = "Please enter a valid email address (e.g. user@gmail.com)."
        }
        if (form.password.length < 8) {
            errors["password"] = "Password must be at least 8 characters."
        }
        if (errors.isNotEmpty()) {
            _uiState.update {
                it.copy(addUserFieldErrors = errors, addUserError = null)
            }
            return
        }
        val actorId = usersActorId() ?: run {
            _uiState.update { it.copy(usersMessage = PERMISSION_DENIED_MESSAGE) }
            return
        }
        val draft = UserDraft(
            displayName = form.displayName.trim(),
            username = username,
            email = email,
            role = form.role,
        )
        _uiState.update {
            it.copy(usersBusy = true, addUserFieldErrors = emptyMap(), addUserError = null)
        }
        viewModelScope.launch {
            val passwordChars = form.password.toCharArray()
            var result: UserMutationResult? = null
            var permissionDenied = false
            var genericFailure = false
            try {
                requireAdmin()
                result = addUser(actorId, draft, passwordChars)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PermissionDeniedException) {
                permissionDenied = true
            } catch (e: Exception) {
                genericFailure = true
            } finally {
                passwordChars.fill('\u0000')
            }
            if (!isStillSessionUser(actorId)) return@launch
            when {
                permissionDenied -> _uiState.update {
                    it.copy(usersBusy = false, addUserError = PERMISSION_DENIED_MESSAGE)
                }

                genericFailure -> _uiState.update {
                    it.copy(usersBusy = false, addUserError = USER_STORAGE_MESSAGE)
                }

                result is UserMutationResult.Success -> _uiState.update {
                    it.copy(
                        usersBusy = false,
                        showAddUser = false,
                        addUserForm = AddUserFormState(),
                        addUserFieldErrors = emptyMap(),
                        addUserError = null,
                    )
                }

                result is UserMutationResult.Failure -> _uiState.update {
                    it.copy(usersBusy = false, addUserError = result.message)
                }
            }
        }
    }

    private fun deleteUserRequested(userId: String) {
        if (_uiState.value.usersBusy) return
        val user = findSettingsUser(userId) ?: return
        // Self-protection lives in the VM/UI (audit D2); the repository
        // has no self-delete guard - recorded repo gap.
        if (user.isSelf) {
            _uiState.update { it.copy(usersMessage = "You cannot delete your own account.") }
            return
        }
        _uiState.update {
            it.copy(
                usersSystemPendingConfirm = SettingsPendingConfirm.DeleteUser(
                    userId = user.id,
                    displayName = user.displayName,
                    username = user.username,
                ),
                usersMessage = null,
            )
        }
    }

    private fun setActiveRequested(userId: String, active: Boolean) {
        if (_uiState.value.usersBusy) return
        val user = findSettingsUser(userId) ?: return
        if (user.isSelf && !active) {
            _uiState.update { it.copy(usersMessage = "You can't deactivate your own account.") }
            return
        }
        _uiState.update {
            it.copy(
                usersSystemPendingConfirm = SettingsPendingConfirm.SetActive(
                    userId = user.id,
                    displayName = user.displayName,
                    username = user.username,
                    active = active,
                ),
                usersMessage = null,
            )
        }
    }

    private fun roleChangeRequested(userId: String) {
        if (_uiState.value.usersBusy) return
        val user = findSettingsUser(userId) ?: return
        if (user.isSelf) {
            _uiState.update {
                it.copy(usersMessage = "You can't change the role of your own account.")
            }
            return
        }
        _uiState.update {
            it.copy(
                roleChangeDraft = RoleChangeDraft(
                    userId = user.id,
                    displayName = user.displayName,
                    username = user.username,
                    currentRole = user.role,
                    selectedRole = user.role,
                ),
                usersMessage = null,
            )
        }
    }

    private fun roleChangeRoleSelected(role: Role) {
        _uiState.update { current ->
            current.roleChangeDraft?.let { draft ->
                current.copy(roleChangeDraft = draft.copy(selectedRole = role))
            } ?: current
        }
    }

    private fun roleChangeSaveRequested() {
        val current = _uiState.value
        if (current.usersBusy) return
        val draft = current.roleChangeDraft ?: return
        // Unchanged saves are a no-op (audit R8: no outbox/version churn).
        if (draft.selectedRole == draft.currentRole) return
        _uiState.update {
            it.copy(
                usersSystemPendingConfirm = SettingsPendingConfirm.RoleChange(
                    userId = draft.userId,
                    displayName = draft.displayName,
                    username = draft.username,
                    newRole = draft.selectedRole,
                ),
                roleChangeDraft = null,
            )
        }
    }

    private fun resetPasswordRequested(userId: String) {
        if (_uiState.value.usersBusy) return
        val user = findSettingsUser(userId) ?: return
        _uiState.update {
            it.copy(
                resetPasswordDraft = ResetPasswordDraft(
                    userId = user.id,
                    displayName = user.displayName,
                    username = user.username,
                ),
                usersMessage = null,
            )
        }
    }

    private fun resetPasswordSubmitted() {
        val current = _uiState.value
        if (current.usersBusy) return
        val draft = current.resetPasswordDraft ?: return
        if (draft.password.length < 8) {
            _uiState.update {
                it.copy(
                    resetPasswordDraft = draft.copy(
                        error = "Password must be at least 8 characters.",
                    ),
                )
            }
            return
        }
        val actorId = usersActorId() ?: run {
            _uiState.update {
                it.copy(usersMessage = PERMISSION_DENIED_MESSAGE, resetPasswordDraft = null)
            }
            return
        }
        _uiState.update { it.copy(usersBusy = true) }
        viewModelScope.launch {
            val passwordChars = draft.password.toCharArray()
            var result: UserMutationResult? = null
            var permissionDenied = false
            var genericFailure = false
            try {
                requireAdmin()
                result = resetUserPassword(actorId, draft.userId, passwordChars)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PermissionDeniedException) {
                permissionDenied = true
            } catch (e: Exception) {
                genericFailure = true
            } finally {
                passwordChars.fill('\u0000')
            }
            if (!isStillSessionUser(actorId)) return@launch
            when {
                permissionDenied -> _uiState.update {
                    it.copy(
                        usersBusy = false,
                        usersMessage = PERMISSION_DENIED_MESSAGE,
                        resetPasswordDraft = null,
                    )
                }

                genericFailure -> _uiState.update { state ->
                    state.copy(
                        usersBusy = false,
                        resetPasswordDraft = state.resetPasswordDraft?.copy(
                            error = USER_STORAGE_MESSAGE,
                        ),
                    )
                }

                result is UserMutationResult.Success -> _uiState.update {
                    it.copy(usersBusy = false, resetPasswordDraft = null, usersMessage = null)
                }

                result is UserMutationResult.Failure -> _uiState.update { state ->
                    state.copy(
                        usersBusy = false,
                        resetPasswordDraft = state.resetPasswordDraft?.copy(
                            error = result.message,
                        ),
                    )
                }
            }
        }
    }

    private fun confirmPendingConfirmed() {
        val pending = _uiState.value.usersSystemPendingConfirm ?: return
        when (pending) {
            SettingsPendingConfirm.SignOut -> {
                _uiState.update {
                    it.copy(usersSystemPendingConfirm = null, signOutRequested = true)
                }
            }

            is SettingsPendingConfirm.DeleteUser,
            is SettingsPendingConfirm.SetActive,
            is SettingsPendingConfirm.RoleChange,
            -> confirmUserMutation(pending)
        }
    }

    private fun confirmUserMutation(pending: SettingsPendingConfirm) {
        if (_uiState.value.usersBusy) return
        val actorId = usersActorId() ?: run {
            _uiState.update {
                it.copy(
                    usersSystemPendingConfirm = null,
                    usersMessage = PERMISSION_DENIED_MESSAGE,
                )
            }
            return
        }
        _uiState.update {
            it.copy(usersBusy = true, usersSystemPendingConfirm = null, usersMessage = null)
        }
        viewModelScope.launch {
            var result: UserMutationResult? = null
            var permissionDenied = false
            var genericFailure = false
            try {
                requireAdmin()
                result = when (pending) {
                    is SettingsPendingConfirm.DeleteUser ->
                        deleteUserByActor(actorId, pending.userId)

                    is SettingsPendingConfirm.SetActive ->
                        setUserActive(actorId, pending.userId, pending.active)

                    is SettingsPendingConfirm.RoleChange ->
                        updateUserRole(actorId, pending.userId, pending.newRole)

                    SettingsPendingConfirm.SignOut -> UserMutationResult.Success
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PermissionDeniedException) {
                permissionDenied = true
            } catch (e: Exception) {
                genericFailure = true
            }
            if (!isStillSessionUser(actorId)) return@launch
            when {
                permissionDenied -> _uiState.update {
                    it.copy(usersBusy = false, usersMessage = PERMISSION_DENIED_MESSAGE)
                }

                genericFailure -> _uiState.update {
                    it.copy(usersBusy = false, usersMessage = USER_STORAGE_MESSAGE)
                }

                result is UserMutationResult.Success -> _uiState.update {
                    it.copy(usersBusy = false, usersMessage = null)
                }

                result is UserMutationResult.Failure -> _uiState.update {
                    it.copy(usersBusy = false, usersMessage = result.message)
                }
            }
        }
    }

    private fun confirmPendingDismissed() {
        _uiState.update { it.copy(usersSystemPendingConfirm = null) }
    }

    private fun signOutRequested() {
        _uiState.update {
            it.copy(usersSystemPendingConfirm = SettingsPendingConfirm.SignOut)
        }
    }

    private fun normalizeUsername(raw: String): String =
        raw.lowercase(Locale.ROOT).filter { !it.isWhitespace() }

    // endregion UsersSystem (Task 6)

    // region ShoppiCloud (M22 T7)
    /**
     * Loads the cloud block's read-only truth from the :app seam, following
     * [loadSystemInfo]'s system-info pattern (launch, guard on the session
     * user, then a single state update). Only called from the admin-and-
     * company-known path, so an inventor never receives link data.
     */
    // region SyncStatus (M23 T9)
    /** Refresh status + conflicts together; a reload failure keeps prior truth. */
    private suspend fun refreshSyncSuspend() {
        val snapshot = try {
            syncStatus()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        // A conflicts-provider failure is distinct from an empty report: keep
        // the last known rows instead of overwriting a real conflict list.
        val rows = try {
            syncConflicts()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        _uiState.update { current ->
            val base = current.sync.copy(
                statusError = snapshot == null,
                statusLoaded = current.sync.statusLoaded || snapshot != null,
                report = rows ?: current.sync.report,
            )
            if (snapshot == null) {
                // No prior good snapshot: the UI shows an honest error instead
                // of fabricated zero counts. With a prior snapshot, counts stay.
                current.copy(sync = base)
            } else {
                current.copy(
                    sync = base.copy(
                        linkedCompanyName = snapshot.linkedCompanyName
                            ?: current.cloud.companyName.takeIf { it.isNotBlank() },
                        lastSyncedLabel = snapshot.lastSyncAtMillis?.let(::syncTimeLabel) ?: "Not synced yet",
                        lastAttemptLabel = snapshot.lastAttemptAtMillis?.let(::syncTimeLabel),
                        lastResultLabel = syncResultCopy(snapshot.lastResult),
                        pendingCount = snapshot.pendingCount,
                        conflictCount = snapshot.conflictCount,
                        suspended = snapshot.suspended || current.cloud.suspended,
                    ),
                )
            }
        }
    }

        private fun refreshSync() {
        syncJob?.cancel()
        syncJob = viewModelScope.launch { refreshSyncSuspend() }
    }

    private fun syncNowPressed() {
        val current = _uiState.value
        if (current.access != SettingsAccess.Ready || !current.cloud.linked || current.sync.busy) return
        _uiState.update { it.copy(sync = it.sync.copy(busy = true)) }
        viewModelScope.launch {
            try {
                requireAdmin()
                syncNow()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The worker contains transport faults; the stamp shows truth.
            } finally {
                // Keep busy until the post-action reload completes (one-shot guard).
                refreshSyncSuspend()
                _uiState.update { it.copy(sync = it.sync.copy(busy = false)) }
            }
        }
    }

    private fun runSyncAction(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                requireAdmin()
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A failed action never clears existing state; the stamp refreshes.
            } finally {
                refreshSync()
            }
        }
    }

    private fun requestSyncConfirm(opId: String, kind: SyncPendingConfirmKind) {
        _uiState.update {
            it.copy(sync = it.sync.copy(pendingConfirm = SyncPendingConfirm(opId, kind)))
        }
    }

    private fun syncConfirmConfirmed() {
        val confirm = _uiState.value.sync.pendingConfirm ?: return
        _uiState.update { it.copy(sync = it.sync.copy(pendingConfirm = null)) }
        runSyncAction {
            when (confirm.kind) {
                SyncPendingConfirmKind.DISCARD -> discardUpload(confirm.opId)
                SyncPendingConfirmKind.USE_CLOUD -> if (!resolveVersionConflict(confirm.opId)) {
                    _uiState.update { state ->
                        if (!state.sync.reportOpen || state.sync.pendingConfirm != null) state
                        else state.copy(sync = state.sync.copy(pendingConfirm = confirm.copy(retry = true)))
                    }
                }
            }
        }
    }

    private fun syncRow(opId: String) = _uiState.value.sync.report.firstOrNull { it.opId == opId }

    private fun syncRenumberPressed(opId: String) {
        val row = syncRow(opId) ?: return
        runSyncAction { openInvoiceRenumber(row.entityId) }
    }
    // endregion SyncStatus (M23 T9)
    private fun loadCloudState(userId: String) {
        cloudJob?.cancel()
        cloudJob = viewModelScope.launch {
            val snapshot = try {
                loadCloudLink()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CloudLinkSnapshot()
            }
            if (!isStillSessionUser(userId)) return@launch
            val status = snapshot.status?.lowercase(Locale.ROOT)
            val suspended = status == "suspended" || status == "archived"
            _uiState.update { current ->
                current.copy(
                    cloud = SettingsCloudState(
                        configured = snapshot.configured,
                        // Fail closed: an unconfigured build never surfaces a
                        // link (not even a stale one) in state or UI.
                        linked = snapshot.configured && snapshot.linked,
                        companyName = current.company?.name.orEmpty(),
                        email = if (snapshot.configured) snapshot.email else null,
                        suspended = snapshot.configured && suspended,
                    ),
                )
            }
            if (_uiState.value.cloud.linked) refreshSync()
        }
    }

    /** One-shot entry request; :app hosts the SETTINGS_REPLACE cloud flow. */
    private fun cloudSignInRequested() {
        val current = _uiState.value
        if (current.access != SettingsAccess.Ready || !current.cloud.visible) return
        _uiState.update { it.copy(cloudSignInRequested = true) }
    }

    /**
     * C7: the repository attempts a server revoke then clears the encrypted
     * session regardless. The VM lands unlinked either way (even if the seam
     * throws) and flags an honest offline notice when the revoke did not
     * reach the server. Local shop data, unlock and last-user row are not
     * touched here.
     */
    private fun cloudSignOutRequested() {
        val current = _uiState.value
        if (current.access != SettingsAccess.Ready) return
        if (!current.cloud.linked || current.cloud.busy) return
        val launchingUserId = launchingUserId() ?: return
        _uiState.update { it.copy(cloud = it.cloud.copy(busy = true)) }
        viewModelScope.launch {
            try {
                requireAdmin()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isStillSessionUser(launchingUserId)) {
                    _uiState.update { it.copy(cloud = it.cloud.copy(busy = false)) }
                }
                return@launch
            }
            val revokeFailed = try {
                !cloudSignOut()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                true
            }
            if (!isStillSessionUser(launchingUserId)) return@launch
            _uiState.update { state ->
                state.copy(
                    cloud = state.cloud.copy(
                        linked = false,
                        email = null,
                        suspended = false,
                        busy = false,
                        message = if (revokeFailed) CLOUD_OFFLINE_SIGNOUT_NOTICE else null,
                    ),
                )
            }
        }
    }
    // endregion ShoppiCloud (M22 T7)

    // region BackupRestore (M20 T5)
    private fun backupExportClicked() {
        _uiState.update { current ->
            when (current.backupState) {
                is BackupUiState.Idle, is BackupUiState.Message ->
                    current.copy(backupState = BackupUiState.ExportPassphrase(null))

                else -> current
            }
        }
    }

    private fun backupRestoreClicked() {
        _uiState.update { current ->
            when (current.backupState) {
                is BackupUiState.Idle, is BackupUiState.Message ->
                    current.copy(backupState = BackupUiState.Idle)

                else -> current
            }
        }
    }

    private fun backupExportPassphraseConfirmed(passphrase: String, confirmation: String) {
        if (_uiState.value.backupState !is BackupUiState.ExportPassphrase) return
        val error = backupPassphraseError(passphrase, confirmation)
        if (error != null) {
            _uiState.update {
                it.copy(backupState = BackupUiState.ExportPassphrase(error))
            }
            return
        }
        val role = _uiState.value.currentUserRole
        if (role == null) {
            _uiState.update {
                it.copy(backupState = BackupUiState.Message(BACKUP_EXPORT_FAILURE_MESSAGE))
            }
            return
        }
        val destFile = backupTempFile()
        val authorize = requireAdmin
        _uiState.update { it.copy(backupState = BackupUiState.Exporting) }
        backupJob?.cancel()
        backupJob = viewModelScope.launch {
            try {
                authorize()
                val manifest = backupExport(role, passphrase, destFile)
                authorize()
                _uiState.update {
                    it.copy(
                        backupState = BackupUiState.ExportReady(
                            destFile,
                            backupFileName(manifest.createdAtEpochMillis),
                            authorize,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                deleteQuietly(destFile)
                throw e
            } catch (e: BackupException) {
                deleteQuietly(destFile)
                _uiState.update {
                    it.copy(
                        backupState = BackupUiState.Message(
                            e.message ?: BACKUP_EXPORT_FAILURE_MESSAGE,
                        ),
                    )
                }
            } catch (e: PermissionDeniedException) {
                deleteQuietly(destFile)
                _uiState.update {
                    it.copy(backupState = BackupUiState.Message(BACKUP_EXPORT_FAILURE_MESSAGE))
                }
            } catch (e: Exception) {
                deleteQuietly(destFile)
                _uiState.update {
                    it.copy(backupState = BackupUiState.Message(BACKUP_EXPORT_FAILURE_MESSAGE))
                }
            }
        }
    }

    private fun backupFileChosen(file: File) {
        if (_uiState.value.access != SettingsAccess.Ready) {
            deleteQuietly(file)
            return
        }
        _uiState.update { current ->
            when (current.backupState) {
                is BackupUiState.Idle, is BackupUiState.Message -> {
                    pendingPickFile = file
                    current.copy(backupState = BackupUiState.RestorePassphrase(file, null))
                }

                else -> current
            }
        }
    }

    private fun backupPassphraseConfirmed(passphrase: String) {
        val passphraseState = _uiState.value.backupState as? BackupUiState.RestorePassphrase
            ?: return
        if (backupJob?.isActive == true) return
        backupJob = viewModelScope.launch {
            try {
                val authorize = requireAdmin
                authorize()
                val verified = backupInspect(passphraseState.file, passphrase)
                try {
                    authorize()
                } catch (e: Exception) {
                    discardQuietly(verified)
                    throw e
                }
                val currentCompanyId = loadedCompanyId
                val replaceWarning =
                    currentCompanyId != null && verified.companyId != currentCompanyId
                _uiState.update { current ->
                    if (current.backupState is BackupUiState.RestorePassphrase) {
                        current.copy(
                            backupState = BackupUiState.RestoreConfirm(
                                verified,
                                passphrase,
                                replaceWarning,
                            ),
                        )
                    } else {
                        current
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackupException) {
                // R8 mirror (onboarding): retain the pick temp so a corrected
                // passphrase can retry; deleted only on dismiss/install hand-off.
                _uiState.update { current ->
                    if (current.backupState is BackupUiState.RestorePassphrase) {
                        current.copy(
                            backupState = BackupUiState.RestorePassphrase(
                                passphraseState.file,
                                e.message ?: BACKUP_RESTORE_FAILURE_MESSAGE,
                            ),
                        )
                    } else {
                        current
                    }
                }
            } catch (e: Exception) {
                // R8 mirror: retain the pick temp for passphrase retry.
                _uiState.update { current ->
                    if (current.backupState is BackupUiState.RestorePassphrase) {
                        current.copy(
                            backupState = BackupUiState.RestorePassphrase(
                                passphraseState.file,
                                BACKUP_RESTORE_FAILURE_MESSAGE,
                            ),
                        )
                    } else {
                        current
                    }
                }
            }
        }
    }

    private fun backupInstallConfirmed() {
        val confirm = _uiState.value.backupState as? BackupUiState.RestoreConfirm ?: return
        val role = _uiState.value.currentUserRole
        if (role == null) {
            // Refuse in the VM: the repository is never called without
            // the resolved current role (Settings path).
            discardQuietly(confirm.verified)
            deletePendingPickFile()
            _uiState.update {
                it.copy(backupState = BackupUiState.Message(BACKUP_RESTORE_FAILURE_MESSAGE))
            }
            return
        }
        _uiState.update { it.copy(backupState = BackupUiState.Working) }
        val authorize = requireAdmin
        backupJob?.cancel()
        backupJob = viewModelScope.launch {
            try {
                authorize()
                when (backupInstall(confirm.verified, confirm.passphrase, role)) {
                    InstallOutcome.INSTALLED_RESTARTING -> Unit
                }
                deletePendingPickFile()
                _uiState.update { it.copy(backupState = BackupUiState.Idle) }
            } catch (e: CancellationException) {
                discardQuietly(confirm.verified)
                deletePendingPickFile()
                throw e
            } catch (e: BackupException) {
                discardQuietly(confirm.verified)
                deletePendingPickFile()
                _uiState.update {
                    it.copy(
                        backupState = BackupUiState.Message(
                            e.message ?: BACKUP_RESTORE_FAILURE_MESSAGE,
                        ),
                    )
                }
            } catch (e: Exception) {
                discardQuietly(confirm.verified)
                deletePendingPickFile()
                _uiState.update {
                    it.copy(backupState = BackupUiState.Message(BACKUP_RESTORE_FAILURE_MESSAGE))
                }
            }
        }
    }

    private fun backupDismissed() {
        when (val state = _uiState.value.backupState) {
            is BackupUiState.Exporting, is BackupUiState.Working -> Unit
            is BackupUiState.ExportPassphrase -> {
                backupJob?.cancel()
                _uiState.update { it.copy(backupState = BackupUiState.Idle) }
            }

            is BackupUiState.ExportReady -> {
                backupJob?.cancel()
                deleteQuietly(state.file)
                _uiState.update { it.copy(backupState = BackupUiState.Idle) }
            }

            is BackupUiState.RestorePassphrase -> {
                backupJob?.cancel()
                deleteQuietly(state.file)
                if (pendingPickFile == state.file) pendingPickFile = null
                _uiState.update { it.copy(backupState = BackupUiState.Idle) }
            }

            is BackupUiState.RestoreConfirm -> {
                backupJob?.cancel()
                discardQuietly(state.verified)
                deletePendingPickFile()
                _uiState.update { it.copy(backupState = BackupUiState.Idle) }
            }

            is BackupUiState.Message -> {
                _uiState.update { it.copy(backupState = BackupUiState.Idle) }
            }

            is BackupUiState.Idle -> Unit
        }
    }

    private fun backupExportWritten() {
        val ready = _uiState.value.backupState as? BackupUiState.ExportReady ?: return
        deleteQuietly(ready.file)
        _uiState.update {
            it.copy(backupState = BackupUiState.Message(BACKUP_EXPORT_SUCCESS_MESSAGE))
        }
    }

    private fun backupExportWriteFailed() {
        val ready = _uiState.value.backupState as? BackupUiState.ExportReady ?: return
        deleteQuietly(ready.file)
        _uiState.update {
            it.copy(backupState = BackupUiState.Message(BACKUP_EXPORT_FAILURE_MESSAGE))
        }
    }

    private fun backupRestoreCopyFailed() {
        _uiState.update { current ->
            when (current.backupState) {
                is BackupUiState.Idle, is BackupUiState.Message ->
                    current.copy(backupState = BackupUiState.Message(BACKUP_RESTORE_FAILURE_MESSAGE))

                else -> current
            }
        }
    }

    private fun cleanupBackupForAccessTransition() {
        when (val state = _uiState.value.backupState) {
            is BackupUiState.RestoreConfirm -> discardQuietly(state.verified)
            is BackupUiState.ExportReady -> deleteQuietly(state.file)
            else -> Unit
        }
        deletePendingPickFile()
    }

    private fun deleteQuietly(file: File) {
        try {
            file.delete()
        } catch (e: Exception) {
            // Best-effort temp cleanup; never fail the flow on it.
        }
    }

    private fun discardQuietly(verified: VerifiedBackup) {
        try {
            backupDiscard(verified)
        } catch (e: Exception) {
            // Best-effort candidate cleanup.
        }
    }

    private fun deletePendingPickFile() {
        pendingPickFile?.let { deleteQuietly(it) }
        pendingPickFile = null
    }
    // endregion BackupRestore (M20 T5)

    private companion object {
        const val TAB_KEY = "activeTab"
        const val GENERIC_SAVE_ERROR = "Could not save store details. Please try again."
        const val USER_STORAGE_MESSAGE = "Could not save user. Please try again."
        const val PERMISSION_DENIED_MESSAGE = "You don't have permission to manage users."
        const val USERS_LOAD_ERROR = "Could not load users. Please try again."
        val EMAIL_PATTERN = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

        fun storageUserFailure(): UserMutationResult =
            UserMutationResult.Failure(UserFailure.STORAGE, USER_STORAGE_MESSAGE)
    }
}
