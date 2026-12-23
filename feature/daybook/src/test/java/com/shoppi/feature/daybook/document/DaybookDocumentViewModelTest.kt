package com.shoppi.feature.daybook.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.daybook.DaybookEntry
import com.shoppi.model.daybook.DaybookTotals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

/**
 * DaybookDocumentViewModel tests (M15 Task 10; M13
 * ReceiptDocumentViewModel / M14 StatementDocumentViewModel
 * precedent adapted): load builds company + document + plan inside
 * the try (company failure / null company -> loadError, never
 * crash; CancellationException propagates), bounded-null period
 * pass-through, generation guard (latest load wins; a superseded
 * load never publishes), retry reloads the last request.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DaybookDocumentViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun entry(
        id: String = "v-1",
        dateIso: String = "2026-12-14",
        voucherType: String = "Sales",
        voucherNumber: String = "INV/2026/001",
        partyName: String = "Asha Traders",
        particulars: String = "Tax Invoice to Asha Traders",
        totalAmountPaise: Long = 118_000L,
        storedPaymentMode: String? = null,
    ): DaybookEntry = DaybookEntry(
        id = id,
        companyId = "company-1",
        dateIso = dateIso,
        voucherType = voucherType,
        voucherNumber = voucherNumber,
        partyName = partyName,
        particulars = particulars,
        totalAmountPaise = totalAmountPaise,
        storedPaymentMode = storedPaymentMode,
        source = "app",
        tallyGuid = null,
        invoiceId = null,
        receiptId = null,
    )

    private fun fixtureEntries(): List<DaybookEntry> = listOf(
        entry(),
        entry(
            id = "v-2",
            voucherType = "Receipt",
            voucherNumber = "RCPT/2026/001",
            totalAmountPaise = 50_000L,
            particulars = "Receipt against dues",
            storedPaymentMode = "Cash",
        ),
    )

    private fun fixtureCompany(name: String = "Test Store") = DaybookCompanyInfo(
        name = name,
        addressLines = listOf("1 Main St", "Kolkata"),
        gstin = "18ABCDE1234F1Z5",
        phone = "9800000001",
    )

    private fun viewModel(
        loadCompany: suspend (String) -> DaybookCompanyInfo?,
    ) = DaybookDocumentViewModel(
        planningDispatcher = dispatcher,
        companyId = "company-1",
        loadCompany = loadCompany,
        todayProvider = { LocalDate.of(2026, 12, 14) },
    )

    @Test fun initialStateIsIdleWithNoDocument() {
        val vm = viewModel(loadCompany = { fixtureCompany() })
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
        assertThat(state.loadError).isNull()
    }

    @Test fun loadSuccessBuildsCompanyDocumentAndPlan() {
        var companyArg: String? = null
        var companyCalls = 0
        val vm = viewModel(
            loadCompany = { id ->
                companyCalls++
                companyArg = id
                fixtureCompany()
            },
        )
        vm.load(fixtureEntries(), fromIso = "2026-12-01", toIso = "2026-12-14")
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNull()
        assertThat(companyArg).isEqualTo("company-1")
        assertThat(companyCalls).isEqualTo(1)

        val document = state.document
        assertThat(document).isNotNull()
        assertThat(document!!.companyName).isEqualTo("Test Store")
        assertThat(document.companyGstin).isEqualTo("18ABCDE1234F1Z5")
        assertThat(document.companyPhone).isEqualTo("9800000001")
        assertThat(document.periodLabel).isEqualTo("2026-12-01 to 2026-12-14")
        assertThat(document.generatedDateLabel).isEqualTo("2026-12-14")
        // Entry order + mapping preserved (Task 9 builder via VM).
        assertThat(document.entries.map { it.voucherNo })
            .containsExactly("INV/2026/001", "RCPT/2026/001")
            .inOrder()
        assertThat(document.entries[0].dateLabel).isEqualTo("14-Dec-2026")
        assertThat(document.entries[0].debitPaise).isEqualTo(118_000L)
        assertThat(document.entries[0].creditPaise).isNull()
        assertThat(document.entries[1].debitPaise).isNull()
        assertThat(document.entries[1].creditPaise).isEqualTo(50_000L)
        assertThat(document.totals).isEqualTo(DaybookTotals(118_000L, 50_000L, 2))

        val plan = state.plan
        assertThat(plan).isNotNull()
        assertThat(plan!!.pages).hasSize(1)
        assertThat(plan.pages[0].pageNumber).isEqualTo(1)
        assertThat(plan.firstHeaderHeightPt).isWithin(0.01f).of(112f)
        assertThat(plan.totalsHeightPt).isWithin(0.01f).of(78f)
        // Plan is the shared Task 9 plan of the built document, verbatim.
        val expectedPlan = DaybookLayoutPlan.plan(document)
        assertThat(plan.pages.map { it.entryIndexes })
            .containsExactlyElementsIn(expectedPlan.pages.map { it.entryIndexes })
            .inOrder()
    }

    @Test fun loadNullBounds_passedAsIsIntoPeriodLabel() {
        val vm = viewModel(loadCompany = { fixtureCompany() })
        vm.load(fixtureEntries(), fromIso = null, toIso = null)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(vm.uiState.value.loadError).isNull()
        assertThat(vm.uiState.value.document?.periodLabel)
            .isEqualTo("beginning to today")
    }

    @Test fun companyFailureSurfacesLoadError() {
        // Company read + builder + plan stay inside the try (M12/M13
        // pattern): a company-read failure lands in loadError, never
        // escapes the coroutine.
        val vm = viewModel(
            loadCompany = { throw IllegalStateException("company gone") },
        )
        vm.load(fixtureEntries(), fromIso = null, toIso = null)
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNotNull()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
    }

    @Test fun missingCompanySurfacesLoadError() {
        val vm = viewModel(loadCompany = { null })
        vm.load(fixtureEntries(), fromIso = null, toIso = null)
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNotNull()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
    }

    @Test fun cancellationPropagatesAndLeavesLoadingState() {
        val vm = viewModel(
            loadCompany = { throw CancellationException("cancelled") },
        )
        vm.load(fixtureEntries(), fromIso = null, toIso = null)
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        // CancellationException rethrown (M13 pattern): the load
        // coroutine dies without writing error state.
        assertThat(state.loading).isTrue()
        assertThat(state.loadError).isNull()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
    }

    @Test fun generationGuard_secondLoadWinsAndSupersededNeverPublishes() {
        // First loader is non-cooperative: it swallows cancellation
        // and still returns a (stale) company after its delay. The
        // generation guard — not job cancellation alone — must stop
        // the superseded load from publishing over the second load.
        var calls = 0
        val vm = viewModel(
            loadCompany = {
                calls++
                if (calls == 1) {
                    try {
                        delay(1_000L)
                    } catch (e: CancellationException) {
                        // Non-cooperative fake: swallow and return stale data.
                    }
                    fixtureCompany(name = "Stale Store")
                } else {
                    fixtureCompany(name = "Fresh Store")
                }
            },
        )
        vm.load(
            listOf(entry(voucherNumber = "INV/STALE")),
            fromIso = "2026-01-01",
            toIso = "2026-01-31",
        )
        // Let the first load actually start (and suspend in its
        // delay) before the second load supersedes it — otherwise
        // the cancelled first job never invokes the fake loader.
        dispatcher.scheduler.runCurrent()
        vm.load(
            listOf(entry(voucherNumber = "INV/FRESH")),
            fromIso = "2026-12-01",
            toIso = "2026-12-14",
        )
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNull()
        assertThat(state.document?.companyName).isEqualTo("Fresh Store")
        assertThat(state.document?.periodLabel).isEqualTo("2026-12-01 to 2026-12-14")
        assertThat(state.document?.entries?.map { it.voucherNo })
            .containsExactly("INV/FRESH")
    }

    @Test fun guardedFetchFailureSurfacesLoadErrorAndRetryRerunsFetch() {
        // Fix round 1 (#3): the entry fetch runs inside the VM's
        // guarded try — a fetch failure publishes loadError (the
        // sheet still opens with Retry), never crashes; Retry
        // re-runs the fetch (not a stale entries snapshot).
        var failFetch = true
        var fetchCalls = 0
        val vm = viewModel(loadCompany = { fixtureCompany() })
        vm.loadFromEntries(
            fetchEntries = {
                fetchCalls++
                if (failFetch) throw IllegalStateException("db gone")
                fixtureEntries()
            },
            fromIso = "2026-12-01",
            toIso = "2026-12-14",
        )
        dispatcher.scheduler.advanceUntilIdle()

        var state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNotNull()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
        assertThat(fetchCalls).isEqualTo(1)

        failFetch = false
        vm.retry()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fetchCalls).isEqualTo(2)
        state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNull()
        assertThat(state.document?.periodLabel).isEqualTo("2026-12-01 to 2026-12-14")
        assertThat(state.document?.entries).hasSize(2)
        assertThat(state.plan).isNotNull()
    }

    @Test fun supersededFetchNeverPublishesLateFirstFetch() {
        // Fix round 1 (#3): a superseded loadFromEntries fetch that
        // completes late (loader swallows cancellation) must never
        // publish over the second load — same generation guard as
        // the entries-based load, now covering the fetch itself.
        var calls = 0
        val vm = viewModel(loadCompany = { fixtureCompany() })
        vm.loadFromEntries(
            fetchEntries = {
                calls++
                try {
                    delay(1_000L)
                } catch (e: CancellationException) {
                    // Non-cooperative fake: swallow and return stale rows.
                }
                listOf(entry(voucherNumber = "INV/STALE"))
            },
            fromIso = "2026-01-01",
            toIso = "2026-01-31",
        )
        dispatcher.scheduler.runCurrent()
        vm.loadFromEntries(
            fetchEntries = {
                calls++
                listOf(entry(voucherNumber = "INV/FRESH"))
            },
            fromIso = "2026-12-01",
            toIso = "2026-12-14",
        )
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNull()
        assertThat(state.document?.periodLabel).isEqualTo("2026-12-01 to 2026-12-14")
        assertThat(state.document?.entries?.map { it.voucherNo })
            .containsExactly("INV/FRESH")
        assertThat(calls).isEqualTo(2)
    }

    @Test fun retryReloadsLastRequestAfterFailure() {
        var failCompany = true
        var calls = 0
        val vm = viewModel(
            loadCompany = {
                calls++
                if (failCompany) throw IllegalStateException("company gone")
                fixtureCompany()
            },
        )
        vm.load(fixtureEntries(), fromIso = "2026-12-01", toIso = "2026-12-14")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.loadError).isNotNull()
        assertThat(vm.uiState.value.document).isNull()

        failCompany = false
        vm.retry()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(calls).isEqualTo(2)
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNull()
        assertThat(state.document?.periodLabel).isEqualTo("2026-12-01 to 2026-12-14")
        assertThat(state.document?.entries).hasSize(2)
        assertThat(state.plan).isNotNull()
    }
}
