package com.shoppi.feature.daybook

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.clock.WallClock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.daybook.DaybookHeader
import com.shoppi.data.daybook.DaybookRepository
import com.shoppi.data.settings.CompanySettingsRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.daybook.list.DaybookListScreen
import com.shoppi.feature.daybook.list.DaybookListViewModel
import com.shoppi.model.daybook.DaybookEntry
import com.shoppi.model.daybook.daybookMatchesQuery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

/**
 * DaybookNavHost test (M15 Task 7, spec Dv7): cold list renders
 * title/range count/totals/exports; preset, type chip and search
 * narrow the rows; pager Previous/Next move between 50-row pages;
 * row taps fire the invoice/receipt shell callbacks; the empty
 * state offers View All Dates + Clear filters. Repositories are
 * real instances over an in-memory database seeded with synthetic
 * vouchers (LedgersNavHostTest precedent — DaybookRepository is a
 * concrete final class and is not faked). The transaction runner
 * is never invoked on these read paths.
 *
 * One screen-level pin drives the list VM's internal seams
 * directly: while the header flow has not emitted, the totals box
 * stays hidden (spec Dv7, ledgers precedent).
 */
@RunWith(AndroidJUnit4::class)
class DaybookNavHostTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var db: ShoppiDatabase
    private lateinit var daybookRepository: DaybookRepository
    private lateinit var companySettingsRepository: CompanySettingsRepository
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var dataStoreFile: File

    private val today: LocalDate = LocalDate.now()
    private val monthStart: LocalDate = today.withDayOfMonth(1)
    private val oldDate: LocalDate = today.minusDays(40)

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ShoppiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "daybook-navhost-test-" + suffix + ".preferences_pb")
        dataStoreScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { dataStoreFile },
        )
        val txProvider = AppDatabaseProvider(context, DatabaseKeyManager(dataStore))
        val transactionRunner = TransactionRunner(txProvider)
        val outboxWriter = OutboxWriter({ db.syncOutboxDao() }, WallClock)
        daybookRepository = DaybookRepository(db.voucherDao(), TransactionRunner { db })
        companySettingsRepository = CompanySettingsRepository(
            transactionRunner = transactionRunner,
            companyDao = db.companyDao(),
            outboxWriter = outboxWriter,
            clock = WallClock,
        )
        runBlocking {
            db.companyDao().insert(companyEntity())
            db.partyDao().insert(customerEntity(id = "cust-1", name = "Asha Traders"))
            db.partyDao().insert(customerEntity(id = "cust-2", name = "Bina Stores"))
            // Sales voucher today, backlinked from its invoice.
            db.invoiceDao().insert(
                invoiceEntity(id = "inv-app", voucherId = "v-sales-today"),
            )
            db.voucherDao().insert(
                voucherEntity(
                    id = "v-sales-today",
                    voucherType = "Sales",
                    voucherNumber = "INV/2026/001",
                    voucherDate = today.toString(),
                    partyId = "cust-1",
                    partyName = "Asha Traders",
                    totalAmountPaise = 118_000L,
                    narration = "Tax Invoice INV/2026/001 to Asha Traders",
                ),
            )
            // Receipt voucher today, backlinked from its receipt.
            db.receiptDao().insert(
                receiptEntity(id = "rcpt-1", voucherId = "v-receipt-today"),
            )
            db.voucherDao().insert(
                voucherEntity(
                    id = "v-receipt-today",
                    voucherType = "Receipt",
                    voucherNumber = "RCPT/2026/001",
                    voucherDate = today.toString(),
                    partyId = "cust-1",
                    partyName = "Asha Traders",
                    totalAmountPaise = 50_000L,
                    narration = "Receipt against outstanding dues",
                    paymentMode = "Cash",
                ),
            )
            // This-month sale (also today when today is the 1st).
            db.voucherDao().insert(
                voucherEntity(
                    id = "v-month",
                    voucherType = "Sales",
                    voucherNumber = "INV/2026/MONTH",
                    voucherDate = monthStart.toString(),
                    partyId = "cust-2",
                    partyName = "Bina Stores",
                    totalAmountPaise = 20_000L,
                    narration = "Monthly sale sample",
                ),
            )
            // Older imported Purchase voucher (preset All / imported badge).
            db.voucherDao().insert(
                voucherEntity(
                    id = "v-old",
                    voucherType = "Purchase",
                    voucherNumber = "PUR/2026/OLD",
                    voucherDate = oldDate.toString(),
                    partyId = null,
                    partyName = "Old Supplier",
                    totalAmountPaise = 7_500L,
                    narration = "Paid via UPI bank",
                    source = "tally",
                    tallyGuid = "guid-old-1",
                ),
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
        dataStoreScope.cancel()
        dataStoreFile.delete()
    }

    private fun setDaybookContent(
        onOpenInvoice: (String) -> Unit = {},
        onOpenReceipt: (String) -> Unit = {},
    ) {
        composeRule.setContent {
            ShoppiTheme {
                DaybookNavHost(
                    companyId = "company-1",
                    daybookRepository = daybookRepository,
                    companySettingsRepository = companySettingsRepository,
                    onOpenInvoice = onOpenInvoice,
                    onOpenReceipt = onOpenReceipt,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    private fun waitForTag(tag: String) {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForTagAbsent(tag: String) {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun todayRangeCount(): Int {
        var count = 2 // sales + receipt today
        if (monthStart == today) count++ // month voucher falls today on the 1st
        return count
    }

    @Test
    fun coldListRendersTitleRangeCountTotalsAndExports() {
        setDaybookContent()
        waitForTag("daybookTotalsDebit")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("daybookTitle").assertExists()
        composeRule.onNodeWithTag("daybookRangeCount")
            .assertExists()
        assertEquals(
            todayRangeCount().toString() + " Records in range",
            composeRule.onNodeWithTag("daybookRangeCount")
                .fetchSemanticsNode().config.get(androidx.compose.ui.semantics.SemanticsProperties.Text)
                .joinToString("") { it.text },
        )
        composeRule.onNodeWithTag("daybookTotalsDebit").assertExists()
        composeRule.onNodeWithTag("daybookTotalsCredit").assertExists()
        composeRule.onNodeWithTag("daybookRow-v-sales-today").assertExists()
        composeRule.onNodeWithTag("daybookExportCsv").assertIsDisplayed()
        composeRule.onNodeWithTag("daybookExportPdf").assertIsDisplayed()
    }

    @Test
    fun presetSwitchChangesRows() {
        setDaybookContent()
        waitForTag("daybookRow-v-sales-today")

        composeRule.onNodeWithTag("daybookPresetAll").performClick()
        waitForTag("daybookRow-v-old")

        composeRule.onNodeWithTag("daybookPresetMonth").performClick()
        waitForTagAbsent("daybookRow-v-old")
        composeRule.onNodeWithTag("daybookRow-v-month").assertExists()

        composeRule.onNodeWithTag("daybookPresetToday").performClick()
        waitForTagAbsent("daybookRow-v-month")
        if (monthStart != today) {
            composeRule.onNodeWithTag("daybookRow-v-sales-today").assertExists()
        }
    }

    @Test
    fun typeChipFiltersRows() {
        setDaybookContent()
        waitForTag("daybookRow-v-receipt-today")

        composeRule.onNodeWithTag("daybookTypeSales").performClick()
        waitForTagAbsent("daybookRow-v-receipt-today")
        composeRule.onNodeWithTag("daybookRow-v-sales-today").assertExists()
    }

    @Test
    fun searchFiltersRows() {
        setDaybookContent()
        waitForTag("daybookRow-v-sales-today")

        composeRule.onNodeWithTag("daybookSearchField").performTextInput("RCPT")
        waitForTagAbsent("daybookRow-v-sales-today")
        composeRule.onNodeWithTag("daybookRow-v-receipt-today").assertExists()
    }

    @Test
    fun rowTapsFireInvoiceAndReceiptCallbacks() {
        val invoices = mutableListOf<String>()
        val receipts = mutableListOf<String>()
        setDaybookContent(
            onOpenInvoice = { invoices += it },
            onOpenReceipt = { receipts += it },
        )
        waitForTag("daybookRow-v-sales-today")

        composeRule.onNodeWithTag("daybookList")
            .performScrollToNode(hasTestTag("daybookRow-v-sales-today"))
        composeRule.onNodeWithTag("daybookRow-v-sales-today").performClick()
        assertEquals(listOf("inv-app"), invoices)

        composeRule.onNodeWithTag("daybookList")
            .performScrollToNode(hasTestTag("daybookRow-v-receipt-today"))
        composeRule.onNodeWithTag("daybookRow-v-receipt-today").performClick()
        assertEquals(listOf("rcpt-1"), receipts)
    }

    @Test
    fun emptyStateViewAllDatesAndClearFilters() {
        setDaybookContent()
        waitForTag("daybookRow-v-sales-today")

        composeRule.onNodeWithTag("daybookSearchField").performTextInput("zzzznope")
        waitForTag("daybookEmptyState")
        composeRule.onNodeWithText("No Vouchers Found").assertExists()

        // View All Dates widens the range; the search still filters,
        // so the empty state stays until filters are cleared.
        composeRule.onNodeWithText("View All Dates").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("daybookEmptyState").assertExists()

        composeRule.onNodeWithText("Clear filters").performClick()
        waitForTag("daybookRow-v-old")
    }

    @Test
    fun zeroRowExportShowsSnackbarAndDoesNotLaunchPicker() {
        // Task 8 pin (web handleExportCSV zero-row toast): a search
        // with no matches yields header filteredCount == 0 (totals
        // box visible, so the header has emitted); tapping Export
        // CSV shows the snackbar and must not open the SAF picker
        // (activity stays resumed with the button displayed).
        setDaybookContent()
        waitForTag("daybookRow-v-sales-today")

        composeRule.onNodeWithTag("daybookSearchField").performTextInput("zzzznope")
        waitForTag("daybookEmptyState")
        waitForTag("daybookTotalsDebit")

        composeRule.onNodeWithTag("daybookExportCsv").performClick()
        waitForText("No entries to export in current view.")

        composeRule.onNodeWithText("No entries to export in current view.").assertExists()
        composeRule.onNodeWithTag("daybookExportCsv").assertIsDisplayed()
        assertEquals(
            Lifecycle.State.RESUMED,
            composeRule.activity.lifecycle.currentState,
        )
    }

    @Test
    fun nullHeaderExportShowsSnackbarAndDoesNotLaunchPicker() {
        // Task 8 pin: a not-yet-emitted (null) header is treated as
        // zero rows — same snackbar, no picker launch.
        val viewModel = DaybookListViewModel(
            companyId = "company-1",
            pagingFlow = { _, _ -> flowOf(PagingData.from(emptyList())) },
            headerFlow = { _, _ -> emptyFlow() },
            allFiltered = { _, _ -> emptyList() },
            todayProvider = { today },
        )
        composeRule.setContent {
            ShoppiTheme {
                DaybookListScreen(
                    viewModel = viewModel,
                    onOpenInvoice = {},
                    onOpenReceipt = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("daybookExportCsv").assertIsDisplayed()

        composeRule.onNodeWithTag("daybookExportCsv").performClick()
        waitForText("No entries to export in current view.")

        composeRule.onNodeWithText("No entries to export in current view.").assertExists()
        composeRule.onNodeWithTag("daybookExportCsv").assertIsDisplayed()
        assertEquals(
            Lifecycle.State.RESUMED,
            composeRule.activity.lifecycle.currentState,
        )
    }

    @Test
    fun exportPdfOpensPreviewSheetWithActionsAndFirstPage() {
        // Task 10 pin: tapping Download PDF opens the preview sheet
        // (entries snapshot via allFilteredEntries + preview VM load),
        // showing Print/Share/Save actions and the first A4 page;
        // the company letterhead renders in the sheet header.
        setDaybookContent()
        waitForTag("daybookRow-v-sales-today")

        composeRule.onNodeWithTag("daybookExportPdf").performClick()
        waitForTag("daybookPreviewPrintButton")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("daybookPreviewPrintButton").assertIsDisplayed()
        composeRule.onNodeWithTag("daybookPreviewShareButton").assertIsDisplayed()
        composeRule.onNodeWithTag("daybookPreviewSaveButton").assertIsDisplayed()
        waitForTag("daybookDocumentPage-1")
        composeRule.onNodeWithTag("daybookDocumentPage-1").assertExists()
        composeRule.onAllNodesWithText("DAYBOOK STATEMENT").fetchSemanticsNodes().isNotEmpty()
            .also { assertTrue(it) }
        composeRule.onAllNodesWithText("Test Store").fetchSemanticsNodes().isNotEmpty()
            .also { assertTrue(it) }

        // Close dismisses the sheet back to the list.
        composeRule.onNodeWithTag("daybookPreviewCloseButton").performClick()
        waitForTagAbsent("daybookPreviewPrintButton")
        composeRule.onNodeWithTag("daybookExportPdf").assertIsDisplayed()
    }

    @Test
    fun zeroRowExportPdfShowsSnackbarAndDoesNotOpenPreview() {
        // Fix round 1 (#1, spec Dv9): zero filtered rows block the
        // PDF export exactly like CSV — web zero-row snackbar, no
        // preview sheet, no picker/activity change. (The plan stays
        // total for empty input; the UI blocks the export.)
        setDaybookContent()
        waitForTag("daybookRow-v-sales-today")

        composeRule.onNodeWithTag("daybookSearchField").performTextInput("zzzznope")
        waitForTag("daybookEmptyState")
        waitForTag("daybookTotalsDebit")

        composeRule.onNodeWithTag("daybookExportPdf").performClick()
        waitForText("No entries to export in current view.")

        composeRule.onNodeWithText("No entries to export in current view.").assertExists()
        composeRule.onNodeWithTag("daybookExportPdf").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithTag("daybookPreviewPrintButton")
                .fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithTag("daybookDocumentPage-1")
                .fetchSemanticsNodes().isEmpty(),
        )
        assertEquals(
            Lifecycle.State.RESUMED,
            composeRule.activity.lifecycle.currentState,
        )
    }

    @Test
    fun nullHeaderExportPdfShowsSnackbarAndDoesNotInvokeCallback() {
        // Fix round 1 (#1): a not-yet-emitted (null) header counts
        // as zero rows for PDF too — same snackbar, and the
        // onExportPdf callback is never invoked (spy stays false).
        var invoked = false
        val viewModel = DaybookListViewModel(
            companyId = "company-1",
            pagingFlow = { _, _ -> flowOf(PagingData.from(emptyList())) },
            headerFlow = { _, _ -> emptyFlow() },
            allFiltered = { _, _ -> emptyList() },
            todayProvider = { today },
        )
        composeRule.setContent {
            ShoppiTheme {
                DaybookListScreen(
                    viewModel = viewModel,
                    onOpenInvoice = {},
                    onOpenReceipt = {},
                    modifier = Modifier.fillMaxSize(),
                    onExportPdf = { invoked = true },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("daybookExportPdf").assertIsDisplayed()

        composeRule.onNodeWithTag("daybookExportPdf").performClick()
        waitForText("No entries to export in current view.")

        composeRule.onNodeWithText("No entries to export in current view.").assertExists()
        assertTrue(
            composeRule.onAllNodesWithTag("daybookPreviewPrintButton")
                .fetchSemanticsNodes().isEmpty(),
        )
        assertEquals(false, invoked)
    }

    @Test
    fun pagerNextPreviousMovesBetweenPages() {
        insertBulkPageRows()
        setDaybookContent()
        waitForTag("daybookRow-v-sales-today")
        waitForText("Page 1 of 2")

        composeRule.onNodeWithTag("daybookPagerNext").performClick()
        waitForText("Page 2 of 2")
        composeRule.onNodeWithTag("daybookList")
            .performScrollToNode(hasTestTag("daybookRow-v-page-00"))
        composeRule.onNodeWithTag("daybookRow-v-page-00").assertExists()

        composeRule.onNodeWithTag("daybookPagerPrevious").performClick()
        waitForText("Page 1 of 2")
        composeRule.onNodeWithTag("daybookRow-v-sales-today").assertExists()
    }

    @Test
    fun queryChangeResetsScrollAndPagerToPage1() {
        // Fix round 1 pin: the footer pager is page-semantics
        // (web resets to page 0 on every filter change), so a
        // search change while scrolled to page 2 must land at
        // the top of the new results — first new-query row
        // displayed, footer back on page 1 — not mid-list at
        // the retained index.
        insertBulkPageRows()
        setDaybookContent()
        waitForTag("daybookRow-v-sales-today")
        waitForText("Page 1 of 2")

        composeRule.onNodeWithTag("daybookPagerNext").performClick()
        waitForText("Page 2 of 2")

        // "Bulk" narrows to the 55 synthetic bulk rows only;
        // in date/id-desc order their first row is v-page-54.
        composeRule.onNodeWithTag("daybookSearchField").performTextInput("Bulk")
        waitForText("Page 1 of 2")
        composeRule.onNodeWithTag("daybookRow-v-page-54").assertIsDisplayed()
    }

    @Test
    fun refreshResetsScrollAndPagerToPage1() {
        // Fix round 2 pin (screen-level, VM internal seams like
        // the totals-hidden pin): refresh() republishes the same
        // query value, so a reset keyed on the query alone never
        // reruns — the list must still return to the top with the
        // footer back on page 1 and the first row displayed.
        val entries = (0 until 60).map { index ->
            val padded = index.toString().padStart(2, '0')
            DaybookEntry(
                id = "v-r-$padded",
                companyId = "company-1",
                dateIso = "2026-01-15",
                voucherType = "Sales",
                voucherNumber = "INV/R/$padded",
                partyName = "Bulk Traders",
                particulars = "Refresh sample $padded",
                totalAmountPaise = 1_000L,
                storedPaymentMode = null,
                source = "app",
                tallyGuid = null,
                invoiceId = null,
                receiptId = null,
            )
        }
        val viewModel = DaybookListViewModel(
            companyId = "company-1",
            pagingFlow = { _, query ->
                val filtered = entries
                    .filter { daybookMatchesQuery(it, query) }
                    .sortedWith(
                        compareByDescending<DaybookEntry> { it.dateIso }
                            .thenByDescending { it.id },
                    )
                Pager(PagingConfig(pageSize = 50, initialLoadSize = 50)) {
                    FakeDaybookPagingSource(filtered)
                }.flow
            },
            headerFlow = { _, _ ->
                flowOf(
                    DaybookHeader(
                        debitPaise = 60_000L,
                        creditPaise = 0L,
                        filteredCount = 60,
                        rangeCount = 60,
                    ),
                )
            },
            allFiltered = { _, _ -> entries },
            todayProvider = { LocalDate.of(2026, 1, 15) },
        )
        composeRule.setContent {
            ShoppiTheme {
                DaybookListScreen(
                    viewModel = viewModel,
                    onOpenInvoice = {},
                    onOpenReceipt = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        waitForTag("daybookRow-v-r-59")
        waitForText("Page 1 of 2")

        composeRule.onNodeWithTag("daybookPagerNext").performClick()
        waitForText("Page 2 of 2")

        composeRule.runOnIdle { viewModel.refresh() }
        waitForText("Page 1 of 2")
        composeRule.onNodeWithTag("daybookRow-v-r-59").assertIsDisplayed()
    }

    /** 55 extra today Sales rows (ids v-page-00..54) so paging spans 2 pages. */
    private fun insertBulkPageRows() {
        runBlocking {
            for (index in 0 until 55) {
                val padded = index.toString().padStart(2, '0')
                db.voucherDao().insert(
                    voucherEntity(
                        id = "v-page-$padded",
                        voucherType = "Sales",
                        voucherNumber = "INV/PAGE/$padded",
                        voucherDate = today.toString(),
                        partyId = "cust-1",
                        partyName = "Bulk Traders",
                        totalAmountPaise = 1_000L + index,
                        narration = "Bulk page sample $padded",
                    ),
                )
            }
        }
    }

    @Test
    fun totalsBoxHiddenWhileHeaderNull() {
        // Screen-level pin via the VM's internal seams: the header
        // flow never emits, so the totals box must stay hidden
        // while the row still renders.
        val entry = DaybookEntry(
            id = "v-screen-1",
            companyId = "company-1",
            dateIso = today.toString(),
            voucherType = "Sales",
            voucherNumber = "INV/SCREEN/1",
            partyName = "Asha Traders",
            particulars = "Screen sample",
            totalAmountPaise = 10_000L,
            storedPaymentMode = null,
            source = "app",
            tallyGuid = null,
            invoiceId = "inv-app",
            receiptId = null,
        )
        val viewModel = DaybookListViewModel(
            companyId = "company-1",
            pagingFlow = { _, _ -> flowOf(PagingData.from(listOf(entry))) },
            headerFlow = { _, _ -> emptyFlow() },
            allFiltered = { _, _ -> listOf(entry) },
            todayProvider = { today },
        )
        composeRule.setContent {
            ShoppiTheme {
                DaybookListScreen(
                    viewModel = viewModel,
                    onOpenInvoice = {},
                    onOpenReceipt = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        waitForTag("daybookRow-v-screen-1")
        composeRule.waitForIdle()
        assertTrue(
            composeRule.onAllNodesWithTag("daybookTotalsDebit")
                .fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithTag("daybookTotalsCredit")
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    private fun voucherEntity(
        id: String,
        voucherType: String,
        voucherNumber: String,
        voucherDate: String,
        partyId: String?,
        partyName: String,
        totalAmountPaise: Long,
        narration: String,
        paymentMode: String? = null,
        source: String = "app",
        tallyGuid: String? = null,
    ) = VoucherEntity(
        id = id,
        companyId = "company-1",
        voucherNumber = voucherNumber,
        voucherType = voucherType,
        voucherDate = voucherDate,
        partyId = partyId,
        partyName = partyName,
        totalAmountPaise = totalAmountPaise,
        narration = narration,
        stateName = null,
        paymentMode = paymentMode,
        source = source,
        tallyGuid = tallyGuid,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun companyEntity() = CompanyEntity(
        id = "company-1",
        name = "Test Store",
        gstin = "19ABCDE1234F1Z5",
        phone = null,
        email = null,
        addressLine1 = "1 Main St",
        addressLine2 = null,
        city = "Kolkata",
        state = "West Bengal",
        stateCode = "19",
        pincode = "700001",
        invoicePrefix = "INV",
        bankName = null,
        bankAccountHolder = null,
        bankAccountNumber = null,
        bankBranch = null,
        bankIfsc = null,
        shopType = null,
        onboardingCompletedAt = 1L,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun customerEntity(id: String, name: String) = PartyEntity(
        id = id,
        companyId = "company-1",
        name = name,
        nameKey = name.lowercase(),
        partyType = "customer",
        parentGroup = "Sundry Debtors",
        balanceType = "Dr",
        phone = null,
        phoneNormalized = null,
        email = null,
        address = null,
        city = null,
        state = null,
        stateCode = null,
        gstin = null,
        openingBalancePaise = 0L,
        openingBalanceDate = null,
        openingBalanceNote = null,
        currentBalancePaise = 0L,
        contactPerson = null,
        notes = null,
        leadTimeDays = null,
        paymentTerms = null,
        minOrderQtyMilli = null,
        isActive = true,
        tallyGuid = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun invoiceEntity(id: String, voucherId: String?) = InvoiceEntity(
        id = id,
        companyId = "company-1",
        invoiceNo = "INV/2026/001",
        invoiceDate = today.toString(),
        buyerName = "Asha Traders",
        buyerNameKey = "asha traders",
        buyerContact = null,
        buyerAddress = null,
        buyerGstin = null,
        buyerState = null,
        buyerStateCode = null,
        placeOfSupply = null,
        placeOfSupplyCode = null,
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100_000L,
        cgstTotalPaise = 0L,
        sgstTotalPaise = 0L,
        igstTotalPaise = 0L,
        grandTotalPaise = 118_000L,
        roundOffPaise = 0L,
        amountPaidPaise = 0L,
        partyId = "cust-1",
        sellerName = "Test Store",
        sellerGstin = null,
        sellerAddressLine1 = null,
        sellerAddressLine2 = null,
        sellerCity = null,
        sellerState = null,
        sellerStateCode = null,
        sellerPincode = null,
        sellerPhone = null,
        sellerEmail = null,
        sellerBankName = null,
        sellerBankAccountHolder = null,
        sellerBankAccountNumber = null,
        sellerBankBranch = null,
        sellerBankIfsc = null,
        voucherId = voucherId,
        idempotencyKey = "seed-$id",
        payloadFingerprint = "seed-$id",
        source = "app",
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun receiptEntity(id: String, voucherId: String?) = ReceiptEntity(
        id = id,
        companyId = "company-1",
        receiptNo = "RCPT/2026/001",
        receiptDate = today.toString(),
        partyId = "cust-1",
        partyName = "Asha Traders",
        partyPhone = null,
        amountPaise = 50_000L,
        paymentMode = "Cash",
        note = null,
        idempotencyKey = "seed-$id",
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
        voucherId = voucherId,
    )
}

/** In-memory paging source for the screen-level refresh pin. */
private class FakeDaybookPagingSource(
    private val rows: List<DaybookEntry>,
) : PagingSource<Int, DaybookEntry>() {
    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, DaybookEntry> {
        val start = (params.key ?: 0).coerceIn(0, rows.size)
        val end = minOf(start + params.loadSize, rows.size)
        return LoadResult.Page(
            data = rows.subList(start, end),
            prevKey = if (start == 0) null else maxOf(0, start - params.loadSize),
            nextKey = if (end >= rows.size) null else end,
        )
    }

    override fun getRefreshKey(state: PagingState<Int, DaybookEntry>): Int? =
        state.anchorPosition
}
