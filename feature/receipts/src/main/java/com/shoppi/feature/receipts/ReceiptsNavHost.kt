package com.shoppi.feature.receipts

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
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
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.receipt.ReceiptRepository
import com.shoppi.data.settings.CompanySettingsRepository
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.feature.receipts.detail.ReceiptDetailScreen
import com.shoppi.feature.receipts.detail.ReceiptDetailViewModel
import com.shoppi.feature.receipts.document.ReceiptDocumentScreen
import com.shoppi.feature.receipts.document.ReceiptDocumentViewModel
import com.shoppi.feature.receipts.list.ReceiptListScreen
import com.shoppi.feature.receipts.list.ReceiptListViewModel
import com.shoppi.feature.receipts.receive.ReceivePaymentScreen
import com.shoppi.feature.receipts.receive.ReceivePaymentViewModel
import com.shoppi.model.auth.Role
import com.shoppi.designsystem.theme.rememberShoppiNavTransitions

private const val RECEIPTS_LIST_ROUTE = "receipts_list"
private const val RECEIPTS_DETAIL_ROUTE = "receipts_detail/{receiptId}"
private const val RECEIPTS_RECEIVE_ROUTE = "receipts_receive?partyId={partyId}"
private const val RECEIPTS_PREVIEW_ROUTE = "receipts_preview/{receiptId}"

/**
 * One-shot shell-to-receipts open request (M13 Task 7, spec
 * section 8): the shape of the shoppi://receipts?receipt=<id>
 * detail deep link ([receiptId]) and of the cross-feature
 * "Receive payment" entries from customer detail and invoice
 * detail ([partyId], opens the receive form prefilled for that
 * party). When [partyId] is set it wins over [receiptId] for
 * that request. [nonce] makes repeated identical requests
 * distinguishable so the nav host consumes each exactly once
 * (invoices precedent).
 */
data class ReceiptsOpenRequest(
    val receiptId: String? = null,
    val partyId: String? = null,
    val nonce: Long = 0L,
)

private fun receiptDetailRoute(receiptId: String): String =
    "receipts_detail/" + Uri.encode(receiptId)

private fun receiptPreviewRoute(receiptId: String): String =
    "receipts_preview/" + Uri.encode(receiptId)

private fun receiptReceiveRoute(partyId: String?): String =
    "receipts_receive?partyId=" + Uri.encode(partyId.orEmpty())

/**
 * Receipts feature nav host (M13 spec sections 8-9): internal
 * graph list (start) -> detail/{receiptId} -> receive (the
 * Task 6 receive-payment form, optionally prefilled for a
 * party); preview/{receiptId} is the Task 9 A5 document
 * destination. The detail and saved-panel Print actions
 * navigate to the preview route internally (the Task 7
 * `onPrintReceipt` host callback is bound here, Task 9).
 *
 * ViewModels are created here per destination (list VM for the
 * host lifetime, detail VM per receiptId, receive VM per entry,
 * document VM per preview entry), mirroring InvoicesNavHost.
 * [onOpenInvoice] backs the detail allocation rows (shell
 * navigates to Invoices); the reverse success snackbar is
 * host-owned so it outlives the popped detail (catalog
 * precedent). [companySettingsRepository] backs the document
 * letterhead read (Task 9).
 *
 * A deep-link / cross-navigation [openRequest] navigates BEFORE
 * [onConsumedOpenRequest] fires in the same effect, and a
 * remembered consumed-key guard applies each (variant, id, nonce)
 * exactly once per host lifetime (warm redelivery after the shell
 * clears the seed must not navigate twice; invoices precedent).
 * Unknown receipt ids resolve to the detail not-found state.
 */
