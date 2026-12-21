package com.shoppi.feature.purchaseorders

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.swipeDown
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.catalog.CatalogRepository
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.clock.WallClock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.purchase.PurchaseOrderRepository
import com.shoppi.data.settings.CompanySettingsRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.PurchaseOrderReceiptEntity
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.Money
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.formatPurchaseOrderAmount
import com.shoppi.model.purchase.formatPurchaseOrderDateMillis
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.scanner.BarcodeDetector
import com.shoppi.scanner.CameraAccessProvider
import com.shoppi.scanner.CameraAccessState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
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
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * PurchaseOrdersNavHost test (M16 Task 6, spec Dv9/Dv10 list
 * portion): a seeded company with 3 POs renders list rows (PO#,
 * supplier, total) and the filtered-set stats pills; the status
 * chip narrows list + stats; the supplier dropdown lists active
 * suppliers only; the empty-company and no-filter-match states
 * split like web (`app.purchase-orders.tsx` route empties); a
 * `?po=` open request is consumed without crashing (the detail
 * sheet lands in Task 7). Repositories are real instances over a
 * per-test encrypted provider database (PurchaseOrderWriteTest
 * precedent — the repositories are concrete final classes and are
 * not faked), so the transaction runner and the read DAOs share
 * one database and the Task 7 cancel write lands in the seeded
 * rows the detail reload then reads back.
 *
 * Seeds (relative to today so the overdue rule is deterministic):
 * PO/1 submitted + expected yesterday (overdue), 2 items;
 * PO/2 received + expected tomorrow, 1 item;
 * PO/3 cancelled + no expected date, 1 item, second supplier.
 */
