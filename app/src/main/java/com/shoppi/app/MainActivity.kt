package com.shoppi.app

import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.shoppi.app.di.AppGraph
import com.shoppi.app.di.AppStartState
import com.shoppi.data.auth.SessionState
import com.shoppi.app.di.appStartState
import com.shoppi.app.di.processAppGraph
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.catalog.CustomPresetResult
import com.shoppi.data.catalog.ItemResult
import com.shoppi.data.cloud.ImportTarget
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.data.clock.WallClock
import com.shoppi.app.shell.ShellViewModel
import com.shoppi.app.shell.DeepLinkSeedGuard
import com.shoppi.app.shell.DeepLinkSeedHolder
import com.shoppi.app.shell.LaunchDeepLinkSeeds
import com.shoppi.app.shell.CatalogOpenRequest
import com.shoppi.app.shell.SuppliersOpenRequest
import com.shoppi.app.shell.InvoiceOpenRequest
import com.shoppi.app.shell.CustomersOpenRequest
import com.shoppi.app.shell.ReceiptsOpenRequest
import com.shoppi.app.shell.LedgersOpenRequest
import com.shoppi.app.shell.PurchaseOrdersOpenRequest
import com.shoppi.app.shell.PurchaseOrderCreateRequest
import com.shoppi.app.shell.ShoppiShell
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.auth.LoginRoute
import com.shoppi.feature.catalog.CatalogEvent
import com.shoppi.feature.catalog.CatalogRoute
import com.shoppi.feature.catalog.CatalogViewModel
import com.shoppi.feature.parties.customers.CustomersRoute
import com.shoppi.feature.parties.customers.CustomersViewModel
import com.shoppi.feature.invoices.InvoiceSellerContext
import com.shoppi.feature.invoices.InvoicesNavHost
import com.shoppi.feature.receipts.ReceiptsNavHost
import com.shoppi.feature.daybook.DaybookNavHost
import com.shoppi.feature.analytics.AnalyticsScreen
import com.shoppi.feature.analytics.AnalyticsViewModel
import com.shoppi.feature.analytics.InsightsScreen
import com.shoppi.feature.analytics.InsightsViewModel
import com.shoppi.feature.dashboard.DashboardHost as FeatureDashboardHost
import com.shoppi.feature.dashboard.DashboardRestockTarget
import com.shoppi.feature.dashboard.notifications.NotificationsHost as FeatureNotificationsHost
import com.shoppi.feature.dashboard.search.GlobalSearchScreen
import com.shoppi.feature.dashboard.search.GlobalSearchViewModel
import com.shoppi.feature.dashboard.search.SearchNavigation
import com.shoppi.feature.ledgers.LedgersNavHost
import com.shoppi.feature.purchaseorders.PurchaseOrdersNavHost
import com.shoppi.feature.parties.suppliers.SuppliersRoute
import com.shoppi.feature.parties.suppliers.SuppliersViewModel
import com.shoppi.feature.catalog.form.CustomPresetEditorSheet
import com.shoppi.feature.catalog.form.ItemFormMode
import com.shoppi.feature.catalog.form.ItemFormRoute
import com.shoppi.feature.catalog.form.ItemFormViewModel
import com.shoppi.feature.auth.LoginViewModel
import com.shoppi.feature.cloud.CloudFlowHost
import com.shoppi.feature.cloud.ProvideCloudFlowDependencies
import com.shoppi.feature.onboarding.OnboardingRoute
import com.shoppi.feature.onboarding.OnboardingViewModel
import com.shoppi.feature.settings.SettingsRoute
import com.shoppi.feature.settings.SettingsViewModel
import com.shoppi.feature.settings.resolveSettingsTab
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.catalog.StockStatusFilter
import com.shoppi.model.dashboard.NotificationReferenceType
import com.shoppi.model.purchase.localDateKey
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * App entry point and start router (state routing, no navigation
 * library): onboarding while the company is incomplete, login while
 * locked, and the app shell once unlocked. Mirrors the web
 * gates in src/routes/onboarding.tsx / src/routes/login.tsx with
 * local-first state instead of Supabase sessions.
 *
 * FragmentActivity (retained) so Task 5 can present a biometric
 * prompt from the login flow.
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    private val startState = mutableStateOf<AppStartState>(AppStartState.Loading)
    private val recoveryFailed = mutableStateOf(false)
    private val onboardingCompleted = MutableStateFlow<Boolean?>(null)
    // Null until bootstrap reads the graph, so routing stays in Loading.
    private val hasLiveCompany = MutableStateFlow<Boolean?>(null)
    // "This tablet only" on the mode-choice card: routes to existing onboarding.
    private val localModeChosen = MutableStateFlow(false)

    // Null until AppGraph.init() completes, so the lifecycle hooks
    // below are no-ops before init.
    private var sessionManager: SessionManager? = null

    // Tracks the Activity's started state independently of the async
    // session manager. A recreated instance can receive onSessionManagerReady
    // before/after onStart; this flag tells that callback whether to enforce
    // the background timeout now (started) or record a background timestamp
    // (stopped) so the next foreground check has a baseline.
    private var isStarted = false

    // Internal accessors for the launch/rotation instrumented test.
    internal var appGraph: AppGraph? = null
        private set

    internal val currentStartState: AppStartState
        get() = startState.value

    // C9: whether this Activity instance delivered the launch-intent
    // seeds (diagnostic/host flag; the saved-state guard and the holder
    // below are authoritative).
    internal var deepLinkSeedsDelivered: Boolean = false
        private set

    // C9: survives shell disposal within this Activity instance. A
    // plain lock -> unlock re-composes HomeShell without onCreate, so
    // seeds must be taken from here once rather than re-read from the
    // captured launch intent.
    private val launchSeedHolder = DeepLinkSeedHolder(null)

    // C9: true once a shell has actually received the delivered seeds.
    // A launch that stays on Login/onboarding has NOT consumed the
    // seeds, so a later unlock-recreation must still deliver them
    // (the existing deep-link wiring tests rely on this). Persisted
    // only after the shell receives them; from then on all saves
    // carry the consumed flag.
    private var deepLinkSeedsConsumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Retained across configuration changes: a fresh graph per
        // activity instance would give routing a new SessionManager
        // while retained screen ViewModels keep the old one.
        // Explicit factory with a direct-construction initializer:
        // the default AndroidViewModelFactory reflectively calls the
        // holder constructor, which fails for a private holder class.
        val graph = ViewModelProvider(
            this,
            viewModelFactory {
                initializer { AppGraphHolder(this@MainActivity.application) }
            },
        )[AppGraphHolder::class.java].graph
        appGraph = graph
        // Register as the graph biometric prompt's current activity.
        // The single graph-held authenticator resolves this on every
        // call, so a LoginViewModel retained across recreation always
        // prompts from the live activity; cleared in onDestroy.
        graph.setCurrentBiometricActivity(this)
        // C9: all launch-intent seeds below are one-shot. A rotation,
        // Activity.recreate() or lock/unlock recreation re-runs this
        // code with the SAME intent; without the saved-state guard the
        // consumed seed would replay (double form open/detail open).
        // The flag is written in onSaveInstanceState only once the
        // shell has received the seeds; a cold start has null saved
        // state and delivers again.
        val deliverSeeds = DeepLinkSeedGuard.shouldDeliverSeeds(savedInstanceState)
        deepLinkSeedsDelivered = deliverSeeds
        if (!deliverSeeds) deepLinkSeedsConsumed = true
        val seedUri = if (deliverSeeds) intent?.data else null
        // One holder for every launch-intent seed: settings tab
        // (shoppi://settings?tab=users), catalog (shoppi://stock-catalog,
        // legacy shoppi://new-item), suppliers, invoices, receipts,
        // ledgers and purchase orders. Each is a one-shot request
        // consumed by its host; the holder is emptied on first shell
        // composition so a lock -> unlock cannot replay it.
        launchSeedHolder.seeds = if (deliverSeeds) {
            LaunchDeepLinkSeeds(
                settingsTab = seedUri?.getQueryParameter("tab")?.let(::resolveSettingsTab),
                catalogRequest = parseCatalogDeepLinkRequest(seedUri),
                suppliersRequest = parseSuppliersDeepLinkRequest(seedUri),
                invoicesRequest = parseInvoicesDeepLinkRequest(seedUri),
                receiptsRequest = parseReceiptsDeepLinkRequest(seedUri),
                ledgersRequest = parseLedgersDeepLinkRequest(seedUri),
                purchaseOrdersRequest = parsePurchaseOrdersDeepLinkRequest(seedUri),
            )
        } else {
            null
        }
        setContent {
            ShoppiTheme {
                val state by startState
                if (recoveryFailed.value) {
                    com.shoppi.designsystem.components.ShoppiConfirmDialog(
                        title = "Can’t open the local database",
                        message = "Check available storage and try again. Keep the app installed and don’t clear its data.",
                        confirmText = "Try again",
                        dismissText = "Close",
                        onConfirm = {
                            recoveryFailed.value = false
                            recreate()
                        },
                        onDismiss = { if (recoveryFailed.value) finish() },
                    )
                }
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    ShoppiStart(
                        graph = graph,
                        state = state,
                        onOnboardingFinished = { userId -> handleOnboardingFinished(graph, userId) },
                        onCloudFinished = { userId -> handleCloudFinished(graph, userId) },
                        onChooseLocal = { localModeChosen.value = true },
                        seedHolder = launchSeedHolder,
                        onSeedsDelivered = {
                            if (deepLinkSeedsDelivered) deepLinkSeedsConsumed = true
                        },
                    )
                }
            }
        }

        lifecycleScope.launch {
            val ready = bootstrapAppStart(
                init = {
                    try {
                        graph.init(allowFirstInstall = true)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        recoveryFailed.value = true
                        throw failure
                    }
                },
                onboardingCompleted = onboardingCompleted,
                hasLiveCompany = hasLiveCompany,
                onSessionManagerReady = { manager ->
                    sessionManager = manager
                    // The session manager arrives asynchronously. A recreated
                    // instance that is already started must enforce the
                    // background timeout now; one still stopped (recreated
                    // while backgrounded) must record the background timestamp
                    // so its first onStart cannot skip the timeout check.
                    if (isStarted) {
                        syncSessionForeground(manager, isStarted)
                    } else {
                        manager.onBackgrounded()
                    }
                },
                backfill = { it.voucherBackfillRepository.ensureBackfilled() },
            )
            if (!ready) return@launch
            combine(
                graph.sessionManager.state,
                onboardingCompleted,
                hasLiveCompany,
                localModeChosen,
            ) { session, completed, companyExists, choseLocal ->
                if (completed == null || companyExists == null) {
                    AppStartState.Loading
                } else {
                    val routed = appStartState(
                        onboardingCompleted = completed,
                        session = session,
                        hasLiveCompany = companyExists,
                        cloudConfigured = graph.isCloudConfigured(),
                    )
                    if (routed == AppStartState.ModeChoice && choseLocal) {
                        AppStartState.Onboarding
                    } else {
                        routed
                    }
                }
            }.collect { startState.value = it.checkedSession(graph.sessionManager) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // C9: mark the seeds consumed only once the shell has received
        // them (or a previous instance restored the consumed flag).
        // A save while still on Login must not suppress the seed: the
        // unlock-recreation that follows still needs to deliver it.
        if (deepLinkSeedsConsumed) DeepLinkSeedGuard.markConsumed(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        isStarted = true
        sessionManager?.let {
            syncSessionForeground(it, isStarted)
            // Invalidate retained Home before lifecycle collectors resume.
            startState.value = startState.value.checkedSession(it)
        }
        super.onStart()
    }

    override fun onStop() {
        isStarted = false
        sessionManager?.onBackgrounded()
        super.onStop()
    }

    override fun onDestroy() {
        // Clear only if still registered as ourselves, so destroying an
        // old instance during recreation cannot clear the new one.
        appGraph?.clearCurrentBiometricActivity(this)
        super.onDestroy()
    }

    // Remembers the finished user id for first-login biometric
    // quick-unlock (graph.rememberUserId), then refreshes
    // onboarding-completed routing. Best-effort like the other
    // app-start callbacks; see rememberFinishedUserAndRefresh.
    private fun handleOnboardingFinished(graph: AppGraph, userId: String) {
        lifecycleScope.launch {
            rememberFinishedUserAndRefresh(
                userId = userId,
                rememberUserId = graph::rememberUserId,
                refreshCompleted = {
                    refreshOnboardingCompletedState(
                        readCompleted = { graph.onboardingRepository.hasCompletedOnboarding() },
                        onboardingCompleted = onboardingCompleted,
                    )
                },
            )
        }
    }

    /**
     * M22 Task 6: the cloud import's finish callback uses the SAME
     * remember-user + onboarding-completed refresh path as onboarding finish,
     * so routing lands on Login with the signing user remembered for first
     * password/biometric unlock. The import itself stamped
     * `onboarding_completed_at` (C1), so the refresh routes away from the
     * company-creating wizard. Local choice state is cleared as well.
     */
    private fun handleCloudFinished(graph: AppGraph, userId: String) {
        lifecycleScope.launch {
            rememberFinishedUserAndRefresh(
                userId = userId,
                rememberUserId = graph::rememberUserId,
                refreshCompleted = {
                    refreshOnboardingCompletedState(
                        readCompleted = { graph.onboardingRepository.hasCompletedOnboarding() },
                        onboardingCompleted = onboardingCompleted,
                    )
                },
            )
            hasLiveCompany.value = try {
                graph.hasLiveCompany()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(APP_START_TAG, "Failed to refresh company after cloud import")
                hasLiveCompany.value
            }
            localModeChosen.value = false
        }
    }
}

/**
 * Foreground side of the session lifecycle sync. Only a started Activity
 * may check the background timeout via [SessionManager.onForegrounded]; a
 * stopped/backgrounded instance must not, otherwise the elapsed-time check
 * is skipped entirely (the S7 recreation-while-backgrounded bug).
 */
internal fun syncSessionForeground(sessionManager: SessionManager, isStarted: Boolean) {
    if (isStarted) sessionManager.onForegrounded()
}

internal fun AppStartState.checkedSession(manager: SessionManager): AppStartState =
    if (this is AppStartState.Home && manager.state.value != SessionState.Unlocked(userId)) {
        AppStartState.Login
    } else {
        this
    }

@Composable
private fun ShoppiStart(
    graph: AppGraph,
    state: AppStartState,
    onOnboardingFinished: (userId: String) -> Unit,
    onCloudFinished: (userId: String) -> Unit,
    onChooseLocal: () -> Unit,
    seedHolder: DeepLinkSeedHolder,
    onSeedsDelivered: () -> Unit,
) {
    when (state) {
        AppStartState.Loading -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
                contentAlignment = Alignment.Center,
            ) {
                ShoppiLoadingState(message = "Opening Shoppi")
            }
        }

        AppStartState.ModeChoice -> {
            // Composed only when a configured cloud build has no live company
            // and onboarding is incomplete (unconfigured devices never reach
            // here — the router sends them straight to Onboarding).
            ProvideCloudFlowDependencies(dependencies = graph.cloudFlowDependencies()) {
                CloudFlowHost(
                    target = ImportTarget.FIRST_RUN,
                    onFinished = onCloudFinished,
                    // Cancelling the sign-in flow returns the VM to ModeChoice;
                    // no :app navigation is needed for that path.
                    onDismiss = {},
                    onChooseLocal = onChooseLocal,
                )
            }
        }

        AppStartState.Onboarding -> {
            val onboardingViewModel: OnboardingViewModel = viewModel(
                factory = viewModelFactory {
                    initializer { OnboardingViewModel(graph.onboardingRepository, graph.backupRepository) }
                },
            )
            OnboardingRoute(
                viewModel = onboardingViewModel,
                onFinished = onOnboardingFinished,
            )
        }

        AppStartState.Login -> {
            val loginViewModel: LoginViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        LoginViewModel(
                            authRepository = graph.authRepository,
                            sessionManager = graph.sessionManager,
                            biometricAuthenticator = graph.biometricAuthenticator,
                            clock = WallClock,
                            storedUserIdProvider = graph::lastUserId,
                            onPasswordLoginSuccess = graph::rememberUserId,
                        )
                    }
                },
            )
            LoginRoute(viewModel = loginViewModel)
        }

        is AppStartState.Home -> {
            HomeShell(
                graph = graph,
                userId = state.userId,
                seedHolder = seedHolder,
                onSeedsDelivered = onSeedsDelivered,
            )
        }
    }
}

