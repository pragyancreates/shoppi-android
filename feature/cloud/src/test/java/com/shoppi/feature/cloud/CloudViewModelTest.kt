package com.shoppi.feature.cloud

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.CloudAuthOutcome
import com.shoppi.data.cloud.CloudCompanyDto
import com.shoppi.data.cloud.CloudCompanySnapshot
import com.shoppi.data.cloud.CloudCounts
import com.shoppi.data.cloud.CloudDownload
import com.shoppi.data.cloud.CloudDownloadProgress
import com.shoppi.data.cloud.CloudImportFailure
import com.shoppi.data.cloud.CloudImportMapper
import com.shoppi.data.cloud.CloudImportResult
import com.shoppi.data.cloud.CloudImportSummary
import com.shoppi.data.cloud.CloudProfile
import com.shoppi.data.cloud.CloudProfileDto
import com.shoppi.data.cloud.CloudReconciliation
import com.shoppi.data.cloud.ImportMappingException
import com.shoppi.data.cloud.ImportTarget
import com.shoppi.data.cloud.MappedImport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/** M22 Task 6: VM pipeline against the LoginViewModelTest fake-operation seam. */
@OptIn(ExperimentalCoroutinesApi::class)
class CloudViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private lateinit var callOrder: MutableList<String>
    private lateinit var signInCalls: MutableList<Pair<String, String>>
    private var signInOutcome: CloudAuthOutcome = signedIn()
    private var signOutCalls: Int = 0
    private var fetchCountCalls: Int = 0
    private var localStoreEmptyForImport: Boolean = true
    private var localStoreEmptyCalls: Int = 0
    private var counts: CloudCounts = COUNTS
    private var downloadCalls: Int = 0
    private var downloadResult: CloudDownload = downloadWithEmail("downloaded@example.invalid")
    private var downloadFailure: Throwable? = null
    private var hashCalls: MutableList<String> = mutableListOf()
    private var mapCalls: Int = 0
    private var mapFailure: Throwable? = null
    private var capturedDownload: CloudDownload? = null
    private var capturedMapped: MappedImport? = null
    private var capturedHash: String? = null
    private var capturedTarget: ImportTarget? = null
    private var capturedSigningUserId: String? = null
    private var importCalls: Int = 0
    private var importResult: CloudImportResult = CloudImportResult.Success(SUMMARY)
    private val progressEvents = mutableListOf<CloudDownloadProgress>()
    private val finished = mutableListOf<String>()
    // M22 T8: Google seam fakes (synthetic token only; no real account).
    private var googleAvailable = false
    private var googleToken: String? = null
    private var googleIdTokenCalls = 0
    private val signInWithGoogleCalls = mutableListOf<String>()
    private val googleUiContexts = mutableListOf<GoogleSignInUiContext>()

    // Final fix wave: session-email + dispatcher seams and map-time state pin.
    private var fakeSessionEmail: String? = null
    private var sessionEmailCalls = 0
    private var workDispatcher: CoroutineDispatcher = dispatcher
    private var stepAtMap: CloudStep? = null

    private lateinit var vm: CloudViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        resetFakes()
        vm = newViewModel()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // ------------------------------------------------------------- happy path

    @Test
    fun `happy path signs in shows exact counts unlocks hashes before mapping imports and finishes`() =
        runTest(dispatcher) {
            vm.onEvent(CloudEvent.ChooseCloud)
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.SignIn)

            vm.onEvent(CloudEvent.EmailChanged("owner@example.invalid"))
            vm.onEvent(CloudEvent.PasswordChanged("cloud-pass"))
            vm.onEvent(CloudEvent.SubmitSignIn)
            advanceUntilIdle()

            assertThat(signInCalls).containsExactly("owner@example.invalid" to "cloud-pass")
            assertThat(fetchCountCalls).isEqualTo(1)
            val dataFound = vm.uiState.value
            assertThat(dataFound.step).isEqualTo(CloudStep.DataFound)
            assertThat(dataFound.companyName).isEqualTo("Synthetic Store")
            assertThat(dataFound.counts).isEqualTo(COUNTS)
            assertThat(dataFound.suspended).isFalse()

            vm.onEvent(CloudEvent.ConfirmDownload)
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.UnlockSetup)

            vm.onEvent(CloudEvent.UnlockPasswordChanged("short"))
            vm.onEvent(CloudEvent.UnlockConfirmChanged("short"))
            vm.onEvent(CloudEvent.SubmitUnlockAndImport)
            advanceUntilIdle()
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.UnlockSetup)
            assertThat(vm.uiState.value.error).isEqualTo("Password must be at least 8 characters.")
            assertThat(importCalls).isEqualTo(0)

            vm.onEvent(CloudEvent.UnlockPasswordChanged("unlock-pass-123"))
            vm.onEvent(CloudEvent.UnlockConfirmChanged("different-pass"))
            vm.onEvent(CloudEvent.SubmitUnlockAndImport)
            advanceUntilIdle()
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.UnlockSetup)
            assertThat(vm.uiState.value.error).isEqualTo("Passwords do not match.")
            assertThat(importCalls).isEqualTo(0)

            vm.onEvent(CloudEvent.UnlockConfirmChanged("unlock-pass-123"))
            vm.onEvent(CloudEvent.SubmitUnlockAndImport)
            advanceUntilIdle()

            assertThat(hashCalls).containsExactly("unlock-pass-123")
            assertThat(callOrder).containsExactly("hash", "map", "import").inOrder()
            assertThat(downloadCalls).isEqualTo(1)
            assertThat(progressEvents).isNotEmpty()
            assertThat(capturedHash).isEqualTo("hashed-unlock-pass-123")
            assertThat(stepAtMap).isEqualTo(CloudStep.Importing)
            assertThat(capturedTarget).isEqualTo(ImportTarget.FIRST_RUN)
            assertThat(capturedSigningUserId).isEqualTo(SIGNER_ID)
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Done)
            assertThat(vm.uiState.value.signingUserId).isEqualTo(SIGNER_ID)
            finished += vm.uiState.value.signingUserId!!
            assertThat(finished).containsExactly(SIGNER_ID)
        }

    @Test
    fun `empty store skips data found and goes straight to unlock`() = runTest(dispatcher) {
        counts = CloudCounts(0, 0, 0, 0, 0, 0)
        signInAndAdvance()

        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.UnlockSetup)
        assertThat(vm.uiState.value.counts).isNull()

        vm.onEvent(CloudEvent.UnlockPasswordChanged("unlock-pass-123"))
        vm.onEvent(CloudEvent.UnlockConfirmChanged("unlock-pass-123"))
        vm.onEvent(CloudEvent.SubmitUnlockAndImport)
        advanceUntilIdle()

        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Done)
        assertThat(capturedTarget).isEqualTo(ImportTarget.FIRST_RUN)
    }

    // --------------------------------------------------------------- role/publish gates

    @Test
    fun `inventor sign in is blocked signs out and never downloads`() = runTest(dispatcher) {
        signInOutcome = signedIn(role = "inventor")
        signInAndAdvance()

        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.InventorBlocked)
        assertThat(signOutCalls).isEqualTo(1)
        assertThat(fetchCountCalls).isEqualTo(0)
        assertThat(downloadCalls).isEqualTo(0)
        assertThat(importCalls).isEqualTo(0)
    }

    @Test
    fun `no profile maintenance and network outcomes map to their own steps`() = runTest(dispatcher) {
        signInOutcome = CloudAuthOutcome.NoProfile
        signInAndAdvance()
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.NoProfile)

        resetFakes()
        vm = newViewModel()
        signInOutcome = CloudAuthOutcome.MaintenanceBlocked
        signInAndAdvance()
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.MaintenanceBlocked)

        resetFakes()
        vm = newViewModel()
        signInOutcome = CloudAuthOutcome.NetworkError
        signInAndAdvance()
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Offline)
        assertThat(vm.uiState.value.message).isNotEmpty()

        resetFakes()
        vm = newViewModel()
        signInOutcome = CloudAuthOutcome.InvalidCredentials
        signInAndAdvance()
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.SignIn)
        assertThat(vm.uiState.value.error).isNotEmpty()
    }

    // ------------------------------------------------------------- failures

    @Test
    fun `download failure produces retryable failed and never calls import store`() = runTest(dispatcher) {
        downloadFailure = IllegalStateException("network")
        signInAndAdvance() // data found
        vm.onEvent(CloudEvent.ConfirmDownload)
        setUnlockAndSubmit()
        advanceUntilIdle()

        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Failed)
        assertThat(vm.uiState.value.canRetry).isTrue()
        assertThat(vm.uiState.value.message).isNotEmpty()
        assertThat(importCalls).isEqualTo(0)
        assertThat(capturedTarget).isNull()

        // Counts were non-empty, so Retry returns to the review dialog and
        // re-confirms before spending another download.
        vm.onEvent(CloudEvent.Retry)
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.DataFound)
    }

    @Test
    fun `invalid mapping and import failure both surface as entity level failed states`() =
        runTest(dispatcher) {
            mapFailure = ImportMappingException("stock_items", "synthetic-row")
            signInAndAdvance()
            vm.onEvent(CloudEvent.ConfirmDownload)
            setUnlockAndSubmit()
            advanceUntilIdle()
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Failed)
            assertThat(vm.uiState.value.message).contains("stock_items")
            assertThat(vm.uiState.value.message).doesNotContain("synthetic-row")
            assertThat(importCalls).isEqualTo(0)

            resetFakes()
            vm = newViewModel()
            mapFailure = null
            importResult = CloudImportResult.Failure(CloudImportFailure.SumMismatch("ledger"))
            signInAndAdvance()
            vm.onEvent(CloudEvent.ConfirmDownload)
            setUnlockAndSubmit()
            advanceUntilIdle()
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Failed)
            assertThat(vm.uiState.value.message).contains("ledger")
            assertThat(vm.uiState.value.canRetry).isTrue()
        }

    @Test
    fun `import failure on empty store retries to unlock setup`() = runTest(dispatcher) {
        counts = CloudCounts(0, 0, 0, 0, 0, 0)
        importResult = CloudImportResult.Failure(CloudImportFailure.TargetNotEmpty)
        signInAndAdvance()
        setUnlockAndSubmit()
        advanceUntilIdle()
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Failed)
        vm.onEvent(CloudEvent.Retry)
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.UnlockSetup)
    }

    // -------------------------------------------------------------- R-T3-3 pin

    @Test
    fun `null downloaded signing email is prefilled from session email never placeholder`() =
        runTest(dispatcher) {
            downloadResult = downloadWithEmail(null)
            signInOutcome = signedIn(email = null)
            signInAndAdvance(email = "session@example.invalid")
            vm.onEvent(CloudEvent.ConfirmDownload)
            setUnlockAndSubmit()
            advanceUntilIdle()

            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Done)
            val signing = capturedDownload!!.profiles.first { it.id == SIGNER_ID }
            assertThat(signing.email).isEqualTo("session@example.invalid")

            // Prove the mapper sees the prefilled DTO: the imported local user
            // carries the session email, not the <username>@imported.local fallback.
            val mapped = CloudImportMapper.mapMaster(
                capturedDownload!!,
                SIGNER_ID,
                capturedHash!!,
                { "random-hash" },
                NOW,
            )
            assertThat(mapped.users.first { it.id == SIGNER_ID }.email)
                .isEqualTo("session@example.invalid")
            assertThat(mapped.report.placeholderEmails).isEqualTo(0)
        }

    @Test
    fun `sign in profile email wins over form email and a downloaded email is left alone`() =
        runTest(dispatcher) {
            downloadResult = downloadWithEmail(null)
            signInOutcome = signedIn(email = "profile@example.invalid")
            signInAndAdvance()
            vm.onEvent(CloudEvent.ConfirmDownload)
            setUnlockAndSubmit()
            advanceUntilIdle()
            assertThat(capturedDownload!!.profiles.first { it.id == SIGNER_ID }.email)
                .isEqualTo("profile@example.invalid")

            resetFakes()
            vm = newViewModel()
            downloadResult = downloadWithEmail("downloaded@example.invalid")
            signInOutcome = signedIn(email = "profile@example.invalid")
            signInAndAdvance()
            vm.onEvent(CloudEvent.ConfirmDownload)
            setUnlockAndSubmit()
            advanceUntilIdle()
            assertThat(capturedDownload!!.profiles.first { it.id == SIGNER_ID }.email)
                .isEqualTo("downloaded@example.invalid")
        }

    @Test
    fun `cancel to mode choice resets the flow without any writes`() = runTest(dispatcher) {
        signInAndAdvance()
        vm.onEvent(CloudEvent.CancelToModeChoice)
        advanceUntilIdle()

        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.ModeChoice)
        assertThat(vm.uiState.value.email).isEmpty()
        assertThat(vm.uiState.value.counts).isNull()
        assertThat(downloadCalls).isEqualTo(0)
        assertThat(importCalls).isEqualTo(0)
    }

    @Test
    fun `settings replace target reaches the import repository unchanged`() = runTest(dispatcher) {
        vm = newViewModel(target = ImportTarget.SETTINGS_REPLACE)
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.SignIn)
        signInAndAdvance()
        vm.onEvent(CloudEvent.ConfirmDownload)
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.ReplaceConfirm)
        vm.onEvent(CloudEvent.ConfirmReplace)
        setUnlockAndSubmit()
        advanceUntilIdle()
        assertThat(capturedTarget).isEqualTo(ImportTarget.SETTINGS_REPLACE)
    }

    @Test
    fun `settings replace with non empty local store blocks before any download or import`() =
        runTest(dispatcher) {
            localStoreEmptyForImport = false
            vm = newViewModel(target = ImportTarget.SETTINGS_REPLACE)

            signInAndAdvance()

            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.BlockedChoice)
            assertThat(vm.uiState.value.message).contains("cloud store was not touched")
            assertThat(localStoreEmptyCalls).isEqualTo(1)
            assertThat(downloadCalls).isEqualTo(0)
            assertThat(hashCalls).isEmpty()
            assertThat(importCalls).isEqualTo(0)
            assertThat(capturedTarget).isNull()
            assertThat(vm.uiState.value.unlockPassword).isEmpty()
        }

    @Test
    fun `settings replace with empty shell proceeds with settings replace target`() =
        runTest(dispatcher) {
            localStoreEmptyForImport = true
            vm = newViewModel(target = ImportTarget.SETTINGS_REPLACE)

            signInAndAdvance()
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.DataFound)
            vm.onEvent(CloudEvent.ConfirmDownload)
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.ReplaceConfirm)
            vm.onEvent(CloudEvent.ConfirmReplace)
            setUnlockAndSubmit()
            advanceUntilIdle()

            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Done)
            assertThat(downloadCalls).isEqualTo(1)
            assertThat(importCalls).isEqualTo(1)
            assertThat(capturedTarget).isEqualTo(ImportTarget.SETTINGS_REPLACE)
        }

    @Test
    fun `same company relink routes to relinked state and finishes without counts download or import`() =
        runTest(dispatcher) {
            localStoreEmptyForImport = false
            signInOutcome = signedIn(relinked = true)
            vm = newViewModel(target = ImportTarget.SETTINGS_REPLACE)

            signInAndAdvance()

            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Relinked)
            assertThat(vm.uiState.value.signingUserId).isEqualTo(SIGNER_ID)
            assertThat(localStoreEmptyCalls).isEqualTo(0)
            assertThat(fetchCountCalls).isEqualTo(0)
            assertThat(downloadCalls).isEqualTo(0)
            assertThat(importCalls).isEqualTo(0)
            assertThat(signOutCalls).isEqualTo(0)
            assertThat(signInCalls).containsExactly("owner@example.invalid" to "cloud-pass")
        }

    @Test
    fun `first run never consults the local store emptiness seam`() = runTest(dispatcher) {
        localStoreEmptyForImport = false
        vm = newViewModel(target = ImportTarget.FIRST_RUN)

        signInAndAdvance()

        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.DataFound)
        assertThat(localStoreEmptyCalls).isEqualTo(0)
    }

    // ------------------------------------------------------------- M22 T8: Google

    @Test
    fun `unconfigured google state hides the button and ignores the event`() = runTest(dispatcher) {
        assertThat(vm.uiState.value.googleAvailable).isFalse()

        vm.onEvent(CloudEvent.GoogleSignIn(FakeUiContext))
        advanceUntilIdle()

        assertThat(googleIdTokenCalls).isEqualTo(0)
        assertThat(signInWithGoogleCalls).isEmpty()
        assertThat(signInCalls).isEmpty()
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.ModeChoice)
    }

    @Test
    fun `configured google availability survives a reset`() = runTest(dispatcher) {
        googleAvailable = true
        vm = newViewModel()
        assertThat(vm.uiState.value.googleAvailable).isTrue()

        vm.onEvent(CloudEvent.ChooseCloud)
        vm.onEvent(CloudEvent.CancelToModeChoice)
        advanceUntilIdle()

        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.ModeChoice)
        assertThat(vm.uiState.value.googleAvailable).isTrue()
    }

    @Test
    fun `cancelled google picker stays on sign in with zero repository calls`() = runTest(dispatcher) {
        googleAvailable = true
        googleToken = null
        vm = newViewModel()
        vm.onEvent(CloudEvent.ChooseCloud)
        vm.onEvent(CloudEvent.GoogleSignIn(FakeUiContext))
        advanceUntilIdle()

        assertThat(googleIdTokenCalls).isEqualTo(1)
        assertThat(signInWithGoogleCalls).isEmpty()
        assertThat(signInCalls).isEmpty()
        assertThat(signOutCalls).isEqualTo(0)
        assertThat(fetchCountCalls).isEqualTo(0)
        assertThat(downloadCalls).isEqualTo(0)
        assertThat(importCalls).isEqualTo(0)
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.SignIn)
        assertThat(vm.uiState.value.loading).isFalse()
        assertThat(vm.uiState.value.error).isNull()
        assertThat(vm.uiState.value.message).isNull()
    }

    @Test
    fun `google id token reaches the same sign in pipeline as password`() = runTest(dispatcher) {
        googleAvailable = true
        googleToken = "synthetic-google-id-token"
        vm = newViewModel()
        vm.onEvent(CloudEvent.ChooseCloud)
        vm.onEvent(CloudEvent.GoogleSignIn(FakeUiContext))
        advanceUntilIdle()

        assertThat(googleIdTokenCalls).isEqualTo(1)
        assertThat(googleUiContexts).containsExactly(FakeUiContext)
        assertThat(signInWithGoogleCalls).containsExactly("synthetic-google-id-token")
        assertThat(signInCalls).isEmpty()
        assertThat(fetchCountCalls).isEqualTo(1)
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.DataFound)
        assertThat(vm.uiState.value.companyName).isEqualTo("Synthetic Store")
        assertThat(vm.uiState.value.counts).isEqualTo(COUNTS)

        vm.onEvent(CloudEvent.ConfirmDownload)
        setUnlockAndSubmit()
        advanceUntilIdle()

        assertThat(callOrder).containsExactly("hash", "map", "import").inOrder()
        assertThat(downloadCalls).isEqualTo(1)
        assertThat(capturedSigningUserId).isEqualTo(SIGNER_ID)
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Done)
        assertThat(vm.uiState.value.signingUserId).isEqualTo(SIGNER_ID)
    }

    @Test
    fun `google inventor sign in is blocked by the same role gate`() = runTest(dispatcher) {
        googleAvailable = true
        googleToken = "synthetic-google-id-token"
        signInOutcome = signedIn(role = "inventor")
        vm = newViewModel()
        vm.onEvent(CloudEvent.ChooseCloud)
        vm.onEvent(CloudEvent.GoogleSignIn(FakeUiContext))
        advanceUntilIdle()

        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.InventorBlocked)
        assertThat(signInWithGoogleCalls).containsExactly("synthetic-google-id-token")
        assertThat(signOutCalls).isEqualTo(1)
        assertThat(fetchCountCalls).isEqualTo(0)
        assertThat(downloadCalls).isEqualTo(0)
        assertThat(importCalls).isEqualTo(0)
    }

    @Test
    fun `google no profile and gateway errors map to the same steps as password`() = runTest(dispatcher) {
        googleAvailable = true
        googleToken = "synthetic-google-id-token"

        signInOutcome = CloudAuthOutcome.NoProfile
        vm = newViewModel()
        vm.onEvent(CloudEvent.ChooseCloud)
        vm.onEvent(CloudEvent.GoogleSignIn(FakeUiContext))
        advanceUntilIdle()
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.NoProfile)

        resetFakes()
        googleAvailable = true
        googleToken = "synthetic-google-id-token"
        vm = newViewModel()
        signInOutcome = CloudAuthOutcome.InvalidCredentials
        vm.onEvent(CloudEvent.ChooseCloud)
        vm.onEvent(CloudEvent.GoogleSignIn(FakeUiContext))
        advanceUntilIdle()
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.SignIn)
        assertThat(vm.uiState.value.error).isNotEmpty()

        resetFakes()
        googleAvailable = true
        googleToken = "synthetic-google-id-token"
        vm = newViewModel()
        signInOutcome = CloudAuthOutcome.NetworkError
        vm.onEvent(CloudEvent.ChooseCloud)
        vm.onEvent(CloudEvent.GoogleSignIn(FakeUiContext))
        advanceUntilIdle()
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Offline)
        assertThat(vm.uiState.value.message).isNotEmpty()
    }

    // ------------------------------------------- final fix wave (M22 branch review)

    @Test
    fun `settings replace cloud data path shows replace confirm before unlock and confirm proceeds`() =
        runTest(dispatcher) {
            vm = newViewModel(target = ImportTarget.SETTINGS_REPLACE)
            signInAndAdvance()
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.DataFound)

            vm.onEvent(CloudEvent.ConfirmDownload)
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.ReplaceConfirm)
            assertThat(downloadCalls).isEqualTo(0)
            assertThat(hashCalls).isEmpty()
            assertThat(importCalls).isEqualTo(0)

            vm.onEvent(CloudEvent.ConfirmReplace)
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.UnlockSetup)
            setUnlockAndSubmit()
            advanceUntilIdle()

            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Done)
            assertThat(downloadCalls).isEqualTo(1)
            assertThat(importCalls).isEqualTo(1)
            assertThat(capturedTarget).isEqualTo(ImportTarget.SETTINGS_REPLACE)
        }

    @Test
    fun `settings replace cloud empty path goes straight to replace confirm`() = runTest(dispatcher) {
        counts = CloudCounts(0, 0, 0, 0, 0, 0)
        vm = newViewModel(target = ImportTarget.SETTINGS_REPLACE)

        signInAndAdvance()
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.ReplaceConfirm)
        assertThat(downloadCalls).isEqualTo(0)

        vm.onEvent(CloudEvent.ConfirmReplace)
        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.UnlockSetup)
        setUnlockAndSubmit()
        advanceUntilIdle()

        assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Done)
        assertThat(downloadCalls).isEqualTo(1)
        assertThat(importCalls).isEqualTo(1)
        assertThat(capturedTarget).isEqualTo(ImportTarget.SETTINGS_REPLACE)
    }

    @Test
    fun `settings replace confirm cancel closes flow with zero download hash or import`() =
        runTest(dispatcher) {
            vm = newViewModel(target = ImportTarget.SETTINGS_REPLACE)
            signInAndAdvance()
            vm.onEvent(CloudEvent.ConfirmDownload)
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.ReplaceConfirm)

            vm.onEvent(CloudEvent.CancelToModeChoice)
            advanceUntilIdle()

            // SETTINGS_REPLACE initial step is SignIn; cancel still closes the
            // Settings sheet via the CancelToModeChoice nav and writes nothing.
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.SignIn)
            assertThat(downloadCalls).isEqualTo(0)
            assertThat(hashCalls).isEmpty()
            assertThat(importCalls).isEqualTo(0)
            assertThat(capturedTarget).isNull()
        }

    @Test
    fun `google signer with null profile email is prefilled from session email never placeholder`() =
        runTest(dispatcher) {
            googleAvailable = true
            googleToken = "synthetic-google-id-token"
            fakeSessionEmail = "google-session@example.invalid"
            downloadResult = downloadWithEmail(null)
            signInOutcome = signedIn(email = null)
            vm = newViewModel()

            vm.onEvent(CloudEvent.GoogleSignIn(FakeUiContext))
            advanceUntilIdle()
            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.DataFound)

            vm.onEvent(CloudEvent.ConfirmDownload)
            setUnlockAndSubmit()
            advanceUntilIdle()

            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Done)
            assertThat(sessionEmailCalls).isGreaterThan(0)
            val signing = capturedDownload!!.profiles.first { it.id == SIGNER_ID }
            assertThat(signing.email).isEqualTo("google-session@example.invalid")
            val mapped = CloudImportMapper.mapMaster(
                capturedDownload!!, SIGNER_ID, capturedHash!!, { "random-hash" }, NOW,
            )
            assertThat(mapped.users.first { it.id == SIGNER_ID }.email)
                .isEqualTo("google-session@example.invalid")
            assertThat(mapped.report.placeholderEmails).isEqualTo(0)
        }

    @Test
    fun `hash and mapping run on injected default dispatcher not main and importing state is shown`() =
        runTest(dispatcher) {
            val tracking = TrackingDispatcher(dispatcher)
            workDispatcher = tracking
            vm = newViewModel()
            signInAndAdvance()
            vm.onEvent(CloudEvent.ConfirmDownload)
            setUnlockAndSubmit()
            advanceUntilIdle()

            assertThat(vm.uiState.value.step).isEqualTo(CloudStep.Done)
            assertThat(tracking.dispatches).isAtLeast(2)
            assertThat(stepAtMap).isEqualTo(CloudStep.Importing)
            assertThat(callOrder).containsExactly("hash", "map", "import").inOrder()
        }

    @Test
    fun `counts text uses correct singular and plural labels`() {
        assertThat(countsText(CloudCounts(1, 0, 2, 1, 0, 3))).isEqualTo(
            "1 item · 0 parties · 2 invoices · 1 voucher · 0 purchase orders · 3 movements",
        )
    }

    // ---------------------------------------------------------------- helpers

    private fun newViewModel(target: ImportTarget = ImportTarget.FIRST_RUN): CloudViewModel =
        CloudViewModel(
            target = target,
            clock = FakeClock(NOW),
            signIn = { email, password ->
                signInCalls += email to password
                signInOutcome
            },
            signOut = { signOutCalls++ },
            fetchCounts = { _ ->
                fetchCountCalls++
                counts
            },
            isLocalStoreEmpty = { requestedTarget ->
                localStoreEmptyCalls++
                check(requestedTarget == ImportTarget.SETTINGS_REPLACE)
                localStoreEmptyForImport
            },
            download = { _, onProgress ->
                downloadCalls++
                downloadFailure?.let { throw it }
                val first = CloudDownloadProgress("companies", 1, 1)
                progressEvents += first
                onProgress(first)
                val second = CloudDownloadProgress("stock_items", counts.items, counts.items)
                progressEvents += second
                onProgress(second)
                downloadResult
            },
            hash = { chars ->
                callOrder += "hash"
                val text = String(chars)
                hashCalls += text
                "hashed-$text"
            },
            randomUserPasswordHash = { "random-hash" },
            map = { dl, uid, hash, now ->
                stepAtMap = vm.uiState.value.step
                callOrder += "map"
                mapCalls++
                capturedDownload = dl
                capturedHash = hash
                check(now == NOW)
                mapFailure?.let { throw it }
                mappedFixture()
            },
            importStore = { mapped, target, uid ->
                callOrder += "import"
                importCalls++
                capturedMapped = mapped
                capturedTarget = target
                capturedSigningUserId = uid
                importResult
            },
            googleIdTokenProvider = object : GoogleIdTokenProvider {
                override suspend fun requestIdToken(uiContext: GoogleSignInUiContext): String? {
                    googleIdTokenCalls++
                    googleUiContexts += uiContext
                    return googleToken
                }
            },
            signInWithGoogle = { token ->
                signInWithGoogleCalls += token
                signInOutcome
            },
            googleAvailable = googleAvailable,
            sessionEmail = { sessionEmailCalls++; fakeSessionEmail },
            defaultDispatcher = workDispatcher,
        )

    private fun resetFakes() {
        callOrder = mutableListOf()
        signInCalls = mutableListOf()
        signInOutcome = signedIn()
        signOutCalls = 0
        fetchCountCalls = 0
        localStoreEmptyForImport = true
        localStoreEmptyCalls = 0
        counts = COUNTS
        downloadCalls = 0
        downloadResult = downloadWithEmail("downloaded@example.invalid")
        downloadFailure = null
        hashCalls = mutableListOf()
        mapCalls = 0
        mapFailure = null
        capturedDownload = null
        capturedMapped = null
        capturedHash = null
        capturedTarget = null
        capturedSigningUserId = null
        importCalls = 0
        importResult = CloudImportResult.Success(SUMMARY)
        progressEvents.clear()
        finished.clear()
        googleAvailable = false
        googleToken = null
        googleIdTokenCalls = 0
        signInWithGoogleCalls.clear()
        googleUiContexts.clear()
        fakeSessionEmail = null
        sessionEmailCalls = 0
        workDispatcher = dispatcher
        stepAtMap = null
    }

    private fun TestScope.signInAndAdvance(email: String = "owner@example.invalid") {
        vm.onEvent(CloudEvent.ChooseCloud)
        vm.onEvent(CloudEvent.EmailChanged(email))
        vm.onEvent(CloudEvent.PasswordChanged("cloud-pass"))
        vm.onEvent(CloudEvent.SubmitSignIn)
        advanceUntilIdle()
    }

    private fun setUnlockAndSubmit() {
        vm.onEvent(CloudEvent.UnlockPasswordChanged("unlock-pass-123"))
        vm.onEvent(CloudEvent.UnlockConfirmChanged("unlock-pass-123"))
        vm.onEvent(CloudEvent.SubmitUnlockAndImport)
    }

    private fun signedIn(
        role: String = "admin",
        email: String? = "profile@example.invalid",
        relinked: Boolean = false,
    ) = CloudAuthOutcome.SignedIn(
        profile = CloudProfile(
            authUserId = SIGNER_ID,
            companyId = COMPANY_ID,
            username = "signer",
            email = email,
            fullName = "Synthetic Owner",
            role = role,
        ),
        company = CloudCompanySnapshot(
            id = COMPANY_ID,
            name = "Synthetic Store",
            status = "active",
            onboardingCompletedAtEpochMs = NOW,
            shopType = "retail",
        ),
        relinked = relinked,
    )

    private fun downloadWithEmail(signingEmail: String?): CloudDownload = CloudDownload(
        company = CloudCompanyDto(id = COMPANY_ID, name = "Synthetic Store"),
        profiles = listOf(
            CloudProfileDto(id = SIGNER_ID, username = "signer", email = signingEmail, role = "admin"),
            CloudProfileDto(id = "other-user", username = "staff", email = "staff@example.invalid", role = "inventor"),
        ),
        categories = emptyList(),
        companyPresets = emptyList(),
        customPresets = emptyList(),
        parties = emptyList(),
        items = emptyList(),
        counts = COUNTS,
    )

    private fun mappedFixture(): MappedImport {
        val download = downloadWithEmail("downloaded@example.invalid")
        val master = CloudImportMapper.mapMaster(download, SIGNER_ID, "hashed-unlock-pass-123", { "random-hash" }, NOW)
        val financial = CloudImportMapper.mapFinancial(download, master, NOW)
        return MappedImport(master, financial, CloudReconciliation.deriveFromDownload(download))
    }

    private class TrackingDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
        var dispatches = 0
            private set
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatches++
            delegate.dispatch(context, block)
        }
    }

    private class FakeClock(private val now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        object FakeUiContext : GoogleSignInUiContext
        const val SIGNER_ID = "signer-1"
        const val COMPANY_ID = "synthetic-company"
        const val NOW = 1_764_000_000_000L
        val COUNTS = CloudCounts(items = 2, parties = 3, invoices = 4, vouchers = 5, purchaseOrders = 6, movements = 7)
        val SUMMARY = CloudImportSummary(
            companyId = COMPANY_ID,
            counts = COUNTS,
            invoiceGrandTotalPaise = 0,
            stockSumMilli = 0,
            derivedDebtPaise = 0,
            skippedPartyCount = 0,
            stockDriftWarnings = 0,
        )
    }
}