@RunWith(AndroidJUnit4::class)
class PurchaseOrdersNavHostTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    // M17 Task 6 scan seam (InvoiceEditorScreenTest fake precedent).
    private class FakeBarcodeDetector : BarcodeDetector {
        val flow = MutableSharedFlow<List<String>>(
            replay = 0,
            extraBufferCapacity = 8,
        )
        override val detections: Flow<List<String>> = flow

        override suspend fun detectBitmap(bitmap: Bitmap): List<String> = listOf("PHOTO-1")

        fun emit(code: String) {
            flow.tryEmit(listOf(code))
        }
    }

    private lateinit var db: ShoppiDatabase
    private lateinit var purchaseOrderRepository: PurchaseOrderRepository
    private lateinit var partyRepository: PartyRepository
    private lateinit var catalogRepository: CatalogRepository
    private lateinit var companySettingsRepository: CompanySettingsRepository
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var dataStoreFile: File
    private lateinit var testContext: Context
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager

    private val today: LocalDate = LocalDate.now()
    private val yesterday: LocalDate = today.minusDays(1)
    private val twoDaysAgo: LocalDate = today.minusDays(2)
    private val tomorrow: LocalDate = today.plusDays(1)

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        testContext = context
        val suffix = System.nanoTime()
        databaseName = "shoppi_po_navhost_test_" + suffix + ".db"
        dataStoreFile = File(
            context.cacheDir,
            "purchaseorders-navhost-test-" + suffix + ".preferences_pb",
        )
        dataStoreScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { dataStoreFile },
        )
        keyManager = DatabaseKeyManager(dataStore)
        val txProvider = AppDatabaseProvider(context, keyManager, databaseName)
        db = runBlocking { txProvider.database() }
        val transactionRunner = TransactionRunner(txProvider)
        val outboxWriter = OutboxWriter({ db.syncOutboxDao() }, WallClock)
        purchaseOrderRepository = PurchaseOrderRepository(
            transactionRunner = transactionRunner,
            purchaseOrderDao = db.purchaseOrderDao(),
            purchaseOrderItemDao = db.purchaseOrderItemDao(),
            purchaseOrderReceiptDao = db.purchaseOrderReceiptDao(),
            purchaseOrderReceiptItemDao = db.purchaseOrderReceiptItemDao(),
            partyDao = db.partyDao(),
            stockItemDao = db.stockItemDao(),
            stockMovementDao = db.stockMovementDao(),
            voucherDao = db.voucherDao(),
            outboxWriter = outboxWriter,
            clock = WallClock,
        )
        partyRepository = PartyRepository(
            transactionRunner = transactionRunner,
            partyDao = db.partyDao(),
            stockItemDao = db.stockItemDao(),
            invoiceDao = db.invoiceDao(),
            receiptAllocationDao = db.receiptAllocationDao(),
            outboxWriter = outboxWriter,
            clock = WallClock,
            softDelete = SoftDelete(WallClock),
        )
        catalogRepository = CatalogRepository(
            itemDao = db.stockItemDao(),
            categoryDao = db.categoryDao(),
            customPresetDao = db.companyCustomPresetDao(),
            presetResolver = PresetResolver(emptyList<PresetDefinition>()),
        )
        companySettingsRepository = CompanySettingsRepository(
            transactionRunner = transactionRunner,
            companyDao = db.companyDao(),
            outboxWriter = outboxWriter,
            clock = WallClock,
        )
        runBlocking {
            db.companyDao().insert(companyEntity(id = "company-1", name = "Test Store"))
            db.companyDao().insert(companyEntity(id = "company-2", name = "Empty Store"))
            db.partyDao().insert(
                supplierEntity(id = "supplier-1", name = "Alpha Suppliers", isActive = true),
            )
            db.partyDao().insert(
                supplierEntity(id = "supplier-2", name = "Beta Traders", isActive = true),
            )
            db.partyDao().insert(
                supplierEntity(
                    id = "supplier-3",
                    name = "Gamma Inactive Suppliers",
                    isActive = false,
                ),
            )
            db.purchaseOrderDao().insert(
                purchaseOrderEntity(
                    id = "po-1",
                    poNumber = "PO/1",
                    supplierId = "supplier-1",
                    supplierName = "Alpha Suppliers",
                    status = "submitted",
                    expectedDeliveryDate = yesterday.toString(),
                    totalCostPaise = 118_000L,
                    createdAt = noonMillis(today),
                    notes = "Handle with care",
                ),
            )
            db.purchaseOrderDao().insert(
                purchaseOrderEntity(
                    id = "po-2",
                    poNumber = "PO/2",
                    supplierId = "supplier-1",
                    supplierName = "Alpha Suppliers",
                    status = "received",
                    expectedDeliveryDate = tomorrow.toString(),
                    totalCostPaise = 50_000L,
                    createdAt = noonMillis(yesterday),
                    receivedAt = noonMillis(yesterday),
                ),
            )
            db.purchaseOrderDao().insert(
                purchaseOrderEntity(
                    id = "po-3",
                    poNumber = "PO/3",
                    supplierId = "supplier-2",
                    supplierName = "Beta Traders",
                    status = "cancelled",
                    expectedDeliveryDate = null,
                    totalCostPaise = 7_500L,
                    createdAt = noonMillis(twoDaysAgo),
                    cancelledAt = noonMillis(yesterday),
                ),
            )
            db.purchaseOrderItemDao().insertAll(
                listOf(
                    purchaseOrderItemEntity(
                        id = "poi-1a",
                        purchaseOrderId = "po-1",
                        itemName = "Widget A",
                        sku = "SKU-A",
                        modelNo = "Model A",
                        quantityOrderedMilli = 10_000L,
                        quantityReceivedMilli = 6_000L,
                        unitCostPaise = 5_900L,
                        lineTotalPaise = 59_000L,
                    ),
                    purchaseOrderItemEntity(
                        id = "poi-1b",
                        purchaseOrderId = "po-1",
                        itemName = "Widget B",
                        quantityOrderedMilli = 10_000L,
                        quantityReceivedMilli = 0L,
                        unitCostPaise = 5_900L,
                        lineTotalPaise = 59_000L,
                    ),
                    purchaseOrderItemEntity(
                        id = "poi-2a",
                        purchaseOrderId = "po-2",
                        itemName = "Widget C",
                    ),
                    purchaseOrderItemEntity(
                        id = "poi-3a",
                        purchaseOrderId = "po-3",
                        itemName = "Widget D",
                    ),
                ),
            )
            // PO/1 receipt 1 (Task 7): 6 x Widget A, voucher PO/1.
            db.voucherDao().insert(
                VoucherEntity(
                    id = "voucher-po1-r1",
                    companyId = "company-1",
                    voucherNumber = "PO/1",
                    voucherType = "Purchase",
                    voucherDate = today.toString(),
                    partyId = "supplier-1",
                    partyName = "Alpha Suppliers",
                    totalAmountPaise = 35_400L,
                    narration = "Purchase receipt 1 against purchase order PO/1",
                    stateName = null,
                    paymentMode = null,
                    source = "app",
                    tallyGuid = null,
                    createdAt = noonMillis(today),
                    updatedAt = noonMillis(today),
                    rowVersion = 1L,
                    deletedAt = null,
                ),
            )
            db.purchaseOrderReceiptDao().insert(
                PurchaseOrderReceiptEntity(
                    id = "por-1",
                    companyId = "company-1",
                    purchaseOrderId = "po-1",
                    receiptNumber = 1,
                    voucherId = "voucher-po1-r1",
                    idempotencyKey = "seed-receipt-1",
                    totalAmountPaise = 35_400L,
                    notes = "Delivered partially",
                    createdAt = noonMillis(today),
                    updatedAt = noonMillis(today),
                    rowVersion = 1L,
                    deletedAt = null,
                ),
            )
            db.purchaseOrderReceiptItemDao().insertAll(
                listOf(
                    PurchaseOrderReceiptItemEntity(
                        id = "pori-1",
                        companyId = "company-1",
                        receiptId = "por-1",
                        purchaseOrderItemId = "poi-1a",
                        quantityMilli = 6_000L,
                        unitCostPaise = 5_900L,
                        lineTotalPaise = 35_400L,
                        createdAt = noonMillis(today),
                        updatedAt = noonMillis(today),
                        rowVersion = 1L,
                        deletedAt = null,
                    ),
                ),
            )
        }
    }

    @After
    fun tearDown() {
        // Dispose the composition first so lifecycle-bound flows
        // (supplier observation, paging) stop querying before the
        // pool closes — closing under them surfaces as spurious
        // "connection pool has been closed" failures in the next
        // test (observed Task 7 first device run).
        try {
            composeRule.setContent { }
            composeRule.waitForIdle()
        } catch (_: Throwable) {
        }
        Thread.sleep(2_000)
        db.close()
        try {
            runBlocking { keyManager.clearForTests() }
        } catch (_: Exception) {
        }
        dataStoreScope.cancel()
        runBlocking { dataStoreScope.coroutineContext[kotlinx.coroutines.Job]?.join() }
        testContext.deleteDatabase(databaseName)
        val dbPath = testContext.getDatabasePath(databaseName).path
        File(dbPath).delete()
        File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete()
        File(dbPath + "-shm").delete()
        dataStoreFile.delete()
    }

    private fun setPurchaseOrdersContent(
        companyId: String = "company-1",
        role: Role? = Role.ADMIN,
        openRequest: PurchaseOrdersOpenRequest? = null,
        onConsumeOpenRequest: () -> Unit = {},
        createRequest: PurchaseOrderCreateRequest? = null,
        onConsumeCreateRequest: () -> Unit = {},
        canManagePurchaseOrders: Boolean = true,
        barcodeDetector: BarcodeDetector? = null,
        cameraAccessProvider: CameraAccessProvider? = null,
    ) {
        composeRule.setContent {
            ShoppiTheme {
                PurchaseOrdersNavHost(
                    purchaseOrderRepository = purchaseOrderRepository,
                    partyRepository = partyRepository,
                    catalogRepository = catalogRepository,
                    companySettingsRepository = companySettingsRepository,
                    companyId = companyId,
                    role = role,
                    openRequest = openRequest,
                    onConsumeOpenRequest = onConsumeOpenRequest,
                    createRequest = createRequest,
                    onConsumeCreateRequest = onConsumeCreateRequest,
                    canManagePurchaseOrders = canManagePurchaseOrders,
                    barcodeDetector = barcodeDetector,
                    cameraAccessProvider = cameraAccessProvider,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    /** M17 Task 6: open the create form with the scan seam injected. */
    private fun openCreateFormWithScan(fake: FakeBarcodeDetector) {
        setPurchaseOrdersContent(
            barcodeDetector = fake,
            cameraAccessProvider = CameraAccessProvider { CameraAccessState.GRANTED },
        )
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrdersNewButton").performClick()
        waitForTag("purchaseOrderFormSheet")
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

    private fun textOfTag(tag: String): String =
        composeRule.onNodeWithTag(tag)
            .fetchSemanticsNode().config.get(
                androidx.compose.ui.semantics.SemanticsProperties.Text,
            )
            .joinToString("") { it.text }

    @Test
    fun seededListRendersRowsStatsPillsAndOverdueTag() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()

        // Rows: PO#, supplier, total.
        composeRule.onNodeWithTag("purchaseOrderRow-po-1").assertExists()
        composeRule.onNodeWithTag("purchaseOrderRow-po-2").assertExists()
        composeRule.onNodeWithTag("purchaseOrderRow-po-3").assertExists()
        composeRule.onNodeWithText("PO/1").assertExists()
        // Alpha supplies both PO/1 and PO/2: exactly two row nodes.
        composeRule.onAllNodesWithText("Alpha Suppliers").assertCountEquals(2)
        // Row total (the same amount also appears in the Submitted
        // stats pill below, so pin it on the row node itself).
        assertTrue(
            textOfTag("purchaseOrderRow-po-1")
                .contains(Money(118_000L).formatInr()),
        )
        composeRule.onNodeWithText("2 items").assertExists()

        // Stats pills over the filtered (unfiltered here) set.
        assertEquals("3", textOfTag("purchaseOrdersStatTotal"))
        assertEquals("1", textOfTag("purchaseOrdersStatSubmitted"))
        assertEquals(
            Money(118_000L).formatInr(),
            textOfTag("purchaseOrdersStatSubmittedValue"),
        )
        assertEquals("1", textOfTag("purchaseOrdersStatReceived"))
        assertEquals(
            Money(50_000L).formatInr(),
            textOfTag("purchaseOrdersStatReceivedValue"),
        )
        assertEquals("1", textOfTag("purchaseOrdersStatCancelled"))

        // Overdue tag: submitted + expected before today only. The
        // badge sits inside the clickable card (merged semantics),
        // so its tag is only visible in the unmerged tree.
        composeRule.onNodeWithTag("purchaseOrderOverdue-po-1", useUnmergedTree = true)
            .assertExists()
        composeRule.onNodeWithText("Overdue").assertExists()
        assertTrue(
            composeRule.onAllNodesWithTag("purchaseOrderOverdue-po-2", useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty(),
        )
        // Task 8 wires the create handler: with canManage the
        // New Purchase Order button renders (list-screen gate).
        composeRule.onNodeWithTag("purchaseOrdersNewButton").assertExists()
    }

    @Test
    fun statusChipNarrowsListAndStats() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-2")
        composeRule.waitForIdle()
        assertEquals("3", textOfTag("purchaseOrdersStatTotal"))

        composeRule.onNodeWithTag("purchaseOrdersStatusSubmitted").performClick()
        waitForTagAbsent("purchaseOrderRow-po-2")
        waitForTagAbsent("purchaseOrderRow-po-3")
        composeRule.onNodeWithTag("purchaseOrderRow-po-1").assertExists()

        composeRule.waitUntil(timeoutMillis = 10_000) {
            textOfTag("purchaseOrdersStatTotal") == "1"
        }
        assertEquals("1", textOfTag("purchaseOrdersStatSubmitted"))
        assertEquals("0", textOfTag("purchaseOrdersStatReceived"))
        assertEquals("0", textOfTag("purchaseOrdersStatCancelled"))
    }

    @Test
    fun supplierDropdownListsActiveSuppliersOnly() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("purchaseOrdersSupplierDropdown").performClick()
        composeRule.waitForIdle()

        // Active options actually render: "Beta Traders" appears
        // exactly twice — the PO/3 row plus the open menu option
        // (an empty/broken dropdown would leave the count at 1,
        // so the absence assertion below cannot pass vacuously).
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("Beta Traders")
                .fetchSemanticsNodes().size == 2
        }
        composeRule.onAllNodesWithText("Beta Traders").assertCountEquals(2)

        // The inactive supplier must not appear as a menu option;
        // it appears nowhere else on screen, so absence here pins
        // the NavHost active-only filter.
        assertTrue(
            composeRule.onAllNodesWithText("Gamma Inactive Suppliers")
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun emptyCompanyShowsNoPurchaseOrdersCreated() {
        setPurchaseOrdersContent(companyId = "company-2")
        waitForText("No purchase orders created")
        composeRule.waitForIdle()

        composeRule.onNodeWithText(
            "Create your first purchase order to track inventory " +
                "procurement from your suppliers.",
        ).assertExists()
        assertEquals("0", textOfTag("purchaseOrdersStatTotal"))
    }

    @Test
    fun filteredEmptyShowsMatchFiltersStateAndClearFiltersRestores() {
        setPurchaseOrdersContent(companyId = "company-2")
        waitForText("No purchase orders created")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("purchaseOrdersStatusSubmitted").performClick()
        waitForText("No purchase orders match these filters")
        composeRule.onNodeWithText(
            "Try clearing the filters to see all purchase orders.",
        ).assertExists()

        // "Clear filters" exists twice (filter bar + empty-state
        // action); click the filter-bar button by tag.
        composeRule.onNodeWithTag("purchaseOrdersClearFilters").performClick()
        waitForText("No purchase orders created")
    }

    @Test
    fun openRequestIsConsumedWithoutCrashAndListStillRenders() {
        val consumed = mutableListOf<String>()
        setPurchaseOrdersContent(
            openRequest = PurchaseOrdersOpenRequest(poId = "po-1", nonce = 7L),
            onConsumeOpenRequest = { consumed += "consumed" },
        )
        composeRule.waitUntil(timeoutMillis = 10_000) {
            consumed.isNotEmpty()
        }
        waitForTag("purchaseOrderRow-po-1")
        composeRule.onNodeWithTag("purchaseOrdersTitle").assertExists()
        assertEquals(listOf("consumed"), consumed)
        // Task 7: the seed opens the same detail sheet a row tap
        // opens, over the still-rendered list.
        waitForTag("purchaseOrderDetailSheet")
        waitForText("Line Items (2)")
        assertTagText("purchaseOrderDetailTitle", "PO/1")
    }

    @Test
    fun openRequestSecondEmissionIsNoOp() {
        val consumed = mutableListOf<String>()
        var requestState by mutableStateOf<PurchaseOrdersOpenRequest?>(
            PurchaseOrdersOpenRequest(poId = "po-1", nonce = 21L),
        )
        composeRule.setContent {
            ShoppiTheme {
                PurchaseOrdersNavHost(
                    purchaseOrderRepository = purchaseOrderRepository,
                    partyRepository = partyRepository,
                    catalogRepository = catalogRepository,
                    companySettingsRepository = companySettingsRepository,
                    companyId = "company-1",
                    role = Role.ADMIN,
                    openRequest = requestState,
                    onConsumeOpenRequest = { consumed += "consumed" },
                    canManagePurchaseOrders = true,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        waitForTag("purchaseOrderDetailSheet")
        assertEquals(listOf("consumed"), consumed)

        // Dismiss, then re-emit the identical request: the
        // consumed-key guard makes the second emission a no-op,
        // so the sheet stays closed and nothing re-consumes.
        dismissDetailSheet()
        composeRule.runOnIdle {
            requestState = PurchaseOrdersOpenRequest(poId = "po-1", nonce = 21L)
        }
        composeRule.waitForIdle()
        assertEquals(listOf("consumed"), consumed)
        assertTrue(
            composeRule.onAllNodesWithTag("purchaseOrderDetailSheet")
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun openRequestNotConsumedWhileRoleNullAndConsumedExactlyOnceAfterRoleArrives() {
        // Fix round 1 pin (review Important 1): the consumed-key
        // slot and its effect are hoisted above the null-role
        // gate, so (a) the request is NOT consumed while gated,
        // (b) it IS consumed exactly once when the role arrives,
        // and (c) oscillating the role away and back does not
        // re-consume it (the slot survives the gate).
        val consumed = mutableListOf<String>()
        var roleState by mutableStateOf<Role?>(null)
        composeRule.setContent {
            ShoppiTheme {
                PurchaseOrdersNavHost(
                    purchaseOrderRepository = purchaseOrderRepository,
                    partyRepository = partyRepository,
                    catalogRepository = catalogRepository,
                    companySettingsRepository = companySettingsRepository,
                    companyId = "company-1",
                    role = roleState,
                    openRequest = PurchaseOrdersOpenRequest(poId = "po-1", nonce = 11L),
                    onConsumeOpenRequest = { consumed += "consumed" },
                    canManagePurchaseOrders = true,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        composeRule.waitForIdle()

        // Gated on the null role: no list UI, request unconsumed.
        composeRule.onNodeWithText("Loading purchase orders…").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo.Indeterminate,
            ),
        )
        assertTrue(
            composeRule.onAllNodesWithTag("purchaseOrdersTitle")
                .fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(consumed.isEmpty())

        composeRule.runOnIdle { roleState = Role.ADMIN }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            consumed.isNotEmpty()
        }
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        assertEquals(listOf("consumed"), consumed)

        // Oscillate away and back: still exactly once.
        composeRule.runOnIdle { roleState = null }
        composeRule.waitForIdle()
        composeRule.runOnIdle { roleState = Role.ADMIN }
        composeRule.waitForIdle()
        waitForTag("purchaseOrderRow-po-1")
        assertEquals(listOf("consumed"), consumed)
    }

    @Test
    fun createRequestOpensPrefilledFormExactlyOnceAndSaves() {
        seedCatalogItems(
            stockItemEntity(
                id = "item-1",
                name = "Widget A",
                sku = "SKU-A",
                supplierId = "supplier-1",
                costPaise = 5_900L,
            ),
        )
        val consumed = mutableListOf<String>()
        var createState by mutableStateOf<PurchaseOrderCreateRequest?>(
            PurchaseOrderCreateRequest(
                supplierId = "supplier-1",
                itemId = "item-1",
                quantityMilli = 12_000L,
                nonce = 41L,
            ),
        )
        composeRule.setContent {
            ShoppiTheme {
                PurchaseOrdersNavHost(
                    purchaseOrderRepository = purchaseOrderRepository,
                    partyRepository = partyRepository,
                    catalogRepository = catalogRepository,
                    companySettingsRepository = companySettingsRepository,
                    companyId = "company-1",
                    role = Role.ADMIN,
                    openRequest = null,
                    onConsumeOpenRequest = {},
                    createRequest = createState,
                    onConsumeCreateRequest = { consumed += "consumed" },
                    canManagePurchaseOrders = true,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        // Form opens prefilled: supplier selected, one line with
        // the snapshotted item at the suggested quantity (12).
        waitForTag("purchaseOrderFormSheet")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            editableTextOfTag("purchaseOrderSupplierField") == "Alpha Suppliers"
        }
        waitForTag("purchaseOrderLineName-0")
        assertTagText("purchaseOrderLineName-0", "Widget A")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            editableTextOfTag("purchaseOrderLineQty-0") == "12"
        }
        assertTagText(
            "purchaseOrderLineTotal-0",
            formatPurchaseOrderAmount(70_800L),
        )
        assertEquals(listOf("consumed"), consumed)

        // Re-emitting the identical request (same nonce) is a
        // no-op: consumed-key guard, no second line increment
        // (qty would read 24 if onAddItem ran again).
        composeRule.runOnIdle {
            createState = PurchaseOrderCreateRequest(
                supplierId = "supplier-1",
                itemId = "item-1",
                quantityMilli = 12_000L,
                nonce = 41L,
            )
        }
        composeRule.waitForIdle()
        assertEquals(listOf("consumed"), consumed)
        assertEquals("12", editableTextOfTag("purchaseOrderLineQty-0"))

        // The prefilled form saves through the unchanged flow.
        composeRule.onNodeWithTag("purchaseOrderFormSaveButton").performClick()
        waitForText("PO/4 created")
        waitForTagAbsent("purchaseOrderFormSheet")
    }

    @Test
    fun createRequestNotConsumedWhileRoleNullAndConsumedOnceAfterRoleArrives() {
        seedCatalogItems(
            stockItemEntity(
                id = "item-1",
                name = "Widget A",
                sku = "SKU-A",
                supplierId = "supplier-1",
                costPaise = 5_900L,
            ),
        )
        val consumed = mutableListOf<String>()
        var roleState by mutableStateOf<Role?>(null)
        composeRule.setContent {
            ShoppiTheme {
                PurchaseOrdersNavHost(
                    purchaseOrderRepository = purchaseOrderRepository,
                    partyRepository = partyRepository,
                    catalogRepository = catalogRepository,
                    companySettingsRepository = companySettingsRepository,
                    companyId = "company-1",
                    role = roleState,
                    openRequest = null,
                    onConsumeOpenRequest = {},
                    createRequest = PurchaseOrderCreateRequest(
                        supplierId = "supplier-1",
                        itemId = "item-1",
                        quantityMilli = 12_000L,
                        nonce = 43L,
                    ),
                    onConsumeCreateRequest = { consumed += "consumed" },
                    canManagePurchaseOrders = true,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        composeRule.waitForIdle()
        // Gated on the null role: no form, request unconsumed.
        assertTrue(
            composeRule.onAllNodesWithTag("purchaseOrderFormSheet")
                .fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(consumed.isEmpty())

        composeRule.runOnIdle { roleState = Role.ADMIN }
        waitForTag("purchaseOrderFormSheet")
        waitForTag("purchaseOrderLineName-0")
        assertEquals(listOf("consumed"), consumed)

        // Oscillate away and back: still exactly once.
        composeRule.runOnIdle { roleState = null }
        composeRule.waitForIdle()
        composeRule.runOnIdle { roleState = Role.ADMIN }
        composeRule.waitForIdle()
        assertEquals(listOf("consumed"), consumed)
    }

    @Test
    fun rowTapDoesNotCrash() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("purchaseOrderRow-po-1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrdersTitle").assertExists()
        composeRule.onNodeWithTag("purchaseOrderRow-po-1").assertExists()
    }

    @Test
    fun rowTapOpensDetailWithLinesProgressReceiptHistoryAndHeader() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-1").performClick()

        waitForTag("purchaseOrderDetailSheet")
        waitForText("Line Items (2)")
        composeRule.waitForIdle()

        // Header (web PurchaseOrderDetailSheet content).
        assertTagText("purchaseOrderDetailTitle", "PO/1")
        assertTagText("purchaseOrderDetailStatus", "Submitted")
        assertTagText("purchaseOrderDetailSupplier", "Alpha Suppliers")
        composeRule.onNodeWithTag("purchaseOrderDetailOverdue").assertExists()
        assertTagText(
            "purchaseOrderDetailCreated",
            formatPurchaseOrderDateMillis(noonMillis(today)),
        )
        composeRule.onNodeWithText("Handle with care").assertExists()
        assertTagText(
            "purchaseOrderDetailTotal",
            formatPurchaseOrderAmount(118_000L),
        )

        // Lines: Widget A is 60% received (6 of 10). The name
        // renders twice — the PO line and its receipt line below.
        composeRule.onAllNodesWithText("Widget A").assertCountEquals(2)
        assertTagText("purchaseOrderLineSubtitle-poi-1a", "SKU-A · Model A")
        assertTagText("purchaseOrderLineSubtitle-poi-1b", "\u2014")
        val progress = composeRule.onNodeWithTag("purchaseOrderLineProgress-poi-1a")
            .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0.6f, progress.current)
        assertTagText("purchaseOrderLineOrdered-poi-1a", "10")
        assertTagText("purchaseOrderLineReceived-poi-1a", "6")
        assertTagText("purchaseOrderLineRemaining-poi-1a", "4")
        assertTagText(
            "purchaseOrderLineUnitCost-poi-1a",
            formatPurchaseOrderAmount(5_900L),
        )
        assertTagText(
            "purchaseOrderLineTotal-poi-1a",
            formatPurchaseOrderAmount(59_000L),
        )

        // Receipt history: receipt 1, voucher PO/1, italic notes.
        composeRule.onNodeWithText("Receipt History (1)").assertExists()
        composeRule.onNodeWithText("Receipt #1").assertExists()
        composeRule.onNodeWithText(
            formatPurchaseOrderDateMillis(noonMillis(today)) + " \u00b7 Voucher PO/1",
        ).assertExists()
        composeRule.onNodeWithText(
            "\u00d7 6 \u00b7 " + formatPurchaseOrderAmount(35_400L),
        ).assertExists()
        composeRule.onNodeWithText("Delivered partially").assertExists()

        // Cancel (Task 7) + Receive (Task 9; PO/1 is submitted
        // and manageable) + Print (Task 12, whenever loaded):
        // no dead Edit button on this receipted PO.
        composeRule.onNodeWithTag("purchaseOrderCancelButton").assertExists()
        composeRule.onNodeWithTag("purchaseOrderReceiveButton").assertExists()
        composeRule.onNodeWithTag("purchaseOrderPrintButton").assertExists()
        composeRule.onNodeWithText("Receive").assertExists()
        composeRule.onNodeWithText("Print").assertExists()
        assertTrue(
            composeRule.onAllNodesWithText("Edit").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun printButtonOpensDocumentPreviewAndCloseReturnsToDetail() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-1").performClick()
        waitForTag("purchaseOrderPrintButton")
        composeRule.onNodeWithTag("purchaseOrderPrintButton").performClick()

        // Preview sheet over the detail: Print/Share/Save
        // actions enable once the document loads, first A4 page
        // renders.
        waitForTag("purchaseOrderPreviewPrintButton")
        waitForTag("purchaseOrderDocumentPage-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderPreviewPrintButton").assertIsEnabled()
        composeRule.onNodeWithTag("purchaseOrderPreviewShareButton").assertExists()
        composeRule.onNodeWithTag("purchaseOrderPreviewSaveButton").assertExists()

        // Close returns to the detail sheet underneath.
        composeRule.onNodeWithTag("purchaseOrderPreviewCloseButton").performClick()
        waitForTagAbsent("purchaseOrderPreviewPrintButton")
        composeRule.onNodeWithTag("purchaseOrderDetailSheet").assertExists()
        assertTagText("purchaseOrderDetailTitle", "PO/1")
    }

    /**
     * C10 process-death analogue: recreate the host while the preview
     * is open, clear the ViewModelStore (rotation would keep it;
     * process death does not), and require the saved showDocument +
     * poId to reopen the document VM. Positive markers: the preview
     * actions AND the first document page render again, with the
     * detail sheet restored underneath.
     */
    @Test
    fun poPreviewRecoveredAfterRecreation() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-1").performClick()
        waitForTag("purchaseOrderPrintButton")
        composeRule.onNodeWithTag("purchaseOrderPrintButton").performClick()
        waitForTag("purchaseOrderDocumentPage-1")
        waitForTag("purchaseOrderPreviewPrintButton")

        // Recreate + clear retained VMs = process death while the
        // preview sheet is up (InvoicesNavHostRecreationTest precedent).
        composeRule.activityRule.scenario.recreate()
        composeRule.activity.runOnUiThread {
            composeRule.activity.viewModelStore.clear()
        }
        setPurchaseOrdersContent()

        // A fresh document VM is idle; the recovery effect must
        // reopen it from the saved poId, not leave a loading sheet.
        waitForTag("purchaseOrderPreviewPrintButton")
        waitForTag("purchaseOrderDocumentPage-1")
        composeRule.onNodeWithTag("purchaseOrderDetailSheet").assertExists()
        assertTagText("purchaseOrderDetailTitle", "PO/1")
    }

    /**
     * Pull-to-refresh must refetch BOTH the paging list and the
     * summary stats. A new PO is written after the first load so a
     * paging-only refresh would leave the summary stale: require
     * the new row AND the incremented Total pill as positive markers.
     */
    @Test
    fun pullRefreshReloadsSummaryAndList() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        assertEquals("3", textOfTag("purchaseOrdersStatTotal"))

        runBlocking {
            db.purchaseOrderDao().insert(
                purchaseOrderEntity(
                    id = "po-8",
                    poNumber = "PO/8",
                    supplierId = "supplier-1",
                    supplierName = "Alpha Suppliers",
                    status = "submitted",
                    expectedDeliveryDate = tomorrow.toString(),
                    totalCostPaise = 9_000L,
                    createdAt = noonMillis(today),
                ),
            )
            db.purchaseOrderItemDao().insertAll(
                listOf(
                    purchaseOrderItemEntity(
                        id = "poi-8a",
                        purchaseOrderId = "po-8",
                        itemName = "Widget H",
                        unitCostPaise = 9_000L,
                        lineTotalPaise = 9_000L,
                    ),
                ),
            )
        }

        // M3 PullToRefreshBox is gesture-driven (no Refresh semantics
        // action in this Material3 version): a downward swipe on the
        // tagged container invokes the host refresh callback.
        composeRule.onNodeWithTag("purchaseOrdersPullRefresh")
            .performTouchInput { swipeDown(startY = 10f, endY = height - 10f) }

        waitForTag("purchaseOrderRow-po-8")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            textOfTag("purchaseOrdersStatTotal") == "4"
        }
        assertEquals("4", textOfTag("purchaseOrdersStatTotal"))
        assertEquals("2", textOfTag("purchaseOrdersStatSubmitted"))
    }

    @Test
    fun cancelWithReceiptsShowsReceivedCopyCancelsAndRefreshesList() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-1").performClick()
        waitForTag("purchaseOrderCancelButton")
        composeRule.onNodeWithTag("purchaseOrderCancelButton").performClick()

        waitForTag("purchaseOrderCancelDialog")
        composeRule.onNodeWithText("Cancel remaining on PO/1?").assertExists()
        composeRule.onNodeWithText(
            "Some stock has already been received. The remaining quantities " +
                "will be cancelled. Received stock, receipts, and vouchers " +
                "stay as they are. This cannot be undone.",
        ).assertExists()
        composeRule.onNodeWithTag("purchaseOrderCancelConfirmButton").performClick()

        // Success toast + dialog closed + detail reloaded cancelled.
        // Fix round 1 pin: the snackbar must be actually displayed
        // (non-zero/visible bounds) on this long scrolling detail,
        // not merely present in semantics (review Critical).
        waitForText("PO/1 cancelled")
        composeRule.onNodeWithTag("purchaseOrderDetailSnackbar").assertIsDisplayed()
        waitForTagAbsent("purchaseOrderCancelDialog")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            tagText("purchaseOrderDetailStatus") == "Cancelled"
        }
        runBlocking {
            val stored = db.purchaseOrderDao().getById("company-1", "po-1")
            assertEquals("cancelled", stored?.status)
            assertTrue(stored?.cancelledAt != null)
        }

        // List refreshed behind the sheet: stats now read 0
        // submitted / 2 cancelled over the same filtered set.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            textOfTag("purchaseOrdersStatSubmitted") == "0" &&
                textOfTag("purchaseOrdersStatCancelled") == "2"
        }
    }

    @Test
    fun cancelWithoutReceiptsShowsNothingReceivedCopyAndKeepOrderDismisses() {
        runBlocking {
            db.purchaseOrderDao().insert(
                purchaseOrderEntity(
                    id = "po-4",
                    poNumber = "PO/4",
                    supplierId = "supplier-2",
                    supplierName = "Beta Traders",
                    status = "submitted",
                    expectedDeliveryDate = tomorrow.toString(),
                    totalCostPaise = 7_500L,
                    createdAt = noonMillis(today),
                ),
            )
            db.purchaseOrderItemDao().insertAll(
                listOf(
                    purchaseOrderItemEntity(
                        id = "poi-4a",
                        purchaseOrderId = "po-4",
                        itemName = "Widget E",
                    ),
                ),
            )
        }
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-4")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-4").performClick()
        waitForTag("purchaseOrderCancelButton")
        composeRule.onNodeWithText("No receipts yet.").assertExists()
        composeRule.onNodeWithTag("purchaseOrderCancelButton").performClick()

        waitForTag("purchaseOrderCancelDialog")
        composeRule.onNodeWithText("Cancel remaining on PO/4?").assertExists()
        composeRule.onNodeWithText(
            "Nothing has been received yet. This will cancel the purchase " +
                "order and its remaining quantities. This cannot be undone.",
        ).assertExists()

        composeRule.onNodeWithTag("purchaseOrderCancelDismissButton").performClick()
        waitForTagAbsent("purchaseOrderCancelDialog")
        assertTagText("purchaseOrderDetailStatus", "Submitted")
        runBlocking {
            assertEquals(
                "submitted",
                db.purchaseOrderDao().getById("company-1", "po-4")?.status,
            )
        }
    }

    @Test
    fun cancelFailureKeepsDialogOpenAndShowsRepositoryMessage() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-1").performClick()
        waitForTag("purchaseOrderCancelButton")
        composeRule.onNodeWithTag("purchaseOrderCancelButton").performClick()
        waitForTag("purchaseOrderCancelDialog")

        // Race the loaded snapshot: the PO becomes received in the
        // store before the confirm lands, so the repository's own
        // INVALID_STATE message must surface and the dialog must
        // stay open (web await semantics: close only on success).
        runBlocking {
            val stored = db.purchaseOrderDao().getById("company-1", "po-1")!!
            db.purchaseOrderDao().update(stored.copy(status = "received"))
        }
        composeRule.onNodeWithTag("purchaseOrderCancelConfirmButton").performClick()

        waitForText("Only a submitted purchase order can be cancelled.")
        composeRule.onNodeWithTag("purchaseOrderCancelDialog").assertExists()
        // Fix round 1 pin: with the dialog (a separate top window)
        // still open, the failure must be visibly surfaced inside
        // it — a sheet-internal snackbar behind the dialog does
        // not count as user feedback.
        composeRule.onNodeWithTag("purchaseOrderCancelError").assertIsDisplayed()
        assertTagText("purchaseOrderDetailStatus", "Submitted")
    }

    @Test
    fun receivedPoShowsNoCancelActionAndReceivedTimestamp() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-2")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-2").performClick()
        waitForTag("purchaseOrderDetailSheet")
        waitForText("Line Items (1)")
        composeRule.waitForIdle()

        assertTagText("purchaseOrderDetailStatus", "Received")
        assertTrue(
            composeRule.onAllNodesWithTag("purchaseOrderCancelButton")
                .fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithText("Cancel remaining")
                .fetchSemanticsNodes().isEmpty(),
        )
        // Task 9 gate: a received PO offers no Receive either.
        assertTrue(
            composeRule.onAllNodesWithTag("purchaseOrderReceiveButton")
                .fetchSemanticsNodes().isEmpty(),
        )
        // Task 12: Print shows whenever loaded, any status.
        composeRule.onNodeWithTag("purchaseOrderPrintButton").assertExists()
        assertTagText(
            "purchaseOrderDetailReceived",
            formatPurchaseOrderDateMillis(noonMillis(yesterday)),
        )
    }

    @Test
    fun readOnlyRoleShowsNoCancelAction() {
        setPurchaseOrdersContent(canManagePurchaseOrders = false)
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-1").performClick()
        waitForTag("purchaseOrderDetailSheet")
        waitForText("Line Items (2)")
        composeRule.waitForIdle()

        assertTrue(
            composeRule.onAllNodesWithTag("purchaseOrderCancelButton")
                .fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithText("Cancel remaining")
                .fetchSemanticsNodes().isEmpty(),
        )
        // Task 9 double-gate: read-only shows no Receive on a
        // submitted PO either.
        assertTrue(
            composeRule.onAllNodesWithTag("purchaseOrderReceiveButton")
                .fetchSemanticsNodes().isEmpty(),
        )
        // Task 12: Print is not manage-gated (web parity).
        composeRule.onNodeWithTag("purchaseOrderPrintButton").assertExists()
    }

    @Test
    fun missingDetailShowsNotFoundStateWithoutCrash() {
        val consumed = mutableListOf<String>()
        setPurchaseOrdersContent(
            openRequest = PurchaseOrdersOpenRequest(poId = "po-missing", nonce = 31L),
            onConsumeOpenRequest = { consumed += "consumed" },
        )
        waitForText("Purchase order not found")
        composeRule.onNodeWithTag("purchaseOrdersTitle").assertExists()
        assertEquals(listOf("consumed"), consumed)
    }

    @Test
    fun receiptWithoutVoucherOrKnownLineUsesDashAndItemFallbacks() {
        runBlocking {
            db.purchaseOrderReceiptDao().insert(
                PurchaseOrderReceiptEntity(
                    id = "por-2",
                    companyId = "company-1",
                    purchaseOrderId = "po-1",
                    receiptNumber = 2,
                    voucherId = null,
                    idempotencyKey = "seed-receipt-2",
                    totalAmountPaise = 5_900L,
                    notes = null,
                    createdAt = noonMillis(today),
                    updatedAt = noonMillis(today),
                    rowVersion = 1L,
                    deletedAt = null,
                ),
            )
            db.purchaseOrderReceiptItemDao().insertAll(
                listOf(
                    PurchaseOrderReceiptItemEntity(
                        id = "pori-2",
                        companyId = "company-1",
                        receiptId = "por-2",
                        purchaseOrderItemId = "poi-unknown",
                        quantityMilli = 1_000L,
                        unitCostPaise = 5_900L,
                        lineTotalPaise = 5_900L,
                        createdAt = noonMillis(today),
                        updatedAt = noonMillis(today),
                        rowVersion = 1L,
                        deletedAt = null,
                    ),
                ),
            )
        }
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-1").performClick()
        waitForText("Receipt History (2)")
        composeRule.waitForIdle()

        composeRule.onNodeWithText(
            formatPurchaseOrderDateMillis(noonMillis(today)) + " \u00b7 Voucher \u2014",
        ).assertExists()
        composeRule.onNodeWithText("Item").assertExists()
    }

    // ---------- Task 8 form flows ----------

    @Test
    fun newPoCreateViaSearchTapSavesShowsToastAndListRow() {
        seedCatalogItems(
            stockItemEntity(
                id = "item-1",
                name = "Widget A",
                sku = "SKU-A",
                barcode = "111",
                supplierId = "supplier-1",
                costPaise = 5_900L,
            ),
        )
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrdersNewButton").performClick()
        waitForTag("purchaseOrderFormSheet")
        composeRule.onNodeWithTag("purchaseOrderFormTitle").assertExists()

        composeRule.onNodeWithTag("purchaseOrderSupplierField")
            .performTextInput("Alpha")
        waitForTag("purchaseOrderSupplierOption-supplier-1")
        composeRule.onNodeWithTag("purchaseOrderSupplierOption-supplier-1").performClick()

        composeRule.onNodeWithTag("purchaseOrderItemPickerField")
            .performTextInput("Widget")
        waitForTag("purchaseOrderPickerResult-item-1")
        // Fix round 1: result rows trail the item cost (web
        // PurchaseOrderItemPicker.tsx:207), like candidate rows.
        assertTrue(
            textOfTag("purchaseOrderPickerResult-item-1")
                .contains(formatPurchaseOrderAmount(5_900L)),
        )
        composeRule.onNodeWithTag("purchaseOrderPickerResult-item-1").performClick()

        waitForTag("purchaseOrderLineName-0")
        assertTagText("purchaseOrderLineName-0", "Widget A")
        assertTagText(
            "purchaseOrderLineTotal-0",
            formatPurchaseOrderAmount(5_900L),
        )

        composeRule.onNodeWithTag("purchaseOrderFormSaveButton").performClick()
        waitForText("PO/4 created")
        composeRule.onNodeWithTag("purchaseOrdersSnackbar").assertIsDisplayed()
        waitForTagAbsent("purchaseOrderFormSheet")
        // Web post-create: toast + close over the refreshed list
        // (no detail-open — PurchaseOrderFormSheet.tsx:98-106).
        composeRule.onNodeWithText("PO/4").assertExists()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            textOfTag("purchaseOrdersStatTotal") == "4"
        }
    }

    @Test
    fun comboboxInlineCreateSelectsSupplierAndToasts() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrdersNewButton").performClick()
        waitForTag("purchaseOrderFormSheet")

        composeRule.onNodeWithTag("purchaseOrderSupplierField")
            .performTextInput("Delta Supplies")
        waitForTag("purchaseOrderSupplierCreate")
        composeRule.onNodeWithText("Create 'Delta Supplies'").assertExists()
        composeRule.onNodeWithTag("purchaseOrderSupplierCreate").performClick()

        waitForText("Supplier \"Delta Supplies\" created")
        composeRule.onNodeWithTag("purchaseOrderFormSnackbar").assertIsDisplayed()
        // Fix round 1 (Minor B): creation ends the editing
        // session — query cleared (panel closed: no Create row)
        // and the field shows the selected supplier's name.
        waitForTagAbsent("purchaseOrderSupplierCreate")
        assertEquals(
            "Delta Supplies",
            editableTextOfTag("purchaseOrderSupplierField"),
        )
        runBlocking {
            val suppliers = partyRepository.observeSuppliers("company-1").first()
            assertTrue(
                suppliers.any { it.name == "Delta Supplies" && it.isActive },
            )
        }
    }

    @Test
    fun inactiveSupplierExactNameShowsHintAndSuppressesCreate() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrdersNewButton").performClick()
        waitForTag("purchaseOrderFormSheet")

        composeRule.onNodeWithTag("purchaseOrderSupplierField")
            .performTextInput("Gamma Inactive Suppliers")
        waitForTag("purchaseOrderSupplierHint")
        composeRule.onNodeWithText(
            "That supplier is inactive. Reactivate it in Suppliers, " +
                "or use a different name.",
        ).assertExists()
        assertTrue(
            composeRule.onAllNodesWithTag("purchaseOrderSupplierCreate")
                .fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithText("Create 'Gamma Inactive Suppliers'")
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun pickerEnterResolvesBarcodeAndSecondEnterIncrements() {
        seedCatalogItems(
            stockItemEntity(
                id = "item-1",
                name = "Scanner Widget",
                sku = "SKU-SCAN",
                barcode = "8901234",
                costPaise = 5_900L,
            ),
        )
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrdersNewButton").performClick()
        waitForTag("purchaseOrderFormSheet")

        composeRule.onNodeWithTag("purchaseOrderItemPickerField")
            .performTextInput("8901234")
        composeRule.onNodeWithTag("purchaseOrderItemPickerField").performImeAction()
        waitForTag("purchaseOrderLineName-0")
        assertTagText(
            "purchaseOrderLineTotal-0",
            formatPurchaseOrderAmount(5_900L),
        )

        composeRule.onNodeWithTag("purchaseOrderItemPickerField")
            .performTextInput("8901234")
        composeRule.onNodeWithTag("purchaseOrderItemPickerField").performImeAction()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            tagText("purchaseOrderLineTotal-0") ==
                formatPurchaseOrderAmount(11_800L)
        }
    }

    @Test
    fun pickerShowsWebEmptyCopyForUnknownSearch() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrdersNewButton").performClick()
        waitForTag("purchaseOrderFormSheet")

        composeRule.onNodeWithTag("purchaseOrderItemPickerField")
            .performTextInput("zzz-no-match")
        waitForTag("purchaseOrderPickerEmpty")
        assertTagText(
            "purchaseOrderPickerEmpty",
            "No items match this search.",
        )
    }

    // ---------- M17 Task 6 picker scan flows ----------

    @Test
    fun pickerScanUniqueAddsLineSecondScanIncrementsAndScannerCloses() {
        seedCatalogItems(
            stockItemEntity(
                id = "item-1",
                name = "Scanner Widget",
                sku = "SKU-SCAN",
                barcode = "8901234",
                costPaise = 5_900L,
            ),
        )
        val fake = FakeBarcodeDetector()
        openCreateFormWithScan(fake)

        composeRule.onNodeWithContentDescription("Scan item code").assertExists()
        composeRule.onNodeWithTag("poPickerScanButton").performClick()
        waitForTag("scannerPreviewPlaceholder")

        composeRule.runOnIdle { fake.emit("8901234") }
        waitForTagAbsent("scannerSheet")
        waitForTag("purchaseOrderLineName-0")
        assertTagText("purchaseOrderLineName-0", "Scanner Widget")
        assertTagText(
            "purchaseOrderLineTotal-0",
            formatPurchaseOrderAmount(5_900L),
        )

        composeRule.onNodeWithTag("poPickerScanButton").performClick()
        waitForTag("scannerPreviewPlaceholder")
        composeRule.runOnIdle { fake.emit("8901234") }
        waitForTagAbsent("scannerSheet")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            tagText("purchaseOrderLineTotal-0") ==
                formatPurchaseOrderAmount(11_800L)
        }
    }

    @Test
    fun pickerScanMultipleListsCandidatesNoLineUntilTap() {
        // Duplicate barcodes are DB-forbidden per company
        // (UNIQUE(company_id, barcode_key)), so the multi-hit
        // collides on model number instead — same Candidates
        // outcome via barcode -> model -> SKU priority.
        seedCatalogItems(
            stockItemEntity(
                id = "item-1",
                name = "Scan Alpha",
                sku = "SKU-A1",
                barcode = "1110001",
                modelNo = "MDL-SHARED",
                costPaise = 5_900L,
            ),
            stockItemEntity(
                id = "item-2",
                name = "Scan Beta",
                sku = "SKU-B2",
                barcode = "1110002",
                modelNo = "MDL-SHARED",
                costPaise = 7_400L,
            ),
        )
        val fake = FakeBarcodeDetector()
        openCreateFormWithScan(fake)

        composeRule.onNodeWithTag("poPickerScanButton").performClick()
        waitForTag("scannerPreviewPlaceholder")

        composeRule.runOnIdle { fake.emit("MDL-SHARED") }
        waitForTagAbsent("scannerSheet")
        waitForTag("purchaseOrderPickerCandidates")
        // No line until a candidate is tapped.
        assertTrue(
            composeRule.onAllNodesWithTag("purchaseOrderLineName-0")
                .fetchSemanticsNodes().isEmpty(),
        )

        composeRule.onNodeWithTag("purchaseOrderPickerCandidate-item-2").performClick()
        waitForTag("purchaseOrderLineName-0")
        assertTagText("purchaseOrderLineName-0", "Scan Beta")
        assertTagText(
            "purchaseOrderLineTotal-0",
            formatPurchaseOrderAmount(7_400L),
        )
    }

    @Test
    fun pickerScanUnknownShowsMessageNoLineSheetClosedClearsOnQueryChange() {
        seedCatalogItems(
            stockItemEntity(
                id = "item-1",
                name = "Scanner Widget",
                sku = "SKU-SCAN",
                barcode = "111",
                costPaise = 5_900L,
            ),
        )
        val fake = FakeBarcodeDetector()
        openCreateFormWithScan(fake)

        composeRule.onNodeWithTag("poPickerScanButton").performClick()
        waitForTag("scannerPreviewPlaceholder")

        composeRule.runOnIdle { fake.emit("UNKNOWN9") }
        waitForTagAbsent("scannerSheet")
        waitForTag("poPickerScanMessage")
        assertTagText(
            "poPickerScanMessage",
            "No item found for code \"UNKNOWN9\".",
        )
        assertTrue(
            composeRule.onAllNodesWithTag("purchaseOrderLineName-0")
                .fetchSemanticsNodes().isEmpty(),
        )

        // Cleared on query change.
        composeRule.onNodeWithTag("purchaseOrderItemPickerField")
            .performTextInput("x")
        waitForTagAbsent("poPickerScanMessage")
    }

    @Test
    fun lowStockAddInsertsSuggestedQuantityAndMarksInPo() {
        seedCatalogItems(
            stockItemEntity(
                id = "item-low",
                name = "Low Widget",
                sku = "SKU-LOW",
                supplierId = "supplier-1",
                stockMilli = 0L,
                reorderMilli = 5_000L,
                costPaise = 5_900L,
            ),
        )
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrdersNewButton").performClick()
        waitForTag("purchaseOrderFormSheet")

        composeRule.onNodeWithTag("purchaseOrderSupplierField")
            .performTextInput("Alpha")
        waitForTag("purchaseOrderSupplierOption-supplier-1")
        composeRule.onNodeWithTag("purchaseOrderSupplierOption-supplier-1").performClick()

        waitForTag("purchaseOrderLowStockAdd-item-low")
        assertTagText(
            "purchaseOrderLowStockStock-item-low",
            "Stock: 0 / Reorder: 5",
        )
        // The block sits high in the sheet and is already
        // displayed after the supplier pick (performScrollToNode
        // is for off-screen nodes; the first device run showed
        // the button in-viewport).
        composeRule.onNodeWithTag("purchaseOrderLowStockAdd-item-low")
            .assertIsDisplayed()
            .performClick()

        waitForTag("purchaseOrderLineName-0")
        // Suggested qty: ceil((5 - 0) x 1.2) = 6 units x Rs.59.00.
        assertTagText(
            "purchaseOrderLineTotal-0",
            formatPurchaseOrderAmount(35_400L),
        )
        waitForTag("purchaseOrderLowStockInPo-item-low")
    }

    @Test
    fun submitValidationShowsInlineErrorsInOrder() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrdersNewButton").performClick()
        waitForTag("purchaseOrderFormSheet")

        composeRule.onNodeWithTag("purchaseOrderFormSaveButton").performClick()
        waitForTag("purchaseOrderFormError")
        assertTagText("purchaseOrderFormError", "Select a supplier.")
        composeRule.onNodeWithTag("purchaseOrderFormSnackbar").assertIsDisplayed()
        waitForText("Select a supplier.")

        composeRule.onNodeWithTag("purchaseOrderSupplierField")
            .performTextInput("Alpha")
        waitForTag("purchaseOrderSupplierOption-supplier-1")
        composeRule.onNodeWithTag("purchaseOrderSupplierOption-supplier-1").performClick()

        composeRule.onNodeWithTag("purchaseOrderFormSaveButton").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            tagText("purchaseOrderFormError") == "Add at least one item."
        }
    }

    @Test
    fun editFromDetailUpdatesQuantityAndTotals() {
        seedCatalogItems(
            stockItemEntity(
                id = "item-1",
                name = "Widget E",
                sku = "SKU-E",
                supplierId = "supplier-1",
                costPaise = 10_000L,
            ),
        )
        seedEditablePo()
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-5")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-5").performClick()
        waitForTag("purchaseOrderEditButton")
        composeRule.onNodeWithTag("purchaseOrderEditButton").performClick()

        waitForTag("purchaseOrderFormSheet")
        waitForText("Edit PO/5")
        assertTagText(
            "purchaseOrderLineTotal-0",
            formatPurchaseOrderAmount(20_000L),
        )
        composeRule.onNodeWithTag("purchaseOrderLineQty-0")
            .performTextReplacement("3")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            tagText("purchaseOrderLineTotal-0") ==
                formatPurchaseOrderAmount(30_000L)
        }

        composeRule.onNodeWithTag("purchaseOrderFormSaveButton").performClick()
        waitForText("PO/5 updated")
        composeRule.onNodeWithTag("purchaseOrdersSnackbar").assertIsDisplayed()
        waitForTagAbsent("purchaseOrderFormSheet")
        runBlocking {
            val storedLine = db.purchaseOrderItemDao().getById("company-1", "poi-5")
            assertEquals(3_000L, storedLine?.quantityOrderedMilli)
            assertEquals(
                30_000L,
                db.purchaseOrderDao().getById("company-1", "po-5")?.totalCostPaise,
            )
        }
        assertTrue(
            textOfTag("purchaseOrderRow-po-5")
                .contains(formatPurchaseOrderAmount(30_000L)),
        )
    }

    @Test
    fun editHiddenForReceiptedPoAndReadOnlyRole() {
        seedEditablePo()
        // One content installation with a mutable manage flag
        // (setContent cannot run twice in one test): flip it
        // between the receipted-PO and read-only segments.
        var manageState by mutableStateOf(true)
        composeRule.setContent {
            ShoppiTheme {
                PurchaseOrdersNavHost(
                    purchaseOrderRepository = purchaseOrderRepository,
                    partyRepository = partyRepository,
                    catalogRepository = catalogRepository,
                    companySettingsRepository = companySettingsRepository,
                    companyId = "company-1",
                    role = Role.ADMIN,
                    openRequest = null,
                    onConsumeOpenRequest = {},
                    canManagePurchaseOrders = manageState,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-1").performClick()
        waitForTag("purchaseOrderDetailSheet")
        waitForText("Line Items (2)")
        // PO/1 has a receipt: the edit gate hides the button.
        assertTrue(
            composeRule.onAllNodesWithTag("purchaseOrderEditButton")
                .fetchSemanticsNodes().isEmpty(),
        )
        dismissDetailSheet()

        // Read-only role: even a submitted, receipt-free PO shows
        // no Edit.
        composeRule.runOnIdle { manageState = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-5").performClick()
        waitForTag("purchaseOrderDetailSheet")
        waitForText("Line Items (1)")
        assertTrue(
            composeRule.onAllNodesWithTag("purchaseOrderEditButton")
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    // ---------- Task 9 receive flows ----------

    @Test
    fun receiveSheetDefaultsToRemainingAndZeroRemainingLineDisabled() {
        seedReceivePo()
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-6")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-6").performClick()
        waitForTag("purchaseOrderReceiveButton")
        composeRule.onNodeWithTag("purchaseOrderReceiveButton").performClick()

        waitForTag("purchaseOrderReceiveSheet")
        assertTagText("purchaseOrderReceiveTitle", "Receive shipment \u2014 PO/6")
        composeRule.onNodeWithText(
            "Enter how much of each remaining quantity you are receiving.",
        ).assertExists()
        assertTagText("purchaseOrderReceiveSupplier", "Alpha Suppliers")
        // Notes field renders empty (placeholder copy is in the
        // sheet); the partial-receive test inputs into it.
        assertEquals("", editableTextOfTag("purchaseOrderReceiveNotesField"))
        composeRule.onNodeWithText("Confirm receipt").assertExists()

        // Defaults are each line's remaining (web defaultQuantities).
        assertEquals("0", editableTextOfTag("purchaseOrderReceiveQty-poi-6a"))
        assertEquals("5", editableTextOfTag("purchaseOrderReceiveQty-poi-6b"))
        // Zero-remaining line is disabled; the other is editable.
        composeRule.onNodeWithTag("purchaseOrderReceiveQty-poi-6a").assertIsNotEnabled()
        composeRule.onNodeWithTag("purchaseOrderReceiveQty-poi-6b").assertIsEnabled()
        composeRule.onNodeWithText(
            "Ordered 8 \u00b7 Already received 3 \u00b7 Remaining 5",
        ).assertExists()
        assertTagText(
            "purchaseOrderReceiveUnitCost-poi-6b",
            formatPurchaseOrderAmount(1_000L),
        )
        // Live receiving total: 5 x Rs.10.00.
        assertTagText(
            "purchaseOrderReceiveTotal",
            formatPurchaseOrderAmount(5_000L),
        )
    }

    @Test
    fun receiveOverRemainingShowsInlineErrorAndDisablesConfirm() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-1").performClick()
        waitForTag("purchaseOrderReceiveButton")
        composeRule.onNodeWithTag("purchaseOrderReceiveButton").performClick()
        waitForTag("purchaseOrderReceiveSheet")

        // PO/1 line poi-1b: remaining 10, typing 11 exceeds it.
        composeRule.onNodeWithTag("purchaseOrderReceiveQty-poi-1b")
            .performTextReplacement("11")
        waitForTag("purchaseOrderReceiveError")
        assertTagText(
            "purchaseOrderReceiveError",
            "Quantity cannot exceed the remaining amount.",
        )
        composeRule.onNodeWithTag("purchaseOrderReceiveConfirmButton")
            .assertIsNotEnabled()
    }

    @Test
    fun partialReceiveSendsOnlyPositiveLinesToastsAndReloadsDetail() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-1").performClick()
        waitForTag("purchaseOrderReceiveButton")
        composeRule.onNodeWithTag("purchaseOrderReceiveButton").performClick()
        waitForTag("purchaseOrderReceiveSheet")

        // Receive 2 of Widget A (remaining 4), 0 of Widget B.
        composeRule.onNodeWithTag("purchaseOrderReceiveQty-poi-1a")
            .performTextReplacement("2")
        composeRule.onNodeWithTag("purchaseOrderReceiveQty-poi-1b")
            .performTextReplacement("0")
        composeRule.onNodeWithTag("purchaseOrderReceiveNotesField")
            .performTextInput("Part shipment")
        composeRule.onNodeWithTag("purchaseOrderReceiveConfirmButton").performClick()

        waitForText("PO/1 partially received \u2014 receipt 2, voucher PO/1/R2")
        composeRule.onNodeWithTag("purchaseOrderDetailSnackbar").assertIsDisplayed()
        waitForTagAbsent("purchaseOrderReceiveSheet")

        // Detail reloads with the new quantities + receipt entry.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            tagText("purchaseOrderLineReceived-poi-1a") == "8"
        }
        assertTagText("purchaseOrderLineRemaining-poi-1a", "2")
        assertTagText("purchaseOrderLineReceived-poi-1b", "0")
        composeRule.onNodeWithText("Receipt History (2)").assertExists()
        composeRule.onNodeWithText("Receipt #2").assertExists()
        composeRule.onNodeWithText("Part shipment").assertExists()

        runBlocking {
            assertEquals(
                8_000L,
                db.purchaseOrderItemDao().getById("company-1", "poi-1a")?.quantityReceivedMilli,
            )
            assertEquals(
                0L,
                db.purchaseOrderItemDao().getById("company-1", "poi-1b")?.quantityReceivedMilli,
            )
            val receipts = db.purchaseOrderReceiptDao().listByPo("company-1", "po-1")
            assertEquals(2, receipts.size)
            val lines = db.purchaseOrderReceiptItemDao()
                .listByReceipt("company-1", receipts.first().id)
            // Only the positive line was sent.
            assertEquals(1, lines.size)
            assertEquals("poi-1a", lines[0].purchaseOrderItemId)
            assertEquals(2_000L, lines[0].quantityMilli)
        }
    }

    @Test
    fun completeReceiveShowsReceivedToastAndReceiveActionDisappears() {
        runBlocking {
            db.purchaseOrderDao().insert(
                purchaseOrderEntity(
                    id = "po-7",
                    poNumber = "PO/7",
                    supplierId = "supplier-1",
                    supplierName = "Alpha Suppliers",
                    status = "submitted",
                    expectedDeliveryDate = tomorrow.toString(),
                    totalCostPaise = 2_000L,
                    createdAt = noonMillis(today),
                ),
            )
            db.purchaseOrderItemDao().insertAll(
                listOf(
                    purchaseOrderItemEntity(
                        id = "poi-7a",
                        purchaseOrderId = "po-7",
                        itemName = "Widget G",
                        quantityOrderedMilli = 2_000L,
                        quantityReceivedMilli = 0L,
                        unitCostPaise = 1_000L,
                        lineTotalPaise = 2_000L,
                    ),
                ),
            )
        }
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-7")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-7").performClick()
        waitForTag("purchaseOrderReceiveButton")
        composeRule.onNodeWithTag("purchaseOrderReceiveButton").performClick()
        waitForTag("purchaseOrderReceiveSheet")
        // Default quantity is the full remaining 2.
        assertEquals("2", editableTextOfTag("purchaseOrderReceiveQty-poi-7a"))
        composeRule.onNodeWithTag("purchaseOrderReceiveConfirmButton").performClick()

        waitForText("PO/7 received \u2014 receipt 1, voucher PO/7")
        composeRule.onNodeWithTag("purchaseOrderDetailSnackbar").assertIsDisplayed()
        waitForTagAbsent("purchaseOrderReceiveSheet")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            tagText("purchaseOrderDetailStatus") == "Received"
        }
        assertTrue(
            composeRule.onAllNodesWithTag("purchaseOrderReceiveButton")
                .fetchSemanticsNodes().isEmpty(),
        )
        runBlocking {
            assertEquals(
                "received",
                db.purchaseOrderDao().getById("company-1", "po-7")?.status,
            )
        }
    }

    @Test
    fun receiveFailureKeepsSheetOpenWithErrorAndToastThenRetrySucceeds() {
        setPurchaseOrdersContent()
        waitForTag("purchaseOrderRow-po-1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("purchaseOrderRow-po-1").performClick()
        waitForTag("purchaseOrderReceiveButton")
        composeRule.onNodeWithTag("purchaseOrderReceiveButton").performClick()
        waitForTag("purchaseOrderReceiveSheet")

        // Race the loaded snapshot (cancelFailure precedent): the
        // PO becomes received in the store before the confirm
        // lands, so the repository message must surface IN the
        // sheet (error text + toast) and the sheet must stay open.
        runBlocking {
            val stored = db.purchaseOrderDao().getById("company-1", "po-1")!!
            db.purchaseOrderDao().update(stored.copy(status = "received"))
        }
        composeRule.onNodeWithTag("purchaseOrderReceiveConfirmButton").performClick()

        waitForTag("purchaseOrderReceiveError")
        assertTagText(
            "purchaseOrderReceiveError",
            "Only a submitted purchase order can be received.",
        )
        composeRule.onNodeWithTag("purchaseOrderReceiveError").assertIsDisplayed()
        composeRule.onNodeWithTag("purchaseOrderReceiveSnackbar").assertIsDisplayed()
        composeRule.onNodeWithTag("purchaseOrderReceiveSheet").assertExists()

        // Restore the submitted state and retry from the same
        // sheet: the retained idempotency key makes this the
        // first successful application (one new receipt only).
        runBlocking {
            val stored = db.purchaseOrderDao().getById("company-1", "po-1")!!
            db.purchaseOrderDao().update(stored.copy(status = "submitted"))
        }
        composeRule.onNodeWithTag("purchaseOrderReceiveQty-poi-1b")
            .performTextReplacement("0")
        composeRule.onNodeWithTag("purchaseOrderReceiveConfirmButton").performClick()

        waitForText("PO/1 partially received \u2014 receipt 2, voucher PO/1/R2")
        waitForTagAbsent("purchaseOrderReceiveSheet")
        runBlocking {
            assertEquals(
                2,
                db.purchaseOrderReceiptDao().listByPo("company-1", "po-1").size,
            )
            assertEquals(
                10_000L,
                db.purchaseOrderItemDao().getById("company-1", "poi-1a")?.quantityReceivedMilli,
            )
        }
    }

    /**
     * Submitted PO/6: one fully-received line (remaining 0) and
     * one partial (ordered 8, received 3) at Rs.10.00/unit.
     */
    private fun seedReceivePo() {
        runBlocking {
            db.purchaseOrderDao().insert(
                purchaseOrderEntity(
                    id = "po-6",
                    poNumber = "PO/6",
                    supplierId = "supplier-1",
                    supplierName = "Alpha Suppliers",
                    status = "submitted",
                    expectedDeliveryDate = tomorrow.toString(),
                    totalCostPaise = 13_000L,
                    createdAt = noonMillis(today),
                ),
            )
            db.purchaseOrderItemDao().insertAll(
                listOf(
                    purchaseOrderItemEntity(
                        id = "poi-6a",
                        purchaseOrderId = "po-6",
                        itemName = "Widget F1",
                        quantityOrderedMilli = 5_000L,
                        quantityReceivedMilli = 5_000L,
                        unitCostPaise = 1_000L,
                        lineTotalPaise = 5_000L,
                    ),
                    purchaseOrderItemEntity(
                        id = "poi-6b",
                        purchaseOrderId = "po-6",
                        itemName = "Widget F2",
                        quantityOrderedMilli = 8_000L,
                        quantityReceivedMilli = 3_000L,
                        unitCostPaise = 1_000L,
                        lineTotalPaise = 8_000L,
                    ),
                ),
            )
        }
    }

    /** Submitted, receipt-free PO/5: 2 x Widget E at Rs.100.00. */
    private fun seedEditablePo() {
        runBlocking {
            db.purchaseOrderDao().insert(
                purchaseOrderEntity(
                    id = "po-5",
                    poNumber = "PO/5",
                    supplierId = "supplier-1",
                    supplierName = "Alpha Suppliers",
                    status = "submitted",
                    expectedDeliveryDate = tomorrow.toString(),
                    totalCostPaise = 20_000L,
                    createdAt = noonMillis(today),
                ),
            )
            db.purchaseOrderItemDao().insertAll(
                listOf(
                    purchaseOrderItemEntity(
                        id = "poi-5",
                        purchaseOrderId = "po-5",
                        itemId = "item-1",
                        itemName = "Widget E",
                        sku = "SKU-E",
                        quantityOrderedMilli = 2_000L,
                        unitCostPaise = 10_000L,
                        lineTotalPaise = 20_000L,
                    ),
                ),
            )
        }
    }

    private fun seedCatalogItems(vararg items: StockItemEntity) {
        runBlocking {
            if (db.categoryDao().getById("category-1") == null) {
                db.categoryDao().insert(
                    CategoryEntity(
                        id = "category-1",
                        companyId = "company-1",
                        name = "General",
                        slug = "general",
                        createdAt = 1L,
                        updatedAt = 1L,
                        rowVersion = 1L,
                        deletedAt = null,
                    ),
                )
            }
            items.forEach { db.stockItemDao().insert(it) }
        }
    }

    private fun stockItemEntity(
        id: String,
        name: String,
        sku: String,
        barcode: String? = null,
        modelNo: String? = null,
        supplierId: String? = null,
        stockMilli: Long = 10_000L,
        reorderMilli: Long = 0L,
        costPaise: Long = 5_900L,
    ) = StockItemEntity(
        id = id,
        companyId = "company-1",
        sku = sku,
        barcode = barcode,
        barcodeKey = barcode?.trim()?.lowercase(),
        name = name,
        brand = null,
        modelNo = modelNo,
        categoryId = "category-1",
        sourceName = name,
        hsnSac = null,
        gstRateBp = 1_800L,
        unit = "Nos",
        currentStockMilli = stockMilli,
        reorderPointMilli = reorderMilli,
        costPricePaise = costPaise,
        sellingPricePaise = 0L,
        supplierId = supplierId,
        status = "active",
        isStockTracked = true,
        attributesJson = "{}",
        presetKey = null,
        modelNoNotApplicable = false,
        needsReview = false,
        tallyGuid = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    /**
     * Concatenated semantics text at/under [tag] (unmerged tree):
     * tags on wrapper surfaces (badges) carry their text on child
     * nodes, tags on plain Text nodes carry it directly.
     */
    private fun tagText(tag: String): String {
        val root = composeRule.onNodeWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNode()
        val builder = StringBuilder()
        fun collect(node: androidx.compose.ui.semantics.SemanticsNode) {
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }
                .forEach { builder.append(it.text) }
            node.children.forEach(::collect)
        }
        collect(root)
        return builder.toString()
    }

    private fun assertTagText(tag: String, expected: String) {
        assertEquals(expected, tagText(tag))
    }

    /**
     * Editable text at/under [tag] (unmerged tree): the first
     * `EditableText` semantics value in the subtree (text-field
     * tag hosts carry it on the inner field node).
     */
    private fun editableTextOfTag(tag: String): String {
        val root = composeRule.onNodeWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNode()
        var found: String? = null
        fun collect(node: androidx.compose.ui.semantics.SemanticsNode) {
            if (found == null &&
                node.config.contains(SemanticsProperties.EditableText)
            ) {
                found = node.config[SemanticsProperties.EditableText].text
            }
            node.children.forEach(::collect)
        }
        collect(root)
        return found.orEmpty()
    }

    private fun dismissDetailSheet() {
        // Explicit close affordance (back-press dismisses the
        // host activity on the compact bottom-sheet form).
        composeRule.onNodeWithTag("purchaseOrderDetailCloseButton").performClick()
        composeRule.waitForIdle()
    }

    private fun noonMillis(date: LocalDate): Long =
        LocalDateTime.of(date.year, date.monthValue, date.dayOfMonth, 12, 0)
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

    private fun purchaseOrderEntity(
        id: String,
        poNumber: String,
        supplierId: String,
        supplierName: String,
        status: String,
        expectedDeliveryDate: String?,
        totalCostPaise: Long,
        createdAt: Long,
        notes: String? = null,
        receivedAt: Long? = null,
        cancelledAt: Long? = null,
    ) = PurchaseOrderEntity(
        id = id,
        companyId = "company-1",
        poNumber = poNumber,
        idempotencyKey = "seed-$id",
        supplierId = supplierId,
        supplierName = supplierName,
        status = status,
        expectedDeliveryDate = expectedDeliveryDate,
        notes = notes,
        totalCostPaise = totalCostPaise,
        receivedAt = receivedAt,
        cancelledAt = cancelledAt,
        createdAt = createdAt,
        updatedAt = createdAt,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun purchaseOrderItemEntity(
        id: String,
        purchaseOrderId: String,
        itemName: String,
        sku: String? = null,
        modelNo: String? = null,
        itemId: String? = null,
        quantityOrderedMilli: Long = 1_000L,
        quantityReceivedMilli: Long = 0L,
        unitCostPaise: Long = 0L,
        lineTotalPaise: Long = 0L,
    ) = PurchaseOrderItemEntity(
        id = id,
        companyId = "company-1",
        purchaseOrderId = purchaseOrderId,
        itemId = itemId,
        itemName = itemName,
        sku = sku,
        modelNo = modelNo,
        quantityOrderedMilli = quantityOrderedMilli,
        quantityReceivedMilli = quantityReceivedMilli,
        unitCostPaise = unitCostPaise,
        lineTotalPaise = lineTotalPaise,
        removedAt = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun supplierEntity(
        id: String,
        name: String,
        isActive: Boolean,
    ) = PartyEntity(
        id = id,
        companyId = "company-1",
        name = name,
        nameKey = name.lowercase(),
        partyType = "supplier",
        parentGroup = "Sundry Creditors",
        balanceType = "Cr",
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
        isActive = isActive,
        tallyGuid = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun companyEntity(id: String, name: String) = CompanyEntity(
        id = id,
        name = name,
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
}