// The shell is composed only while the session is Unlocked (the
// Home start state) and only after the unlocked user row resolves
// to a role: a missing/deleted user (role null, including an
// unparseable stored role) fails closed by locking the session,
// which routes back to Login. The shell is never rendered with a
// stale user id.
@Composable
private fun HomeShell(
    graph: AppGraph,
    userId: String,
    seedHolder: DeepLinkSeedHolder,
    onSeedsDelivered: () -> Unit,
) {
    // C9: take the launch-intent seeds when the shell route first
    // composes. A plain lock -> unlock disposes HomeShell but keeps
    // the Activity (and this holder), so the next composition gets an
    // empty holder instead of replaying the captured intent.
    val seeds = remember(seedHolder) { seedHolder.takeOnce() }
    var userVerified by remember(userId) { mutableStateOf(false) }
    val loadRole: suspend (String) -> Role? = remember(graph) {
        { id -> graph.localUserDao.getById(id)?.let { Role.fromStorage(it.role) } }
    }
    LaunchedEffect(userId) {
        val role = try {
            loadRole(userId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_START_TAG, "Failed to load shell role")
            null
        }
        if (role != null) {
            userVerified = true
        } else {
            graph.sessionManager.lock()
        }
    }
    // Bell badge source (M18 Tasks 6/8): the active company's unread
    // count, 0 when no company resolves, over the ONE graph-scoped
    // NotificationRepository shared with the dashboard generation
    // trigger and the notification-center host (AppGraph hoist);
    // the former MainActivity-local instance is retired.
    var badgeCompanyId by remember(userId) { mutableStateOf<String?>(null) }
    LaunchedEffect(userId) {
        badgeCompanyId = try {
            graph.resolveSessionActor()?.first
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_START_TAG, "Failed to resolve notification company")
            null
        }
    }
    val unreadNotifications by remember(badgeCompanyId) {
        val companyId = badgeCompanyId
        if (companyId == null) {
            kotlinx.coroutines.flow.flowOf(0)
        } else {
            graph.notificationRepository.observeUnreadCount(companyId)
        }
    }.collectAsStateWithLifecycle(initialValue = 0)
    val homeScope = rememberCoroutineScope()
    if (userVerified) {
        val shellViewModel: ShellViewModel = viewModel(
            factory = viewModelFactory {
                initializer {
                    ShellViewModel(
                        sessionManager = graph.sessionManager,
                        loadRole = loadRole,
                        loadDisplayName = { id -> graph.localUserDao.getById(id)?.displayName },
                        loadSidebarCollapsed = graph::shellSidebarCollapsed,
                        saveSidebarCollapsed = graph::rememberShellSidebarCollapsed,
                    )
                }
            },
        )
        ShoppiShell(
            viewModel = shellViewModel,
            onLock = { graph.sessionManager.lock() },
            unreadNotifications = unreadNotifications,
            initialSettingsTab = seeds?.settingsTab,
            initialCatalogRequest = seeds?.catalogRequest,
            initialSuppliersRequest = seeds?.suppliersRequest,
            initialInvoicesRequest = seeds?.invoicesRequest,
            initialReceiptsRequest = seeds?.receiptsRequest,
            initialLedgersRequest = seeds?.ledgersRequest,
            initialPurchaseOrdersRequest = seeds?.purchaseOrdersRequest,
            onSeedsDelivered = onSeedsDelivered,
            catalogContent = { catalogRequest, catalogRole, onConsumeCatalogRequest ->
                CatalogHost(
                    graph = graph,
                    catalogRequest = catalogRequest,
                    currentUserRole = catalogRole,
                    onConsumeCatalogRequest = onConsumeCatalogRequest,
                )
            },
            customersContent = { customersRequest, customersRole, onOpenInvoice, onReceivePayment, onOpenStatement ->
                CustomersHost(
                    graph = graph,
                    customersRequest = customersRequest,
                    currentUserRole = customersRole,
                    onOpenInvoice = onOpenInvoice,
                    onReceivePayment = onReceivePayment,
                    onOpenStatement = onOpenStatement,
                )
            },
            suppliersContent = { suppliersRequest, suppliersRole, onViewAllInCatalog ->
                SuppliersHost(
                    graph = graph,
                    suppliersRequest = suppliersRequest,
                    currentUserRole = suppliersRole,
                    onViewAllInCatalog = onViewAllInCatalog,
                )
            },
            invoicesContent = { invoicesRequest, invoicesRole, onOpenCustomer, onReceivePayment, onConsumeInvoicesRequest ->
                InvoicesHost(
                    graph = graph,
                    invoicesRequest = invoicesRequest,
                    currentUserRole = invoicesRole,
                    onOpenCustomer = onOpenCustomer,
                    onReceivePayment = onReceivePayment,
                    onConsumedOpenRequest = onConsumeInvoicesRequest,
                )
            },
            receiptsContent = { receiptsRequest, receiptsRole, onOpenInvoice, onConsumeReceiptsRequest ->
                ReceiptsHost(
                    graph = graph,
                    receiptsRequest = receiptsRequest,
                    currentUserRole = receiptsRole,
                    onOpenInvoice = onOpenInvoice,
                    onConsumedOpenRequest = onConsumeReceiptsRequest,
                )
            },
            ledgersContent = { ledgersRequest, ledgersRole, onOpenInvoice, onOpenReceipt, onOpenReceivePayment, onEditOpeningDebt, onConsumeLedgersRequest ->
                LedgersHost(
                    graph = graph,
                    ledgersRequest = ledgersRequest,
                    currentUserRole = ledgersRole,
                    onOpenInvoice = onOpenInvoice,
                    onOpenReceipt = onOpenReceipt,
                    onOpenReceivePayment = onOpenReceivePayment,
                    onEditOpeningDebt = onEditOpeningDebt,
                    onConsumedOpenRequest = onConsumeLedgersRequest,
                )
            },
            daybookContent = { onOpenInvoice, onOpenReceipt ->
                DaybookHost(
                    graph = graph,
                    onOpenInvoice = onOpenInvoice,
                    onOpenReceipt = onOpenReceipt,
                )
            },
            purchaseOrdersContent = { purchaseOrdersRequest, purchaseOrdersRole, onConsumePurchaseOrdersRequest, purchaseOrdersCreateRequest, onConsumePurchaseOrdersCreateRequest ->
                PurchaseOrdersHost(
                    graph = graph,
                    purchaseOrdersRequest = purchaseOrdersRequest,
                    currentUserRole = purchaseOrdersRole,
                    onConsumedOpenRequest = onConsumePurchaseOrdersRequest,
                    purchaseOrdersCreateRequest = purchaseOrdersCreateRequest,
                    onConsumedCreateRequest = onConsumePurchaseOrdersCreateRequest,
                )
            },
            dashboardContent = { onMetricTap, onItemTap, onCreatePo, onLogReceipt, onOpenPurchaseOrders, onOpenDaybook, onQuickAddPreset, onOpenInsights ->
                DashboardHost(
                    graph = graph,
                    userId = userId,
                    onMetricTap = onMetricTap,
                    onItemTap = onItemTap,
                    onCreatePo = onCreatePo,
                    onLogReceipt = onLogReceipt,
                    onOpenPurchaseOrders = onOpenPurchaseOrders,
                    onOpenDaybook = onOpenDaybook,
                    onQuickAddPreset = onQuickAddPreset,
                    onOpenInsights = onOpenInsights,
                )
            },
            notificationsContent = { onNavigate ->
                NotificationsHost(
                    graph = graph,
                    userId = userId,
                    onNavigate = onNavigate,
                )
            },
            searchContent = { onNavigate ->
                SearchHost(
                    graph = graph,
                    onNavigate = onNavigate,
                )
            },
            analyticsContent = { onCategoryTap, onItemTap, onSupplierTap ->
                AnalyticsHost(
                    graph = graph,
                    userId = userId,
                    onCategoryTap = onCategoryTap,
                    onItemTap = onItemTap,
                    onSupplierTap = onSupplierTap,
                )
            },
            insightsContent = { onItemTap ->
                InsightsHost(
                    graph = graph,
                    userId = userId,
                    onItemTap = onItemTap,
                )
            },
            settingsContent = { settingsInitialTab, onOpenInvoiceRenumber ->
                // M23 T9: the VM's renumber seam delegates here; the shell owns
                // navigation and opens the invoices list (no edit-number destination).
                DisposableEffect(graph) {
                    val previous = graph.syncRenumberHandler
                    graph.syncRenumberHandler = { invoiceId -> onOpenInvoiceRenumber(invoiceId) }
                    onDispose { graph.syncRenumberHandler = previous }
                }
                // Created in the Settings nav destination's composition
                // (invoked from ShellNavHost), so the ViewModel is
                // scoped to the nav back-stack entry like sibling
                // routes; the nav entry supplies the saved-state handle.
                val settingsViewModel: SettingsViewModel = viewModel(
                    factory = viewModelFactory {
                        initializer {
                            graph.createSettingsViewModel(
                                savedStateHandle = createSavedStateHandle(),
                                initialTab = settingsInitialTab,
                                backupRepository = graph.backupRepository,
                            )
                        }
                    },
                )
                // Custom-preset editor host (Task 12): the Presets
                // section Create/Edit/Restore entries land here; the
                // catalog editor sheet itself is hosted by the app
                // shell because :feature:settings must not depend on
                // :feature:catalog. Restore toasts mirror web
                // usePresetSettings.ts copy (label restored).
                var createCustomOpen by remember { mutableStateOf(false) }
                // M22 T7: full-screen, app-hosted Settings replace-import flow.
                var cloudSignInOpen by remember { mutableStateOf(false) }
                var editingCustom by remember { mutableStateOf<CompanyCustomPresetEntity?>(null) }
                var editorCategories by remember { mutableStateOf<List<CategoryEntity>>(emptyList()) }
                val customPresetScope = rememberCoroutineScope()
                val customPresetSnackbarHostState = remember { SnackbarHostState() }
                LaunchedEffect(graph) {
                    val companyId = graph.resolveCatalogActor()?.first
                    if (companyId != null) {
                        graph.categoryRepository.observeCategories(companyId).collect { categories ->
                            editorCategories = categories
                        }
                    }
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    SettingsRoute(
                        viewModel = settingsViewModel,
                        onSignOut = {
                            homeScope.launch {
                                signOutByForgettingLastUser(
                                    forgetLastUserId = graph::forgetLastUserId,
                                    lock = graph.sessionManager::lock,
                                )
                            }
                        },
                        onCloudSignIn = { cloudSignInOpen = true },
                        onCreateCustomPreset = { createCustomOpen = true },
                        onEditCustomPreset = { editingCustom = it },
                        onRestoreCustomPreset = { custom ->
                            customPresetScope.launch {
                                when (val result = graph.restoreCustomPresetForCatalogActor(custom.id)) {
                                    is CustomPresetResult.Success -> customPresetSnackbarHostState.showSnackbar(custom.label + " restored")
                                    is CustomPresetResult.Failure -> customPresetSnackbarHostState.showSnackbar(result.message)
                                }
                            }
                        },
                    )
                    if (createCustomOpen) {
                        CustomPresetEditorSheet(
                            categories = editorCategories,
                            systemPresets = graph.presetResolver.systemDefinitions,
                            initialCustom = null,
                            onDismiss = { createCustomOpen = false },
                            onSaved = { createCustomOpen = false },
                            createCustom = graph::createCustomPresetForCatalogActor,
                            cloneCustom = graph::cloneCustomPresetForCatalogActor,
                            updateCustom = graph::updateCustomPresetForCatalogActor,
                            archiveCustom = graph::archiveCustomPresetForCatalogActor,
                            restoreCustom = graph::restoreCustomPresetForCatalogActor,
                        )
                    }
                    editingCustom?.let { custom ->
                        CustomPresetEditorSheet(
                            categories = editorCategories,
                            systemPresets = graph.presetResolver.systemDefinitions,
                            initialCustom = custom,
                            onDismiss = { editingCustom = null },
                            onSaved = { editingCustom = null },
                            createCustom = graph::createCustomPresetForCatalogActor,
                            cloneCustom = graph::cloneCustomPresetForCatalogActor,
                            updateCustom = graph::updateCustomPresetForCatalogActor,
                            archiveCustom = graph::archiveCustomPresetForCatalogActor,
                            restoreCustom = graph::restoreCustomPresetForCatalogActor,
                        )
                    }
                    SnackbarHost(
                        hostState = customPresetSnackbarHostState,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(ShoppiSpacing.medium),
                    ) { data ->
                        ShoppiSnackbar(
                            text = data.visuals.message,
                            actionLabel = data.visuals.actionLabel,
                            onAction = { data.performAction() },
                        )
                    }
                    // M22 T7: reuse the first-run host at SETTINGS_REPLACE. The
                    // flow is full-screen (no new navigation graph); dismiss
                    // closes it back to Settings. On success the imported
                    // signer becomes the remembered user and the session is
                    // locked, so the pre-replace local admin cannot survive
                    // against the replaced company.
                    if (cloudSignInOpen && graph.isCloudConfigured()) {
                        ProvideCloudFlowDependencies(dependencies = graph.cloudFlowDependencies()) {
                            CloudFlowHost(
                                target = ImportTarget.SETTINGS_REPLACE,
                                onFinished = { signerUserId ->
                                    cloudSignInOpen = false
                                    homeScope.launch {
                                        rememberImportedUserAndLock(
                                            userId = signerUserId,
                                            rememberUserId = graph::rememberUserId,
                                            lock = graph.sessionManager::lock,
                                        )
                                    }
                                },
                                onDismiss = { cloudSignInOpen = false },
                            )
                        }
                    }
                }
            },
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            ShoppiLoadingState(message = "Loading your store")
        }
    }
}

