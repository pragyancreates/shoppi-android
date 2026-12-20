package com.shoppi.feature.catalog

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.feature.catalog.csv.CATALOG_CSV_BOM
import com.shoppi.feature.catalog.csv.CATALOG_CSV_EXPORT_PREFIX
import com.shoppi.feature.catalog.csv.CatalogCsvImportSheet
import com.shoppi.feature.catalog.csv.buildCatalogCsvText
import com.shoppi.model.catalog.CsvEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiChip
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiPaginationFooter
import com.shoppi.designsystem.components.ShoppiPaginationState
import com.shoppi.designsystem.components.ShoppiSearchField
import com.shoppi.designsystem.components.ShoppiSkeleton
import com.shoppi.designsystem.theme.LocalShoppiReducedMotion
import com.shoppi.designsystem.theme.ShoppiMotion
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.catalog.CatalogSort
import com.shoppi.model.catalog.CatalogSortKey
import com.shoppi.model.catalog.StockBadge
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.LaunchedEffect
import com.shoppi.data.catalog.ItemResult
import com.shoppi.designsystem.components.ShoppiCheckbox
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.feature.catalog.bulk.BulkActionBar
import com.shoppi.feature.catalog.bulk.BulkCategoryDialog
import com.shoppi.feature.catalog.bulk.BulkStatusDialog
import com.shoppi.feature.catalog.bulk.BulkSupplierDialog
import com.shoppi.feature.catalog.detail.ItemDetailPane
import com.shoppi.feature.catalog.print.printBarcodeLabels
import com.shoppi.scanner.BarcodeDetector
import com.shoppi.scanner.CameraAccessProvider
import com.shoppi.scanner.SingleShotScannerSheet

// Matches the shell/DS medium breakpoint (ShoppiShell.kt, Dialogs.kt).
private val CatalogMediumBreakpoint = 600.dp

private enum class BulkDialogKind { CATEGORY, SUPPLIER, STATUS }
private val CatalogMinRowHeight = ShoppiSpacing.extraLarge * 2

/**
 * Stateful catalog route: hoisted state down, callbacks up, no nav
 * types in the ViewModel (settings precedent). Row taps report via
 * [onOpenItem]; the ViewModel also records the tapped id in
 * [CatalogUiState.detailItemId] for the Task 9 detail surface.
 *
 * Task 12 shell wiring: the internal detail state is canonical, so
 * the production shell passes a no-op [onOpenItem] (navigating on it
 * would double-open detail beside the internal pane). [onEditItem]
 * opens the item form in edit mode at the shell host; [onPrintLabel]
 * left null (the default) runs the production LabelPrintAdapter
 * path below. [initialItemId] is the shoppi://stock-catalog?item=
 * deep-link seed (opened through the same ItemClicked event as a
 * row tap); [searchFocusRequest] is a monotonic counter the shell
 * bumps for focusSearch requests, moving focus into the catalog
 * search field. [barcodeDetector]/[cameraAccessProvider] are the
 * M17 scanner test seams (null = production ML Kit + real
 * permission provider), threaded to the search-field scan sheet.
 */
