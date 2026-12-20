package com.shoppi.feature.purchaseorders.list

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import com.shoppi.data.party.SupplierListItem
import com.shoppi.data.purchase.PurchaseOrderListItem
import com.shoppi.data.purchase.PurchaseOrderStats
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiChip
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiPaginationFooter
import com.shoppi.designsystem.components.ShoppiPaginationState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.purchase.PurchaseOrderFilters
import com.shoppi.model.purchase.PurchaseOrderStatus
import com.shoppi.model.purchase.activePurchaseOrderFilterCount
import com.shoppi.model.purchase.formatPurchaseOrderAmount
import com.shoppi.model.purchase.formatPurchaseOrderDate
import com.shoppi.model.purchase.formatPurchaseOrderDateMillis
import com.shoppi.model.purchase.isExpectedOverdue
import com.shoppi.model.purchase.label
import java.time.LocalDate
import java.time.format.DateTimeParseException

/** Matches the shell/DS medium breakpoint (ShoppiShell.kt, daybook). */
private val PurchaseOrdersMediumBreakpoint = 600.dp

private const val MS_PER_DAY = 86_400_000L

/**
 * Purchase-order list screen (M16 Task 6, spec Dv10 list portion;
 * web content parity in `src/routes/app.purchase-orders.tsx`,
 * `POSummaryStats.tsx`, `PurchaseOrdersFilters.tsx`,
 * `PurchaseOrdersTable.tsx` — presentation is native M3/DS, no
 * web layout copied): title + order count, stats pills over the
 * FILTERED set (Total / Submitted+value / Received+value /
 * Cancelled, `—` while loading), status multi-chips, supplier
 * dropdown (active suppliers only, collected by the nav host),
 * From/To M3 date fields with clear buttons, active-filter
 * count badge, and PO cards (PO#, supplier, status badge, item
 * count, total, Expected + Overdue tag for submitted-overdue,
 * Created). Empty states split filtered-vs-none with the web
 * route copy verbatim. Pull-to-refresh republishes the query so
 * paging AND the summary stats reload together.
 *
 * Epoch-millis timestamps (Created) render through
 * [formatPurchaseOrderDateMillis]; the date-only expected value
 * renders through [formatPurchaseOrderDate] (Task 1 review pin).
 *
 * [onCreatePurchaseOrder] defaults to null and the New button
 * renders only when it is non-null (and the role can manage):
 * Task 6 ships no dead button — Task 8 wires the form.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PurchaseOrdersListScreen(
    uiState: PurchaseOrdersListUiState,
    pagingItems: LazyPagingItems<PurchaseOrderListItem>,
    onFiltersChanged: (PurchaseOrderFilters) -> Unit,
    onOpenPurchaseOrder: (String) -> Unit,
    canManagePurchaseOrders: Boolean,
    suppliers: List<SupplierListItem>,
    modifier: Modifier = Modifier,
    onCreatePurchaseOrder: (() -> Unit)? = null,
    onRefresh: () -> Unit = {},
) {
    val filters = uiState.filters
    // Recomputed per recomposition (fix round 1, review minor):
    // overdue emphasis must never go stale across midnight while
    // this screen stays composed.
    val todayKey = LocalDate.now().toString()
    val listState = rememberLazyListState()

    // A filter change resets the list to the top (web resets its
    // page index on every filter change).
    LaunchedEffect(filters) {
        listState.scrollToItem(0)
    }

    fun toggleStatus(status: PurchaseOrderStatus) {
        val current = filters.statuses
        val next = if (status in current) current - status else current + status
        onFiltersChanged(filters.copy(statuses = next))
    }

    var showFromPicker by remember { mutableStateOf(false) }
    var showToPicker by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isTablet = maxWidth >= PurchaseOrdersMediumBreakpoint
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
                    text = "Purchase Orders",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag("purchaseOrdersTitle"),
                )
                Text(
                    text = uiState.stats?.let { "${it.totalCount} orders" }
                        ?: "\u2014 orders",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(start = ShoppiSpacing.small)
                        .testTag("purchaseOrdersCount"),
                )
                Spacer(modifier = Modifier.weight(1f))
                if (canManagePurchaseOrders && onCreatePurchaseOrder != null) {
                    ShoppiButton(
                        text = "New Purchase Order",
                        onClick = onCreatePurchaseOrder,
                        modifier = Modifier.testTag("purchaseOrdersNewButton"),
                    )
                }
            }

            PurchaseOrdersStatsRow(
                stats = uiState.stats,
                loading = uiState.statsLoading,
                modifier = Modifier.padding(top = ShoppiSpacing.medium),
            )

            val activeCount = activePurchaseOrderFilterCount(filters)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium),
            ) {
                Text(
                    text = "Filters",
                    style = MaterialTheme.typography.titleSmall,
                )
                if (activeCount > 0) {
                    ShoppiBadge(
                        text = activeCount.toString(),
                        tone = ShoppiBadgeTone.Info,
                        modifier = Modifier.testTag("purchaseOrdersActiveFilterCount"),
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (activeCount > 0) {
                    ShoppiTextButton(
                        text = "Clear filters",
                        onClick = { onFiltersChanged(PurchaseOrderFilters()) },
                        modifier = Modifier.testTag("purchaseOrdersClearFilters"),
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = ShoppiSpacing.small),
            ) {
                ShoppiChip(
                    label = PurchaseOrderStatus.SUBMITTED.label,
                    selected = PurchaseOrderStatus.SUBMITTED in filters.statuses,
                    onClick = { toggleStatus(PurchaseOrderStatus.SUBMITTED) },
                    modifier = Modifier.testTag("purchaseOrdersStatusSubmitted"),
                )
                ShoppiChip(
                    label = PurchaseOrderStatus.RECEIVED.label,
                    selected = PurchaseOrderStatus.RECEIVED in filters.statuses,
                    onClick = { toggleStatus(PurchaseOrderStatus.RECEIVED) },
                    modifier = Modifier.testTag("purchaseOrdersStatusReceived"),
                )
                ShoppiChip(
                    label = PurchaseOrderStatus.CANCELLED.label,
                    selected = PurchaseOrderStatus.CANCELLED in filters.statuses,
                    onClick = { toggleStatus(PurchaseOrderStatus.CANCELLED) },
                    modifier = Modifier.testTag("purchaseOrdersStatusCancelled"),
                )
            }

            val selectedSupplier = suppliers.firstOrNull {
                it.partyId == filters.supplierId
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium),
            ) {
                ShoppiDropdownField(
                    value = selectedSupplier,
                    onSelect = { supplier ->
                        onFiltersChanged(filters.copy(supplierId = supplier.partyId))
                    },
                    options = suppliers,
                    optionLabel = { it.name },
                    label = "Supplier",
                    placeholder = "All suppliers",
                    modifier = Modifier
                        .weight(1f)
                        .testTag("purchaseOrdersSupplierDropdown"),
                )
                if (!filters.supplierId.isNullOrEmpty()) {
                    ShoppiTextButton(
                        text = "Clear",
                        onClick = {
                            onFiltersChanged(filters.copy(supplierId = null))
                        },
                        modifier = Modifier.testTag("purchaseOrdersClearSupplier"),
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium),
            ) {
                ShoppiOutlinedButton(
                    text = "From: " + (filters.dateFromIso ?: "All dates"),
                    onClick = { showFromPicker = true },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("purchaseOrdersFromDate"),
                )
                if (!filters.dateFromIso.isNullOrEmpty()) {
                    ShoppiTextButton(
                        text = "Clear",
                        onClick = {
                            onFiltersChanged(filters.copy(dateFromIso = null))
                        },
                        modifier = Modifier.testTag("purchaseOrdersClearFromDate"),
                    )
                }
                ShoppiOutlinedButton(
                    text = "To: " + (filters.dateToIso ?: "All dates"),
                    onClick = { showToPicker = true },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("purchaseOrdersToDate"),
                )
                if (!filters.dateToIso.isNullOrEmpty()) {
                    ShoppiTextButton(
                        text = "Clear",
                        onClick = {
                            onFiltersChanged(filters.copy(dateToIso = null))
                        },
                        modifier = Modifier.testTag("purchaseOrdersClearToDate"),
                    )
                }
            }

            uiState.error?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.small)
                        .testTag("purchaseOrdersStatsError"),
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium),
            ) {
                val refreshing =
                    pagingItems.loadState.refresh is LoadState.Loading &&
                        pagingItems.itemCount > 0
                PullToRefreshBox(
                    isRefreshing = refreshing,
                    onRefresh = {
                        // C10: republish the query — this creates a
                        // fresh Pager (list) AND re-runs the summary
                        // loader, so both stay in sync after a pull.
                        onRefresh()
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("purchaseOrdersPullRefresh"),
                ) {
                    PurchaseOrdersListContent(
                        filters = filters,
                        pagingItems = pagingItems,
                        listState = listState,
                        todayKey = todayKey,
                        onOpenPurchaseOrder = onOpenPurchaseOrder,
                        onClearFilters = {
                            onFiltersChanged(PurchaseOrderFilters())
                        },
                        canManagePurchaseOrders = canManagePurchaseOrders,
                        onCreatePurchaseOrder = onCreatePurchaseOrder,
                    )
                }
            }
        }

        if (showFromPicker) {
            val datePickerState = rememberDatePickerState(
                initialSelectedDateMillis =
                    filters.dateFromIso?.let { isoToUtcMillis(it) },
            )
            DatePickerDialog(
                onDismissRequest = { showFromPicker = false },
                confirmButton = {
                    TextButton(
                        onClick = {
                            datePickerState.selectedDateMillis?.let { millis ->
                                onFiltersChanged(
                                    filters.copy(
                                        dateFromIso =
                                            LocalDate.ofEpochDay(
                                                millis / MS_PER_DAY,
                                            ).toString(),
                                    ),
                                )
                            }
                            showFromPicker = false
                        },
                        modifier = Modifier
                            .testTag("purchaseOrdersFromDatePickerConfirmButton"),
                    ) {
                        Text(text = "OK")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showFromPicker = false }) {
                        Text(text = "Cancel")
                    }
                },
                modifier = Modifier.testTag("purchaseOrdersFromDatePickerDialog"),
            ) {
                DatePicker(state = datePickerState)
            }
        }

        if (showToPicker) {
            val datePickerState = rememberDatePickerState(
                initialSelectedDateMillis =
                    filters.dateToIso?.let { isoToUtcMillis(it) },
            )
            DatePickerDialog(
                onDismissRequest = { showToPicker = false },
                confirmButton = {
                    TextButton(
                        onClick = {
                            datePickerState.selectedDateMillis?.let { millis ->
                                onFiltersChanged(
                                    filters.copy(
                                        dateToIso =
                                            LocalDate.ofEpochDay(
                                                millis / MS_PER_DAY,
                                            ).toString(),
                                    ),
                                )
                            }
                            showToPicker = false
                        },
                        modifier = Modifier
                            .testTag("purchaseOrdersToDatePickerConfirmButton"),
                    ) {
                        Text(text = "OK")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showToPicker = false }) {
                        Text(text = "Cancel")
                    }
                },
                modifier = Modifier.testTag("purchaseOrdersToDatePickerDialog"),
            ) {
                DatePicker(state = datePickerState)
            }
        }
    }
}

/**
 * Stats pills over the FILTERED set (web `POSummaryStats`
 * content): Total / Submitted (+value) / Received (+value) /
 * Cancelled, `—` while loading.
 */