private const val APP_START_TAG = "ShoppiAppStart"

/**
 * Runs app-start init, then [backfill] (the M15 one-time voucher
 * backfill; default no-op), then the first onboarding-completion read.
 *
 * On any failure other than cancellation this logs a fixed message
 * (no identifiers or PII) and returns false, leaving
 * [onboardingCompleted] unchanged so routing stays in its retryable
 * Loading state instead of crashing.
 */
internal suspend fun bootstrapAppStart(
    init: suspend () -> AppGraph,
    onboardingCompleted: MutableStateFlow<Boolean?>,
    onSessionManagerReady: (SessionManager) -> Unit,
    backfill: suspend (AppGraph) -> Unit = {},
    /** Optional M22 router input; omitted by the legacy bootstrap tests. */
    hasLiveCompany: MutableStateFlow<Boolean?>? = null,
): Boolean = try {
    val graph = init()
    backfill(graph)
    onSessionManagerReady(graph.sessionManager)
    onboardingCompleted.value = graph.onboardingRepository.hasCompletedOnboarding()
    if (hasLiveCompany != null) hasLiveCompany.value = graph.hasLiveCompany()
    true
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Log.e(APP_START_TAG, "Failed to initialise app start")
    false
}

/**
 * Refreshes the onboarding-completion value; on failure (other than
 * cancellation) logs a fixed message (no identifiers or PII), keeps
 * the previous value, and returns false instead of propagating.
 */
