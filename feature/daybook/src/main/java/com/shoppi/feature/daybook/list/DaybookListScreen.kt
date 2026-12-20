package com.shoppi.feature.daybook.list

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import com.shoppi.data.daybook.DaybookHeader
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiChip
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiPaginationFooter
import com.shoppi.designsystem.components.ShoppiPaginationState
import com.shoppi.designsystem.components.ShoppiSearchField
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.feature.daybook.csv.DaybookCsv
import com.shoppi.model.Money
import com.shoppi.model.daybook.DaybookEntry
import com.shoppi.model.daybook.DaybookPreset
import com.shoppi.model.daybook.DaybookQuery
import com.shoppi.model.daybook.DaybookTypeFilter
import com.shoppi.model.daybook.creditPaise
import com.shoppi.model.daybook.daybookDisplayDate
import com.shoppi.model.daybook.daybookPaymentMode
import com.shoppi.model.daybook.debitPaise
import com.shoppi.model.daybook.isImported
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeParseException

/** Matches the shell/DS medium breakpoint (ShoppiShell.kt, ledgers). */
internal val DaybookMediumBreakpoint = 600.dp

private const val MS_PER_DAY = 86_400_000L

/**
 * Daybook list screen (M15 Task 7, spec Dv7; web parity in
 * `src/routes/app.daybook.tsx`): title + range record count, the
 * quiet filtered Dr/Cr totals box (hidden until the header first
 * emits), Today / This month / All preset chips, From/To M3 date
 * buttons (picking a date switches to Custom; a reversed range
 * shows the supporting error and resolves to no rows), type
 * chips, search with clear, and Export CSV / Download PDF actions.
 *
 * Rows follow spec Dv7: type pill (DS badge precedent), voucher
 * number, imported badge, party name, 2-line particulars with the
 * `· {mode}` suffix, display date, and right-aligned mono
 * Debit/Credit amounts with `—` on the blank side. A row tap
 * opens the linked invoice, else the linked receipt, else
 * nothing (no backlink exists yet for Purchase-style rows).
 *
 * Paging scrolls (Paging 3 append): the footer derives
 * `Page n of m` from the header `filteredCount` at 50/page and
 * the first visible index; Previous/Next scroll to the
 * neighbouring page start, waiting for the append load when the
 * target page is not loaded yet (ledgers scrolled-list precedent
 * plus the web Previous/Next contract). Any query change resets
 * the list to the top and cancels a pending pager scroll, so the
 * footer always reflects the new query from page 1 (web resets
 * its page index on every filter change).
 *
 * Export CSV (Task 8) writes every row matching the current
 * query through SAF `CreateDocument("text/csv")` (supplier/catalog
 * precedent): with no header yet or `filteredCount == 0` it shows
 * the web zero-row snackbar instead of launching the picker; on a
 * SAF result the entries are recomputed via
 * [DaybookListViewModel.allFilteredEntries] and written on IO, with
 * failures surfacing as the shared export-failed snackbar. The PDF
 * button delegates to [onExportPdf] (Task 10, trailing optional
 * parameter added source-compatibly): the host snapshots the
 * filtered entries into the preview ViewModel and opens the
 * preview sheet; the default is a no-op for existing callers. Both
 * exports share the zero-row gate (fix round 1, spec Dv9): a null
 * header or `filteredCount == 0` shows the same snackbar and the
 * export never launches.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DaybookListScreen(
    viewModel: DaybookListViewModel,
    onOpenInvoice: (String) -> Unit,
    onOpenReceipt: (String) -> Unit,
    modifier: Modifier = Modifier,
    onExportPdf: () -> Unit = {},
) {
    val query by viewModel.query.collectAsStateWithLifecycle()
    val queryGeneration by viewModel.queryGeneration.collectAsStateWithLifecycle()
    val preset by viewModel.preset.collectAsStateWithLifecycle()
    val header by viewModel.header.collectAsStateWithLifecycle()
    val reversedRange by viewModel.reversedRange.collectAsStateWithLifecycle()
    val pagingItems = viewModel.items.collectAsLazyPagingItems()

    // CSV export (Task 8): SAF CreateDocument write (supplier/catalog
    // precedent). On a non-null result the entries are recomputed
    // after the result — never snapshotted at tap time — then
    // DaybookCsv.bytes is written on IO; a null stream or write
    // failure shows the shared export-failed snackbar.
    val snackbarHostState = remember { SnackbarHostState() }
    val csvScope = rememberCoroutineScope()
    val csvContext = LocalContext.current
    val createDaybookCsvDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri != null) {
            viewModel.viewModelScope.launch {
                try {
                    val entries = viewModel.allFilteredEntries()
                    withContext(Dispatchers.IO) {
                        val stream = csvContext.contentResolver.openOutputStream(uri)
                            ?: throw IOException("No output stream for export URI")
                        stream.use { out ->
                            out.write(DaybookCsv.bytes(entries))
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

    val listState = rememberLazyListState()
    val firstVisibleIndex by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex }
    }
    val totalPages = header?.let { header ->
        ((header.filteredCount + DAYBOOK_PAGE_SIZE - 1) / DAYBOOK_PAGE_SIZE)
            .coerceAtLeast(1)
    } ?: 1
    val currentPage = if (pagingItems.itemCount == 0) {
        1
    } else {
        (firstVisibleIndex / DAYBOOK_PAGE_SIZE + 1).coerceIn(1, totalPages)
    }

    // Every query publication AFTER the initial observation
    // resets the list to the top and cancels any pending pager
    // scroll (web resets to page 0 on every filter change; the
    // footer pager is page-semantics, so a retained index would
    // show/start paging from the wrong page). The initial
    // observation is the restored query — never a change. Keyed
    // on (query, generation): the VM advances the
    // generation on every publish — value-changing edits,
    // equal-value republications, and refresh() alike — while
    // same-query append loads never publish, so a legitimate
    // Next/Previous jump is never cancelled by them.
    var pendingPageStart by remember { mutableStateOf<Int?>(null) }
    // The ViewModel restores its query AND generation from the death
    // holder, so a fresh composition after rotation/process death
    // must not be mistaken for a query change: only a generation
    // that advances AFTER the initial observation resets scroll.
    var lastAppliedGeneration by rememberSaveable {
        mutableIntStateOf(Int.MIN_VALUE)
    }
    LaunchedEffect(query, queryGeneration) {
        if (lastAppliedGeneration == Int.MIN_VALUE) {
            lastAppliedGeneration = queryGeneration
            return@LaunchedEffect
        }
        if (lastAppliedGeneration != queryGeneration) {
            lastAppliedGeneration = queryGeneration
            pendingPageStart = null
            listState.scrollToItem(0)
        }
    }

    // Scroll-based pager: tapping Next may target a page the
    // append load has not fetched yet, so the effect first
    // scrolls to the loaded end (which triggers the append) and
    // polls until the target index is composed, then scrolls.
    // Keyed on (query, generation) too, so any republication
    // cancels polling captured against the previous query's
    // pagingItems instead of scrolling the new list to a stale
    // index.
    LaunchedEffect(pendingPageStart, query, queryGeneration) {
        val target = pendingPageStart ?: return@LaunchedEffect
        var guard = 0
        while (pagingItems.itemCount <= target && guard < 100) {
            if (pendingPageStart != target) return@LaunchedEffect
            val append = pagingItems.loadState.append
            if (append is LoadState.NotLoading && append.endOfPaginationReached) break
            if (pagingItems.itemCount > 0) {
                listState.scrollToItem(pagingItems.itemCount - 1)
            }
            delay(100L)
            guard++
        }
        if (target < pagingItems.itemCount) {
            listState.scrollToItem(target)
        }
        pendingPageStart = null
    }

    var showFromPicker by remember { mutableStateOf(false) }
    var showToPicker by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isTablet = maxWidth >= DaybookMediumBreakpoint
        val screenPadding = if (isTablet) {
            ShoppiSpacing.screenHorizontalTablet
        } else {
            ShoppiSpacing.screenHorizontalPhone
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = screenPadding),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = ShoppiSpacing.medium),
            ) {
                Text(
                    text = "Daybook",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag("daybookTitle"),
                )
                Text(
                    text = header?.let { it.rangeCount.toString() + " Records in range" }
                        ?: "\u2014 Records in range",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(start = ShoppiSpacing.small)
                        .testTag("daybookRangeCount"),
                )
            }

            header?.let { totals ->
                DaybookTotalsBox(totals = totals)
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = ShoppiSpacing.medium),
            ) {
                ShoppiChip(
                    label = "Today",
                    selected = preset == DaybookPreset.TODAY,
                    onClick = { viewModel.onPresetChange(DaybookPreset.TODAY) },
                    modifier = Modifier.testTag("daybookPresetToday"),
                )
                ShoppiChip(
                    label = "This month",
                    selected = preset == DaybookPreset.MONTH,
                    onClick = { viewModel.onPresetChange(DaybookPreset.MONTH) },
                    modifier = Modifier.testTag("daybookPresetMonth"),
                )
                ShoppiChip(
                    label = "All",
                    selected = preset == DaybookPreset.ALL,
                    onClick = { viewModel.onPresetChange(DaybookPreset.ALL) },
                    modifier = Modifier.testTag("daybookPresetAll"),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium),
            ) {
                // Web `app.daybook.tsx` date inputs clear to "" (open bound)
                // individually; each field owns its own Clear affordance so
                // removing From never disturbs To and vice versa.
                Column(modifier = Modifier.weight(1f)) {
                    ShoppiOutlinedButton(
                        text = "From: " + (query.fromIso?.takeIf { it.isNotEmpty() } ?: "All dates"),
                        onClick = { showFromPicker = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("daybookFromDate"),
                    )
                    if (!query.fromIso.isNullOrEmpty()) {
                        ShoppiTextButton(
                            text = "Clear From",
                            onClick = { viewModel.onCustomRangeChange(null, query.toIso) },
                            modifier = Modifier.testTag("daybookFromDateClear"),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    ShoppiOutlinedButton(
                        text = "To: " + (query.toIso?.takeIf { it.isNotEmpty() } ?: "All dates"),
                        onClick = { showToPicker = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("daybookToDate"),
                    )
                    if (!query.toIso.isNullOrEmpty()) {
                        ShoppiTextButton(
                            text = "Clear To",
                            onClick = { viewModel.onCustomRangeChange(query.fromIso, null) },
                            modifier = Modifier.testTag("daybookToDateClear"),
                        )
                    }
                }
            }

            if (reversedRange) {
                Text(
                    text = "From must be on or before To.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.small),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = ShoppiSpacing.medium),
            ) {
                ShoppiChip(
                    label = "All",
                    selected = query.type == DaybookTypeFilter.ALL,
                    onClick = { viewModel.onTypeChange(DaybookTypeFilter.ALL) },
                    modifier = Modifier.testTag("daybookTypeAll"),
                )
                ShoppiChip(
                    label = "Sales",
                    selected = query.type == DaybookTypeFilter.SALES,
                    onClick = { viewModel.onTypeChange(DaybookTypeFilter.SALES) },
                    modifier = Modifier.testTag("daybookTypeSales"),
                )
                ShoppiChip(
                    label = "Purchase",
                    selected = query.type == DaybookTypeFilter.PURCHASE,
                    onClick = { viewModel.onTypeChange(DaybookTypeFilter.PURCHASE) },
                    modifier = Modifier.testTag("daybookTypePurchase"),
                )
                ShoppiChip(
                    label = "Payment",
                    selected = query.type == DaybookTypeFilter.PAYMENT,
                    onClick = { viewModel.onTypeChange(DaybookTypeFilter.PAYMENT) },
                    modifier = Modifier.testTag("daybookTypePayment"),
                )
                ShoppiChip(
                    label = "Receipt",
                    selected = query.type == DaybookTypeFilter.RECEIPT,
                    onClick = { viewModel.onTypeChange(DaybookTypeFilter.RECEIPT) },
                    modifier = Modifier.testTag("daybookTypeReceipt"),
                )
            }

            ShoppiSearchField(
                value = query.search,
                onValueChange = viewModel::onSearchChange,
                placeholder = "Search party, voucher no, item...",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium)
                    .testTag("daybookSearchField"),
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium),
            ) {
                // Task 8 wires the CSV export here; Task 10 the PDF preview.
                ShoppiOutlinedButton(
                    text = "Export CSV",
                    onClick = {
                        // Null header (not yet emitted) counts as zero
                        // rows: web copy, and the picker never launches.
                        if ((header?.filteredCount ?: 0) == 0) {
                            csvScope.launch {
                                snackbarHostState.showSnackbar(
                                    "No entries to export in current view.",
                                )
                            }
                        } else {
                            createDaybookCsvDocument.launch(
                                DaybookCsv.fileName(query.fromIso, query.toIso),
                            )
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("daybookExportCsv"),
                )
                ShoppiOutlinedButton(
                    text = "Download PDF",
                    onClick = {
                        // Same zero-row gate as CSV (spec Dv9): null
                        // header or zero filtered rows shows the web
                        // snackbar and never invokes onExportPdf
                        // (the plan stays total for empty input; the
                        // UI blocks the export).
                        if ((header?.filteredCount ?: 0) == 0) {
                            csvScope.launch {
                                snackbarHostState.showSnackbar(
                                    "No entries to export in current view.",
                                )
                            }
                        } else {
                            onExportPdf()
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("daybookExportPdf"),
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium),
            ) {
                DaybookListContent(
                    query = query,
                    pagingItems = pagingItems,
                    listState = listState,
                    onOpenInvoice = onOpenInvoice,
                    onOpenReceipt = onOpenReceipt,
                    onViewAllDates = { viewModel.onPresetChange(DaybookPreset.ALL) },
                    onClearFilters = {
                        viewModel.onTypeChange(DaybookTypeFilter.ALL)
                        viewModel.onSearchChange("")
                    },
                )
            }

            if (totalPages > 1 && pagingItems.itemCount > 0) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = ShoppiSpacing.medium),
                ) {
                    ShoppiOutlinedButton(
                        text = "Previous",
                        onClick = {
                            pendingPageStart =
                                ((currentPage - 2) * DAYBOOK_PAGE_SIZE).coerceAtLeast(0)
                        },
                        enabled = currentPage > 1,
                        modifier = Modifier.testTag("daybookPagerPrevious"),
                    )
                    Text(
                        text = "Page $currentPage of $totalPages",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                    ShoppiOutlinedButton(
                        text = "Next",
                        onClick = {
                            pendingPageStart = currentPage * DAYBOOK_PAGE_SIZE
                        },
                        enabled = currentPage < totalPages,
                        modifier = Modifier.testTag("daybookPagerNext"),
                    )
                }
            }
        }

        if (showFromPicker) {
            val datePickerState = rememberDatePickerState(
                initialSelectedDateMillis = query.fromIso?.let { isoToUtcMillis(it) },
            )
            DatePickerDialog(
                onDismissRequest = { showFromPicker = false },
                confirmButton = {
                    TextButton(
                        onClick = {
                            datePickerState.selectedDateMillis?.let { millis ->
                                viewModel.onCustomRangeChange(
                                    LocalDate.ofEpochDay(millis / MS_PER_DAY).toString(),
                                    query.toIso,
                                )
                            }
                            showFromPicker = false
                        },
                        modifier = Modifier.testTag("daybookFromDatePickerConfirmButton"),
                    ) {
                        Text(text = "OK")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showFromPicker = false }) {
                        Text(text = "Cancel")
                    }
                },
                modifier = Modifier.testTag("daybookFromDatePickerDialog"),
            ) {
                DatePicker(state = datePickerState)
            }
        }

        if (showToPicker) {
            val datePickerState = rememberDatePickerState(
                initialSelectedDateMillis = query.toIso?.let { isoToUtcMillis(it) },
            )
            DatePickerDialog(
                onDismissRequest = { showToPicker = false },
                confirmButton = {
                    TextButton(
                        onClick = {
                            datePickerState.selectedDateMillis?.let { millis ->
                                viewModel.onCustomRangeChange(
                                    query.fromIso,
                                    LocalDate.ofEpochDay(millis / MS_PER_DAY).toString(),
                                )
                            }
                            showToPicker = false
                        },
                        modifier = Modifier.testTag("daybookToDatePickerConfirmButton"),
                    ) {
                        Text(text = "OK")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showToPicker = false }) {
                        Text(text = "Cancel")
                    }
                },
                modifier = Modifier.testTag("daybookToDatePickerDialog"),
            ) {
                DatePicker(state = datePickerState)
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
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
 * Quiet filtered totals box (web `DEBIT (range)` / `CREDIT (range)`
 * strip): hidden until the header emits, showing filtered Dr/Cr
 * over the whole filtered set, independent of the current page.
 */
