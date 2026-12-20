package com.shoppi.feature.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.onboarding.FinishOnboardingResult
import com.shoppi.data.onboarding.OnboardingDraft
import com.shoppi.data.backup.BackupException
import com.shoppi.data.backup.BackupRepository
import com.shoppi.data.backup.InstallOutcome
import com.shoppi.data.backup.MAX_BACKUP_DATABASE_BYTES
import com.shoppi.data.backup.VerifiedBackup
import com.shoppi.data.onboarding.OnboardingRepository
import com.shoppi.model.auth.Role
import com.shoppi.model.gst.IndianStates
import com.shoppi.model.numbering.sanitizeInvoiceNoInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * ViewModel for the first-run onboarding flow.
 *
 * The public constructor takes the [OnboardingRepository] per the Task 3
 * brief. [OnboardingRepository] is final and needs a real encrypted
 * database, so tests cannot substitute a fake repository; the internal
 * primary constructor therefore takes load/save/clear/finish lambdas and
 * the public constructor delegates to it with repository method
 * references (the LoginViewModel seam pattern from :feature:auth).
 *
 * Behaviour, mirroring the web counterparts (see task report):
 * - Init loads any saved draft into state; the step stays Welcome and
 *   passwords (never stored in a draft) always restore empty. If the
 *   user edits fields before a slow load completes, the loaded draft is
 *   not applied over those edits (they are already persisted via
 *   saveDraft and stay authoritative); [OnboardingEvent.Started] likewise
 *   never triggers a second load. 
 * - Every accepted field change persists the draft through saveDraft,
 *   excluding both password fields (OnboardingDraft carries none).
 * - Continue validates the current step with the exact web rules and
 *   error texts from src/lib/company-details.ts (store details,
 *   pattern-only GSTIN, prefix at most 6 alphanumeric characters) and
 *   src/lib/admin-provisioning.ts, narrowed to the Task 3 brief for the
 *   Android-only AdminAccount step (non-blank username/e-mail, e-mail
 *   pattern, password at least 8 characters, confirmation match).
 *   ProductTypes always advances (default MIXED mirrors the web
 *   shopTypeToRecord fallback in src/lib/onboarding-steps.ts).
 * - Finish revalidates store and admin, builds the draft (blank
 *   optionals become null, prefix sanitized and blank becomes INV),
 *   calls finish with a password CharArray wiped in a finally block,
 *   and moves to Done only on Success.
 * - First-run restore (M20 T6, spec 5.4): actor-less backup restore over
 *   the backup seams below. R8: a failed passphrase inspect keeps the
 *   picked temp for retry; the pick is deleted only on dismiss or a
 *   successful install hand-off. Copy-phase busy is single-flight and is
 *   cleared on success, failure (including an oversized pick), and cancel.
 */
