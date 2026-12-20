package com.shoppi.feature.cloud

import com.shoppi.data.cloud.CloudCounts
import com.shoppi.data.cloud.CloudDownloadProgress

/** Steps of the single cloud import flow (spec §6.2–§6.5). */
enum class CloudStep {
    ModeChoice,
    SignIn,
    Detecting,
    NoProfile,
    InventorBlocked,
    MaintenanceBlocked,
    DataFound,
    /** Settings sign-in against a non-empty local store (spec §6.8). */
    BlockedChoice,
    /** SETTINGS_REPLACE only: explicit replace consent before UnlockSetup (spec §6.6/§6.8). */
    ReplaceConfirm,
    UnlockSetup,
    Downloading,
    Importing,
    Done,
    /** M23 Wave #4: same-company sign-in restored the existing local link (no import). */
    Relinked,
    Failed,
    Offline,
}

/**
 * One state object with a step discriminator, following the LoginUiState
 * precedent (a sealed family of steps would duplicate every field).
 * Passwords stay Strings in state as on login/onboarding; the ViewModel
 * converts to CharArray for hashing and wipes its copy.
 *
 * [googleAvailable] mirrors a non-blank BuildConfig GOOGLE_WEB_CLIENT_ID
 * (M22 T8 / Dv2). It was a fixed false in Task 6; the Google task replaced
 * that stub with the real fail-closed flag so no dead button is rendered.
 */
data class CloudUiState(
    val step: CloudStep = CloudStep.ModeChoice,
    val email: String = "",
    val password: String = "",
    val error: String? = null,
    val loading: Boolean = false,
    val googleAvailable: Boolean = false,
    val companyName: String = "",
    val counts: CloudCounts? = null,
    val suspended: Boolean = false,
    val unlockPassword: String = "",
    val unlockConfirm: String = "",
    val progress: CloudDownloadProgress? = null,
    /** Fixed, entity-level copy for Offline / Failed / blocking screens. */
    val message: String? = null,
    val canRetry: Boolean = false,
    val signingUserId: String? = null,
)

sealed interface CloudEvent {
    data object ChooseLocal : CloudEvent
    data object ChooseCloud : CloudEvent
    data class EmailChanged(val value: String) : CloudEvent
    data class PasswordChanged(val value: String) : CloudEvent
    data object SubmitSignIn : CloudEvent
    /**
     * M22 T8 / fix round 1: the sign-in screen supplies the Compose
     * LocalContext so the provider can launch the picker from the host
     * Activity (an application context cannot show selector UI).
     */
    data class GoogleSignIn(val uiContext: GoogleSignInUiContext) : CloudEvent
    data object ConfirmDownload : CloudEvent
    /** SETTINGS_REPLACE replace consent: advance from ReplaceConfirm to UnlockSetup. */
    data object ConfirmReplace : CloudEvent
    data class UnlockPasswordChanged(val value: String) : CloudEvent
    data class UnlockConfirmChanged(val value: String) : CloudEvent
    data object SubmitUnlockAndImport : CloudEvent
    data object Retry : CloudEvent
    data object CancelToModeChoice : CloudEvent
}

/** Host navigation effects; the host owns :app routing, the VM never does. */
sealed interface CloudNav {
    data object ChooseLocal : CloudNav
    data object CancelToModeChoice : CloudNav
    data class Finished(val signingUserId: String) : CloudNav
}