internal suspend fun refreshOnboardingCompletedState(
    readCompleted: suspend () -> Boolean,
    onboardingCompleted: MutableStateFlow<Boolean?>,
): Boolean = try {
    onboardingCompleted.value = readCompleted()
    true
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Log.e(APP_START_TAG, "Failed to refresh onboarding completion")
    false
}

/**
 * Remembers the finished onboarding user id for biometric
 * quick-unlock, then refreshes onboarding-completion routing.
 * Best-effort like the other app-start callbacks: remembering runs
 * first so the stored id is in place before routing reaches login;
 * on failure (other than cancellation) this logs a fixed message
 * (no identifiers or PII), still refreshes routing so the user
 * reaches login, and returns false instead of propagating.
 */
internal suspend fun rememberFinishedUserAndRefresh(
    userId: String,
    rememberUserId: suspend (String) -> Unit,
    refreshCompleted: suspend () -> Unit,
): Boolean {
    val remembered = try {
        rememberUserId(userId)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(APP_START_TAG, "Failed to remember onboarding user")
        false
    }
    refreshCompleted()
    return remembered
}

/**
 * M22 Task 7 post-replace disposition. Remember the imported cloud signer
 * FIRST (so the new local unlock, including biometric quick-unlock, belongs
 * to them), THEN lock the session — routing to Login. Unlike
 * [signOutByForgettingLastUser] this deliberately does NOT forget the last
 * user: that row now identifies the signer, not the replaced local admin.
 * Locking always runs, even when remembering fails, so no stale admin
 * session survives against the replaced company.
 */
internal suspend fun rememberImportedUserAndLock(
    userId: String,
    rememberUserId: suspend (String) -> Unit,
    lock: () -> Unit,
): Boolean {
    val remembered = try {
        rememberUserId(userId)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(APP_START_TAG, "Failed to remember imported cloud user")
        false
    }
    lock()
    return remembered
}

/**
 * System-section sign-out (Plan 06 Task 7, audit D9): forget the
 * remembered user FIRST (delete the `last_user_id` row, never
 * overwrite it with ""), THEN lock the session. Locking always runs
 * (even when forgetting fails, so the user still lands on Login)
 * and routes to Login via the Locked start state. Returns whether
 * forgetting succeeded. Cancellation propagates before the lock,
 * mirroring the app-start helpers above. Distinct from the shell
 * profile-menu Lock, which only locks and keeps biometric
 * quick-unlock armed.
 */
internal suspend fun signOutByForgettingLastUser(
    forgetLastUserId: suspend () -> Unit,
    lock: () -> Unit,
): Boolean {
    val forgotten = try {
        forgetLastUserId()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(APP_START_TAG, "Failed to forget last user on sign out")
        false
    }
    lock()
    return forgotten
}


/**
 * C9: ItemForm ViewModel identity. The mode distinguishes create from
 * edit; [openSessionId] distinguishes successive opens of the same
 * mode. Stable for one open (rotation keeps the id) and unique for the
 * next open, so stale saved-item markers and callbacks from the
 * previous open cannot fire on the second one. C8's consume-before-
 * dismiss fix in ItemFormRoute is preserved and layered underneath.
 */
internal fun itemFormViewModelKey(mode: ItemFormMode, openSessionId: Long): String =
    "item-form-$openSessionId-$mode"

/**
 * C9 fix round: close the previous form ViewModel only when a new open
 * supersedes it. A saved session id is stable across rotation, so the
 * same key means "rotation-retained current VM" and must NOT be closed;
 * null means the previous open was already dismissed and closed.
 */
internal fun shouldCloseSupersededFormVm(previousKey: String?, newKey: String): Boolean =
    previousKey != null && previousKey != newKey

/**
 * Nav-entry-scoped owner of the currently open form ViewModel. It is
 * retained across rotation together with that VM, so the rotation-
 * retained current VM is never closed; a superseding open or a dismiss
 * closes it exactly once. Avoids the restricted ViewModelStore.get API.
 */
internal class ItemFormSessionCoordinator : ViewModel() {
    var activeKey: String? = null
    var activeVm: ItemFormViewModel? = null

    override fun onCleared() {
        activeVm?.close()
        activeVm = null
        activeKey = null
    }
}

/**
 * Catalog host (M8 Task 12): owns the CatalogViewModel, the item
 * form sheet (create/edit), the create-Undo snackbar host and the
 * shell-to-catalog request consumption. Composed inside the shell
 * Stock Catalog destination (like settingsContent), so the
 * ViewModels are scoped to that nav back-stack entry.
 *
 * Wiring decisions (Task 12 pointers):
 * - onOpenItem is a no-op: the catalog internal detail state is
 *   canonical, so navigating on the external callback would
 *   double-open detail. Deep-link item opens go through the same
 *   internal ItemClicked event instead.
 * - onPrintLabel is omitted: CatalogRoute's default runs the
 *   production LabelPrintAdapter path (Task 11).
 * - onEditItem opens the item form in EDIT mode here, gated on
 *   EDIT_ITEM (the detail button is already edit-gated; this is
 *   the host-side double gate).
 * - Create form opens are gated on CREATE_ITEM, matching the
 *   shell New Item affordance and the catalog VM.
 * - The create-Undo snackbar host lives here, OUTLIVING the form
 *   sheet (Task 8 lesson): ItemFormRoute hands the created id over
 *   BEFORE dismissing, and Undo archives via the retained form
 *   ViewModel. Copy mirrors web app.catalog.tsx:353-358 (Item
 *   created + Undo; Item creation undone) with the recorded
 *   deviation that Android Undo archives instead of deleting.
 */
