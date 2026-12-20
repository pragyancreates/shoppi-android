package com.shoppi.feature.invoices.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.data.invoice.InvoiceRepository
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiConfirmDialog
import com.shoppi.designsystem.components.ShoppiDestructiveButton
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.feature.invoices.list.InvoiceMediumBreakpoint
import com.shoppi.feature.invoices.list.formatInvoiceDate
import com.shoppi.feature.invoices.list.invoiceStatusIcon
import com.shoppi.feature.invoices.list.invoiceStatusTone
import com.shoppi.feature.invoices.list.paymentStatusLabel
import com.shoppi.model.Money
import com.shoppi.model.auth.Role

/**
 * Invoice detail screen (spec section 12.3): snapshot seller and
 * buyer blocks, number/date/terms, derived-status pill (icon +
 * text, never color-alone) with amount paid/balance, stored
 * lines with serials and service notes, stored-head totals and
 * the rate summary derived from the stored heads, round-off.
 * Delete is visible only when the ViewModel reports the
 * DELETE_INVOICE right (role passed by the host; the repository
 * re-checks) and confirms with a stock-restored warning; failures
 * render in-sheet. The header Print / Share button (visible
 * whenever the detail is loaded, no permission gate) opens the
 * M12 document preview via [onPrintPreview].
 */
