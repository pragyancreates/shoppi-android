package com.shoppi.feature.settings

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.sync.SyncConflictKind
import com.shoppi.data.cloud.sync.SyncReportRow
import com.shoppi.data.cloud.sync.SyncStatusSnapshot
import com.shoppi.data.settings.SettingsResult
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/** M23 Task 9: Settings sync status mapping and kind/action matrix (VM seams). */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelSyncTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var sessionManager: SessionManager

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        sessionManager = SessionManager(object : Clock { override fun nowMillis(): Long = 0L })
    }

    @After
    fun tearDown() { Dispatchers.resetMain() }

    private var liveRole = Role.ADMIN

    private fun newVm(
        status: SyncStatusSnapshot = sampleStatus(),
        rows: List<SyncReportRow> = emptyList(),
        statusGate: CompletableDeferred<Unit>? = null,
        workerGate: CompletableDeferred<Unit>? = null,
        statusCalls: MutableList<Int> = mutableListOf(),
        syncNowCalls: MutableList<Int> = mutableListOf(),
        retryCalls: MutableList<String> = mutableListOf(),
        discardCalls: MutableList<String> = mutableListOf(),
        resolveCalls: MutableList<String> = mutableListOf(),
        renumberCalls: MutableList<String> = mutableListOf(),
        statusThrows: () -> Boolean = { false },
        conflictsThrows: () -> Boolean = { false },
    ): SettingsViewModel = SettingsViewModel(
        sessionManager = sessionManager,
        loadCompanyId = { "company-1" },
        loadRole = { liveRole },
        observeCompany = { flowOf(sampleCompany()) },
        saveShopOwner = { id, _ -> SettingsResult.Success(id) },
        loadCloudLink = { CloudLinkSnapshot(configured = true, linked = true, email = "owner@example.invalid") },
        cloudSignOut = { true },
        syncStatus = {
            statusCalls += 1
            statusGate?.await()
            if (statusThrows()) throw IllegalStateException("status seam failed")
            if (workerGate?.isCompleted == true) status.copy(lastResult = "PUSH_FAILED") else status
        },
        syncConflicts = {
            if (conflictsThrows()) throw IllegalStateException("conflicts seam failed")
            rows
        },
        syncNow = { syncNowCalls += 1; workerGate?.await() },
        retryOp = { retryCalls += it },
        discardUpload = { discardCalls += it },
        resolveVersionConflict = { resolveCalls += it; true },
        openInvoiceRenumber = { renumberCalls += it },
    )

    private fun unlockAdmin() = sessionManager.unlock("admin-1")

    @Test
    fun `linked status maps counts suspended flag and last sync label`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newVm(status = sampleStatus(pending = 3, conflicts = 2, suspended = true, lastResult = "PULL_FAILED"))
        advanceUntilIdle()
        vm.onEvent(SettingsEvent.SyncSectionAppeared)
        advanceUntilIdle()

        val sync = vm.uiState.value.sync
        assertThat(sync.linkedCompanyName).isEqualTo("Synthetic Cloud Store")
        assertThat(sync.pendingCount).isEqualTo(3)
        assertThat(sync.conflictCount).isEqualTo(2)
        assertThat(sync.suspended).isTrue()
        assertThat(sync.lastSyncedLabel).isEqualTo(syncTimeLabel(1797508800000L))
        assertThat(sync.lastResultLabel).isEqualTo("Couldn't download the latest changes — will retry")
    }

    @Test
    fun `last result copy table pins all engine outcomes`() = runTest(dispatcher) {
        unlockAdmin()
        val expectations = mapOf(
            "OK" to "Last sync finished",
            "PULL_FAILED" to "Couldn't download the latest changes — will retry",
            "REPAIR_INCOMPLETE" to "Full check incomplete — will retry",
            "COVERAGE_ERROR" to "Sync paused by a problem on this tablet — will retry",
            "PULL_ERROR" to "Sync paused by a problem on this tablet — will retry",
        )
        expectations.forEach { (raw, copy) ->
            val vm = newVm(status = sampleStatus(lastResult = raw))
            advanceUntilIdle()
            vm.onEvent(SettingsEvent.SyncSectionAppeared)
            advanceUntilIdle()
            assertThat(vm.uiState.value.sync.lastResultLabel).isEqualTo(copy)
        }
        val noResult = newVm(status = sampleStatus(lastResult = null))
        advanceUntilIdle()
        noResult.onEvent(SettingsEvent.SyncSectionAppeared)
        advanceUntilIdle()
        assertThat(noResult.uiState.value.sync.lastResultLabel).isNull()
    }

    @Test
    fun `null last sync time stays honest and section appear refreshes`() = runTest(dispatcher) {
        unlockAdmin()
        val calls = mutableListOf<Int>()
        val vm = newVm(status = sampleStatus(lastSyncAt = null), statusCalls = calls)
        advanceUntilIdle()
        assertThat(vm.uiState.value.sync.lastSyncedLabel).isEqualTo("Not synced yet")
        vm.onEvent(SettingsEvent.SyncSectionAppeared)
        advanceUntilIdle()
        assertThat(calls).isNotEmpty()
    }

    @Test
    fun `first tap observes delayed worker failure`() = runTest(dispatcher) {
        unlockAdmin()
        val gate = CompletableDeferred<Unit>()
        val vm = newVm(workerGate = gate)
        advanceUntilIdle()
        vm.onEvent(SettingsEvent.SyncNowPressed)
        advanceUntilIdle()
        assertThat(vm.uiState.value.sync.busy).isTrue()
        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(vm.uiState.value.sync.lastResultLabel).isEqualTo("Couldn't upload all changes — will retry")
        assertThat(vm.uiState.value.sync.busy).isFalse()
    }

    @Test
    fun `sync now calls seam once and guards in-flight`() = runTest(dispatcher) {
        unlockAdmin()
        val gate = CompletableDeferred<Unit>()
        val calls = mutableListOf<Int>()
        val vm = newVm(statusGate = gate, syncNowCalls = calls)
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.SyncNowPressed)
        advanceUntilIdle()
        assertThat(calls).hasSize(1)
        assertThat(vm.uiState.value.sync.busy).isTrue()
        vm.onEvent(SettingsEvent.SyncNowPressed)
        advanceUntilIdle()
        assertThat(calls).hasSize(1)

        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(vm.uiState.value.sync.busy).isFalse()
    }

    @Test
    fun `retry action calls seam with op id and refreshes afterwards`() = runTest(dispatcher) {
        unlockAdmin()
        val retries = mutableListOf<String>()
        val statusCalls = mutableListOf<Int>()
        val vm = newVm(rows = listOf(sampleRow(opId = "op-1")), retryCalls = retries, statusCalls = statusCalls)
        advanceUntilIdle()
        vm.onEvent(SettingsEvent.SyncSectionAppeared)
        advanceUntilIdle()
        val before = statusCalls.size

        vm.onEvent(SettingsEvent.SyncConflictRetryPressed("op-1"))
        advanceUntilIdle()
        assertThat(retries).containsExactly("op-1")
        assertThat(statusCalls.size).isGreaterThan(before)
    }

    @Test
    fun `demotion before discard confirmation leaves upload pending`() = runTest(dispatcher) {
        unlockAdmin()
        val discards = mutableListOf<String>()
        val vm = newVm(rows = listOf(sampleRow(opId = "op-1")), discardCalls = discards)
        advanceUntilIdle()
        vm.onEvent(SettingsEvent.SyncConflictDiscardRequested("op-1"))
        assertThat(vm.uiState.value.sync.pendingConfirm).isNotNull()
        liveRole = Role.INVENTOR
        vm.onEvent(SettingsEvent.SyncConfirmConfirmed)
        advanceUntilIdle()
        assertThat(discards).isEmpty()
    }

    @Test
    fun `discard confirm flow only calls seam on confirm`() = runTest(dispatcher) {
        unlockAdmin()
        val discards = mutableListOf<String>()
        val vm = newVm(rows = listOf(sampleRow(opId = "op-1")), discardCalls = discards)
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.SyncConflictDiscardRequested("op-1"))
        assertThat(vm.uiState.value.sync.pendingConfirm).isEqualTo(
            SyncPendingConfirm(opId = "op-1", kind = SyncPendingConfirmKind.DISCARD),
        )
        vm.onEvent(SettingsEvent.SyncConfirmDismissed)
        assertThat(vm.uiState.value.sync.pendingConfirm).isNull()
        assertThat(discards).isEmpty()

        vm.onEvent(SettingsEvent.SyncConflictDiscardRequested("op-1"))
        vm.onEvent(SettingsEvent.SyncConfirmConfirmed)
        advanceUntilIdle()
        assertThat(discards).containsExactly("op-1")
        assertThat(vm.uiState.value.sync.pendingConfirm).isNull()
    }

    @Test
    fun `version kind confirm resolves only on confirm and find-invoice renumber passes invoice id`() = runTest(dispatcher) {
        unlockAdmin()
        val resolves = mutableListOf<String>()
        val renumbers = mutableListOf<String>()
        val versionRow = sampleRow(opId = "op-v", message = "VERSION_MISMATCH stale", entityId = "inv-42")
        val vm = newVm(
            rows = listOf(versionRow, sampleRow(opId = "op-n", entityId = "inv-9")),
            resolveCalls = resolves,
            renumberCalls = renumbers,
        )
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.SyncConflictUseCloudRequested("op-v"))
        assertThat(vm.uiState.value.sync.pendingConfirm?.kind).isEqualTo(SyncPendingConfirmKind.USE_CLOUD)
        vm.onEvent(SettingsEvent.SyncConfirmDismissed)
        assertThat(resolves).isEmpty()
        vm.onEvent(SettingsEvent.SyncConflictUseCloudRequested("op-v"))
        vm.onEvent(SettingsEvent.SyncConfirmConfirmed)
        advanceUntilIdle()
        assertThat(resolves).containsExactly("op-v")

        vm.onEvent(SettingsEvent.SyncConflictRenumberPressed("op-n"))
        advanceUntilIdle()
        assertThat(renumbers).containsExactly("inv-9")
    }

    @Test
    fun `row actions follow the kind matrix`() {
        fun actions(message: String) = syncRowActions(sampleRow(message = message))
        assertThat(actions("FINGERPRINT_MISMATCH x")).containsExactly(SyncRowAction.RETRY, SyncRowAction.DISCARD).inOrder()
        assertThat(actions("post-push-edit x")).containsExactly(SyncRowAction.DISCARD)
        assertThat(actions("Invoice number X is already in use.")).containsExactly(
            SyncRowAction.RENUMBER, SyncRowAction.RETRY, SyncRowAction.DISCARD,
        ).inOrder()
        assertThat(actions("VERSION_MISMATCH x")).containsExactly(SyncRowAction.USE_CLOUD)
        assertThat(actions("other refusal")).containsExactly(SyncRowAction.RETRY, SyncRowAction.DISCARD).inOrder()
    }

    @Test
    fun `status provider failure on first load keeps an honest error instead of fake zeros`() = runTest(dispatcher) {
        unlockAdmin()
        var failing = true
        val vm = newVm(statusThrows = { failing })

        advanceUntilIdle()
        vm.onEvent(SettingsEvent.SyncSectionAppeared)
        advanceUntilIdle()

        assertThat(vm.uiState.value.sync.statusError).isTrue()
        assertThat(vm.uiState.value.sync.statusLoaded).isFalse()
        assertThat(vm.uiState.value.sync.pendingCount).isEqualTo(0)
    }

    @Test
    fun `status provider failure after a good snapshot retains prior counts`() = runTest(dispatcher) {
        unlockAdmin()
        var failing = false
        val vm = newVm(status = sampleStatus(pending = 4, conflicts = 1), statusThrows = { failing })

        advanceUntilIdle()
        vm.onEvent(SettingsEvent.SyncSectionAppeared)
        advanceUntilIdle()
        assertThat(vm.uiState.value.sync.statusLoaded).isTrue()
        assertThat(vm.uiState.value.sync.pendingCount).isEqualTo(4)

        failing = true
        vm.onEvent(SettingsEvent.SyncSectionAppeared)
        advanceUntilIdle()
        assertThat(vm.uiState.value.sync.statusError).isTrue()
        assertThat(vm.uiState.value.sync.pendingCount).isEqualTo(4)
        assertThat(vm.uiState.value.sync.conflictCount).isEqualTo(1)
    }

    @Test
    fun `conflicts provider failure retains prior rows while status still refreshes`() = runTest(dispatcher) {
        unlockAdmin()
        var failing = false
        val row = sampleRow(opId = "op-1")
        val vm = newVm(
            status = sampleStatus(pending = 2, conflicts = 1),
            rows = listOf(row),
            conflictsThrows = { failing },
        )

        advanceUntilIdle()
        vm.onEvent(SettingsEvent.SyncSectionAppeared)
        advanceUntilIdle()
        assertThat(vm.uiState.value.sync.report).containsExactly(row)

        failing = true
        vm.onEvent(SettingsEvent.SyncSectionAppeared)
        advanceUntilIdle()
        assertThat(vm.uiState.value.sync.report).containsExactly(row)
        assertThat(vm.uiState.value.sync.pendingCount).isEqualTo(2)
    }
    private fun sampleStatus(
        pending: Int = 0,
        conflicts: Int = 0,
        suspended: Boolean = false,
        lastResult: String? = "OK",
        lastSyncAt: Long? = 1797508800000L, // 2026-12-17 12:00 UTC
    ) = SyncStatusSnapshot("Synthetic Cloud Store", lastSyncAt, lastResult, pending, conflicts, suspended)

    private fun sampleRow(
        opId: String = "op-1",
        entityId: String = "entity-1",
        message: String = "server refusal",
    ) = SyncReportRow(opId, "invoices", entityId, "INV-1", message, 1797508800000L)

    private fun sampleCompany(): CompanyEntity = CompanyEntity(
        id = "company-1", name = "Synthetic Cloud Store", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "SYN", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = "retail",
        onboardingCompletedAt = 1L, cloudCompanyId = "synthetic-cloud-company", createdAt = 100L,
        updatedAt = 100L, rowVersion = 1L, deletedAt = null,
    )
}