@Composable
fun CatalogRoute(
    viewModel: CatalogViewModel,
    onNewItem: () -> Unit,
    onOpenItem: (String) -> Unit,
    modifier: Modifier = Modifier,
    onPrintLabel: ((List<StockItemEntity>) -> Unit)? = null,
    onEditItem: (String) -> Unit = {},
    initialItemId: String? = null,
    searchFocusRequest: Int = 0,
    barcodeDetector: BarcodeDetector? = null,
    cameraAccessProvider: CameraAccessProvider? = null,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val pagingItems = viewModel.items.collectAsLazyPagingItems()
    // Deep-link item seed + shell scan-focus request (Task 12): both
    // are one-shot intents keyed by their values, consumed here where
    // the ViewModel and the search field focus are reachable.
    val searchFocusRequester = remember { FocusRequester() }
    LaunchedEffect(initialItemId) {
        initialItemId?.let { viewModel.onEvent(CatalogEvent.ItemClicked(it)) }
    }
    LaunchedEffect(searchFocusRequest) {
        if (searchFocusRequest > 0) {
            try {
                searchFocusRequester.requestFocus()
            } catch (e: IllegalStateException) {
                // Search field not attached yet (catalog still
                // composing): the focus request is best-effort.
            }
        }
    }
    // CSV actions (Task 10): export writes the visible-row snapshot
    // via SAF CreateDocument (BOM prepended at write time); import
    // opens the wizard sheet. Web gates: Export always (disabled at
    // zero visible rows), Import behind create_item.
    val snackbarHostState = remember { SnackbarHostState() }
    val csvContext = LocalContext.current
    val csvScope = rememberCoroutineScope()
    // Production label printing (Task 11): a caller-supplied onPrintLabel
    // keeps its handler (device tests capture it); the default (null)
    // prints for real through the Android Print Framework. Detail sends
    // one item (barcode-present gate in the detail UI); bulk sends the
    // selection, each encoding barcode ?: sku. Unprintable legacy
    // values fail fast in the adapter and surface here, not as a crash.
    val effectiveOnPrintLabel: (List<StockItemEntity>) -> Unit = onPrintLabel ?: { items ->
        try {
            printBarcodeLabels(csvContext, items)
        } catch (e: IllegalArgumentException) {
            csvScope.launch {
                snackbarHostState.showSnackbar(
                    "Barcode labels could not be printed. Check that barcode and SKU use printable ASCII characters.",
                )
            }
        } catch (e: IllegalStateException) {
            // No PrintManager on this device (fix round 1 Minor 3):
            // surface it on the same snackbar channel as other failures
            // instead of silently doing nothing when Print Labels is tapped.
            csvScope.launch {
                snackbarHostState.showSnackbar("Printing is not available on this device.")
            }
        }
    }
    var importOpen by remember { mutableStateOf(false) }
    // Fix round 1: saveable so activity recreation between the
    // CreateDocument launch and its result cannot lose the text
    // (a plain remember would write a BOM-only file).
    var pendingExportText by rememberSaveable { mutableStateOf("") }
    val createDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri != null) {
            val text = pendingExportText
            csvScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val stream = csvContext.contentResolver.openOutputStream(uri)
                            ?: throw java.io.IOException("No output stream for export URI")
                        stream.use { out ->
                            out.write((CATALOG_CSV_BOM + text).toByteArray(Charsets.UTF_8))
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    snackbarHostState.showSnackbar("Export failed. Please try again.")
                }
            }
        }
    }
    fun startCsvExport() {
        csvScope.launch {
            try {
                val items = viewModel.exportSnapshotRows()
                if (items.isEmpty()) return@launch
                pendingExportText = buildCatalogCsvText(
                    items,
                    state.categories.associate { it.id to it.name },
                    state.suppliers.associate { it.id to it.name },
                )
                createDocument.launch(
                    CsvEngine.exportFileName(CATALOG_CSV_EXPORT_PREFIX, LocalDate.now()),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                snackbarHostState.showSnackbar("Export failed. Please try again.")
            }
        }
    }
    // Scaffold-level snackbar host (Task 8 lesson, Task 9 binding):
    // archive-Undo and bulk toasts are shown from this scope, which
    // outlives the detail pane / bulk bar that triggered them. The
    // effects collector lives here for the same reason.
    // (snackbarHostState itself is declared above the CSV block so
    // the export launcher/export actions can surface failures.)
    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is CatalogEffect.ArchiveCompleted -> {
                    val result = snackbarHostState.showSnackbar(
                        message = effect.itemName + " archived",
                        actionLabel = "Undo",
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        val restore = viewModel.restoreItem(effect.itemId)
                        if (restore is ItemResult.Failure) {
                            snackbarHostState.showSnackbar(restore.message)
                        }
                    }
                }
                is CatalogEffect.BulkCompleted -> {
                    snackbarHostState.showSnackbar(effect.message)
                }
                is CatalogEffect.StockAdjusted -> {
                    snackbarHostState.showSnackbar(
                        "Stock adjusted for " + effect.itemName + ".",
                    )
                }
                is CatalogEffect.ScanNoMatch -> {
                    snackbarHostState.showSnackbar(
                        "No item found for code \"" + effect.code + "\".",
                    )
                }
            }
        }
    }
    Box(modifier = modifier.fillMaxSize()) {
        CatalogScreen(
            state = state,
            pagingItems = pagingItems,
            onEvent = viewModel::onEvent,
            onNewItem = {
                viewModel.onEvent(CatalogEvent.NewItemRequested)
                onNewItem()
            },
            onOpenItem = { itemId ->
                viewModel.onEvent(CatalogEvent.ItemClicked(itemId))
                onOpenItem(itemId)
            },
            onPrintLabel = effectiveOnPrintLabel,
            onEditItem = onEditItem,
            onExportCsv = { startCsvExport() },
            exportEnabled = (state.visibleCount ?: 0) > 0,
            onImportCsv = { importOpen = true },
            searchFocusRequester = searchFocusRequester,
            barcodeDetector = barcodeDetector,
            cameraAccessProvider = cameraAccessProvider,
            modifier = Modifier.fillMaxSize(),
        )
        if (importOpen) {
            CatalogCsvImportSheet(
                knownCategories = state.categories.map { it.name },
                suppliers = state.suppliers,
                existingSkus = { viewModel.importKnownSkus() },
                onImport = { rows -> viewModel.performCsvImport(rows) },
                onDismiss = {
                    importOpen = false
                    viewModel.refresh()
                },
            )
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
                .padding(ShoppiSpacing.medium),
        ) { data ->
            ShoppiSnackbar(
                text = data.visuals.message,
                actionLabel = data.visuals.actionLabel,
                onAction = { data.performAction() },
            )
        }
    }
}


/**
 * Catalog list screen (M8 Task 7). Copy mirrors web
 * (app.catalog.tsx, CatalogFilters.tsx, CatalogTable.tsx,
 * StatusBadge.tsx); layout is native/native-DS: phone cards below
 * 600dp with a bottom-sheet filter surface and a New Item FAB,
 * tablet table at/above 600dp with inline filters and a header
 * New Item button. Selection checkboxes arrive in Task 9.
 *
 * Motion uses only ShoppiMotion tokens: animateItem placement on
 * list updates, skeleton-to-content crossfade, parsed-chip size
 * animation, all collapsing to instant when the system animator
 * scale is off (LocalShoppiReducedMotion, DS-provided).
 *
 * Task 12: this screen is public (instead of internal) so the :app
 * Roborazzi screenshot host can render it with fake state, the
 * SettingsScreen precedent. The phone list->detail container
 * transform is a SharedTransitionLayout shared element keyed
 * "catalogItemName-<id>" (the T7 testTag anchor of the same name):
 * the phone row name and the phone detail name share it. Tablet
 * panes coexist on screen, so they deliberately carry no shared
 * element (two simultaneously-visible elements cannot pair).
 */