@Composable
private fun DaybookTotalsBox(
    totals: DaybookHeader,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = ShoppiSpacing.medium),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            modifier = Modifier
                .fillMaxWidth()
                .padding(ShoppiSpacing.medium),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Debit",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = Money(totals.debitPaise).formatInr(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.testTag("daybookTotalsDebit"),
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "Credit",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = Money(totals.creditPaise).formatInr(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.testTag("daybookTotalsCredit"),
                )
            }
        }
    }
}

@Composable
private fun DaybookListContent(
    query: DaybookQuery,
    pagingItems: LazyPagingItems<DaybookEntry>,
    listState: LazyListState,
    onOpenInvoice: (String) -> Unit,
    onOpenReceipt: (String) -> Unit,
    onViewAllDates: () -> Unit,
    onClearFilters: () -> Unit,
) {
    val refresh = pagingItems.loadState.refresh
    when {
        refresh is LoadState.Loading && pagingItems.itemCount == 0 -> {
            ShoppiLoadingState(
                message = "Loading daybook vouchers\u2026",
                modifier = Modifier.fillMaxSize(),
            )
        }
        refresh is LoadState.Error && pagingItems.itemCount == 0 -> {
            ShoppiErrorState(
                title = "Failed to load daybook",
                message = "The daybook could not be loaded. Please try again.",
                onRetry = { pagingItems.refresh() },
                modifier = Modifier.fillMaxSize(),
            )
        }
        pagingItems.itemCount == 0 -> {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("daybookEmptyState"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ShoppiEmptyState(
                    title = "No Vouchers Found",
                    message = emptyStateMessage(query),
                    actionText = "View All Dates",
                    onAction = onViewAllDates,
                )
                ShoppiTextButton(
                    text = "Clear filters",
                    onClick = onClearFilters,
                )
            }
        }
        else -> {
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("daybookList"),
            ) {
                items(
                    count = pagingItems.itemCount,
                    key = pagingItems.itemKey { it.id },
                    contentType = pagingItems.itemContentType { "daybookRow" },
                ) { index ->
                    val entry = pagingItems[index]
                    if (entry != null) {
                        DaybookRow(
                            entry = entry,
                            onClick = {
                                val invoiceId = entry.invoiceId
                                val receiptId = entry.receiptId
                                when {
                                    invoiceId != null -> onOpenInvoice(invoiceId)
                                    receiptId != null -> onOpenReceipt(receiptId)
                                }
                            },
                        )
                    }
                }
                val append = pagingItems.loadState.append
                when {
                    append is LoadState.Loading -> {
                        item {
                            ShoppiPaginationFooter(state = ShoppiPaginationState.Loading)
                        }
                    }
                    append is LoadState.Error -> {
                        item {
                            ShoppiPaginationFooter(
                                state = ShoppiPaginationState.Error(),
                                onRetry = { pagingItems.retry() },
                            )
                        }
                    }
                    append is LoadState.NotLoading &&
                        append.endOfPaginationReached && pagingItems.itemCount > 0 -> {
                        item {
                            ShoppiPaginationFooter(state = ShoppiPaginationState.EndReached)
                        }
                    }
                }
            }
        }
    }
}

