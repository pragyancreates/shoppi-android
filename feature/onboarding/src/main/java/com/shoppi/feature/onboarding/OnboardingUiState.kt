package com.shoppi.feature.onboarding

import com.shoppi.data.backup.VerifiedBackup
import com.shoppi.model.gst.ShopType
import java.io.File

/**
 * Onboarding steps in flow order. Welcome, StoreDetails, ProductTypes,
 * Review and Done mirror the web flow in src/lib/onboarding-steps.ts
 * (SETUP_STEPS plus the transient finished state in
 * src/components/onboarding/OnboardingFlow.tsx); AdminAccount is the
 * Android-only step inserted per spec 6.6 (the web admin is provisioned
 * externally, so the web flow has no equivalent step).
 */
enum class OnboardingStep {
    Welcome,
    StoreDetails,
    AdminAccount,
    ProductTypes,
    Review,
    Done,
}

/**
 * UI state for onboarding. String fields mirror [com.shoppi.data.onboarding.OnboardingDraft]
 * minus nullability (blank means absent); the admin password and its
 * confirmation live only here and are never persisted into a draft.
 */
data class OnboardingUiState(
    val step: OnboardingStep = OnboardingStep.Welcome,
    val companyName: String = "",
    val gstin: String = "",
    val phone: String = "",
    val email: String = "",
    val addressLine1: String = "",
    val addressLine2: String = "",
    val city: String = "",
    val state: String = "",
    val stateCode: String = "",
    val pincode: String = "",
    val invoicePrefix: String = "INV",
    val shopType: ShopType = ShopType.MIXED,
    val adminDisplayName: String = "",
    val adminUsername: String = "",
    val adminEmail: String = "",
    val adminPassword: String = "",
    val adminPasswordConfirm: String = "",
    val fieldErrors: Map<String, String> = emptyMap(),
    val finishError: String? = null,
    val loading: Boolean = false,
    val finishedUserId: String? = null,
    // region BackupRestore (M20 T6)
    val restoreState: OnboardingRestoreState = OnboardingRestoreState.Idle,
    val restoreMessage: String? = null,
    /** True from the restore click until the SAF copy reaches a terminal path. */
    val restoreBusy: Boolean = false,
    // endregion BackupRestore (M20 T6)
)

// region BackupRestore (M20 T6)

/** Generic restore-failure copy (spec 5.6). */
internal const val ONBOARDING_RESTORE_FAILURE_MESSAGE =
    "Could not restore the backup. Your current data is unchanged."

/**
 * Rejection copy for a picked backup above the shared backup-domain bound
 * [com.shoppi.data.backup.MAX_BACKUP_DATABASE_BYTES]. Not the CSV picker's
 * 5 MB gate: Settings restores these same files uncapped, so onboarding
 * must not be stricter than the rest of the backup domain.
 */
internal const val ONBOARDING_RESTORE_TOO_LARGE_MESSAGE =
    "Backup file is too large to restore."

/**
 * First-run restore state machine (M20 design 5.4): pick -> passphrase ->
 * confirm -> working -> restart. [Confirm.passphrase] lives only in
 * memory for phase 2. [Confirm.pickFile] carries the retained pick temp
 * through Confirm so a pre-close install refusal can return to
 * Passphrase for re-inspect; the candidate is discarded on refusal
 * while the picked temp is retained (R8).
 */
sealed interface OnboardingRestoreState {
    data object Idle : OnboardingRestoreState

    data class Passphrase(val file: File, val error: String?) : OnboardingRestoreState

    data class Confirm(
        val verified: VerifiedBackup,
        val passphrase: String,
        val error: String? = null,
        val pickFile: File? = null,
    ) : OnboardingRestoreState

    data object Working : OnboardingRestoreState
}

/**
 * Whether system/predictive Back should be consumed as wizard Back. Root
 * steps (Welcome, Done) and a finishing wizard leave it to the system so
 * the handler cannot hijack predictive exit; restore dialogs own Back while
 * shown; every other step has a previous step to navigate to.
 */
internal fun OnboardingUiState.canGoBack(): Boolean =
    restoreState is OnboardingRestoreState.Idle &&
        !loading &&
        step != OnboardingStep.Welcome &&
        step != OnboardingStep.Done

// endregion BackupRestore (M20 T6)

sealed interface OnboardingEvent {
    data object Started : OnboardingEvent

    data class StoreDetailsChanged(
        val name: String,
        val gstin: String,
        val phone: String,
        val email: String,
        val addressLine1: String,
        val addressLine2: String,
        val city: String,
        val state: String,
        val stateCode: String,
        val pincode: String,
        val invoicePrefix: String,
    ) : OnboardingEvent

    data class AdminAccountChanged(
        val displayName: String,
        val username: String,
        val email: String,
        val password: String,
        val confirmPassword: String,
    ) : OnboardingEvent

    data class ShopTypeSelected(val shopType: ShopType) : OnboardingEvent

    data object ContinuePressed : OnboardingEvent

    data object BackPressed : OnboardingEvent

    data object FinishPressed : OnboardingEvent

    data object DoneSignInPressed : OnboardingEvent

    // region BackupRestore (M20 T6)
    data object RestoreBackupClicked : OnboardingEvent

    data class RestoreFileChosen(val file: File) : OnboardingEvent

    data class RestorePassphraseConfirmed(val passphrase: String) : OnboardingEvent

    data object RestoreInstallConfirmed : OnboardingEvent

    data object RestoreDismissed : OnboardingEvent

    /** The SAF picker was dismissed/cancelled without a file. */
    data object RestorePickCancelled : OnboardingEvent

    /** The streaming copy exceeded the shared backup-domain bound. */
    data object RestoreFileTooLarge : OnboardingEvent

    data object RestoreMessageDismissed : OnboardingEvent

    // Screen-completion seam (builder-pinned, mirrors Settings
    // BackupRestoreCopyFailed): the SAF pick copy outcome the ViewModel
    // cannot perform itself.
    data object RestoreCopyFailed : OnboardingEvent
    // endregion BackupRestore (M20 T6)
}
