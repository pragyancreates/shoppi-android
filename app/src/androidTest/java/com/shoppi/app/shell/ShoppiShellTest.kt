
package com.shoppi.app.shell

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.WallClock
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.dashboard.DashboardRestockTarget
import com.shoppi.feature.dashboard.search.SearchNavigation
import com.shoppi.feature.settings.SettingsTab
import com.shoppi.model.auth.Role
import com.shoppi.model.catalog.StockStatusFilter
import com.shoppi.model.dashboard.NotificationReferenceType
import com.shoppi.scanner.BarcodeDetector
import com.shoppi.scanner.CameraAccessProvider
import com.shoppi.scanner.CameraAccessState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.google.common.truth.Truth.assertThat

@Suppress("DEPRECATION")
@RunWith(AndroidJUnit4::class)
class ShoppiShellTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun compactRendersBottomBarAndMoreDrawerGrouped() {
        setShell(Role.ADMIN)
        composeRule.onNodeWithText("Invoice").assertIsDisplayed()
        composeRule.onNodeWithText("Stock").assertIsDisplayed()
        assertThat(composeRule.onAllNodesWithText("Dashboard").fetchSemanticsNodes().size).isAtLeast(1)
        assertThat(composeRule.onAllNodesWithText("Daybook").fetchSemanticsNodes().size).isAtLeast(1)
        composeRule.onNodeWithText("More").performClick()
        composeRule.onNodeWithText("Overview").assertIsDisplayed()
        composeRule.onNodeWithText("Billing & Accounts").assertIsDisplayed()
        composeRule.onNodeWithText("Inventory").assertIsDisplayed()
        composeRule.onNodeWithText("Customers").assertIsDisplayed()
        composeRule.onNodeWithText("Stock Catalog").assertIsDisplayed()
        // M21: the former Help destination is gone (owner-dropped 21.1).
    }

    @Test
    fun inventorDrawerHidesSettingsAndTally() {
        setShell(Role.INVENTOR)
        composeRule.onNodeWithText("More").performClick()
        composeRule.onNodeWithText("Settings").assertDoesNotExist()
        composeRule.onNodeWithText("Tally XML Import").assertDoesNotExist()
        composeRule.onNodeWithText("Migration & Admin").assertDoesNotExist()
        // M10: the inventor still sees both party destinations
        // (SUPPLIERS and CUSTOMERS permissions) now that both
        // render real screens.
        composeRule.onNodeWithText("Customers").assertIsDisplayed()
        // M19: the two Inventory analytics destinations push
        // Suppliers below the drawer fold; scroll it into view.
        composeRule.onNodeWithText("Suppliers").performScrollTo().assertIsDisplayed()
        // M11: the inventor still sees Invoices (BILLING held by
        // both roles) now that the destination renders real content.
        composeRule.onNodeWithText("Create Invoice").assertIsDisplayed()
    }

    @Test
    fun profileLockInvokesOnLock() {
        val locked = AtomicBoolean(false)
        setShell(Role.ADMIN, onLock = { locked.set(true) })
        composeRule.onNodeWithContentDescription("User menu").performClick()
        composeRule.onNodeWithText("Lock now").performClick()
        assertThat(locked.get()).isTrue()
    }

    @Test
    fun profileMenuShowsCompanySettingsForAdmin() {
        setShell(Role.ADMIN)
        // Finding 3 (web parity): the profile-menu entry reads
        // "Company Settings" (web UserAccountMenu.tsx); the
        // sidebar/drawer destination label stays "Settings".
        // Pin the menu item by its appearance: opening the
        // profile menu adds a Company Settings node (unlike the
        // inventor case, where none exists).
        val beforeMenu =
            composeRule.onAllNodesWithText("Company Settings").fetchSemanticsNodes().size
        composeRule.onNodeWithContentDescription("User menu").performClick()
        val withMenuOpen =
            composeRule.onAllNodesWithText("Company Settings").fetchSemanticsNodes().size
        assertThat(withMenuOpen).isGreaterThan(beforeMenu)
        composeRule.onNodeWithText("Company Settings").assertIsDisplayed()
    }

    @Test
    fun profileMenuHidesCompanySettingsForInventor() {
        setShell(Role.INVENTOR)
        composeRule.onNodeWithContentDescription("User menu").performClick()
        composeRule.onNodeWithText("Company Settings").assertDoesNotExist()
        composeRule.onNodeWithText("Settings").assertDoesNotExist()
    }

    @Test
    fun compactOverflowMenuShowsScanAndNewItemForAdmin() {
        setShell(Role.ADMIN)
        // Wait for the async role load (bottom-bar Invoice only
        // appears once visibleDestinations is populated).
        composeRule.waitUntilExactlyOneExists(hasText("Invoice"))
        composeRule.onNodeWithContentDescription("More actions").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Scan barcode").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("New Item").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("More actions").performClick()
        composeRule.onNodeWithText("Scan barcode").assertIsDisplayed()
        composeRule.onNodeWithText("New Item").assertIsDisplayed()
    }

    @Test
    fun compactOverflowScanShowsSheetAndEmitsScanCodeRequest() {
        val fake = FakeBarcodeDetector()
        val captured = AtomicReference<CatalogOpenRequest?>()
        setShell(
            Role.ADMIN,
            barcodeDetector = fake,
            cameraAccessProvider = grantedCameraProvider(),
            catalogContent = { request, _, _ ->
                captured.set(request)
                Text("CATALOG HOST")
            },
        )
        // Wait for the async role load (bottom-bar Invoice only
        // appears once visibleDestinations is populated).
        composeRule.waitUntilExactlyOneExists(hasText("Invoice"))
        composeRule.onNodeWithContentDescription("More actions").performClick()
        composeRule.onNodeWithText("Scan barcode").performClick()
        composeRule.onNodeWithTag("scannerSheet").assertExists()
        emitScannedCode(fake, "CODE-77")
        composeRule.onNodeWithText("CATALOG HOST").assertIsDisplayed()
        assertThat(captured.get()?.scanCode).isEqualTo("CODE-77")
        assertThat(captured.get()?.focusSearch).isFalse()
        assertThat(captured.get()?.newItem).isFalse()
        assertThat(captured.get()?.nonce).isGreaterThan(0L)
    }

    @Test
    fun compactOverflowNewItemOpensCatalogCreateRequest() {
        val captured = AtomicReference<CatalogOpenRequest?>()
        setShell(
            Role.ADMIN,
            catalogContent = { request, _, _ ->
                captured.set(request)
                Text("CATALOG HOST")
            },
        )
        // Wait for the async role load (bottom-bar Invoice only
        // appears once visibleDestinations is populated).
        composeRule.waitUntilExactlyOneExists(hasText("Invoice"))
        composeRule.onNodeWithContentDescription("More actions").performClick()
        composeRule.onNodeWithText("New Item").performClick()
        composeRule.onNodeWithText("CATALOG HOST").assertIsDisplayed()
        composeRule.onAllNodesWithText("Creating a new stock item arrives with Stock Catalog. No item has been created.")
            .fetchSemanticsNodes().isEmpty().let { assertThat(it).isTrue() }
        assertThat(captured.get()?.newItem).isTrue()
        assertThat(captured.get()?.presetKey).isNull()
    }

    @Test
    fun compactOverflowNewItemUsesSameCatalogGateAsPlusButton() {
        // Both roles hold CREATE_ITEM in RolePermissions (the Task 12
        // New Item gate), so the overflow entry must be present for
        // the inventor exactly as the "+" button is.
        setShell(Role.INVENTOR)
        composeRule.waitUntilExactlyOneExists(hasText("Invoice"))
        composeRule.onNodeWithContentDescription("More actions").performClick()
        composeRule.onNodeWithText("New Item").assertIsDisplayed()
    }

    @Test
    fun mediumWidthKeepsDirectScanAndNewItemButtonsWithoutOverflow() {
        setShell(Role.ADMIN, widthDp = 700)
        composeRule.waitUntilExactlyOneExists(hasContentDescription("New Item"))
        composeRule.onNodeWithContentDescription("More actions").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Scan barcode").assertExists()
        composeRule.onNodeWithContentDescription("New Item").assertExists()
    }

    @Test
    fun scanButtonAtMediumWidthShowsSheetAndEmitsScanCodeRequest() {
        val fake = FakeBarcodeDetector()
        val captured = AtomicReference<CatalogOpenRequest?>()
        setShell(
            Role.ADMIN,
            widthDp = 700,
            barcodeDetector = fake,
            cameraAccessProvider = grantedCameraProvider(),
            catalogContent = { request, _, _ ->
                captured.set(request)
                Text("CATALOG HOST")
            },
        )
        composeRule.waitUntilExactlyOneExists(hasContentDescription("Scan barcode"))
        composeRule.onNodeWithContentDescription("Scan barcode").performClick()
        composeRule.onNodeWithTag("scannerSheet").assertExists()
        emitScannedCode(fake, "CODE-88")
        composeRule.onNodeWithText("CATALOG HOST").assertIsDisplayed()
        assertThat(captured.get()?.scanCode).isEqualTo("CODE-88")
        assertThat(captured.get()?.focusSearch).isFalse()
        assertThat(captured.get()?.newItem).isFalse()
    }

    @Test
    fun shellScanConsumeClearsRequestAndNavigateAwayBackDoesNotRedeliver() {
        // M17 Task 4 clear-on-consume pin (spec B4): the fake host
        // mimics CatalogHost - it consumes each request once via
        // the shell callback. Navigating away and back to Stock
        // Catalog must not re-deliver the scanCode.
        val fake = FakeBarcodeDetector()
        val captured = AtomicReference<CatalogOpenRequest?>()
        val deliveries = CopyOnWriteArrayList<CatalogOpenRequest>()
        setShell(
            Role.ADMIN,
            barcodeDetector = fake,
            cameraAccessProvider = grantedCameraProvider(),
            catalogContent = { request, _, consume ->
                captured.set(request)
                LaunchedEffect(request?.nonce) {
                    val current = request
                    if (current != null) {
                        deliveries += current
                        consume()
                    }
                }
                Text("CATALOG HOST")
            },
        )
        composeRule.waitUntilExactlyOneExists(hasText("Invoice"))
        composeRule.onNodeWithContentDescription("More actions").performClick()
        composeRule.onNodeWithText("Scan barcode").performClick()
        emitScannedCode(fake, "CODE-9")
        composeRule.onNodeWithText("CATALOG HOST").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 5_000) { captured.get() == null }
        assertThat(deliveries).hasSize(1)
        assertThat(deliveries.single().scanCode).isEqualTo("CODE-9")

        // Away to Invoices, back to Stock: no second delivery.
        // Bottom-bar labels are unique here ("Dashboard" also
        // exists on the closed drawer's item).
        composeRule.onNodeWithText("Invoice").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Stock").performClick()
        composeRule.onNodeWithText("CATALOG HOST").assertIsDisplayed()
        composeRule.waitForIdle()
        assertThat(deliveries).hasSize(1)
        assertThat(captured.get()).isNull()
    }

    @Test
    fun profileMenuSurvivesActivityRecreation() {
        setShell(Role.ADMIN)
        composeRule.onNodeWithContentDescription("User menu").performClick()
        composeRule.onNodeWithText("Company Settings").assertIsDisplayed()
        composeRule.activityRule.scenario.recreate()
        // The rule does not re-apply setContent after recreate; re-setting
        // the same content mimics MainActivity.onCreate restoring it.
        setShell(Role.ADMIN)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Company Settings").assertIsDisplayed()
    }

    @Test
    fun scanEmittingWithoutCatalogHostLandsOnStockCatalogPlaceholder() {
        val fake = FakeBarcodeDetector()
        setShell(
            Role.ADMIN,
            barcodeDetector = fake,
            cameraAccessProvider = grantedCameraProvider(),
        )
        composeRule.waitUntilExactlyOneExists(hasText("Invoice"))
        // At compact width Scan lives in the overflow menu; the
        // direct top-bar button is pinned unchanged at medium
        // width by mediumWidthKeepsDirectScanAndNewItemButtonsWithoutOverflow.
        // M17 Task 4: Scan opens the scanner sheet; an emitted code
        // routes to the catalog (placeholder fallback when no host
        // is supplied).
        composeRule.onNodeWithContentDescription("More actions").performClick()
        composeRule.onNodeWithText("Scan barcode").performClick()
        composeRule.onNodeWithTag("scannerSheet").assertExists()
        emitScannedCode(fake, "CODE-5")
        composeRule.onNodeWithText("Your stock catalog items and levels will appear here.").assertIsDisplayed()
        composeRule.onAllNodesWithText("Scanning arrives with Stock Catalog.")
            .fetchSemanticsNodes().isEmpty().let { assertThat(it).isTrue() }
    }

    @Test
    fun drawerCustomersAndSuppliersRenderRealHostsWithoutPlaceholderCopy() {
        // M10 Task 10 shell retirement: with hosts supplied (the
        // MainActivity composition), both party destinations
        // render their real screens and no placeholder copy -
        // neither the retired destination text nor the generic
        // placeholder line - appears.
        val capturedSuppliersRequest = AtomicReference<SuppliersOpenRequest?>()
        setShell(
            Role.ADMIN,
            customersContent = { _, _, _, _, _ -> Text("CUSTOMERS HOST") },
            suppliersContent = { request, _, _ ->
                capturedSuppliersRequest.set(request)
                Text("SUPPLIERS HOST")
            },
        )
        composeRule.onNodeWithText("More").performClick()
        composeRule.onNodeWithText("Customers").performClick()
        composeRule.onNodeWithText("CUSTOMERS HOST").assertIsDisplayed()
        composeRule.onNodeWithText("Customer accounts, balances and contact details will be managed here.")
            .assertDoesNotExist()
        composeRule.onNodeWithText("Arrives in a later milestone.").assertDoesNotExist()

        composeRule.onNodeWithText("More").performClick()
        // M19: Suppliers sits below the drawer fold now; scroll first.
        composeRule.onNodeWithText("Suppliers").performScrollTo().performClick()
        composeRule.onNodeWithText("SUPPLIERS HOST").assertIsDisplayed()
        composeRule.onNodeWithText("Supplier accounts and balances will be managed here.")
            .assertDoesNotExist()
        // Plain drawer navigation carries no deep-link request.
        assertThat(capturedSuppliersRequest.get()).isNull()
    }

    @Test
    fun invoicesDestinationRendersRealHostWithoutPlaceholderAndPlainNavCarriesNullRequest() {
        // M11 Task 10 shell retirement (suppliers precedent): with
        // the invoices host supplied, the CreateInvoice destination
        // renders the real host; plain bottom-bar navigation carries
        // no deep-link seed (null request) and no placeholder copy.
        val captured = AtomicReference<InvoiceOpenRequest?>(
            InvoiceOpenRequest(invoiceId = "sentinel"),
        )
        setShell(
            Role.ADMIN,
            invoicesContent = { request, _, _, _, _ ->
                captured.set(request)
                Text("INVOICES HOST")
            },
        )
        composeRule.waitUntilExactlyOneExists(hasText("Invoice"))
        composeRule.onNodeWithText("Invoice").performClick()
        composeRule.onNodeWithText("INVOICES HOST").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Creating invoices, adding lines and sharing bills will be available here.",
        ).assertDoesNotExist()
        composeRule.onNodeWithText("Arrives in a later milestone.").assertDoesNotExist()
        assertThat(captured.get()).isNull()
    }

    @Test
    fun initialInvoicesRequestReachesHostAndConsumeClearsSeed() {
        // Launch-intent seed (shoppi://invoices?invoice=<id> parsed in
        // MainActivity) reaches the host; the host consume callback
        // clears the shell seed so re-entry carries no request.
        val captured = AtomicReference<InvoiceOpenRequest?>()
        val capturedConsume = AtomicReference<(() -> Unit)?>()
        setShell(
            Role.ADMIN,
            initialInvoicesRequest = InvoiceOpenRequest(invoiceId = "inv-7"),
            invoicesContent = { request, _, _, _, onConsumed ->
                captured.set(request)
                capturedConsume.set(onConsumed)
                Text("INVOICES HOST")
            },
        )
        composeRule.waitUntilExactlyOneExists(hasText("Invoice"))
        composeRule.onNodeWithText("Invoice").performClick()
        composeRule.onNodeWithText("INVOICES HOST").assertIsDisplayed()
        assertThat(captured.get()).isEqualTo(InvoiceOpenRequest(invoiceId = "inv-7"))

        composeRule.runOnIdle { capturedConsume.get()?.invoke() }
        composeRule.waitForIdle()
        assertThat(captured.get()).isNull()
    }

    @Test
    fun crossNavigationCallbacksRouteBetweenCustomersAndInvoices() {
        // R3 cross-navigation (spec section 12.3 / purchase history):
        // customers onOpenInvoice navigates to Invoices carrying the
        // invoice id; invoices onOpenCustomer navigates to Customers
        // carrying the party id. Features never depend on each other.
        val capturedCustomersRequest = AtomicReference<CustomersOpenRequest?>()
        val capturedInvoicesRequest = AtomicReference<InvoiceOpenRequest?>()
        val capturedOpenInvoice = AtomicReference<((String) -> Unit)?>()
        val capturedOpenCustomer = AtomicReference<((String) -> Unit)?>()
        setShell(
            Role.ADMIN,
            customersContent = { request, _, onOpenInvoice, _, _ ->
                capturedCustomersRequest.set(request)
                capturedOpenInvoice.set(onOpenInvoice)
                Text("CUSTOMERS HOST")
            },
            invoicesContent = { request, _, onOpenCustomer, _, _ ->
                capturedInvoicesRequest.set(request)
                capturedOpenCustomer.set(onOpenCustomer)
                Text("INVOICES HOST")
            },
        )
        composeRule.waitUntilExactlyOneExists(hasText("Invoice"))
        composeRule.onNodeWithText("More").performClick()
        composeRule.onNodeWithText("Customers").performClick()
        composeRule.onNodeWithText("CUSTOMERS HOST").assertIsDisplayed()

        composeRule.runOnIdle { capturedOpenInvoice.get()?.invoke("inv-9") }
        composeRule.onNodeWithText("INVOICES HOST").assertIsDisplayed()
        assertThat(capturedInvoicesRequest.get()?.invoiceId).isEqualTo("inv-9")

        composeRule.runOnIdle { capturedOpenCustomer.get()?.invoke("cust-7") }
        composeRule.onNodeWithText("CUSTOMERS HOST").assertIsDisplayed()
        assertThat(capturedCustomersRequest.get()?.customerId).isEqualTo("cust-7")
    }

    @Test
    fun settingsDestinationStillRendersWithHost() {
        // The suppliers deep-link wiring must not disturb the
        // settings destination (its tab deep link seeds through
        // MainActivity, unchanged).
        setShell(Role.ADMIN, settingsContent = { _, _ -> Text("SETTINGS HOST") })
        composeRule.onNodeWithText("More").performClick()
        // Settings sits low in the drawer column; scroll it into
        // view before clicking (off-screen clicks miss).
        composeRule.onNodeWithText("Settings").performScrollTo().performClick()
        composeRule.onNodeWithText("SETTINGS HOST").assertIsDisplayed()
    }

    @Test
    fun mediumWidthRendersRailWithoutBottomBar() {
        setShell(Role.ADMIN, widthDp = 700)
        composeRule.onNodeWithText("Customers").assertExists()
        composeRule.onNodeWithText("More").assertDoesNotExist()
    }

    @Test
    fun expandedWidthRendersSidebarAndCollapseToggle() {
        setShell(Role.ADMIN, widthDp = 1000)
        composeRule.onNodeWithText("Stock Catalog").assertExists()
        composeRule.onNodeWithContentDescription("Collapse sidebar").assertExists()
        composeRule.onNodeWithContentDescription("Collapse sidebar").performClick()
        composeRule.onNodeWithContentDescription("Expand sidebar").assertExists()
        // Master's C9 adaptive rewrite adds a visible label to the collapsed
        // rail item, so the icon's contentDescription is merged into the
        // parent tab semantics; assert it in the unmerged tree.
        composeRule.onNodeWithContentDescription("Stock Catalog", useUnmergedTree = true)
            .assertExists()
    }

    // C9 (device, DEFERRED under the no-phone override): crossing a
    // width breakpoint changes the chrome but must reuse the same
    // NavHost entry, destination and back stack.
    @Test
    fun widthCrossingPreservesCurrentDestinationAndNavHostEntry() {
        val widthDp = mutableIntStateOf(400)
        val entries = AtomicInteger(0)
        val sessionManager = SessionManager(WallClock).apply { unlock("user-1") }
        val viewModel = ShellViewModel(sessionManager = sessionManager, loadRole = { Role.ADMIN })
        composeRule.setContent {
            ShoppiTheme {
                Box(modifier = Modifier.requiredWidth(widthDp.intValue.dp).requiredHeight(800.dp)) {
                    ShoppiShell(
                        viewModel = viewModel,
                        onLock = {},
                        catalogContent = { _, _, _ ->
                            val entry = remember { entries.incrementAndGet() }
                            Text("CATALOG HOST")
                            Text("HOST ENTRY $entry")
                        },
                    )
                }
            }
        }
        composeRule.waitUntilExactlyOneExists(hasText("Stock"))
        composeRule.onNodeWithText("Stock").performClick()
        composeRule.onNodeWithText("CATALOG HOST").assertIsDisplayed()
        composeRule.onNodeWithText("HOST ENTRY 1").assertIsDisplayed()

        composeRule.runOnIdle { widthDp.intValue = 1000 }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("CATALOG HOST").assertIsDisplayed()
        composeRule.onNodeWithText("HOST ENTRY 1").assertIsDisplayed()
        assertThat(entries.get()).isEqualTo(1)
    }

    private class FakeBarcodeDetector : BarcodeDetector {
        val flow = MutableSharedFlow<List<String>>(
            replay = 0,
            extraBufferCapacity = 8,
        )
        override val detections: Flow<List<String>> = flow

        override suspend fun detectBitmap(bitmap: Bitmap): List<String> = emptyList()

        fun emit(code: String) {
            flow.tryEmit(listOf(code))
        }
    }

    private fun grantedCameraProvider() = CameraAccessProvider { CameraAccessState.GRANTED }

    private fun emitScannedCode(fake: FakeBarcodeDetector, code: String) {
        // The sheet's collector subscribes only once the granted
        // fake-preview surface is composed; emitting earlier with
        // replay 0 would drop the code (scanner-sheet test pattern).
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("scannerPreviewPlaceholder")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.runOnIdle { fake.emit(code) }
    }

    @Test
    fun bellBadgeCapsAt99PlusAndAnnouncesRawCount() {
        setShell(Role.ADMIN, unreadNotifications = 150)
        composeRule.onNodeWithText("99+").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("150 unread notifications").assertExists()
    }

    @Test
    fun bellBadgeHiddenAtZeroWithPlainDescription() {
        setShell(Role.ADMIN)
        assertThat(composeRule.onAllNodesWithText("99+").fetchSemanticsNodes()).isEmpty()
        composeRule.onNodeWithContentDescription("Notifications").assertExists()
    }

    // M18 Task 8: with hosts provided, the three former placeholder
    // destinations render host content; the shell translations for
    // dashboard metric taps, Create PO restock and search PO taps
    // route through the same request setters as the shipped
    // affordances (nonce discipline owned by the shell).

    @Test
    fun startDestinationRendersDashboardHostNotPlaceholder() {
        setShell(
            Role.ADMIN,
            dashboardContent = { _, _, _, _, _, _, _, _ -> Text("DASHBOARD HOST") },
        )
        composeRule.onNodeWithText("DASHBOARD HOST").assertIsDisplayed()
        assertThat(
            composeRule.onAllNodesWithText(
                "Today's totals, low-stock alerts and recent activity will appear here.",
            ).fetchSemanticsNodes(),
        ).isEmpty()
    }

    @Test
    fun searchIconRendersSearchHostNotPlaceholder() {
        setShell(
            Role.ADMIN,
            searchContent = { Text("SEARCH HOST") },
        )
        composeRule.onNodeWithContentDescription("Search").performClick()
        composeRule.onNodeWithText("SEARCH HOST").assertIsDisplayed()
        assertThat(
            composeRule.onAllNodesWithText(
                "Search across catalog, invoices and vouchers will be available here. Nothing is searched yet.",
            ).fetchSemanticsNodes(),
        ).isEmpty()
    }

    @Test
    fun bellIconRendersNotificationsHostNotPlaceholder() {
        setShell(
            Role.ADMIN,
            notificationsContent = { Text("NOTIFICATIONS HOST") },
        )
        composeRule.onNodeWithContentDescription("Notifications").performClick()
        composeRule.onNodeWithText("NOTIFICATIONS HOST").assertIsDisplayed()
        assertThat(
            composeRule.onAllNodesWithText(
                "Shop notifications will appear here when notifications are connected.",
            ).fetchSemanticsNodes(),
        ).isEmpty()
    }

    @Test
    fun dashboardMetricTapSeedsCatalogStockStatusAndNavigates() {
        val captured = AtomicReference<CatalogOpenRequest?>()
        setShell(
            Role.ADMIN,
            dashboardContent = { onMetricTap, _, _, _, _, _, _, _ ->
                Button(onClick = { onMetricTap(StockStatusFilter.OUT) }) {
                    Text("TAP OUT METRIC")
                }
            },
            catalogContent = { request, _, _ ->
                captured.set(request)
                Text("CATALOG HOST")
            },
        )
        composeRule.onNodeWithText("TAP OUT METRIC").performClick()
        composeRule.onNodeWithText("CATALOG HOST").assertIsDisplayed()
        assertThat(captured.get()?.stockStatus).isEqualTo(StockStatusFilter.OUT)
        assertThat(captured.get()?.nonce).isGreaterThan(0L)
    }

    @Test
    fun dashboardCreatePoRoutesThroughPurchaseOrderCreateSetter() {
        val capturedCreate = AtomicReference<PurchaseOrderCreateRequest?>()
        setShell(
            Role.ADMIN,
            dashboardContent = { _, _, onCreatePo, _, _, _, _, _ ->
                Button(
                    onClick = {
                        onCreatePo(
                            DashboardRestockTarget(
                                itemId = "item-9",
                                supplierId = "supplier-3",
                                quantityMilli = 12_000L,
                            ),
                        )
                    },
                ) { Text("TAP CREATE PO") }
            },
            purchaseOrdersContent = { _, _, _, createRequest, _ ->
                capturedCreate.set(createRequest)
                Text("PO HOST")
            },
        )
        composeRule.onNodeWithText("TAP CREATE PO").performClick()
        composeRule.onNodeWithText("PO HOST").assertIsDisplayed()
        val request = capturedCreate.get()
        assertThat(request?.supplierId).isEqualTo("supplier-3")
        assertThat(request?.itemId).isEqualTo("item-9")
        assertThat(request?.quantityMilli).isEqualTo(12_000L)
        assertThat(request?.nonce).isGreaterThan(0L)
    }

    @Test
    fun searchPurchaseOrderNavigationOpensPoDetail() {
        val captured = AtomicReference<PurchaseOrdersOpenRequest?>()
        setShell(
            Role.ADMIN,
            searchContent = { onNavigate ->
                Button(
                    onClick = { onNavigate(SearchNavigation.OpenPurchaseOrder("po-9")) },
                ) { Text("TAP SEARCH PO") }
            },
            purchaseOrdersContent = { request, _, _, _, _ ->
                captured.set(request)
                Text("PO HOST")
            },
        )
        composeRule.onNodeWithContentDescription("Search").performClick()
        composeRule.onNodeWithText("TAP SEARCH PO").performClick()
        composeRule.onNodeWithText("PO HOST").assertIsDisplayed()
        assertThat(captured.get()?.poId).isEqualTo("po-9")
        assertThat(captured.get()?.nonce).isGreaterThan(0L)
    }

    @Test
    fun analyticsDestinationRendersAnalyticsHostNotPlaceholder() {
        setShell(
            Role.ADMIN,
            analyticsContent = { _, _, _ -> Text("ANALYTICS HOST") },
        )
        composeRule.onNodeWithText("More").performClick()
        composeRule.onNodeWithText("Analytics").performClick()
        composeRule.onNodeWithText("ANALYTICS HOST").assertIsDisplayed()
        composeRule.onNodeWithText("Stock, movement and supplier reports will appear here.")
            .assertDoesNotExist()
        composeRule.onNodeWithText("Arrives in a later milestone.").assertDoesNotExist()
    }

    @Test
    fun aiInsightsDestinationRendersInsightsHostNotPlaceholder() {
        setShell(
            Role.ADMIN,
            insightsContent = { _ -> Text("INSIGHTS HOST") },
        )
        composeRule.onNodeWithText("More").performClick()
        composeRule.onNodeWithText("AI Insights").performClick()
        composeRule.onNodeWithText("INSIGHTS HOST").assertIsDisplayed()
        composeRule.onNodeWithText("Demand forecasts and reorder suggestions will appear here.")
            .assertDoesNotExist()
    }

    @Test
    fun analyticsCategoryTapSeedsCatalogCategoryFilter() {
        val captured = AtomicReference<CatalogOpenRequest?>()
        setShell(
            Role.ADMIN,
            analyticsContent = { onCategoryTap, _, _ ->
                Button(onClick = { onCategoryTap("cat-9") }) { Text("TAP ANALYTICS CATEGORY") }
            },
            catalogContent = { request, _, _ ->
                captured.set(request)
                Text("CATALOG HOST")
            },
        )
        composeRule.onNodeWithText("More").performClick()
        composeRule.onNodeWithText("Analytics").performClick()
        composeRule.onNodeWithText("TAP ANALYTICS CATEGORY").performClick()
        composeRule.onNodeWithText("CATALOG HOST").assertIsDisplayed()
        assertThat(captured.get()?.categoryId).isEqualTo("cat-9")
        assertThat(captured.get()?.itemId).isNull()
        assertThat(captured.get()?.stockStatus).isNull()
        assertThat(captured.get()?.nonce).isGreaterThan(0L)
    }

    @Test
    fun analyticsSupplierTapOpensSupplierDetail() {
        val captured = AtomicReference<SuppliersOpenRequest?>()
        setShell(
            Role.ADMIN,
            analyticsContent = { _, _, onSupplierTap ->
                Button(onClick = { onSupplierTap("sup-7") }) { Text("TAP ANALYTICS SUPPLIER") }
            },
            suppliersContent = { request, _, _ ->
                captured.set(request)
                Text("SUPPLIERS HOST")
            },
        )
        composeRule.onNodeWithText("More").performClick()
        composeRule.onNodeWithText("Analytics").performClick()
        composeRule.onNodeWithText("TAP ANALYTICS SUPPLIER").performClick()
        composeRule.onNodeWithText("SUPPLIERS HOST").assertIsDisplayed()
        assertThat(captured.get()?.supplierId).isEqualTo("sup-7")
    }

    @Test
    fun analyticsAndInsightsItemTapsOpenCatalogItem() {
        val captured = AtomicReference<CatalogOpenRequest?>()
        setShell(
            Role.ADMIN,
            analyticsContent = { _, onItemTap, _ ->
                Button(onClick = { onItemTap("item-ana") }) { Text("TAP ANALYTICS ITEM") }
            },
            insightsContent = { onItemTap ->
                Button(onClick = { onItemTap("item-ins") }) { Text("TAP INSIGHTS ITEM") }
            },
            catalogContent = { request, _, _ ->
                captured.set(request)
                Text("CATALOG HOST")
            },
        )
        composeRule.onNodeWithText("More").performClick()
        composeRule.onNodeWithText("Analytics").performClick()
        composeRule.onNodeWithText("TAP ANALYTICS ITEM").performClick()
        composeRule.onNodeWithText("CATALOG HOST").assertIsDisplayed()
        assertThat(captured.get()?.itemId).isEqualTo("item-ana")
        assertThat(captured.get()?.nonce).isGreaterThan(0L)
        composeRule.onNodeWithText("More").performClick()
        composeRule.onNodeWithText("AI Insights").performClick()
        composeRule.onNodeWithText("TAP INSIGHTS ITEM").performClick()
        composeRule.onNodeWithText("CATALOG HOST").assertIsDisplayed()
        assertThat(captured.get()?.itemId).isEqualTo("item-ins")
    }

    @Test
    fun dashboardOpenInsightsNavigatesToInsightsHost() {
        setShell(
            Role.ADMIN,
            dashboardContent = { _, _, _, _, _, _, _, onOpenInsights ->
                Button(onClick = onOpenInsights) { Text("TAP VIEW INSIGHTS") }
            },
            insightsContent = { _ -> Text("INSIGHTS HOST") },
        )
        composeRule.onNodeWithText("TAP VIEW INSIGHTS").performClick()
        composeRule.onNodeWithText("INSIGHTS HOST").assertIsDisplayed()
    }

    @Test
    fun analyticsAndAiInsightsStayOutOfBottomBar() {
        setShell(Role.ADMIN)
        composeRule.waitUntilExactlyOneExists(hasText("Invoice"))
        // B1: bottom bar stays Dashboard/Invoice/Stock/Daybook + More;
        // the M19 destinations are sidebar/drawer-only, so no displayed
        // Analytics / AI Insights node exists until the drawer opens.
        val rootBounds = composeRule.onRoot().fetchSemanticsNode()?.boundsInWindow
        assertThat(rootBounds != null).isTrue()
        val root = rootBounds!!
        fun textOverlapsWindow(text: String): Boolean =
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().any { node ->
                val b = node.boundsInWindow
                b.left < root.right && b.right > root.left &&
                    b.top < root.bottom && b.bottom > root.top
            }
        assertThat(textOverlapsWindow("Analytics")).isFalse()
        assertThat(textOverlapsWindow("AI Insights")).isFalse()
        composeRule.onNodeWithText("More").performClick()
        composeRule.onNodeWithText("Analytics").assertIsDisplayed()
        composeRule.onNodeWithText("AI Insights").assertIsDisplayed()
    }
    private fun setShell(
        role: Role,
        onLock: () -> Unit = {},
        widthDp: Int = 400,
        catalogContent: (@Composable (CatalogOpenRequest?, Role?, () -> Unit) -> Unit)? = null,
        customersContent: (@Composable (CustomersOpenRequest?, Role?, (String) -> Unit, (String) -> Unit, (String) -> Unit) -> Unit)? = null,
        suppliersContent: (@Composable (SuppliersOpenRequest?, Role?, () -> Unit) -> Unit)? = null,
        invoicesContent: (@Composable (InvoiceOpenRequest?, Role?, (String) -> Unit, (String) -> Unit, () -> Unit) -> Unit)? = null,
        receiptsContent: (@Composable (ReceiptsOpenRequest?, Role?, (String) -> Unit, () -> Unit) -> Unit)? = null,
        dashboardContent: (@Composable ((StockStatusFilter?) -> Unit, (String) -> Unit, (DashboardRestockTarget) -> Unit, (String) -> Unit, () -> Unit, () -> Unit, (String?) -> Unit, () -> Unit) -> Unit)? = null,
        notificationsContent: (@Composable ((NotificationReferenceType, String?) -> Unit) -> Unit)? = null,
        searchContent: (@Composable ((SearchNavigation) -> Unit) -> Unit)? = null,
        analyticsContent: (@Composable ((String) -> Unit, (String) -> Unit, (String) -> Unit) -> Unit)? = null,
        insightsContent: (@Composable ((String) -> Unit) -> Unit)? = null,
        purchaseOrdersContent: (@Composable (PurchaseOrdersOpenRequest?, Role?, () -> Unit, PurchaseOrderCreateRequest?, () -> Unit) -> Unit)? = null,
        initialInvoicesRequest: InvoiceOpenRequest? = null,
        settingsContent: (@Composable (SettingsTab?, (String) -> Unit) -> Unit)? = null,
        barcodeDetector: BarcodeDetector? = null,
        cameraAccessProvider: CameraAccessProvider? = null,
        unreadNotifications: Int = 0,
    ) {
        val sessionManager = SessionManager(WallClock)
        sessionManager.unlock("user-1")
        val viewModel = ShellViewModel(sessionManager = sessionManager, loadRole = { role })
        composeRule.setContent {
            ShoppiTheme {
                Box(modifier = Modifier.requiredWidth(widthDp.dp).requiredHeight(800.dp)) {
                    ShoppiShell(
                        viewModel = viewModel,
                        onLock = onLock,
                        catalogContent = catalogContent,
                        customersContent = customersContent,
                        suppliersContent = suppliersContent,
                        invoicesContent = invoicesContent,
                        receiptsContent = receiptsContent,
                        dashboardContent = dashboardContent,
                        notificationsContent = notificationsContent,
                        searchContent = searchContent,
                        analyticsContent = analyticsContent,
                        insightsContent = insightsContent,
                        purchaseOrdersContent = purchaseOrdersContent,
                        initialInvoicesRequest = initialInvoicesRequest,
                        settingsContent = settingsContent,
                        barcodeDetector = barcodeDetector,
                        cameraAccessProvider = cameraAccessProvider,
                        unreadNotifications = unreadNotifications,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}
