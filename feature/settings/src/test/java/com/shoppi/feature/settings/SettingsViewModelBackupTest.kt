package com.shoppi.feature.settings

import androidx.lifecycle.SavedStateHandle
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.backup.BackupException
import com.shoppi.data.backup.InstallOutcome
import com.shoppi.data.backup.VerifiedBackup
import com.shoppi.data.clock.Clock
import com.shoppi.data.settings.SettingsResult
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.model.auth.Role
import com.shoppi.model.backup.BackupManifest
import com.shoppi.model.backup.backupFileName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelBackupTest {

    private val dispatcher = StandardTestDispatcher()

    private lateinit var sessionManager: SessionManager
    private lateinit var fake: FakeBackup

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        })
        fake = FakeBackup()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private var liveRole: Role? = Role.ADMIN

    private fun newViewModel(role: Role? = Role.ADMIN): SettingsViewModel = SettingsViewModel(
        sessionManager = sessionManager,
        loadCompanyId = { "company-1" },
        loadRole = { if (role == Role.ADMIN) liveRole else role },
        observeCompany = { MutableStateFlow(sampleCompany()) },
        saveShopOwner = { id, _ -> SettingsResult.Success(id) },
        savedStateHandle = SavedStateHandle(),
        backupExport = { actorRole, passphrase, destFile ->
            fake.exportCalls += 1
            fake.lastExportRole = actorRole
            fake.lastExportPassphrase = passphrase
            fake.lastExportDest = destFile
            fake.exportGate?.await()
            fake.exportError?.let { throw it }
            destFile.writeBytes(byteArrayOf(1, 2, 3))
            fake.exportManifest
        },
        backupInspect = { file, passphrase ->
            fake.inspectCalls += 1
            fake.inspectFiles += file
            fake.lastInspectFile = file
            fake.lastInspectPassphrase = passphrase
            fake.inspectError?.let { throw it }
            fake.inspectResult
                ?: throw AssertionError("inspectResult not configured")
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
        backupTempFile = { File.createTempFile("test-backup-", ".shoppi-backup") },
    )

    private fun unlockAdmin() {
        sessionManager.unlock("admin-1")
    }

    private fun verifiedBackup(companyId: String = "company-1") = VerifiedBackup(
        candidateFile = File("candidate.db"),
        schemaVersion = 9,
        companyId = companyId,
        companyName = "Other Shop",
        createdAtEpochMillis = CREATED_AT,
    )

    private fun reachExportPassphrase(vm: SettingsViewModel) {
        vm.onEvent(SettingsEvent.BackupExportClicked)
        val state = vm.uiState.value.backupState
        assertThat(state).isInstanceOf(BackupUiState.ExportPassphrase::class.java)
        assertThat((state as BackupUiState.ExportPassphrase).error).isNull()
    }

    private fun reachRestoreConfirm(vm: SettingsViewModel, pick: File) {
        vm.onEvent(SettingsEvent.BackupFileChosen(pick))
        vm.onEvent(SettingsEvent.BackupPassphraseConfirmed("backup-pass-123"))
    }

    @Test
    fun `export short passphrase keeps dialog with exact error and no repo call`() =
        runTest(dispatcher) {
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()
            reachExportPassphrase(vm)

            vm.onEvent(SettingsEvent.BackupExportPassphraseConfirmed("short", "short"))
            advanceUntilIdle()

            val state = vm.uiState.value.backupState
            assertThat(state).isInstanceOf(BackupUiState.ExportPassphrase::class.java)
            assertThat((state as BackupUiState.ExportPassphrase).error)
                .isEqualTo("Passphrase must be at least 8 characters.")
            assertThat(fake.exportCalls).isEqualTo(0)
        }

    @Test
    fun `export mismatch passphrase keeps dialog with exact error and no repo call`() =
        runTest(dispatcher) {
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()
            reachExportPassphrase(vm)

            vm.onEvent(
                SettingsEvent.BackupExportPassphraseConfirmed("backup-pass-123", "backup-pass-124"),
            )
            advanceUntilIdle()

            val state = vm.uiState.value.backupState
            assertThat(state).isInstanceOf(BackupUiState.ExportPassphrase::class.java)
            assertThat((state as BackupUiState.ExportPassphrase).error)
                .isEqualTo("Passphrases do not match.")
            assertThat(fake.exportCalls).isEqualTo(0)
        }

    @Test
    fun `export success ExportReady then written Message with temp discarded`() =
        runTest(dispatcher) {
            fake.exportGate = CompletableDeferred()
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()
            reachExportPassphrase(vm)

            vm.onEvent(
                SettingsEvent.BackupExportPassphraseConfirmed("backup-pass-123", "backup-pass-123"),
            )
            runCurrent()
            assertThat(vm.uiState.value.backupState).isEqualTo(BackupUiState.Exporting)
            assertThat(fake.lastExportRole).isEqualTo(Role.ADMIN)
            assertThat(fake.lastExportPassphrase).isEqualTo("backup-pass-123")

            fake.exportGate?.complete(Unit)
            advanceUntilIdle()

            val ready = vm.uiState.value.backupState
            assertThat(ready).isInstanceOf(BackupUiState.ExportReady::class.java)
            ready as BackupUiState.ExportReady
            assertThat(ready.file).isEqualTo(fake.lastExportDest)
            assertThat(ready.suggestedName).isEqualTo(backupFileName(CREATED_AT))
            assertThat(ready.file.exists()).isTrue()

            vm.onEvent(SettingsEvent.BackupExportWritten)
            advanceUntilIdle()

            assertThat(vm.uiState.value.backupState)
                .isEqualTo(BackupUiState.Message("Backup exported"))
            assertThat(ready.file.exists()).isFalse()
        }

    @Test
    fun `export typed failure surfaces message and deletes temp`() = runTest(dispatcher) {
        fake.exportError = BackupException.NoLiveCompany
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()
        reachExportPassphrase(vm)

        vm.onEvent(
            SettingsEvent.BackupExportPassphraseConfirmed("backup-pass-123", "backup-pass-123"),
        )
        advanceUntilIdle()

        assertThat(vm.uiState.value.backupState)
            .isEqualTo(BackupUiState.Message("No shop data to back up."))
        assertThat(fake.lastExportDest?.exists()).isFalse()
    }

    @Test
    fun `export write failure surfaces generic export message and deletes temp`() =
        runTest(dispatcher) {
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()
            reachExportPassphrase(vm)
            vm.onEvent(
                SettingsEvent.BackupExportPassphraseConfirmed("backup-pass-123", "backup-pass-123"),
            )
            advanceUntilIdle()
            val ready = vm.uiState.value.backupState as BackupUiState.ExportReady

            vm.onEvent(SettingsEvent.BackupExportWriteFailed)
            advanceUntilIdle()

            assertThat(vm.uiState.value.backupState).isEqualTo(
                BackupUiState.Message("Could not export the backup. Please try again."),
            )
            assertThat(ready.file.exists()).isFalse()
        }

    @Test
    fun `inspect wrong passphrase surfaces inline on passphrase state and retains pick`() =
        runTest(dispatcher) {
            fake.inspectError = BackupException.WrongPassphrase
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()
            val pick = File.createTempFile("pick-", ".zip")
            vm.onEvent(SettingsEvent.BackupFileChosen(pick))
            assertThat(vm.uiState.value.backupState)
                .isEqualTo(BackupUiState.RestorePassphrase(pick, null))

            vm.onEvent(SettingsEvent.BackupPassphraseConfirmed("wrong-pass-123"))
            advanceUntilIdle()

            val state = vm.uiState.value.backupState
            assertThat(state).isInstanceOf(BackupUiState.RestorePassphrase::class.java)
            assertThat((state as BackupUiState.RestorePassphrase).error)
                .isEqualTo("Incorrect passphrase \u2014 this backup could not be opened.")
            assertThat(fake.inspectCalls).isEqualTo(1)
            assertThat(fake.lastInspectFile).isEqualTo(pick)
            assertThat(pick.exists()).isTrue()
        }

    @Test
    fun `inspect failure retains pick and retry with correct passphrase succeeds without re-pick`() =
        runTest(dispatcher) {
            fake.inspectError = BackupException.WrongPassphrase
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()
            val pick = File.createTempFile("pick-", ".zip")
            vm.onEvent(SettingsEvent.BackupFileChosen(pick))

            vm.onEvent(SettingsEvent.BackupPassphraseConfirmed("wrong-pass-123"))
            advanceUntilIdle()
            assertThat(vm.uiState.value.backupState).isInstanceOf(BackupUiState.RestorePassphrase::class.java)
            assertThat(pick.exists()).isTrue()

            val verified = verifiedBackup()
            fake.inspectError = null
            fake.inspectResult = verified
            vm.onEvent(SettingsEvent.BackupPassphraseConfirmed("backup-pass-123"))
            advanceUntilIdle()

            val state = vm.uiState.value.backupState
            assertThat(state).isInstanceOf(BackupUiState.RestoreConfirm::class.java)
            state as BackupUiState.RestoreConfirm
            assertThat(state.verified).isEqualTo(verified)
            assertThat(state.passphrase).isEqualTo("backup-pass-123")
            assertThat(fake.inspectCalls).isEqualTo(2)
            assertThat(fake.inspectFiles).containsExactly(pick, pick)
            assertThat(pick.exists()).isTrue()
        }

    @Test
    fun `confirm replaceWarning true for different company`() = runTest(dispatcher) {
        fake.inspectResult = verifiedBackup(companyId = "company-2")
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()
        val pick = File.createTempFile("pick-", ".zip")
        reachRestoreConfirm(vm, pick)
        advanceUntilIdle()

        val state = vm.uiState.value.backupState
        assertThat(state).isInstanceOf(BackupUiState.RestoreConfirm::class.java)
        state as BackupUiState.RestoreConfirm
        assertThat(state.replaceWarning).isTrue()
        assertThat(state.verified.companyId).isEqualTo("company-2")
        assertThat(state.passphrase).isEqualTo("backup-pass-123")
    }

    @Test
    fun `confirm replaceWarning false for same company`() = runTest(dispatcher) {
        fake.inspectResult = verifiedBackup(companyId = "company-1")
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()
        val pick = File.createTempFile("pick-", ".zip")
        reachRestoreConfirm(vm, pick)
        advanceUntilIdle()

        val state = vm.uiState.value.backupState
        assertThat(state).isInstanceOf(BackupUiState.RestoreConfirm::class.java)
        assertThat((state as BackupUiState.RestoreConfirm).replaceWarning).isFalse()
    }

    @Test
    fun `inactive account cannot start export`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()
        reachExportPassphrase(vm)
        liveRole = null
        vm.onEvent(SettingsEvent.BackupExportPassphraseConfirmed("backup-pass-123", "backup-pass-123"))
        advanceUntilIdle()
        assertThat(fake.exportCalls).isEqualTo(0)
    }

    @Test
    fun `picker cannot release export after logout and same account reentry`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()
        reachExportPassphrase(vm)
        vm.onEvent(SettingsEvent.BackupExportPassphraseConfirmed("backup-pass-123", "backup-pass-123"))
        advanceUntilIdle()
        val ready = vm.uiState.value.backupState as BackupUiState.ExportReady
        ready.authorize()
        sessionManager.lock()
        unlockAdmin()
        assertThat(runCatching { ready.authorize() }.isFailure).isTrue()
        vm.onEvent(SettingsEvent.BackupDismissed)
    }

    @Test
    fun `demotion after inspection prevents install`() = runTest(dispatcher) {
        fake.inspectResult = verifiedBackup()
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()
        val pick = File.createTempFile("pick-", ".zip")
        reachRestoreConfirm(vm, pick)
        advanceUntilIdle()
        assertThat(vm.uiState.value.backupState).isInstanceOf(BackupUiState.RestoreConfirm::class.java)
        liveRole = Role.INVENTOR
        vm.onEvent(SettingsEvent.BackupInstallConfirmed)
        advanceUntilIdle()
        assertThat(fake.installCalls).isEqualTo(0)
        assertThat(pick.exists()).isFalse()
    }

    @Test
    fun `install passes current role and passphrase then idles`() = runTest(dispatcher) {
        val verified = verifiedBackup()
        fake.inspectResult = verified
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()
        val pick = File.createTempFile("pick-", ".zip")
        reachRestoreConfirm(vm, pick)
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.BackupInstallConfirmed)
        advanceUntilIdle()

        assertThat(fake.installCalls).isEqualTo(1)
        assertThat(fake.lastInstallVerified).isEqualTo(verified)
        assertThat(fake.lastInstallPassphrase).isEqualTo("backup-pass-123")
        assertThat(fake.lastInstallRole).isEqualTo(Role.ADMIN)
        assertThat(vm.uiState.value.backupState).isEqualTo(BackupUiState.Idle)
        assertThat(pick.exists()).isFalse()
    }

    @Test
    fun `install is Working and non-cancellable while running`() = runTest(dispatcher) {
        fake.inspectResult = verifiedBackup()
        fake.installGate = CompletableDeferred()
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()
        val pick = File.createTempFile("pick-", ".zip")
        reachRestoreConfirm(vm, pick)
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.BackupInstallConfirmed)
        runCurrent()
        assertThat(vm.uiState.value.backupState).isEqualTo(BackupUiState.Working)

        vm.onEvent(SettingsEvent.BackupDismissed)
        runCurrent()
        assertThat(vm.uiState.value.backupState).isEqualTo(BackupUiState.Working)
        assertThat(fake.discarded).isEmpty()

        fake.installGate?.complete(Unit)
        advanceUntilIdle()
        assertThat(vm.uiState.value.backupState).isEqualTo(BackupUiState.Idle)
    }

    @Test
    fun `null role install refused without repo call`() = runTest(dispatcher) {
        val verified = verifiedBackup()
        fake.inspectResult = verified
        unlockAdmin()
        val vm = newViewModel(role = null)
        advanceUntilIdle()
        val pick = File.createTempFile("pick-", ".zip")
        reachRestoreConfirm(vm, pick)
        advanceUntilIdle()
        assertThat(vm.uiState.value.backupState)
            .isInstanceOf(BackupUiState.RestoreConfirm::class.java)

        vm.onEvent(SettingsEvent.BackupInstallConfirmed)
        advanceUntilIdle()

        assertThat(fake.installCalls).isEqualTo(0)
        assertThat(vm.uiState.value.backupState).isEqualTo(
            BackupUiState.Message("Could not restore the backup. Your current data is unchanged."),
        )
        assertThat(fake.discarded).containsExactly(verified)
    }

    @Test
    fun `install typed failure surfaces message and discards candidate`() = runTest(dispatcher) {
        val verified = verifiedBackup()
        fake.inspectResult = verified
        fake.installError = BackupException.WrongPassphrase
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()
        val pick = File.createTempFile("pick-", ".zip")
        reachRestoreConfirm(vm, pick)
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.BackupInstallConfirmed)
        advanceUntilIdle()

        assertThat(vm.uiState.value.backupState).isEqualTo(
            BackupUiState.Message("Incorrect passphrase \u2014 this backup could not be opened."),
        )
        assertThat(fake.discarded).containsExactly(verified)
        assertThat(pick.exists()).isFalse()
    }

    @Test
    fun `notice consumed once at init then message consumed to idle`() = runTest(dispatcher) {
        fake.notice = "Restore did not complete. Your previous data is unchanged."
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        assertThat(vm.uiState.value.backupState).isEqualTo(
            BackupUiState.Message("Restore did not complete. Your previous data is unchanged."),
        )
        assertThat(fake.consumeCalls).isEqualTo(1)

        vm.onEvent(SettingsEvent.BackupMessageConsumed)
        advanceUntilIdle()
        assertThat(vm.uiState.value.backupState).isEqualTo(BackupUiState.Idle)

        val second = newViewModel()
        advanceUntilIdle()
        assertThat(second.uiState.value.backupState).isEqualTo(BackupUiState.Idle)
        assertThat(fake.consumeCalls).isEqualTo(2)
    }

    @Test
    fun `dismiss at confirm discards candidate and deletes pick`() = runTest(dispatcher) {
        val verified = verifiedBackup()
        fake.inspectResult = verified
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()
        val pick = File.createTempFile("pick-", ".zip")
        reachRestoreConfirm(vm, pick)
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.BackupDismissed)
        advanceUntilIdle()

        assertThat(vm.uiState.value.backupState).isEqualTo(BackupUiState.Idle)
        assertThat(fake.discarded).containsExactly(verified)
        assertThat(pick.exists()).isFalse()
    }

    private class FakeBackup {
        var notice: String? = null
        var consumeCalls = 0
        var exportCalls = 0
        var lastExportRole: Role? = null
        var lastExportPassphrase: String? = null
        var lastExportDest: File? = null
        var exportGate: CompletableDeferred<Unit>? = null
        var exportError: Throwable? = null
        var exportManifest: BackupManifest = BackupManifest(
            createdAtEpochMillis = CREATED_AT,
            schemaVersion = 9,
            companyId = "company-1",
            companyName = "My Shop",
            appVersionName = "1.0",
            dbBytes = 3L,
            sha256Hex = "abc",
        )
        var inspectCalls = 0
        val inspectFiles = mutableListOf<File>()
        var lastInspectFile: File? = null
        var lastInspectPassphrase: String? = null
        var inspectError: Throwable? = null
        var inspectResult: VerifiedBackup? = null
        var installCalls = 0
        var lastInstallVerified: VerifiedBackup? = null
        var lastInstallPassphrase: String? = null
        var lastInstallRole: Role? = null
        var installGate: CompletableDeferred<Unit>? = null
        var installError: Throwable? = null
        val discarded = mutableListOf<VerifiedBackup>()
    }

    private companion object {
        val CREATED_AT: Long = Instant.parse("2026-01-15T12:00:00Z").toEpochMilli()

        fun sampleCompany(): CompanyEntity = CompanyEntity(
            id = "company-1",
            name = "My Shop",
            gstin = null,
            phone = null,
            email = null,
            addressLine1 = null,
            addressLine2 = null,
            city = null,
            state = null,
            stateCode = null,
            pincode = null,
            invoicePrefix = "MEA",
            bankName = null,
            bankAccountHolder = null,
            bankAccountNumber = null,
            bankBranch = null,
            bankIfsc = null,
            shopType = "mixed",
            onboardingCompletedAt = 1L,
            cloudCompanyId = null,
            createdAt = 100L,
            updatedAt = 200L,
            rowVersion = 3L,
            deletedAt = null,
        )
    }
}
