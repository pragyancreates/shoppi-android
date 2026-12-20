package com.shoppi.feature.ledgers

import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.shoppi.data.ledger.LedgerRepository
import com.shoppi.data.settings.CompanySettingsRepository
import com.shoppi.feature.ledgers.detail.LedgerDetailScreen
import com.shoppi.feature.ledgers.detail.LedgerDetailViewModel
import com.shoppi.feature.ledgers.document.StatementDocumentScreen
import com.shoppi.feature.ledgers.document.StatementDocumentViewModel
import com.shoppi.feature.ledgers.list.LedgerListScreen
import com.shoppi.feature.ledgers.list.LedgerListViewModel
import com.shoppi.model.auth.Role
import com.shoppi.designsystem.theme.rememberShoppiNavTransitions

private const val LEDGERS_LIST_ROUTE = "list"
private const val LEDGERS_DETAIL_ROUTE = "detail/{partyId}"
private const val LEDGERS_STATEMENT_ROUTE = "statement/{partyId}"

/**
 * One-shot shell-to-ledgers open request (M14 Task 9, spec Dv12):
 * the shape of the shoppi://ledgers?customer=<id> detail deep
 * link ([partyId], opens the ledger detail) and of the
 * customer-detail Statement cross-navigation ([partyId] with
 * [openStatement] set, lands straight on the statement preview).
 * [nonce] makes repeated identical requests distinguishable so
 * the nav host consumes each exactly once (receipts precedent).
 */
data class LedgersOpenRequest(
    val partyId: String,
    val openStatement: Boolean = false,
    val nonce: Long,
)

private fun ledgerDetailRoute(partyId: String): String =
    "detail/" + Uri.encode(partyId)

private fun ledgerStatementRoute(partyId: String): String =
    "statement/" + Uri.encode(partyId)

/**
 * Ledger graph receiver helpers (M14 Task 9): each factory is an
 * extension on the graph-provided [LedgerRepository] capturing the
 * session company/role resolved by the shell host, mirroring the
 * inline `viewModelFactory { initializer { ... } }` construction
 * in ReceiptsNavHost. The feature module cannot depend on :app's
 * AppGraph, so the host receives the graph's repositories directly
 * (receipts/invoices precedent) and builds ViewModels per
 * destination through these receivers.
 */
private fun LedgerRepository.ledgerListViewModelFactory(
    companyId: String,
): ViewModelProvider.Factory = viewModelFactory {
    initializer { LedgerListViewModel(this@ledgerListViewModelFactory, companyId) }
}

private fun LedgerRepository.ledgerDetailViewModelFactory(
    companyId: String,
    role: Role,
): ViewModelProvider.Factory = viewModelFactory {
    initializer {
        LedgerDetailViewModel(
            ledgerRepository = this@ledgerDetailViewModelFactory,
            companyId = companyId,
            role = role,
        )
    }
}

private fun LedgerRepository.statementDocumentViewModelFactory(
    companySettingsRepository: CompanySettingsRepository,
    companyId: String,
): ViewModelProvider.Factory = viewModelFactory {
    initializer {
        StatementDocumentViewModel(
            ledgerRepository = this@statementDocumentViewModelFactory,
            companySettingsRepository = companySettingsRepository,
            companyId = companyId,
        )
    }
}

/**
 * Ledgers feature nav host (M14 spec section 9, Dv11-Dv12):
 * internal graph list (start) -> detail/{partyId} ->
 * statement/{partyId} (the Task 7 statement preview; Print/Share/
 * Save are bound inside the statement screen by Task 8). The
 * detail screen's Statement action navigates internally; Receive
 * payment, Edit opening debt, and the history-row invoice/receipt
 * taps thread to the shell callbacks (features never depend on
 * each other). [onBackToList] is the fallback when a back pop
 * has nowhere to go (statement opened directly at the start of
 * the internal back stack).
 *
 * ViewModels are created here per destination (list VM for the
 * host lifetime, detail/statement VMs per partyId), mirroring
 * ReceiptsNavHost; the detail and statement ViewModels load from
 * the host via `LaunchedEffect(partyId)` because their public
 * constructors take no party id (Task 4/5/7 pattern - the screens
 * own no load call).
 *
 * A deep-link / cross-navigation [openRequest] navigates BEFORE
 * [onConsumedOpenRequest] fires in the same effect, and a
 * remembered consumed-key guard applies each (variant, partyId,
 * nonce) exactly once per host lifetime (warm redelivery after
 * the shell clears the seed must not navigate twice; receipts
 * precedent). Unknown party ids resolve to the detail not-found
 * state (statement route: the "Customer not found" surface).
 */
