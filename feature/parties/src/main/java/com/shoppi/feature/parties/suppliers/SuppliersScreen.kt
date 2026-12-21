package com.shoppi.feature.parties.suppliers

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shoppi.data.party.SupplierListItem
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiChip
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiSearchField
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.theme.ShoppiMonoTextStyle
import com.shoppi.designsystem.theme.ShoppiMotion
import com.shoppi.designsystem.theme.ShoppiSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate

// Matches the shell/DS medium breakpoint (ShoppiShell.kt, customers).
private val SuppliersMediumBreakpoint = 600.dp

/**
 * Stateful suppliers route: hoisted state down, callbacks up,
 * snackbar effects collected at scaffold level so they outlive
 * the list/detail panes that triggered them (customers
 * precedent). [onViewAllInCatalog] is the shell callback that
 * navigates to the catalog destination (detail "View all in
 * catalog", shown when a supplier links more than 10 items).
 */
@Composable
fun SuppliersRoute(
    viewModel: SuppliersViewModel,
    modifier: Modifier = Modifier,
    onViewAllInCatalog: () -> Unit = {},
) {
    // Resume-only invalidation: the suppliers flow is live, but the open
    // detail and its derived counts must be re-read after a covered
    // destination (receipt/PO) returns.
    LifecycleResumeEffect(viewModel) {
        viewModel.onResume()
        onPauseOrDispose { }
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    // CSV export (Task 8): SAF CreateDocument write of the export
    // bytes (catalog CatalogScreen precedent). Dv4 web quirk mirrored
    // deliberately: web app.suppliers.tsx passes data={suppliers}
    // (unfiltered) to CSVExportButton, so export here uses
    // state.allSuppliers and ignores the search/status filter. The
    // snapshot is saveable so recreation between the CreateDocument
    // launch and its result cannot lose it; it is the
    // supplierCsvBytes text, UTF-8 BOM included.
    val csvContext = LocalContext.current
    val csvScope = rememberCoroutineScope()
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
                            ?: throw IOException("No output stream for export URI")
                        stream.use { out ->
                            out.write(text.toByteArray(Charsets.UTF_8))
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
    fun startSupplierCsvExport() {
        val suppliers = state.allSuppliers
        if (suppliers.isEmpty()) return
        pendingExportText = String(
            supplierCsvBytes(supplierCsvRows(suppliers)),
            Charsets.UTF_8,
        )
        createDocument.launch(supplierCsvFileName(LocalDate.now()))
    }
    LaunchedEffect(viewModel) {
        viewModel.effects.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }
    Box(modifier = modifier.fillMaxSize()) {
        SuppliersScreen(
            state = state,
            onEvent = viewModel::onEvent,
            onViewAllInCatalog = onViewAllInCatalog,
            onExportCsv = { startSupplierCsvExport() },
            // Web CSVExportButton is disabled at zero rows; export is
            // not permission-gated (spec section 5.2).
            exportEnabled = state.allSuppliers.isNotEmpty(),
            modifier = Modifier.fillMaxSize(),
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
    }
}

/**
 * Supplier directory screen (spec section 5.2, web
 * app.suppliers.tsx + SuppliersTable.tsx copy pins): "Supplier
 * Directory" title with the unfiltered count line, name search
 * (placeholder verbatim), All/Active/Inactive status chips,
 * name-asc rows with linked-item counts and Active/Inactive
 * badges, 20/page with Previous/Next and the web showing text.
 * Export CSV (tablet header / phone action row) exports every
 * supplier ignoring search/status filters (spec Dv4 web quirk).
 * Phone shows the detail full-screen (system back closes it);
 * tablet at/above 600dp shows list + detail second pane
 * (customers pattern). The form sheet and confirm dialogs
 * compose here over whichever pane is showing.
 */
@Composable
fun SuppliersScreen(
    state: SuppliersUiState,
    onEvent: (SuppliersEvent) -> Unit,
    modifier: Modifier = Modifier,
    onViewAllInCatalog: () -> Unit = {},
    onExportCsv: () -> Unit = {},
    exportEnabled: Boolean = true,
) {
    // Hoisted so phone list scroll survives the list unmounting
    // while detail is open (customers precedent).
    val listState = rememberLazyListState()
    val directory = remember(
        state.allSuppliers, state.searchQuery, state.statusFilter, state.page,
    ) {
        SupplierDirectory.derive(
            state.allSuppliers, state.searchQuery, state.statusFilter, state.page,
        )
    }
    val probe = if (com.shoppi.feature.parties.BuildConfig.BUILD_TYPE == "benchmark") {
        remember { SupplierPaintProbe() }
    } else null
    SupplierBox(probe, modifier = modifier.fillMaxSize().then(
        if (probe == null || state.allSuppliers.isEmpty()) Modifier else Modifier.drawWithContent {
            drawContent()
            probe.firstDraw()
        },
    )) {
        val isTablet = maxWidth >= SuppliersMediumBreakpoint
        val screenPadding = if (isTablet) {
            ShoppiSpacing.screenHorizontalTablet
        } else {
            ShoppiSpacing.screenHorizontalPhone
        }
        val detailSelected = state.detailSupplierId != null

        if (!isTablet && detailSelected) {
            BackHandler { onEvent(SuppliersEvent.DetailClosed) }
        }

        Row(modifier = Modifier.fillMaxSize().padding(horizontal = screenPadding)) {
            Column(
                modifier = Modifier
                    .weight(if (isTablet && detailSelected) 1.4f else 1f)
                    .fillMaxHeight(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.medium),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Supplier Directory",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.testTag("suppliersTitle"),
                        )
                        Text(
                            text = "${directory.totalCount} suppliers",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("supplierCountLine"),
                        )
                    }
                    if (isTablet) {
                        ShoppiOutlinedButton(
                            text = "Export CSV",
                            onClick = onExportCsv,
                            enabled = exportEnabled,
                            leadingIcon = ShoppiIcons.Download,
                            modifier = Modifier.testTag("csvExportButton"),
                        )
                    }
                    if (state.canManageSuppliers) {
                        ShoppiButton(
                            text = "New Supplier",
                            onClick = { onEvent(SuppliersEvent.NewSupplierClicked) },
                            modifier = Modifier.testTag("newSupplierButton"),
                        )
                    }
                }
                if (!isTablet) {
                    // Phone action row (catalog precedent): Export CSV
                    // sits below the header, disabled at zero suppliers
                    // (web CSVExportButton rule) and never
                    // permission-gated; it exports all suppliers (Dv4).
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = ShoppiSpacing.small),
                    ) {
                        ShoppiOutlinedButton(
                            text = "Export CSV",
                            onClick = onExportCsv,
                            enabled = exportEnabled,
                            leadingIcon = ShoppiIcons.Download,
                            modifier = Modifier.testTag("csvExportButton"),
                        )
                    }
                }
                ShoppiSearchField(
                    value = state.searchQuery,
                    onValueChange = { text -> onEvent(SuppliersEvent.SearchChanged(text)) },
                    placeholder = "Search suppliers\u2026",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.medium)
                        .testTag("supplierSearchField"),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    modifier = Modifier.padding(top = ShoppiSpacing.medium),
                ) {
                    Text(text = "Status:", style = MaterialTheme.typography.labelMedium)
                    SupplierStatusChip(
                        label = "All",
                        filter = SupplierStatusFilter.ALL,
                        state = state,
                        onEvent = onEvent,
                        modifier = Modifier.testTag("supplierFilterAll"),
                    )
                    SupplierStatusChip(
                        label = "Active",
                        filter = SupplierStatusFilter.ACTIVE,
                        state = state,
                        onEvent = onEvent,
                        modifier = Modifier.testTag("supplierFilterActive"),
                    )
                    SupplierStatusChip(
                        label = "Inactive",
                        filter = SupplierStatusFilter.INACTIVE,
                        state = state,
                        onEvent = onEvent,
                        modifier = Modifier.testTag("supplierFilterInactive"),
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.medium),
                ) {
                    SupplierDirectoryContent(
                        state = state,
                        directory = directory,
                        onEvent = onEvent,
                        listState = listState,
                        probe = probe,
                    )
                }
            }

            if (isTablet && detailSelected) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
                SupplierDetailScreen(
                    supplier = state.detailSupplier,
                    linkedItems = state.detailLinkedItems,
                    loading = state.detailLoading,
                    error = state.detailError,
                    onClose = { onEvent(SuppliersEvent.DetailClosed) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(start = ShoppiSpacing.large),
                    canManageSuppliers = state.canManageSuppliers,
                    canDeleteSupplier = state.canDeleteSupplier,
                    onEdit = state.detailSupplier
                        ?.takeIf { state.canManageSuppliers }
                        ?.let { supplier ->
                            { onEvent(SuppliersEvent.EditSupplierClicked(supplier.partyId)) }
                        },
                    onDeactivate = state.detailSupplier
                        ?.takeIf { state.canManageSuppliers && it.isActive }
                        ?.let { supplier ->
                            { onEvent(SuppliersEvent.DeactivateClicked(supplier.partyId)) }
                        },
                    onActivate = state.detailSupplier
                        ?.takeIf { state.canManageSuppliers && !it.isActive }
                        ?.let { supplier ->
                            { onEvent(SuppliersEvent.ActivateClicked(supplier.partyId)) }
                        },
                    onDelete = state.detailSupplier
                        ?.takeIf { state.canDeleteSupplier }
                        ?.let { supplier ->
                            { onEvent(SuppliersEvent.DeleteClicked(supplier.partyId)) }
                        },
                    onViewAllInCatalog = onViewAllInCatalog,
                    confirm = state.confirm,
                    onConfirm = { onEvent(SuppliersEvent.ConfirmClicked) },
                    onConfirmDismiss = { onEvent(SuppliersEvent.ConfirmDismissed) },
                    onDeactivateInstead = { onEvent(SuppliersEvent.DeactivateInsteadClicked) },
                    orderHistory = state.detailOrderHistory,
                    orderHistoryTotalCount = state.detailOrderHistoryTotalCount,
                    performance = state.detailPerformance,
                )
            }
        }

        AnimatedVisibility(
            visible = !isTablet && detailSelected,
            enter = fadeIn(ShoppiMotion.fastEffects()) +
                slideInHorizontally(ShoppiMotion.defaultSpatial()) { it / 8 },
            exit = fadeOut(ShoppiMotion.fastEffects()) +
                slideOutHorizontally(ShoppiMotion.fastSpatial()) { it / 8 },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
            ) {
                SupplierDetailScreen(
                    supplier = state.detailSupplier,
                    linkedItems = state.detailLinkedItems,
                    loading = state.detailLoading,
                    error = state.detailError,
                    onClose = { onEvent(SuppliersEvent.DetailClosed) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = screenPadding),
                    canManageSuppliers = state.canManageSuppliers,
                    canDeleteSupplier = state.canDeleteSupplier,
                    onEdit = state.detailSupplier
                        ?.takeIf { state.canManageSuppliers }
                        ?.let { supplier ->
                            { onEvent(SuppliersEvent.EditSupplierClicked(supplier.partyId)) }
                        },
                    onDeactivate = state.detailSupplier
                        ?.takeIf { state.canManageSuppliers && it.isActive }
                        ?.let { supplier ->
                            { onEvent(SuppliersEvent.DeactivateClicked(supplier.partyId)) }
                        },
                    onActivate = state.detailSupplier
                        ?.takeIf { state.canManageSuppliers && !it.isActive }
                        ?.let { supplier ->
                            { onEvent(SuppliersEvent.ActivateClicked(supplier.partyId)) }
                        },
                    onDelete = state.detailSupplier
                        ?.takeIf { state.canDeleteSupplier }
                        ?.let { supplier ->
                            { onEvent(SuppliersEvent.DeleteClicked(supplier.partyId)) }
                        },
                    onViewAllInCatalog = onViewAllInCatalog,
                    confirm = state.confirm,
                    onConfirm = { onEvent(SuppliersEvent.ConfirmClicked) },
                    onConfirmDismiss = { onEvent(SuppliersEvent.ConfirmDismissed) },
                    onDeactivateInstead = { onEvent(SuppliersEvent.DeactivateInsteadClicked) },
                    orderHistory = state.detailOrderHistory,
                    orderHistoryTotalCount = state.detailOrderHistoryTotalCount,
                    performance = state.detailPerformance,
                )
            }
        }

        // The form sheet composes over whichever pane is showing;
        // visibility is state-owned (the ViewModel closes it on
        // successful save before any snackbar effect).
        state.form?.let { form ->
            SupplierFormSheet(
                form = form,
                onDraftChange = { draft -> onEvent(SuppliersEvent.SupplierDraftChanged(draft)) },
                onSave = { onEvent(SuppliersEvent.SupplierSaveClicked) },
                onClose = { onEvent(SuppliersEvent.SupplierFormClosed) },
            )
        }
    }
}