@Composable
fun CatalogScreen(
    state: CatalogUiState,
    pagingItems: LazyPagingItems<CatalogRowUi>,
    onEvent: (CatalogEvent) -> Unit,
    onNewItem: () -> Unit,
    onOpenItem: (String) -> Unit,
    onPrintLabel: (List<StockItemEntity>) -> Unit = {},
    onEditItem: (String) -> Unit = {},
    onExportCsv: () -> Unit = {},
    exportEnabled: Boolean = true,
    onImportCsv: () -> Unit = {},
    searchFocusRequester: FocusRequester? = null,
    barcodeDetector: BarcodeDetector? = null,
    cameraAccessProvider: CameraAccessProvider? = null,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalShoppiReducedMotion.current
    var filtersSheetOpen by remember { mutableStateOf(false) }
    var scanSheetOpen by remember { mutableStateOf(false) }
    // Hoisted so phone list scroll survives the list unmounting
    // while detail is open (Task 12 shared-element pairing).
    val phoneListState = rememberLazyListState()

    SharedTransitionLayout(modifier = modifier.fillMaxSize()) {
        val sharedTransitionScope = this
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isTablet = maxWidth >= CatalogMediumBreakpoint
        val screenPadding = if (isTablet) {
            ShoppiSpacing.screenHorizontalTablet
        } else {
            ShoppiSpacing.screenHorizontalPhone
        }

        // Phone detail is an internal destination: system back closes
        // it instead of leaving the catalog destination.
        if (!isTablet && state.detailItemId != null) {
            BackHandler { onEvent(CatalogEvent.DetailClosed) }
        }
        var bulkDialog by remember { mutableStateOf<BulkDialogKind?>(null) }
        // Web parity (controller ruling, fix round 1): select-all scope
        // is the current page slice - the first CATALOG_PAGE_SIZE loaded
        // rows (CatalogTable PER_PAGE=20) - NOT every appended row, so a
        // destructive bulk action stays bounded to one page.
        val pageItemIds = (0 until pagingItems.itemCount)
            .mapNotNull { pagingItems[it]?.item?.id }
            .take(CATALOG_PAGE_SIZE)
        val allPageSelected = pageItemIds.isNotEmpty() &&
            pageItemIds.all { state.selectedItemIds.contains(it) }
        // Minor 1 (fix round 1): on phone the detail overlay covers the
        // list, so the bar must not draw over the open detail pane.
        val bulkBarVisible = state.canEditItem && state.selectedItemIds.isNotEmpty() &&
            (isTablet || state.detailItemId == null)

        // Task 12 adoption: the SharedTransitionLayout wrapped
        // around this screen pairs the phone row name with the phone
        // detail name under one shared element (keyed by the T7
        // catalogItemName-<id> testTag anchor). Pairing requires the
        // list to leave composition while detail is settled (the
        // NavHost pattern - two settled-visible elements with one
        // key loop layout), so CatalogContent below is wrapped in an
        // AnimatedVisibility that unmounts the list on phone while
        // detail is open and re-enters on close. Tablet panes
        // coexist, so the list never unmounts there.
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = screenPadding),
        ) {
        Column(
            modifier = Modifier.weight(1.4f).fillMaxHeight(),
        ) {
            Row(modifier = Modifier.padding(top = ShoppiSpacing.medium)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Product Catalog",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.testTag("catalogTitle"),
                    )
                    state.headerCountsText()?.let { counts ->
                        Text(
                            text = counts,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("catalogCountsText"),
                        )
                    }
                }
                if (isTablet) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ShoppiOutlinedButton(
                            text = "Export CSV",
                            onClick = onExportCsv,
                            enabled = exportEnabled,
                            leadingIcon = ShoppiIcons.Download,
                            modifier = Modifier.testTag("csvExportButton"),
                        )
                        if (state.canCreateItem) {
                            ShoppiOutlinedButton(
                                text = "Import",
                                onClick = onImportCsv,
                                leadingIcon = ShoppiIcons.UploadFile,
                                modifier = Modifier.testTag("csvImportButton"),
                            )
                        }
                        if (state.canCreateItem) {
                            ShoppiButton(
                                text = "New Item",
                                onClick = onNewItem,
                                leadingIcon = ShoppiIcons.Add,
                                modifier = Modifier.testTag("newItemButton"),
                            )
                        }
                    }
                }
            }

            if (!isTablet) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    modifier = Modifier.padding(top = ShoppiSpacing.small),
                ) {
                    ShoppiOutlinedButton(
                        text = "Export CSV",
                        onClick = onExportCsv,
                        enabled = exportEnabled,
                        leadingIcon = ShoppiIcons.Download,
                        modifier = Modifier.testTag("csvExportButton"),
                    )
                    if (state.canCreateItem) {
                        ShoppiOutlinedButton(
                            text = "Import",
                            onClick = onImportCsv,
                            leadingIcon = ShoppiIcons.UploadFile,
                            modifier = Modifier.testTag("csvImportButton"),
                        )
                    }
                }
            }

            ShoppiSearchField(
                value = state.rawSearch,
                onValueChange = { text -> onEvent(CatalogEvent.SearchChanged(text)) },
                placeholder = "Search item, model, brand…",
                trailingIcon = {
                    ShoppiIconButton(
                        icon = ShoppiIcons.QrCodeScanner,
                        contentDescription = "Scan barcode",
                        onClick = { scanSheetOpen = true },
                        modifier = Modifier.testTag("catalogScanButton"),
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium)
                    .testTag("catalogSearchField")
                    .let { base ->
                        if (searchFocusRequester != null) {
                            base.focusRequester(searchFocusRequester)
                        } else {
                            base
                        }
                    },
            )

            CatalogParsedChips(state = state, onEvent = onEvent, reducedMotion = reducedMotion)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                modifier = Modifier.padding(top = ShoppiSpacing.medium),
            ) {
                ShoppiChip(
                    label = "Needs details",
                    selected = state.filters.needsDetailsOnly,
                    onClick = { onEvent(CatalogEvent.NeedsDetailsToggled) },
                    modifier = Modifier.testTag("needsDetailsChip"),
                )
                Text(
                    text = "Items with a missing key field or a pending review",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (!isTablet) {
                    CatalogFiltersButton(state = state, onClick = { filtersSheetOpen = true })
                }
            }

            if (isTablet) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.medium),
                ) {
                    CategoryDropdown(state = state, onEvent = onEvent, modifier = Modifier.weight(1f))
                    BrandDropdown(state = state, onEvent = onEvent, modifier = Modifier.weight(1f))
                    SupplierDropdown(state = state, onEvent = onEvent, modifier = Modifier.weight(1f))
                    StatusDropdown(state = state, onEvent = onEvent, modifier = Modifier.weight(1f))
                    CatalogClearFiltersButton(state = state, onEvent = onEvent)
                }
            }

            if (!isTablet) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    modifier = Modifier.padding(top = ShoppiSpacing.medium),
                ) {
                    Text(text = "Sort:", style = MaterialTheme.typography.labelMedium)
                    CatalogSortChip(
                        label = "Name",
                        key = CatalogSortKey.NAME,
                        state = state,
                        onEvent = onEvent,
                        modifier = Modifier.testTag("sortChipName"),
                    )
                    CatalogSortChip(
                        label = "Stock",
                        key = CatalogSortKey.CURRENT_STOCK,
                        state = state,
                        onEvent = onEvent,
                        modifier = Modifier.testTag("sortChipStock"),
                    )
                    CatalogSortChip(
                        label = "Price",
                        key = CatalogSortKey.SELLING_PRICE,
                        state = state,
                        onEvent = onEvent,
                        modifier = Modifier.testTag("sortChipPrice"),
                    )
                }
            }

            if (!isTablet && state.canEditItem) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    modifier = Modifier.padding(top = ShoppiSpacing.medium),
                ) {
                    ShoppiCheckbox(
                        checked = allPageSelected,
                        onCheckedChange = { onEvent(CatalogEvent.SelectAllOnPage(pageItemIds)) },
                        modifier = Modifier.testTag("selectAllCheckbox"),
                        contentDescription = "Select all on this page",
                    )
                    Text(text = "Select all", style = MaterialTheme.typography.labelMedium)
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium),
            ) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = isTablet || state.detailItemId == null,
                    enter = fadeIn(tween(ShoppiMotion.durationMillis(ShoppiMotion.mediumMillis, reducedMotion), easing = ShoppiMotion.emphasizedEasing)),
                    exit = fadeOut(tween(ShoppiMotion.durationMillis(ShoppiMotion.fastMillis, reducedMotion), easing = ShoppiMotion.emphasizedEasing)),
                ) {
                    val listVisibilityScope = this
                    CatalogContent(
                        state = state,
                        pagingItems = pagingItems,
                        isTablet = isTablet,
                        onEvent = onEvent,
                        onNewItem = onNewItem,
                        onOpenItem = onOpenItem,
                        reducedMotion = reducedMotion,
                        onSelectAllPage = { onEvent(CatalogEvent.SelectAllOnPage(pageItemIds)) },
                        allPageSelected = allPageSelected,
                        sharedTransitionScope = sharedTransitionScope,
                        listVisibilityScope = listVisibilityScope,
                        phoneListState = phoneListState,
                    )
                }
            }
        }


        // Tablet second pane. C8: hidden panes are removed from
        // composition entirely — an invisible weighted AnimatedVisibility
        // still steals Row width, so on phone (and whenever detail is
        // hidden) the list is the only weighted child and takes full
        // width. Consequently the enter fade settles the opening; there
        // is no exit fade because closing unmounts the pane immediately.
        if (isTablet && state.detailItemId != null) {
            AnimatedVisibility(
                visible = true,
                enter = fadeIn(tween(ShoppiMotion.durationMillis(ShoppiMotion.mediumMillis, reducedMotion), easing = ShoppiMotion.emphasizedEasing)),
                exit = fadeOut(tween(ShoppiMotion.durationMillis(ShoppiMotion.fastMillis, reducedMotion), easing = ShoppiMotion.emphasizedEasing)),
                modifier = Modifier.weight(1f).fillMaxHeight()
                    .padding(start = ShoppiSpacing.medium, top = ShoppiSpacing.medium),
            ) {
                Box(modifier = Modifier.testTag("itemDetailPane")) {
                    CatalogDetailPaneContent(
                        state = state,
                        onEvent = onEvent,
                        onEditItem = onEditItem,
                        onPrintLabel = onPrintLabel,
                    )
                }
            }
        }
        }

        // Phone full-screen detail (container-settle fallback, see
        // the motion note above the Row).
        AnimatedVisibility(
            visible = !isTablet && state.detailItemId != null,
            enter = fadeIn(tween(ShoppiMotion.durationMillis(ShoppiMotion.mediumMillis, reducedMotion), easing = ShoppiMotion.emphasizedEasing)) +
                slideInVertically(tween(ShoppiMotion.durationMillis(ShoppiMotion.mediumMillis, reducedMotion), easing = ShoppiMotion.emphasizedEasing)) { it / 8 },
            exit = fadeOut(tween(ShoppiMotion.durationMillis(ShoppiMotion.fastMillis, reducedMotion), easing = ShoppiMotion.emphasizedEasing)) +
                slideOutVertically(tween(ShoppiMotion.durationMillis(ShoppiMotion.fastMillis, reducedMotion), easing = ShoppiMotion.emphasizedEasing)) { it / 8 },
            modifier = Modifier.align(Alignment.TopStart),
        ) {
            val detailVisibilityScope = this
            val detailSharedContentState = sharedTransitionScope.rememberSharedContentState(
                "catalogItemName-" + state.detailItemId,
            )
            val detailSharedNameModifier = with(sharedTransitionScope) {
                Modifier.sharedElement(
                    detailSharedContentState,
                    animatedVisibilityScope = detailVisibilityScope,
                )
            }
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(
                    modifier = Modifier.fillMaxSize()
                        .padding(horizontal = screenPadding, vertical = ShoppiSpacing.medium),
                ) {
                    CatalogDetailPaneContent(
                        state = state,
                        onEvent = onEvent,
                        onEditItem = onEditItem,
                        onPrintLabel = onPrintLabel,
                        detailNameModifier = detailSharedNameModifier,
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = bulkBarVisible,
            enter = slideInVertically(tween(ShoppiMotion.durationMillis(ShoppiMotion.mediumMillis, reducedMotion), easing = ShoppiMotion.emphasizedEasing)) { it } +
                fadeIn(tween(ShoppiMotion.durationMillis(ShoppiMotion.fastMillis, reducedMotion), easing = ShoppiMotion.emphasizedEasing)),
            exit = slideOutVertically(tween(ShoppiMotion.durationMillis(ShoppiMotion.fastMillis, reducedMotion), easing = ShoppiMotion.emphasizedEasing)) { it } +
                fadeOut(tween(ShoppiMotion.durationMillis(ShoppiMotion.fastMillis, reducedMotion), easing = ShoppiMotion.emphasizedEasing)),
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .padding(horizontal = screenPadding, vertical = ShoppiSpacing.medium),
        ) {
            BulkActionBar(
                selectedCount = state.selectedItemIds.size,
                busy = state.bulkBusy,
                onCategory = { bulkDialog = BulkDialogKind.CATEGORY },
                onSupplier = { bulkDialog = BulkDialogKind.SUPPLIER },
                onStatus = { bulkDialog = BulkDialogKind.STATUS },
                onPrintLabels = {
                    val entities = (0 until pagingItems.itemCount)
                        .mapNotNull { pagingItems[it] }
                        .filter { state.selectedItemIds.contains(it.item.id) }
                        .map { it.item }
                    onPrintLabel(entities)
                },
                onDeselectAll = { onEvent(CatalogEvent.SelectionCleared) },
            )
        }

        if (!isTablet && state.canCreateItem && state.selectedItemIds.isEmpty()) {
            FloatingActionButton(
                onClick = onNewItem,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(ShoppiSpacing.large)
                    .testTag("newItemFab"),
            ) {
                Icon(imageVector = ShoppiIcons.Add, contentDescription = "New Item")
            }
        }

        if (filtersSheetOpen) {
            CatalogFiltersSheet(
                state = state,
                onEvent = onEvent,
                onDismiss = { filtersSheetOpen = false },
            )
        }

        if (bulkDialog == BulkDialogKind.CATEGORY) {
            BulkCategoryDialog(
                categories = state.categories,
                onSelect = { category ->
                    bulkDialog = null
                    onEvent(CatalogEvent.BulkCategorySelected(category.id))
                },
                onDismiss = { bulkDialog = null },
                modifier = Modifier.testTag("bulkCategoryDialog"),
            )
        }
        if (bulkDialog == BulkDialogKind.SUPPLIER) {
            BulkSupplierDialog(
                suppliers = state.suppliers,
                onSelect = { supplierId ->
                    bulkDialog = null
                    onEvent(CatalogEvent.BulkSupplierSelected(supplierId))
                },
                onDismiss = { bulkDialog = null },
                modifier = Modifier.testTag("bulkSupplierDialog"),
            )
        }
        if (bulkDialog == BulkDialogKind.STATUS) {
            BulkStatusDialog(
                onSelect = { status ->
                    bulkDialog = null
                    onEvent(CatalogEvent.BulkStatusSelected(status))
                },
                onDismiss = { bulkDialog = null },
                modifier = Modifier.testTag("bulkStatusDialog"),
            )
        }

        if (scanSheetOpen) {
            SingleShotScannerSheet(
                onCode = { code ->
                    scanSheetOpen = false
                    onEvent(CatalogEvent.ScannedCode(code))
                },
                onDismiss = { scanSheetOpen = false },
                detector = barcodeDetector,
                cameraAccessProvider = cameraAccessProvider,
            )
        }

        if (state.scanCandidates.isNotEmpty()) {
            ScanCandidatesSheet(
                candidates = state.scanCandidates,
                onPick = { itemId -> onEvent(CatalogEvent.ScanCandidatePicked(itemId)) },
                onDismiss = { onEvent(CatalogEvent.ScanCandidatesDismissed) },
            )
        }
        }
    }
}

