package com.shoppi.feature.ledgers.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.ledger.StatementAllocationSource
import com.shoppi.data.ledger.StatementData
import com.shoppi.data.ledger.StatementInvoiceSource
import com.shoppi.data.ledger.StatementReceiptSource
import com.shoppi.model.receipt.DebtKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

/**
 * StatementDocumentViewModel seam tests (M14 Task 7, spec section 8).
 *
 * LedgerRepository/CompanySettingsRepository are concrete finals, so
 * — the Task 4/5 + receipt-document pattern — the ViewModel carries
 * internal provider seams (statement-data loader + live company
 * read) and tests drive fakes through them. A null statement load is
 * the web-verbatim "Customer not found" state (no error, no retry
 * affordance on screen); a missing company row, builder failures
 * (e.g. a negative total debt tripping the words helper's require)
 * and loader exceptions all surface as the generic load error inside
 * the same try that builds document + plan.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StatementDocumentViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun fixtureData(totalDebtPaise: Long = 150_000L) = StatementData(
        partyId = "cust-1",
        name = "Asha Traders",
        phone = "9800000001",
        email = null,
        address = "12 MG Road",
        city = "Bengaluru",
        state = "Karnataka",
        stateCode = "KA",
        gstin = null,
        openingDuePaise = 60_000L,
        openingDateIso = "2026-04-01",
        openingNote = "Opening from notebook",
        totalDebtPaise = totalDebtPaise,
        invoices = listOf(
            StatementInvoiceSource(
                id = "inv-1",
                invoiceNo = "INV/2026/001",
                dateIso = "2026-12-01",
                grandTotalPaise = 100_000L,
                paidPaise = 10_000L,
            ),
        ),
        receipts = listOf(
            StatementReceiptSource(
                id = "rcpt-1",
                receiptNo = "RCPT-001",
                dateIso = "2026-12-05",
                paymentMode = "Cash",
                allocations = listOf(
                    StatementAllocationSource(
                        DebtKind.INVOICE, "inv-1", "INV/2026/001", 10_000L,
                    ),
                    StatementAllocationSource(
                        DebtKind.OPENING, null, null, 50_000L,
                    ),
                ),
            ),
        ),
    )

    private fun fixtureCompany() = StatementCompanyHeader(
        name = "Test Store",
        addressLines = listOf("1 Main St"),
        gstin = "18ABCDE1234F1Z5",
        phone = null,
        email = null,
    )

    private fun viewModel(
        loadData: suspend (String, String) -> StatementData?,
        loadCompany: suspend (String) -> StatementCompanyHeader? = { fixtureCompany() },
    ) = StatementDocumentViewModel(
        planningDispatcher = dispatcher,
        companyId = "company-1",
        todayProvider = { LocalDate.of(2026, 12, 13) },
        loadStatementData = loadData,
        loadCompany = loadCompany,
    )

    @Test fun loadSuccessBuildsDocumentAndPlanWithInjectedToday() {
        var loadCalls = 0
        var companyCalls = 0
        val vm = viewModel(
            loadData = { _, _ ->
                loadCalls++
                fixtureData()
            },
            loadCompany = { _ ->
                companyCalls++
                fixtureCompany()
            },
        )
        vm.load("cust-1")
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.notFound).isFalse()
        assertThat(state.loadError).isNull()
        // Injected today drives asOf (spec Dv8 point-in-time snapshot).
        assertThat(state.document?.asOfIso).isEqualTo("2026-12-13")
        assertThat(state.document?.company?.name).isEqualTo("Test Store")
        assertThat(state.document?.customer?.name).isEqualTo("Asha Traders")
        assertThat(state.document?.opening?.amountPaise).isEqualTo(60_000L)
        assertThat(state.document?.invoices).hasSize(1)
        assertThat(state.document?.invoices?.single()?.duePaise).isEqualTo(90_000L)
        assertThat(state.document?.payments).hasSize(1)
        assertThat(state.document?.payments?.single()?.amountPaise)
            .isEqualTo(60_000L)
        assertThat(state.document?.payments?.single()?.appliedTo)
            .containsExactly("INV/2026/001", "Opening balance").inOrder()
        assertThat(state.document?.totalDuePaise).isEqualTo(150_000L)
        assertThat(state.plan).isNotNull()
        assertThat(state.plan!!.size).isAtLeast(1)
        assertThat(state.plan[0].isFirst).isTrue()
        // Plan is the shared pure plan of the built document, verbatim.
        val expectedPlan = planStatementPages(requireNotNull(state.document))
        assertThat(state.plan!!.map { it.headerHeightPt })
            .containsExactlyElementsIn(expectedPlan.map { it.headerHeightPt })
            .inOrder()
        assertThat(loadCalls).isEqualTo(1)
        assertThat(companyCalls).isEqualTo(1)
    }

    @Test fun loadMissingCustomerIsVerbatimNotFoundWithoutError() {
        var loadCalls = 0
        val vm = viewModel(
            loadData = { _, _ ->
                loadCalls++
                null
            },
        )
        vm.load("missing")
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.notFound).isTrue()
        // Web-verbatim surface (customer-documents.ts:19), carried as
        // the not-found message — never the generic load error, and
        // the screen renders no retry for this state.
        assertThat(STATEMENT_CUSTOMER_NOT_FOUND_MESSAGE)
            .isEqualTo("Customer not found")
        assertThat(state.loadError).isNull()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
        // retry() reloads the same party and lands in the same
        // not-found state (no error surface appears).
        vm.retry()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(loadCalls).isEqualTo(2)
        assertThat(vm.uiState.value.notFound).isTrue()
        assertThat(vm.uiState.value.loadError).isNull()
    }

    @Test fun missingCompanySurfacesLoadError() {
        val vm = viewModel(
            loadData = { _, _ -> fixtureData() },
            loadCompany = { _ -> null },
        )
        vm.load("cust-1")
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNotNull()
        assertThat(state.notFound).isFalse()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
    }

    @Test fun builderFailureSurfacesLoadErrorContained() {
        // A negative authoritative total makes the builder's words
        // helper require() throw; build + plan stay inside the
        // try so the failure lands in loadError, never escapes.
        val vm = viewModel(
            loadData = { _, _ -> fixtureData(totalDebtPaise = -1L) },
        )
        vm.load("cust-1")
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNotNull()
        assertThat(state.notFound).isFalse()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
    }

    @Test fun loaderFailureSurfacesLoadErrorAndRetryReloads() {
        var failLoad = true
        var loadCalls = 0
        val vm = viewModel(
            loadData = { _, _ ->
                loadCalls++
                if (failLoad) throw IllegalStateException("db gone") else fixtureData()
            },
        )
        vm.load("cust-1")
        dispatcher.scheduler.advanceUntilIdle()
        var state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNotNull()
        assertThat(state.notFound).isFalse()
        assertThat(state.document).isNull()

        failLoad = false
        vm.retry()
        dispatcher.scheduler.advanceUntilIdle()
        state = vm.uiState.value
        assertThat(loadCalls).isEqualTo(2)
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNull()
        assertThat(state.document?.customer?.name).isEqualTo("Asha Traders")
        assertThat(state.plan?.size).isAtLeast(1)
    }

    @Test fun cancellationPropagatesAndLeavesLoadingState() {
        val vm = viewModel(
            loadData = { _, _ -> throw CancellationException("cancelled") },
        )
        vm.load("cust-1")
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        // CancellationException rethrown (receipt VM pattern): the
        // load coroutine dies without writing error/not-found state.
        assertThat(state.loading).isTrue()
        assertThat(state.loadError).isNull()
        assertThat(state.notFound).isFalse()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
    }

    @Test fun staleLoadForPreviousPartyDoesNotOverwriteNewerParty() {
        // Task C12: the host reloads only when the partyId arg changes
        // (LedgersNavHost `LaunchedEffect(partyId)`). If a load is in flight
        // when a NEW partyId arrives, the stale completion must never land —
        // the ledger-detail VM's generation guard + job cancel precedent.
        // Without it a slow old party overwrites the newer party's snapshot.
        // Fix round 1: gateA is NonCancellable so job-cancel alone cannot
        // decide the outcome — the generation guard at the post-suspend
        // check is what drops the stale completion.
        val gateA = CompletableDeferred<Unit>()
        val gateB = CompletableDeferred<Unit>()
        val vm = viewModel(
            loadData = { _, partyId ->
                if (partyId == "party-a") {
                    withContext(NonCancellable) { gateA.await() }
                    fixtureData().copy(partyId = "party-a", name = "Party A")
                } else {
                    gateB.await()
                    fixtureData().copy(partyId = "party-b", name = "Party B")
                }
            },
        )

        vm.load("party-a")
        dispatcher.scheduler.advanceUntilIdle()
        // A is parked on gateA; a new partyId arg arrives and reloads.
        vm.load("party-b")
        gateB.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()
        // The stale A completion is released last; it must not overwrite B.
        gateA.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNull()
        assertThat(state.notFound).isFalse()
        assertThat(state.document?.customer?.name).isEqualTo("Party B")
        assertThat(state.plan).isNotNull()
    }

    @Test fun retryUsesLatestPartyIdAfterPartyChange() {
        // Explicit refresh / retry targets the most recent partyId, never a
        // previous one. A load error is a retryable state, not a silent
        // swallow: the error surface persists until a successful reload.
        val loaded = mutableListOf<String>()
        val vm = viewModel(
            loadData = { _, partyId ->
                loaded += partyId
                if (partyId == "party-a") {
                    throw IllegalStateException("db gone")
                } else {
                    fixtureData().copy(partyId = partyId)
                }
            },
        )

        vm.load("party-a")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.loadError).isNotNull()

        vm.load("party-b")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.loadError).isNull()
        assertThat(vm.uiState.value.document?.customer?.name).isEqualTo("Asha Traders")

        vm.retry()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(loaded).containsExactly("party-a", "party-b", "party-b").inOrder()
        assertThat(vm.uiState.value.loadError).isNull()
    }

    @Test fun staleLoadErrorDoesNotSurfaceAfterNewerPartySucceeded() {
        // Fix round 1 Important 1: a stale load that THROWS after a newer
        // party already succeeded must not surface an error or blank the
        // newer document. The catch needs the same generation guard as the
        // success paths (LedgerDetailViewModel.kt:178 precedent).
        val gateA = CompletableDeferred<Unit>()
        val vm = viewModel(
            loadData = { _, partyId ->
                if (partyId == "party-a") {
                    // NonCancellable: cancel-ignoring stale loader, so the
                    // generation guard — not job cancellation — decides.
                    withContext(NonCancellable) { gateA.await() }
                    throw IllegalStateException("stale db gone")
                } else {
                    fixtureData().copy(partyId = "party-b", name = "Party B")
                }
            },
        )

        vm.load("party-a")
        dispatcher.scheduler.advanceUntilIdle()
        vm.load("party-b")
        dispatcher.scheduler.advanceUntilIdle()
        // B succeeded; now release the stale A load which throws.
        gateA.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.document?.customer?.name).isEqualTo("Party B")
        assertThat(state.plan).isNotNull()
        assertThat(state.loadError).isNull()
        assertThat(state.refreshWarning).isNull()
    }

    @Test fun reloadFailureWithPriorDocumentRetainsDataAndShowsRefreshWarning() {
        // Fix round 1 Important 2 (web `CustomerStatementDialog.tsx:120-121,150-159`):
        // a failed background refresh keeps the cached printable data and
        // shows a non-blocking warning with Retry — it must NOT blank the
        // document/plan or show the blocking load-error screen.
        var failReload = false
        val vm = viewModel(
            loadData = { _, _ ->
                if (failReload) throw IllegalStateException("refresh failed")
                else fixtureData()
            },
        )
        vm.load("cust-1")
        dispatcher.scheduler.advanceUntilIdle()
        val loaded = vm.uiState.value
        assertThat(loaded.document).isNotNull()
        assertThat(loaded.plan).isNotNull()

        failReload = true
        vm.retry()
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.document).isEqualTo(loaded.document)
        assertThat(state.plan).isEqualTo(loaded.plan)
        assertThat(state.loadError).isNull()
        assertThat(state.notFound).isFalse()
        assertThat(state.refreshWarning).isEqualTo(REFRESH_WARNING_MESSAGE)
    }

    @Test fun firstLoadFailureIsBlockingErrorWithoutRefreshWarning() {
        // With no prior document a load failure is still the blocking error
        // (web `blockingErrorFromQuery = !documents && queryError`).
        val vm = viewModel(
            loadData = { _, _ -> throw IllegalStateException("db gone") },
        )
        vm.load("cust-1")
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
        assertThat(state.notFound).isFalse()
        assertThat(state.loadError).isNotNull()
        assertThat(state.refreshWarning).isNull()
    }

    @Test fun retryAfterRetainedDataFailureClearsRefreshWarning() {
        // Retry targets the latest partyId and a successful reload clears the
        // warning; the retained document is replaced by the fresh one.
        var failReload = false
        val vm = viewModel(
            loadData = { _, _ ->
                if (failReload) throw IllegalStateException("refresh failed")
                else fixtureData().copy(name = "Refreshed Traders")
            },
        )
        vm.load("cust-1")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.document?.customer?.name).isEqualTo("Refreshed Traders")

        failReload = true
        vm.retry()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.refreshWarning).isEqualTo(REFRESH_WARNING_MESSAGE)
        assertThat(vm.uiState.value.document?.customer?.name).isEqualTo("Refreshed Traders")

        failReload = false
        vm.retry()
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.refreshWarning).isNull()
        assertThat(state.loadError).isNull()
        assertThat(state.document?.customer?.name).isEqualTo("Refreshed Traders")
        assertThat(state.plan?.size).isAtLeast(1)
    }
}
