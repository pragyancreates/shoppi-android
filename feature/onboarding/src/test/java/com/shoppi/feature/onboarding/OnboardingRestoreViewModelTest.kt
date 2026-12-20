package com.shoppi.feature.onboarding

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.backup.BackupException
import com.shoppi.data.backup.InstallOutcome
import com.shoppi.data.backup.MAX_BACKUP_DATABASE_BYTES
import com.shoppi.data.backup.VerifiedBackup
import com.shoppi.data.onboarding.FinishOnboardingResult
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.Instant

/**
 * First-run restore state machine (M20 Task 6): actor-less flow over the
 * faked backup seams. Pinned behaviours: WrongPassphrase/inspect failures
 * keep the picked temp for retry (controller ruling R8, unlike the
 * Settings flow); dismiss deletes the pick; install pre-close refusal
 * returns to Passphrase with the candidate discarded and the pick
 * retained for re-inspect; the post-restart notice is consumed exactly once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingRestoreViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private lateinit var fake: FakeBackup

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        fake = FakeBackup()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newViewModel(
        onRestorePickAccepted: () -> Unit = {},
        restoreMaxBytes: Long = MAX_BACKUP_DATABASE_BYTES,
    ): OnboardingViewModel = OnboardingViewModel(
        loadDraft = { null },
        saveDraft = { },
        clearDraft = { },
        finish = { _, _ ->
            FinishOnboardingResult.Success(companyId = "company-1", userId = "user-1")
        },
        backupInspect = { file, passphrase ->
            fake.inspectCalls += 1
            fake.lastInspectFile = file
            fake.lastInspectPassphrase = passphrase
            fake.inspectError?.let { throw it }
            fake.inspectResult ?: throw AssertionError("inspectResult not configured")
        },
        backupInstall = { verified, passphrase, actorRole ->
            fake.installCalls += 1
            fake.lastInstallVerified = verified
            fake.lastInstallPassphrase = passphrase
            fake.lastInstallRole = actorRole
            fake.installGate?.await()
            fake.installError?.let { throw it }
            InstallOutcome.INSTALLED_RESTARTING
        },
        backupDiscard = { verified -> fake.discarded += verified },
        consumeBackupNotice = {
            fake.consumeCalls += 1
            if (fake.consumeCalls == 1) fake.notice else null
        },
        onRestorePickAccepted = onRestorePickAccepted,
        restoreMaxBytes = restoreMaxBytes,
    )

    private fun verifiedBackup() = VerifiedBackup(
        candidateFile = File("candidate.db"),
        schemaVersion = 9,
        companyId = "company-9",
        companyName = "My Shop",
        createdAtEpochMillis = CREATED_AT,
    )

    private fun pickFile(): File = File.createTempFile("pick-", ".zip").apply {
        writeBytes(byteArrayOf(1, 2, 3))
    }

    @Test
    fun fullFlowPickPassphraseInspectConfirmInstallWithNullActorRole() =
        runTest(dispatcher) {
            fake.installGate = CompletableDeferred()
            val vm = newViewModel()
            advanceUntilIdle()
            val pick = pickFile()
            vm.onEvent(OnboardingEvent.RestoreFileChosen(pick))
            assertThat(vm.uiState.value.restoreState)
                .isEqualTo(OnboardingRestoreState.Passphrase(pick, null))

            val verified = verifiedBackup()
            fake.inspectResult = verified
            vm.onEvent(OnboardingEvent.RestorePassphraseConfirmed("backup-pass-123"))
            advanceUntilIdle()
            assertThat(vm.uiState.value.restoreState)
                .isEqualTo(OnboardingRestoreState.Confirm(verified, "backup-pass-123", pickFile = pick))
            assertThat(fake.inspectCalls).isEqualTo(1)
            assertThat(fake.lastInspectFile).isEqualTo(pick)
            assertThat(fake.lastInspectPassphrase).isEqualTo("backup-pass-123")

            vm.onEvent(OnboardingEvent.RestoreInstallConfirmed)
            runCurrent()
            assertThat(vm.uiState.value.restoreState)
                .isEqualTo(OnboardingRestoreState.Working)
            assertThat(fake.installCalls).isEqualTo(1)
            assertThat(fake.lastInstallVerified).isEqualTo(verified)
            assertThat(fake.lastInstallPassphrase).isEqualTo("backup-pass-123")
            assertThat(fake.lastInstallRole).isNull()
            assertThat(fake.discarded).isEmpty()

            fake.installGate?.complete(Unit)
            advanceUntilIdle()
            assertThat(vm.uiState.value.restoreState)
                .isEqualTo(OnboardingRestoreState.Idle)
            assertThat(vm.uiState.value.step).isEqualTo(OnboardingStep.Welcome)
            assertThat(pick.exists()).isFalse()
            assertThat(fake.discarded).isEmpty()
        }

    @Test
    fun wrongPassphraseStaysOnPassphraseWithPinnedMessageAndPickRetained() =
        runTest(dispatcher) {
            fake.inspectError = BackupException.WrongPassphrase
            val vm = newViewModel()
            advanceUntilIdle()
            val pick = pickFile()
            vm.onEvent(OnboardingEvent.RestoreFileChosen(pick))

            vm.onEvent(OnboardingEvent.RestorePassphraseConfirmed("wrong-pass-123"))
            advanceUntilIdle()

            val state = vm.uiState.value.restoreState
            assertThat(state).isInstanceOf(OnboardingRestoreState.Passphrase::class.java)
            state as OnboardingRestoreState.Passphrase
            assertThat(state.file).isEqualTo(pick)
            assertThat(state.error)
                .isEqualTo("Incorrect passphrase \u2014 this backup could not be opened.")
            assertThat(fake.inspectCalls).isEqualTo(1)
            assertThat(pick.exists()).isTrue()
            assertThat(fake.discarded).isEmpty()
        }

    @Test
    fun retryWithCorrectPassphraseSucceedsAfterWrongPassphraseFailure() =
        runTest(dispatcher) {
            fake.inspectError = BackupException.WrongPassphrase
            val vm = newViewModel()
            advanceUntilIdle()
            val pick = pickFile()
            vm.onEvent(OnboardingEvent.RestoreFileChosen(pick))
            vm.onEvent(OnboardingEvent.RestorePassphraseConfirmed("wrong-pass-123"))
            advanceUntilIdle()
            assertThat(vm.uiState.value.restoreState)
                .isEqualTo(
                    OnboardingRestoreState.Passphrase(
                        pick,
                        "Incorrect passphrase \u2014 this backup could not be opened.",
                    ),
                )

            val verified = verifiedBackup()
            fake.inspectError = null
            fake.inspectResult = verified
            vm.onEvent(OnboardingEvent.RestorePassphraseConfirmed("backup-pass-123"))
            advanceUntilIdle()

            assertThat(vm.uiState.value.restoreState)
                .isEqualTo(OnboardingRestoreState.Confirm(verified, "backup-pass-123", pickFile = pick))
            assertThat(fake.inspectCalls).isEqualTo(2)
            assertThat(pick.exists()).isTrue()
            assertThat(fake.discarded).isEmpty()
        }

    @Test
    fun otherBackupExceptionOnInspectSurfacesItsMessageAndRetainsPick() =
        runTest(dispatcher) {
            fake.inspectError = BackupException.InvalidBackup()
            val vm = newViewModel()
            advanceUntilIdle()
            val pick = pickFile()
            vm.onEvent(OnboardingEvent.RestoreFileChosen(pick))

            vm.onEvent(OnboardingEvent.RestorePassphraseConfirmed("backup-pass-123"))
            advanceUntilIdle()

            assertThat(vm.uiState.value.restoreState)
                .isEqualTo(
                    OnboardingRestoreState.Passphrase(
                        pick,
                        "This file is not a valid Shoppi backup.",
                    ),
                )
            assertThat(pick.exists()).isTrue()
            assertThat(fake.discarded).isEmpty()
        }

    @Test
    fun unexpectedInspectExceptionSurfacesGenericRestoreMessageAndRetainsPick() =
        runTest(dispatcher) {
            fake.inspectError = RuntimeException("boom")
            val vm = newViewModel()
            advanceUntilIdle()
            val pick = pickFile()
            vm.onEvent(OnboardingEvent.RestoreFileChosen(pick))

            vm.onEvent(OnboardingEvent.RestorePassphraseConfirmed("backup-pass-123"))
            advanceUntilIdle()

            assertThat(vm.uiState.value.restoreState)
                .isEqualTo(
                    OnboardingRestoreState.Passphrase(
                        pick,
                        "Could not restore the backup. Your current data is unchanged.",
                    ),
                )
            assertThat(pick.exists()).isTrue()
            assertThat(fake.discarded).isEmpty()
        }

    @Test
    fun dismissFromPassphraseDeletesPickAndReturnsIdle() = runTest(dispatcher) {
        val vm = newViewModel()
        advanceUntilIdle()
        val pick = pickFile()
        vm.onEvent(OnboardingEvent.RestoreFileChosen(pick))

        vm.onEvent(OnboardingEvent.RestoreDismissed)
        advanceUntilIdle()

        assertThat(vm.uiState.value.restoreState)
            .isEqualTo(OnboardingRestoreState.Idle)
        assertThat(pick.exists()).isFalse()
        assertThat(fake.discarded).isEmpty()
    }

    @Test
    fun dismissFromConfirmDiscardsCandidateAndDeletesPick() = runTest(dispatcher) {
        val vm = newViewModel()
        advanceUntilIdle()
        val pick = pickFile()
        val verified = verifiedBackup()
        fake.inspectResult = verified
        vm.onEvent(OnboardingEvent.RestoreFileChosen(pick))
        vm.onEvent(OnboardingEvent.RestorePassphraseConfirmed("backup-pass-123"))
        advanceUntilIdle()
        assertThat(vm.uiState.value.restoreState)
            .isEqualTo(OnboardingRestoreState.Confirm(verified, "backup-pass-123", pickFile = pick))

        vm.onEvent(OnboardingEvent.RestoreDismissed)
        advanceUntilIdle()

        assertThat(vm.uiState.value.restoreState)
            .isEqualTo(OnboardingRestoreState.Idle)
        assertThat(fake.discarded).containsExactly(verified)
        assertThat(pick.exists()).isFalse()
    }

    @Test
    fun installPreCloseRefusalSurfacesOnPassphraseCandidateDiscardedPickRetained() =
        runTest(dispatcher) {
            fake.installError = BackupException.InvalidBackup()
            val vm = newViewModel()
            advanceUntilIdle()
            val pick = pickFile()
            val verified = verifiedBackup()
            fake.inspectResult = verified
            vm.onEvent(OnboardingEvent.RestoreFileChosen(pick))
            vm.onEvent(OnboardingEvent.RestorePassphraseConfirmed("backup-pass-123"))
            advanceUntilIdle()

            vm.onEvent(OnboardingEvent.RestoreInstallConfirmed)
            advanceUntilIdle()

            val state = vm.uiState.value.restoreState
            assertThat(state).isInstanceOf(OnboardingRestoreState.Passphrase::class.java)
            state as OnboardingRestoreState.Passphrase
            assertThat(state.file).isEqualTo(pick)
            assertThat(state.error).isEqualTo("This file is not a valid Shoppi backup.")
            assertThat(fake.installCalls).isEqualTo(1)
            assertThat(fake.lastInstallRole).isNull()
            assertThat(fake.discarded).containsExactly(verified)
            assertThat(pick.exists()).isTrue()

            vm.onEvent(OnboardingEvent.RestoreDismissed)
            advanceUntilIdle()
            assertThat(vm.uiState.value.restoreState)
                .isEqualTo(OnboardingRestoreState.Idle)
            assertThat(pick.exists()).isFalse()
        }

    @Test
    fun installUnexpectedExceptionSurfacesGenericMessageOnPassphrase() =
        runTest(dispatcher) {
            fake.installError = RuntimeException("boom")
            val vm = newViewModel()
            advanceUntilIdle()
            val pick = pickFile()
            val verified = verifiedBackup()
            fake.inspectResult = verified
            vm.onEvent(OnboardingEvent.RestoreFileChosen(pick))
            vm.onEvent(OnboardingEvent.RestorePassphraseConfirmed("backup-pass-123"))
            advanceUntilIdle()

            vm.onEvent(OnboardingEvent.RestoreInstallConfirmed)
            advanceUntilIdle()

            val state = vm.uiState.value.restoreState
            assertThat(state).isInstanceOf(OnboardingRestoreState.Passphrase::class.java)
            state as OnboardingRestoreState.Passphrase
            assertThat(state.file).isEqualTo(pick)
            assertThat(state.error)
                .isEqualTo("Could not restore the backup. Your current data is unchanged.")
            assertThat(fake.discarded).containsExactly(verified)
            assertThat(pick.exists()).isTrue()
        }

    @Test
    fun installFailureGoesToPassphraseWithPickRetainedAndReinspectCanProceed() =
        runTest(dispatcher) {
            fake.installError = BackupException.InvalidBackup()
            val vm = newViewModel()
            advanceUntilIdle()
            val pick = pickFile()
            val verified = verifiedBackup()
            fake.inspectResult = verified
            vm.onEvent(OnboardingEvent.RestoreFileChosen(pick))
            vm.onEvent(OnboardingEvent.RestorePassphraseConfirmed("backup-pass-123"))
            advanceUntilIdle()
            assertThat(vm.uiState.value.restoreState)
                .isEqualTo(OnboardingRestoreState.Confirm(verified, "backup-pass-123", pickFile = pick))

            vm.onEvent(OnboardingEvent.RestoreInstallConfirmed)
            advanceUntilIdle()

            val failedState = vm.uiState.value.restoreState
            assertThat(failedState).isInstanceOf(OnboardingRestoreState.Passphrase::class.java)
            failedState as OnboardingRestoreState.Passphrase
            assertThat(failedState.file).isEqualTo(pick)
            assertThat(failedState.error).isEqualTo("This file is not a valid Shoppi backup.")
            assertThat(fake.discarded).containsExactly(verified)
            assertThat(pick.exists()).isTrue()

            fake.installError = null
            val verified2 = verifiedBackup()
            fake.inspectResult = verified2
            vm.onEvent(OnboardingEvent.RestorePassphraseConfirmed("backup-pass-123"))
            advanceUntilIdle()
            assertThat(vm.uiState.value.restoreState)
                .isEqualTo(OnboardingRestoreState.Confirm(verified2, "backup-pass-123", pickFile = pick))
            assertThat(fake.inspectCalls).isEqualTo(2)
            assertThat(fake.lastInspectFile).isEqualTo(pick)

            vm.onEvent(OnboardingEvent.RestoreInstallConfirmed)
            advanceUntilIdle()
            assertThat(fake.installCalls).isEqualTo(2)
            assertThat(fake.lastInstallVerified).isEqualTo(verified2)
            assertThat(vm.uiState.value.restoreState).isEqualTo(OnboardingRestoreState.Idle)
            assertThat(pick.exists()).isFalse()
        }

    @Test
    fun dismissDuringWorkingIsIgnored() = runTest(dispatcher) {
        fake.installGate = CompletableDeferred()
        val vm = newViewModel()
        advanceUntilIdle()
        val pick = pickFile()
        fake.inspectResult = verifiedBackup()
        vm.onEvent(OnboardingEvent.RestoreFileChosen(pick))
        vm.onEvent(OnboardingEvent.RestorePassphraseConfirmed("backup-pass-123"))
        advanceUntilIdle()

        vm.onEvent(OnboardingEvent.RestoreInstallConfirmed)
        runCurrent()
        assertThat(vm.uiState.value.restoreState)
            .isEqualTo(OnboardingRestoreState.Working)

        vm.onEvent(OnboardingEvent.RestoreDismissed)
        runCurrent()
        assertThat(vm.uiState.value.restoreState)
            .isEqualTo(OnboardingRestoreState.Working)
        assertThat(fake.discarded).isEmpty()
        assertThat(pick.exists()).isTrue()

        fake.installGate?.complete(Unit)
        advanceUntilIdle()
        assertThat(vm.uiState.value.restoreState)
            .isEqualTo(OnboardingRestoreState.Idle)
        assertThat(pick.exists()).isFalse()
    }

    @Test
    fun noticeConsumedOnceIntoRestoreMessageAndDismissClearsIt() =
        runTest(dispatcher) {
            fake.notice = "Restore did not complete. Your previous data is unchanged."
            val vm = newViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.restoreMessage)
                .isEqualTo("Restore did not complete. Your previous data is unchanged.")
            assertThat(vm.uiState.value.restoreState)
                .isEqualTo(OnboardingRestoreState.Idle)
            assertThat(fake.consumeCalls).isEqualTo(1)

            vm.onEvent(OnboardingEvent.RestoreMessageDismissed)
            advanceUntilIdle()
            assertThat(vm.uiState.value.restoreMessage).isNull()

            val second = newViewModel()
            advanceUntilIdle()
            assertThat(second.uiState.value.restoreMessage).isNull()
            assertThat(fake.consumeCalls).isEqualTo(2)
        }

    @Test
    fun copyFailureSetsGenericRestoreMessageAndStaysIdle() = runTest(dispatcher) {
        val vm = newViewModel()
        advanceUntilIdle()
        assertThat(vm.uiState.value.restoreMessage).isNull()

        vm.onEvent(OnboardingEvent.RestoreCopyFailed)
        advanceUntilIdle()

        assertThat(vm.uiState.value.restoreMessage)
            .isEqualTo("Could not restore the backup. Your current data is unchanged.")
        assertThat(vm.uiState.value.restoreState)
            .isEqualTo(OnboardingRestoreState.Idle)
    }

    @Test
    fun restoreRejectsOversizedAndClearsBusyOnFailure() = runTest(dispatcher) {
        // Backup-domain bound is injected small so the JVM pin needs no
        // 1 GiB fixture; production uses MAX_BACKUP_DATABASE_BYTES.
        val vm = newViewModel(restoreMaxBytes = 8L)
        advanceUntilIdle()

        // Busy (single-flight) is entered before the SAF copy starts.
        vm.onEvent(OnboardingEvent.RestoreBackupClicked)
        assertThat(vm.uiState.value.restoreBusy).isTrue()

        val oversized = oversizedPickFile(9)
        vm.onEvent(OnboardingEvent.RestoreFileChosen(oversized))
        advanceUntilIdle()

        assertThat(vm.uiState.value.restoreBusy).isFalse()
        assertThat(vm.uiState.value.restoreState).isEqualTo(OnboardingRestoreState.Idle)
        assertThat(vm.uiState.value.restoreMessage)
            .isEqualTo("Backup file is too large to restore.")
        assertThat(oversized.exists()).isFalse()
    }

    @Test
    fun streamingOversizedEventClearsBusyWithBackupDomainMessage() = runTest(dispatcher) {
        // The screen emits RestoreFileTooLarge when the streaming copy
        // crosses the shared backup bound; pin that VM-seam terminal path.
        val vm = newViewModel()
        advanceUntilIdle()
        vm.onEvent(OnboardingEvent.RestoreBackupClicked)
        assertThat(vm.uiState.value.restoreBusy).isTrue()

        vm.onEvent(OnboardingEvent.RestoreFileTooLarge)
        advanceUntilIdle()

        assertThat(vm.uiState.value.restoreBusy).isFalse()
        assertThat(vm.uiState.value.restoreState).isEqualTo(OnboardingRestoreState.Idle)
        assertThat(vm.uiState.value.restoreMessage)
            .isEqualTo("Backup file is too large to restore.")
        // Single-flight is intact: a later pick is still accepted.
        vm.onEvent(OnboardingEvent.RestoreBackupClicked)
        assertThat(vm.uiState.value.restoreBusy).isTrue()
    }

    @Test
    fun nonIdleRestoreFileChosenDoesNotForceIdleAndDeletesStrayPick() = runTest(dispatcher) {
        val vm = newViewModel(restoreMaxBytes = 8L)
        advanceUntilIdle()
        val pick = pickFile()
        fake.inspectResult = verifiedBackup()
        vm.onEvent(OnboardingEvent.RestoreFileChosen(pick))
        advanceUntilIdle()
        assertThat(vm.uiState.value.restoreState)
            .isEqualTo(OnboardingRestoreState.Passphrase(pick, null))

        val stray = oversizedPickFile(9)
        vm.onEvent(OnboardingEvent.RestoreFileChosen(stray))
        advanceUntilIdle()

        // Oversized stray must not reset an active Passphrase dialog, and its
        // temp is deleted; the owned pick survives.
        assertThat(vm.uiState.value.restoreState)
            .isEqualTo(OnboardingRestoreState.Passphrase(pick, null))
        assertThat(stray.exists()).isFalse()
        assertThat(pick.exists()).isTrue()

        val straySmall = File.createTempFile("stray-", ".zip").apply { writeBytes(byteArrayOf(1)) }
        vm.onEvent(OnboardingEvent.RestoreFileChosen(straySmall))
        advanceUntilIdle()
        assertThat(straySmall.exists()).isFalse()
        assertThat(vm.uiState.value.restoreState)
            .isEqualTo(OnboardingRestoreState.Passphrase(pick, null))
    }

    @Test
    fun duplicateRestorePickClicksAreIgnoredWhileBusy() = runTest(dispatcher) {
        var accepted = 0
        val vm = newViewModel(onRestorePickAccepted = { accepted += 1 })
        advanceUntilIdle()

        vm.onEvent(OnboardingEvent.RestoreBackupClicked)
        vm.onEvent(OnboardingEvent.RestoreBackupClicked)
        assertThat(accepted).isEqualTo(1)
        assertThat(vm.uiState.value.restoreBusy).isTrue()

        // Cancel is a terminal path: busy clears and a later pick is accepted.
        vm.onEvent(OnboardingEvent.RestorePickCancelled)
        assertThat(vm.uiState.value.restoreBusy).isFalse()
        vm.onEvent(OnboardingEvent.RestoreBackupClicked)
        assertThat(accepted).isEqualTo(2)
    }

    private fun oversizedPickFile(sizeBytes: Int): File =
        File.createTempFile("oversized-", ".zip").apply {
            writeBytes(ByteArray(sizeBytes))
        }

    private class FakeBackup {
        var inspectCalls = 0
        var lastInspectFile: File? = null
        var lastInspectPassphrase: String? = null
        var inspectError: Exception? = null
        var inspectResult: VerifiedBackup? = null

        var installCalls = 0
        var lastInstallVerified: VerifiedBackup? = null
        var lastInstallPassphrase: String? = null
        var lastInstallRole: Role? = null
        var installError: Exception? = null
        var installGate: CompletableDeferred<Unit>? = null

        val discarded = mutableListOf<VerifiedBackup>()

        var consumeCalls = 0
        var notice: String? = null
    }

    private companion object {
        val CREATED_AT: Long = Instant.parse("2026-01-15T12:00:00Z").toEpochMilli()
    }
}