/**
 * Scan exact-resolution candidates (M17 spec 5.1): rows mirror the
 * PO picker candidate rows (name, sku with optional model suffix
 * as a mono subline). Pick opens the item detail through the VM;
 * scrim/back dismissal clears the candidates without opening.
 */
@Composable
private fun ScanCandidatesSheet(
    candidates: List<StockItemEntity>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ShoppiAdaptiveSheet(onDismiss = onDismiss) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            modifier = Modifier.verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = "Multiple items match this code \u2014 pick one:",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            candidates.forEach { item ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(item.id) }
                        .padding(
                            horizontal = ShoppiSpacing.small,
                            vertical = ShoppiSpacing.medium,
                        )
                        .testTag("scanCandidate-" + item.id),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = item.sku +
                                (item.modelNo?.takeIf { it.isNotBlank() }
                                    ?.let { " \u00b7 $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}


@Composable
private fun CatalogDetailPaneContent(
    state: CatalogUiState,
    onEvent: (CatalogEvent) -> Unit,
    onEditItem: (String) -> Unit,
    onPrintLabel: (List<StockItemEntity>) -> Unit,
    detailNameModifier: Modifier = Modifier,
) {
    val detailItem = state.detailItem
    val categoryName = state.categories.firstOrNull { it.id == detailItem?.categoryId }?.name
        ?: "Uncategorized"
    val supplierName = detailItem?.supplierId?.let { id ->
        state.suppliers.firstOrNull { it.id == id }?.name
    }
    ItemDetailPane(
        item = detailItem,
        categoryName = categoryName,
        supplierName = supplierName,
        movements = state.detailMovements,
        canEdit = state.canEditItem,
        needsDetails = state.detailNeedsDetails,
        isCustom = state.detailIsCustom,
        isCustomArchived = state.detailIsCustomArchived,
        detailError = state.detailError,
        adjustSheetOpen = state.adjustSheetOpen,
        adjustFieldErrors = state.adjustFieldErrors,
        adjustError = state.adjustError,
        adjustBusy = state.adjustBusy,
        onClose = { onEvent(CatalogEvent.DetailClosed) },
        onEdit = onEditItem,
        onArchiveConfirmed = { onEvent(CatalogEvent.DetailArchiveConfirmed) },
        onBarcodeSave = { onEvent(CatalogEvent.DetailBarcodeSave(it)) },
        onAdjustRequested = { onEvent(CatalogEvent.DetailAdjustStockRequested) },
        onAdjustSave = { text, note -> onEvent(CatalogEvent.DetailAdjustStockSave(text, note)) },
        onAdjustDismiss = { onEvent(CatalogEvent.DetailAdjustStockDismissed) },
        onPrintLabel = onPrintLabel,
        nameModifier = detailNameModifier,
    )
}

@Composable
private fun CatalogFiltersButton(state: CatalogUiState, onClick: () -> Unit) {
    Box {
        ShoppiOutlinedButton(
            text = "Filters",
            onClick = onClick,
            modifier = Modifier.testTag("catalogFiltersButton"),
        )
        if (state.activeFilterCount > 0) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = ShoppiSpacing.extraSmall, y = -ShoppiSpacing.extraSmall),
            ) {
                Text(
                    text = state.activeFilterCount.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(
                        horizontal = ShoppiSpacing.small,
                        vertical = ShoppiSpacing.extraSmall,
                    ),
                )
            }
        }
    }
}