class OnboardingViewModel internal constructor(
    private val loadDraft: suspend () -> OnboardingDraft?,
    private val saveDraft: suspend (OnboardingDraft) -> Unit,
    private val clearDraft: suspend () -> Unit,
    private val finish: suspend (OnboardingDraft, CharArray) -> FinishOnboardingResult,
    // region BackupRestore (M20 T6) seams; defaults keep earlier tests compiling.
    private val backupInspect: suspend (File, String) -> VerifiedBackup =
        { _, _ -> throw BackupException.InvalidBackup() },
    private val backupInstall: suspend (VerifiedBackup, String, Role?) -> InstallOutcome =
        { _, _, _ -> throw BackupException.InvalidBackup() },
    private val backupDiscard: (VerifiedBackup) -> Unit = {},
    private val consumeBackupNotice: suspend () -> String? = { null },
    // Single-flight probe: invoked only when a restore pick is accepted.
    private val onRestorePickAccepted: () -> Unit = {},
    // Backup-domain bound, exposed so the screen's streaming copy uses the
    // same value the VM and BackupRepository enforce. Injectable for tests.
    internal val restoreMaxBytes: Long = MAX_BACKUP_DATABASE_BYTES,
    // endregion BackupRestore (M20 T6)
) : ViewModel() {

    constructor(
        onboardingRepository: OnboardingRepository,
        backupRepository: BackupRepository,
    ) : this(
        loadDraft = onboardingRepository::loadDraft,
        saveDraft = onboardingRepository::saveDraft,
        clearDraft = onboardingRepository::clearDraft,
        finish = onboardingRepository::finish,
        backupInspect = backupRepository::inspectBackup,
        backupInstall = backupRepository::installVerifiedBackup,
        backupDiscard = backupRepository::discardCandidate,
        consumeBackupNotice = backupRepository::consumePendingRestoreNotice,
    )

    private val _uiState = MutableStateFlow(OnboardingUiState())
    val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

    private var draftLoadStarted = false
    private var draftLoaded = false

    // Set by any accepted field edit. While the init load is still in
    // flight, edits already persisted via saveDraft must win over the
    // stale draft the load eventually returns.
    private var editedBeforeDraftLoad = false

    // region BackupRestore (M20 T6)
    private var backupJob: Job? = null
    private var pendingPickFile: File? = null
    // endregion BackupRestore (M20 T6)

    init {
        loadDraftOnce()
        consumeRestoreNoticeOnce()
    }

    fun onEvent(event: OnboardingEvent) {
        when (event) {
            OnboardingEvent.Started -> loadDraftOnce()
            is OnboardingEvent.StoreDetailsChanged -> storeDetailsChanged(event)
            is OnboardingEvent.AdminAccountChanged -> adminAccountChanged(event)
            is OnboardingEvent.ShopTypeSelected -> shopTypeSelected(event)
            OnboardingEvent.ContinuePressed -> continuePressed()
            OnboardingEvent.BackPressed -> backPressed()
            OnboardingEvent.FinishPressed -> finishPressed()
            // region BackupRestore (M20 T6)
            is OnboardingEvent.RestoreFileChosen -> restoreFileChosen(event.file)
            is OnboardingEvent.RestorePassphraseConfirmed ->
                restorePassphraseConfirmed(event.passphrase)

            OnboardingEvent.RestoreInstallConfirmed -> restoreInstallConfirmed()
            OnboardingEvent.RestoreDismissed -> restoreDismissed()
            OnboardingEvent.RestorePickCancelled -> _uiState.update {
                it.copy(restoreBusy = false)
            }

            OnboardingEvent.RestoreFileTooLarge -> restoreFileTooLarge()
            OnboardingEvent.RestoreMessageDismissed -> {
                _uiState.update { it.copy(restoreMessage = null) }
            }

            OnboardingEvent.RestoreCopyFailed -> restoreCopyFailed()
            // The busy single-flight is entered here, synchronously with the
            // click and BEFORE the SAF copy starts. The screen additionally
            // latches the click locally to cover the recomposition gap.
            // RestoreFileChosen/TooLarge/Cancelled/CopyFailed carry outcomes.
            // A pending restoreMessage survives the click so a picker cancel
            // stays a quiet no-op.
            OnboardingEvent.RestoreBackupClicked -> beginRestorePick()
            // endregion BackupRestore (M20 T6)
            // Handled by OnboardingRoute, which maps it to onFinished.
            OnboardingEvent.DoneSignInPressed -> Unit
        }
    }

    private fun loadDraftOnce() {
        if (draftLoadStarted || draftLoaded) return
        draftLoadStarted = true
        viewModelScope.launch {
            val draft = try {
                loadDraft()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failed draft load must not block onboarding; start empty.
                null
            }
            draftLoaded = true
            if (draft != null && !editedBeforeDraftLoad) {
                _uiState.update { current ->
                    // Step stays Welcome; passwords stay empty (not in drafts).
                    current.copy(
                        companyName = draft.companyName,
                        gstin = draft.gstin.orEmpty(),
                        phone = draft.phone.orEmpty(),
                        email = draft.email.orEmpty(),
                        addressLine1 = draft.addressLine1.orEmpty(),
                        addressLine2 = draft.addressLine2.orEmpty(),
                        city = draft.city.orEmpty(),
                        state = draft.state.orEmpty(),
                        stateCode = draft.stateCode.orEmpty(),
                        pincode = draft.pincode.orEmpty(),
                        invoicePrefix = draft.invoicePrefix.ifBlank { "INV" },
                        shopType = draft.shopType,
                        adminDisplayName = draft.adminDisplayName,
                        adminUsername = draft.adminUsername,
                        adminEmail = draft.adminEmail,
                    )
                }
            }
        }
    }

    private fun storeDetailsChanged(event: OnboardingEvent.StoreDetailsChanged) {
        editedBeforeDraftLoad = true
        // Mirror web canonicalizeDetailsStateCode (src/lib/onboarding-steps.ts):
        // a canonical state name owns the code, whatever was typed for it.
        val canonicalCode = IndianStates.codeForState(event.state)
        val stateCode = canonicalCode ?: event.stateCode
        _uiState.update { current ->
            current.copy(
                companyName = event.name,
                gstin = event.gstin,
                phone = event.phone,
                email = event.email,
                addressLine1 = event.addressLine1,
                addressLine2 = event.addressLine2,
                city = event.city,
                state = event.state,
                stateCode = stateCode,
                pincode = event.pincode,
                invoicePrefix = event.invoicePrefix,
                fieldErrors = current.fieldErrors - STORE_FIELD_KEYS,
            )
        }
        persistDraft()
    }

    private fun adminAccountChanged(event: OnboardingEvent.AdminAccountChanged) {
        editedBeforeDraftLoad = true
        _uiState.update { current ->
            current.copy(
                adminDisplayName = event.displayName,
                adminUsername = event.username,
                adminEmail = event.email,
                adminPassword = event.password,
                adminPasswordConfirm = event.confirmPassword,
                fieldErrors = current.fieldErrors - ADMIN_FIELD_KEYS,
            )
        }
        persistDraft()
    }

    private fun shopTypeSelected(event: OnboardingEvent.ShopTypeSelected) {
        editedBeforeDraftLoad = true
        _uiState.update { it.copy(shopType = event.shopType) }
        persistDraft()
    }

    private fun persistDraft() {
        val draft = draftFromState(_uiState.value)
        viewModelScope.launch {
            try {
                saveDraft(draft)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Draft persistence is best-effort within the session: in-memory
                // state remains authoritative until the next accepted change.
            }
        }
    }

    private fun continuePressed() {
        val current = _uiState.value
        when (current.step) {
            OnboardingStep.Welcome -> _uiState.update {
                it.copy(step = OnboardingStep.StoreDetails, fieldErrors = emptyMap(), finishError = null)
            }

            OnboardingStep.StoreDetails -> {
                val errors = validateStoreDetails(current)
                if (errors.isNotEmpty()) {
                    _uiState.update { it.copy(fieldErrors = errors) }
                } else {
                    _uiState.update {
                        it.copy(
                            step = OnboardingStep.AdminAccount,
                            fieldErrors = emptyMap(),
                            finishError = null,
                        )
                    }
                    persistDraft()
                }
            }

            OnboardingStep.AdminAccount -> {
                val errors = validateAdminAccount(current)
                if (errors.isNotEmpty()) {
                    _uiState.update { it.copy(fieldErrors = errors) }
                } else {
                    _uiState.update {
                        it.copy(
                            step = OnboardingStep.ProductTypes,
                            fieldErrors = emptyMap(),
                            finishError = null,
                        )
                    }
                    persistDraft()
                }
            }

            OnboardingStep.ProductTypes -> {
                _uiState.update {
                    it.copy(step = OnboardingStep.Review, fieldErrors = emptyMap(), finishError = null)
                }
                persistDraft()
            }

            OnboardingStep.Review, OnboardingStep.Done -> Unit
        }
    }

    private fun backPressed() {
        // Root steps and a finishing wizard do not consume system/predictive
        // Back; the screen's BackHandler uses the same guard.
        if (!_uiState.value.canGoBack()) return
        val previous = when (_uiState.value.step) {
            OnboardingStep.StoreDetails -> OnboardingStep.Welcome
            OnboardingStep.AdminAccount -> OnboardingStep.StoreDetails
            OnboardingStep.ProductTypes -> OnboardingStep.AdminAccount
            OnboardingStep.Review -> OnboardingStep.ProductTypes
            OnboardingStep.Welcome, OnboardingStep.Done -> return
        }
        _uiState.update { it.copy(step = previous, fieldErrors = emptyMap(), finishError = null) }
    }

    private fun finishPressed() {
        val current = _uiState.value
        if (current.loading) return

        val errors = validateStoreDetails(current) + validateAdminAccount(current)
        if (errors.isNotEmpty()) {
            _uiState.update { it.copy(fieldErrors = errors, finishError = null) }
            return
        }

        val draft = draftFromState(current)
        _uiState.update { it.copy(loading = true, fieldErrors = emptyMap(), finishError = null) }

        // UiState keeps the password as a String per the brief; convert to a
        // CharArray for the repository call and wipe our copy afterwards.
        // OnboardingRepository does not clear the caller's array.
        val password = current.adminPassword.toCharArray()

        viewModelScope.launch {
            val result = try {
                finish(draft, password)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(loading = false, finishError = GENERIC_FINISH_ERROR) }
                return@launch
            } finally {
                password.fill('\u0000')
            }

            when (result) {
                is FinishOnboardingResult.Success -> _uiState.update {
                    it.copy(
                        step = OnboardingStep.Done,
                        loading = false,
                        finishedUserId = result.userId,
                        adminPassword = "",
                        adminPasswordConfirm = "",
                        fieldErrors = emptyMap(),
                        finishError = null,
                    )
                }

                is FinishOnboardingResult.Failure -> _uiState.update {
                    it.copy(loading = false, finishError = result.message)
                }
            }
        }
    }

    // region BackupRestore (M20 T6)

    private fun consumeRestoreNoticeOnce() {
        viewModelScope.launch {
            val notice = try {
                consumeBackupNotice()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (notice != null) {
                _uiState.update { it.copy(restoreMessage = notice) }
            }
        }
    }

    /** Enter copy-phase busy once; duplicate clicks while busy are ignored. */
    private fun beginRestorePick() {
        val current = _uiState.value
        if (current.restoreBusy || current.restoreState !is OnboardingRestoreState.Idle) return
        _uiState.update { it.copy(restoreBusy = true) }
        onRestorePickAccepted()
    }

    private fun restoreFileTooLarge() {
        _uiState.update { current ->
            if (current.restoreState is OnboardingRestoreState.Idle) {
                current.copy(
                    restoreBusy = false,
                    restoreMessage = ONBOARDING_RESTORE_TOO_LARGE_MESSAGE,
                )
            } else {
                current.copy(restoreBusy = false)
            }
        }
    }

    private fun restoreFileChosen(file: File) {
        // Defensive cap for direct callers; the streaming copy uses the same
        // [restoreMaxBytes] bound. Oversized picks are rejected with the
        // backup-domain message, their temp deleted, and busy cleared. A
        // non-Idle state is never forced back to Idle by a stray pick.
        if (file.length() > restoreMaxBytes) {
            if (!isOwnedPick(file)) deleteQuietly(file)
            if (pendingPickFile == file &&
                _uiState.value.restoreState is OnboardingRestoreState.Idle
            ) {
                pendingPickFile = null
            }
            _uiState.update { current ->
                if (current.restoreState is OnboardingRestoreState.Idle) {
                    current.copy(
                        restoreBusy = false,
                        restoreMessage = ONBOARDING_RESTORE_TOO_LARGE_MESSAGE,
                    )
                } else {
                    current.copy(restoreBusy = false)
                }
            }
            return
        }
        _uiState.update { current ->
            if (current.restoreState is OnboardingRestoreState.Idle) {
                pendingPickFile?.takeIf { it != file }?.let { deleteQuietly(it) }
                pendingPickFile = file
                current.copy(
                    restoreState = OnboardingRestoreState.Passphrase(file, null),
                    restoreMessage = null,
                    restoreBusy = false,
                )
            } else {
                // Terminal non-Idle success: the pick is not adopted, so
                // delete it unless it is the file already owned by the flow.
                if (!isOwnedPick(file, current.restoreState)) deleteQuietly(file)
                current.copy(restoreBusy = false)
            }
        }
    }

    /** True if [file] is the pick already adopted by the active restore. */
    private fun isOwnedPick(
        file: File,
        state: OnboardingRestoreState = _uiState.value.restoreState,
    ): Boolean = pendingPickFile == file || when (state) {
        is OnboardingRestoreState.Passphrase -> state.file == file
        is OnboardingRestoreState.Confirm -> state.pickFile == file
        else -> false
    }

    private fun restorePassphraseConfirmed(passphrase: String) {
        val passphraseState = _uiState.value.restoreState as? OnboardingRestoreState.Passphrase
            ?: return
        if (backupJob?.isActive == true) return
        backupJob = viewModelScope.launch {
            try {
                val verified = backupInspect(passphraseState.file, passphrase)
                _uiState.update { current ->
                    if (current.restoreState is OnboardingRestoreState.Passphrase) {
                        current.copy(
                            restoreState = OnboardingRestoreState.Confirm(
                                verified,
                                passphrase,
                                pickFile = passphraseState.file,
                            ),
                        )
                    } else {
                        current
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackupException) {
                // R8: the pick temp is retained so the user can retry a
                // corrected passphrase; the candidate discard is NOT called.
                _uiState.update { current ->
                    if (current.restoreState is OnboardingRestoreState.Passphrase) {
                        current.copy(
                            restoreState = OnboardingRestoreState.Passphrase(
                                passphraseState.file,
                                e.message ?: ONBOARDING_RESTORE_FAILURE_MESSAGE,
                            ),
                        )
                    } else {
                        current
                    }
                }
            } catch (e: Exception) {
                _uiState.update { current ->
                    if (current.restoreState is OnboardingRestoreState.Passphrase) {
                        current.copy(
                            restoreState = OnboardingRestoreState.Passphrase(
                                passphraseState.file,
                                ONBOARDING_RESTORE_FAILURE_MESSAGE,
                            ),
                        )
                    } else {
                        current
                    }
                }
            }
        }
    }

    private fun restoreInstallConfirmed() {
        val confirm = _uiState.value.restoreState as? OnboardingRestoreState.Confirm ?: return
        val pickFile = confirm.pickFile ?: pendingPickFile
        _uiState.update { it.copy(restoreState = OnboardingRestoreState.Working) }
        backupJob?.cancel()
        backupJob = viewModelScope.launch {
            try {
                // Actor-less first-run path: the repository guard permits
                // a null role only before onboarding completes.
                when (backupInstall(confirm.verified, confirm.passphrase, null)) {
                    InstallOutcome.INSTALLED_RESTARTING -> Unit
                }
                deletePendingPickFile()
                _uiState.update { it.copy(restoreState = OnboardingRestoreState.Idle) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackupException) {
                // Pre-close refusal: candidate discarded, pick retained;
                // return to Passphrase so re-inspect can proceed (the
                // discarded candidate must not be re-installed from Confirm).
                discardQuietly(confirm.verified)
                val message = e.message ?: ONBOARDING_RESTORE_FAILURE_MESSAGE
                if (pickFile != null) pendingPickFile = pickFile
                _uiState.update {
                    if (pickFile != null) {
                        it.copy(restoreState = OnboardingRestoreState.Passphrase(pickFile, message))
                    } else {
                        it.copy(
                            restoreState = OnboardingRestoreState.Confirm(
                                confirm.verified,
                                confirm.passphrase,
                                error = message,
                                pickFile = pickFile,
                            ),
                        )
                    }
                }
            } catch (e: Exception) {
                discardQuietly(confirm.verified)
                if (pickFile != null) pendingPickFile = pickFile
                _uiState.update {
                    if (pickFile != null) {
                        it.copy(
                            restoreState = OnboardingRestoreState.Passphrase(
                                pickFile,
                                ONBOARDING_RESTORE_FAILURE_MESSAGE,
                            ),
                        )
                    } else {
                        it.copy(
                            restoreState = OnboardingRestoreState.Confirm(
                                confirm.verified,
                                confirm.passphrase,
                                error = ONBOARDING_RESTORE_FAILURE_MESSAGE,
                                pickFile = pickFile,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun restoreDismissed() {
        when (val state = _uiState.value.restoreState) {
            // Working is non-cancellable: dismiss is ignored.
            is OnboardingRestoreState.Working -> Unit
            is OnboardingRestoreState.Passphrase -> {
                backupJob?.cancel()
                deleteQuietly(state.file)
                if (pendingPickFile == state.file) pendingPickFile = null
                _uiState.update {
                    it.copy(restoreState = OnboardingRestoreState.Idle, restoreBusy = false)
                }
            }

            is OnboardingRestoreState.Confirm -> {
                backupJob?.cancel()
                discardQuietly(state.verified)
                deletePendingPickFile()
                _uiState.update {
                    it.copy(restoreState = OnboardingRestoreState.Idle, restoreBusy = false)
                }
            }

            is OnboardingRestoreState.Idle -> _uiState.update {
                it.copy(restoreBusy = false)
            }
        }
    }

    private fun restoreCopyFailed() {
        _uiState.update { current ->
            if (current.restoreState is OnboardingRestoreState.Idle) {
                current.copy(
                    restoreMessage = ONBOARDING_RESTORE_FAILURE_MESSAGE,
                    restoreBusy = false,
                )
            } else {
                current.copy(restoreBusy = false)
            }
        }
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
    // endregion BackupRestore (M20 T6)

    /**
     * Builds the persisted/completed draft from state. Blank optionals
     * become null (web cleanCompanyPart + store-null rule); the invoice
     * prefix is sanitized, upper-cased to A-Z0-9, capped at the web
     * 6-character maximum, and blank becomes INV (web
     * normalizeInvoicePrefix in src/lib/company-details.ts, with the
     * short-circuit sanitize step from :core:model's
     * sanitizeInvoiceNoInput per the Task 3 brief).
     */
    private fun draftFromState(state: OnboardingUiState): OnboardingDraft {
        val canonicalCode = IndianStates.codeForState(state.state)
        return OnboardingDraft(
            companyName = state.companyName.trim(),
            gstin = state.gstin.trim().uppercase(Locale.ROOT).ifBlank { null },
            phone = state.phone.trim().ifBlank { null },
            email = state.email.trim().ifBlank { null },
            addressLine1 = state.addressLine1.trim().ifBlank { null },
            addressLine2 = state.addressLine2.trim().ifBlank { null },
            city = state.city.trim().ifBlank { null },
            state = state.state.trim().ifBlank { null },
            stateCode = (canonicalCode ?: state.stateCode).trim().ifBlank { null },
            pincode = state.pincode.trim().ifBlank { null },
            invoicePrefix = normalizedInvoicePrefix(state.invoicePrefix),
            shopType = state.shopType,
            adminDisplayName = state.adminDisplayName.trim(),
            adminUsername = state.adminUsername.trim(),
            adminEmail = state.adminEmail.trim(),
        )
    }

    private fun normalizedInvoicePrefix(raw: String): String {
        val cleaned = sanitizeInvoiceNoInput(raw)
            .uppercase(Locale.ROOT)
            .filter { it in 'A'..'Z' || it in '0'..'9' }
            .take(INVOICE_PREFIX_MAX_LENGTH)
        return cleaned.ifBlank { "INV" }
    }

    /**
     * Mirror of web validateCompanyDetails in src/lib/company-details.ts:
     * only Store Name is required, GSTIN is pattern-only (never the
     * checksum helper from src/lib/indian-states.ts), and a prefix over
     * 6 alphanumeric characters fails instead of being truncated.
     */
    private fun validateStoreDetails(state: OnboardingUiState): Map<String, String> {
        val errors = mutableMapOf<String, String>()

        val name = state.companyName.trim()
        if (name.isEmpty()) {
            errors["companyName"] = "Store Name is required."
        } else if (name.length > COMPANY_NAME_MAX_LENGTH) {
            errors["companyName"] = "Store Name must be 120 characters or fewer."
        }

        val gstin = state.gstin.trim().uppercase(Locale.ROOT)
        if (gstin.isNotEmpty() && !GSTIN_PATTERN.matches(gstin)) {
            errors["gstin"] = "Enter a 15-character GSTIN or leave it blank."
        }

        val phone = state.phone.trim()
        if (phone.isNotEmpty() && !PHONE_PATTERN.matches(phone)) {
            errors["phone"] = "Enter a valid phone number or leave it blank."
        }

        val email = state.email.trim()
        if (email.isNotEmpty() && !EMAIL_PATTERN.matches(email)) {
            errors["email"] = "Enter a valid e-mail address or leave it blank."
        }

        val pincode = state.pincode.trim()
        if (pincode.isNotEmpty() && !PINCODE_PATTERN.matches(pincode)) {
            errors["pincode"] = "Enter a 6-digit pincode or leave it blank."
        }

        val rawPrefix = state.invoicePrefix.trim()
            .uppercase(Locale.ROOT)
            .filter { it in 'A'..'Z' || it in '0'..'9' }
        if (rawPrefix.length > INVOICE_PREFIX_MAX_LENGTH) {
            errors["invoicePrefix"] = "Use at most 6 letters or digits."
        }

        return errors
    }

    /**
     * Android-only AdminAccount validation (spec 6.6 has no web step
     * equivalent). Error texts for the e-mail pattern and the password
     * length rule mirror src/lib/admin-provisioning.ts
     * (validateAdminCredentials: email pattern, "Password must be at
     * least 8 characters."); other provisioning-only rules from that
     * file (username charset/length, letter+digit password classes)
     * are outside the Task 3 brief for this step and are not applied.
     */
    private fun validateAdminAccount(state: OnboardingUiState): Map<String, String> {
        val errors = mutableMapOf<String, String>()

        if (state.adminDisplayName.isBlank()) {
            errors["adminDisplayName"] = "Display name is required."
        }
        if (state.adminUsername.isBlank()) {
            errors["adminUsername"] = "Username is required."
        }

        val email = state.adminEmail.trim()
        if (email.isEmpty()) {
            errors["adminEmail"] = "E-mail is required."
        } else if (!EMAIL_PATTERN.matches(email)) {
            errors["adminEmail"] = "Enter a valid e-mail address."
        }

        if (state.adminPassword.length < 8) {
            errors["adminPassword"] = "Password must be at least 8 characters."
        }

        if (state.adminPasswordConfirm.isEmpty()) {
            errors["adminPasswordConfirm"] = "Confirm the password."
        } else if (state.adminPasswordConfirm != state.adminPassword) {
            errors["adminPasswordConfirm"] = "Passwords do not match."
        }

        return errors
    }

    private companion object {
        const val COMPANY_NAME_MAX_LENGTH = 120
        const val INVOICE_PREFIX_MAX_LENGTH = 6
        const val GENERIC_FINISH_ERROR = "Could not finish setup. Please try again."

        val GSTIN_PATTERN = Regex("^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$")
        val EMAIL_PATTERN = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
        val PHONE_PATTERN = Regex("^[+()\\-\\s0-9]{6,20}$")
        val PINCODE_PATTERN = Regex("^[0-9]{6}$")

        val STORE_FIELD_KEYS = setOf(
            "companyName", "gstin", "phone", "email", "pincode", "invoicePrefix",
        )
        val ADMIN_FIELD_KEYS = setOf(
            "adminDisplayName", "adminUsername", "adminEmail",
            "adminPassword", "adminPasswordConfirm",
        )
    }
}
