package com.shoppi.feature.parties.customers

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.shoppiMinTouchTarget
import com.shoppi.designsystem.components.shoppiPoliteLiveRegion
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiSectionHeader
import com.shoppi.designsystem.theme.ShoppiMonoTextStyle
import com.shoppi.designsystem.theme.withShoppiMono
import com.shoppi.designsystem.theme.ShoppiSpacing
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val EMPTY_VALUE = "\u2014"

/**
 * Customer detail pane (spec section 5.1): header name + B2B/B2C
 * badge + state badge, profile rows (phone with tel: action,
 * email with mailto:, sanitized address + city, GSTIN mono with
 * an em dash when absent), and the Outstanding card splitting
 * Opening due / Invoice due (derived 0 pre-M11) / Total
 * outstanding, with the opening date+note line when set.
 * Actions (Task 6): Edit customer (shown when [onEditCustomer]
 * is wired) and Edit opening debt (admin only - shown only when
 * [canEditOpeningDebt] and [onEditOpeningDebt] are set). Receive
 * payment (M13 Task 7, spec section 8) shows when
 * [canReceivePayment] (BILLING, VM-exposed) and hands the party
 * id to the host callback. Statement (M14 Task 9, spec Dv12)
 * hands the party id to [onOpenStatement], landing straight on
 * the statement preview via the shell mediator.
 * Purchase history (M11 Task 9): the selected customer's
 * invoices (repository-ordered, newest first) under the shared
 * spend predicate; a row taps through [onOpenInvoice] only when
 * the host wires it - null renders plain non-tappable rows.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomerDetailScreen(
    summary: CustomerDebtSummary?,
    loading: Boolean,
    error: String?,
    onClose: (() -> Unit)?,
    modifier: Modifier = Modifier,
    canEditOpeningDebt: Boolean = false,
    onEditCustomer: (() -> Unit)? = null,
    onEditOpeningDebt: (() -> Unit)? = null,
    canReceivePayment: Boolean = false,
    onReceivePayment: (String) -> Unit = {},
    onOpenStatement: (String) -> Unit = {},
    purchaseHistory: List<InvoiceListRow> = emptyList(),
    purchaseHistoryLoading: Boolean = false,
    purchaseHistoryError: String? = null,
    onOpenInvoice: ((invoiceId: String) -> Unit)? = null,
    scrollState: ScrollState = rememberScrollState(),
) {
    if (summary == null) {
        if (loading) {
            ShoppiLoadingState(
                message = "Loading...",
                modifier = modifier.fillMaxSize().testTag("customerDetailLoading"),
            )
        } else if (error != null) {
            Column(modifier = modifier.fillMaxSize().padding(ShoppiSpacing.large)) {
                DetailHeaderRow(onClose = onClose) {
                    Text(
                        text = "Customer details",
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("customerDetailError").shoppiPoliteLiveRegion(),
                )
            }
        }
        return
    }

    val context = LocalContext.current
    val sanitizedAddress = sanitizeAddress(summary.address)
    val addressLine = listOfNotNull(
        sanitizedAddress.takeIf { it != EMPTY_VALUE },
        summary.city?.takeIf { it.isNotBlank() },
    ).joinToString(", ").ifEmpty { EMPTY_VALUE }
    val stateLabel = summary.state?.let { state ->
        if (summary.stateCode.isNullOrBlank()) state else "$state (${summary.stateCode})"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(vertical = ShoppiSpacing.large),
    ) {
        DetailHeaderRow(onClose = onClose) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = summary.name,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag("customerDetailName"),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                    modifier = Modifier.padding(top = ShoppiSpacing.small),
                ) {
                    CustomerTypeBadge(
                        gstin = summary.gstin,
                        modifier = Modifier.semantics(mergeDescendants = true) {},
                    )
                    if (stateLabel != null) {
                        ShoppiBadge(
                            text = stateLabel,
                            modifier = Modifier
                                .testTag("customerDetailStateBadge")
                                .semantics(mergeDescendants = true) {},
                        )
                    }
                }
            }
        }

        ShoppiSectionHeader(title = "Contact")

        DetailRow(
            label = "Phone",
            value = summary.phone ?: EMPTY_VALUE,
            valueTestTag = "customerDetailPhone",
            mono = true,
            onClick = summary.phone?.let { phone ->
                {
                    try {
                        context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
                    } catch (e: ActivityNotFoundException) {
                        // No dialer on this device: the row stays readable.
                    }
                }
            },
        )
        DetailRow(
            label = "Email",
            value = summary.email ?: EMPTY_VALUE,
            valueTestTag = "customerDetailEmail",
            onClick = summary.email?.let { email ->
                {
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$email")),
                        )
                    } catch (e: ActivityNotFoundException) {
                        // No mail app on this device: the row stays readable.
                    }
                }
            },
        )
        DetailRow(label = "Address", value = addressLine, valueTestTag = "customerDetailAddress")
        DetailRow(
            label = "GSTIN",
            value = summary.gstin ?: EMPTY_VALUE,
            valueTestTag = "customerDetailGstin",
            mono = true,
        )

        ShoppiSectionHeader(
            title = "Outstanding",
            modifier = Modifier.padding(top = ShoppiSpacing.large),
        )
        ShoppiCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                modifier = Modifier.padding(ShoppiSpacing.large),
            ) {
                OutstandingRow(
                    label = "Opening due",
                    amountPaise = summary.openingDuePaise,
                    amountTestTag = "outstandingOpeningDue",
                )
                OutstandingRow(
                    label = "Invoice due",
                    amountPaise = summary.invoiceDebtPaise,
                    amountTestTag = "outstandingInvoiceDue",
                )
                HorizontalDivider()
                OutstandingRow(
                    label = "Total outstanding",
                    amountPaise = summary.totalDebtPaise,
                    amountTestTag = "outstandingTotal",
                    emphasized = true,
                )
                if (summary.openingBalanceDate != null || summary.openingBalanceNote != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("customerOpeningLine"),
                    ) {
                        summary.openingBalanceDate?.let { date ->
                            Text(
                                text = "Opening balance as of $date",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        summary.openingBalanceNote?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        PurchaseHistorySection(
            history = purchaseHistory,
            total = summary.orderCount,
            loading = purchaseHistoryLoading,
            error = purchaseHistoryError,
            onOpenInvoice = onOpenInvoice,
        )

        val showEditCustomer = onEditCustomer != null
        val showEditOpeningDebt = canEditOpeningDebt && onEditOpeningDebt != null
        val showReceivePayment = canReceivePayment
        // Not gated on the flags above: Statement (M14) is open to
        // both roles (the shell LEDGERS gate), so the column always
        // renders with at least the statement action beside
        // Receive/Edit.
        Column(
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = ShoppiSpacing.large),
        ) {
            if (showReceivePayment) {
                ShoppiButton(
                    text = "Receive payment",
                    onClick = { onReceivePayment(summary.partyId) },
                    modifier = Modifier.fillMaxWidth().testTag("receivePaymentButton"),
                )
            }
            ShoppiOutlinedButton(
                text = "Statement",
                onClick = { onOpenStatement(summary.partyId) },
                modifier = Modifier.fillMaxWidth().testTag("customerStatementButton"),
            )
            if (showEditCustomer) {
                ShoppiButton(
                    text = "Edit customer",
                    onClick = onEditCustomer,
                    modifier = Modifier.fillMaxWidth().testTag("editCustomerButton"),
                )
            }
            if (showEditOpeningDebt) {
                ShoppiOutlinedButton(
                    text = "Edit opening debt",
                    onClick = onEditOpeningDebt,
                    modifier = Modifier.fillMaxWidth().testTag("editOpeningDebtButton"),
                )
            }
        }
    }
}

@Composable
private fun DetailHeaderRow(
    onClose: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        modifier = Modifier.fillMaxWidth().padding(bottom = ShoppiSpacing.small),
    ) {
        content()
        if (onClose != null) {
            ShoppiIconButton(
                icon = ShoppiIcons.Close,
                contentDescription = "Close customer details",
                onClick = onClose,
                modifier = Modifier.testTag("customerDetailCloseButton"),
            )
        }
    }
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
    valueTestTag: String,
    mono: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = ShoppiSpacing.small)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = if (mono) {
                ShoppiMonoTextStyle
            } else {
                MaterialTheme.typography.bodyLarge
            },
            color = if (onClick != null) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier
                .testTag(valueTestTag)
                .then(
                    if (onClick != null) {
                        Modifier
                            .clickable(role = Role.Button) { onClick() }
                            .shoppiMinTouchTarget()
                    } else {
                        Modifier
                    },
                ),
        )
    }
}

@Composable
private fun OutstandingRow(
    label: String,
    amountPaise: Long,
    amountTestTag: String,
    emphasized: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            style = if (emphasized) {
                MaterialTheme.typography.titleSmall
            } else {
                MaterialTheme.typography.bodyMedium
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = formatOutstandingPaise(amountPaise),
            style = (if (emphasized) {
                MaterialTheme.typography.titleMedium
            } else {
                MaterialTheme.typography.bodyLarge
            }).withShoppiMono(),
            modifier = Modifier.testTag(amountTestTag),
        )
    }
}

// Purchase-history date display mirrors the invoices list
// formatter (feature/invoices InvoiceListScreen): strict ISO in,
// d-MMM-yy out, raw text on parse failure. Duplicated locally
// because feature modules never depend on each other.
private val purchaseHistoryDateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d-MMM-yy", Locale.ENGLISH)

internal fun formatPurchaseHistoryDate(iso: String): String =
    try {
        LocalDate.parse(iso, DateTimeFormatter.ISO_LOCAL_DATE)
            .format(purchaseHistoryDateFormatter)
    } catch (e: Exception) {
        iso
    }

// Derived-status pill mapping mirrors the invoices list row
// (spec Dv10): text always accompanies color.
internal fun purchaseHistoryStatusLabel(status: PaymentStatus): String = when (status) {
    PaymentStatus.PAID -> "Paid"
    PaymentStatus.PARTIAL -> "Partial"
    PaymentStatus.UNPAID -> "Unpaid"
}

internal fun purchaseHistoryStatusTone(status: PaymentStatus): ShoppiBadgeTone = when (status) {
    PaymentStatus.PAID -> ShoppiBadgeTone.Success
    PaymentStatus.PARTIAL -> ShoppiBadgeTone.Warning
    PaymentStatus.UNPAID -> ShoppiBadgeTone.Error
}

internal fun purchaseHistoryStatusIcon(status: PaymentStatus) = when (status) {
    PaymentStatus.PAID -> ShoppiIcons.Check
    PaymentStatus.PARTIAL -> ShoppiIcons.Info
    PaymentStatus.UNPAID -> ShoppiIcons.Error
}

/**
 * Purchase history section (M11 spec section 11): invoice rows
 * newest first as supplied by the ViewModel. Loading, failure,
 * and empty states each own a tag; rows are tappable only when
 * [onOpenInvoice] is wired by the host (Task 10 lands the
 * production callback; until then rows render plain).
 */
