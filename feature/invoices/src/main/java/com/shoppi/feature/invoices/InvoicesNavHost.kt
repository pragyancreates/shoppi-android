package com.shoppi.feature.invoices

import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.paging.compose.collectAsLazyPagingItems
import com.shoppi.data.catalog.CatalogRepository
import com.shoppi.data.invoice.InvoiceRepository
import com.shoppi.data.party.PartyRepository
import com.shoppi.feature.invoices.detail.InvoiceDetailScreen
import com.shoppi.feature.invoices.detail.InvoiceDetailViewModel
import com.shoppi.feature.invoices.document.InvoiceDocumentScreen
import com.shoppi.feature.invoices.document.InvoiceDocumentViewModel
import com.shoppi.feature.invoices.editor.InvoiceEditorScreen
import com.shoppi.feature.invoices.editor.InvoiceEditorViewModel
import com.shoppi.feature.invoices.list.InvoiceListScreen
import com.shoppi.feature.invoices.list.InvoiceListViewModel
import com.shoppi.model.auth.Role
import kotlinx.coroutines.flow.Flow
import com.shoppi.designsystem.theme.rememberShoppiNavTransitions

private const val INVOICE_LIST_ROUTE = "list"
private const val INVOICE_EDITOR_ROUTE = "editor/{resume}"
private const val INVOICE_DETAIL_ROUTE = "detail/{invoiceId}"
private const val INVOICE_PREVIEW_ROUTE = "preview/{invoiceId}"

/**
 * Seller tax context for the editor (M11 Task 7/8): state code,
 * state name and GSTIN resolved by the host from
 * CompanySettingsRepository.observeCompany(companyId) (Task 10
 * shell wiring maps it); blank values correctly block save with
 * the seller-state message. The editor VM is NOT keyed by this
 * triple: NavHost forwards every emission to the single VM via
 * updateSellerContext (fix round 1), so a blank->loaded
 * transition recomputes tax preview without discarding edits,
 * the idempotency key, or the autosaved draft.
 */
data class InvoiceSellerContext(
    val stateCode: String = "",
    val stateName: String = "",
    val gstin: String = "",
)

private fun invoiceEditorRoute(resume: Boolean): String = "editor/" + resume.toString()

private fun invoiceDetailRoute(invoiceId: String): String = "detail/" + Uri.encode(invoiceId)

private fun invoicePreviewRoute(invoiceId: String): String = "preview/" + Uri.encode(invoiceId)

/**
 * Invoices feature nav host (M11 spec section 12): internal graph
 * list (start) -> editor (new/resumed) -> detail/{invoiceId}
 * -> preview/{invoiceId} (M12 document preview).
 * ViewModels are created here per destination (list VM for the
 * host lifetime, editor VM per editor entry, detail VM per
 * invoiceId), mirroring the parties host factories; [role] is the
 * session role from the shell (Task 10 passes the real one) and
 * [sellerContext] is the mapped company-row flow above.
 *
 * A deep-link [openRequest] navigates (to detail, or to the
 * new editor for the create-invoice variant) BEFORE
 * [onConsumedOpenRequest] fires in the same effect, and a
 * remembered consumed-key guard applies each (variant, id, nonce)
 * exactly once per host lifetime (warm redelivery after the shell
 * clears the seed must not navigate twice; suppliers precedent).
 * Unknown ids resolve to the detail not-found state
 * (company-scoped silent no-op equivalent: nothing renders beyond
 * that state).
 */
