package com.shoppi.feature.daybook

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.shoppi.data.daybook.DaybookRepository
import com.shoppi.data.settings.CompanySettingsRepository
import com.shoppi.feature.daybook.document.DaybookDocumentViewModel
import com.shoppi.feature.daybook.document.daybookPdfFileName
import com.shoppi.feature.daybook.list.DaybookListScreen
import com.shoppi.feature.daybook.list.DaybookListViewModel
import com.shoppi.feature.daybook.list.DaybookPreviewSheet
import com.shoppi.model.daybook.DaybookQuery
import com.shoppi.designsystem.theme.rememberShoppiNavTransitions

private const val DAYBOOK_LIST_ROUTE = "list"

/**
 * Graph receiver helper (M15 Task 7): the list ViewModel factory
 * capturing the session company resolved by the shell host,
 * mirroring the inline `viewModelFactory { initializer { ... } }`
 * construction in LedgersNavHost. The feature module cannot
 * depend on :app's AppGraph, so the host receives the graph's
 * repositories directly (ledgers precedent).
 */
private fun DaybookRepository.daybookListViewModelFactory(
    companyId: String,
): ViewModelProvider.Factory = viewModelFactory {
    initializer {
        DaybookListViewModel(
            repository = this@daybookListViewModelFactory,
            companyId = companyId,
            savedStateHandle = createSavedStateHandle(),
        )
    }
}

/**
 * Graph receiver helper (M15 Task 10): the preview ViewModel
 * factory, same ledgers inline-factory precedent. The
 * [CompanySettingsRepository] read feeds the document letterhead.
 */
private fun CompanySettingsRepository.daybookDocumentViewModelFactory(
    companyId: String,
): ViewModelProvider.Factory = viewModelFactory {
    initializer { DaybookDocumentViewModel(this@daybookDocumentViewModelFactory, companyId) }
}

/**
 * Daybook feature nav host (M15 spec Dv9; Task 10 adds the PDF
 * preview): one `list` route, with the preview sheet hosted over
 * it. Row taps thread to the shell callbacks
 * ([onOpenInvoice]/[onOpenReceipt]) — features never depend on
 * each other. The list and preview ViewModels are created here
 * for the host lifetime, mirroring LedgersNavHost.
 *
 * Export PDF flow (controller ruling; hardened in fix round 1):
 * tapping the list's PDF button captures `listViewModel.query`
 * SYNCHRONOUSLY (before any suspension, so a filter change
 * mid-fetch can never pair stale entries with new bounds), then
 * calls `previewViewModel.loadFromEntries` with the bounds from
 * that capture (passed as-is, `null` = unbounded) and a fetch
 * lambda that queries the repository with the same captured
 * query. The fetch runs inside the preview VM's guarded try: a
 * fetch failure publishes the sheet's load-error state (with a
 * Retry that re-runs the fetch) instead of crashing before the
 * sheet opens. The save file name is recorded from the capture
 * and the sheet opens immediately. Sheet open + file-name state
 * survive rotation (and process death, via the recovery effect
 * below) through `rememberSaveable` (M13 pending-save pattern).
 * The recovery effect — keyed on `(previewOpen, previewViewModel)`
 * so it also re-runs when a recreated VM instance replaces the
 * old one — only fires when the sheet is open with no document,
 * no load in flight and no error (a restored sheet whose
 * ViewModel was recreated), never on the normal tap path (load
 * starts, setting `loading`, before the sheet opens).
 */
@Composable
fun DaybookNavHost(
    companyId: String,
    daybookRepository: DaybookRepository,
    companySettingsRepository: CompanySettingsRepository,
    onOpenInvoice: (String) -> Unit,
    onOpenReceipt: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val navController = rememberNavController()

    val listViewModel: DaybookListViewModel = viewModel(
        key = "daybook-list-" + companyId,
        factory = daybookRepository.daybookListViewModelFactory(companyId),
    )
    val previewViewModel: DaybookDocumentViewModel = viewModel(
        key = "daybook-document-" + companyId,
        factory = companySettingsRepository.daybookDocumentViewModelFactory(companyId),
    )

    var previewOpen by rememberSaveable { mutableStateOf(false) }
    var previewFileName by rememberSaveable { mutableStateOf("") }
    val previewState by previewViewModel.uiState.collectAsStateWithLifecycle()

    // Starts a guarded preview load for [capturedQuery]: bounds and
    // the repository fetch both come from the same synchronous
    // capture, so entries and period can never desync (fix round 1).
    fun loadPreview(capturedQuery: DaybookQuery) {
        previewFileName = daybookPdfFileName(capturedQuery.fromIso, capturedQuery.toIso)
        previewViewModel.loadFromEntries(
            fetchEntries = { daybookRepository.previewEntries(companyId, capturedQuery) },
            fromIso = capturedQuery.fromIso,
            toIso = capturedQuery.toIso,
        )
    }

    // Process-death recovery: sheet restored open but the preview
    // ViewModel was recreated idle (no document, not loading, no
    // error). Re-snapshot from the list VM's current query through
    // the same guarded fetch path so the sheet reloads (or shows
    // its load-error state) instead of sitting on loading.
    LaunchedEffect(previewOpen, previewViewModel) {
        if (previewOpen &&
            previewState.document == null &&
            previewState.plan == null &&
            !previewState.loading &&
            previewState.loadError == null
        ) {
            loadPreview(listViewModel.query.value)
        }
    }

    val transitions = rememberShoppiNavTransitions<NavBackStackEntry>()
    NavHost(
        navController = navController,
        startDestination = DAYBOOK_LIST_ROUTE,
        modifier = modifier.fillMaxSize(),
        enterTransition = transitions.enterTransition,
        exitTransition = transitions.exitTransition,
        popEnterTransition = transitions.popEnterTransition,
        popExitTransition = transitions.popExitTransition,
    ) {
        composable(DAYBOOK_LIST_ROUTE) {
            DaybookListScreen(
                viewModel = listViewModel,
                onOpenInvoice = onOpenInvoice,
                onOpenReceipt = onOpenReceipt,
                modifier = Modifier.fillMaxSize(),
                onExportPdf = {
                    // Synchronous capture before any suspension
                    // (fix round 1): the guarded fetch and the
                    // bounds both derive from this snapshot.
                    val capturedQuery = listViewModel.query.value
                    loadPreview(capturedQuery)
                    previewOpen = true
                },
            )
        }
    }

    if (previewOpen) {
        DaybookPreviewSheet(
            viewModel = previewViewModel,
            pdfFileName = previewFileName,
            onDismiss = { previewOpen = false },
        )
    }
}
