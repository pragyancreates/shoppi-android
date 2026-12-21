
package com.shoppi.app.shell

import android.os.Build
import android.os.Trace
import com.shoppi.app.BuildConfig
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Transition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navDeepLink
import androidx.compose.runtime.LaunchedEffect
import com.shoppi.data.user.RolePermissions
import com.shoppi.designsystem.components.ShoppiDropdownMenu
import com.shoppi.designsystem.components.ShoppiDropdownMenuItem
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.shoppiScreenInsets
import com.shoppi.designsystem.theme.ShoppiLayout
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.feature.dashboard.DashboardRestockTarget
import com.shoppi.feature.dashboard.search.SearchNavigation
import com.shoppi.feature.settings.SettingsTab
import com.shoppi.model.auth.shellDisplayLabel
import com.shoppi.model.catalog.StockStatusFilter
import com.shoppi.model.dashboard.NotificationReferenceType
import com.shoppi.scanner.BarcodeDetector
import com.shoppi.scanner.CameraAccessProvider
import com.shoppi.scanner.SingleShotScannerSheet
import kotlinx.coroutines.launch
import com.shoppi.designsystem.theme.rememberShoppiNavTransitions
import java.util.concurrent.atomic.AtomicInteger

private val MediumBreakpoint = 600.dp
private val ExpandedBreakpoint = 840.dp
private val navigationTraceCookie = AtomicInteger()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShoppiShell(
    viewModel: ShellViewModel,
    onLock: () -> Unit,
    unreadNotifications: Int = 0,
    initialSettingsTab: SettingsTab? = null,
    settingsContent: (@Composable (SettingsTab?, (String) -> Unit) -> Unit)? = null,
    initialCatalogRequest: CatalogOpenRequest? = null,
    catalogContent: (@Composable (CatalogOpenRequest?, Role?, () -> Unit) -> Unit)? = null,
    customersContent: (@Composable (CustomersOpenRequest?, Role?, (String) -> Unit, (String) -> Unit, (String) -> Unit) -> Unit)? = null,
    initialSuppliersRequest: SuppliersOpenRequest? = null,
    suppliersContent: (@Composable (SuppliersOpenRequest?, Role?, () -> Unit) -> Unit)? = null,
    initialInvoicesRequest: InvoiceOpenRequest? = null,
    invoicesContent: (@Composable (InvoiceOpenRequest?, Role?, (String) -> Unit, (String) -> Unit, () -> Unit) -> Unit)? = null,
    initialReceiptsRequest: ReceiptsOpenRequest? = null,
    receiptsContent: (@Composable (ReceiptsOpenRequest?, Role?, (String) -> Unit, () -> Unit) -> Unit)? = null,
    initialLedgersRequest: LedgersOpenRequest? = null,
    ledgersContent: (@Composable (LedgersOpenRequest?, Role?, (String) -> Unit, (String) -> Unit, (String) -> Unit, (String) -> Unit, () -> Unit) -> Unit)? = null,
    daybookContent: (@Composable ((String) -> Unit, (String) -> Unit) -> Unit)? = null,
    initialPurchaseOrdersRequest: PurchaseOrdersOpenRequest? = null,
    purchaseOrdersContent: (@Composable (PurchaseOrdersOpenRequest?, Role?, () -> Unit, PurchaseOrderCreateRequest?, () -> Unit) -> Unit)? = null,
    dashboardContent: (@Composable ((StockStatusFilter?) -> Unit, (String) -> Unit, (DashboardRestockTarget) -> Unit, (String) -> Unit, () -> Unit, () -> Unit, (String?) -> Unit, () -> Unit) -> Unit)? = null,
    notificationsContent: (@Composable ((NotificationReferenceType, String?) -> Unit) -> Unit)? = null,
    searchContent: (@Composable ((SearchNavigation) -> Unit) -> Unit)? = null,
    analyticsContent: (@Composable ((String) -> Unit, (String) -> Unit, (String) -> Unit) -> Unit)? = null,
    insightsContent: (@Composable ((String) -> Unit) -> Unit)? = null,
    barcodeDetector: BarcodeDetector? = null,
    cameraAccessProvider: CameraAccessProvider? = null,
    // C9: notifies the host that this shell instance received the
    // launch-intent seeds, so MainActivity can persist the one-shot
    // consumed flag. A shell that was never composed (Login/onboarding)
    // must not consume seeds delivered for a later unlocked creation.
    onSeedsDelivered: () -> Unit = {},
) {
    LaunchedEffect(Unit) { onSeedsDelivered() }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val currentDestination = ShellDestinations.allDestinations.firstOrNull { destination ->
        currentRoute != null &&
            (currentRoute == destination::class.qualifiedName ||
                currentRoute.endsWith("." + destination::class.simpleName))
    } ?: ShellDestination.Dashboard
    // Single gated title consumed by all three top bars: a gated
    // label never shows before the role loads or without its
    // permission (falls back to Dashboard, mirroring the routes).
    val topBarTitle = shellTopBarTitle(currentDestination, uiState.currentUserRole)
    // Shell-to-catalog one-shot requests (Task 12): deep-link seed,
    // New Item taps and Scan taps bump the nonce so the catalog host
    // consumes each request exactly once. M17 Task 4: Scan opens
    // the scanner sheet and the emitted code rides as scanCode;
    // the host consumes (clears) every request via
    // consumeCatalogRequest, so a consumed scanCode can never
    // re-apply on navigate-away-and-back (spec B4). The nonce
    // counter is monotonic across consumes (seeded from the
    // launch-intent request) so clearing never reuses a nonce the
    // host already consumed.
    var catalogRequest by remember { mutableStateOf(initialCatalogRequest) }
    var catalogRequestNonce by remember {
        mutableLongStateOf(initialCatalogRequest?.nonce ?: 0L)
    }
    var showScanSheet by remember { mutableStateOf(false) }
    // Supplier deep-link seed (M10 Task 10, spec B6): held here
    // and passed to the suppliers host, which consumes it once
    // via the ViewModel's per-id idempotency. No shell
    // affordance creates one - launch intent only, like the
    // catalog seed (warm re-delivery limitation identical).
    var suppliersRequest by remember { mutableStateOf(initialSuppliersRequest) }
    // Invoice deep-link seed (M11 Task 10, spec section 12):
    // shoppi://invoices?invoice=<id> (detail) and the pre-existing
    // shoppi://create-invoice (new editor) arrive as one launch-
    // intent seed parsed in MainActivity; the invoices nav host
    // consumes it and clears it via onConsumeInvoicesRequest
    // below. Warm re-delivery stays launch-intent-only (catalog/
    // suppliers limitation, identical).
    var invoicesRequest by remember { mutableStateOf(initialInvoicesRequest) }
    // Receipts deep-link seed (M13 Task 7, spec section 8):
    // shoppi://receipts?receipt=<id> arrives as one launch-
    // intent seed parsed in MainActivity; the receipts nav host
    // consumes it and clears it via onConsumeReceiptsRequest
    // below. Cross-feature "Receive payment" taps also land here
    // (openReceivePayment): the shell mediates, features never
    // depend on each other.
    var receiptsRequest by remember { mutableStateOf(initialReceiptsRequest) }
    // Cross-feature open requests (M11 Task 10, R3): invoice
    // detail "view customer" and customer purchase-history taps
    // are mediated here - features never depend on each other.
    // Nonces bump per tap so re-opening the same party/invoice
    // after closing its detail applies again, while redelivery of
    // one request object stays idempotent in the consumers.
    var customersRequest by remember { mutableStateOf<CustomersOpenRequest?>(null) }
    var customersRequestNonce by remember { mutableLongStateOf(0L) }
    var invoicesRequestNonce by remember { mutableLongStateOf(0L) }
    var receiptsRequestNonce by remember { mutableLongStateOf(0L) }
    // Ledger deep-link seed (M14 Task 9, spec Dv13):
    // shoppi://ledgers?customer=<id> arrives as one launch-intent
    // seed parsed in MainActivity; the ledgers nav host consumes
    // it and clears it via onConsumeLedgersRequest below.
    // Cross-feature taps also land here: customer detail's
    // Statement button (openLedger with openStatement) - the
    // shell mediates, features never depend on each other.
    var ledgersRequest by remember { mutableStateOf(initialLedgersRequest) }
    var ledgersRequestNonce by remember { mutableLongStateOf(0L) }
    // Purchase-order deep-link seed (M16 Task 6, spec sections
    // 5/7): shoppi://purchase-orders?po=<id> arrives as one
    // launch-intent seed parsed in MainActivity; the
    // purchase-orders nav host consumes it and clears it via
    // onConsumePurchaseOrdersRequest below.
    var purchaseOrdersRequest by remember { mutableStateOf(initialPurchaseOrdersRequest) }
    var purchaseOrdersRequestNonce by remember { mutableLongStateOf(0L) }
    // Dashboard-restock create prefill (M18 Task 5, spec 5.4):
    // set by openPurchaseOrderCreate below (the dashboard
    // Create PO tap translation wired in T8 calls that setter)
    // and consumed once by the PO nav host via
    // onConsumePurchaseOrdersCreateRequest.
    var purchaseOrdersCreateRequest by remember {
        mutableStateOf<PurchaseOrderCreateRequest?>(null)
    }
    var purchaseOrdersCreateRequestNonce by remember { mutableLongStateOf(0L) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    fun navigateTo(destination: ShellDestination) {
        if (BuildConfig.BUILD_TYPE == "benchmark") {
            Trace.beginSection("Shoppi.navigateTo.dispatch")
            try {
                navController.navigate(destination) {
                    launchSingleTop = true
                    restoreState = true
                    popUpTo(navController.graph.startDestinationId) { saveState = true }
                }
            } finally {
                Trace.endSection()
            }
        } else {
            navController.navigate(destination) {
                launchSingleTop = true
                restoreState = true
                popUpTo(navController.graph.startDestinationId) { saveState = true }
            }
        }
    }

    fun openDrawer() {
        scope.launch { drawerState.open() }
    }

    fun closeDrawer() {
        scope.launch { drawerState.close() }
    }

    fun openNewItem() {
        catalogRequestNonce++
        catalogRequest = CatalogOpenRequest(
            newItem = true,
            nonce = catalogRequestNonce,
        )
        navigateTo(ShellDestination.StockCatalog)
    }

    fun openCatalog() {
        navigateTo(ShellDestination.StockCatalog)
    }

    fun openScannedCode(code: String) {
        showScanSheet = false
        catalogRequestNonce++
        catalogRequest = CatalogOpenRequest(
            scanCode = code,
            nonce = catalogRequestNonce,
        )
        navigateTo(ShellDestination.StockCatalog)
    }

    fun consumeCatalogRequest() {
        catalogRequest = null
    }

    fun openInvoice(invoiceId: String) {
        invoicesRequestNonce++
        invoicesRequest = InvoiceOpenRequest(
            invoiceId = invoiceId,
            nonce = invoicesRequestNonce,
        )
        navigateTo(ShellDestination.CreateInvoice)
    }

    fun openCustomer(partyId: String, openOpeningDebt: Boolean = false) {
        customersRequestNonce++
        customersRequest = CustomersOpenRequest(
            customerId = partyId,
            nonce = customersRequestNonce,
            openOpeningDebt = openOpeningDebt,
        )
        navigateTo(ShellDestination.Customers)
    }

    // Ledger detail "Edit opening debt" (M14 Task 9, spec Dv12):
    // routes through the customers mediator with the editor flag;
    // the parties ViewModel applies it only after the detail load
    // lands (spec B3) and its own admin guard stays authoritative.
    fun openCustomerForOpeningDebt(partyId: String) {
        openCustomer(partyId, openOpeningDebt = true)
    }

    fun consumeInvoicesRequest() {
        invoicesRequest = null
    }

    fun openReceivePayment(partyId: String) {
        receiptsRequestNonce++
        receiptsRequest = ReceiptsOpenRequest(
            partyId = partyId,
            nonce = receiptsRequestNonce,
        )
        navigateTo(ShellDestination.Receipts)
    }

    fun consumeReceiptsRequest() {
        receiptsRequest = null
    }

    // Symmetric to openInvoice (M14 Task 9, spec section 6): a
    // ledger receipt history tap opens the receipt detail through
    // the receipts host's existing request consumption.
    fun openReceipt(receiptId: String) {
        receiptsRequestNonce++
        receiptsRequest = ReceiptsOpenRequest(
            receiptId = receiptId,
            nonce = receiptsRequestNonce,
        )
        navigateTo(ShellDestination.Receipts)
    }

    fun openLedger(partyId: String, openStatement: Boolean = false) {
        ledgersRequestNonce++
        ledgersRequest = LedgersOpenRequest(
            partyId = partyId,
            openStatement = openStatement,
            nonce = ledgersRequestNonce,
        )
        navigateTo(ShellDestination.Ledgers)
    }

    // Customer detail Statement button (M14 Task 9, spec Dv12):
    // lands straight on the statement preview.
    fun openStatement(partyId: String) {
        openLedger(partyId, openStatement = true)
    }

    fun consumeLedgersRequest() {
        ledgersRequest = null
    }

    fun openPurchaseOrder(poId: String) {
        purchaseOrdersRequestNonce++
        purchaseOrdersRequest = PurchaseOrdersOpenRequest(
            poId = poId,
            nonce = purchaseOrdersRequestNonce,
        )
        navigateTo(ShellDestination.PurchaseOrders)
    }

    fun consumePurchaseOrdersRequest() {
        purchaseOrdersRequest = null
    }

    fun openPurchaseOrderCreate(
        supplierId: String,
        itemId: String,
        quantityMilli: Long,
    ) {
        purchaseOrdersCreateRequestNonce++
        purchaseOrdersCreateRequest = PurchaseOrderCreateRequest(
            supplierId = supplierId,
            itemId = itemId,
            quantityMilli = quantityMilli,
            nonce = purchaseOrdersCreateRequestNonce,
        )
        navigateTo(ShellDestination.PurchaseOrders)
    }

    fun consumePurchaseOrdersCreateRequest() {
        purchaseOrdersCreateRequest = null
    }

    // Dashboard callback translations (M18 Task 8, spec 5.2-5.5):
    // metric/item/quick-add/restock taps become catalog open
    // requests on the shipped nonce counter; a null metric status
    // (Total SKUs card) navigates plainly. Create PO goes through
    // the openPurchaseOrderCreate setter above - its nonce counter
    // owns the prefill - never an ad-hoc request construction.
    fun openCatalogMetric(status: StockStatusFilter?) {
        if (status != null) {
            catalogRequestNonce++
            catalogRequest = CatalogOpenRequest(
                stockStatus = status,
                nonce = catalogRequestNonce,
            )
        }
        navigateTo(ShellDestination.StockCatalog)
    }

    fun openCatalogItem(itemId: String) {
        catalogRequestNonce++
        catalogRequest = CatalogOpenRequest(
            itemId = itemId,
            nonce = catalogRequestNonce,
        )
        navigateTo(ShellDestination.StockCatalog)
    }

    // Analytics category-bar tap (M19 spec 5.1): same catalog
    // request setter discipline as openCatalogItem - nonce bump
    // on the shared catalog counter, plain-browse category seed
    // consumed last by the catalog host.
    fun openCatalogCategory(categoryId: String) {
        catalogRequestNonce++
        catalogRequest = CatalogOpenRequest(
            categoryId = categoryId,
            nonce = catalogRequestNonce,
        )
        navigateTo(ShellDestination.StockCatalog)
    }

    // Analytics spend-bar tap (M19 spec 5.1): the existing
    // SuppliersOpenRequest setter discipline from
    // applySearchNavigation - the shipped request shape carries
    // no nonce field, so it passes through untouched.
    fun openSupplier(supplierId: String) {
        suppliersRequest = SuppliersOpenRequest(supplierId = supplierId)
        navigateTo(ShellDestination.Suppliers)
    }

    fun openCatalogQuickAdd(presetKey: String?) {
        catalogRequestNonce++
        catalogRequest = CatalogOpenRequest(
            newItem = true,
            presetKey = presetKey,
            nonce = catalogRequestNonce,
        )
        navigateTo(ShellDestination.StockCatalog)
    }

    fun openDashboardCreatePo(target: DashboardRestockTarget) {
        openPurchaseOrderCreate(
            supplierId = target.supplierId,
            itemId = target.itemId,
            quantityMilli = target.quantityMilli,
        )
    }

    // Notification-row navigation (M18 Task 8, spec 5.7): the
    // ViewModel already marked the row read before this callback;
    // ITEM opens catalog detail, PURCHASE_ORDER opens PO detail
    // through the shipped setter, NONE (system rows) is a no-op.
    fun openNotificationReference(
        referenceType: NotificationReferenceType,
        referenceId: String?,
    ) {
        when (referenceType) {
            NotificationReferenceType.ITEM ->
                referenceId?.let { openCatalogItem(it) }

            NotificationReferenceType.PURCHASE_ORDER ->
                referenceId?.let { openPurchaseOrder(it) }

            NotificationReferenceType.NONE -> Unit
        }
    }

    // Global-search navigation application (M18 Task 8): the pure
    // translator maps the emission; this site stamps the
    // incremented nonce per destination counter and navigates.
    // SuppliersOpenRequest carries no nonce field (shipped shape),
    // so its request passes through untouched.
    fun applySearchNavigation(nav: SearchNavigation) {
        when (val effect = translateSearchNavigation(nav)) {
            is SearchNavigationEffect.OpenCatalog -> {
                catalogRequestNonce++
                catalogRequest = effect.request.copy(nonce = catalogRequestNonce)
                navigateTo(ShellDestination.StockCatalog)
            }

            is SearchNavigationEffect.OpenCustomers -> {
                customersRequestNonce++
                customersRequest = effect.request.copy(nonce = customersRequestNonce)
                navigateTo(ShellDestination.Customers)
            }

            is SearchNavigationEffect.OpenSuppliers -> {
                suppliersRequest = effect.request
                navigateTo(ShellDestination.Suppliers)
            }

            is SearchNavigationEffect.OpenInvoices -> {
                invoicesRequestNonce++
                invoicesRequest = effect.request.copy(nonce = invoicesRequestNonce)
                navigateTo(ShellDestination.CreateInvoice)
            }

            is SearchNavigationEffect.OpenPurchaseOrders ->
                openPurchaseOrder(effect.request.poId)

            is SearchNavigationEffect.OpenPurchaseOrderCreate ->
                openPurchaseOrderCreate(
                    supplierId = effect.request.supplierId,
                    itemId = effect.request.itemId,
                    quantityMilli = effect.request.quantityMilli,
                )

            is SearchNavigationEffect.NavigateTo ->
                navigateTo(effect.destination)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isCompact = maxWidth < MediumBreakpoint
        val isMedium = !isCompact && maxWidth < ExpandedBreakpoint

        // The modal drawer wraps every width to keep the NavHost's
        // composition identity, but its content is composed only at compact
        // width. Leaving compact with the drawer Open would strand the M3
        // scrim over an empty drawer content - its onClose is a no-op while
        // gestures are disabled, so the whole shell would be untappable
        // until a rotate-back or system Back (branch-review I2). Snap shut
        // on the way out (no animation, so no scrim frame survives), and
        // returning to compact then starts closed. Snap UNCONDITIONALLY:
        // M3's isOpen is the SETTLED value, so guarding on it skips a drawer
        // caught mid-open-animation/partial-drag — the in-flight open() then
        // settles Open against the placeholder and the trap returns (R1).
        // snapTo cancels that in-flight animation via the anchored-drag gate.
        LaunchedEffect(isCompact) {
            if (!isCompact) {
                drawerState.snapTo(DrawerValue.Closed)
            }
        }

        // C9: the adaptive chrome is composed at fixed call sites and
        // wraps ONE NavHost below. Previously each width branch owned
        // its own ShellNavHost, so crossing a breakpoint disposed the
        // graph and reset the destination/back stack. These lambdas
        // only render chrome - no navigation state lives in them.
        val drawerContent: @Composable () -> Unit = {
            Column(
                modifier = Modifier
                    .width(ShoppiLayout.drawerWidth)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surface)
                    .shoppiScreenInsets(),
            ) {
                Text(
                    text = "Shoppi",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(ShoppiSpacing.large),
                )
                GroupedDestinationList(
                    grouped = uiState.groupedVisibleDestinations,
                    current = currentDestination,
                    onNavigate = { destination ->
                        closeDrawer()
                        navigateTo(destination)
                    },
                    darkSidebar = false,
                )
            }
        }

        val leadingNav: @Composable () -> Unit = {
            when {
                isCompact -> Unit // the modal drawer provides compact navigation
                isMedium -> {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.shoppiScreenInsets(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                        ) {
                            uiState.visibleDestinations.forEach { destination ->
                                NavigationRailItem(
                                    selected = currentDestination == destination,
                                    onClick = { navigateTo(destination) },
                                    icon = { Icon(iconFor(destination), contentDescription = null) },
                                    label = { Text(destination.label) },
                                    alwaysShowLabel = false,
                                )
                            }
                        }
                    }
                }
                !uiState.sidebarCollapsed -> {
                    Column(
                        modifier = Modifier
                            .width(ShoppiLayout.sidebarWidth)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .shoppiScreenInsets(),
                    ) {
                        Text(
                            text = "Shoppi",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(ShoppiSpacing.large),
                        )
                        GroupedDestinationList(
                            grouped = uiState.groupedVisibleDestinations,
                            current = currentDestination,
                            onNavigate = { navigateTo(it) },
                            darkSidebar = true,
                        )
                    }
                }
                else -> {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.width(ShoppiLayout.collapsedRailWidth)
                            .shoppiScreenInsets(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxHeight().verticalScroll(rememberScrollState()),
                        ) {
                            uiState.visibleDestinations.forEach { destination ->
                                NavigationRailItem(
                                    selected = currentDestination == destination,
                                    onClick = { navigateTo(destination) },
                                    icon = {
                                        Icon(
                                            iconFor(destination),
                                            contentDescription = destination.label,
                                            tint = if (currentDestination == destination) {
                                                MaterialTheme.colorScheme.onSecondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    },
                                    colors = NavigationRailItemDefaults.colors(
                                        indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
                                        selectedTextColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                    label = { Text(destination.label) },
                                )
                            }
                        }
                    }
                }
            }
        }

        val topBar: @Composable () -> Unit = {
            val navigationIcon: (@Composable () -> Unit)? = when {
                isCompact -> {
                    {
                        IconButton(onClick = ::openDrawer) {
                            Icon(ShoppiIcons.Menu, contentDescription = "Open navigation menu")
                        }
                    }
                }
                isMedium -> null
                else -> {
                    {
                        IconButton(onClick = viewModel::onToggleSidebarCollapsed) {
                            Icon(
                                if (uiState.sidebarCollapsed) ShoppiIcons.Menu else ShoppiIcons.MenuOpen,
                                contentDescription = if (uiState.sidebarCollapsed) {
                                    "Expand sidebar"
                                } else {
                                    "Collapse sidebar"
                                },
                            )
                        }
                    }
                }
            }
            ShellTopBar(
                title = topBarTitle,
                navigationIcon = navigationIcon,
                uiState = uiState,
                unreadNotifications = unreadNotifications,
                onSearch = { navigateTo(ShellDestination.Search) },
                onScan = { showScanSheet = true },
                onNotifications = { navigateTo(ShellDestination.Notifications) },
                onNewItem = { openNewItem() },
                onSettings = { navigateTo(ShellDestination.Settings) },
                onLock = onLock,
                compact = isCompact,
            )
        }

        val bottomBar: @Composable () -> Unit = {
            if (isCompact) {
                NavigationBar(windowInsets = NavigationBarDefaults.windowInsets) {
                    ShellDestinations.bottomBarDestinations
                        .filter { it in uiState.visibleDestinations }
                        .forEach { destination ->
                            NavigationBarItem(
                                selected = currentDestination == destination,
                                onClick = { navigateTo(destination) },
                                icon = { Icon(iconFor(destination), contentDescription = null) },
                                label = { Text(destination.bottomBarLabel) },
                            )
                        }
                    NavigationBarItem(
                        selected = false,
                        onClick = ::openDrawer,
                        icon = { Icon(ShoppiIcons.MoreHoriz, contentDescription = null) },
                        label = { Text("More") },
                    )
                }
            }
        }

        // The drawer wraps every width (gestures disabled off compact)
        // so the content slot - and the NavHost inside it - keeps the
        // same composition identity across a width crossing. On
        // tablet the drawer is never opened, so it is visually inert.
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = isCompact,
            // Only compose the drawer's semantics at compact width:
            // a closed drawer on tablet would otherwise contribute
            // off-screen duplicate destination nodes. Keep an INERT
            // placeholder measurable at expanded width so M3's drawer
            // anchors stay valid: an empty sheet collapses Closed/Open
            // to offset 0, which would reopen a snapped-Closed drawer on
            // return to compact (branch-review I2).
            drawerContent = {
                if (isCompact) {
                    drawerContent()
                } else {
                    Spacer(Modifier.width(ShoppiLayout.drawerWidth).fillMaxHeight())
                }
            },
        ) {
            Scaffold(
                topBar = { if (isCompact) topBar() },
                bottomBar = { if (isCompact) bottomBar() },
            ) { padding ->
                Row(modifier = Modifier.fillMaxSize()) {
                    leadingNav()
                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        if (!isCompact) topBar()
                        // The ONLY NavHost call in the shell. Chrome
                        // changes around it; the graph, current entry
                        // and back stack survive the width change.
                        ShellNavHost(
                            navController = navController,
                            visibleDestinations = uiState.visibleDestinations,
                            currentUserRole = uiState.currentUserRole,
                            initialSettingsTab = initialSettingsTab,
                            settingsContent = settingsContent,
                            catalogRequest = catalogRequest,
                            catalogContent = catalogContent,
                            customersContent = customersContent,
                            suppliersRequest = suppliersRequest,
                            suppliersContent = suppliersContent,
                            customersRequest = customersRequest,
                            invoicesContent = invoicesContent,
                            invoicesRequest = invoicesRequest,
                            receiptsContent = receiptsContent,
                            receiptsRequest = receiptsRequest,
                            ledgersContent = ledgersContent,
                            ledgersRequest = ledgersRequest,
                            daybookContent = daybookContent,
                            purchaseOrdersContent = purchaseOrdersContent,
                            purchaseOrdersRequest = purchaseOrdersRequest,
                            purchaseOrdersCreateRequest = purchaseOrdersCreateRequest,
                            dashboardContent = dashboardContent,
                            notificationsContent = notificationsContent,
                            searchContent = searchContent,
                            analyticsContent = analyticsContent,
                            insightsContent = insightsContent,
                            onDashboardMetricTap = ::openCatalogMetric,
                            onDashboardItemTap = ::openCatalogItem,
                            onDashboardCreatePo = ::openDashboardCreatePo,
                            onDashboardLogReceipt = ::openCatalogItem,
                            onDashboardOpenPurchaseOrders = { navigateTo(ShellDestination.PurchaseOrders) },
                            onDashboardOpenDaybook = { navigateTo(ShellDestination.Daybook) },
                            onDashboardQuickAddPreset = ::openCatalogQuickAdd,
                            onDashboardOpenInsights = { navigateTo(ShellDestination.AiInsights) },
                            onAnalyticsCategoryTap = ::openCatalogCategory,
                            onAnalyticsItemTap = ::openCatalogItem,
                            onAnalyticsSupplierTap = ::openSupplier,
                            onInsightsItemTap = ::openCatalogItem,
                            onNotificationNavigate = ::openNotificationReference,
                            onSearchNavigate = ::applySearchNavigation,
                            onOpenInvoice = ::openInvoice,
                            onOpenCustomer = ::openCustomer,
                            onReceivePayment = ::openReceivePayment,
                            onOpenReceipt = ::openReceipt,
                            onOpenStatement = ::openStatement,
                            onEditOpeningDebt = ::openCustomerForOpeningDebt,
                            onConsumeCatalogRequest = ::consumeCatalogRequest,
                            onConsumeInvoicesRequest = ::consumeInvoicesRequest,
                            onConsumeReceiptsRequest = ::consumeReceiptsRequest,
                            onConsumeLedgersRequest = ::consumeLedgersRequest,
                            onConsumePurchaseOrdersRequest = ::consumePurchaseOrdersRequest,
                            onConsumePurchaseOrdersCreateRequest = ::consumePurchaseOrdersCreateRequest,
                            onViewAllInCatalog = ::openCatalog,
                            modifier = if (isCompact) {
                                Modifier.fillMaxSize().padding(padding)
                            } else {
                                Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)
                            },
                        )
                    }
                }
            }
        }
    }

    // Scanner sheet hosted once at shell level (M17 Task 4),
    // outside the three layout branches so it survives layout
    // switches; every layout's Scan affordance opens it. The
    // first emitted code closes the sheet and navigates to the
    // catalog with a scanCode request (exact resolution there).
    if (showScanSheet) {
        SingleShotScannerSheet(
            onCode = { code -> openScannedCode(code) },
            onDismiss = { showScanSheet = false },
            detector = barcodeDetector,
            cameraAccessProvider = cameraAccessProvider,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShellTopBar(
    title: String,
    navigationIcon: (@Composable () -> Unit)?,
    uiState: ShellUiState,
    unreadNotifications: Int = 0,
    onSearch: () -> Unit,
    onScan: () -> Unit,
    onNotifications: () -> Unit,
    onNewItem: () -> Unit,
    onSettings: () -> Unit,
    onLock: () -> Unit,
    compact: Boolean = false,
) {
    var profileExpanded by rememberSaveable { mutableStateOf(false) }
    var overflowExpanded by remember { mutableStateOf(false) }
    val displayName = uiState.currentUserName?.takeIf { it.isNotBlank() } ?: "Store User"
    val settingsVisible = ShellDestination.Settings in uiState.visibleDestinations
    // Web Header gates New Item with create_item: CREATE_ITEM
    // semantics (Task 12), matching the catalog VM gate.
    val newItemVisible = newItemVisibleFor(uiState.currentUserRole)
    TopAppBar(
        title = { Text(title, maxLines = 1) },
        navigationIcon = { navigationIcon?.invoke() },
        actions = {
            IconButton(onClick = onSearch) {
                Icon(ShoppiIcons.Search, contentDescription = "Search")
            }
            if (!compact) {
                IconButton(onClick = onScan) {
                    Icon(ShoppiIcons.QrCodeScanner, contentDescription = "Scan barcode")
                }
            }
            // Bell badge (web NotificationBell.tsx): 99+ cap, hidden
            // at 0, aria "N unread notifications" (raw count) else
            // plain "Notifications". Default 0 keeps bare previews
            // and shell tests compiling/rendering unchanged.
            BadgedBox(
                badge = {
                    if (unreadNotifications > 0) {
                        Badge {
                            Text(text = if (unreadNotifications > 99) "99+" else unreadNotifications.toString())
                        }
                    }
                },
                modifier = Modifier.testTag("shell-notifications-bell"),
            ) {
                IconButton(onClick = onNotifications) {
                    Icon(
                        ShoppiIcons.Notifications,
                        contentDescription = if (unreadNotifications > 0) {
                            "$unreadNotifications unread notifications"
                        } else {
                            "Notifications"
                        },
                    )
                }
            }
            if (!compact && newItemVisible) {
                IconButton(onClick = onNewItem) {
                    Icon(ShoppiIcons.Add, contentDescription = "New Item")
                }
            }
            if (compact) {
                // Compact width: Scan and New Item move into this
                // overflow menu so the destination title fits in
                // full. Same handlers and CREATE_ITEM gate as the
                // direct buttons at medium/expanded widths.
                Box {
                    IconButton(onClick = { overflowExpanded = true }) {
                        Icon(ShoppiIcons.MoreVert, contentDescription = "More actions")
                    }
                    ShoppiDropdownMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false },
                    ) {
                        ShoppiDropdownMenuItem(
                            text = { Text("Scan barcode") },
                            leadingIcon = {
                                Icon(ShoppiIcons.QrCodeScanner, contentDescription = null)
                            },
                            onClick = {
                                overflowExpanded = false
                                onScan()
                            },
                        )
                        if (newItemVisible) {
                            ShoppiDropdownMenuItem(
                                text = { Text("New Item") },
                                leadingIcon = {
                                    Icon(ShoppiIcons.Add, contentDescription = null)
                                },
                                onClick = {
                                    overflowExpanded = false
                                    onNewItem()
                                },
                            )
                        }
                    }
                }
            }
            Box {
                IconButton(onClick = { profileExpanded = true }, modifier = Modifier.semantics { contentDescription = "User menu" }) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                        Box(
                            modifier = Modifier.width(ShoppiSpacing.extraLarge).height(ShoppiSpacing.extraLarge),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = displayName.firstOrNull()?.uppercaseChar()?.toString() ?: "S",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
                ShoppiDropdownMenu(expanded = profileExpanded, onDismissRequest = { profileExpanded = false }) {
                    ShoppiDropdownMenuItem(
                        text = {
                            Column {
                                Text(displayName)
                                uiState.currentUserRole?.let { Text(it.shellDisplayLabel()) }
                            }
                        },
                        onClick = {},
                        enabled = false,
                    )
                    if (settingsVisible) {
                        // Web UserAccountMenu.tsx profile entry; the
                        // sidebar destination label stays "Settings".
                        ShoppiDropdownMenuItem(
                            text = { Text("Company Settings") },
                            leadingIcon = { Icon(ShoppiIcons.Settings, contentDescription = null) },
                            onClick = {
                                profileExpanded = false
                                onSettings()
                            },
                        )
                    }
                    ShoppiDropdownMenuItem(
                        text = { Text("Lock now") },
                        leadingIcon = { Icon(ShoppiIcons.Lock, contentDescription = null) },
                        onClick = {
                            profileExpanded = false
                            onLock()
                        },
                    )
                }
            }
        },
        windowInsets = TopAppBarDefaults.windowInsets,
    )
}

@Composable
private fun GroupedDestinationList(
    grouped: List<VisibleDestinationGroup>,
    current: ShellDestination,
    onNavigate: (ShellDestination) -> Unit,
    darkSidebar: Boolean,
) {
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = ShoppiSpacing.small)) {
        Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            grouped.forEach { groupEntry ->
            Text(
                text = groupEntry.group.label,
                style = MaterialTheme.typography.labelSmall,
                color = if (darkSidebar) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(horizontal = ShoppiSpacing.medium, vertical = ShoppiSpacing.small),
            )
            groupEntry.destinations.forEach { destination ->
                if (darkSidebar) {
                    NavigationDrawerItem(
                        label = { Text(destination.label) },
                        selected = current == destination,
                        onClick = { onNavigate(destination) },
                        icon = { Icon(iconFor(destination), contentDescription = null) },
                        colors = NavigationDrawerItemDefaults.colors(
                            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            unselectedContainerColor = Color.Transparent,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                        modifier = Modifier.padding(vertical = ShoppiSpacing.extraSmall),
                    )
                } else {
                    NavigationDrawerItem(
                        label = { Text(destination.label) },
                        selected = current == destination,
                        onClick = { onNavigate(destination) },
                        icon = { Icon(iconFor(destination), contentDescription = null) },
                        modifier = Modifier.padding(vertical = ShoppiSpacing.extraSmall),
                    )
                }
            }
            Spacer(modifier = Modifier.height(ShoppiSpacing.small))
            }
        }
    }
}