@Composable
fun LedgersNavHost(
    companyId: String,
    role: Role,
    ledgerRepository: LedgerRepository,
    companySettingsRepository: CompanySettingsRepository,
    openRequest: LedgersOpenRequest?,
    onConsumedOpenRequest: () -> Unit,
    onOpenInvoice: (String) -> Unit,
    onOpenReceipt: (String) -> Unit,
    onOpenReceivePayment: (String) -> Unit,
    onEditOpeningDebt: (String) -> Unit,
    onBackToList: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val navController = rememberNavController()

    val listViewModel: LedgerListViewModel = viewModel(
        key = "ledger-list-" + companyId,
        factory = ledgerRepository.ledgerListViewModelFactory(companyId),
    )

    val consumedOpenIds = remember { mutableSetOf<String>() }
    LaunchedEffect(openRequest?.partyId, openRequest?.openStatement, openRequest?.nonce) {
        val request = openRequest ?: return@LaunchedEffect
        // Key burned BEFORE navigate (receipts precedent): a
        // navigate failure never retries within this host lifetime;
        // the consume callback fires only after navigation issued.
        // The key carries the nonce so a fresh cross-navigation tap
        // for the same party re-applies, while warm redelivery of
        // the same request object stays a no-op. The statement
        // variant (openStatement) wins over the detail route.
        val partyId = request.partyId.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val consumeKey = if (request.openStatement) {
            "statement#" + partyId + "#" + request.nonce
        } else {
            "detail#" + partyId + "#" + request.nonce
        }
        if (!consumedOpenIds.add(consumeKey)) return@LaunchedEffect
        if (request.openStatement) {
            navController.navigate(ledgerStatementRoute(partyId)) {
                launchSingleTop = true
            }
        } else {
            navController.navigate(ledgerDetailRoute(partyId)) {
                launchSingleTop = true
            }
        }
        onConsumedOpenRequest()
    }

    val transitions = rememberShoppiNavTransitions<NavBackStackEntry>()
    NavHost(
        navController = navController,
        startDestination = LEDGERS_LIST_ROUTE,
        modifier = modifier.fillMaxSize(),
        enterTransition = transitions.enterTransition,
        exitTransition = transitions.exitTransition,
        popEnterTransition = transitions.popEnterTransition,
        popExitTransition = transitions.popExitTransition,
    ) {
        composable(LEDGERS_LIST_ROUTE) {
            // Resume-only refresh (not on every recomposition): the list VM
            // is host-scoped, so returning from detail/receipt must refetch
            // its cached Pager generation.
            LifecycleResumeEffect(listViewModel) {
                listViewModel.onResume()
                onPauseOrDispose { }
            }
            LedgerListScreen(
                viewModel = listViewModel,
                onOpenLedger = { partyId ->
                    navController.navigate(ledgerDetailRoute(partyId)) {
                        launchSingleTop = true
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        composable(
            route = LEDGERS_DETAIL_ROUTE,
            arguments = listOf(
                navArgument("partyId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val partyId = backStackEntry.arguments?.getString("partyId")
            if (partyId != null) {
                val detailViewModel: LedgerDetailViewModel = viewModel(
                    key = "ledger-detail-" + companyId + "-" + partyId,
                    factory = ledgerRepository.ledgerDetailViewModelFactory(
                        companyId = companyId,
                        role = role,
                    ),
                )
                LaunchedEffect(partyId) { detailViewModel.load(partyId) }
                LedgerDetailScreen(
                    viewModel = detailViewModel,
                    onOpenReceive = onOpenReceivePayment,
                    onOpenStatement = { statementPartyId ->
                        navController.navigate(ledgerStatementRoute(statementPartyId)) {
                            launchSingleTop = true
                        }
                    },
                    onEditOpeningDebt = onEditOpeningDebt,
                    onOpenInvoice = onOpenInvoice,
                    onOpenReceipt = onOpenReceipt,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        composable(
            route = LEDGERS_STATEMENT_ROUTE,
            arguments = listOf(
                navArgument("partyId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val partyId = backStackEntry.arguments?.getString("partyId")
            if (partyId != null) {
                val documentViewModel: StatementDocumentViewModel = viewModel(
                    key = "ledger-statement-" + companyId + "-" + partyId,
                    factory = ledgerRepository.statementDocumentViewModelFactory(
                        companySettingsRepository = companySettingsRepository,
                        companyId = companyId,
                    ),
                )
                LaunchedEffect(partyId) { documentViewModel.load(partyId) }
                StatementDocumentScreen(
                    viewModel = documentViewModel,
                    onBack = {
                        if (!navController.popBackStack()) {
                            onBackToList?.invoke()
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