@Composable
private fun CatalogSortChip(
    label: String,
    key: CatalogSortKey,
    state: CatalogUiState,
    onEvent: (CatalogEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = state.sort.key == key
    ShoppiChip(
        // Web mobile sort chips show direction (CatalogTable.tsx).
        label = if (active) {
            label + if (state.sort.ascending) " \u2191" else " \u2193"
        } else {
            label
        },
        selected = active,
        onClick = { onEvent(CatalogEvent.SortHeaderClicked(key)) },
        modifier = modifier,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CatalogParsedChips(
    state: CatalogUiState,
    onEvent: (CatalogEvent) -> Unit,
    reducedMotion: Boolean,
) {
    val emphasized = ShoppiMotion.emphasizedEasing
    AnimatedVisibility(
        visible = state.parsedChips.isNotEmpty(),
        enter = expandVertically(
            animationSpec = tween(
                ShoppiMotion.durationMillis(ShoppiMotion.mediumMillis, reducedMotion),
                easing = emphasized,
            ),
        ) + fadeIn(
            animationSpec = tween(
                ShoppiMotion.durationMillis(ShoppiMotion.fastMillis, reducedMotion),
                easing = emphasized,
            ),
        ),
        exit = shrinkVertically(
            animationSpec = tween(
                ShoppiMotion.durationMillis(ShoppiMotion.mediumMillis, reducedMotion),
                easing = emphasized,
            ),
        ) + fadeOut(
            animationSpec = tween(
                ShoppiMotion.durationMillis(ShoppiMotion.fastMillis, reducedMotion),
                easing = emphasized,
            ),
        ),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = ShoppiSpacing.small)
                .testTag("parsedChipsRow"),
        ) {
            Text(
                text = "Matching:",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = ShoppiSpacing.extraSmall),
            )
            state.parsedChips.forEach { chip ->
                CatalogParsedChip(chip = chip, onRemove = { onEvent(CatalogEvent.ChipRemoved(chip)) })
            }
        }
    }
}