/** Web empty-state range summary plus the active-filter line. */
private fun emptyStateMessage(query: DaybookQuery): String {
    val fromLabel = query.fromIso?.takeIf { it.isNotEmpty() } ?: "all dates"
    val toLabel = query.toIso?.takeIf { it.isNotEmpty() } ?: "all dates"
    val base = "No matching transactions in $fromLabel \u2013 $toLabel. " +
        "Try widening the date range or clearing the filters."
    val parts = listOfNotNull(
        query.trimmedSearch.takeIf { it.isNotEmpty() },
        if (query.type != DaybookTypeFilter.ALL) {
            query.type.name.lowercase()
        } else {
            null
        },
        query.fromIso?.takeIf { it.isNotEmpty() }?.let { "From $it" },
        query.toIso?.takeIf { it.isNotEmpty() }?.let { "To $it" },
    )
    return if (parts.isEmpty()) base else base + "\n" + parts.joinToString(" \u00B7 ")
}

@Composable
private fun DaybookRow(
    entry: DaybookEntry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasTarget = entry.invoiceId != null || entry.receiptId != null
    ShoppiCard(
        onClick = if (hasTarget) onClick else null,
        modifier = modifier
            .fillMaxWidth()
            .testTag("daybookRow-" + entry.id),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            modifier = Modifier
                .fillMaxWidth()
                .padding(ShoppiSpacing.medium),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                ) {
                    ShoppiBadge(
                        text = entry.voucherType,
                        tone = voucherTypeTone(entry.voucherType),
                    )
                    Text(
                        text = entry.voucherNumber,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                    )
                    if (isImported(entry)) {
                        ShoppiBadge(
                            text = "Imported from Tally",
                            tone = ShoppiBadgeTone.Neutral,
                        )
                    }
                }
                Text(
                    text = entry.partyName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = ShoppiSpacing.extraSmall),
                )
                Text(
                    text = listOfNotNull(
                        entry.particulars.takeIf { it.isNotEmpty() },
                        daybookPaymentMode(entry),
                    ).joinToString(" \u00B7 "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = ShoppiSpacing.extraSmall),
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = daybookDisplayDate(entry.dateIso),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    text = "Debit",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = ShoppiSpacing.extraSmall),
                )
                Text(
                    text = debitPaise(entry)?.let { Money(it).formatInr() } ?: "\u2014",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.End,
                )
                Text(
                    text = "Credit",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = ShoppiSpacing.extraSmall),
                )
                Text(
                    text = creditPaise(entry)?.let { Money(it).formatInr() } ?: "\u2014",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}

/** DS badge tones per voucher type (web `voucherPillClass` analogue). */
private fun voucherTypeTone(voucherType: String): ShoppiBadgeTone = when (voucherType) {
    "Sales" -> ShoppiBadgeTone.Success
    "Receipt" -> ShoppiBadgeTone.Info
    "Purchase" -> ShoppiBadgeTone.Warning
    else -> ShoppiBadgeTone.Neutral
}

/**
 * ISO date -> UTC epoch millis for the M3 picker (receipts
 * precedent: `LocalDate.parse(iso).toEpochDay() * MS_PER_DAY`);
 * the picker returns UTC millis, read back with
 * `LocalDate.ofEpochDay(millis / MS_PER_DAY)` — no timezone shift.
 */
private fun isoToUtcMillis(iso: String): Long? = try {
    LocalDate.parse(iso).toEpochDay() * MS_PER_DAY
} catch (e: DateTimeParseException) {
    null
}