@Composable
fun ReceiptsNavHost(
    companyId: String,
    role: Role,
    receiptRepository: ReceiptRepository,
    partyRepository: PartyRepository,
    companySettingsRepository: CompanySettingsRepository,
    openRequest: ReceiptsOpenRequest?,
    onOpenInvoice: (String) -> Unit,
    onConsumedOpenRequest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val navController = rememberNavController()

    val listViewModel: ReceiptListViewModel = viewModel(
        key = "receipt-list-" + companyId,
        factory = viewModelFactory {
            initializer {
                ReceiptListViewModel(receiptRepository, companyId)
            }
        },
    )

    // Wave #4: seed the visited flag on a restored non-list back stack so the
    // first real pop-back resume republishes instead of coalescing (invoices
    // precedent, M21 fix round 2).
    LaunchedEffect(Unit) {
        val restoredTopRoute = navController.currentBackStackEntry?.destination?.route
        if (restoredTopRoute != null && restoredTopRoute != RECEIPTS_LIST_ROUTE) {
            listViewModel.markVisitedForRestoredBackStack()
        }
    }

    // Reverse-success snackbar (spec section 8): host-owned so it
    // survives the detail pop; the detail reports the restored
    // summary through onReversed below.
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingReverseMessage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pendingReverseMessage) {
        val message = pendingReverseMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        pendingReverseMessage = null
    }

    val consumedOpenIds = remember { mutableSetOf<String>() }
    LaunchedEffect(openRequest?.receiptId, openRequest?.partyId, openRequest?.nonce) {
        val request = openRequest ?: return@LaunchedEffect
        // Key burned BEFORE navigate (invoices precedent): a
        // navigate failure never retries within this host lifetime;
        // the consume callback fires only after navigation issued.
        // The key carries the nonce so a fresh cross-navigation tap
        // for the same party/receipt re-applies, while warm
        // redelivery of the same request object stays a no-op. The
        // receive variant (party prefilled) wins over a detail id.
        val partyId = request.partyId?.takeIf { it.isNotBlank() }
        val receiptId = request.receiptId?.takeIf { it.isNotBlank() }
        if (partyId == null && receiptId == null) return@LaunchedEffect
        val consumeKey = if (partyId != null) {
            "receive#" + partyId + "#" + request.nonce
        } else {
            "detail#" + receiptId + "#" + request.nonce
        }
        if (!consumedOpenIds.add(consumeKey)) return@LaunchedEffect
        if (partyId != null) {
            navController.navigate(receiptReceiveRoute(partyId)) {
                launchSingleTop = true
            }
        } else {
            navController.navigate(receiptDetailRoute(receiptId.orEmpty())) {
                launchSingleTop = true
            }
        }
        onConsumedOpenRequest()
    }

    Box(modifier = modifier.fillMaxSize()) {
        val transitions = rememberShoppiNavTransitions<NavBackStackEntry>()
        NavHost(
            navController = navController,
            startDestination = RECEIPTS_LIST_ROUTE,
            modifier = Modifier.fillMaxSize(),
            enterTransition = transitions.enterTransition,
            exitTransition = transitions.exitTransition,
            popEnterTransition = transitions.popEnterTransition,
            popExitTransition = transitions.popExitTransition,
        ) {
            composable(RECEIPTS_LIST_ROUTE) {
                // Wave #4 freshness: the non-Room PagingSource never invalidates
                // on DB writes, so republish the query on resume after leaving
                // the list (receive/detail/preview) — saved receipts appear on
                // return without a process restart.
                DisposableEffect(listViewModel) {
                    onDispose { listViewModel.onListLeft() }
                }
                LifecycleResumeEffect(listViewModel) {
                    listViewModel.onListResumed()
                    onPauseOrDispose { }
                }
                val state by listViewModel.uiState.collectAsStateWithLifecycle()
                val pagingItems = listViewModel.items.collectAsLazyPagingItems()
                ReceiptListScreen(
                    state = state,
                    pagingItems = pagingItems,
                    onOpenReceipt = { receiptId ->
                        navController.navigate(receiptDetailRoute(receiptId)) {
                            launchSingleTop = true
                        }
                    },
                    onReceivePayment = {
                        navController.navigate(receiptReceiveRoute(null)) {
                            launchSingleTop = true
                        }
                    },
                    onQueryChange = listViewModel::onQueryChange,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            composable(
                route = RECEIPTS_RECEIVE_ROUTE,
                arguments = listOf(
                    navArgument("partyId") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                ),
            ) { backStackEntry ->
                val partyId = backStackEntry.arguments?.getString("partyId")
                    ?.takeIf { it.isNotBlank() }
                val receiveViewModel: ReceivePaymentViewModel = viewModel(
                    key = "receipt-receive-" + companyId + "-" + (partyId ?: "new"),
                    factory = viewModelFactory {
                        initializer {
                            ReceivePaymentViewModel(
                                receiptRepository = receiptRepository,
                                partyRepository = partyRepository,
                                companyId = companyId,
                                role = role,
                                initialPartyId = partyId,
                                savedStateHandle = createSavedStateHandle(),
                            )
                        }
                    },
                )
                val receiveState by receiveViewModel.uiState.collectAsStateWithLifecycle()
                // A Back/dismiss while the create is in flight would drop
                // the pending receipt (or let a second form mint another
                // key). Block it until the save settles; the screen's Done
                // is the only acknowledged exit (C6 lesson).
                BackHandler(enabled = receiveState.submitting) { }
                // The receive screen owns its "Receive payment"
                // headline and date picker (Task 6): the host adds
                // no second scaffold title. Done first resets the
                // form VM (rotation of the idempotency key), then
                // navigates back to the list.
                ReceivePaymentScreen(
                    state = receiveState,
                    onSearchChange = receiveViewModel::onSearchChange,
                    onCustomerSelected = receiveViewModel::onCustomerSelected,
                    onCustomerCleared = receiveViewModel::onCustomerCleared,
                    onDateChange = receiveViewModel::onDateChange,
                    onModeChange = receiveViewModel::onModeChange,
                    onAmountChange = receiveViewModel::onAmountChange,
                    onNoteChange = receiveViewModel::onNoteChange,
                    onSubmit = receiveViewModel::submit,
                    onPrintReceipt = { receiptId ->
                        navController.navigate(receiptPreviewRoute(receiptId)) {
                            launchSingleTop = true
                        }
                    },
                    onDone = {
                        receiveViewModel.onSavedDone()
                        navController.popBackStack(RECEIPTS_LIST_ROUTE, false)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            composable(
                route = RECEIPTS_DETAIL_ROUTE,
                arguments = listOf(
                    navArgument("receiptId") { type = NavType.StringType },
                ),
            ) { backStackEntry ->
                val receiptId = backStackEntry.arguments?.getString("receiptId")
                if (receiptId != null) {
                    val detailViewModel: ReceiptDetailViewModel = viewModel(
                        key = "receipt-detail-" + companyId + "-" + receiptId,
                        factory = viewModelFactory {
                            initializer {
                                ReceiptDetailViewModel(
                                    repository = receiptRepository,
                                    companyId = companyId,
                                    role = role,
                                    receiptId = receiptId,
                                )
                            }
                        },
                    )
                    ReceiptDetailScreen(
                        viewModel = detailViewModel,
                        onPrintReceipt = { receiptId ->
                            navController.navigate(receiptPreviewRoute(receiptId)) {
                                launchSingleTop = true
                            }
                        },
                        onOpenInvoice = onOpenInvoice,
                        onReversed = { message ->
                            pendingReverseMessage = message
                            navController.popBackStack(RECEIPTS_LIST_ROUTE, false)
                        },
                        onBack = { navController.popBackStack() },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            composable(
                route = RECEIPTS_PREVIEW_ROUTE,
                arguments = listOf(
                    navArgument("receiptId") { type = NavType.StringType },
                ),
            ) { backStackEntry ->
                val receiptId = backStackEntry.arguments?.getString("receiptId")
                if (receiptId != null) {
                    val documentViewModel: ReceiptDocumentViewModel = viewModel(
                        key = "receipt-document-" + companyId + "-" + receiptId,
                        factory = viewModelFactory {
                            initializer {
                                ReceiptDocumentViewModel(
                                    receiptRepository = receiptRepository,
                                    companySettingsRepository = companySettingsRepository,
                                    companyId = companyId,
                                    receiptId = receiptId,
                                )
                            }
                        },
                    )
                    ReceiptDocumentScreen(
                        viewModel = documentViewModel,
                        onBack = { navController.popBackStack() },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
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
    }
}
