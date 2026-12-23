package com.shoppi.feature.parties.customers

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.data.party.CustomerDirectoryRow
import com.shoppi.data.party.CustomerInput
import com.shoppi.data.party.CustomerSort
import com.shoppi.data.party.PartyFailure
import com.shoppi.data.party.PartyResult
import com.shoppi.model.Money
import com.google.common.truth.Truth.assertThat
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import com.shoppi.model.search.CustomerMatchKind
import com.shoppi.model.search.SearchableCustomer
import com.shoppi.model.search.rankCustomers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * Customers directory/detail screen tests (M10 Task 5). The fake
 * paging flow pages a test-local replica of the repository pipeline
 * (CatalogScreenTest precedent); real pipeline pins live in
 * :core:data PartyRepositoryTest. Rendering runs through the real
 * CustomersViewModel so search/sort/detail resolution are exercised
 * end to end at phone width beside the real route snackbar host.
 */
@RunWith(AndroidJUnit4::class)
class CustomersScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeSearchable(val summary: CustomerDebtSummary) : SearchableCustomer {
        override val id: String = summary.partyId
        override val name: String = summary.name
        override val phone: String? = summary.phone
        override val address: String? = summary.address
        override val gstin: String? = summary.gstin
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
        email: String? = null,
        address: String? = null,
        city: String? = null,
        state: String? = null,
        stateCode: String? = null,
        openingDate: String? = null,
        openingNote: String? = null,
        spendPaise: Long = 0L,
        orderCount: Int = 0,
    ): CustomerDebtSummary = CustomerDebtSummary(
        partyId = id,
        name = name,
        phone = phone,
        email = email,
        address = address,
        city = city,
        state = state,
        stateCode = stateCode,
        gstin = gstin,
        openingBalancePaise = debtPaise,
        openingPaidPaise = 0L,
        openingDuePaise = debtPaise,
        invoiceDebtPaise = 0L,
        totalDebtPaise = debtPaise,
        openingBalanceDate = openingDate,
        openingBalanceNote = openingNote,
        isActive = true,
        spendPaise = spendPaise,
        orderCount = orderCount,
    )

    private val jibanDas = summary(
        id = "cust-jiban",
        name = "Jiban Das",
        debtPaise = 1500_00L,
        gstin = "19AAAAA0000A1Z5",
        phone = "9876543210",
        email = "jiban@example.com",
        address = "<ADDRESS>12 MG Road</ADDRESS>",
        city = "Kolkata",
        state = "West Bengal",
        stateCode = "19",
        openingDate = "2026-04-01",
        openingNote = "carried forward",
        spendPaise = 5000_00L,
        orderCount = 4,
    )
    private val jibonPaul = summary(
        id = "cust-jibon",
        name = "Jibon Paul",
        phone = "9876500002",
        address = "8 Station Road",
    )
    private val rohanSharma = summary(
        id = "cust-rohan",
        name = "Rohan Sharma",
        debtPaise = 900_00L,
        phone = "9876500003",
        address = "4 Lake Street",
        spendPaise = 1000_00L,
        orderCount = 7,
    )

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

    private val jibanHistory = listOf(
        invoiceRow("inv-2", "INV/2026/002", "2026-12-10", 2500_00L, PaymentStatus.PARTIAL),
        invoiceRow("inv-1", "INV/2026/001", "2026-11-02", 1180_00L, PaymentStatus.PAID),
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

    private fun viewModel(
        customers: List<CustomerDebtSummary>,
        role: Role = Role.ADMIN,
        history: Map<String, List<InvoiceListRow>> = emptyMap(),
    ): CustomersViewModel {
        val byCompany = mutableMapOf(
            "company-1" to customers.toMutableList(),
        )
        var createdSeq = 0
        return CustomersViewModel(
            companyId = "company-1",
            role = role,
            pagingFlow = { cid, query, sort, ascending ->
                val rows = pipeline(byCompany[cid].orEmpty(), query, sort, ascending)
                Pager(PagingConfig(pageSize = 25, initialLoadSize = 25)) {
                    FakePagingSource(rows)
                }.flow
            },
            customerById = { cid, partyId ->
                byCompany[cid].orEmpty().firstOrNull { it.partyId == partyId }
            },
            customerInvoices = { _, partyId -> history[partyId].orEmpty() },
            createCustomer = { cid, _, input ->
                val list = byCompany.getOrPut(cid) { mutableListOf() }
                val key = input.name.trim().lowercase(Locale.ROOT)
                if (list.any { it.name.trim().lowercase(Locale.ROOT) == key }) {
                    PartyResult.Failure(
                        PartyFailure.DUPLICATE_NAME,
                        "Customer already exists",
                    )
                } else {
                    val partyId = "cust-created-${++createdSeq}"
                    list.add(summaryFromInput(partyId, input, base = null))
                    PartyResult.Success(partyId)
                }
            },
            updateCustomer = { cid, _, partyId, input ->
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
                        PartyResult.Failure(
                            PartyFailure.DUPLICATE_NAME,
                            "Customer already exists",
                        )
                    } else {
                        val updated = list.toMutableList()
                        updated[index] = summaryFromInput(partyId, input, base = list[index])
                        byCompany[cid] = updated
                        PartyResult.Success(partyId)
                    }
                }
            },
            setOpeningDebt = { cid, _, partyId, grossPaise, dateIso, note ->
                val list = byCompany[cid].orEmpty()
                val index = list.indexOfFirst { it.partyId == partyId }
                if (index < 0) {
                    PartyResult.Failure(PartyFailure.NOT_FOUND, "Customer not found.")
                } else {
                    val existing = list[index]
                    if (grossPaise < 0L || grossPaise < existing.openingPaidPaise) {
                        PartyResult.Failure(
                            PartyFailure.VALIDATION,
                            "Opening balance cannot be less than the " +
                                "${Money(existing.openingPaidPaise).formatInr()} already paid.",
                        )
                    } else {
                        val updated = list.toMutableList()
                        val openingDue =
                            maxOf(grossPaise - existing.openingPaidPaise, 0L)
                        updated[index] = existing.copy(
                            openingBalancePaise = grossPaise,
                            openingDuePaise = openingDue,
                            totalDebtPaise = openingDue + existing.invoiceDebtPaise,
                            openingBalanceDate = dateIso,
                            openingBalanceNote =
                                note?.trim()?.takeIf { it.isNotEmpty() },
                        )
                        byCompany[cid] = updated
                        PartyResult.Success(partyId)
                    }
                }
            },
        )
    }

    private fun setContent(
        customers: List<CustomerDebtSummary>,
        role: Role = Role.ADMIN,
        history: Map<String, List<InvoiceListRow>> = emptyMap(),
        onOpenInvoice: ((String) -> Unit)? = null,
        onReceivePayment: ((String) -> Unit)? = null,
    ) {
        val viewModel = viewModel(customers, role, history)
        composeRule.setContent {
            ShoppiTheme {
                CustomersRoute(
                    viewModel = viewModel,
                    onOpenInvoice = onOpenInvoice,
                    onReceivePayment = onReceivePayment,
                )
            }
        }
    }

    @Test
    fun directoryRendersRowsBadgesDebtAndSanitizedAddress() {
        setContent(listOf(jibanDas, jibonPaul, rohanSharma))

        composeRule.onNodeWithTag("customerRow-cust-jiban").assertIsDisplayed()
        composeRule.onNodeWithText("Jiban Das").assertIsDisplayed()
        composeRule.onNodeWithTag("customerTypeBadge-cust-jiban").assertIsDisplayed()
        composeRule.onNodeWithText("B2B").assertIsDisplayed()
        composeRule.onNodeWithTag("customerTypeBadge-cust-jibon").assertIsDisplayed()
        composeRule.onAllNodesWithText("B2C Consumer").assertCountEquals(2)
        // Web ledger-balance pin: positive debt renders the ₹
        // amount with Dr; zero debt renders Nil.
        composeRule.onNodeWithTag("customerDebt-cust-jiban", useUnmergedTree = true)
            .performScrollTo()
            .assertTextEquals("\u20B91,500 Dr")
        composeRule.onNodeWithText("Nil").assertIsDisplayed()
        // Stored ADDRESS tags never render (customer-address.ts port).
        composeRule.onNodeWithTag("customerAddress-cust-jiban", useUnmergedTree = true)
            .assertTextEquals("12 MG Road")
    }

    @Test
    fun directorySearchAtScale() {
        val vm = viewModel(List(1999) { summary("$it", "Customer $it") } + summary("target", "Zebra Traders"))
        composeRule.setContent { ShoppiTheme { CustomersRoute(viewModel = vm) } }
        composeRule.waitUntil(15000) {
            composeRule.onAllNodesWithTag("customerRow-0").fetchSemanticsNodes().isNotEmpty()
        }
        val start = android.os.SystemClock.elapsedRealtime()
        val field = composeRule.onNodeWithTag("customerSearchField")
        field.performTextReplacement("Zebra")
        field.assertTextContains("Zebra")
        val echo = android.os.SystemClock.elapsedRealtime() - start
        composeRule.waitUntil(15000) {
            composeRule.onAllNodesWithTag("customerRow-target").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("customerRow-target").assertIsDisplayed()
        android.util.Log.i("BuyerTiming", "Customers echo=$echo result=${android.os.SystemClock.elapsedRealtime() - start} ms")
    }

    @Test
    fun searchMarksOnlyTheSimilarMatch() {
        setContent(listOf(jibanDas, jibonPaul, rohanSharma))

        composeRule.onNodeWithTag("customerSearchField").performTextInput("Jibon")
        composeRule.waitUntil(10000) {
            composeRule.onAllNodesWithTag("customerSimilarBadge-cust-jiban").fetchSemanticsNodes().isNotEmpty()
        }

        // rankCustomers("Jibon"): Jibon Paul is prefix-ranked first,
        // Jiban Das is the similar (fuzzy) match; Rohan is excluded.
        composeRule.onNodeWithTag("customerSimilarBadge-cust-jiban").assertIsDisplayed()
        composeRule.onNodeWithTag("customerSimilarBadge-cust-jibon").assertDoesNotExist()
        composeRule.onNodeWithTag("customerRow-cust-rohan").assertDoesNotExist()
    }

    @Test
    fun tapOpensDetailWithOutstandingSplitAndActions() {
        setContent(listOf(jibanDas, jibonPaul, rohanSharma))

        composeRule.onNodeWithTag("customerRow-cust-jiban").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("customerDetailName").assertIsDisplayed()
        composeRule.onNodeWithTag("customerDetailName").assertTextEquals("Jiban Das")
        composeRule.onNodeWithText("19AAAAA0000A1Z5").assertIsDisplayed()
        composeRule.onNodeWithTag("customerDetailPhone").assertTextEquals("9876543210")
        composeRule.onNodeWithTag("outstandingOpeningDue").assertTextEquals("\u20B91,500")
        composeRule.onNodeWithTag("outstandingInvoiceDue").assertTextEquals("\u20B90")
        composeRule.onNodeWithTag("outstandingTotal").assertIsDisplayed()
        composeRule.onNodeWithTag("customerOpeningLine").assertIsDisplayed()
        composeRule.onNodeWithText("2026-04-01", substring = true).assertExists()
        composeRule.onNodeWithText("carried forward").assertIsDisplayed()
        // Task 6 actions: edit customer for both roles, opening debt
        // for the admin test view model.
        composeRule.onNodeWithTag("editCustomerButton").performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("editOpeningDebtButton").performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag("customerDetailCloseButton").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("customerSearchField").assertIsDisplayed()
    }


    @Test
    fun tabletWidthShowsListAndDetailPanesTogether() {
        val viewModel = viewModel(listOf(jibanDas, jibonPaul, rohanSharma))
        composeRule.setContent {
            ShoppiTheme {
                Box(modifier = Modifier.requiredSize(1000.dp, 1400.dp)) {
                    CustomersRoute(viewModel = viewModel)
                }
            }
        }

        composeRule.onNodeWithTag("customerRow-cust-jiban").assertIsDisplayed()
        composeRule.onNodeWithTag("customerRow-cust-jiban").performClick()
        composeRule.waitForIdle()

        // Tablet second pane: detail beside the still-visible list.
        composeRule.onNodeWithTag("customerDetailName").assertTextEquals("Jiban Das")
        composeRule.onNodeWithTag("customerRow-cust-jibon").assertIsDisplayed()
    }

    @Test
    fun selectedCustomerSurvivesPhoneTabletPhoneResizeWithoutDuplicateDetail() {
        val viewModel = viewModel(listOf(jibanDas, jibonPaul, rohanSharma))
        val wide = mutableStateOf(false)
        composeRule.setContent {
            ShoppiTheme {
                Box(Modifier.requiredSize(width = if (wide.value) 900.dp else 400.dp, height = 640.dp)) {
                    CustomersRoute(viewModel = viewModel)
                }
            }
        }
        composeRule.onNodeWithTag("customerRow-cust-jiban").performClick()
        composeRule.onNodeWithTag("customerDetailName").assertTextEquals("Jiban Das")
        composeRule.runOnIdle { wide.value = true }
        composeRule.onAllNodesWithTag("customerDetailName").assertCountEquals(1)
        composeRule.onNodeWithTag("customerDetailName").assertTextEquals("Jiban Das")
        composeRule.onNodeWithTag("customerRow-cust-jibon").assertIsDisplayed()
        composeRule.runOnIdle { wide.value = false }
        composeRule.onAllNodesWithTag("customerDetailName").assertCountEquals(1)
        composeRule.onNodeWithTag("customerDetailName").assertTextEquals("Jiban Das")
    }

    @Test
    fun emptyDirectoryShowsWebEmptyCopy() {
        setContent(emptyList())

        composeRule.onNodeWithText("No customers found matching your search.").assertIsDisplayed()
    }

    @Test
    fun newCustomerFlowCreatesCustomerRow() {
        setContent(listOf(jibanDas, jibonPaul, rohanSharma))

        composeRule.onNodeWithTag("newCustomerButton").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("customerFormSheet").assertIsDisplayed()
        composeRule.onNodeWithTag("customerNameField").assertIsDisplayed()

        // Blank submit renders the web validation inside the sheet.
        composeRule.onNodeWithTag("customerSaveButton").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Name is required").assertIsDisplayed()
        composeRule.onNodeWithTag("customerFormSheet").assertIsDisplayed()

        composeRule.onNodeWithTag("customerNameField").performTextInput("Asha Verma")
        composeRule.onNodeWithTag("customerPhoneField").performScrollTo()
            .performTextInput("9871112222")
        composeRule.onNodeWithTag("customerSaveButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("customerFormSheet").assertDoesNotExist()
        composeRule.onNodeWithText("Asha Verma").assertIsDisplayed()
        composeRule.onNodeWithTag("customerRow-cust-created-1").assertIsDisplayed()
    }

    @Test
    fun editCustomerRenameCaseOnlyUpdatesDetailName() {
        setContent(listOf(jibanDas, jibonPaul, rohanSharma))

        composeRule.onNodeWithTag("customerRow-cust-jiban").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editCustomerButton").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("customerNameField")
            .performTextReplacement("JIBAN DAS")
        composeRule.onNodeWithTag("customerSaveButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("customerFormSheet").assertDoesNotExist()
        composeRule.onNodeWithTag("customerDetailName").assertTextEquals("JIBAN DAS")
    }

    @Test
    fun openingDebtSaveAsAdminUpdatesOutstandingAndDirectoryDebt() {
        setContent(listOf(jibanDas, jibonPaul, rohanSharma))

        composeRule.onNodeWithTag("customerRow-cust-jiban").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("outstandingTotal").assertTextEquals("\u20B91,500")
        composeRule.onNodeWithTag("editOpeningDebtButton").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Prefill is the gross due+paid (paid = 0 here, so the balance)
        // and the stored as-of date, exposed as ISO text.
        composeRule.onNodeWithTag("openingDebtSheet").assertIsDisplayed()
        // Labelled text fields merge the label into Text semantics,
        // so field values assert by containment (ItemFormTest
        // precedent); exact prefill values are pinned in the JVM
        // CustomersViewModelTest.
        composeRule.onNodeWithTag("openingDebtGrossField").assertTextContains("1500")
        composeRule.onNodeWithTag("openingDebtDateField").assertTextContains("2026-04-01")

        // The Material 3 date picker composes from the sheet and
        // writes the ISO text back on confirm.
        composeRule.onNodeWithTag("openingDebtDatePickerButton").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("openingDebtDatePickerDialog").assertIsDisplayed()
        composeRule.onNodeWithTag("openingDebtDateConfirmButton").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("openingDebtDatePickerDialog").assertDoesNotExist()
        composeRule.onNodeWithTag("openingDebtDateField").assertTextContains("2026-04-01")

        composeRule.onNodeWithTag("openingDebtGrossField")
            .performTextReplacement("2200")
        composeRule.onNodeWithTag("openingDebtSaveButton").performClick()
        composeRule.waitForIdle()

        // The save + detail reload are asynchronous behind the
        // sheet: wait (bounded) for the republished total instead
        // of assuming waitForIdle covers the ViewModel launches.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onNodeWithTag("outstandingOpeningDue")
                .fetchSemanticsNode().config[SemanticsProperties.Text]
                .firstOrNull()?.text == "\u20B92,200"
        }
        composeRule.onNodeWithTag("outstandingOpeningDue").assertTextEquals("\u20B92,200")
        composeRule.onNodeWithTag("outstandingTotal").assertTextEquals("\u20B92,200")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("openingDebtSheet")
                .fetchSemanticsNodes().isEmpty()
        }

        composeRule.onNodeWithTag("customerDetailCloseButton").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("customerDebt-cust-jiban", useUnmergedTree = true)
            .assertTextEquals("\u20B92,200 Dr")
    }

    @Test
    fun inventorSeesNoOpeningDebtAffordance() {
        setContent(listOf(jibanDas, jibonPaul, rohanSharma), role = Role.INVENTOR)

        composeRule.onNodeWithTag("customerRow-cust-jiban").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("editOpeningDebtButton").assertDoesNotExist()
        composeRule.onNodeWithText("Edit opening debt").assertDoesNotExist()
        // CUSTOMERS is held by both roles: edit stays available
        // (below the fold in the scrolling detail, so scroll to it).
        composeRule.onNodeWithTag("editCustomerButton").performScrollTo()
            .assertIsDisplayed()
    }

    // ---------- Purchase history + Spend/Orders (M11 Task 9) ----------

    @Test
    fun purchaseHistoryRendersRowsAndTapFiresOpenInvoiceCallback() {
        val opened = mutableListOf<String>()
        setContent(
            customers = listOf(jibanDas, jibonPaul, rohanSharma),
            history = mapOf("cust-jiban" to jibanHistory),
            onOpenInvoice = { opened += it },
        )

        composeRule.onNodeWithTag("customerRow-cust-jiban").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("purchaseHistoryRow-inv-2")
                .fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithText("Purchase history (latest 2 of 4)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("purchaseHistoryRow-inv-2").performScrollTo()
            .assertIsDisplayed()
        // The clickable card merges descendants, so child tags
        // live in the unmerged tree.
        composeRule.onNodeWithTag("purchaseHistoryNumber-inv-2", useUnmergedTree = true)
            .assertTextEquals("INV/2026/002")
        composeRule.onNodeWithTag("purchaseHistoryDate-inv-2", useUnmergedTree = true)
            .assertTextEquals("10-Dec-26")
        composeRule.onNodeWithTag("purchaseHistoryTotal-inv-2", useUnmergedTree = true)
            .assertTextEquals("\u20B92,500")
        composeRule.onNodeWithTag("purchaseHistoryStatus-inv-2", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("Partial").assertIsDisplayed()
        composeRule.onNodeWithTag("purchaseHistoryRow-inv-1").performScrollTo()
        composeRule.onNodeWithTag("purchaseHistoryNumber-inv-1", useUnmergedTree = true)
            .assertTextEquals("INV/2026/001")
        composeRule.onNodeWithTag("purchaseHistoryDate-inv-1", useUnmergedTree = true)
            .assertTextEquals("2-Nov-26")

        composeRule.onNodeWithTag("purchaseHistoryRow-inv-2").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertThat(opened).containsExactly("inv-2")
    }

    @Test
    fun purchaseHistoryRowsAreNotTappableWithoutCallback() {
        setContent(
            customers = listOf(jibanDas, jibonPaul, rohanSharma),
            history = mapOf("cust-jiban" to jibanHistory),
        )

        composeRule.onNodeWithTag("customerRow-cust-jiban").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("purchaseHistoryRow-inv-2")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("purchaseHistoryRow-inv-2").performScrollTo()
            .assertIsDisplayed()

        // No dead affordance: a null callback renders a plain,
        // non-clickable card (production wiring until Task 10).
        val node = composeRule.onNodeWithTag("purchaseHistoryRow-inv-2")
            .fetchSemanticsNode()
        assertThat(node.config.contains(SemanticsActions.OnClick)).isFalse()
    }

    @Test
    fun purchaseHistoryEmptyStateWhenCustomerHasNoInvoices() {
        setContent(listOf(jibanDas, jibonPaul, rohanSharma))

        composeRule.onNodeWithTag("customerRow-cust-jibon").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("purchaseHistoryEmpty")
                .fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("purchaseHistoryEmpty").performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("No purchases yet.").assertIsDisplayed()
    }

    @Test
    fun directoryShowsSpendAndOrdersAndSortChipsReorderRows() {
        setContent(listOf(jibanDas, jibonPaul, rohanSharma))

        // Spend + Orders columns ride beside the unchanged Balance
        // (ledger debt) column.
        composeRule.onNodeWithTag("customerSpend-cust-jiban", useUnmergedTree = true)
            .performScrollTo().assertTextEquals("\u20B95,000")
        composeRule.onNodeWithTag("customerOrders-cust-jiban", useUnmergedTree = true)
            .assertTextEquals("4")
        composeRule.onNodeWithTag("customerOrders-cust-rohan", useUnmergedTree = true)
            .performScrollTo().assertTextEquals("7")
        composeRule.onNodeWithTag("customerDebt-cust-jiban", useUnmergedTree = true)
            .assertTextEquals("\u20B91,500 Dr")

        // Default sort is Spend descending: Jiban (5,000) leads.
        assertThat(
            composeRule.onNodeWithTag("customerRow-cust-jiban")
                .fetchSemanticsNode().boundsInRoot.top,
        ).isLessThan(
            composeRule.onNodeWithTag("customerRow-cust-rohan")
                .fetchSemanticsNode().boundsInRoot.top,
        )

        // Orders chip starts descending: Rohan (7 orders) leads.
        composeRule.onNodeWithTag("sortChipOrders").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runCatching {
                composeRule.onNodeWithTag("customerRow-cust-rohan")
                    .fetchSemanticsNode().boundsInRoot.top <
                    composeRule.onNodeWithTag("customerRow-cust-jiban")
                        .fetchSemanticsNode().boundsInRoot.top
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("customerRow-cust-rohan").assertIsDisplayed()
    }

    @Test
    fun receivePaymentCtaInvokesCallbackWithPartyId() {
        val received = mutableListOf<String>()
        setContent(
            listOf(jibanDas, jibonPaul, rohanSharma),
            onReceivePayment = { received += it },
        )

        composeRule.onNodeWithTag("customerRow-cust-jiban").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receivePaymentButton").performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("receivePaymentButton").performClick()

        assertThat(received).containsExactly("cust-jiban")
    }

    @Test
    fun receivePaymentCtaHiddenWithoutBillingFlag() {
        composeRule.setContent {
            ShoppiTheme {
                CustomerDetailScreen(
                    summary = jibanDas,
                    loading = false,
                    error = null,
                    onClose = null,
                    canReceivePayment = false,
                    onReceivePayment = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receivePaymentButton").assertDoesNotExist()
    }

    @Test
    fun receivePaymentCtaShownWithBillingFlag() {
        val received = mutableListOf<String>()
        composeRule.setContent {
            ShoppiTheme {
                CustomerDetailScreen(
                    summary = jibanDas,
                    loading = false,
                    error = null,
                    onClose = null,
                    canReceivePayment = true,
                    onReceivePayment = { received += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receivePaymentButton").performScrollTo().performClick()
        assertThat(received).containsExactly("cust-jiban")
    }
}