@Composable
private fun NavigationTransitionTrace(
    entry: NavBackStackEntry,
    transition: Transition<EnterExitState>,
    label: String,
) {
    LaunchedEffect(entry, transition) {
        var cookie: Int? = null
        try {
            snapshotFlow {
                Triple(transition.currentState, transition.targetState, transition.isRunning)
            }.collect { (current, target, running) ->
                if (cookie == null && current != EnterExitState.Visible &&
                    target == EnterExitState.Visible
                ) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val nextCookie = navigationTraceCookie.incrementAndGet()
                        cookie = nextCookie
                        Trace.beginAsyncSection(label, nextCookie)
                    } else {
                        navigationTraceMarker("$label.attempt")
                        cookie = 0
                    }
                }
                val settledVisible = current == EnterExitState.Visible &&
                    target == EnterExitState.Visible && !running
                val cancelled = cookie != null && target != EnterExitState.Visible
                if (cookie != null && (settledVisible || cancelled)) {
                    val outcomeLabel = if (settledVisible) "$label.settled" else "$label.interrupted"
                    navigationTraceMarker(outcomeLabel)
                    val activeCookie = cookie
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && activeCookie != null) {
                        Trace.endAsyncSection(label, activeCookie)
                    }
                    cookie = null
                }
            }
        } finally {
            cookie?.let { activeCookie ->
                navigationTraceMarker("$label.interrupted")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Trace.endAsyncSection(label, activeCookie)
                }
            }
        }
    }
}

