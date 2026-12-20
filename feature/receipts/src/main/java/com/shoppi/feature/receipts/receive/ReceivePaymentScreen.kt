package com.shoppi.feature.receipts.receive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import com.shoppi.designsystem.components.ShoppiDatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.shoppiListImePadding
import com.shoppi.designsystem.components.shoppiHeading
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiListItem
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiSearchField
import com.shoppi.designsystem.components.ShoppiSectionHeader
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.components.shoppiPoliteLiveRegion
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.Money
import com.shoppi.model.receipt.DebtKind
import java.time.LocalDate

/** Payment-mode options (web ReceiptForm.tsx select; Cash is the default). */
internal val RECEIVE_PAYMENT_MODES: List<String> = listOf("Cash", "UPI", "Bank Transfer")

private const val MS_PER_DAY = 86_400_000L
private val PaymentContentMaxWidth = 560.dp

private fun Modifier.paymentContentWidth(): Modifier = this
    .fillMaxWidth()
    .wrapContentWidth(Alignment.CenterHorizontally)
    .widthIn(max = PaymentContentMaxWidth)
    .fillMaxWidth()

/**
 * Receive-payment form screen (M13 spec section 7; web
 * src/components/invoices/ReceiptForm.tsx + SavedReceiptPanel).
 * Stateless: all behavior lives in [ReceivePaymentViewModel];
 * failures render inside the form (amountError / errorMessage),
 * never as toast-only messages. When [ReceivePaymentUiState.savedResult]
 * is set the saved panel owns the screen until Done.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReceivePaymentScreen(
    state: ReceivePaymentUiState,
    onSearchChange: (String) -> Unit,
    onCustomerSelected: (String) -> Unit,
    onCustomerCleared: () -> Unit,
    onDateChange: (String) -> Unit,
    onModeChange: (String) -> Unit,
    onAmountChange: (String) -> Unit,
    onNoteChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onPrintReceipt: (String) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val saved = state.savedResult
    if (saved != null) {
        SavedReceiptPanel(
            state = state,
            onPrintReceipt = onPrintReceipt,
            onDone = onDone,
            modifier = modifier,
        )
        return
    }

    var showDatePicker by remember { mutableStateOf(false) }

    Column(
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        modifier = modifier
            .paymentContentWidth()
            .shoppiListImePadding()
            .verticalScroll(rememberScrollState())
            .padding(ShoppiSpacing.large),
    ) {
        Text(
            text = "Receive payment",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.shoppiHeading(),
        )

        // ---- Customer ----
        ShoppiSectionHeader(title = "Customer")
        if (state.selectedPartyId != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier.fillMaxWidth(),
            ) {
                ShoppiTextField(
                    value = state.selectedPartyName.orEmpty(),
                    onValueChange = {},
                    label = "Customer",
                    readOnly = true,
                    enabled = !state.customerLocked && !state.submitting,
                    modifier = Modifier.weight(1f).testTag("receiveCustomerField"),
                )
                if (!state.customerLocked) {
                    ShoppiTextButton(
                        text = "Change",
                        onClick = onCustomerCleared,
                        enabled = !state.submitting,
                        modifier = Modifier.testTag("receiveChangeCustomerButton"),
                    )
                }
            }
        } else {
            ShoppiSearchField(
                value = state.searchText,
                onValueChange = onSearchChange,
                placeholder = "Search customer by name or phone",
                modifier = Modifier.fillMaxWidth().testTag("receiveCustomerField"),
            )
            state.customerResults.forEach { customer ->
                CustomerResultRow(
                    customer = customer,
                    onClick = if (state.submitting) null else {
                        { onCustomerSelected(customer.partyId) }
                    },
                )
            }
        }

        // ---- Date + mode ----
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            modifier = Modifier.fillMaxWidth(),
        ) {
            ShoppiTextField(
                value = state.dateIso,
                onValueChange = onDateChange,
                label = "Date",
                isError = state.dateError != null,
                supportingText = state.dateError ?: "YYYY-MM-DD",
                enabled = !state.submitting,
                modifier = Modifier.weight(1f).testTag("receiveDateField"),
            )
            ShoppiTextButton(
                text = "Pick date",
                onClick = { showDatePicker = true },
                enabled = !state.submitting,
                modifier = Modifier.testTag("receiveDatePickerButton"),
            )
        }
        ShoppiDropdownField(
            value = state.paymentMode.takeIf { it in RECEIVE_PAYMENT_MODES },
            onSelect = onModeChange,
            options = RECEIVE_PAYMENT_MODES,
            optionLabel = { it },
            label = "Payment mode",
            placeholder = state.paymentMode,
            enabled = !state.submitting,
            modifier = Modifier.fillMaxWidth().testTag("receiveModeField"),
        )

        // ---- Amount + note ----
        ShoppiTextField(
            value = state.amountText,
            onValueChange = onAmountChange,
            label = "Amount (\u20B9)",
            isError = state.amountError != null,
            supportingText = state.amountError,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            enabled = !state.submitting,
            modifier = Modifier.fillMaxWidth().testTag("receiveAmountField"),
        )
        ShoppiTextField(
            value = state.note,
            onValueChange = onNoteChange,
            label = "Note (optional)",
            enabled = !state.submitting,
            modifier = Modifier.fillMaxWidth().testTag("receiveNoteField"),
        )

        if (state.hasNoDebt) {
            Text(
                text = "No outstanding debt for this customer.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("receiveNoDebtText"),
            )
        }
        state.errorMessage?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .shoppiPoliteLiveRegion()
                    .testTag("receiveErrorText"),
            )
        }

        // ---- Debt summary + allocation preview ----
        val outstanding = state.outstanding
        if (state.selectedPartyId != null && state.outstandingLoaded && outstanding != null) {
            ShoppiCard(modifier = Modifier.fillMaxWidth().testTag("receiveDebtSummary")) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    modifier = Modifier.padding(ShoppiSpacing.large),
                ) {
                    DebtSummaryRow(
                        label = "Opening due",
                        amountPaise = outstanding.openingDuePaise,
                    )
                    DebtSummaryRow(
                        label = "Invoice dues",
                        amountPaise = outstanding.invoiceDues.sumOf { it.balancePaise },
                    )
                    DebtSummaryRow(
                        label = "Total outstanding",
                        amountPaise = outstanding.totalDebtPaise,
                        emphasized = true,
                    )
                }
            }
        }
        if (state.allocationPreview.isNotEmpty()) {
            ShoppiSectionHeader(title = "Will be applied to")
            state.allocationPreview.forEach { preview ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("receiveAllocRow")
                        .padding(vertical = ShoppiSpacing.extraSmall),
                ) {
                    Text(
                        text = if (preview.kind == DebtKind.OPENING) {
                            "Opening balance"
                        } else {
                            preview.invoiceNo.orEmpty()
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = Money(preview.amountPaise).formatInr(),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        ShoppiButton(
            text = if (state.submitting) "Saving..." else "Save receipt",
            onClick = onSubmit,
            enabled = state.canSave,
            modifier = Modifier.fillMaxWidth().testTag("receiveSaveButton"),
        )
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = isoToUtcMillis(state.dateIso),
        )
        ShoppiDatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            onDateChange(
                                LocalDate.ofEpochDay(millis / MS_PER_DAY).toString(),
                            )
                        }
                        showDatePicker = false
                    },
                    modifier = Modifier.testTag("receiveDatePickerConfirmButton"),
                ) {
                    Text(text = "OK")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text(text = "Cancel")
                }
            },
            modifier = Modifier.testTag("receiveDatePickerDialog"),
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

@Composable
private fun CustomerResultRow(customer: CustomerDebtSummary, onClick: (() -> Unit)?) {
    ShoppiListItem(
        title = customer.name,
        supportingText = listOfNotNull(
            customer.phone,
            if (customer.totalDebtPaise > 0L) {
                Money(customer.totalDebtPaise).formatInr() + " outstanding"
            } else {
                null
            },
        ).joinToString(" \u00B7 ").ifEmpty { null },
        onClick = onClick,
        modifier = Modifier.testTag("receiveCustomerRow-" + customer.partyId),
    )
}

@Composable
private fun DebtSummaryRow(label: String, amountPaise: Long, emphasized: Boolean = false) {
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
            modifier = Modifier.weight(1f),
        )
        Text(
            text = Money(amountPaise).formatInr(),
            style = if (emphasized) {
                MaterialTheme.typography.titleSmall
            } else {
                MaterialTheme.typography.bodyMedium
            },
        )
    }
}

/**
 * Saved panel (web SavedReceiptPanel parity, spec section 7):
 * receipt number, amount, customer, payment mode, applied total
 * plus allocations, rendered from the stored [com.shoppi.data.receipt.ReceiptResult]
 * - on a duplicate the mode/note are the stored row's (spec Dv10).
 */