@Composable
private fun CatalogParsedChip(chip: CatalogChip, onRemove: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("parsedChip-" + chip.facet.name),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = ShoppiSpacing.medium),
        ) {
            Text(text = chip.label, style = MaterialTheme.typography.labelMedium)
            // No size override: M3 IconButton enforces the 48dp
            // minimum touch target (fix round 1; was capped at 32dp).
            ShoppiIconButton(
                icon = ShoppiIcons.Close,
                contentDescription = "Remove " + chip.label + " filter",
                onClick = onRemove,
            )
        }
    }
}


@Composable
private fun CatalogContent(
    state: CatalogUiState,
    pagingItems: LazyPagingItems<CatalogRowUi>,
    isTablet: Boolean,
    onEvent: (CatalogEvent) -> Unit,
    onNewItem: () -> Unit,
    onOpenItem: (String) -> Unit,
    reducedMotion: Boolean,
    onSelectAllPage: () -> Unit,
    allPageSelected: Boolean,
    sharedTransitionScope: SharedTransitionScope,
    listVisibilityScope: AnimatedVisibilityScope,
    phoneListState: LazyListState,
) {
    when (state.access) {
        CatalogAccess.LOADING -> {
            ShoppiLoadingState(
                message = "Loading catalog…",
                modifier = Modifier.fillMaxWidth(),
            )
            return
        }

        CatalogAccess.RESTRICTED -> {
            ShoppiEmptyState(
                title = "Catalog unavailable",
                message = "Your role does not have access to the catalog.",
                icon = ShoppiIcons.Lock,
                modifier = Modifier.fillMaxWidth(),
            )
            return
        }

        CatalogAccess.READY -> Unit
    }

    val refresh = pagingItems.loadState.refresh
    // Counts derive from the same pipeline as paging; once they say
    // the visible set is empty, show the empty area even if the
    // presented page is still nominally refreshing (empty pages can
    // linger in Loading under PagingData.from in tests).
    val showSkeleton = refresh is LoadState.Loading && pagingItems.itemCount == 0 &&
        state.visibleCount != 0
    Crossfade(
        targetState = showSkeleton,
        animationSpec = tween(
            ShoppiMotion.durationMillis(ShoppiMotion.mediumMillis, reducedMotion),
            easing = ShoppiMotion.emphasizedEasing,
        ),
        label = "catalogContent",
        modifier = Modifier.fillMaxSize(),
    ) { loading ->
        if (loading) {
            CatalogSkeletonList()
        } else when {
            refresh is LoadState.Error -> {
                ShoppiErrorState(
                    title = "Failed to load catalog",
                    message = "We couldn't load your catalog. Please try again.",
                    onRetry = { pagingItems.retry() },
                    icon = ShoppiIcons.Error,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            pagingItems.itemCount == 0 -> {
                CatalogEmptyArea(state = state, onEvent = onEvent, onNewItem = onNewItem)
            }

            isTablet -> {
                CatalogTable(
                    pagingItems = pagingItems,
                    sort = state.sort,
                    onEvent = onEvent,
                    onOpenItem = onOpenItem,
                    reducedMotion = reducedMotion,
                    canEditItem = state.canEditItem,
                    selectedItemIds = state.selectedItemIds,
                    onToggleSelection = { id -> onEvent(CatalogEvent.SelectionToggled(id)) },
                    onSelectAllPage = onSelectAllPage,
                    allPageSelected = allPageSelected,
                )
            }

            else -> {
                CatalogPhoneList(
                    pagingItems = pagingItems,
                    onOpenItem = onOpenItem,
                    reducedMotion = reducedMotion,
                    canEditItem = state.canEditItem,
                    selectedItemIds = state.selectedItemIds,
                    onToggleSelection = { id -> onEvent(CatalogEvent.SelectionToggled(id)) },
                    sharedTransitionScope = sharedTransitionScope,
                    listVisibilityScope = listVisibilityScope,
                    phoneListState = phoneListState,
                )
            }
        }
    }
}

@Composable
private fun CatalogSkeletonList(modifier: Modifier = Modifier) {
    Column(
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        modifier = modifier.fillMaxWidth(),
    ) {
        repeat(4) {
            ShoppiSkeleton(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(ShoppiSpacing.extraLarge * 3),
            )
        }
    }
}

@Composable
private fun CatalogEmptyArea(
    state: CatalogUiState,
    onEvent: (CatalogEvent) -> Unit,
    onNewItem: () -> Unit,
) {
    // Counts still in flight: keep the skeleton rather than flashing
    // the wrong empty copy.
    if (state.totalItemCount == null && state.visibleCount == null) {
        CatalogSkeletonList()
        return
    }
    if ((state.totalItemCount ?: 0) > 0) {
        // Filtered-empty (web CatalogTable "No items in catalog").
        ShoppiEmptyState(
            title = "No items in catalog",
            message = "Try a different search or clear the filters.",
            icon = ShoppiIcons.Search,
            actionText = if (state.activeFilterCount > 0) "Clear Filters" else null,
            onAction = { onEvent(CatalogEvent.ClearAll) },
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        // Nothing at all (web "No items in your inventory yet").
        ShoppiEmptyState(
            title = "No items in your inventory yet",
            message = "Start building your catalog by adding your first product or item.",
            icon = ShoppiIcons.Inventory2,
            actionText = if (state.canCreateItem) "Add First Item" else null,
            onAction = onNewItem,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun LazyListScope.catalogAppendFooter(pagingItems: LazyPagingItems<CatalogRowUi>) {
    when (val append = pagingItems.loadState.append) {
        is LoadState.Loading -> {
            item(key = "catalogAppendLoading") {
                ShoppiPaginationFooter(state = ShoppiPaginationState.Loading)
            }
        }

        is LoadState.Error -> {
            item(key = "catalogAppendError") {
                ShoppiPaginationFooter(
                    state = ShoppiPaginationState.Error(append.error.message),
                    onRetry = { pagingItems.retry() },
                )
            }
        }

        is LoadState.NotLoading -> Unit
    }
}


@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun CatalogRowTags(row: CatalogRowUi, modifier: Modifier = Modifier) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
        modifier = modifier,
    ) {
        val brand = row.item.brand?.trim()
        if (!brand.isNullOrEmpty()) {
            ShoppiBadge(text = brand, tone = ShoppiBadgeTone.Neutral)
        }
        // Web: preset label medium foreground, "Unclassified" italic muted.
        Text(
            text = row.presetLabel,
            style = MaterialTheme.typography.labelMedium,
            color = if (row.item.presetKey == null) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            fontStyle = if (row.item.presetKey == null) FontStyle.Italic else FontStyle.Normal,
        )
        if (row.isCustom) {
            ShoppiBadge(
                text = if (row.isCustomArchived) "Custom (archived)" else "Custom",
                tone = if (row.isCustomArchived) ShoppiBadgeTone.Neutral else ShoppiBadgeTone.Info,
            )
        }
        if (row.needsDetails) {
            ShoppiBadge(text = "Needs details", tone = ShoppiBadgeTone.Warning)
        }
    }
}

/** Web StatusBadge labels (StatusBadge.tsx) over DS badge tones. */
@Composable
internal fun StockStatusPill(badge: StockBadge) {
    val (text, tone) = when (badge) {
        StockBadge.IN -> "In Stock" to ShoppiBadgeTone.Success
        StockBadge.LOW -> "Low Stock" to ShoppiBadgeTone.Warning
        StockBadge.OUT -> "Out of Stock" to ShoppiBadgeTone.Error
        StockBadge.NEGATIVE -> "Negative Stock" to ShoppiBadgeTone.Error
    }
    ShoppiBadge(text = text, tone = tone)
}

/** Web HSN cell: stored HSN, else legacy 8528 only for preset-less items. */
internal fun hsnDisplayText(item: StockItemEntity): String = item.hsnSac
    ?: if (item.presetKey != null || item.tallyGuid != null) "\u2014" else "8528"

internal fun modelDisplayText(item: StockItemEntity): String =
    item.modelNo?.trim()?.ifEmpty { null } ?: "No model number"


@Composable
private fun CatalogPhoneList(
    pagingItems: LazyPagingItems<CatalogRowUi>,
    onOpenItem: (String) -> Unit,
    reducedMotion: Boolean,
    canEditItem: Boolean,
    selectedItemIds: Set<String>,
    onToggleSelection: (String) -> Unit,
    sharedTransitionScope: SharedTransitionScope,
    listVisibilityScope: AnimatedVisibilityScope,
    phoneListState: LazyListState,
) {
    LazyColumn(
        state = phoneListState,
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        contentPadding = PaddingValues(vertical = ShoppiSpacing.medium),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(
            count = pagingItems.itemCount,
            key = pagingItems.itemKey { row -> row.item.id },
        ) { index ->
            val row = pagingItems[index]
            if (row == null) return@items
                CatalogPhoneCard(
                    row = row,
                    onOpenItem = onOpenItem,
                    canEditItem = canEditItem,
                    isSelected = selectedItemIds.contains(row.item.id),
                    onToggleSelection = onToggleSelection,
                    sharedTransitionScope = sharedTransitionScope,
                    listVisibilityScope = listVisibilityScope,
                    modifier = Modifier.animateItem(
                        fadeInSpec = tween(
                            ShoppiMotion.durationMillis(ShoppiMotion.fastMillis, reducedMotion),
                            easing = ShoppiMotion.emphasizedEasing,
                        ),
                        fadeOutSpec = tween(
                            ShoppiMotion.durationMillis(ShoppiMotion.fastMillis, reducedMotion),
                            easing = ShoppiMotion.emphasizedEasing,
                        ),
                        placementSpec = if (reducedMotion) {
                            null
                        } else {
                            tween(
                                ShoppiMotion.mediumMillis,
                                easing = ShoppiMotion.emphasizedEasing,
                            )
                        },
                    ),
                )
        }
        catalogAppendFooter(pagingItems)
    }
}

@Composable
private fun CatalogPhoneCard(
    row: CatalogRowUi,
    onOpenItem: (String) -> Unit,
    canEditItem: Boolean,
    isSelected: Boolean,
    onToggleSelection: (String) -> Unit,
    sharedTransitionScope: SharedTransitionScope,
    listVisibilityScope: AnimatedVisibilityScope,
    modifier: Modifier = Modifier,
) {
    val item = row.item
    // Task 12 shared element: this row's name pairs with the phone
    // detail name under the catalogItemName-<id> key (see the
    // SharedTransitionLayout in CatalogScreen).
    val sharedContentState =
        sharedTransitionScope.rememberSharedContentState("catalogItemName-" + item.id)
    val sharedNameModifier = with(sharedTransitionScope) {
        Modifier.sharedElement(
            sharedContentState,
            animatedVisibilityScope = listVisibilityScope,
        )
    }
    ShoppiCard(
        onClick = { onOpenItem(item.id) },
        selected = if (canEditItem) isSelected else null,
        modifier = modifier
            .fillMaxWidth()
            .testTag("catalogRow-" + item.id),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            modifier = Modifier.padding(ShoppiSpacing.large),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("catalogItemName-" + item.id).weight(1f)
                        .then(sharedNameModifier),
                )
                if (canEditItem) {
                    ShoppiCheckbox(
                        checked = isSelected,
                        onCheckedChange = { onToggleSelection(item.id) },
                        modifier = Modifier.testTag("itemCheckbox-" + item.id),
                        contentDescription = "Select " + item.name,
                    )
                }
            }
            Text(
                text = modelDisplayText(item),
                style = MaterialTheme.typography.bodySmall,
                color = if (item.modelNo?.trim().isNullOrEmpty()) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.primary
                },
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.testTag("catalogItemModel-" + item.id),
            )
            CatalogRowTags(row = row)
            Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
                Text(
                    text = row.categoryName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                item.hsnSac?.let { hsn ->
                    Text(
                        text = "HSN: " + hsn,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
            HorizontalDivider()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                ) {
                    Text(
                        text = formatStockQuantity(item.currentStockMilli) + " " + item.unit,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    StockStatusPill(badge = row.stockBadge)
                }
                Text(
                    text = formatRateText(item.sellingPricePaise, item.costPricePaise),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}


/** Tablet table: web column set (Item/Model/Brand-Preset/Stock/Rate/HSN), native DS styling. */
@Composable
private fun CatalogTable(
    pagingItems: LazyPagingItems<CatalogRowUi>,
    sort: CatalogSort,
    onEvent: (CatalogEvent) -> Unit,
    onOpenItem: (String) -> Unit,
    reducedMotion: Boolean,
    canEditItem: Boolean,
    selectedItemIds: Set<String>,
    onToggleSelection: (String) -> Unit,
    onSelectAllPage: () -> Unit,
    allPageSelected: Boolean,
) {
    ShoppiCard(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            CatalogTableHeader(
                sort = sort,
                onSort = { key -> onEvent(CatalogEvent.SortHeaderClicked(key)) },
                canEditItem = canEditItem,
                allPageSelected = allPageSelected,
                onSelectAllPage = onSelectAllPage,
            )
            HorizontalDivider()
            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                items(
                    count = pagingItems.itemCount,
                    key = pagingItems.itemKey { row -> row.item.id },
                ) { index ->
                    val row = pagingItems[index]
                    if (row == null) return@items
                        Column {
                            CatalogTableRow(
                                row = row,
                                onOpenItem = onOpenItem,
                                canEditItem = canEditItem,
                                isSelected = selectedItemIds.contains(row.item.id),
                                onToggleSelection = onToggleSelection,
                                modifier = Modifier.animateItem(
                                    fadeInSpec = tween(
                                        ShoppiMotion.durationMillis(
                                            ShoppiMotion.fastMillis,
                                            reducedMotion,
                                        ),
                                        easing = ShoppiMotion.emphasizedEasing,
                                    ),
                                    fadeOutSpec = tween(
                                        ShoppiMotion.durationMillis(
                                            ShoppiMotion.fastMillis,
                                            reducedMotion,
                                        ),
                                        easing = ShoppiMotion.emphasizedEasing,
                                    ),
                                    placementSpec = if (reducedMotion) {
                                        null
                                    } else {
                                        tween(
                                            ShoppiMotion.mediumMillis,
                                            easing = ShoppiMotion.emphasizedEasing,
                                        )
                                    },
                                ),
                            )
                            HorizontalDivider()
                        }
                }
                catalogAppendFooter(pagingItems)
            }
        }
    }
}

private data class TableColumn(
    val label: String,
    val key: CatalogSortKey,
    val weight: Float,
    val tag: String,
)

private val tableColumns = listOf(
    TableColumn("Item Name", CatalogSortKey.NAME, 2f, "sortHeaderName"),
    TableColumn("Model Number", CatalogSortKey.MODEL_NO, 1.2f, "sortHeaderModel"),
    TableColumn("Brand / Preset", CatalogSortKey.BRAND, 1.7f, "sortHeaderBrand"),
    TableColumn("Stock Qty", CatalogSortKey.CURRENT_STOCK, 1.1f, "sortHeaderStock"),
    TableColumn("Rate / Price (\u20b9)", CatalogSortKey.SELLING_PRICE, 1f, "sortHeaderRate"),
    TableColumn("HSN Code", CatalogSortKey.HSN_SAC, 0.9f, "sortHeaderHsn"),
)

@Composable
private fun CatalogTableHeader(
    sort: CatalogSort,
    onSort: (CatalogSortKey) -> Unit,
    canEditItem: Boolean,
    allPageSelected: Boolean,
    onSelectAllPage: () -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        if (canEditItem) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.weight(0.35f).defaultMinSize(minHeight = CatalogMinRowHeight),
            ) {
                ShoppiCheckbox(
                    checked = allPageSelected,
                    onCheckedChange = { onSelectAllPage() },
                    modifier = Modifier.testTag("selectAllCheckbox"),
                    contentDescription = "Select all on this page",
                )
            }
        }
        tableColumns.forEach { column ->
            val active = sort.key == column.key
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(column.weight)
                    .testTag(column.tag)
                    .defaultMinSize(minHeight = CatalogMinRowHeight)
                    .clickable { onSort(column.key) }
                    .semantics { contentDescription = "Sort by " + column.label }
                    .padding(horizontal = ShoppiSpacing.medium, vertical = ShoppiSpacing.small),
            ) {
                Text(
                    text = column.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (active) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.weight(1f),
                )
                if (active) {
                    Text(
                        text = if (sort.ascending) "\u2191" else "\u2193",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun CatalogTableRow(
    row: CatalogRowUi,
    onOpenItem: (String) -> Unit,
    canEditItem: Boolean,
    isSelected: Boolean,
    onToggleSelection: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val item = row.item
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .testTag("catalogRow-" + item.id)
            .clickable { onOpenItem(item.id) }
            .defaultMinSize(minHeight = CatalogMinRowHeight)
            .padding(horizontal = ShoppiSpacing.medium, vertical = ShoppiSpacing.small),
    ) {
        if (canEditItem) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.weight(0.35f),
            ) {
                ShoppiCheckbox(
                    checked = isSelected,
                    onCheckedChange = { onToggleSelection(item.id) },
                    modifier = Modifier.testTag("itemCheckbox-" + item.id),
                    contentDescription = "Select " + item.name,
                )
            }
        }
        Column(modifier = Modifier.weight(2f)) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.testTag("catalogItemName-" + item.id),
            )
            Text(
                text = "Unit: " + item.unit,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = modelDisplayText(item),
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            color = if (item.modelNo?.trim().isNullOrEmpty()) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.primary
            },
            modifier = Modifier
                .weight(1.2f)
                .testTag("catalogItemModel-" + item.id),
        )
        Column(modifier = Modifier.weight(1.7f)) {
            CatalogRowTags(row = row)
            Text(
                text = row.categoryName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            modifier = Modifier.weight(1.1f),
        ) {
            Text(
                text = formatStockQuantity(item.currentStockMilli),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
            )
            StockStatusPill(badge = row.stockBadge)
        }
        Text(
            text = formatRateText(item.sellingPricePaise, item.costPricePaise),
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            modifier = Modifier
                .weight(1f)
                .testTag("catalogRate-" + item.id),
        )
        Text(
            text = hsnDisplayText(item),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .weight(0.9f)
                .testTag("catalogHsn-" + item.id),
        )
    }
}