private fun navigationTraceMarker(label: String) {
    Trace.beginSection(label)
    Trace.endSection()
}

@Composable
private fun ShellNavHost(
    navController: NavHostController,
    visibleDestinations: List<ShellDestination>,
    currentUserRole: Role?,
    initialSettingsTab: SettingsTab? = null,
    settingsContent: (@Composable (SettingsTab?, (String) -> Unit) -> Unit)? = null,
    catalogRequest: CatalogOpenRequest? = null,
    catalogContent: (@Composable (CatalogOpenRequest?, Role?, () -> Unit) -> Unit)? = null,
    customersContent: (@Composable (CustomersOpenRequest?, Role?, (String) -> Unit, (String) -> Unit, (String) -> Unit) -> Unit)? = null,
    suppliersRequest: SuppliersOpenRequest? = null,
    suppliersContent: (@Composable (SuppliersOpenRequest?, Role?, () -> Unit) -> Unit)? = null,
    customersRequest: CustomersOpenRequest? = null,
    invoicesContent: (@Composable (InvoiceOpenRequest?, Role?, (String) -> Unit, (String) -> Unit, () -> Unit) -> Unit)? = null,
    invoicesRequest: InvoiceOpenRequest? = null,
    receiptsContent: (@Composable (ReceiptsOpenRequest?, Role?, (String) -> Unit, () -> Unit) -> Unit)? = null,
    receiptsRequest: ReceiptsOpenRequest? = null,
    ledgersContent: (@Composable (LedgersOpenRequest?, Role?, (String) -> Unit, (String) -> Unit, (String) -> Unit, (String) -> Unit, () -> Unit) -> Unit)? = null,
    ledgersRequest: LedgersOpenRequest? = null,
    daybookContent: (@Composable ((String) -> Unit, (String) -> Unit) -> Unit)? = null,
    purchaseOrdersContent: (@Composable (PurchaseOrdersOpenRequest?, Role?, () -> Unit, PurchaseOrderCreateRequest?, () -> Unit) -> Unit)? = null,
    purchaseOrdersRequest: PurchaseOrdersOpenRequest? = null,
    purchaseOrdersCreateRequest: PurchaseOrderCreateRequest? = null,
    dashboardContent: (@Composable ((StockStatusFilter?) -> Unit, (String) -> Unit, (DashboardRestockTarget) -> Unit, (String) -> Unit, () -> Unit, () -> Unit, (String?) -> Unit, () -> Unit) -> Unit)? = null,
    notificationsContent: (@Composable ((NotificationReferenceType, String?) -> Unit) -> Unit)? = null,
    searchContent: (@Composable ((SearchNavigation) -> Unit) -> Unit)? = null,
    analyticsContent: (@Composable ((String) -> Unit, (String) -> Unit, (String) -> Unit) -> Unit)? = null,
    insightsContent: (@Composable ((String) -> Unit) -> Unit)? = null,
    onDashboardMetricTap: (StockStatusFilter?) -> Unit = {},
    onDashboardItemTap: (String) -> Unit = {},
    onDashboardCreatePo: (DashboardRestockTarget) -> Unit = {},
    onDashboardLogReceipt: (String) -> Unit = {},
    onDashboardOpenPurchaseOrders: () -> Unit = {},
    onDashboardOpenDaybook: () -> Unit = {},
    onDashboardQuickAddPreset: (String?) -> Unit = {},
    onDashboardOpenInsights: () -> Unit = {},
    onAnalyticsCategoryTap: (String) -> Unit = {},
    onAnalyticsItemTap: (String) -> Unit = {},
    onAnalyticsSupplierTap: (String) -> Unit = {},
    onInsightsItemTap: (String) -> Unit = {},
    onNotificationNavigate: (NotificationReferenceType, String?) -> Unit = { _, _ -> },
    onSearchNavigate: (SearchNavigation) -> Unit = {},
    onOpenInvoice: (String) -> Unit = {},
    onOpenCustomer: (String) -> Unit = {},
    onReceivePayment: (String) -> Unit = {},
    onOpenReceipt: (String) -> Unit = {},
    onOpenStatement: (String) -> Unit = {},
    onEditOpeningDebt: (String) -> Unit = {},
    onConsumeCatalogRequest: () -> Unit = {},
    onConsumeInvoicesRequest: () -> Unit = {},
    onConsumeReceiptsRequest: () -> Unit = {},
    onConsumeLedgersRequest: () -> Unit = {},
    onConsumePurchaseOrdersRequest: () -> Unit = {},
    onConsumePurchaseOrdersCreateRequest: () -> Unit = {},
    onViewAllInCatalog: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val roleLoaded = currentUserRole != null
    val transitions = rememberShoppiNavTransitions<NavBackStackEntry>()
    val enterTransition = transitions.enterTransition
    val exitTransition = transitions.exitTransition
    val popEnterTransition = transitions.popEnterTransition
    val popExitTransition = transitions.popExitTransition
    NavHost(
        navController = navController,
        startDestination = ShellDestination.Dashboard,
        modifier = modifier,
        enterTransition = { enterTransition(this) },
        exitTransition = { exitTransition(this) },
        popEnterTransition = { popEnterTransition(this) },
        popExitTransition = { popExitTransition(this) },
    ) {
        // Deep links are shoppi://<destination> (manifest scheme on
        // MainActivity). Permission-gated destinations render only
        // when visible for the loaded role; a gated deep link for a
        // role without access redirects to Dashboard and the gated
        // placeholder is never composed.
        composable<ShellDestination.Dashboard>(
            deepLinks = listOf(navDeepLink { uriPattern = "shoppi://dashboard" }),
        ) { entry ->
            if (BuildConfig.BUILD_TYPE == "benchmark") {
                NavigationTransitionTrace(entry, transition, "Shoppi.navigation.dashboard")
            }
            // Real dashboard when the host supplies it (MainActivity,
            // M18 Task 8); the placeholder remains the default for
            // previews/tests that render the shell alone. Dashboard
            // requires no permission, so it stays ungated like the
            // shipped start destination. Callback translations live
            // in ShoppiShell, which owns the request nonces.
            if (dashboardContent != null) {
                dashboardContent(
                    onDashboardMetricTap,
                    onDashboardItemTap,
                    onDashboardCreatePo,
                    onDashboardLogReceipt,
                    onDashboardOpenPurchaseOrders,
                    onDashboardOpenDaybook,
                    onDashboardQuickAddPreset,
                    onDashboardOpenInsights,
                )
            } else {
                DestinationPlaceholder(ShellDestination.Dashboard)
            }
        }
        composable<ShellDestination.CreateInvoice>(
            deepLinks = listOf(
                // Pre-existing link: lands on Invoices; MainActivity
                // seeds the new-editor open request from the launch
                // intent so the nav host opens the editor directly.
                navDeepLink { uriPattern = "shoppi://create-invoice" },
                navDeepLink { uriPattern = "shoppi://invoices" },
                // Invoice detail link (M11 Task 10, spec section
                // 12): lands on Invoices; MainActivity seeds the
                // detail open request from the launch-intent query
                // (the destination itself carries no argument - same
                // pattern as the catalog/supplier links).
                navDeepLink { uriPattern = "shoppi://invoices?invoice={invoiceId}" },
            ),
        ) { entry ->
            if (BuildConfig.BUILD_TYPE == "benchmark") {
                NavigationTransitionTrace(entry, transition, "Shoppi.navigation.invoice")
            }
            GatedDestination(
                ShellDestination.CreateInvoice,
                visibleDestinations,
                roleLoaded,
                navController,
            ) {
                // Real invoices screen when the host supplies it
                // (MainActivity); the placeholder remains the default
                // for previews/tests that render the shell alone.
                // The open-customer callback backs the invoice
                // detail party row (spec section 12.3); the consume
                // callback clears the launch-intent seed after the
                // nav host navigates (Task 8).
                if (invoicesContent != null) {
                    invoicesContent(
                        invoicesRequest,
                        currentUserRole,
                        onOpenCustomer,
                        onReceivePayment,
                        onConsumeInvoicesRequest,
                    )
                } else {
                    DestinationPlaceholder(ShellDestination.CreateInvoice)
                }
            }
        }
        composable<ShellDestination.Customers>(
            deepLinks = listOf(navDeepLink { uriPattern = "shoppi://customers" }),
        ) {
            GatedDestination(
                ShellDestination.Customers,
                visibleDestinations,
                roleLoaded,
                navController,
            ) {
                // Real customers screen when the host supplies it
                // (MainActivity); the placeholder remains the default
                // for previews/tests that render the shell alone.
                if (customersContent != null) {
                    customersContent(
                        customersRequest,
                        currentUserRole,
                        onOpenInvoice,
                        onReceivePayment,
                        onOpenStatement,
                    )
                } else {
                    DestinationPlaceholder(ShellDestination.Customers)
                }
            }
        }
        composable<ShellDestination.Receipts>(
            deepLinks = listOf(
                navDeepLink { uriPattern = "shoppi://receipts" },
                // Receipt detail link (M13 Task 7, spec section 8):
                // lands on Receipts; MainActivity seeds the detail
                // open request from the launch-intent query (the
                // destination itself carries no argument - same
                // pattern as the invoice links above).
                navDeepLink { uriPattern = "shoppi://receipts?receipt={receiptId}" },
            ),
        ) {
            GatedDestination(
                ShellDestination.Receipts,
                visibleDestinations,
                roleLoaded,
                navController,
            ) {
                // Real receipts screen when the host supplies it
                // (MainActivity); the placeholder remains the default
                // for previews/tests that render the shell alone.
                // The open-invoice callback backs the detail
                // allocation rows; the consume callback clears the
                // shell seed after the nav host navigates.
                if (receiptsContent != null) {
                    receiptsContent(
                        receiptsRequest,
                        currentUserRole,
                        onOpenInvoice,
                        onConsumeReceiptsRequest,
                    )
                } else {
                    DestinationPlaceholder(ShellDestination.Receipts)
                }
            }
        }
        composable<ShellDestination.Daybook>(
            deepLinks = listOf(navDeepLink { uriPattern = "shoppi://daybook" }),
        ) {
            GatedDestination(
                ShellDestination.Daybook,
                visibleDestinations,
                roleLoaded,
                navController,
            ) {
                // Real daybook screen when the host supplies it
                // (MainActivity, M15 Task 7); the placeholder
                // remains when daybookContent is null (previews/
                // tests that render the shell alone). Row taps
                // thread through the shell invoice/receipt
                // mediators - no new request type or deep link.
                if (daybookContent != null) {
                    daybookContent(onOpenInvoice, onOpenReceipt)
                } else {
                    DestinationPlaceholder(ShellDestination.Daybook)
                }
            }
        }
        composable<ShellDestination.Ledgers>(
            deepLinks = listOf(
                navDeepLink { uriPattern = "shoppi://ledgers" },
                // Ledger detail link (M14 Task 9, spec Dv13):
                // lands on Ledgers; MainActivity seeds the detail
                // open request from the launch-intent query (the
                // destination itself carries no argument - same
                // pattern as the invoice links above).
                navDeepLink { uriPattern = "shoppi://ledgers?customer={customerId}" },
            ),
        ) {
            GatedDestination(
                ShellDestination.Ledgers,
                visibleDestinations,
                roleLoaded,
                navController,
            ) {
                // Real ledgers screen when the host supplies it
                // (MainActivity); the placeholder remains the default
                // for previews/tests that render the shell alone.
                // The open-invoice/open-receipt callbacks back the
                // detail history rows; Receive and Edit-opening-debt
                // route back through the shell mediators; the consume
                // callback clears the shell seed after the nav host
                // navigates.
                if (ledgersContent != null) {
                    ledgersContent(
                        ledgersRequest,
                        currentUserRole,
                        onOpenInvoice,
                        onOpenReceipt,
                        onReceivePayment,
                        onEditOpeningDebt,
                        onConsumeLedgersRequest,
                    )
                } else {
                    DestinationPlaceholder(ShellDestination.Ledgers)
                }
            }
        }
        composable<ShellDestination.StockCatalog>(
            deepLinks = listOf(
                navDeepLink { uriPattern = "shoppi://stock-catalog" },
                // Legacy URI: lands on the catalog; MainActivity seeds
                // the new-item request from the intent host/query.
                navDeepLink { uriPattern = "shoppi://new-item" },
            ),
        ) {
            GatedDestination(
                ShellDestination.StockCatalog,
                visibleDestinations,
                roleLoaded,
                navController,
            ) {
                // Real catalog screen when the host supplies it
                // (MainActivity); the placeholder remains the default
                // for previews/tests that render the shell alone.
                // The consume callback clears the shell request
                // after the host applies it (M17 Task 4).
                if (catalogContent != null) {
                    catalogContent(catalogRequest, currentUserRole, onConsumeCatalogRequest)
                } else {
                    DestinationPlaceholder(ShellDestination.StockCatalog)
                }
            }
        }
        composable<ShellDestination.Analytics>(
            deepLinks = listOf(navDeepLink { uriPattern = "shoppi://analytics" }),
        ) {
            GatedDestination(
                ShellDestination.Analytics,
                visibleDestinations,
                roleLoaded,
                navController,
            ) {
                // Real analytics screen when the host supplies it
                // (MainActivity, M19 Task 11); the placeholder remains
                // the default for previews/tests that render the shell
                // alone. Row/bar taps leave through the shell catalog/
                // supplier request setters - no new request types.
                if (analyticsContent != null) {
                    analyticsContent(
                        onAnalyticsCategoryTap,
                        onAnalyticsItemTap,
                        onAnalyticsSupplierTap,
                    )
                } else {
                    DestinationPlaceholder(ShellDestination.Analytics)
                }
            }
        }
        composable<ShellDestination.AiInsights>(
            deepLinks = listOf(navDeepLink { uriPattern = "shoppi://ai-insights" }),
        ) {
            GatedDestination(
                ShellDestination.AiInsights,
                visibleDestinations,
                roleLoaded,
                navController,
            ) {
                // Real insights screen when the host supplies it
                // (MainActivity, M19 Task 11); the placeholder remains
                // the default for previews/tests. Item-row taps leave
                // through the shell catalog-item setter.
                if (insightsContent != null) {
                    insightsContent(onInsightsItemTap)
                } else {
                    DestinationPlaceholder(ShellDestination.AiInsights)
                }
            }
        }
        composable<ShellDestination.Suppliers>(
            deepLinks = listOf(
                navDeepLink { uriPattern = "shoppi://suppliers" },
                // Supplier detail link (M10 Task 10, spec B6):
                // lands on Suppliers; MainActivity seeds the
                // open request from the launch-intent query (the
                // destination itself carries no argument - same
                // pattern as the catalog links above).
                navDeepLink { uriPattern = "shoppi://suppliers?supplier={supplierId}" },
            ),
        ) {
            GatedDestination(
                ShellDestination.Suppliers,
                visibleDestinations,
                roleLoaded,
                navController,
            ) {
                // Real suppliers screen when the host supplies it
                // (MainActivity); the placeholder remains the default
                // for previews/tests that render the shell alone.
                // The catalog callback backs the detail Linked
                // Items "View all in catalog" action (M10 Task 7).
                if (suppliersContent != null) {
                    suppliersContent(suppliersRequest, currentUserRole, onViewAllInCatalog)
                } else {
                    DestinationPlaceholder(ShellDestination.Suppliers)
                }
            }
        }
        composable<ShellDestination.PurchaseOrders>(
            deepLinks = listOf(
                navDeepLink { uriPattern = "shoppi://purchase-orders" },
                // Purchase-order detail link (M16 Task 6, spec
                // sections 5/7): lands on Purchase Orders;
                // MainActivity seeds the detail open request from
                // the launch-intent query (the destination itself
                // carries no argument - same pattern as the ledger
                // links above).
                navDeepLink { uriPattern = "shoppi://purchase-orders?po={poId}" },
            ),
        ) {
            GatedDestination(
                ShellDestination.PurchaseOrders,
                visibleDestinations,
                roleLoaded,
                navController,
            ) {
                // Real purchase-orders screen when the host supplies
                // it (MainActivity); the placeholder remains the
                // default for previews/tests that render the shell
                // alone. The consume callback clears the shell seed
                // after the nav host stores the detail target.
                if (purchaseOrdersContent != null) {
                    purchaseOrdersContent(
                        purchaseOrdersRequest,
                        currentUserRole,
                        onConsumePurchaseOrdersRequest,
                        purchaseOrdersCreateRequest,
                        onConsumePurchaseOrdersCreateRequest,
                    )
                } else {
                    DestinationPlaceholder(ShellDestination.PurchaseOrders)
                }
            }
        }
        composable<ShellDestination.TallyImport>(
            deepLinks = listOf(navDeepLink { uriPattern = "shoppi://tally-import" }),
        ) {
            GatedDestination(ShellDestination.TallyImport, visibleDestinations, roleLoaded, navController)
        }
        composable<ShellDestination.Settings>(
            deepLinks = listOf(navDeepLink { uriPattern = "shoppi://settings" }),
        ) {
            GatedDestination(
                ShellDestination.Settings,
                visibleDestinations,
                roleLoaded,
                navController,
            ) {
                // Real settings screen when the host supplies it
                // (MainActivity); the placeholder remains the default
                // for previews/tests that render the shell alone.
                if (settingsContent != null) {
                    // Wave #4: the conflict report's Find invoice action carries
                    // the invoice id; deep-link straight to that invoice detail
                    // (where Edit number is now executable).
                    settingsContent(
                        initialSettingsTab,
                        { invoiceId -> onOpenInvoice(invoiceId) },
                    )
                } else {
                    DestinationPlaceholder(ShellDestination.Settings)
                }
            }
        }
        composable<ShellDestination.Search>(
            deepLinks = listOf(navDeepLink { uriPattern = "shoppi://search" }),
        ) {
            // Real global search when the host supplies it
            // (MainActivity, M18 Task 8); the placeholder remains
            // the default for previews/tests. Search requires no
            // permission; taps leave through the shell translator
            // application (onSearchNavigate).
            if (searchContent != null) {
                searchContent(onSearchNavigate)
            } else {
                DestinationPlaceholder(ShellDestination.Search)
            }
        }
        composable<ShellDestination.Notifications>(
            deepLinks = listOf(navDeepLink { uriPattern = "shoppi://notifications" }),
        ) {
            // Real notification center when the host supplies it
            // (MainActivity, M18 Task 8); the placeholder remains
            // the default for previews/tests. Row taps leave
            // through the shell reference translator
            // (onNotificationNavigate).
            if (notificationsContent != null) {
                notificationsContent(onNotificationNavigate)
            } else {
                DestinationPlaceholder(ShellDestination.Notifications)
            }
        }
    }
}