@Composable
internal fun CatalogHost(
    graph: AppGraph,
    catalogRequest: CatalogOpenRequest?,
    currentUserRole: Role?,
    onConsumeCatalogRequest: () -> Unit = {},
) {
    val catalogViewModel: CatalogViewModel = viewModel(
        factory = viewModelFactory {
            initializer { graph.createCatalogViewModel() }
        },
    )
    val snackbarHostState = remember { SnackbarHostState() }
    val hostScope = rememberCoroutineScope()
    var formPresetKey by rememberSaveable { mutableStateOf<String?>(null) }
    var formEditItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var formOpen by rememberSaveable { mutableStateOf(false) }
    // C9: the ViewModel key carries a per-open id. Dismissing and
    // reopening the same mode would otherwise reuse the retained
    // ViewModel (stale savedItemId/callbacks from the previous save);
    // C8 consumes the marker, C9 guarantees a fresh VM per open.
    // rememberSaveable keeps the id stable across rotation so an open
    // form is not interrupted by configuration changes.
    var formOpenSessionId by rememberSaveable { mutableLongStateOf(0L) }
    // C9 fix round: the coordinator is retained with the form VM across
    // rotation, so it can close the superseded/dismissed VM exactly once
    // without closing the rotation-retained current one.
    val formSessionCoordinator: ItemFormSessionCoordinator = viewModel(
        key = "item-form-session-coordinator",
    )
    var searchFocusCounter by remember { mutableIntStateOf(0) }
    var consumedNonce by remember { mutableLongStateOf(Long.MIN_VALUE) }

    fun closeActiveFormVm() {
        formSessionCoordinator.activeVm?.close()
        formSessionCoordinator.activeVm = null
        formSessionCoordinator.activeKey = null
    }

    val formMode: ItemFormMode? = if (!formOpen) {
        null
    } else {
        formEditItemId?.let { ItemFormMode.Edit(it) }
            ?: ItemFormMode.Create(initialPresetKey = formPresetKey)
    }

    fun openCreateForm(presetKey: String?) {
        formOpenSessionId++
        formEditItemId = null
        formPresetKey = presetKey
        formOpen = true
    }

    fun openEditForm(itemId: String) {
        if (currentUserRole != null && RolePermissions.allows(currentUserRole, Permission.EDIT_ITEM)) {
            formOpenSessionId++
            formPresetKey = null
            formEditItemId = itemId
            formOpen = true
        }
    }

    // Consume each shell/deep-link request exactly once, then
    // clear it in the shell (M17 Task 4 clear-on-consume, the
    // other destinations' pattern): without clearing, a scanCode
    // would re-apply on every return to Stock Catalog.
    // consumedNonce stays as belt-and-suspenders. Precedence:
    // scanCode first (wins over focusSearch/newItem/itemId),
    // then focusSearch, then newItem over itemId, then the
    // stockStatus seed, and the categoryId seed last (plain
    // browse requests only; see CatalogOpenRequest).
    LaunchedEffect(catalogRequest?.nonce) {
        val request = catalogRequest ?: return@LaunchedEffect
        if (request.nonce == consumedNonce) return@LaunchedEffect
        consumedNonce = request.nonce
        when {
            request.scanCode != null -> {
                catalogViewModel.onEvent(CatalogEvent.ScannedCode(request.scanCode))
            }
            request.focusSearch -> searchFocusCounter++
            request.newItem -> {
                if (currentUserRole != null &&
                    RolePermissions.allows(currentUserRole, Permission.CREATE_ITEM)
                ) {
                    openCreateForm(request.presetKey)
                }
            }
            request.itemId != null -> {
                catalogViewModel.onEvent(CatalogEvent.ItemClicked(request.itemId))
            }
            request.stockStatus != null -> {
                catalogViewModel.onEvent(CatalogEvent.StockStatusSelected(request.stockStatus))
            }
            request.categoryId != null -> {
                catalogViewModel.onEvent(CatalogEvent.CategorySelected(request.categoryId))
            }
        }
        onConsumeCatalogRequest()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        CatalogRoute(
            viewModel = catalogViewModel,
            onNewItem = { openCreateForm(null) },
            onOpenItem = {},
            onEditItem = { openEditForm(it) },
            searchFocusRequest = searchFocusCounter,
        )
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).padding(ShoppiSpacing.medium),
        ) { data ->
            ShoppiSnackbar(
                text = data.visuals.message,
                actionLabel = data.visuals.actionLabel,
                onAction = { data.performAction() },
            )
        }
        val mode = formMode
        if (mode != null) {
            // Keyed by mode AND a per-open session id: a create
            // instance must never be reused for an edit open (or with
            // a stale deep-link preset), and two successive opens of
            // the same mode get distinct ViewModels rather than one
            // retaining the previous open's save callbacks/marker.
            val formKey = itemFormViewModelKey(mode, formOpenSessionId)
            val formViewModel: ItemFormViewModel = viewModel(
                key = formKey,
                factory = viewModelFactory {
                    initializer { graph.createItemFormViewModel(mode) }
                },
            )
            // Close the superseded open's VM exactly once. On rotation
            // the saved key is unchanged, so the retained current VM is
            // deliberately left running (its saved session id keeps it).
            LaunchedEffect(formKey) {
                val previous = formSessionCoordinator.activeKey
                if (shouldCloseSupersededFormVm(previous, formKey)) {
                    formSessionCoordinator.activeVm?.close()
                }
                formSessionCoordinator.activeVm = formViewModel
                formSessionCoordinator.activeKey = formKey
            }
            ItemFormRoute(
                viewModel = formViewModel,
                onDismiss = {
                    closeActiveFormVm()
                    formOpen = false
                },
                onSaved = { _, _ -> },
                onRefreshCatalog = { catalogViewModel.refresh() },
                onItemCreated = { itemId ->
                    hostScope.launch {
                        showCreateUndoSnackbar(
                            hostState = snackbarHostState,
                            archiveCreated = formViewModel::archiveCreated,
                            itemId = itemId,
                            onArchived = { catalogViewModel.refresh() },
                        )
                    }
                },
            )
        }
    }
}

/**
 * Customers host (M10 Task 5): resolves the unlocked session actor
 * (company + role) through the graph, then creates the
 * CustomersViewModel scoped to the Customers nav destination
 * (catalog host precedent). The shell-passed role mirrors the
 * catalog host parameter; actor resolution re-reads the session
 * because the company id is needed too. Resolution failures fail
 * closed to a message instead of crashing the shell.
 */
@Composable
internal fun CustomersHost(
    graph: AppGraph,
    customersRequest: CustomersOpenRequest? = null,
    currentUserRole: Role?,
    onOpenInvoice: ((invoiceId: String) -> Unit)? = null,
    onReceivePayment: ((partyId: String) -> Unit)? = null,
    onOpenStatement: ((partyId: String) -> Unit)? = null,
) {
    var actor by remember { mutableStateOf<Pair<String, Role>?>(null) }
    var resolved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            actor = graph.resolveSessionActor()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_START_TAG, "Failed to resolve customers session")
            failed = true
        }
        resolved = true
    }
    val resolvedActor = actor
    if (resolvedActor != null) {
        val customersViewModel: CustomersViewModel = viewModel(
            key = "customers-" + resolvedActor.first,
            factory = viewModelFactory {
                initializer {
                    graph.createCustomersViewModel(resolvedActor.first, resolvedActor.second)
                }
            },
        )
        // Cross-navigation consumption (M11 Task 10, spec
        // section 12.3): the shell sets this request when invoice
        // detail asks to view its customer; the ViewModel applies
        // it once per (customerId, nonce) and no-ops unknown ids.
        LaunchedEffect(customersRequest?.customerId, customersRequest?.nonce) {
            customersViewModel.onOpenRequest(customersRequest)
        }
        CustomersRoute(
            viewModel = customersViewModel,
            onOpenInvoice = onOpenInvoice,
            onReceivePayment = onReceivePayment,
            onOpenStatement = onOpenStatement,
        )
    } else if (!resolved) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            ShoppiLoadingState(message = "Loading customers")
        }
    } else {
        Box(
            modifier = Modifier.fillMaxSize().padding(ShoppiSpacing.large),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (failed) {
                    "Customers are unavailable right now. Please try again."
                } else {
                    "Customers are unavailable until you sign in."
                },
            )
        }
    }
}


/**
 * Suppliers host (M10 Task 7), mirroring [CustomersHost]: the
 * shell supplies the signed-in role, the actor (company + role)
 * resolves once here because the company id is needed too, and
 * failures fail closed to a message instead of crashing the
 * shell. [onViewAllInCatalog] is the shell callback that
 * navigates to the catalog destination from the supplier detail.
 */
@Composable
internal fun SuppliersHost(
    graph: AppGraph,
    suppliersRequest: SuppliersOpenRequest? = null,
    currentUserRole: Role?,
    onViewAllInCatalog: () -> Unit = {},
) {
    var actor by remember { mutableStateOf<Pair<String, Role>?>(null) }
    var resolved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            actor = graph.resolveSessionActor()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_START_TAG, "Failed to resolve suppliers session")
            failed = true
        }
        resolved = true
    }
    val resolvedActor = actor
    if (resolvedActor != null) {
        val suppliersViewModel: SuppliersViewModel = viewModel(
            key = "suppliers-" + resolvedActor.first,
            factory = viewModelFactory {
                initializer {
                    graph.createSuppliersViewModel(resolvedActor.first, resolvedActor.second)
                }
            },
        )
        // Deep-link consumption (M10 Task 10, spec B6): each
        // request id applies once in the ViewModel, so this
        // effect re-running on recomposition/rotation is a
        // no-op after first delivery.
        LaunchedEffect(suppliersRequest?.supplierId) {
            suppliersViewModel.onOpenRequest(suppliersRequest)
        }
        SuppliersRoute(
            viewModel = suppliersViewModel,
            onViewAllInCatalog = onViewAllInCatalog,
        )
    } else if (!resolved) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            ShoppiLoadingState(message = "Loading suppliers")
        }
    } else {
        Box(
            modifier = Modifier.fillMaxSize().padding(ShoppiSpacing.large),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (failed) {
                    "Suppliers are unavailable right now. Please try again."
                } else {
                    "Suppliers are unavailable until you sign in."
                },
            )
        }
    }
}
/**
 * Invoices host (M11 Task 10), mirroring [SuppliersHost]: the
 * shell supplies the signed-in role, the actor (company + role)
 * resolves once here because the company id is needed too, and
 * failures fail closed to a message instead of crashing the
 * shell. The graph's single InvoiceRepository (built in Task 9
 * for the customers purchase-history graph) is reused - never a
 * second construction. ViewModels are created inside
 * InvoicesNavHost per destination (Task 8), so no AppGraph VM
 * factories exist for invoices. The seller context maps the live
 * company row (state code/name/GSTIN) here; hosting never blocks
 * on it - the nav host's blank initial value is the designed
 * transient until the company emits, and the editor VM hot-
 * updates on every emission (Task 8 fix). [onOpenCustomer] is the
 * shell callback from invoice detail (spec section 12.3);
 * [onConsumedOpenRequest] clears the shell seed after the nav
 * host navigates (navigate-before-consume, Task 8).
 */