@Composable
private fun SavedReceiptPanel(
    state: ReceivePaymentUiState,
    onPrintReceipt: (String) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val result = state.savedResult ?: return
    val appliedTotal = result.allocations.sumOf { it.amountPaise }
    Column(
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        modifier = modifier
            .paymentContentWidth()
            .verticalScroll(rememberScrollState())
            .padding(ShoppiSpacing.large)
            .testTag("savedReceiptPanel"),
    ) {
        Text(
            text = "Receipt saved",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.shoppiHeading(),
        )
        ShoppiCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier.padding(ShoppiSpacing.large),
            ) {
                SavedTextRow(label = "Receipt no", value = result.receiptNo)
                SavedTextRow(label = "Date", value = result.receiptDateIso)
                state.selectedPartyName?.let { name ->
                    SavedTextRow(label = "Customer", value = name)
                }
                SavedTextRow(
                    label = "Amount",
                    value = Money(result.amountPaise).formatInr(),
                )
                SavedTextRow(label = "Payment mode", value = result.paymentMode)
                result.note?.let { note ->
                    SavedTextRow(label = "Note", value = note)
                }
                SavedTextRow(
                    label = "Total applied",
                    value = Money(appliedTotal).formatInr(),
                )
                SavedTextRow(
                    label = "Allocations",
                    value = result.allocations.size.toString(),
                )
            }
        }
        result.allocations.forEach { allocation ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("savedAllocRow")
                    .padding(vertical = ShoppiSpacing.extraSmall),
            ) {
                Text(
                    text = if (allocation.kind == DebtKind.OPENING) {
                        "Opening balance"
                    } else {
                        allocation.invoiceNo.orEmpty()
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = Money(allocation.amountPaise).formatInr(),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        ShoppiButton(
            text = "Print receipt",
            onClick = { onPrintReceipt(result.receiptId) },
            modifier = Modifier.fillMaxWidth().testTag("savedPrintButton"),
        )
        ShoppiOutlinedButton(
            text = "Done",
            onClick = onDone,
            modifier = Modifier.fillMaxWidth().testTag("savedDoneButton"),
        )
    }
}

@Composable
private fun SavedTextRow(label: String, value: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(text = value, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun isoToUtcMillis(iso: String): Long? = try {
    LocalDate.parse(iso).toEpochDay() * MS_PER_DAY
} catch (e: Exception) {
    null
}