@Composable
private fun GatedDestination(
    destination: ShellDestination,
    visibleDestinations: List<ShellDestination>,
    roleLoaded: Boolean,
    navController: NavHostController,
    content: (@Composable () -> Unit)? = null,
) {
    // Role still loading maps to allowed=null: render nothing yet,
    // so a gated deep link neither flashes the gated placeholder
    // nor redirects before visibility is known.
    GatedContent(
        destination = destination,
        allowed = if (!roleLoaded) null else destination in visibleDestinations,
        navController = navController,
        content = content,
    )
}

@Composable
private fun GatedContent(
    destination: ShellDestination,
    allowed: Boolean?,
    navController: NavHostController,
    content: (@Composable () -> Unit)? = null,
) {
    if (allowed == null) {
        Box(modifier = Modifier.fillMaxSize())
    } else if (allowed) {
        if (content != null) {
            content()
        } else {
            DestinationPlaceholder(destination)
        }
    } else {
        var redirected by remember(destination) { mutableStateOf(false) }
        if (!redirected) {
            LaunchedEffect(destination) {
                redirected = true
                navController.navigate(ShellDestination.Dashboard) {
                    launchSingleTop = true
                    popUpTo(destination) { inclusive = true }
                }
            }
        }
        Box(modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun DestinationPlaceholder(destination: ShellDestination) {
    Column(modifier = Modifier.fillMaxSize().padding(ShoppiSpacing.extraLarge)) {
        Text(destination.label, style = MaterialTheme.typography.headlineSmall)
        Spacer(modifier = Modifier.height(ShoppiSpacing.large))
        Text("Arrives in a later milestone.", style = MaterialTheme.typography.bodyLarge)
        Spacer(modifier = Modifier.height(ShoppiSpacing.medium))
        Text(
            destination.placeholderText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun iconFor(destination: ShellDestination): ImageVector = when (destination) {
    ShellDestination.Dashboard -> ShoppiIcons.Dashboard
    ShellDestination.CreateInvoice -> ShoppiIcons.ReceiptLong
    ShellDestination.Customers -> ShoppiIcons.People
    ShellDestination.Receipts -> ShoppiIcons.Payments
    ShellDestination.Daybook -> ShoppiIcons.MenuBook
    ShellDestination.Ledgers -> ShoppiIcons.Book
    ShellDestination.StockCatalog -> ShoppiIcons.Inventory2
    ShellDestination.Analytics -> ShoppiIcons.BarChart
    ShellDestination.AiInsights -> ShoppiIcons.AutoAwesome
    ShellDestination.Suppliers -> ShoppiIcons.LocalShipping
    ShellDestination.PurchaseOrders -> ShoppiIcons.Assignment
    ShellDestination.TallyImport -> ShoppiIcons.UploadFile
    ShellDestination.Settings -> ShoppiIcons.Settings
    ShellDestination.Search -> ShoppiIcons.Search
    ShellDestination.Notifications -> ShoppiIcons.Notifications
}