@Composable
private fun SupplierBox(
    probe: SupplierPaintProbe?,
    modifier: Modifier,
    content: @Composable androidx.compose.foundation.layout.BoxWithConstraintsScope.() -> Unit,
) {
    if (probe == null) {
        BoxWithConstraints(modifier = modifier, content = content)
    } else {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.runtime.tooling.LocalInspectionTables provides probe.tables,
        ) {
            BoxWithConstraints(modifier = modifier, content = content)
        }
    }
}

@Composable
private fun SupplierStatusChip(
    label: String,
    filter: SupplierStatusFilter,
    state: SuppliersUiState,
    onEvent: (SuppliersEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiChip(
        label = label,
        selected = state.statusFilter == filter,
        onClick = { onEvent(SuppliersEvent.StatusFilterChanged(filter)) },
        modifier = modifier,
    )
}

@Composable
private fun SupplierDirectoryContent(
    state: SuppliersUiState,
    directory: SupplierDirectoryResult,
    onEvent: (SuppliersEvent) -> Unit,
    listState: androidx.compose.foundation.lazy.LazyListState,
    probe: SupplierPaintProbe?,
) {
    when {
        state.suppliersLoading && state.allSuppliers.isEmpty() -> {
            ShoppiLoadingState(
                message = "Loading suppliers...",
                modifier = Modifier.fillMaxSize(),
            )
        }
        state.suppliersError != null && state.allSuppliers.isEmpty() -> {
            // Web QueryErrorState copy (app.suppliers.tsx).
            ShoppiErrorState(
                title = "Failed to load suppliers",
                message = "Your suppliers could not be loaded. Please try again.",
                onRetry = { onEvent(SuppliersEvent.RefreshRequested) },
                modifier = Modifier.fillMaxSize(),
            )
        }
        directory.emptyKind == SupplierEmptyKind.NO_SUPPLIERS -> {
            // Web route EmptyState, shown before the table (and its
            // search/filter) ever renders.
            ShoppiEmptyState(
                title = "No suppliers added yet",
                message = "Add your suppliers to track lead times, contact info, and order history.",
                actionText = if (state.canManageSuppliers) "Add Supplier" else null,
                onAction = { onEvent(SuppliersEvent.NewSupplierClicked) },
                modifier = Modifier.fillMaxSize().testTag("suppliersEmptyState"),
            )
        }
        directory.emptyKind == SupplierEmptyKind.SEARCH -> {
            ShoppiEmptyState(
                title = "No suppliers match your search",
                message = "",
                modifier = Modifier.fillMaxSize().testTag("suppliersEmptyState"),
            )
        }
        directory.emptyKind == SupplierEmptyKind.FILTER -> {
            ShoppiEmptyState(
                title = "No suppliers match your filters",
                message = "",
                modifier = Modifier.fillMaxSize().testTag("suppliersEmptyState"),
            )
        }
        else -> {
            Column(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    items(
                        items = directory.pageItems,
                        key = { supplier -> supplier.partyId },
                    ) { supplier ->
                        if (com.shoppi.feature.parties.BuildConfig.BUILD_TYPE == "benchmark") {
                            androidx.compose.runtime.DisposableEffect(probe, supplier.partyId) {
                                probe?.let { it.rows++ }
                                onDispose { probe?.let { it.rows-- } }
                            }
                        }
                        SupplierRow(
                            supplier = supplier,
                            selected = state.detailSupplierId == supplier.partyId,
                            onClick = { partyId ->
                                onEvent(SuppliersEvent.SupplierClicked(partyId))
                            },
                        )
                    }
                }
                // Web pagination row (SuppliersTable.tsx): showing
                // text plus Previous/Next, present only when the
                // filtered list is non-empty.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = ShoppiSpacing.medium),
                ) {
                    Text(
                        text = directory.showingText.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("suppliersShowingText"),
                    )
                    ShoppiOutlinedButton(
                        text = "Previous",
                        onClick = { onEvent(SuppliersEvent.PreviousPageClicked) },
                        modifier = Modifier.testTag("previousPageButton"),
                        enabled = directory.safePage > 0,
                    )
                    ShoppiOutlinedButton(
                        text = "Next",
                        onClick = { onEvent(SuppliersEvent.NextPageClicked) },
                        modifier = Modifier
                            .padding(start = ShoppiSpacing.small)
                            .testTag("nextPageButton"),
                        enabled = directory.safePage < directory.totalPages - 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun SupplierRow(
    supplier: SupplierListItem,
    selected: Boolean,
    onClick: (String) -> Unit,
) {
    val partyId = supplier.partyId
    ShoppiCard(
        onClick = { onClick(partyId) },
        selected = selected,
        modifier = Modifier.fillMaxWidth().testTag("supplierRow-$partyId"),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
            modifier = Modifier.padding(ShoppiSpacing.medium),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            ) {
                Text(
                    text = supplier.name,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("supplierName-$partyId"),
                )
                Box(
                    modifier = Modifier
                        .testTag("supplierStatusBadge-$partyId")
                        .semantics(mergeDescendants = true) {},
                ) {
                    SupplierActiveBadge(isActive = supplier.isActive)
                }
            }
            supplier.contactPerson?.let { contact ->
                Text(
                    text = contact,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("supplierContact-$partyId"),
                )
            }
            supplier.phone?.let { phone ->
                Text(
                    text = phone,
                    style = ShoppiMonoTextStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Lead Time: ${supplier.leadTimeDays?.let { "${it}d" } ?: "\u2014"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("supplierLeadTime-$partyId"),
                )
                Text(
                    text = "Items: ${supplier.itemCount}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("supplierItemCount-$partyId"),
                )
            }
        }
    }
}