@Composable
private fun PurchaseHistorySection(
    history: List<InvoiceListRow>,
    total: Int,
    loading: Boolean,
    error: String?,
    onOpenInvoice: ((invoiceId: String) -> Unit)?,
) {
    ShoppiSectionHeader(
        title = if (total > history.size && history.isNotEmpty()) {
            "Purchase history (latest ${history.size} of $total)"
        } else "Purchase history",
        modifier = Modifier.padding(top = ShoppiSpacing.large),
    )
    when {
        loading -> {
            Text(
                text = "Loading purchase history...",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = ShoppiSpacing.small)
                    .testTag("purchaseHistoryLoading"),
            )
        }
        error != null -> {
            Text(
                text = error,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = ShoppiSpacing.small)
                    .testTag("purchaseHistoryError"),
            )
        }
        history.isEmpty() -> {
            Text(
                text = "No purchases yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = ShoppiSpacing.small)
                    .testTag("purchaseHistoryEmpty"),
            )
        }
        else -> {
            Column(
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                modifier = Modifier.fillMaxWidth().padding(top = ShoppiSpacing.small),
            ) {
                history.forEach { row ->
                    PurchaseHistoryRow(row = row, onOpenInvoice = onOpenInvoice)
                }
            }
        }
    }
}

@Composable
private fun PurchaseHistoryRow(
    row: InvoiceListRow,
    onOpenInvoice: ((invoiceId: String) -> Unit)?,
) {
    ShoppiCard(
        onClick = onOpenInvoice?.let { callback -> { callback(row.id) } },
        modifier = Modifier.fillMaxWidth().testTag("purchaseHistoryRow-" + row.id),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            modifier = Modifier.fillMaxWidth().padding(ShoppiSpacing.medium),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.invoiceNo,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.testTag("purchaseHistoryNumber-" + row.id),
                )
                Text(
                    text = formatPurchaseHistoryDate(row.invoiceDateIso),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("purchaseHistoryDate-" + row.id),
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = formatOutstandingPaise(row.grandTotalPaise),
                    style = ShoppiMonoTextStyle,
                    modifier = Modifier.testTag("purchaseHistoryTotal-" + row.id),
                )
                ShoppiBadge(
                    text = purchaseHistoryStatusLabel(row.paymentStatus),
                    tone = purchaseHistoryStatusTone(row.paymentStatus),
                    leadingIcon = purchaseHistoryStatusIcon(row.paymentStatus),
                    modifier = Modifier
                        .padding(top = ShoppiSpacing.extraSmall)
                        .testTag("purchaseHistoryStatus-" + row.id),
                )
            }
        }
    }
}