@Composable
internal fun InvoicesHost(
    graph: AppGraph,
    invoicesRequest: InvoiceOpenRequest? = null,
    currentUserRole: Role?,
    onOpenCustomer: (String) -> Unit = {},
    onReceivePayment: (String) -> Unit = {},
    onConsumedOpenRequest: () -> Unit = {},
) {
    var actor by remember { mutableStateOf<Pair<String, Role>?>(null) }
    var resolved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            actor = graph.resolveSessionActor()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_START_TAG, "Failed to resolve invoices session")
            failed = true
        }
        resolved = true
    }
    val resolvedActor = actor
    if (resolvedActor != null) {
        val companyId = resolvedActor.first
        val sellerContext = remember(companyId) {
            graph.companySettingsRepository.observeCompany(companyId).map { company ->
                InvoiceSellerContext(
                    stateCode = company?.stateCode.orEmpty(),
                    stateName = company?.state.orEmpty(),
                    gstin = company?.gstin.orEmpty(),
                )
            }
        }
        InvoicesNavHost(
            companyId = companyId,
            role = resolvedActor.second,
            invoiceRepository = graph.invoiceRepository,
            catalogRepository = graph.catalogRepository,
            partyRepository = graph.partyRepository,
            sellerContext = sellerContext,
            openRequest = invoicesRequest,
            onOpenCustomer = onOpenCustomer,
            onReceivePayment = onReceivePayment,
            onConsumedOpenRequest = onConsumedOpenRequest,
            modifier = Modifier.fillMaxSize(),
        )
    } else if (!resolved) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            ShoppiLoadingState(message = "Loading invoices")
        }
    } else {
        Box(
            modifier = Modifier.fillMaxSize().padding(ShoppiSpacing.large),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (failed) {
                    "Invoices are unavailable right now. Please try again."
                } else {
                    "Invoices are unavailable until you sign in."
                },
            )
        }
    }
}
/**
 * Receipts host (M13 Task 7), mirroring [InvoicesHost]: the
 * shell supplies the signed-in role, the actor (company + role)
 * resolves once here because the company id is needed too, and
 * failures fail closed to a message instead of crashing the
 * shell. The graph's single ReceiptRepository (built in Task 5)
 * is reused - never a second construction. ViewModels are
 * created inside ReceiptsNavHost per destination, so no
 * AppGraph VM factories exist for receipts. [onOpenInvoice] is
 * the shell callback from the detail allocation rows;
 * [onConsumedOpenRequest] clears the shell seed after the nav
 * host navigates (navigate-before-consume, invoices precedent).
 * Task 9: the document preview route is bound inside
 * ReceiptsNavHost (detail/saved-panel Print navigates there);
 * the host passes the graph's company-settings repository for
 * the document letterhead read.
 */
@Composable
internal fun ReceiptsHost(
    graph: AppGraph,
    receiptsRequest: ReceiptsOpenRequest? = null,
    currentUserRole: Role?,
    onOpenInvoice: (String) -> Unit = {},
    onConsumedOpenRequest: () -> Unit = {},
) {
    var actor by remember { mutableStateOf<Pair<String, Role>?>(null) }
    var resolved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            actor = graph.resolveSessionActor()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_START_TAG, "Failed to resolve receipts session")
            failed = true
        }
        resolved = true
    }
    val resolvedActor = actor
    if (resolvedActor != null) {
        ReceiptsNavHost(
            companyId = resolvedActor.first,
            role = resolvedActor.second,
            receiptRepository = graph.receiptRepository,
            partyRepository = graph.partyRepository,
            companySettingsRepository = graph.companySettingsRepository,
            openRequest = receiptsRequest,
            onOpenInvoice = onOpenInvoice,
            onConsumedOpenRequest = onConsumedOpenRequest,
            modifier = Modifier.fillMaxSize(),
        )
    } else if (!resolved) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            ShoppiLoadingState(message = "Loading receipts")
        }
    } else {
        Box(
            modifier = Modifier.fillMaxSize().padding(ShoppiSpacing.large),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (failed) {
                    "Receipts are unavailable right now. Please try again."
                } else {
                    "Receipts are unavailable until you sign in."
                },
            )
        }
    }
}
/**
 * Ledgers host (M14 Task 9), mirroring [ReceiptsHost]: the shell
 * supplies the signed-in role, the actor (company + role)
 * resolves once here because the company id is needed too, and
 * failures fail closed to a message instead of crashing the
 * shell. The graph's single LedgerRepository (built in Task 9)
 * is reused - never a second construction. ViewModels are
 * created inside LedgersNavHost per destination, so no AppGraph
 * VM factories exist for ledgers (receipts precedent, fix round
 * 1). [onOpenInvoice]/[onOpenReceipt] back the detail history
 * rows, [onOpenReceivePayment] the Receive action, and
 * [onEditOpeningDebt] routes through the shell's customers
 * mediator (openOpeningDebt flag, spec B3); the consume callback
 * clears the shell seed after the nav host navigates
 * (navigate-before-consume, receipts precedent).
 */
@Composable
internal fun LedgersHost(
    graph: AppGraph,
    ledgersRequest: LedgersOpenRequest? = null,
    currentUserRole: Role?,
    onOpenInvoice: (String) -> Unit = {},
    onOpenReceipt: (String) -> Unit = {},
    onOpenReceivePayment: (String) -> Unit = {},
    onEditOpeningDebt: (String) -> Unit = {},
    onConsumedOpenRequest: () -> Unit = {},
) {
    var actor by remember { mutableStateOf<Pair<String, Role>?>(null) }
    var resolved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            actor = graph.resolveSessionActor()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_START_TAG, "Failed to resolve ledgers session")
            failed = true
        }
        resolved = true
    }
    val resolvedActor = actor
    if (resolvedActor != null) {
        LedgersNavHost(
            companyId = resolvedActor.first,
            role = resolvedActor.second,
            ledgerRepository = graph.ledgerRepository,
            companySettingsRepository = graph.companySettingsRepository,
            openRequest = ledgersRequest,
            onConsumedOpenRequest = onConsumedOpenRequest,
            onOpenInvoice = onOpenInvoice,
            onOpenReceipt = onOpenReceipt,
            onOpenReceivePayment = onOpenReceivePayment,
            onEditOpeningDebt = onEditOpeningDebt,
            modifier = Modifier.fillMaxSize(),
        )
    } else if (!resolved) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            ShoppiLoadingState(message = "Loading ledgers")
        }
    } else {
        Box(
            modifier = Modifier.fillMaxSize().padding(ShoppiSpacing.large),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (failed) {
                    "Ledgers are unavailable right now. Please try again."
                } else {
                    "Ledgers are unavailable until you sign in."
                },
            )
        }
    }
}
/**
 * Daybook host (M15 Task 7), mirroring [LedgersHost]: the actor
 * (company + role) resolves once here because the company id is
 * needed too, and failures fail closed to a message instead of
 * crashing the shell. The graph's single DaybookRepository
 * (built in AppGraph) is reused - never a second construction.
 * Daybook reads are ungated behind the shell DAYBOOK gate
 * (spec Dv10), so no role is threaded into the nav host. ViewModels
 * are created inside DaybookNavHost (ledgers precedent).
 * [onOpenInvoice]/[onOpenReceipt] back the row taps through the
 * shell mediators.
 */
@Composable
internal fun DaybookHost(
    graph: AppGraph,
    onOpenInvoice: (String) -> Unit = {},
    onOpenReceipt: (String) -> Unit = {},
) {
    var actor by remember { mutableStateOf<Pair<String, Role>?>(null) }
    var resolved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            actor = graph.resolveSessionActor()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_START_TAG, "Failed to resolve daybook session")
            failed = true
        }
        resolved = true
    }
    val resolvedActor = actor
    if (resolvedActor != null) {
        DaybookNavHost(
            companyId = resolvedActor.first,
            daybookRepository = graph.daybookRepository,
            companySettingsRepository = graph.companySettingsRepository,
            onOpenInvoice = onOpenInvoice,
            onOpenReceipt = onOpenReceipt,
            modifier = Modifier.fillMaxSize(),
        )
    } else if (!resolved) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            ShoppiLoadingState(message = "Loading daybook")
        }
    } else {
        Box(
            modifier = Modifier.fillMaxSize().padding(ShoppiSpacing.large),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (failed) {
                    "Daybook is unavailable right now. Please try again."
                } else {
                    "Daybook is unavailable until you sign in."
                },
            )
        }
    }
}
/**
 * Purchase-orders host (M16 Task 6), mirroring [DaybookHost]
 * and [LedgersHost]: the actor (company + role) resolves once
 * here because the company id is needed too, and failures fail
 * closed to a message instead of crashing the shell. The
 * graph's single PurchaseOrderRepository (built in AppGraph)
 * is reused - never a second construction.
 * [canManagePurchaseOrders] is the PURCHASE_ORDERS permission
 * check on the resolved role (spec Dv14): it gates the UI
 * affordances here; the repository re-checks before any write.
 * The shell-passed [currentUserRole] mirrors the ledgers host
 * shape; the resolved session role is authoritative.
 */
@Composable
internal fun PurchaseOrdersHost(
    graph: AppGraph,
    purchaseOrdersRequest: PurchaseOrdersOpenRequest? = null,
    currentUserRole: Role? = null,
    onConsumedOpenRequest: () -> Unit = {},
    purchaseOrdersCreateRequest: PurchaseOrderCreateRequest? = null,
    onConsumedCreateRequest: () -> Unit = {},
) {
    var actor by remember { mutableStateOf<Pair<String, Role>?>(null) }
    var resolved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            actor = graph.resolveSessionActor()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_START_TAG, "Failed to resolve purchase orders session")
            failed = true
        }
        resolved = true
    }
    val resolvedActor = actor
    if (resolvedActor != null) {
        PurchaseOrdersNavHost(
            purchaseOrderRepository = graph.purchaseOrderRepository,
            partyRepository = graph.partyRepository,
            catalogRepository = graph.catalogRepository,
            companySettingsRepository = graph.companySettingsRepository,
            companyId = resolvedActor.first,
            role = resolvedActor.second,
            openRequest = purchaseOrdersRequest,
            onConsumeOpenRequest = onConsumedOpenRequest,
            createRequest = purchaseOrdersCreateRequest,
            onConsumeCreateRequest = onConsumedCreateRequest,
            canManagePurchaseOrders = RolePermissions.allows(
                resolvedActor.second,
                Permission.PURCHASE_ORDERS,
            ),
            modifier = Modifier.fillMaxSize(),
        )
    } else if (!resolved) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            ShoppiLoadingState(message = "Loading purchase orders")
        }
    } else {
        Box(
            modifier = Modifier.fillMaxSize().padding(ShoppiSpacing.large),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (failed) {
                    "Purchase Orders are unavailable right now. Please try again."
                } else {
                    "Purchase Orders are unavailable until you sign in."
                },
            )
        }
    }
}
/** Resolved dashboard session snapshot published atomically. */
private data class DashboardHostSession(
    val actor: Pair<String, Role>,
    val displayName: String?,
)