@Composable
fun InvoicesNavHost(
    companyId: String,
    role: Role,
    invoiceRepository: InvoiceRepository,
    catalogRepository: CatalogRepository,
    partyRepository: PartyRepository,
    sellerContext: Flow<InvoiceSellerContext>,
    openRequest: InvoiceOpenRequest?,
    onOpenCustomer: (String) -> Unit,
    onReceivePayment: (String) -> Unit = {},
    onConsumedOpenRequest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val navController = rememberNavController()
    val seller by sellerContext.collectAsStateWithLifecycle(initialValue = InvoiceSellerContext())

    val listViewModel: InvoiceListViewModel = viewModel(
        key = "invoice-list-" + companyId,
        factory = viewModelFactory {
            initializer {
                InvoiceListViewModel(invoiceRepository, companyId)
            }
        },
    )

    // M21 fix round 2: a process-restored NavController has its back
    // stack already restored at first composition. If the restored
    // top is not the list, the list composable is never entered in
    // this VM lifetime, so neither DisposableEffect nor
    // LifecycleResumeEffect can mark it visited and the first
    // pop-back resume would be swallowed by first-resume coalescing.
    // Seed visited from that restored entry (Navigation 2.9 restores
    // before first composition; a cold start has an empty stack, so
    // its first list resume still coalesces with the init publish).
    LaunchedEffect(Unit) {
        val restoredTopRoute = navController.currentBackStackEntry?.destination?.route
        if (restoredTopRoute != null && restoredTopRoute != INVOICE_LIST_ROUTE) {
            listViewModel.markVisitedForRestoredBackStack()
        }
    }

    val consumedOpenIds = remember { mutableSetOf<String>() }
    LaunchedEffect(openRequest?.invoiceId, openRequest?.openNewEditor, openRequest?.nonce) {
        val request = openRequest ?: return@LaunchedEffect
        // Key burned BEFORE navigate (suppliers precedent): a
        // navigate failure never retries within this host lifetime;
        // the consume callback fires only after navigation issued.
        // The key carries the nonce so a fresh cross-navigation tap
        // for the same invoice re-applies, while warm redelivery of
        // the same request object stays a no-op. The new-editor
        // variant (shoppi://create-invoice) lands directly on the
        // editor with resume=false and wins over a detail id.
        val consumeKey = if (request.openNewEditor) {
            "editor#" + request.nonce
        } else {
            val invoiceId = request.invoiceId?.takeIf { it.isNotBlank() }
                ?: return@LaunchedEffect
            "detail#" + invoiceId + "#" + request.nonce
        }
        if (!consumedOpenIds.add(consumeKey)) return@LaunchedEffect
        if (request.openNewEditor) {
            navController.navigate(invoiceEditorRoute(resume = false)) {
                launchSingleTop = true
            }
        } else {
            navController.navigate(invoiceDetailRoute(request.invoiceId.orEmpty())) {
                launchSingleTop = true
            }
        }
        onConsumedOpenRequest()
    }

    val transitions = rememberShoppiNavTransitions<NavBackStackEntry>()
    NavHost(
        navController = navController,
        startDestination = INVOICE_LIST_ROUTE,
        modifier = modifier,
        enterTransition = transitions.enterTransition,
        exitTransition = transitions.exitTransition,
        popEnterTransition = transitions.popEnterTransition,
        popExitTransition = transitions.popExitTransition,
    ) {
        composable(INVOICE_LIST_ROUTE) {
            // M21 final-review fix: the list VM is hoisted above the
            // NavHost and cachedIn never re-queries the snapshot
            // PagingSource, so returning from editor/detail must
            // republish the query. Leaving marks the list visited so
            // even a deep-linked start that never resumed the list
            // still refreshes on its first real return.
            DisposableEffect(listViewModel) {
                onDispose { listViewModel.onListLeft() }
            }
            LifecycleResumeEffect(listViewModel) {
                listViewModel.onListResumed()
                onPauseOrDispose { }
            }
            val state by listViewModel.uiState.collectAsStateWithLifecycle()
            val pagingItems = listViewModel.items.collectAsLazyPagingItems()
            InvoiceListScreen(
                state = state,
                pagingItems = pagingItems,
                onOpenInvoice = { invoiceId ->
                    listViewModel.onDetailOpened(pagingItems.itemCount)
                    navController.navigate(invoiceDetailRoute(invoiceId)) {
                        launchSingleTop = true
                    }
                },
                onNewInvoice = { resume ->
                    navController.navigate(invoiceEditorRoute(resume)) {
                        launchSingleTop = true
                    }
                },
                onDiscardDraft = { listViewModel.discardDraft() },
                onQueryChange = listViewModel::onQueryChange,
                onStatusChange = listViewModel::onStatusChange,
                modifier = Modifier.fillMaxSize(),
            )
        }

        composable(
            route = INVOICE_EDITOR_ROUTE,
            arguments = listOf(
                navArgument("resume") { type = NavType.BoolType },
            ),
        ) { backStackEntry ->
            val resume = backStackEntry.arguments?.getBoolean("resume") ?: false
            val draft by invoiceRepository.observeDraft(companyId)
                .collectAsStateWithLifecycle(initialValue = null)
            val editorViewModel: InvoiceEditorViewModel = viewModel(
                key = "invoice-editor-" + companyId + "-" + resume,
                factory = viewModelFactory {
                    initializer {
                        InvoiceEditorViewModel(
                            invoiceRepository = invoiceRepository,
                            catalogRepository = catalogRepository,
                            partyRepository = partyRepository,
                            companyId = companyId,
                            role = role,
                            sellerStateCode = seller.stateCode,
                            sellerState = seller.stateName,
                            sellerGstin = seller.gstin,
                            resumeDraftJson = if (resume) draft?.payloadJson else null,
                        )
                    }
                },
            )
            // Hot seller seam (fix round 1): forward every emission
            // to the single editor VM; never recreate it per seller.
            LaunchedEffect(seller) {
                editorViewModel.updateSellerContext(
                    seller.stateCode, seller.stateName, seller.gstin,
                )
            }
            // The draft flow may emit after the VM was created
            // with a null payload; restore once per VM instance.
            var restoreDone by remember(editorViewModel) { mutableStateOf(false) }
            // C6: any exit (toolbar Back, system Back, swipe, destination
            // pop) disposes this composable before its ViewModel is cleared.
            // Commit pending service-line blur + the debounced draft here.
            DisposableEffect(editorViewModel) {
                onDispose { editorViewModel.commitAndLeave() }
            }
            LaunchedEffect(draft?.payloadJson, resume) {
                if (resume && !restoreDone) {
                    val payload = draft?.payloadJson
                    if (payload != null) {
                        editorViewModel.restoreDraft(payload)
                        restoreDone = true
                    }
                }
            }
            InvoiceEditorScreen(
                viewModel = editorViewModel,
                onSaved = { invoiceId ->
                    navController.navigate(invoiceDetailRoute(invoiceId)) {
                        popUpTo(INVOICE_LIST_ROUTE) { inclusive = false }
                        launchSingleTop = true
                    }
                },
                onBack = {
                    editorViewModel.commitAndLeave()
                    navController.popBackStack()
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        composable(
            route = INVOICE_DETAIL_ROUTE,
            arguments = listOf(
                navArgument("invoiceId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val invoiceId = backStackEntry.arguments?.getString("invoiceId")
            if (invoiceId != null) {
                val detailViewModel: InvoiceDetailViewModel = viewModel(
                    key = "invoice-detail-" + companyId + "-" + invoiceId,
                    factory = viewModelFactory {
                        initializer {
                            InvoiceDetailViewModel(
                                invoiceRepository = invoiceRepository,
                                companyId = companyId,
                                role = role,
                                invoiceId = invoiceId,
                            )
                        }
                    },
                )
                InvoiceDetailScreen(
                    viewModel = detailViewModel,
                    onOpenCustomer = onOpenCustomer,
                    onDeleted = { navController.popBackStack() },
                    onPrintPreview = {
                        navController.navigate(invoicePreviewRoute(invoiceId)) {
                            launchSingleTop = true
                        }
                    },
                    // M13 Task 7: shell-mediated receive-payment shortcut
                    // (partyId + balance gating lives in the detail screen).
                    onReceivePayment = onReceivePayment,
                    onBack = { navController.popBackStack() },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        composable(
            route = INVOICE_PREVIEW_ROUTE,
            arguments = listOf(
                navArgument("invoiceId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val invoiceId = backStackEntry.arguments?.getString("invoiceId")
            if (invoiceId != null) {
                val documentViewModel: InvoiceDocumentViewModel = viewModel(
                    key = "invoice-document-" + companyId + "-" + invoiceId,
                    factory = viewModelFactory {
                        initializer {
                            InvoiceDocumentViewModel(
                                invoiceRepository = invoiceRepository,
                                companyId = companyId,
                                invoiceId = invoiceId,
                            )
                        }
                    },
                )
                InvoiceDocumentScreen(
                    viewModel = documentViewModel,
                    onBack = { navController.popBackStack() },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