@Composable
fun InvoiceDetailScreen(
    viewModel: InvoiceDetailViewModel,
    onOpenCustomer: (String) -> Unit,
    onDeleted: () -> Unit,
    onBack: () -> Unit,
    onPrintPreview: () -> Unit,
    onReceivePayment: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val detail = state.detail

    LaunchedEffect(state.deleted) {
        if (state.deleted) onDeleted()
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val screenPadding = if (maxWidth >= InvoiceMediumBreakpoint) {
            ShoppiSpacing.screenHorizontalTablet
        } else {
            ShoppiSpacing.screenHorizontalPhone
        }
        Column(modifier = Modifier.fillMaxSize()) {
            // Task C12: the delete error is pinned OUTSIDE the scrollable
            // detail so it stays in the viewport and is announced as an
            // assertive live region (web `toast.error` parity). It no
            // longer hides at the top after the user scrolls to Delete.
            if (state.deleteError != null) {
                ShoppiCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = screenPadding)
                        .padding(top = ShoppiSpacing.medium)
                        .semantics { liveRegion = LiveRegionMode.Assertive }
                        .testTag("deleteErrorCard"),
                ) {
                    Text(
                        text = state.deleteError.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(ShoppiSpacing.medium),
                    )
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    state.loading && detail == null -> {
                        ShoppiLoadingState(
                            message = "Loading invoice...",
                            modifier = Modifier.fillMaxSize().testTag("detailLoading"),
                        )
                    }
                    state.notFound || detail == null -> {
                        if (state.loadError != null) {
                            ShoppiErrorState(
                                title = "Failed to load invoice",
                                message = state.loadError.orEmpty(),
                                onRetry = { viewModel.retry() },
                                modifier = Modifier.fillMaxSize().testTag("detailLoadError"),
                            )
                        } else {
                            ShoppiEmptyState(
                                title = "Invoice not found",
                                message = "This invoice may have been deleted.",
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(screenPadding)
                                    .testTag("detailNotFound"),
                            )
                        }
                    }
                    else -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = screenPadding),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = ShoppiSpacing.medium),
                            ) {
                                ShoppiTextButton(
                                    text = "Back",
                                    onClick = onBack,
                                    modifier = Modifier.testTag("detailBackButton"),
                                )
                                Text(
                                    text = detail.invoice.invoiceNo,
                                    style = MaterialTheme.typography.titleLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                ShoppiBadge(
                                    text = paymentStatusLabel(detail.invoice.paymentStatus),
                                    tone = invoiceStatusTone(detail.invoice.paymentStatus),
                                    leadingIcon = invoiceStatusIcon(detail.invoice.paymentStatus),
                                    modifier = Modifier.testTag("detailStatusPill"),
                                )
                                ShoppiButton(
                                    text = "Print / Share",
                                    onClick = onPrintPreview,
                                    leadingIcon = ShoppiIcons.Print,
                                    modifier = Modifier
                                        .padding(start = ShoppiSpacing.small)
                                        .testTag("detailPrintButton"),
                                )
                            }

                            Row(modifier = Modifier.padding(top = ShoppiSpacing.extraSmall)) {
                                Text(
                                    text = formatInvoiceDate(detail.invoice.invoiceDateIso),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = detail.paymentTerms,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = ShoppiSpacing.small),
                                )
                            }

                            // M23 Wave #4 (spec 6.5/C9): Edit number is available only
                            // for locally-only invoices (pending create op / collision
                            // conflict); hidden for already-synced invoices.
                            if (state.canEditNumber) {
                                ShoppiOutlinedButton(
                                    text = "Edit number",
                                    onClick = { viewModel.requestEditNumber() },
                                    modifier = Modifier
                                        .padding(top = ShoppiSpacing.small)
                                        .testTag("editInvoiceNumberButton"),
                                )
                            }
                            state.editNumberNotice?.let { notice ->
                                Text(
                                    text = notice,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .padding(top = ShoppiSpacing.extraSmall)
                                        .testTag("editNumberNotice"),
                                )
                            }

                            DetailSectionCard(
                                title = "Sold by",
                                tag = "sellerBlock",
                            ) {
                                Text(
                                    text = detail.sellerName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (detail.sellerGstin.isNotBlank()) {
                                    Text(
                                        text = "GSTIN " + detail.sellerGstin,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                                detail.sellerAddressLines.forEach { line ->
                                    Text(
                                        text = line,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (detail.sellerStateName.isNotBlank()) {
                                    Text(
                                        text = detail.sellerStateName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            DetailSectionCard(
                                title = "Billed to",
                                tag = "buyerBlock",
                            ) {
                                Text(
                                    text = detail.buyer.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (detail.buyer.phone.isNotBlank()) {
                                    Text(text = detail.buyer.phone, style = MaterialTheme.typography.bodyMedium)
                                }
                                if (detail.buyer.address.isNotBlank()) {
                                    Text(
                                        text = detail.buyer.address,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (detail.buyer.gstin.isNotBlank()) {
                                    Text(
                                        text = "GSTIN " + detail.buyer.gstin,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                                if (detail.buyer.stateName.isNotBlank()) {
                                    Text(
                                        text = detail.buyer.stateName,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                                if (detail.buyer.placeOfSupplyName.isNotBlank()) {
                                    Text(
                                        text = "Place of supply: " + detail.buyer.placeOfSupplyName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                val partyId = detail.partyId
                                // M13 Task 7 (spec section 8, Dv11): receive-payment
                                // shortcut only when party-linked with a balance due;
                                // still party-level oldest-first, never invoice-targeted.
                                if (partyId != null && detail.invoice.balanceDuePaise > 0L) {
                                    ShoppiButton(
                                        text = "Receive payment",
                                        onClick = { onReceivePayment(partyId) },
                                        modifier = Modifier
                                            .padding(top = ShoppiSpacing.small)
                                            .testTag("receivePaymentButton"),
                                    )
                                }
                                if (partyId != null) {
                                    ShoppiButton(
                                        text = "View customer",
                                        onClick = { onOpenCustomer(partyId) },
                                        modifier = Modifier
                                            .padding(top = ShoppiSpacing.small)
                                            .testTag("viewCustomerButton"),
                                    )
                                }
                            }

                            DetailSectionCard(title = "Items") {
                                detail.lines.sortedBy { it.position }.forEach { line ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = ShoppiSpacing.small)
                                            .testTag("lineRow-" + line.id),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = line.description,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                                if (!line.modelNo.isNullOrBlank()) {
                                                    Text(
                                                        text = line.modelNo.orEmpty(),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                                Text(
                                                    text = formatStoredQuantity(line.quantityMilli) +
                                                        " " + line.unit + " \u00d7 " +
                                                        Money(line.rateInclusivePaise).formatInr(),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                )
                                                Text(
                                                    text = "GST " + line.gstRatePercent + "%",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                                if (line.serials.isNotEmpty()) {
                                                    Text(
                                                        text = "Serials",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                    line.serials.forEach { serial ->
                                                        Text(
                                                            text = serial,
                                                            style = MaterialTheme.typography.bodyMedium,
                                                        )
                                                    }
                                                }
                                                if (!line.serviceNote.isNullOrBlank()) {
                                                    Text(
                                                        text = line.serviceNote.orEmpty(),
                                                        style = MaterialTheme.typography.bodyMedium,
                                                    )
                                                }
                                            }
                                            Text(
                                                text = Money(line.lineTotalPaise).formatInr(),
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                }
                            }

                            DetailSectionCard(title = "Totals") {
                                DetailMoneyRow("Taxable", detail.taxableSubtotalPaise)
                                DetailMoneyRow("CGST", detail.cgstTotalPaise)
                                DetailMoneyRow("SGST", detail.sgstTotalPaise)
                                DetailMoneyRow("IGST", detail.igstTotalPaise)
                                state.rateSummary.forEach { row ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            text = if (row.rate != null) row.rate.toString() + "%" else "\u2014",
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = row.taxable.formatInr(),
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                        Text(
                                            text = row.cgst.formatInr(),
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.padding(start = ShoppiSpacing.small),
                                        )
                                        Text(
                                            text = row.sgst.formatInr(),
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.padding(start = ShoppiSpacing.small),
                                        )
                                        Text(
                                            text = row.igst.formatInr(),
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.padding(start = ShoppiSpacing.small),
                                        )
                                    }
                                }
                                DetailMoneyRow("Round off", detail.roundOffPaise, signed = true)
                                DetailMoneyRow("Grand total", detail.invoice.grandTotalPaise, bold = true)
                                DetailMoneyRow("Amount paid", detail.invoice.amountPaidPaise)
                                DetailMoneyRow("Balance due", detail.invoice.balanceDuePaise)
                            }

                            if (state.canDelete) {
                                ShoppiDestructiveButton(
                                    text = "Delete invoice",
                                    onClick = { viewModel.requestDelete() },
                                    enabled = !state.deleting,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = ShoppiSpacing.medium, bottom = ShoppiSpacing.large)
                                        .testTag("deleteInvoiceButton"),
                                )
                            } else {
                                Column(modifier = Modifier.padding(bottom = ShoppiSpacing.large)) {}
                            }
                        }
                    }
                }
            }
        }
    }

    if (state.showDeleteConfirm) {
        ShoppiConfirmDialog(
            title = "Delete invoice",
            message = "This invoice will be deleted and stock will be restored. " +
                "This cannot be undone.",
            confirmText = "Delete invoice",
            onConfirm = { viewModel.confirmDelete() },
            onDismiss = { viewModel.dismissDeleteConfirm() },
            modifier = Modifier.testTag("deleteConfirmDialog"),
            destructive = true,
        )
    }

    if (state.editNumberOpen) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissEditNumber() },
            modifier = Modifier.testTag("editNumberDialog"),
            title = { Text(text = "Edit invoice number") },
            text = {
                Column {
                    Text(
                        text = "Change this invoice number before it uploads. " +
                            "The other invoice on Shoppi Cloud keeps its number.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ShoppiTextField(
                        value = state.editNumberText,
                        onValueChange = { viewModel.onEditNumberChange(it) },
                        label = "Invoice number",
                        isError = state.editNumberError != null,
                        supportingText = state.editNumberError,
                        enabled = !state.editNumberSaving,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = ShoppiSpacing.small)
                            .testTag("editNumberField"),
                    )
                }
            },
            confirmButton = {
                ShoppiButton(
                    text = if (state.editNumberSaving) "Saving..." else "Save number",
                    onClick = { viewModel.confirmEditNumber() },
                    enabled = !state.editNumberSaving,
                    modifier = Modifier.testTag("editNumberSaveButton"),
                )
            },
            dismissButton = {
                ShoppiTextButton(
                    text = "Cancel",
                    onClick = { viewModel.dismissEditNumber() },
                    enabled = !state.editNumberSaving,
                    modifier = Modifier.testTag("editNumberCancelButton"),
                )
            },
            shape = MaterialTheme.shapes.large,
        )
    }
}

/**
 * Brief-signature overload (M11 Task 8): builds the detail
 * ViewModel from the repository (keyed by company + invoice) and
 * delegates. The NavHost creates the ViewModel itself and uses
 * the primary overload above.
 */
@Composable
fun InvoiceDetailScreen(
    companyId: String,
    role: Role,
    repository: InvoiceRepository,
    invoiceId: String,
    onOpenCustomer: (String) -> Unit,
    onDeleted: () -> Unit,
    onPrintPreview: () -> Unit,
    onReceivePayment: (String) -> Unit = {},
    onBack: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val viewModel: InvoiceDetailViewModel = viewModel(
        key = "invoice-detail-overload-" + companyId + "-" + invoiceId,
        factory = viewModelFactory {
            initializer {
                InvoiceDetailViewModel(repository, companyId, role, invoiceId)
            }
        },
    )
    InvoiceDetailScreen(
        viewModel = viewModel,
        onOpenCustomer = onOpenCustomer,
        onDeleted = onDeleted,
        onBack = onBack,
        onPrintPreview = onPrintPreview,
        onReceivePayment = onReceivePayment,
        modifier = modifier,
    )
}

@Composable
private fun DetailSectionCard(
    title: String,
    tag: String? = null,
    content: @Composable () -> Unit,
) {
    val tagged = if (tag != null) {
        Modifier.fillMaxWidth().padding(top = ShoppiSpacing.medium).testTag(tag)
    } else {
        Modifier.fillMaxWidth().padding(top = ShoppiSpacing.medium)
    }
    ShoppiCard(modifier = tagged) {
        Column(modifier = Modifier.padding(ShoppiSpacing.medium)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = ShoppiSpacing.small),
            )
            content()
        }
    }
}

@Composable
private fun DetailMoneyRow(label: String, paise: Long, bold: Boolean = false, signed: Boolean = false) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            style = if (bold) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (signed && paise < 0) {
                "-" + Money(-paise).formatInr()
            } else {
                Money(paise).formatInr()
            },
            style = if (bold) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

/** Stored milli-quantity as entered (2 units stored 2000 -> "2"). */
internal fun formatStoredQuantity(quantityMilli: Long): String {
    val whole = quantityMilli / 1000L
    val fraction = (quantityMilli % 1000L).toString().padStart(3, '0').trimEnd('0')
    return if (fraction.isEmpty()) whole.toString() else whole.toString() + "." + fraction
}