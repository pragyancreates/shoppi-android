package com.shoppi.feature.cloud

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.auth.PasswordHasher
import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.CloudAuthOutcome
import com.shoppi.data.cloud.CloudAuthRepository
import com.shoppi.data.cloud.CloudCounts
import com.shoppi.data.cloud.CloudDownload
import com.shoppi.data.cloud.CloudDownloadProgress
import com.shoppi.data.cloud.CloudDownloader
import com.shoppi.data.cloud.CloudImportFailure
import com.shoppi.data.cloud.CloudImportMapper
import com.shoppi.data.cloud.CloudImportRepository
import com.shoppi.data.cloud.CloudImportResult
import com.shoppi.data.cloud.CloudProfile
import com.shoppi.data.cloud.CloudReconciliation
import com.shoppi.data.cloud.ImportTarget
import com.shoppi.data.cloud.MappedImport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.SecureRandom

/**
 * M22 Task 6 cloud flow. The internal primary constructor takes the six
 * operations as function seams (LoginViewModelTest precedent): the concrete
 * repositories need an SDK client / SQLCipher DB and cannot be faked, so the
 * public constructor delegates to their methods. No new interface was needed
 * in :core:data — see the task report.
 *
 * Ordering is load-bearing (spec §6.5): the local unlock password is chosen,
 * validated and hashed BEFORE the download, mapping and one-transaction
 * import; abandoning before import commits leaves Room untouched.
 */
