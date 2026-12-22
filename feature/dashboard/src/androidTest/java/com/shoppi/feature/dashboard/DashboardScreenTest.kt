package com.shoppi.feature.dashboard

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.catalog.CategorySeeder
import com.shoppi.data.catalog.CompanyPresetRepository
import com.shoppi.data.catalog.CustomPresetRepository
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.clock.Clock
import com.shoppi.data.clock.WallClock
import com.shoppi.data.dashboard.DefaultDashboardRepository
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.notification.DefaultNotificationRepository
import com.shoppi.data.settings.PresetPreferencesRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.analytics.AnomalyAlert
import com.shoppi.model.analytics.AnomalySeverity
import com.shoppi.model.analytics.AnomalyType
import com.shoppi.model.analytics.ConfidenceLevel
import com.shoppi.model.analytics.ReorderAnalysis
import com.shoppi.model.auth.Role
import com.shoppi.model.catalog.StockStatusFilter
import com.shoppi.model.preset.PresetDefinition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
 * DashboardHost device test (M18 Task 4): real repositories over a
 * per-test encrypted database (PurchaseOrdersNavHostTest precedent).
 *
 * Seeded fixture (hand-computed expectations):
 * - Items: In Stock Item (50 > reorder 10, supplier-1, television),
 *   Low Item (5 <= 10, no supplier), Out Item (0, supplier-1),
 *   Negative Item (-1, total only), Untracked Service (0, untracked,
 *   excluded everywhere). Metrics: total 4, in 1, low 1, out 1 (25%).
 * - POs: PO/1 submitted expected yesterday (overdue), PO/2 submitted
 *   expected tomorrow, PO/3 received (ignored). Pending 2, overdue 1;
 *   alert badge = out 1 + low 1 + overdue 1 = 3.
 * - Movements: 6 rows newest-first; only 5 display, "View all" shows.
 * - Presets: television/radio (system) + custom_my (custom) enabled;
 *   item counts television 1, others 0 -> chip order as seeded below.
 *
 * The fixed clock reads local noon, so the greeting is deterministically
 * "Good afternoon, Aarav.".
 */