/**
 * Dashboard host (M18 Task 8), mirroring [PurchaseOrdersHost]:
 * the actor (company + role) resolves once here because the
 * company id is needed too, and the display name loads directly
 * via LocalUserDao (spec 5.2 - the ViewModel owns the "there"
 * fallback for a missing user). Failures fail closed to a
 * message instead of crashing the shell. The graph's single
 * DashboardRepository and NotificationRepository instances are
 * reused - never a second construction - so the dashboard
 * generation trigger and the bell badge share one store.
 * Callback translations (metric/item/quick-add/restock) are
 * owned by the ShoppiShell setters passed in here.
 *
 * M21 gate fix: actor and display name are resolved into locals
 * first and published together as one [DashboardHostSession]
 * snapshot, and FeatureDashboardHost is gated on that snapshot
 * being resolved. Previously the actor state write triggered
 * recomposition while the suspending getById display-name read
 * was still pending, so the keyed DashboardViewModel (created
 * once) captured displayName = null and pinned the "there"
 * greeting fallback for the whole session.
 */
@Composable
internal fun DashboardHost(
    graph: AppGraph,
    userId: String,
    onMetricTap: (StockStatusFilter?) -> Unit = {},
    onItemTap: (String) -> Unit = {},
    onCreatePo: (DashboardRestockTarget) -> Unit = {},
    onLogReceipt: (String) -> Unit = {},
    onOpenPurchaseOrders: () -> Unit = {},
    onOpenDaybook: () -> Unit = {},
    onQuickAddPreset: (String?) -> Unit = {},
    onOpenInsights: () -> Unit = {},
) {
    var session by remember { mutableStateOf<DashboardHostSession?>(null) }
    var resolved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            val actor = graph.resolveSessionActor()
            val displayName = graph.localUserDao.getById(userId)?.displayName
            if (actor != null) {
                session = DashboardHostSession(actor = actor, displayName = displayName)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_START_TAG, "Failed to resolve dashboard session")
            failed = true
        }
        resolved = true
    }
    val resolvedSession = session
    if (resolved && resolvedSession != null) {
        FeatureDashboardHost(
            dashboardRepository = graph.dashboardRepository,
            notificationRepository = graph.notificationRepository,
            customPresetRepository = graph.customPresetRepository,
            presetResolver = graph.presetResolver,
            companyId = resolvedSession.actor.first,
            userId = userId,
            displayName = resolvedSession.displayName,
            role = resolvedSession.actor.second,
            onMetricTap = onMetricTap,
            onItemTap = onItemTap,
            onCreatePo = onCreatePo,
            onLogReceipt = onLogReceipt,
            onOpenPurchaseOrders = onOpenPurchaseOrders,
            onOpenDaybook = onOpenDaybook,
            onQuickAddPreset = onQuickAddPreset,
            analyticsRepository = graph.analyticsRepository,
            dismissedInsightsRepository = graph.dismissedInsightsRepository,
            onOpenInsights = onOpenInsights,
            modifier = Modifier.fillMaxSize(),
        )
    } else if (!resolved) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            ShoppiLoadingState(message = "Loading dashboard")
        }
    } else {
        Box(
            modifier = Modifier.fillMaxSize().padding(ShoppiSpacing.large),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (failed) {
                    "Dashboard is unavailable right now. Please try again."
                } else {
                    "Dashboard is unavailable until you sign in."
                },
            )
        }
    }
}

/**
 * Notifications host (M18 Task 8), mirroring [DashboardHost]:
 * the actor resolves once here, then the feature
 * notification-center host renders over the graph's single
 * NotificationRepository (shared with the bell badge and the
 * dashboard generation trigger). Row-tap navigation leaves
 * through [onNavigate] unchanged: the shell translates the
 * reference (catalog item / PO detail / no-op) and the
 * ViewModel has already marked the row read.
 */
@Composable
internal fun NotificationsHost(
    graph: AppGraph,
    userId: String,
    onNavigate: (NotificationReferenceType, String?) -> Unit = { _, _ -> },
) {
    var actor by remember { mutableStateOf<Pair<String, Role>?>(null) }
    var resolved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            actor = graph.resolveSessionActor()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_START_TAG, "Failed to resolve notifications session")
            failed = true
        }
        resolved = true
    }
    val resolvedActor = actor
    if (resolvedActor != null) {
        FeatureNotificationsHost(
            notificationRepository = graph.notificationRepository,
            companyId = resolvedActor.first,
            userId = userId,
            todayKeyProvider = { localDateKey(WallClock.nowMillis()) },
            clock = WallClock,
            onNavigate = onNavigate,
            modifier = Modifier.fillMaxSize(),
        )
    } else if (!resolved) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            ShoppiLoadingState(message = "Loading notifications")
        }
    } else {
        Box(
            modifier = Modifier.fillMaxSize().padding(ShoppiSpacing.large),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (failed) {
                    "Notifications are unavailable right now. Please try again."
                } else {
                    "Notifications are unavailable until you sign in."
                },
            )
        }
    }
}

/**
 * Global-search host (M18 Task 8), mirroring [DashboardHost]:
 * the actor resolves once here, then the search ViewModel is
 * created scoped to the Search nav destination over the graph's
 * single GlobalSearchRepository. Taps emit SearchNavigation
 * only - the shell translator application owns navigation.
 */
@Composable
internal fun SearchHost(
    graph: AppGraph,
    onNavigate: (SearchNavigation) -> Unit = {},
) {
    var actor by remember { mutableStateOf<Pair<String, Role>?>(null) }
    var resolved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            actor = graph.resolveSessionActor()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_START_TAG, "Failed to resolve search session")
            failed = true
        }
        resolved = true
    }
    val resolvedActor = actor
    if (resolvedActor != null) {
        val searchViewModel: GlobalSearchViewModel = viewModel(
            key = "search-" + resolvedActor.first,
            factory = viewModelFactory {
                initializer {
                    GlobalSearchViewModel(
                        repository = graph.globalSearchRepository,
                        companyId = resolvedActor.first,
                        role = resolvedActor.second,
                    )
                }
            },
        )
        GlobalSearchScreen(
            viewModel = searchViewModel,
            onNavigate = onNavigate,
            modifier = Modifier.fillMaxSize(),
        )
    } else if (!resolved) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            ShoppiLoadingState(message = "Loading search")
        }
    } else {
        Box(
            modifier = Modifier.fillMaxSize().padding(ShoppiSpacing.large),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (failed) {
                    "Search is unavailable right now. Please try again."
                } else {
                    "Search is unavailable until you sign in."
                },
            )
        }
    }
}

/**
 * Analytics host (M19 Task 11), mirroring [DashboardHost] with the
 * M18 fail-closed discipline: the ViewModel is created and its
 * state collected ABOVE the null-role gate (hook order is
 * unconditional across gate oscillation), the actor scope/role
 * are pushed via effects, and only the UI branch is conditional.
 * While the actor is unresolved the host shows a loading surface;
 * an unresolvable actor fails closed to an unavailable message.
 * Category/item/supplier taps leave through the shell setters
 * threaded in as callbacks - no navigation happens here.
 */
@Composable
internal fun AnalyticsHost(
    graph: AppGraph,
    userId: String,
    onCategoryTap: (String) -> Unit = {},
    onItemTap: (String) -> Unit = {},
    onSupplierTap: (String) -> Unit = {},
) {
    val analyticsViewModel: AnalyticsViewModel = viewModel(
        key = "analytics-" + userId,
        factory = viewModelFactory {
            initializer { graph.createAnalyticsViewModel() }
        },
    )
    var actor by remember { mutableStateOf<Pair<String, Role>?>(null) }
    var resolved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            actor = graph.resolveSessionActor()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_START_TAG, "Failed to resolve analytics session")
            failed = true
        }
        resolved = true
    }
    val resolvedActor = actor
    LaunchedEffect(resolvedActor) {
        resolvedActor?.let { (companyId, role) ->
            analyticsViewModel.updateCompany(companyId, userId)
            analyticsViewModel.updateRole(role)
        }
    }
    // Resume reload (M19 final-review fix 4): the Suppliers tab's
    // PO bulk read is one-shot, so re-read it whenever this
    // destination resumes (refresh also restarts Error arms).
    LifecycleResumeEffect(analyticsViewModel) {
        analyticsViewModel.refresh()
        onPauseOrDispose { }
    }
    val state by analyticsViewModel.uiState.collectAsStateWithLifecycle()
    if (resolvedActor != null) {
        AnalyticsScreen(
            state = state,
            onTabSelected = analyticsViewModel::selectTab,
            onCategorySelected = analyticsViewModel::setCategoryFilter,
            onSupplierSelected = analyticsViewModel::setSupplierFilter,
            onDayRangeSelected = analyticsViewModel::setDayRange,
            onClearItemFilters = analyticsViewModel::clearItemFilters,
            onRetry = analyticsViewModel::refresh,
            onCategoryTap = onCategoryTap,
            onItemTap = onItemTap,
            onSupplierTap = onSupplierTap,
            onExportCsv = analyticsViewModel::onExportCsv,
            onExportWriteSuccess = analyticsViewModel::onExportWriteSuccess,
            onExportWriteFailure = analyticsViewModel::onExportWriteFailure,
            onExportCancelled = analyticsViewModel::onExportCancelled,
            onExportMessageShown = analyticsViewModel::onExportMessageShown,
            modifier = Modifier.fillMaxSize(),
        )
    } else if (!resolved) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            ShoppiLoadingState(message = "Loading analytics")
        }
    } else {
        Box(
            modifier = Modifier.fillMaxSize().padding(ShoppiSpacing.large),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (failed) {
                    "Analytics is unavailable right now. Please try again."
                } else {
                    "Analytics is unavailable until you sign in."
                },
            )
        }
    }
}

/**
 * Insights host (M19 Task 11), mirroring [AnalyticsHost]: the
 * ViewModel and its state collection sit above the null-role
 * gate, the resolved actor pushes company/role scope, and item
 * taps leave through the shell catalog-item setter threaded in
 * as a callback.
 */