class CloudViewModel internal constructor(
    private val target: ImportTarget,
    private val clock: Clock,
    private val signIn: suspend (String, String) -> CloudAuthOutcome,
    private val signOut: suspend () -> Unit,
    private val fetchCounts: suspend (String) -> CloudCounts,
    private val isLocalStoreEmpty: suspend (ImportTarget) -> Boolean = { true },
    private val download: suspend (String, (CloudDownloadProgress) -> Unit) -> CloudDownload,
    private val hash: (CharArray) -> String,
    private val randomUserPasswordHash: () -> String,
    private val map: (CloudDownload, String, String, Long) -> MappedImport,
    private val importStore: suspend (MappedImport, ImportTarget, String) -> CloudImportResult,
    // M22 T8 Google seams; defaults keep existing Task 6 constructions valid
    // and fail closed (no button, no repository call) when not threaded in.
    private val googleIdTokenProvider: GoogleIdTokenProvider = object : GoogleIdTokenProvider {
        override suspend fun requestIdToken(uiContext: GoogleSignInUiContext): String? = null
    },
    private val signInWithGoogle: suspend (String) -> CloudAuthOutcome = { CloudAuthOutcome.InvalidCredentials },
    private val googleAvailable: Boolean = false,
    // Final fix wave: authenticated session email (C5 prefill for Google,
    // where the typed form is blank) plus a background dispatcher for the
    // CPU-bound Argon2id hash/map work. Defaults keep existing seams valid.
    private val sessionEmail: suspend () -> String? = { null },
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    constructor(
        target: ImportTarget,
        authRepository: CloudAuthRepository,
        downloader: CloudDownloader,
        importRepository: CloudImportRepository,
        passwordHasher: PasswordHasher,
        clock: Clock,
        googleIdTokenProvider: GoogleIdTokenProvider = object : GoogleIdTokenProvider {
            override suspend fun requestIdToken(uiContext: GoogleSignInUiContext): String? = null
        },
        googleAvailable: Boolean = false,
    ) : this(
        target = target,
        clock = clock,
        signIn = authRepository::signIn,
        signOut = authRepository::signOut,
        fetchCounts = downloader::fetchCounts,
        isLocalStoreEmpty = importRepository::isLocalStoreEmptyForImport,
        download = downloader::downloadMasterAndCounts,
        hash = { chars -> passwordHasher.hash(chars).encoded },
        randomUserPasswordHash = { randomSecretHash(passwordHasher) },
        map = { dl, uid, hashValue, now ->
            assembleImport(dl, uid, hashValue, { randomSecretHash(passwordHasher) }, now)
        },
        importStore = importRepository::importStore,
        signInWithGoogle = authRepository::signInWithGoogle,
        googleIdTokenProvider = googleIdTokenProvider,
        googleAvailable = googleAvailable,
        sessionEmail = authRepository::currentUserEmail,
    )

    private val initialStep =
        if (target == ImportTarget.FIRST_RUN) CloudStep.ModeChoice else CloudStep.SignIn

    private val _uiState = MutableStateFlow(
        CloudUiState(step = initialStep, googleAvailable = googleAvailable),
    )
    val uiState: StateFlow<CloudUiState> = _uiState.asStateFlow()

    private val _nav = MutableSharedFlow<CloudNav>(extraBufferCapacity = 8)
    val nav: SharedFlow<CloudNav> = _nav.asSharedFlow()

    private var pendingProfile: CloudProfile? = null
    private var pendingEmail: String? = null
    private var pendingCompanyId: String? = null
    private var detectedCounts: CloudCounts? = null
    private var retryStep: CloudStep = initialStep
    private var inFlight = false

    fun onEvent(event: CloudEvent) {
        when (event) {
            CloudEvent.ChooseLocal -> {
                reset()
                _nav.tryEmit(CloudNav.ChooseLocal)
            }

            CloudEvent.ChooseCloud -> _uiState.update {
                it.copy(step = CloudStep.SignIn, error = null, message = null)
            }

            is CloudEvent.EmailChanged -> _uiState.update {
                it.copy(email = event.value, error = null, message = null)
            }

            is CloudEvent.PasswordChanged -> _uiState.update {
                it.copy(password = event.value, error = null, message = null)
            }

            CloudEvent.SubmitSignIn -> submitSignIn()

            // M22 T8: conditional Google button; unconfigured events are ignored.
            is CloudEvent.GoogleSignIn -> submitGoogleSignIn(event.uiContext)

            CloudEvent.ConfirmDownload -> _uiState.update {
                it.copy(
                    step = if (target == ImportTarget.SETTINGS_REPLACE) {
                        CloudStep.ReplaceConfirm
                    } else {
                        CloudStep.UnlockSetup
                    },
                    error = null,
                )
            }

            // SETTINGS_REPLACE only: explicit consent before any local write.
            CloudEvent.ConfirmReplace -> {
                if (_uiState.value.step == CloudStep.ReplaceConfirm) {
                    _uiState.update { it.copy(step = CloudStep.UnlockSetup, error = null) }
                }
            }

            is CloudEvent.UnlockPasswordChanged -> _uiState.update {
                it.copy(unlockPassword = event.value, error = null)
            }

            is CloudEvent.UnlockConfirmChanged -> _uiState.update {
                it.copy(unlockConfirm = event.value, error = null)
            }

            CloudEvent.SubmitUnlockAndImport -> submitUnlockAndImport()

            CloudEvent.Retry -> _uiState.update {
                it.copy(
                    step = retryStep,
                    message = null,
                    error = null,
                    canRetry = false,
                    progress = null,
                )
            }

            CloudEvent.CancelToModeChoice -> {
                reset()
                _nav.tryEmit(CloudNav.CancelToModeChoice)
            }
        }
    }

    // ------------------------------------------------------------- sign-in

    private fun submitSignIn() {
        if (inFlight || _uiState.value.loading) return
        val email = _uiState.value.email.trim()
        val password = _uiState.value.password
        runSignIn { signIn(email, password) }
    }

    /**
     * M22 T8 / fix round 1: Google button. Unconfigured builds ignore the
     * event entirely; a cancelled picker or no account yields a null token
     * and a silent return to SignIn with no repository calls or error state.
     * [uiContext] comes from the Compose host so getCredential can launch
     * the system selector from the host Activity, never the app context.
     */
    private fun submitGoogleSignIn(uiContext: GoogleSignInUiContext) {
        if (!googleAvailable || inFlight || _uiState.value.loading) return
        runSignIn {
            val token = googleIdTokenProvider.requestIdToken(uiContext)
            if (token.isNullOrBlank()) null else signInWithGoogle(token)
        }
    }

    /**
     * One sign-in shell for both providers: only [auth] differs. A null
     * outcome is the Google cancellation sentinel; every non-null outcome
     * (including gateway errors) flows through [applyAuthOutcome], the exact
     * Task 6 pipeline.
     */
    private fun runSignIn(auth: suspend () -> CloudAuthOutcome?) {
        inFlight = true
        _uiState.update {
            it.copy(step = CloudStep.Detecting, loading = true, error = null, message = null)
        }
        viewModelScope.launch {
            try {
                val outcome = auth()
                if (outcome == null) {
                    _uiState.update {
                        it.copy(step = CloudStep.SignIn, loading = false, error = null, message = null)
                    }
                } else {
                    applyAuthOutcome(outcome)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A transport/auth seam failure is never a credentials error.
                fail(CloudStep.Offline, NO_CONNECTION, retryable = true)
            } finally {
                inFlight = false
            }
        }
    }

    /** Shared outcome-to-state mapping and role/count/unlock pipeline. */
    private suspend fun applyAuthOutcome(outcome: CloudAuthOutcome) {
        when (outcome) {
            CloudAuthOutcome.InvalidCredentials -> _uiState.update {
                it.copy(
                    step = CloudStep.SignIn,
                    loading = false,
                    error = INVALID_CREDENTIALS,
                )
            }

            CloudAuthOutcome.NetworkError -> fail(CloudStep.Offline, NO_CONNECTION, retryable = true)

            CloudAuthOutcome.NoProfile -> _uiState.update {
                it.copy(step = CloudStep.NoProfile, loading = false)
            }

            CloudAuthOutcome.MaintenanceBlocked -> _uiState.update {
                it.copy(step = CloudStep.MaintenanceBlocked, loading = false)
            }

            is CloudAuthOutcome.SignedIn -> onSignedIn(outcome)
        }
    }

    private suspend fun onSignedIn(outcome: CloudAuthOutcome.SignedIn) {
        pendingProfile = outcome.profile
        pendingEmail = _uiState.value.email.trim().takeIf { it.isNotBlank() }
        pendingCompanyId = outcome.company.id

        // C2: import paths require an admin. Blocked before any count/download
        // call (T2 already restricts roles to admin/inventor).
        val inventorRelink = outcome.relinked && outcome.profile.role == "inventor"
        if (!inventorRelink && !outcome.profile.role.equals(ROLE_ADMIN, ignoreCase = true)) {
            try {
                signOut()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort revoke; blocking state is shown regardless (C7).
            }
            _uiState.update {
                it.copy(step = CloudStep.InventorBlocked, loading = false, password = "")
            }
            return
        }

        // Wave #4 (spec §6.1 relink): same-company sign-in on the existing local
        // store is already linked (CloudAuthRepository restored the link keys).
        // Route straight to Finish/unlock with NO count fetch, NO import and NO
        // BlockedChoice — the local store and pending outbox stay intact.
        if (outcome.relinked) {
            _uiState.update {
                it.copy(
                    step = CloudStep.Relinked,
                    loading = false,
                    error = null,
                    message = null,
                    password = "",
                    signingUserId = outcome.profile.authUserId,
                )
            }
            _nav.emit(CloudNav.Finished(outcome.profile.authUserId))
            return
        }

        val counts = fetchCounts(outcome.company.id)
        detectedCounts = counts
        retryStep = CloudStep.SignIn

        // §6.8 blocked choice, for SETTINGS_REPLACE only. Deliberately after
        // the admin gate and the read-only counts fetch (both harmless), but
        // BEFORE any download/import and before the DataFound screen: a
        // non-empty local store keeps its data and the cloud store is left
        // untouched. Never a merge/upload/delete (Dv4/FIRST_RUN unchanged).
        if (target == ImportTarget.SETTINGS_REPLACE && !isLocalStoreEmpty(target)) {
            _uiState.update {
                it.copy(
                    step = CloudStep.BlockedChoice,
                    loading = false,
                    password = "",
                    message = BLOCKED_CHOICE_MESSAGE,
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                step = when {
                    counts.isEmpty && target == ImportTarget.SETTINGS_REPLACE -> CloudStep.ReplaceConfirm
                    counts.isEmpty -> CloudStep.UnlockSetup
                    else -> CloudStep.DataFound
                },
                loading = false,
                error = null,
                password = "",
                companyName = outcome.company.name,
                counts = if (counts.isEmpty) null else counts,
                suspended = outcome.company.status.equals(STATUS_SUSPENDED, ignoreCase = true) ||
                    outcome.company.status.equals(STATUS_ARCHIVED, ignoreCase = true),
            )
        }
    }

    // -------------------------------------------------------- unlock + import

    private fun submitUnlockAndImport() {
        if (inFlight || _uiState.value.loading) return
        val state = _uiState.value
        // BlockedChoice has no download button; this guard is a second line
        // of defence so no event sequence can start an import against a
        // non-empty local store.
        if (state.step != CloudStep.UnlockSetup) return
        val validation = validateUnlock(state.unlockPassword, state.unlockConfirm)
        if (validation != null) {
            _uiState.update { it.copy(error = validation) }
            return
        }
        val signingUserId = pendingProfile?.authUserId
        val companyId = pendingCompanyId
        if (signingUserId == null || companyId == null) {
            fail(CloudStep.SignIn, "The cloud session ended. Sign in again.", retryable = true)
            return
        }

        inFlight = true
        _uiState.update {
            it.copy(step = CloudStep.Downloading, error = null, progress = null)
        }
        viewModelScope.launch {
            try {
                // Spec §6.5: hash at unlock submit, before download/mapping/import.
                // Argon2id is CPU-bound: never run it (or the per-user hashes in
                // map()) on Main. [defaultDispatcher] is Dispatchers.Default in
                // production and an injected test dispatcher in JVM tests.
                val chars = state.unlockPassword.toCharArray()
                val signingHash = try {
                    withContext(defaultDispatcher) { hash(chars) }
                } finally {
                    chars.fill('\u0000')
                }

                val download = download(companyId) { progress ->
                    _uiState.update { it.copy(step = CloudStep.Downloading, progress = progress) }
                }
                // R-T3-3: fill the signing DTO from the authenticated session
                // email before mapping, so no placeholder is used for the signer.
                val prefilled = prefillSigningEmail(download, signingUserId)
                _uiState.update { it.copy(step = CloudStep.Importing) }
                val mapped = withContext(defaultDispatcher) {
                    map(prefilled, signingUserId, signingHash, clock.nowMillis())
                }
                when (val result = importStore(mapped, target, signingUserId)) {
                    is CloudImportResult.Success -> {
                        _uiState.update {
                            it.copy(
                                step = CloudStep.Done,
                                signingUserId = signingUserId,
                                progress = null,
                                unlockPassword = "",
                                unlockConfirm = "",
                            )
                        }
                        _nav.emit(CloudNav.Finished(signingUserId))
                    }

                    is CloudImportResult.Failure -> failWithRetry(failureMessage(result.reason))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (mapping: com.shoppi.data.cloud.ImportMappingException) {
                // Entity kind only — never the cloud row id or any row value.
                failWithRetry("Could not read ${mapping.entityKind} from the cloud. Nothing was imported.")
            } catch (_: Exception) {
                failWithRetry(IMPORT_FAILURE)
            } finally {
                inFlight = false
            }
        }
    }

    /**
     * R-T3-3 seam. The gateway exposes only the auth uid
     * (`GatewayAuthResult.Success.authUserId`) in the auth result; the email
     * comes from the signed-in profile first, then the SDK current user
     * ([sessionEmail], which covers Google sign-in where the typed form is
     * blank and `user_profiles.email` may be null), then the authenticated
     * sign-in form email. All three are authenticated addresses, never a
     * user-supplied display value; the C5 placeholder is the last resort.
     */
    private suspend fun prefillSigningEmail(
        download: CloudDownload,
        signingUserId: String,
    ): CloudDownload {
        val signing = download.profiles.firstOrNull { it.id == signingUserId }
            ?: return download
        if (!signing.email.isNullOrBlank()) return download
        val resolvedEmail = pendingProfile?.email?.takeIf { it.isNotBlank() }
            ?: sessionEmail().takeIf { !it.isNullOrBlank() }
            ?: pendingEmail?.takeIf { it.isNotBlank() }
            ?: return download
        return download.copy(
            profiles = download.profiles.map {
                if (it.id == signingUserId) it.copy(email = resolvedEmail) else it
            },
        )
    }

    // ------------------------------------------------------------- helpers

    private fun fail(step: CloudStep, message: String, retryable: Boolean) {
        _uiState.update {
            it.copy(
                step = step,
                loading = false,
                message = message,
                canRetry = retryable,
                progress = null,
            )
        }
    }

    /** Failure is its own step; the Retry event returns to the recorded step. */
    private fun failWithRetry(message: String) {
        retryStep = retryStepForCounts()
        fail(CloudStep.Failed, message, retryable = true)
    }

    private fun retryStepForCounts(): CloudStep = when {
        detectedCounts == null -> CloudStep.SignIn
        detectedCounts?.isEmpty == true -> CloudStep.UnlockSetup
        else -> CloudStep.DataFound
    }

    private fun reset() {
        pendingProfile = null
        pendingEmail = null
        pendingCompanyId = null
        detectedCounts = null
        retryStep = initialStep
        inFlight = false
        _uiState.value = CloudUiState(step = initialStep, googleAvailable = googleAvailable)
    }

    /**
     * Mirrors OnboardingViewModel.validateAdminAccount's two password rules
     * (`:665-673`, web admin-provisioning "Password must be at least 8
     * characters."). Replicated by value — feature modules must not depend
     * on each other, and the onboarding validator is private.
     */
    private fun validateUnlock(password: String, confirm: String): String? = when {
        password.length < MIN_UNLOCK_LENGTH -> "Password must be at least 8 characters."
        confirm.isEmpty() -> "Confirm the password."
        confirm != password -> "Passwords do not match."
        else -> null
    }

    private fun failureMessage(failure: CloudImportFailure): String = when (failure) {
        CloudImportFailure.TargetNotEmpty ->
            "This tablet already has store data. Nothing was downloaded."
        CloudImportFailure.AdminRequired ->
            "Ask a store admin to sign in on this tablet first."
        is CloudImportFailure.CountMismatch ->
            "The cloud download did not match its ${failure.entityKind} count. Nothing was imported."
        is CloudImportFailure.SumMismatch ->
            "The cloud download did not match its ${failure.entityKind} totals. Nothing was imported."
        is CloudImportFailure.MappingFailed ->
            "Could not read ${failure.message} from the cloud. Nothing was imported."
        is CloudImportFailure.WriteFailed ->
            "Could not save ${failure.entityKind} on this tablet. Nothing was imported."
    }

    companion object {
        private const val ROLE_ADMIN = "admin"
        private const val STATUS_SUSPENDED = "suspended"
        private const val STATUS_ARCHIVED = "archived"
        private const val MIN_UNLOCK_LENGTH = 8
        private const val INVALID_CREDENTIALS = "Invalid email or password."
        private const val NO_CONNECTION = "No connection"
        private const val IMPORT_FAILURE = "Could not download the store. Nothing was imported."
        internal const val BLOCKED_CHOICE_MESSAGE =
            "This tablet already has store data, so it keeps its local store. " +
                "The cloud store was not touched. Merging, uploading, or deleting " +
                "is not available here; use a tablet with no store data to download it."

        private fun assembleImport(
            download: CloudDownload,
            signingUserId: String,
            signingHash: String,
            randomHash: () -> String,
            nowMillis: Long,
        ): MappedImport {
            val master = CloudImportMapper.mapMaster(
                download,
                signingUserId,
                signingHash,
                randomHash,
                nowMillis,
            )
            val financial = CloudImportMapper.mapFinancial(download, master, nowMillis)
            return MappedImport(
                master = master,
                financial = financial,
                derivations = CloudReconciliation.deriveFromDownload(download),
                capturedHeadSeq = download.capturedHeadSeq,
            )
        }

        /** Non-signing users get the hash of a fresh 256-bit secret (spec §6.5). */
        private fun randomSecretHash(passwordHasher: PasswordHasher): String {
            val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val hex = secret.joinToString("") { "%02x".format(it) }
            val chars = hex.toCharArray()
            return try {
                passwordHasher.hash(chars).encoded
            } finally {
                secret.fill(0)
                chars.fill('\u0000')
            }
        }
    }
}