@RunWith(AndroidJUnit4::class)
class DashboardScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var db: ShoppiDatabase
    private lateinit var dashboardRepository: DefaultDashboardRepository
    private lateinit var notificationRepository: DefaultNotificationRepository
    private lateinit var customPresetRepository: CustomPresetRepository
    private lateinit var presetResolver: PresetResolver
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var dataStoreFile: File
    private lateinit var testContext: Context
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager

    private val today: LocalDate = LocalDate.now()
    private val yesterday: LocalDate = today.minusDays(1)
    private val tomorrow: LocalDate = today.plusDays(1)

    private val fixedClock = object : Clock {
        override fun nowMillis(): Long = noonMillis(today)
    }

    private val metricTaps = mutableListOf<StockStatusFilter?>()
    private val itemTaps = mutableListOf<String>()
    private val poTargets = mutableListOf<DashboardRestockTarget>()
    private val logReceiptTaps = mutableListOf<String>()
    private val quickAddTaps = mutableListOf<String?>()
    private var purchaseOrdersOpened = 0
    private var daybookOpened = 0

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        testContext = context
        val suffix = System.nanoTime()
        databaseName = "shoppi_dashboard_test_" + suffix + ".db"
        dataStoreFile = File(context.cacheDir, "dashboard-test-" + suffix + ".preferences_pb")
        dataStoreScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val dataStore = PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        val txProvider = AppDatabaseProvider(context, keyManager, databaseName)
        db = runBlocking { txProvider.database() }
        val transactionRunner = TransactionRunner(txProvider)
        val outboxWriter = OutboxWriter({ db.syncOutboxDao() }, WallClock)
        presetResolver = PresetResolver(FIXTURE_DEFINITIONS)
        val presetPreferences = PresetPreferencesRepository(db.appSettingDao(), WallClock)
        val companyPresetRepository = CompanyPresetRepository(
            transactionRunner = transactionRunner,
            companyPresetDao = db.companyPresetDao(),
            presetResolver = presetResolver,
            categorySeeder = CategorySeeder(WallClock, outboxWriter),
            loadLegacyDisabledKeys = presetPreferences::loadDisabledKeys,
            clock = WallClock,
            outboxWriter = outboxWriter,
        )
        customPresetRepository = CustomPresetRepository(
            transactionRunner = transactionRunner,
            customPresetDao = db.companyCustomPresetDao(),
            companyPresetDao = db.companyPresetDao(),
            companyPresetRepository = companyPresetRepository,
            presetResolver = presetResolver,
            clock = WallClock,
            outboxWriter = outboxWriter,
        )
        dashboardRepository = DefaultDashboardRepository(
            database = db,
            companyPresetRepository = companyPresetRepository,
            presetResolver = presetResolver,
            customPresetDao = db.companyCustomPresetDao(),
        )
        notificationRepository = DefaultNotificationRepository(db, WallClock)
        seedDashboardFixture()
    }

    @After
    fun tearDown() {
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

    private fun seedDashboardFixture() {
        runBlocking {
            db.companyDao().insert(companyEntity(id = "company-1", name = "Test Store", shopType = "electronics"))
            db.categoryDao().insert(categoryEntity(id = "cat-1", name = "General"))
            db.partyDao().insert(supplierEntity(id = "supplier-1", name = "Alpha Suppliers"))
            db.companyCustomPresetDao().insert(
                CompanyCustomPresetEntity(
                    id = "custom-row-1", companyId = "company-1", key = "custom_my",
                    label = "My Custom Preset", basePresetKey = null, fieldsJson = "[]",
                    defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Nos",
                    defaultIsStockTracked = true, hasModelNo = false, categoryId = "cat-1",
                    isActive = true, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
                ),
            )
            db.companyPresetDao().insertIgnore(
                CompanyPresetEntity(companyId = "company-1", presetKey = "television", source = "system", createdAt = 1L),
            )
            db.companyPresetDao().insertIgnore(
                CompanyPresetEntity(companyId = "company-1", presetKey = "radio", source = "system", createdAt = 1L),
            )
            db.companyPresetDao().insertIgnore(
                CompanyPresetEntity(companyId = "company-1", presetKey = "custom_my", source = "custom", createdAt = 1L),
            )
            db.stockItemDao().insert(
                stockItem(
                    id = "item-in", name = "In Stock Item", sku = "SKU-IN",
                    stockMilli = 50_000, reorderMilli = 10_000, supplierId = "supplier-1",
                    presetKey = "television", isStockTracked = true,
                ),
            )
            db.stockItemDao().insert(
                stockItem(
                    id = "item-low", name = "Low Item", sku = "SKU-LOW",
                    stockMilli = 5_000, reorderMilli = 10_000, supplierId = null,
                    presetKey = null, isStockTracked = true,
                ),
            )
            db.stockItemDao().insert(
                stockItem(
                    id = "item-out", name = "Out Item", sku = "SKU-OUT",
                    stockMilli = 0, reorderMilli = 10_000, supplierId = "supplier-1",
                    presetKey = null, isStockTracked = true,
                ),
            )
            db.stockItemDao().insert(
                stockItem(
                    id = "item-neg", name = "Negative Item", sku = "SKU-NEG",
                    stockMilli = -1_000, reorderMilli = 0, supplierId = null,
                    presetKey = null, isStockTracked = true,
                ),
            )
            db.stockItemDao().insert(
                stockItem(
                    id = "item-untracked", name = "Untracked Service", sku = "SKU-SVC",
                    stockMilli = 0, reorderMilli = 0, supplierId = null,
                    presetKey = null, isStockTracked = false,
                ),
            )
            db.purchaseOrderDao().insert(
                purchaseOrder(
                    id = "po-1", poNumber = "PO/1", status = "submitted",
                    expectedDeliveryDate = yesterday.toString(), createdAt = noonMillis(today),
                ),
            )
            db.purchaseOrderDao().insert(
                purchaseOrder(
                    id = "po-2", poNumber = "PO/2", status = "submitted",
                    expectedDeliveryDate = tomorrow.toString(), createdAt = noonMillis(yesterday),
                ),
            )
            db.purchaseOrderDao().insert(
                purchaseOrder(
                    id = "po-3", poNumber = "PO/3", status = "received",
                    expectedDeliveryDate = null, createdAt = noonMillis(yesterday),
                ),
            )
            // Six movements, newest first by created_at: the oldest
            // (Untracked Service) must fall outside the displayed five.
            val base = noonMillis(today)
            val movements = listOf(
                Triple("move-1", "item-in", "purchase"),
                Triple("move-2", "item-low", "purchase"),
                Triple("move-3", "item-out", "sale"),
                Triple("move-4", "item-in", "adjustment"),
                Triple("move-5", "item-neg", "adjustment"),
                Triple("move-6", "item-untracked", "purchase"),
            )
            movements.forEachIndexed { index, (id, itemId, type) ->
                db.stockMovementDao().insert(
                    StockMovementEntity(
                        id = id, companyId = "company-1", itemId = itemId, movementType = type,
                        quantityDeltaMilli = 5_000L, referenceType = "manual", referenceId = null,
                        referenceNo = null, notes = null, performedBy = null,
                        createdAt = base - index * 60_000L, updatedAt = base - index * 60_000L,
                        rowVersion = 1L, deletedAt = null,
                    ),
                )
            }
        }
    }

    private fun setDashboardContent(role: Role?, companyId: String = "company-1") {
        composeRule.setContent {
            ShoppiTheme {
                DashboardHost(
                    dashboardRepository = dashboardRepository,
                    notificationRepository = notificationRepository,
                    customPresetRepository = customPresetRepository,
                    presetResolver = presetResolver,
                    clock = fixedClock,
                    companyId = companyId,
                    userId = "user-1",
                    displayName = "Aarav",
                    role = role,
                    onMetricTap = { metricTaps += it },
                    onItemTap = { itemTaps += it },
                    onCreatePo = { poTargets += it },
                    onLogReceipt = { logReceiptTaps += it },
                    onOpenPurchaseOrders = { purchaseOrdersOpened++ },
                    onOpenDaybook = { daybookOpened++ },
                    onQuickAddPreset = { quickAddTaps += it },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    private fun awaitTag(tag: String) {
        scrollTo(when {
            tag.startsWith("activity") -> "activity"
            tag.startsWith("quickadd") -> "quick-add"
            else -> "attention"
        })
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun scrollTo(key: String) {
        val list = composeRule.onNodeWithTag("dashboard-list")
        val index = list.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.IndexForKey]
        list.performScrollToKey(if (key == "activity" && index(key) < 0) "attention" else key)
    }

    private fun awaitMetricTotal() {
        // Allow for cold encrypted database and debug Compose startup.
        composeRule.waitUntil(timeoutMillis = 45_000) {
            composeRule.onAllNodesWithTag("metric-total-value", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun seededDashboardRendersMetricsNeedsActivityAndQuickAdd() {
        setDashboardContent(role = Role.ADMIN)
        awaitMetricTotal()

        composeRule.onNodeWithText("Good afternoon, Aarav.").assertIsDisplayed()
        composeRule.onNodeWithTag("metric-total-value", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("4").assertIsDisplayed()
        composeRule.onNodeWithText("25% of SKUs in stock").assertIsDisplayed()
        // Needs attention: out row (Create PO for supplier item), low
        // row (Log receipt for supplier-less item), PO panel chips.
        awaitTag("needs-row-item-out")
        composeRule.onNodeWithTag("needs-row-item-out").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("0 in stock").assertIsDisplayed()
        composeRule.onNodeWithText("5 left \u00b7 reorder at 10").assertIsDisplayed()
        composeRule.onNodeWithText("2 Pending").assertIsDisplayed()
        composeRule.onNodeWithText("1 Overdue").assertIsDisplayed()
        composeRule.onNodeWithText("3 alerts").assertIsDisplayed()
        // Recent activity: five shown of six fetched, View all present.
        awaitTag("activity-row-0")
        composeRule.onNodeWithTag("activity-row-0").performScrollTo().assertIsDisplayed()
        awaitTag("activity-view-all")
        composeRule.onNodeWithText("View all").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Latest stock movements").performScrollTo().assertIsDisplayed()
        // Quick add: seeded chip order television (1 item) then radio
        // then the custom preset with its badge.
        awaitTag("quickadd-chip-television")
        composeRule.onNodeWithText("3 of 3 presets").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("quickadd-chip-television").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("quickadd-chip-custom_my").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Custom").assertIsDisplayed()
    }

    @Test
    fun metricTapsEmitStatusFiltersIncludingPlainBrowse() {
        setDashboardContent(role = Role.ADMIN)
        awaitMetricTotal()

        composeRule.onNodeWithTag("metric-in").performClick()
        composeRule.onNodeWithTag("metric-total").performClick()
        composeRule.onNodeWithTag("metric-low").performClick()
        composeRule.onNodeWithTag("metric-out").performClick()

        // Total tap emits null = plain catalog browse (the reachable
        // seeding path pinned for the T3 carry-over); buckets emit
        // their tracked-only filters.
        assertEquals(
            listOf(StockStatusFilter.IN_STOCK, null, StockStatusFilter.LOW, StockStatusFilter.OUT),
            metricTaps,
        )
    }

    @Test
    fun rowAndRestockTapsEmitItemSupplierAndQuantity() {
        setDashboardContent(role = Role.ADMIN)
        awaitMetricTotal()

        awaitTag("restock-create-item-out")
        composeRule.onNodeWithTag("restock-create-item-out").performClick()
        composeRule.onNodeWithTag("restock-log-item-low").performClick()
        composeRule.onNodeWithTag("needs-row-item-low").performClick()

        assertEquals(
            listOf(DashboardRestockTarget(itemId = "item-out", supplierId = "supplier-1", quantityMilli = 12_000)),
            poTargets,
        )
        assertEquals(listOf("item-low"), logReceiptTaps)
        assertEquals(listOf("item-low"), itemTaps)
    }

    @Test
    fun quickAddAndFooterTapsEmitPresetAndDestinations() {
        setDashboardContent(role = Role.ADMIN)
        awaitMetricTotal()

        awaitTag("quickadd-chip-television")
        composeRule.onNodeWithTag("quickadd-chip-television").performScrollTo().performClick()
        composeRule.onNodeWithTag("quickadd-all-presets").performScrollTo().performClick()
        scrollTo("activity")
        composeRule.onNodeWithTag("activity-view-daybook").performScrollTo().performClick()
        awaitTag("po-panel-manage")
        composeRule.onNodeWithTag("po-panel-manage").performScrollTo().performClick()

        assertEquals(listOf("television", null), quickAddTaps)
        assertEquals(1, daybookOpened)
        assertEquals(1, purchaseOrdersOpened)
    }

    @Test
    fun freshInstallEmptyDatabaseShowsHealthyEmptyWithoutCrash() {
        // A company-only fresh install (no items, POs, movements or
        // preset rows). Seeding on dashboard load must still land on
        // the healthy empty state instead of crashing or claiming
        // issues before data exists.
        runBlocking {
            db.companyDao().insert(companyEntity(id = "company-2", name = "Fresh Store", shopType = "electronics"))
        }
        setDashboardContent(role = Role.ADMIN, companyId = "company-2")
        awaitMetricTotal()
        composeRule.onNodeWithText("No SKUs yet").assertIsDisplayed()
        scrollTo("attention")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("All clear \u2014 inventory is healthy").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithText("All clear \u2014 inventory is healthy").assertIsDisplayed()
        scrollTo("activity")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("No recent activity").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("No recent activity").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun delayedRoleShowsLoadingThenContentWhenRoleArrives() {
        var role by mutableStateOf<Role?>(null)
        composeRule.setContent {
            ShoppiTheme {
                DashboardHost(
                    dashboardRepository = dashboardRepository,
                    notificationRepository = notificationRepository,
                    customPresetRepository = customPresetRepository,
                    presetResolver = presetResolver,
                    clock = fixedClock,
                    companyId = "company-1",
                    userId = "user-1",
                    displayName = "Aarav",
                    role = role,
                    onMetricTap = { metricTaps += it },
                    onItemTap = { itemTaps += it },
                    onCreatePo = { poTargets += it },
                    onLogReceipt = { logReceiptTaps += it },
                    onOpenPurchaseOrders = { purchaseOrdersOpened++ },
                    onOpenDaybook = { daybookOpened++ },
                    onQuickAddPreset = { quickAddTaps += it },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        composeRule.onNodeWithTag("dashboard-loading").assertIsDisplayed()
        composeRule.onAllNodesWithTag("metric-total-value", useUnmergedTree = true).fetchSemanticsNodes().let {
            assertTrue(it.isEmpty())
        }

        composeRule.runOnIdle { role = Role.ADMIN }
        awaitMetricTotal()
        composeRule.onNodeWithTag("metric-total-value", useUnmergedTree = true).assertIsDisplayed()
    }

    private fun insightAnalysis() = ReorderAnalysis(
        itemId = "item-r1", itemName = "Restock Widget", sku = "RW-1",
        currentStockMilli = 5_000, currentReorderPointMilli = 10_000,
        suggestedReorderPointMilli = 20_000, suggestedReorderQuantityMilli = 15_000,
        avgDailyConsumptionMilli = 1_000.0, daysUntilStockout = 5,
        confidence = ConfidenceLevel.HIGH, leadTimeDays = 7,
    )

    private fun insightAlert(movementId: String, itemId: String) = AnomalyAlert(
        movementId = movementId, itemId = itemId,
        type = AnomalyType.QUANTITY_SPIKE, severity = AnomalySeverity.CRITICAL,
        title = "Quantity spike: 100 units", description = "Spike description.",
        detectedAtMillis = noonMillis(today),
    )

    private fun insightState(canViewAnalytics: Boolean, withData: Boolean): DashboardUiState {
        val alert1 = insightAlert("mv-a1", "item-a1")
        val alert2 = insightAlert("mv-a2", "item-a2")
        return DashboardUiState(
            greeting = "Good afternoon, Aarav.",
            permissions = DashboardPermissions(
                canCreateItem = true, canCreatePo = false, canLogReceipt = false,
                canViewAnalytics = canViewAnalytics,
            ),
            metrics = DashboardSectionState.Loading,
            needsAttention = DashboardSectionState.Loading,
            poCounts = DashboardSectionState.Loading,
            recentActivity = DashboardSectionState.Loading,
            quickAdd = DashboardSectionState.Ready(
                QuickAddUiData(
                    chips = listOf(QuickAddChipUi(key = "television", label = "Television", isCustom = false)),
                    enabledTotal = 1,
                ),
            ),
            reorderSuggestions = DashboardSectionState.Ready(
                if (withData) {
                    ReorderSectionData(totalVisible = 1, top = listOf(insightAnalysis()))
                } else {
                    ReorderSectionData(totalVisible = 0, top = emptyList())
                },
            ),
            anomalies = DashboardSectionState.Ready(
                if (withData) {
                    AnomalySectionData(
                        count = 2,
                        top = listOf(alert1 to "Spike Item", alert2 to "Other Item"),
                    )
                } else {
                    AnomalySectionData(count = 0, top = emptyList())
                },
            ),
        )
    }

    private fun setInsightScreen(
        state: DashboardUiState,
        applied: MutableList<String>,
        dismissedReorderIds: MutableList<String>,
        dismissedAlerts: MutableList<AnomalyAlert>,
        onInsightsOpened: () -> Unit,
    ) {
        composeRule.setContent {
            ShoppiTheme {
                DashboardScreen(
                    state = androidx.compose.runtime.remember { kotlinx.coroutines.flow.MutableStateFlow(state) },
                    onMetricTap = {},
                    onItemTap = { itemTaps += it },
                    onCreatePo = {},
                    onLogReceipt = {},
                    onOpenPurchaseOrders = {},
                    onOpenDaybook = {},
                    onQuickAddPreset = {},
                    onRetry = {},
                    onOpenInsights = onInsightsOpened,
                    onApplyReorder = { analysis ->
                        applied += analysis.itemId
                        true
                    },
                    onDismissReorder = { dismissedReorderIds += it.itemId },
                    onDismissAnomaly = { dismissedAlerts += it },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    @Test
    fun insightSectionsRenderAfterQuickAddAnomalyBeforeReorderAndEmitCallbacks() {
        val applied = mutableListOf<String>()
        val dismissedReorderIds = mutableListOf<String>()
        val dismissedAlerts = mutableListOf<AnomalyAlert>()
        var insightsOpened = 0
        setInsightScreen(
            state = insightState(canViewAnalytics = true, withData = true),
            applied = applied,
            dismissedReorderIds = dismissedReorderIds,
            dismissedAlerts = dismissedAlerts,
            onInsightsOpened = { insightsOpened++ },
        )

        scrollTo("anomalies")
        composeRule.onNodeWithTag("dashboard-anomaly-section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Unusual stock movements").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("2 detected").performScrollTo().assertIsDisplayed()
        scrollTo("reorder")
        composeRule.onNodeWithTag("dashboard-reorder-section").assertIsDisplayed()
        composeRule.onNodeWithText("Suggested Orders & Restock").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Suggested reorder points based on turnover and lead times.")
            .performScrollTo().assertIsDisplayed()

        // Web order pin (spec 5.4): Quick Add, then anomaly, then reorder.
        val index = composeRule.onNodeWithTag("dashboard-list").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.IndexForKey]
        assertTrue(index("quick-add") in 0 until index("anomalies"))
        assertTrue(index("anomalies") < index("reorder"))

        scrollTo("anomalies")
        composeRule.onNodeWithText("View all unusual movements").performScrollTo().performClick()
        scrollTo("reorder")
        composeRule.onNodeWithText("View all suggestions").performScrollTo().performClick()
        assertEquals(2, insightsOpened)

        // Investigate routes to the alert's item; icon dismiss emits the alert.
        scrollTo("anomalies")
        composeRule.onAllNodesWithText("Investigate")[0].performScrollTo().performClick()
        assertEquals(listOf("item-a1"), itemTaps)
        composeRule.onAllNodesWithContentDescription("Dismiss alert")[0].performScrollTo().performClick()
        assertEquals(listOf("mv-a1"), dismissedAlerts.map { it.movementId })

        // Reorder dismiss emits the analysis; Apply confirms through the dialog.
        scrollTo("reorder")
        composeRule.onNodeWithText("Dismiss").performScrollTo().performClick()
        assertEquals(listOf("item-r1"), dismissedReorderIds)
        composeRule.onNodeWithText("Apply").performScrollTo().performClick()
        composeRule.onNodeWithText("Apply reorder point for Restock Widget?").assertIsDisplayed()
        composeRule.onNodeWithText("Apply reorder point").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { applied.isNotEmpty() }
        assertEquals(listOf("item-r1"), applied)
    }

    @Test
    fun insightSectionsHiddenWhenEmpty() {
        setInsightScreen(
            state = insightState(canViewAnalytics = true, withData = false),
            applied = mutableListOf(),
            dismissedReorderIds = mutableListOf(),
            dismissedAlerts = mutableListOf(),
            onInsightsOpened = {},
        )
        scrollTo("quick-add")
        composeRule.onNodeWithTag("quickadd-chip-television").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithTag("dashboard-anomaly-section").assertCountEquals(0)
        composeRule.onAllNodesWithTag("dashboard-reorder-section").assertCountEquals(0)
        composeRule.onAllNodesWithText("Unusual stock movements").assertCountEquals(0)
        composeRule.onAllNodesWithText("Suggested Orders & Restock").assertCountEquals(0)
    }

    @Test
    fun insightSectionsHiddenWithoutAnalyticsPermission() {
        setInsightScreen(
            state = insightState(canViewAnalytics = false, withData = true),
            applied = mutableListOf(),
            dismissedReorderIds = mutableListOf(),
            dismissedAlerts = mutableListOf(),
            onInsightsOpened = {},
        )
        scrollTo("quick-add")
        composeRule.onNodeWithTag("quickadd-chip-television").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithTag("dashboard-anomaly-section").assertCountEquals(0)
        composeRule.onAllNodesWithTag("dashboard-reorder-section").assertCountEquals(0)
    }
    private fun noonMillis(date: LocalDate): Long =
        LocalDateTime.of(date.year, date.monthValue, date.dayOfMonth, 12, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun companyEntity(id: String, name: String, shopType: String?) = CompanyEntity(
        id = id, name = name, gstin = "19ABCDE1234F1Z5", phone = null, email = null,
        addressLine1 = "1 Main St", addressLine2 = null, city = "Kolkata",
        state = "West Bengal", stateCode = "19", pincode = "700001", invoicePrefix = "INV",
        bankName = null, bankAccountHolder = null, bankAccountNumber = null, bankBranch = null, bankIfsc = null,
        shopType = shopType, onboardingCompletedAt = 1L, cloudCompanyId = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )


    private fun categoryEntity(id: String, name: String) = CategoryEntity(
        id = id, companyId = "company-1", name = name, slug = "general",
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun supplierEntity(id: String, name: String) = PartyEntity(
        id = id, companyId = "company-1", name = name, nameKey = name.lowercase(),
        partyType = "supplier", parentGroup = "Sundry Creditors", balanceType = "Cr",
        phone = null, phoneNormalized = null, email = null, address = null, city = null,
        state = null, stateCode = null, gstin = null, openingBalancePaise = 0L,
        openingBalanceDate = null, openingBalanceNote = null, currentBalancePaise = 0L,
        contactPerson = null, notes = null, leadTimeDays = null, paymentTerms = null,
        minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun stockItem(
        id: String, name: String, sku: String, stockMilli: Long, reorderMilli: Long,
        supplierId: String?, presetKey: String?, isStockTracked: Boolean,
    ) = StockItemEntity(
        id = id, companyId = "company-1", sku = sku, barcode = null, barcodeKey = null,
        name = name, brand = null, modelNo = null, categoryId = "cat-1", sourceName = name,
        hsnSac = null, gstRateBp = 1800L, unit = "Nos", currentStockMilli = stockMilli,
        reorderPointMilli = reorderMilli, costPricePaise = 0L, sellingPricePaise = 0L,
        supplierId = supplierId, status = "active", isStockTracked = isStockTracked,
        attributesJson = "{}", presetKey = presetKey, modelNoNotApplicable = false,
        needsReview = false, tallyGuid = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )

    private fun purchaseOrder(
        id: String, poNumber: String, status: String, expectedDeliveryDate: String?, createdAt: Long,
    ) = PurchaseOrderEntity(
        id = id, companyId = "company-1", poNumber = poNumber, idempotencyKey = "seed-$id",
        supplierId = "supplier-1", supplierName = "Alpha Suppliers", status = status,
        expectedDeliveryDate = expectedDeliveryDate, notes = null, totalCostPaise = 10_000L,
        receivedAt = if (status == "received") createdAt else null, cancelledAt = null,
        createdAt = createdAt, updatedAt = createdAt, rowVersion = 1L, deletedAt = null,
    )

    private companion object {
        val FIXTURE_DEFINITIONS = listOf(
            presetDefinition(key = "television", label = "Television"),
            presetDefinition(key = "radio", label = "Radio"),
        )

        fun presetDefinition(key: String, label: String): PresetDefinition = PresetDefinition(
            key = key, label = label, displayNoun = label, shopType = "electronics",
            group = "home_appliances", categorySlug = key, aliases = emptyList(), keywords = emptyList(),
            fields = emptyList(), hasBrand = true, hasModelNo = false, modelNoRequired = false,
            defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Nos",
            defaultIsStockTracked = true, keyFields = emptyList(),
        )
    }
}
