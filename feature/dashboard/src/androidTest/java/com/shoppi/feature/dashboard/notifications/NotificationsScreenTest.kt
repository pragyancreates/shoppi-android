package com.shoppi.feature.dashboard.notifications

import android.content.Context
import androidx.paging.testing.asSnapshot
import com.shoppi.data.notification.NotificationTab as DataTab
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.clock.Clock
import com.shoppi.data.clock.WallClock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.notification.DefaultNotificationRepository
import com.shoppi.data.notification.NotificationRepository
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.NotificationEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.dashboard.NotificationReferenceType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * NotificationsHost device test (M18 Task 6): real repository over a
 * per-test encrypted database (DashboardScreenTest precedent).
 * Seeded rows (fixed clock 2026-01-15 noon): low_stock unread (-5m,
 * item-1), zero_stock read (-2h, item-2), po_reminder unread (-1d,
 * po-2), po_overdue unread (-3d, po-9), system unread (-30s). No
 * stock items / POs exist, so the VM's init generateAlerts adds
 * nothing and the seeded rows are the whole list.
 */
@RunWith(AndroidJUnit4::class)
class NotificationsScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var db: ShoppiDatabase
    private lateinit var repository: DefaultNotificationRepository
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var dataStoreFile: File
    private lateinit var testContext: Context
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager

    private val fixedClock = object : Clock {
        override fun nowMillis(): Long = NOW
    }

    private val navigations = mutableListOf<Pair<NotificationReferenceType, String?>>()

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        testContext = context
        val suffix = System.nanoTime()
        databaseName = "shoppi_notifications_test_" + suffix + ".db"
        dataStoreFile = File(context.cacheDir, "notifications-test-" + suffix + ".preferences_pb")
        dataStoreScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val dataStore = PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        val txProvider = AppDatabaseProvider(context, keyManager, databaseName)
        db = runBlocking { txProvider.database() }
        repository = DefaultNotificationRepository(db, WallClock)
        runBlocking { db.companyDao().insert(companyEntity(id = "company-1", name = "Test Store")) }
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

    private fun seed(allRead: Boolean = false) {
        fun row(
            id: String, type: String, title: String, message: String, read: Boolean,
            refType: String, refId: String?, agoMs: Long,
        ) = NotificationEntity(
            id = id, companyId = "company-1", userId = "user-1", type = type,
            title = title, message = message, isRead = allRead || read,
            referenceType = refType, referenceId = refId, createdAt = NOW - agoMs,
        )
        runBlocking {
            db.notificationDao().insertAll(
                listOf(
                    row("n-low", "low_stock", "Low Stock: Widget", "Widget (SKU-1) stock is at 5, below reorder point of 10.", false, "item", "item-1", 5 * 60_000L),
                    row("n-zero", "zero_stock", "Out of Stock: Gadget", "Gadget has reached zero stock. Reorder immediately.", true, "item", "item-2", 2 * 3_600_000L),
                    row("n-po-rem", "po_reminder", "PO Arriving Soon: PO/2", "Purchase order PO/2 is expected to arrive in 2 days.", false, "purchase_order", "po-2", DAY),
                    row("n-po-over", "po_overdue", "PO Overdue: PO/9", "Purchase order PO/9 was expected 3 days ago and has not been received yet.", false, "purchase_order", "po-9", 3 * DAY),
                    row("n-system", "system", "System notice", "Scheduled maintenance tonight.", false, "none", null, 30_000L),
                ),
            )
        }
    }

    private fun setContent(source: NotificationRepository = repository) {
        composeRule.setContent {
            ShoppiTheme {
                NotificationsHost(
                    notificationRepository = source,
                    companyId = "company-1",
                    userId = "user-1",
                    todayKeyProvider = { "2026-01-15" },
                    clock = fixedClock,
                    onNavigate = { type, id -> navigations += type to id },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    @Test
    fun failedDismissAnnouncesOnceAndRetriesTheSameRow() {
        seed()
        setContent(object : NotificationRepository by repository {
            var first = true
            override suspend fun dismiss(id: String) {
                if (first) {
                    first = false
                    error("injected")
                }
                repository.dismiss(id)
            }
        })
        val tag = "notification-dismiss-n-low"
        awaitTag(tag)
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitUntil(30_000) {
            composeRule.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
        ).assertCountEquals(1)
        composeRule.onNodeWithText("Retry").performClick()
        composeRule.waitUntil(30_000) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
        awaitTag("notification-row-n-system")
    }

    private fun awaitTag(tag: String) {
        composeRule.waitUntil(timeoutMillis = 30_000) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun loadFailureHasOnePoliteRegionAndAnIndependentRetryAction() {
        var retries = 0
        composeRule.setContent {
            ShoppiTheme {
                NotificationsScreen(
                    state = NotificationsUiState(isLoading = false, loadError = true),
                    onTabSelected = {},
                    onMarkAllRead = {},
                    onDismiss = {},
                    onNotificationTap = {},
                    onOpenPreferences = {},
                    onRetry = { retries++ },
                    nowMillis = NOW,
                )
            }
        }
        composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            useUnmergedTree = true,
        ).assertCountEquals(1)
        composeRule.onNodeWithText("Retry").performClick()
        composeRule.runOnIdle { assertEquals(1, retries) }
    }

    @Test
    fun seededAlertsRenderAndTabsFilterWithSystemOnlyInAllAndUnread() {
        seed()
        setContent()
        awaitTag("notification-row-n-low")

        composeRule.onNodeWithText("Low Stock: Widget").assertIsDisplayed()
        composeRule.onNodeWithText("5 minutes ago").assertIsDisplayed()
        composeRule.onNodeWithText("System notice").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Notification settings").assertIsDisplayed()

        composeRule.onNodeWithText("Stock").performClick()
        awaitTag("notification-row-n-zero")
        composeRule.onNodeWithText("Out of Stock: Gadget").assertIsDisplayed()
        composeRule.onAllNodesWithText("System notice").assertCountEquals(0)
        composeRule.onAllNodesWithText("PO Arriving Soon: PO/2").assertCountEquals(0)

        composeRule.onNodeWithText("PO").performClick()
        awaitTag("notification-row-n-po-over")
        composeRule.onNodeWithText("PO Overdue: PO/9").assertIsDisplayed()
        composeRule.onAllNodesWithText("Low Stock: Widget").assertCountEquals(0)
        composeRule.onAllNodesWithText("System notice").assertCountEquals(0)

        composeRule.onNodeWithText("Unread").performClick()
        awaitTag("notification-row-n-system")
        composeRule.onNodeWithText("System notice").assertIsDisplayed()
        composeRule.onAllNodesWithText("Out of Stock: Gadget").assertCountEquals(0)
    }

    @Test
    fun markAllVisibleWithUnreadThenHiddenAfterClick() {
        seed()
        setContent()
        awaitTag("notifications-mark-all")
        composeRule.onNodeWithTag("notifications-mark-all").assertIsDisplayed()

        composeRule.onNodeWithTag("notifications-mark-all").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("notifications-mark-all").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(0, runBlocking { repository.observeUnreadCount("company-1").first() })
    }

    @Test
    fun markAllHiddenAtZeroUnreadAndUnreadTabShowsSingleEmptyState() {
        seed(allRead = true)
        setContent()
        awaitTag("notification-row-n-low")

        composeRule.onAllNodesWithTag("notifications-mark-all").assertCountEquals(0)
        composeRule.onAllNodesWithTag("notifications-unread-badge").assertCountEquals(0)

        composeRule.onNodeWithText("Unread").performClick()
        awaitTag("notifications-empty")
        composeRule.onNodeWithText("No notifications").assertIsDisplayed()
        composeRule.onNodeWithTag("notifications-empty").assertIsDisplayed()

        composeRule.onNodeWithText("Stock").performClick()
        composeRule.onNodeWithText("Low Stock: Widget").assertIsDisplayed()
    }

    @Test
    fun dismissRemovesRowFromScreenAndRepository() {
        seed()
        setContent()
        awaitTag("notification-row-n-low")

        composeRule.onNodeWithTag("notification-dismiss-n-low").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("Low Stock: Widget").fetchSemanticsNodes().isEmpty()
        }
        val remaining = runBlocking { repository.pages("company-1", DataTab.ALL).asSnapshot() }
        assertFalse(remaining.any { it.id == "n-low" })
        assertEquals(4, remaining.size)
    }

    @Test
    fun tapMarksReadAndNavigatesByReference() {
        seed()
        setContent()
        awaitTag("notification-row-n-low")

        composeRule.onNodeWithTag("notification-row-n-po-rem").performClick()
        composeRule.onNodeWithTag("notification-row-n-low").performClick()
        composeRule.onNodeWithTag("notification-row-n-system").performClick()

        assertEquals(
            listOf(
                NotificationReferenceType.PURCHASE_ORDER to "po-2",
                NotificationReferenceType.ITEM to "item-1",
                NotificationReferenceType.NONE to null,
            ),
            navigations,
        )
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runBlocking { repository.pages("company-1", DataTab.ALL).asSnapshot() }
                .single { it.id == "n-low" }.isRead
        }
        assertTrue(
            runBlocking { repository.pages("company-1", DataTab.ALL).asSnapshot() }
                .single { it.id == "n-po-rem" }.isRead,
        )
    }

    @Test
    fun prefsTogglePersistsImmediatelyWithSnackbarAndReopenShowsState() {
        seed()
        setContent()
        awaitTag("notification-row-n-low")

        composeRule.onNodeWithContentDescription("Notification settings").performClick()
        awaitTag("notification-prefs-sheet")
        composeRule.onNodeWithText("Notification Preferences").assertIsDisplayed()
        composeRule.onNodeWithText("When an item drops below its reorder point").assertIsDisplayed()

        // Factory defaults are all-on (Dv11).
        composeRule.onNodeWithTag("notification-pref-low_stock").assertIsOn()

        composeRule.onNodeWithTag("notification-pref-low_stock").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("Notification preferences saved.")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Notification preferences saved.").assertIsDisplayed()
        composeRule.onNodeWithTag("notification-pref-low_stock").assertIsOff()
        assertFalse(runBlocking { repository.loadPrefs() }.lowStock)

        composeRule.onNodeWithTag("notification-prefs-close").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("notification-prefs-sheet").fetchSemanticsNodes().isEmpty()
        }

        composeRule.onNodeWithContentDescription("Notification settings").performClick()
        awaitTag("notification-prefs-sheet")
        composeRule.onNodeWithTag("notification-pref-low_stock").assertIsOff()
        composeRule.onNodeWithTag("notification-pref-zero_stock").assertIsOn()
    }

    private fun companyEntity(id: String, name: String) = CompanyEntity(
        id = id, name = name, gstin = "19ABCDE1234F1Z5", phone = null, email = null,
        addressLine1 = "1 Main St", addressLine2 = null, city = "Kolkata",
        state = "West Bengal", stateCode = "19", pincode = "700001", invoicePrefix = "INV",
        bankName = null, bankAccountHolder = null, bankAccountNumber = null, bankBranch = null, bankIfsc = null,
        shopType = "electronics", onboardingCompletedAt = 1L, cloudCompanyId = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private companion object {
        val NOW: Long = LocalDateTime.of(2026, 1, 15, 12, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        const val DAY = 86_400_000L
    }
}