@Composable
private fun PurchaseOrdersStatsRow(
    stats: PurchaseOrderStats?,
    loading: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        modifier = modifier.fillMaxWidth(),
    ) {
        PurchaseOrdersStatPill(
            label = "Total",
            value = if (loading || stats == null) "\u2014" else stats.totalCount.toString(),
            valueTag = "purchaseOrdersStatTotal",
            subValue = null,
            subTag = null,
            modifier = Modifier.weight(1f),
        )
        PurchaseOrdersStatPill(
            label = PurchaseOrderStatus.SUBMITTED.label,
            value = if (loading || stats == null) "\u2014" else stats.submittedCount.toString(),
            valueTag = "purchaseOrdersStatSubmitted",
            subValue = if (loading || stats == null) {
                "\u2014"
            } else {
                formatPurchaseOrderAmount(stats.submittedTotalPaise)
            },
            subTag = "purchaseOrdersStatSubmittedValue",
            modifier = Modifier.weight(1f),
        )
        PurchaseOrdersStatPill(
            label = PurchaseOrderStatus.RECEIVED.label,
            value = if (loading || stats == null) "\u2014" else stats.receivedCount.toString(),
            valueTag = "purchaseOrdersStatReceived",
            subValue = if (loading || stats == null) {
                "\u2014"
            } else {
                formatPurchaseOrderAmount(stats.receivedTotalPaise)
            },
            subTag = "purchaseOrdersStatReceivedValue",
            modifier = Modifier.weight(1f),
        )
        PurchaseOrdersStatPill(
            label = PurchaseOrderStatus.CANCELLED.label,
            value = if (loading || stats == null) "\u2014" else stats.cancelledCount.toString(),
            valueTag = "purchaseOrdersStatCancelled",
            subValue = null,
            subTag = null,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun PurchaseOrdersStatPill(
    label: String,
    value: String,
    valueTag: String,
    subValue: String?,
    subTag: String?,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ShoppiSpacing.medium),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag(valueTag),
            )
            if (subTag != null) {
                Text(
                    text = subValue ?: "\u2014",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(subTag),
                )
            } else {
                // Invisible placeholder row keeps pill heights equal
                // (web POSummaryStats invisible `—` line).
                Text(
                    text = "\u2014",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Transparent,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun PurchaseOrdersListContent(
    filters: PurchaseOrderFilters,
    pagingItems: LazyPagingItems<PurchaseOrderListItem>,
    listState: LazyListState,
    todayKey: String,
    onOpenPurchaseOrder: (String) -> Unit,
    onClearFilters: () -> Unit,
    canManagePurchaseOrders: Boolean,
    onCreatePurchaseOrder: (() -> Unit)?,
) {
    val refresh = pagingItems.loadState.refresh
    when {
        refresh is LoadState.Loading && pagingItems.itemCount == 0 -> {
            ShoppiLoadingState(
                message = "Loading purchase orders\u2026",
                modifier = Modifier.fillMaxSize(),
            )
        }
        refresh is LoadState.Error && pagingItems.itemCount == 0 -> {
            ShoppiErrorState(
                title = "Failed to load purchase orders",
                message = "Your purchase orders could not be loaded. Please try again.",
                onRetry = { pagingItems.refresh() },
                modifier = Modifier.fillMaxSize(),
            )
        }
        pagingItems.itemCount == 0 -> {
            // Split empty states (web `app.purchase-orders.tsx`
            // route empties verbatim): filters active -> no matches
            // for the filters; otherwise no POs at all. The
            // imported-history sentence variant is deferred to M26
            // (no imported tab in M16, spec section 2).
            val filtersActive = activePurchaseOrderFilterCount(filters) > 0
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("purchaseOrdersEmptyState"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (filtersActive) {
                    ShoppiEmptyState(
                        title = "No purchase orders match these filters",
                        message = "Try clearing the filters to see all purchase orders.",
                        icon = ShoppiIcons.Assignment,
                        actionText = "Clear filters",
                        onAction = onClearFilters,
                    )
                } else {
                    val showCreate =
                        canManagePurchaseOrders && onCreatePurchaseOrder != null
                    ShoppiEmptyState(
                        title = "No purchase orders created",
                        message = "Create your first purchase order to track " +
                            "inventory procurement from your suppliers.",
                        icon = ShoppiIcons.Assignment,
                        actionText = if (showCreate) "New Purchase Order" else null,
                        onAction = { onCreatePurchaseOrder?.invoke() },
                    )
                }
            }
        }
        else -> {
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("purchaseOrdersList"),
            ) {
                items(
                    count = pagingItems.itemCount,
                    key = pagingItems.itemKey { it.id },
                    contentType = pagingItems.itemContentType { "purchaseOrderRow" },
                ) { index ->
                    val item = pagingItems[index]
                    if (item != null) {
                        PurchaseOrderRow(
                            item = item,
                            todayKey = todayKey,
                            onClick = { onOpenPurchaseOrder(item.id) },
                        )
                    }
                }
                val append = pagingItems.loadState.append
                when {
                    append is LoadState.Loading -> {
                        item {
                            ShoppiPaginationFooter(
                                state = ShoppiPaginationState.Loading,
                            )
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
                            ShoppiPaginationFooter(
                                state = ShoppiPaginationState.EndReached,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PurchaseOrderRow(
    item: PurchaseOrderListItem,
    todayKey: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val overdue = item.status == PurchaseOrderStatus.SUBMITTED &&
        isExpectedOverdue(item.expectedDeliveryDateIso, todayKey)
    ShoppiCard(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .testTag("purchaseOrderRow-" + item.id),
    ) {
        Column(
            modifier = Modifier.padding(ShoppiSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            ) {
                Text(
                    text = item.poNumber,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                )
                ShoppiBadge(
                    text = item.status.label,
                    tone = purchaseOrderStatusTone(item.status),
                )
                if (overdue) {
                    ShoppiBadge(
                        text = "Overdue",
                        tone = ShoppiBadgeTone.Error,
                        modifier = Modifier
                            .testTag("purchaseOrderOverdue-" + item.id),
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = formatPurchaseOrderAmount(item.totalCostPaise),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.End,
                )
            }
            Text(
                text = item.supplierName.ifEmpty { "\u2014" },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${item.itemCount} items",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Expected " +
                        formatPurchaseOrderDate(item.expectedDeliveryDateIso),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Created " +
                        formatPurchaseOrderDateMillis(item.createdAtMillis),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** DS badge tones per PO status (web status-class analogue). */
private fun purchaseOrderStatusTone(status: PurchaseOrderStatus): ShoppiBadgeTone =
    when (status) {
        PurchaseOrderStatus.SUBMITTED -> ShoppiBadgeTone.Warning
        PurchaseOrderStatus.RECEIVED -> ShoppiBadgeTone.Success
        PurchaseOrderStatus.CANCELLED -> ShoppiBadgeTone.Neutral
    }

/**
 * ISO date -> UTC epoch millis for the M3 picker (daybook
 * precedent): the picker returns UTC millis, read back with
 * `LocalDate.ofEpochDay(millis / MS_PER_DAY)` — no timezone shift.
 */
private fun isoToUtcMillis(iso: String): Long? = try {
    LocalDate.parse(iso).toEpochDay() * MS_PER_DAY
} catch (e: DateTimeParseException) {
    null
}