@Composable
internal fun InsightsHost(
    graph: AppGraph,
    userId: String,
    onItemTap: (String) -> Unit = {},
) {
    val insightsViewModel: InsightsViewModel = viewModel(
        key = "insights-" + userId,
        factory = viewModelFactory {
            initializer { graph.createInsightsViewModel() }
        },
    )
    var actor by remember { mutableStateOf<Pair<String, Role>?>(null) }
    var resolved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            actor = graph.resolveSessionActor()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_START_TAG, "Failed to resolve insights session")
            failed = true
        }
        resolved = true
    }
    val resolvedActor = actor
    LaunchedEffect(resolvedActor) {
        resolvedActor?.let { (companyId, role) ->
            insightsViewModel.updateCompany(companyId, userId)
            insightsViewModel.updateRole(role)
        }
    }
    // Resume reload (M19 final-review fix 2): this host's VM is
    // retained across saveState navigation, so a dismissal made on
    // the Dashboard surface must be re-read when this destination
    // resumes instead of resurrecting the card.
    LifecycleResumeEffect(insightsViewModel) {
        insightsViewModel.reloadDismissals()
        onPauseOrDispose { }
    }
    val state by insightsViewModel.uiState.collectAsStateWithLifecycle()
    if (resolvedActor != null) {
        InsightsScreen(
            state = state,
            onUrgencySelected = insightsViewModel::setUrgencyFilter,
            onConfidenceSelected = insightsViewModel::setConfidenceFilter,
            onSortSelected = insightsViewModel::setSortBy,
            onShowDismissedChange = insightsViewModel::setShowDismissed,
            onAnomalySeveritySelected = insightsViewModel::setAnomalySeverityFilter,
            onAnomalyTypeSelected = insightsViewModel::setAnomalyTypeFilter,
            onForecastItemSelected = insightsViewModel::selectForecastItem,
            onApply = insightsViewModel::onApply,
            onDismissReorder = insightsViewModel::onDismissReorder,
            onDismissAnomaly = insightsViewModel::onDismissAnomaly,
            onUndo = insightsViewModel::onUndo,
            onMessageShown = insightsViewModel::onMessageShown,
            onItemTap = onItemTap,
            onRetry = insightsViewModel::refresh,
            modifier = Modifier.fillMaxSize(),
        )
    } else if (!resolved) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            ShoppiLoadingState(message = "Loading insights")
        }
    } else {
        Box(
            modifier = Modifier.fillMaxSize().padding(ShoppiSpacing.large),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (failed) {
                    "AI Insights is unavailable right now. Please try again."
                } else {
                    "AI Insights is unavailable until you sign in."
                },
            )
        }
    }
}

/**
 * Create-Undo snackbar (web app.catalog.tsx:353-358 copy): shows
 * Item created + Undo on a host that outlives the form sheet;
 * Undo archives the just-created item (recorded deviation: web
 * hard-deletes) and confirms with Item creation undone. Failures
 * surface the repository message, falling back to the web error
 * copy. Split from the host so the wiring is device-testable.
 */
internal suspend fun showCreateUndoSnackbar(
    hostState: SnackbarHostState,
    archiveCreated: suspend (String) -> ItemResult,
    itemId: String,
    onArchived: () -> Unit,
) {
    val result = hostState.showSnackbar(
        message = "Item created",
        actionLabel = "Undo",
        duration = SnackbarDuration.Long,
    )
    if (result != SnackbarResult.ActionPerformed) return
    when (val archiveResult = archiveCreated(itemId)) {
        is ItemResult.Success -> {
            onArchived()
            hostState.showSnackbar("Item creation undone")
        }
        is ItemResult.Failure -> hostState.showSnackbar(
            archiveResult.message.takeIf { it.isNotBlank() } ?: "Failed to undo item creation.",
        )
    }
}

/**
 * Parses the catalog deep link (Task 12):
 * shoppi://stock-catalog?newItem=true&preset=<key>&item=<id>, plus
 * the legacy shoppi://new-item host (treated as newItem=true).
 * M18 adds ?status=in-stock|low-stock|out-of-stock, mapped to
 * the matching StockStatusFilter seed (unknown/absent -> null).
 * Returns null for other hosts and for a bare stock-catalog link
 * with no actionable params. An unknown preset key is passed
 * through untouched: the item form resolves it and opens the
 * blank picker when it does not resolve (no crash).
 */
internal fun parseCatalogDeepLinkRequest(uri: Uri?): CatalogOpenRequest? {
    if (uri == null) return null
    val host = uri.host
    if (host != "stock-catalog" && host != "new-item") return null
    val newItem = host == "new-item" || uri.getQueryParameter("newItem") == "true"
    val presetKey = uri.getQueryParameter("preset")?.takeIf { it.isNotBlank() }
    val itemId = uri.getQueryParameter("item")?.takeIf { it.isNotBlank() }
    val stockStatus = when (uri.getQueryParameter("status")) {
        "in-stock" -> StockStatusFilter.IN_STOCK
        "low-stock" -> StockStatusFilter.LOW
        "out-of-stock" -> StockStatusFilter.OUT
        else -> null
    }
    if (!newItem && presetKey == null && itemId == null && stockStatus == null) return null
    return CatalogOpenRequest(
        newItem = newItem,
        presetKey = presetKey.takeIf { newItem },
        itemId = itemId,
        stockStatus = stockStatus,
        nonce = 1L,
    )
}

/**
 * Parses the supplier deep link (M10 Task 10, spec B6):
 * shoppi://suppliers?supplier=<id>. Returns null for other
 * hosts and for a missing/blank supplier param. The id is not
 * resolved here: the suppliers ViewModel checks it against
 * this company's suppliers and no-ops when unknown (web
 * app.suppliers.tsx validateSearch + effect pin).
 */
internal fun parseSuppliersDeepLinkRequest(uri: Uri?): SuppliersOpenRequest? {
    if (uri == null) return null
    if (uri.host != "suppliers") return null
    val supplierId = uri.getQueryParameter("supplier")?.takeIf { it.isNotBlank() }
        ?: return null
    return SuppliersOpenRequest(supplierId = supplierId)
}
/**
 * Parses the invoice deep links (M11 Task 10, spec section 12):
 * shoppi://invoices?invoice=<id> seeds the detail open request
 * and the pre-existing shoppi://create-invoice seeds the
 * new-editor variant (editor/resume=false; draft resume stays on
 * the list banner). Returns null for other hosts and for a bare
 * shoppi://invoices link or a missing/blank invoice param (list
 * start destination). The id is not resolved here: the detail
 * screen is company-scoped and shows its not-found state for
 * unknown ids (Task 8).
 */
internal fun parseInvoicesDeepLinkRequest(uri: Uri?): InvoiceOpenRequest? {
    if (uri == null) return null
    return when (uri.host) {
        "invoices" -> {
            val invoiceId = uri.getQueryParameter("invoice")?.takeIf { it.isNotBlank() }
                ?: return null
            InvoiceOpenRequest(invoiceId = invoiceId)
        }
        "create-invoice" -> InvoiceOpenRequest(openNewEditor = true)
        else -> null
    }
}
/**
 * Parses the receipt deep link (M13 Task 7, spec section 8):
 * shoppi://receipts?receipt=<id> seeds the detail open request.
 * Returns null for other hosts and for a bare shoppi://receipts
 * link or a missing/blank receipt param (list start destination).
 * The id is not resolved here: the detail screen is
 * company-scoped and shows its not-found state for unknown ids.
 */
internal fun parseReceiptsDeepLinkRequest(uri: Uri?): ReceiptsOpenRequest? {
    if (uri == null) return null
    if (uri.host != "receipts") return null
    val receiptId = uri.getQueryParameter("receipt")?.takeIf { it.isNotBlank() }
        ?: return null
    return ReceiptsOpenRequest(receiptId = receiptId)
}
/**
 * Parses the ledger deep link (M14 Task 9, spec Dv13):
 * shoppi://ledgers?customer=<id> seeds the detail open request.
 * Returns null for other hosts and for a bare shoppi://ledgers
 * link or a missing/blank customer param (list start
 * destination). The id is not resolved here: the detail screen
 * is company-scoped and shows its not-found state for unknown
 * ids.
 */
internal fun parseLedgersDeepLinkRequest(uri: Uri?): LedgersOpenRequest? {
    if (uri == null) return null
    if (uri.host != "ledgers") return null
    val customerId = uri.getQueryParameter("customer")?.takeIf { it.isNotBlank() }
        ?: return null
    return LedgersOpenRequest(partyId = customerId, openStatement = false, nonce = 0L)
}
/**
 * Parses the purchase-order deep link (M16 Task 6, spec
 * sections 5/7): shoppi://purchase-orders?po=<id> seeds the
 * detail open request. Returns null for other hosts and for a
 * bare shoppi://purchase-orders link or a missing/blank po
 * param (list start destination). The id is not resolved here:
 * the detail surface is company-scoped and shows its not-found
 * state for unknown ids.
 */
internal fun parsePurchaseOrdersDeepLinkRequest(uri: Uri?): PurchaseOrdersOpenRequest? {
    if (uri == null) return null
    if (uri.host != "purchase-orders") return null
    val poId = uri.getQueryParameter("po")?.takeIf { it.isNotBlank() }
        ?: return null
    return PurchaseOrdersOpenRequest(poId = poId, nonce = 0L)
}
/**
 * Retains the single [AppGraph] across configuration changes so
 * the session and repositories used by retained screen ViewModels
 * stay the ones routing observes. Constructed only through the
 * explicit factory initializer in [MainActivity.onCreate] (direct
 * construction, no reflective factory), so it may stay private.
 */
private class AppGraphHolder(application: Application) : AndroidViewModel(application) {
    // Wave #5: reuse the process-wide graph initialized from Application.onCreate
    // so headless WorkManager (SyncGraph providers) and the UI share one instance.
    val graph: AppGraph = processAppGraph(application)
}
