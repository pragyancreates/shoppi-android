package com.shoppi.feature.parties.customers

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.data.party.CustomerDirectoryRow
import com.shoppi.data.party.CustomerInput
import com.shoppi.data.party.CustomerSort
import com.shoppi.data.party.PartyFailure
import com.shoppi.data.party.PartyResult
import com.shoppi.model.Money
import com.shoppi.model.auth.Role
import com.shoppi.model.gst.IndianStates
import com.shoppi.model.search.CustomerMatchKind
import com.shoppi.model.search.SearchableCustomer
import com.shoppi.model.search.rankCustomers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/**
 * CustomersViewModel seam tests (M10 Task 5). The fake paging flow
 * records every (companyId, query, sort, ascending) the ViewModel
 * publishes and pages a test-local replica of the repository
 * pipeline (brief sort/search semantics over rankCustomers); the
 * real pipeline is pinned against PartyRepository.customerPagingSource
 * in :core:data PartyRepositoryTest. CatalogViewModelTest precedent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CustomersViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private data class RecordedQuery(
        val companyId: String,
        val query: String,
        val sort: CustomerSort,
        val ascending: Boolean,
    )

    private class FakeSearchable(val summary: CustomerDebtSummary) : SearchableCustomer {
        override val id: String = summary.partyId
        override val name: String = summary.name
        override val phone: String? = summary.phone
        override val address: String? = summary.address
        override val gstin: String? = summary.gstin
    }

    private inner class FakeCustomers {
        val byCompany = mutableMapOf<String, List<CustomerDebtSummary>>()
        val queries = mutableListOf<RecordedQuery>()
        var detailFailure: Throwable? = null
        var createCalls = 0
        var updateCalls = 0
        var openingCalls = 0
        var lastOpeningPartyId: String? = null
        var createSeq = 0
        var createException: Throwable? = null
        var openingException: Throwable? = null
        var openingFailure: PartyResult.Failure? = null
        var openingBlocker: CompletableDeferred<Unit>? = null
        var customerByIdCalls = 0
        var customerByIdGateFromCall = Int.MAX_VALUE
        val customerByIdGate = CompletableDeferred<Unit>()
        var historyByParty: Map<String, List<InvoiceListRow>> = emptyMap()
        var historyFailure: Throwable? = null
        var historyCalls = 0
        var lastHistoryCompanyId: String? = null
        var lastHistoryPartyId: String? = null

        fun newViewModel(
            companyId: String = "company-1",
            role: Role = Role.ADMIN,
            today: LocalDate = LocalDate.of(2026, 12, 12),
        ): CustomersViewModel = CustomersViewModel(
            companyId = companyId,
            role = role,
            pagingFlow = { cid, query, sort, ascending ->
                queries += RecordedQuery(cid, query, sort, ascending)
                val rows = pipeline(byCompany[cid].orEmpty(), query, sort, ascending)
                Pager(PagingConfig(pageSize = 25, initialLoadSize = 25)) {
                    FakePagingSource(rows)
                }.flow
            },
            customerById = { cid, partyId ->
                detailFailure?.let { throw it }
                val call = ++customerByIdCalls
                if (call >= customerByIdGateFromCall) customerByIdGate.await()
                byCompany[cid].orEmpty().firstOrNull { it.partyId == partyId }
            },
            createCustomer = { cid, _, input ->
                createCalls++
                createException?.let { throw it }
                val list = byCompany[cid].orEmpty()
                val key = input.name.trim().lowercase(Locale.ROOT)
                if (list.any { it.name.trim().lowercase(Locale.ROOT) == key }) {
                    PartyResult.Failure(PartyFailure.DUPLICATE_NAME, "Customer already exists")
                } else {
                    val partyId = "cust-new-${++createSeq}"
                    byCompany[cid] = list + summaryFromInput(partyId, input, base = null)
                    PartyResult.Success(partyId)
                }
            },
            updateCustomer = { cid, _, partyId, input ->
                updateCalls++
                val list = byCompany[cid].orEmpty()
                val index = list.indexOfFirst { it.partyId == partyId }
                if (index < 0) {
                    PartyResult.Failure(PartyFailure.NOT_FOUND, "Customer not found.")
                } else {
                    val key = input.name.trim().lowercase(Locale.ROOT)
                    val duplicate = list.firstOrNull {
                        it.partyId != partyId &&
                            it.name.trim().lowercase(Locale.ROOT) == key
                    }
                    if (duplicate != null) {
                        PartyResult.Failure(PartyFailure.DUPLICATE_NAME, "Customer already exists")
                    } else {
                        val updated = list.toMutableList()
                        updated[index] = summaryFromInput(partyId, input, base = list[index])
                        byCompany[cid] = updated
                        PartyResult.Success(partyId)
                    }
                }
            },
            setOpeningDebt = { cid, _, partyId, grossPaise, dateIso, note ->
                openingCalls++
                lastOpeningPartyId = partyId
                openingBlocker?.await()
                openingException?.let { throw it }
                val failureResult = openingFailure
                if (failureResult != null) {
                    failureResult
                } else {
                    val list = byCompany[cid].orEmpty()
                    val index = list.indexOfFirst { it.partyId == partyId }
                    if (index < 0) {
                        PartyResult.Failure(PartyFailure.NOT_FOUND, "Customer not found.")
                    } else {
                        val existing = list[index]
                        val dateValid = try {
                            LocalDate.parse(
                                dateIso,
                                DateTimeFormatter.ISO_LOCAL_DATE.withResolverStyle(ResolverStyle.STRICT),
                            )
                            true
                        } catch (e: Exception) {
                            false
                        }
                        if (grossPaise < 0L || grossPaise < existing.openingPaidPaise) {
                            PartyResult.Failure(
                                PartyFailure.VALIDATION,
                                "Opening balance cannot be less than the ${Money(existing.openingPaidPaise).formatInr()} already paid.",
                            )
                        } else if (!dateValid) {
                            PartyResult.Failure(
                                PartyFailure.VALIDATION,
                                "Enter a valid as-of date.",
                            )
                        } else {
                            val updatedList = list.toMutableList()
                            val openingDue = maxOf(grossPaise - existing.openingPaidPaise, 0L)
                            updatedList[index] = existing.copy(
                                openingBalancePaise = grossPaise,
                                openingDuePaise = openingDue,
                                totalDebtPaise = openingDue + existing.invoiceDebtPaise,
                                openingBalanceDate = dateIso,
                                openingBalanceNote = note?.trim()?.takeIf { it.isNotEmpty() },
                            )
                            byCompany[cid] = updatedList
                            PartyResult.Success(partyId)
                        }
                    }
                }
            },
            customerInvoices = { cid, partyId ->
                historyCalls++
                lastHistoryCompanyId = cid
                lastHistoryPartyId = partyId
                historyFailure?.let { throw it }
                historyByParty[partyId].orEmpty()
            },
            todayProvider = { today },
        )

        private fun trimmedOrNull(value: String): String? =
            value.trim().takeIf { it.isNotEmpty() }

        private fun summaryFromInput(
            partyId: String,
            input: CustomerInput,
            base: CustomerDebtSummary?,
        ): CustomerDebtSummary {
            val openingBalance = base?.openingBalancePaise ?: 0L
            val openingPaid = base?.openingPaidPaise ?: 0L
            val openingDue = maxOf(openingBalance - openingPaid, 0L)
            val invoiceDebt = base?.invoiceDebtPaise ?: 0L
            return CustomerDebtSummary(
                partyId = partyId,
                name = input.name.trim(),
                phone = trimmedOrNull(input.phone),
                email = trimmedOrNull(input.email),
                address = trimmedOrNull(input.address),
                city = trimmedOrNull(input.city),
                state = trimmedOrNull(input.state),
                stateCode = trimmedOrNull(input.stateCode),
                gstin = trimmedOrNull(input.gstin),
                openingBalancePaise = openingBalance,
                openingPaidPaise = openingPaid,
                openingDuePaise = openingDue,
                invoiceDebtPaise = invoiceDebt,
                totalDebtPaise = openingDue + invoiceDebt,
                openingBalanceDate = base?.openingBalanceDate,
                openingBalanceNote = base?.openingBalanceNote,
                isActive = base?.isActive ?: true,
                spendPaise = base?.spendPaise ?: 0L,
                orderCount = base?.orderCount ?: 0,
            )
        }
    }

    private class FakePagingSource(
        private val rows: List<CustomerDirectoryRow>,
    ) : PagingSource<Int, CustomerDirectoryRow>() {
        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, CustomerDirectoryRow> {
            val start = (params.key ?: 0).coerceIn(0, rows.size)
            val end = minOf(start + params.loadSize, rows.size)
            return LoadResult.Page(
                data = rows.subList(start, end),
                prevKey = if (start == 0) null else maxOf(0, start - params.loadSize),
                nextKey = if (end >= rows.size) null else end,
            )
        }

        override fun getRefreshKey(state: PagingState<Int, CustomerDirectoryRow>): Int? =
            state.anchorPosition
    }

    private fun pipeline(
        all: List<CustomerDebtSummary>,
        query: String,
        sort: CustomerSort,
        ascending: Boolean,
    ): List<CustomerDirectoryRow> {
        if (query.isNotBlank()) {
            val searchable = all.map { FakeSearchable(it) }
            return rankCustomers(query, searchable, searchable.size).map { match ->
                CustomerDirectoryRow(
                    summary = match.customer.summary,
                    similar = match.kind == CustomerMatchKind.SIMILAR,
                )
            }
        }
        val sorted = when (sort) {
            CustomerSort.NAME -> if (ascending) {
                all.sortedWith(
                    compareBy<CustomerDebtSummary> { it.name.lowercase(Locale.ROOT) }
                        .thenBy { it.partyId },
                )
            } else {
                all.sortedWith(
                    compareByDescending<CustomerDebtSummary> { it.name.lowercase(Locale.ROOT) }
                        .thenBy { it.partyId },
                )
            }
            CustomerSort.BALANCE -> if (ascending) {
                all.sortedWith(
                    compareBy<CustomerDebtSummary> { it.totalDebtPaise }
                        .thenBy { it.name.lowercase(Locale.ROOT) }
                        .thenBy { it.partyId },
                )
            } else {
                all.sortedWith(
                    compareByDescending<CustomerDebtSummary> { it.totalDebtPaise }
                        .thenBy { it.name.lowercase(Locale.ROOT) }
                        .thenBy { it.partyId },
                )
            }
            CustomerSort.SPEND -> if (ascending) {
                all.sortedWith(
                    compareBy<CustomerDebtSummary> { it.spendPaise }
                        .thenBy { it.name.lowercase(Locale.ROOT) }
                        .thenBy { it.partyId },
                )
            } else {
                all.sortedWith(
                    compareByDescending<CustomerDebtSummary> { it.spendPaise }
                        .thenBy { it.name.lowercase(Locale.ROOT) }
                        .thenBy { it.partyId },
                )
            }
            CustomerSort.ORDERS -> if (ascending) {
                all.sortedWith(
                    compareBy<CustomerDebtSummary> { it.orderCount }
                        .thenBy { it.name.lowercase(Locale.ROOT) }
                        .thenBy { it.partyId },
                )
            } else {
                all.sortedWith(
                    compareByDescending<CustomerDebtSummary> { it.orderCount }
                        .thenBy { it.name.lowercase(Locale.ROOT) }
                        .thenBy { it.partyId },
                )
            }
        }
        return sorted.map { CustomerDirectoryRow(summary = it, similar = false) }
    }

    private fun summary(
        id: String,
        name: String,
        debtPaise: Long = 0L,
        gstin: String? = null,
        phone: String? = null,
        openingPaidPaise: Long = 0L,
        openingBalanceDate: String? = null,
        openingBalanceNote: String? = null,
    ): CustomerDebtSummary = CustomerDebtSummary(
        partyId = id,
        name = name,
        phone = phone,
        email = null,
        address = null,
        city = null,
        state = null,
        stateCode = null,
        gstin = gstin,
        openingBalancePaise = debtPaise,
        openingPaidPaise = openingPaidPaise,
        openingDuePaise = maxOf(debtPaise - openingPaidPaise, 0L),
        invoiceDebtPaise = 0L,
        totalDebtPaise = maxOf(debtPaise - openingPaidPaise, 0L),
        openingBalanceDate = openingBalanceDate,
        openingBalanceNote = openingBalanceNote,
        isActive = true,
    )

    private val jibanDas = summary(
        id = "cust-jiban",
        name = "Jiban Das",
        debtPaise = 1500_00L,
        gstin = "19AAAAA0000A1Z5",
        phone = "9876543210",
    )
    private val jibonPaul = summary(id = "cust-jibon", name = "Jibon Paul")
    private val rohanSharma = summary(id = "cust-rohan", name = "Rohan Sharma", debtPaise = 900_00L)

    private fun invoiceRow(
        id: String,
        invoiceNo: String,
        dateIso: String,
        grandPaise: Long,
        status: PaymentStatus,
    ): InvoiceListRow = InvoiceListRow(
        id = id,
        invoiceNo = invoiceNo,
        invoiceDateIso = dateIso,
        buyerName = "Jiban Das",
        grandTotalPaise = grandPaise,
        amountPaidPaise = if (status == PaymentStatus.PAID) grandPaise else 0L,
        balanceDuePaise = if (status == PaymentStatus.PAID) 0L else grandPaise,
        paymentStatus = status,
    )

    private fun readyFake(): FakeCustomers {
        val fake = FakeCustomers()
        fake.byCompany["company-1"] = listOf(jibanDas, jibonPaul, rohanSharma)
        fake.byCompany["company-2"] = listOf(summary(id = "cust-other", name = "Other Co Customer"))
        return fake
    }

    @Test
    fun defaultSortIsSpendDescendingAndFirstPagingQueryUsesSessionCompany() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        // R6 (M11 Task 9, controller ruling from Task 5 review):
        // the directory default flips NAME-ascending to SPEND
        // descending now that spend is real (web parity).
        val state = viewModel.uiState.value
        assertThat(state.query).isEmpty()
        assertThat(state.sort).isEqualTo(CustomerSort.SPEND)
        assertThat(state.ascending).isFalse()
        assertThat(fake.queries).isNotEmpty()
        assertThat(fake.queries.first().companyId).isEqualTo("company-1")
        assertThat(fake.queries.first().sort).isEqualTo(CustomerSort.SPEND)
        assertThat(fake.queries.first().ascending).isFalse()
    }

    @Test
    fun searchChangedPublishesQueryToPagingSeam() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CustomersEvent.SearchChanged("Ji"))
        dispatcher.scheduler.advanceTimeBy(100)
        viewModel.onEvent(CustomersEvent.SearchChanged("Jibon"))
        assertThat(viewModel.uiState.value.query).isEqualTo("Jibon")
        dispatcher.scheduler.advanceTimeBy(250)
        assertThat(fake.queries.map { it.query }).containsExactly("")
        dispatcher.scheduler.advanceTimeBy(51)
        assertThat(fake.queries).hasSize(2)
        assertThat(fake.queries.last().query).isEqualTo("Jibon")
        assertThat(fake.queries.last().companyId).isEqualTo("company-1")
    }

    @Test
    fun sortClickedOnNewKeyDefaultsDescendingAndSameKeyFlips() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        // Web customers toggleSort (app.customers.tsx): a new key
        // starts descending; the same key flips direction.
        viewModel.onEvent(CustomersEvent.SortClicked(CustomerSort.BALANCE))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.sort).isEqualTo(CustomerSort.BALANCE)
        assertThat(viewModel.uiState.value.ascending).isFalse()
        assertThat(fake.queries.last().sort).isEqualTo(CustomerSort.BALANCE)
        assertThat(fake.queries.last().ascending).isFalse()

        viewModel.onEvent(CustomersEvent.SortClicked(CustomerSort.BALANCE))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.ascending).isTrue()
        assertThat(fake.queries.last().ascending).isTrue()

        viewModel.onEvent(CustomersEvent.SortClicked(CustomerSort.NAME))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.sort).isEqualTo(CustomerSort.NAME)
        assertThat(viewModel.uiState.value.ascending).isFalse()
    }

    @Test
    fun selectingCustomerResolvesDetailSummaryFromCustomerById() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.selectedId).isEqualTo("cust-jiban")
        assertThat(state.detailSummary).isEqualTo(jibanDas)
        assertThat(state.detailLoading).isFalse()
        assertThat(state.detailError).isNull()
    }

    // ---------- Open request (M11 Task 10 cross-navigation) ----------

    @Test
    fun openRequestSelectsCustomerWhenIdResolvesInCompany() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onOpenRequest(CustomersOpenRequest(customerId = "cust-jiban", nonce = 1L))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.selectedId).isEqualTo("cust-jiban")
        assertThat(state.detailSummary).isEqualTo(jibanDas)
        assertThat(state.detailError).isNull()
    }

    @Test
    fun openRequestUnknownIdIsSilentNoop() {
        // Suppliers precedent: an id that does not resolve to a
        // customer of this company opens nothing and errors nowhere.
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onOpenRequest(CustomersOpenRequest(customerId = "cust-missing", nonce = 1L))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.selectedId).isNull()
        assertThat(state.detailSummary).isNull()
        assertThat(state.detailLoading).isFalse()
        assertThat(state.detailError).isNull()
    }

    @Test
    fun openRequestSameNonceAppliesOnceButNewNonceReopensAfterClose() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onOpenRequest(CustomersOpenRequest(customerId = "cust-jiban", nonce = 1L))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.selectedId).isEqualTo("cust-jiban")

        viewModel.onEvent(CustomersEvent.DetailClosed)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.selectedId).isNull()

        // Warm redelivery of the same request object never re-applies.
        viewModel.onOpenRequest(CustomersOpenRequest(customerId = "cust-jiban", nonce = 1L))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.selectedId).isNull()

        // A fresh cross-navigation tap (new nonce, same customer)
        // opens the detail again.
        viewModel.onOpenRequest(CustomersOpenRequest(customerId = "cust-jiban", nonce = 2L))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.selectedId).isEqualTo("cust-jiban")
    }

    // ---------- Open request opening debt (M14 Task 9, spec B3) ----------

    @Test
    fun openRequestWithOpeningDebtOpensEditorOnlyAfterDetailLoads() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onOpenRequest(
            CustomersOpenRequest(
                customerId = "cust-jiban",
                nonce = 1L,
                openOpeningDebt = true,
            ),
        )
        // The standard dispatcher has not run anything yet: the
        // editor requires the loaded summary, so it must still be
        // closed before the detail load lands.
        assertThat(viewModel.uiState.value.openingDebt).isNull()

        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.selectedId).isEqualTo("cust-jiban")
        assertThat(state.detailSummary).isEqualTo(jibanDas)
        assertThat(state.openingDebt?.partyId).isEqualTo("cust-jiban")
        // paid = 0 on the fake summary, so gross equals the balance.
        assertThat(state.openingDebt?.grossRaw).isEqualTo("1500")
    }

    @Test
    fun openRequestWithOpeningDebtIsNoopForInventor() {
        // The editor's own admin guard stands (spec B3): an inventor
        // request opens the detail but never the editor.
        val fake = readyFake()
        val viewModel = fake.newViewModel(role = Role.INVENTOR)
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onOpenRequest(
            CustomersOpenRequest(
                customerId = "cust-jiban",
                nonce = 1L,
                openOpeningDebt = true,
            ),
        )
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.selectedId).isEqualTo("cust-jiban")
        assertThat(state.openingDebt).isNull()
    }

    @Test
    fun supersededOpeningDebtRequestDoesNotOpenEditorOnLaterManualSelect() {
        // Fix round 1 regression pin: an opening-debt request whose
        // detail load is superseded by another selection must not
        // resurrect when that customer is later selected manually.
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        // Gate every customerById call from #2 on: call #1 is the
        // open-request resolution check, call #2 is the detail load.
        fake.customerByIdCalls = 0
        fake.customerByIdGateFromCall = 2
        viewModel.onOpenRequest(
            CustomersOpenRequest(
                customerId = "cust-jiban",
                nonce = 1L,
                openOpeningDebt = true,
            ),
        )
        dispatcher.scheduler.advanceUntilIdle()
        // Resolution passed and the editor request is pending, but
        // the cust-jiban detail load is gated mid-flight.
        assertThat(viewModel.uiState.value.selectedId).isEqualTo("cust-jiban")
        assertThat(viewModel.uiState.value.detailSummary).isNull()
        assertThat(viewModel.uiState.value.openingDebt).isNull()

        // The user supersedes by selecting another customer before
        // the first load lands (its load is cancelled).
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jibon"))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.selectedId).isEqualTo("cust-jibon")

        fake.customerByIdGate.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.detailSummary?.partyId)
            .isEqualTo("cust-jibon")
        assertThat(viewModel.uiState.value.openingDebt).isNull()

        // Later manual selection of cust-jiban loads its detail but
        // must not open the superseded editor request unasked.
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()
        val state = viewModel.uiState.value
        assertThat(state.detailSummary).isEqualTo(jibanDas)
        assertThat(state.openingDebt).isNull()
    }

    @Test
    fun openRequestDefaultLeavesOpeningDebtEditorClosed() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onOpenRequest(CustomersOpenRequest(customerId = "cust-jiban", nonce = 1L))
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.selectedId).isEqualTo("cust-jiban")
        assertThat(viewModel.uiState.value.openingDebt).isNull()
    }

    // ---------- Purchase history (M11 Task 9) ----------

    @Test
    fun selectingCustomerMapsPurchaseHistoryInRepositoryOrder() {
        val fake = readyFake()
        val newer = invoiceRow("inv-2", "INV/2026/002", "2026-12-10", 2500_00L, PaymentStatus.PARTIAL)
        val older = invoiceRow("inv-1", "INV/2026/001", "2026-11-02", 1180_00L, PaymentStatus.PAID)
        fake.historyByParty = mapOf("cust-jiban" to listOf(newer, older))
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.detailSummary).isEqualTo(jibanDas)
        // The repository owns ordering (newest first); the VM maps
        // the rows through unchanged.
        assertThat(state.purchaseHistory).containsExactly(newer, older).inOrder()
        assertThat(state.purchaseHistoryLoading).isFalse()
        assertThat(state.purchaseHistoryError).isNull()
        assertThat(fake.historyCalls).isEqualTo(1)
        assertThat(fake.lastHistoryCompanyId).isEqualTo("company-1")
        assertThat(fake.lastHistoryPartyId).isEqualTo("cust-jiban")
    }

    @Test
    fun selectingCustomerWithNoHistoryLeavesEmptyHistoryState() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jibon"))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.purchaseHistory).isEmpty()
        assertThat(state.purchaseHistoryLoading).isFalse()
        assertThat(state.purchaseHistoryError).isNull()
    }

    @Test
    fun purchaseHistoryFailureSurfacesInStateAndKeepsSummary() {
        val fake = readyFake()
        fake.historyFailure = IllegalStateException("db gone")
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.detailSummary).isEqualTo(jibanDas)
        assertThat(state.purchaseHistory).isEmpty()
        assertThat(state.purchaseHistoryLoading).isFalse()
        assertThat(state.purchaseHistoryError).isNotNull()
    }

    @Test
    fun closingDetailClearsPurchaseHistory() {
        val fake = readyFake()
        fake.historyByParty = mapOf(
            "cust-jiban" to listOf(
                invoiceRow("inv-1", "INV/2026/001", "2026-11-02", 1180_00L, PaymentStatus.PAID),
            ),
        )
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.purchaseHistory).isNotEmpty()

        viewModel.onEvent(CustomersEvent.DetailClosed)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.selectedId).isNull()
        assertThat(state.purchaseHistory).isEmpty()
        assertThat(state.purchaseHistoryLoading).isFalse()
        assertThat(state.purchaseHistoryError).isNull()
    }

    @Test
    fun spendAndOrdersSortKeysRequeryInNewOrder() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        // Default is SPEND descending; clicking SPEND flips it.
        viewModel.onEvent(CustomersEvent.SortClicked(CustomerSort.SPEND))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.sort).isEqualTo(CustomerSort.SPEND)
        assertThat(viewModel.uiState.value.ascending).isTrue()
        assertThat(fake.queries.last().sort).isEqualTo(CustomerSort.SPEND)
        assertThat(fake.queries.last().ascending).isTrue()

        // A new key (ORDERS) starts descending.
        viewModel.onEvent(CustomersEvent.SortClicked(CustomerSort.ORDERS))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.sort).isEqualTo(CustomerSort.ORDERS)
        assertThat(viewModel.uiState.value.ascending).isFalse()
        assertThat(fake.queries.last().sort).isEqualTo(CustomerSort.ORDERS)
        assertThat(fake.queries.last().ascending).isFalse()
    }

    @Test
    fun detailLoadFailureSurfacesUiErrorInsteadOfThrowing() {
        val fake = readyFake()
        fake.detailFailure = IllegalStateException("db gone")
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        // PartyResult has no STORAGE kind (Task 3 ruling): the
        // repository exception must surface as UI state, never crash.
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.selectedId).isEqualTo("cust-jiban")
        assertThat(state.detailSummary).isNull()
        assertThat(state.detailLoading).isFalse()
        assertThat(state.detailError).isNotNull()
    }

    @Test
    fun resumeRefreshReloadsUpdatedDebtAndRepublishesDirectory() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val queriesBefore = fake.queries.size
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()
        val beforeDebt = viewModel.uiState.value.detailSummary!!.totalDebtPaise

        // A receipt posted while the customer detail was covered by another
        // destination lowers the debt in the repository's source of truth.
        fake.byCompany["company-1"] = fake.byCompany["company-1"]!!.map { summary ->
            if (summary.partyId == "cust-jiban") {
                summary.copy(totalDebtPaise = summary.totalDebtPaise - 5_000L)
            } else {
                summary
            }
        }
        viewModel.onResume()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries.size).isGreaterThan(queriesBefore)
        assertThat(viewModel.uiState.value.detailSummary?.totalDebtPaise)
            .isEqualTo(beforeDebt - 5_000L)
    }

    @Test
    fun refreshRepublishesSameQueryAsNewPagingGeneration() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val queriesBefore = fake.queries.size

        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries.size).isGreaterThan(queriesBefore)
        assertThat(fake.queries.last().query).isEmpty()
        assertThat(fake.queries.last().sort).isEqualTo(CustomerSort.SPEND)
        assertThat(fake.queries.last().ascending).isFalse()
        assertThat(fake.queries.last().companyId).isEqualTo("company-1")
    }

    @Test
    fun pagingSeamNeverQueriesAnotherCompany() {
        val fake = readyFake()
        val viewModel = fake.newViewModel(companyId = "company-1")
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.SearchChanged("Jibon"))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.SortClicked(CustomerSort.BALANCE))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries).isNotEmpty()
        assertThat(fake.queries.map { it.companyId }).containsExactlyElementsIn(
            List(fake.queries.size) { "company-1" },
        )
    }

    @Test
    fun roleFlagsFollowThePermissionMatrix() {
        val fake = readyFake()
        val admin = fake.newViewModel(role = Role.ADMIN)
        val inventor = fake.newViewModel(role = Role.INVENTOR)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(admin.uiState.value.canManageCustomers).isTrue()
        assertThat(admin.uiState.value.canEditOpeningDebt).isTrue()
        // M13 Task 7: both roles hold BILLING, so the receive-payment
        // CTA flag is exposed for both (canEditOpeningDebt precedent).
        assertThat(admin.uiState.value.canReceivePayment).isTrue()
        // CUSTOMERS is held by both roles; EDIT_OPENING_DEBT is admin-only.
        assertThat(inventor.uiState.value.canManageCustomers).isTrue()
        assertThat(inventor.uiState.value.canEditOpeningDebt).isFalse()
        assertThat(inventor.uiState.value.canReceivePayment).isTrue()
    }

    private fun collectEffects(
        viewModel: CustomersViewModel,
        onEffect: (String) -> Unit,
    ): Job = CoroutineScope(dispatcher + SupervisorJob()).launch {
        viewModel.effects.collect { onEffect(it) }
    }

    // ---------- CustomerFormState (brief Task 6 interfaces) ----------

    @Test
    fun draftValidationUsesWebMessages() {
        assertThat(
            validateCustomerDraft(CustomerFormDraft(name = " ", email = "not-an-email")),
        ).containsExactlyEntriesIn(
            mapOf("name" to "Name is required", "email" to "Invalid email"),
        )
        assertThat(validateCustomerDraft(CustomerFormDraft(name = "Asha"))).isEmpty()
        assertThat(
            validateCustomerDraft(CustomerFormDraft(name = "Asha", email = "")),
        ).isEmpty()
    }

    @Test
    fun draftToCustomerInputCarriesStateAndCode() {
        val draft = CustomerFormDraft(
            name = "Asha Verma",
            phone = "9876543210",
            email = "asha@example.com",
            address = "1 Road",
            city = "Kolkata",
            state = "West Bengal",
            stateCode = "19",
            gstin = "19AAAAA0000A1Z5",
        )
        assertThat(draft.toCustomerInput()).isEqualTo(
            CustomerInput(
                name = "Asha Verma",
                phone = "9876543210",
                email = "asha@example.com",
                address = "1 Road",
                city = "Kolkata",
                state = "West Bengal",
                stateCode = "19",
                gstin = "19AAAAA0000A1Z5",
            ),
        )
    }

    @Test
    fun stateSelectionFollowsSpecB5() {
        val preserved = CustomerFormDraft(state = "Old Bengal", stateCode = "XX")
        val options = customerStateOptions(preserved)
        // No state + preserved non-canonical current + canonical list.
        assertThat(options.first()).isEqualTo(CustomerStateOption.NoState)
        assertThat(options).contains(CustomerStateOption.Preserved("Old Bengal"))
        assertThat(options).contains(CustomerStateOption.Canonical(IndianStates.all.first()))
        // Clearing state clears the carried code too (B5).
        assertThat(preserved.withStateSelected(CustomerStateOption.NoState))
            .isEqualTo(CustomerFormDraft(state = "", stateCode = ""))
        // Canonical selection derives its code.
        val westBengal = IndianStates.all.first { it.name == "West Bengal" }
        assertThat(
            preserved.withStateSelected(CustomerStateOption.Canonical(westBengal)),
        ).isEqualTo(CustomerFormDraft(state = "West Bengal", stateCode = "19"))
        // Keeping the preserved value keeps its carried code.
        assertThat(
            preserved.withStateSelected(CustomerStateOption.Preserved("Old Bengal")),
        ).isEqualTo(preserved)
    }

    // ---------- Customer form save ----------

    @Test
    fun createCustomerWritesRowAndRefreshIncludesIt() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        val effects = mutableListOf<String>()
        val collectJob = collectEffects(viewModel) { effects += it }
        dispatcher.scheduler.advanceUntilIdle()
        val queriesBefore = fake.queries.size

        viewModel.onEvent(CustomersEvent.NewCustomerClicked)
        viewModel.onEvent(
            CustomersEvent.CustomerDraftChanged(
                CustomerFormDraft(name = "New Person", phone = "9876543210"),
            ),
        )
        viewModel.onEvent(CustomersEvent.CustomerSaveClicked)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.createCalls).isEqualTo(1)
        assertThat(fake.byCompany["company-1"].orEmpty().map { it.name })
            .contains("New Person")
        assertThat(viewModel.uiState.value.customerForm).isNull()
        // Refresh republishes the directory query after the write.
        assertThat(fake.queries.size).isGreaterThan(queriesBefore)
        assertThat(effects).containsExactly("Customer created.")
        collectJob.cancel()
    }

    @Test
    fun editRenameCaseOnlySucceeds() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CustomersEvent.EditCustomerClicked("cust-jiban"))
        val form = viewModel.uiState.value.customerForm
        assertThat(form).isNotNull()
        assertThat(form!!.draft.name).isEqualTo("Jiban Das")
        viewModel.onEvent(
            CustomersEvent.CustomerDraftChanged(form.draft.copy(name = "JIBAN DAS")),
        )
        viewModel.onEvent(CustomersEvent.CustomerSaveClicked)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.updateCalls).isEqualTo(1)
        assertThat(viewModel.uiState.value.customerForm).isNull()
        assertThat(viewModel.uiState.value.detailSummary?.name).isEqualTo("JIBAN DAS")
        assertThat(
            fake.byCompany["company-1"].orEmpty()
                .first { it.partyId == "cust-jiban" }.name,
        ).isEqualTo("JIBAN DAS")
    }

    @Test
    fun customerFormValidationFailureStaysInSheetAndWritesNothing() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CustomersEvent.NewCustomerClicked)
        viewModel.onEvent(
            CustomersEvent.CustomerDraftChanged(
                CustomerFormDraft(name = " ", email = "not-an-email"),
            ),
        )
        viewModel.onEvent(CustomersEvent.CustomerSaveClicked)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.createCalls).isEqualTo(0)
        val form = viewModel.uiState.value.customerForm
        assertThat(form).isNotNull()
        assertThat(form!!.busy).isFalse()
        assertThat(form.fieldErrors).containsEntry("name", "Name is required")
        assertThat(form.fieldErrors).containsEntry("email", "Invalid email")
    }

    @Test
    fun customerDuplicateNameRendersInsideSheet() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CustomersEvent.NewCustomerClicked)
        viewModel.onEvent(
            CustomersEvent.CustomerDraftChanged(
                CustomerFormDraft(name = "jiban das"),
            ),
        )
        viewModel.onEvent(CustomersEvent.CustomerSaveClicked)
        dispatcher.scheduler.advanceUntilIdle()

        val form = viewModel.uiState.value.customerForm
        assertThat(form).isNotNull()
        assertThat(form!!.busy).isFalse()
        assertThat(form.fieldErrors).containsEntry("name", "Customer already exists")
        assertThat(fake.byCompany["company-1"].orEmpty()).hasSize(3)
    }

    @Test
    fun customerSaveStorageExceptionRendersInsideSheetInsteadOfCrashing() {
        val fake = readyFake()
        fake.createException = IllegalStateException("db gone")
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CustomersEvent.NewCustomerClicked)
        viewModel.onEvent(
            CustomersEvent.CustomerDraftChanged(
                CustomerFormDraft(name = "New Person"),
            ),
        )
        viewModel.onEvent(CustomersEvent.CustomerSaveClicked)
        dispatcher.scheduler.advanceUntilIdle()

        val form = viewModel.uiState.value.customerForm
        assertThat(form).isNotNull()
        assertThat(form!!.busy).isFalse()
        assertThat(form.generalError)
            .isEqualTo("Could not save customer. Please try again.")
    }

    // ---------- Opening debt ----------

    @Test
    fun openingPrefillUsesGrossDuePlusPaidWithPaidZeroEqualsBalance() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CustomersEvent.EditOpeningDebtClicked("cust-jiban"))

        val opening = viewModel.uiState.value.openingDebt
        assertThat(opening).isNotNull()
        assertThat(opening!!.partyId).isEqualTo("cust-jiban")
        // paid = 0, so gross (due + paid) equals the balance: 150000 paise.
        assertThat(opening.grossRaw).isEqualTo("1500")
        // No stored date on the fake summary: today local (seam fixed).
        assertThat(opening.dateIso).isEqualTo("2026-12-12")
        assertThat(opening.note).isEmpty()
        assertThat(opening.busy).isFalse()
    }

    @Test
    fun openingPrefillGrossAddsAlreadyPaidToDue() {
        val fake = FakeCustomers()
        fake.byCompany["company-1"] = listOf(
            summary(
                id = "cust-paid",
                name = "Paid Person",
                debtPaise = 1500_00L,
                openingPaidPaise = 500_00L,
                openingBalanceDate = "2026-04-01",
                openingBalanceNote = "carried",
            ),
        )
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-paid"))
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CustomersEvent.EditOpeningDebtClicked("cust-paid"))

        val opening = viewModel.uiState.value.openingDebt
        assertThat(opening).isNotNull()
        // due 1000 + paid 500 = gross 1500, never the net due alone.
        assertThat(opening!!.grossRaw).isEqualTo("1500")
        assertThat(opening.dateIso).isEqualTo("2026-04-01")
        assertThat(opening.note).isEqualTo("carried")
    }

    @Test
    fun openingPrefillInitializedOncePerOpen() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.EditOpeningDebtClicked("cust-jiban"))
        viewModel.onEvent(CustomersEvent.OpeningDebtGrossChanged("999"))

        // Later detail reloads (refresh) and a repeated open request
        // must not wipe the in-progress edit (web initializedFor pin).
        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.EditOpeningDebtClicked("cust-jiban"))
        assertThat(viewModel.uiState.value.openingDebt?.grossRaw).isEqualTo("999")

        // A fresh open after close re-prefills from the summary.
        viewModel.onEvent(CustomersEvent.OpeningDebtClosed)
        assertThat(viewModel.uiState.value.openingDebt).isNull()
        viewModel.onEvent(CustomersEvent.EditOpeningDebtClicked("cust-jiban"))
        assertThat(viewModel.uiState.value.openingDebt?.grossRaw).isEqualTo("1500")
    }

    @Test
    fun openingSaveBelowZeroShowsInSheetErrorAndWritesNothing() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.EditOpeningDebtClicked("cust-jiban"))
        viewModel.onEvent(CustomersEvent.OpeningDebtGrossChanged("-5"))
        viewModel.onEvent(CustomersEvent.OpeningDebtSaveClicked)
        dispatcher.scheduler.advanceUntilIdle()

        val opening = viewModel.uiState.value.openingDebt
        assertThat(opening).isNotNull()
        assertThat(opening!!.busy).isFalse()
        assertThat(opening.fieldErrors).containsEntry(
            "gross",
            "Opening balance cannot be less than the \u20B90.00 already paid.",
        )
        assertThat(fake.openingCalls).isEqualTo(0)
        assertThat(
            fake.byCompany["company-1"].orEmpty()
                .first { it.partyId == "cust-jiban" }.openingBalancePaise,
        ).isEqualTo(1500_00L)
    }

    @Test
    fun openingRepositoryFailureRendersInsideSheet() {
        val fake = readyFake()
        // The Task 4 repository message contract, surfaced in-sheet.
        fake.openingFailure = PartyResult.Failure(
            PartyFailure.VALIDATION,
            "Opening balance cannot be less than the \u20B9500.00 already paid.",
        )
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.EditOpeningDebtClicked("cust-jiban"))
        viewModel.onEvent(CustomersEvent.OpeningDebtGrossChanged("2000"))
        viewModel.onEvent(CustomersEvent.OpeningDebtSaveClicked)
        dispatcher.scheduler.advanceUntilIdle()

        val opening = viewModel.uiState.value.openingDebt
        assertThat(opening).isNotNull()
        assertThat(opening!!.busy).isFalse()
        assertThat(opening.fieldErrors).containsEntry(
            "gross",
            "Opening balance cannot be less than the \u20B9500.00 already paid.",
        )
    }

    @Test
    fun openingDebtSaveCapturesSelectedCustomerIdAndDisablesDuringTransition() {
        val fake = readyFake()
        val gate = CompletableDeferred<Unit>()
        fake.openingBlocker = gate
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.EditOpeningDebtClicked("cust-jiban"))
        viewModel.onEvent(CustomersEvent.OpeningDebtGrossChanged("2200.50"))
        viewModel.onEvent(CustomersEvent.OpeningDebtSaveClicked)
        dispatcher.scheduler.advanceUntilIdle()

        // Busy during the repository transition: a second save is ignored
        // and the captured id is the sheet's customer, not a later selection.
        assertThat(viewModel.uiState.value.openingDebt!!.busy).isTrue()
        viewModel.onEvent(CustomersEvent.OpeningDebtSaveClicked)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.openingCalls).isEqualTo(1)

        gate.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.lastOpeningPartyId).isEqualTo("cust-jiban")
        assertThat(fake.openingCalls).isEqualTo(1)
    }

    @Test
    fun openingSaveSuccessClosesSheetThenRefreshesAndEffects() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        val received = mutableListOf<Pair<String, Boolean>>()
        val collectJob = collectEffects(viewModel) { message ->
            received += message to (viewModel.uiState.value.openingDebt != null)
        }
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.EditOpeningDebtClicked("cust-jiban"))
        viewModel.onEvent(CustomersEvent.OpeningDebtGrossChanged("2200.50"))
        viewModel.onEvent(CustomersEvent.OpeningDebtNoteChanged(" carried "))
        val queriesBefore = fake.queries.size
        viewModel.onEvent(CustomersEvent.OpeningDebtSaveClicked)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.openingCalls).isEqualTo(1)
        // Sheet closed BEFORE the snackbar effect is emitted.
        assertThat(viewModel.uiState.value.openingDebt).isNull()
        assertThat(received).containsExactly(
            "Opening debt for Jiban Das saved." to false,
        )
        val stored = fake.byCompany["company-1"].orEmpty()
            .first { it.partyId == "cust-jiban" }
        assertThat(stored.openingBalancePaise).isEqualTo(2200_50L)
        assertThat(stored.openingBalanceNote).isEqualTo("carried")
        // refresh() republished directory + detail.
        assertThat(fake.queries.size).isGreaterThan(queriesBefore)
        val detail = viewModel.uiState.value.detailSummary
        assertThat(detail?.openingDuePaise).isEqualTo(2200_50L)
        assertThat(detail?.totalDebtPaise).isEqualTo(2200_50L)
        collectJob.cancel()
    }

    @Test
    fun openingSaveInvalidDateShowsFieldErrorAndWritesNothing() {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.EditOpeningDebtClicked("cust-jiban"))
        viewModel.onEvent(CustomersEvent.OpeningDebtDateChanged("2026-02-30"))
        viewModel.onEvent(CustomersEvent.OpeningDebtSaveClicked)
        dispatcher.scheduler.advanceUntilIdle()

        val opening = viewModel.uiState.value.openingDebt
        assertThat(opening).isNotNull()
        assertThat(opening!!.busy).isFalse()
        assertThat(opening.fieldErrors)
            .containsEntry("date", "Enter a valid as-of date.")
        assertThat(fake.openingCalls).isEqualTo(0)
    }

    @Test
    fun openingSaveStorageExceptionRendersInsideSheetInsteadOfCrashing() {
        val fake = readyFake()
        fake.openingException = IllegalStateException("db gone")
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.EditOpeningDebtClicked("cust-jiban"))
        viewModel.onEvent(CustomersEvent.OpeningDebtGrossChanged("2000"))
        viewModel.onEvent(CustomersEvent.OpeningDebtSaveClicked)
        dispatcher.scheduler.advanceUntilIdle()

        val opening = viewModel.uiState.value.openingDebt
        assertThat(opening).isNotNull()
        assertThat(opening!!.busy).isFalse()
        assertThat(opening.generalError)
            .isEqualTo("Could not save opening debt. Please try again.")
        assertThat(
            fake.byCompany["company-1"].orEmpty()
                .first { it.partyId == "cust-jiban" }.openingBalancePaise,
        ).isEqualTo(1500_00L)
    }

    @Test
    fun inventorOpeningDebtOpenAndSaveAreNoOps() {
        val fake = readyFake()
        val viewModel = fake.newViewModel(role = Role.INVENTOR)
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CustomersEvent.EditOpeningDebtClicked("cust-jiban"))
        assertThat(viewModel.uiState.value.openingDebt).isNull()

        viewModel.onEvent(CustomersEvent.OpeningDebtSaveClicked)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.openingDebt).isNull()
        assertThat(fake.openingCalls).isEqualTo(0)
    }

    @Test
    fun openingStaleCompletionClearsBusyOnly() {
        val fake = readyFake()
        fake.openingBlocker = CompletableDeferred()
        val viewModel = fake.newViewModel()
        val effects = mutableListOf<String>()
        val collectJob = collectEffects(viewModel) { effects += it }
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jiban"))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onEvent(CustomersEvent.EditOpeningDebtClicked("cust-jiban"))
        viewModel.onEvent(CustomersEvent.OpeningDebtGrossChanged("2000"))
        viewModel.onEvent(CustomersEvent.OpeningDebtSaveClicked)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.openingDebt?.busy).isTrue()

        // Selection moves to another customer while the save is in
        // flight: the captured-party completion must not close the
        // sheet, refresh this detail, or emit the success effect.
        viewModel.onEvent(CustomersEvent.CustomerClicked("cust-jibon"))
        dispatcher.scheduler.advanceUntilIdle()
        fake.openingBlocker!!.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()

        val opening = viewModel.uiState.value.openingDebt
        assertThat(opening).isNotNull()
        assertThat(opening!!.busy).isFalse()
        assertThat(opening.grossRaw).isEqualTo("2000")
        assertThat(viewModel.uiState.value.detailSummary?.partyId)
            .isEqualTo("cust-jibon")
        assertThat(effects).doesNotContain("Opening debt for Jiban Das saved.")
        collectJob.cancel()
    }
}
