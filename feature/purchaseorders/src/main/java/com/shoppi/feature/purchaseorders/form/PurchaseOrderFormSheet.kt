package com.shoppi.feature.purchaseorders.form

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import com.shoppi.designsystem.components.ShoppiDatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.purchase.PurchaseOrderStatus
import com.shoppi.model.purchase.formatPurchaseOrderDate
import com.shoppi.model.purchase.label
import com.shoppi.model.purchase.purchaseOrderFormTotalPaise
import com.shoppi.scanner.BarcodeDetector
import com.shoppi.scanner.CameraAccessProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeParseException

/** How long a form-local toast stays up (detail-sheet precedent). */
private const val FORM_MESSAGE_VISIBLE_MILLIS = 4_000L

private const val MS_PER_DAY = 86_400_000L

/**
 * Purchase-order create/edit form sheet (M16 Task 8, spec
 * Dv3/Dv4/Dv7/Dv8/Dv10 form portion/Dv13/Dv14; web content
 * parity `PurchaseOrderFormSheet.tsx`, presentation native M3 —
 * no web layout copied): supplier combobox with inline create,
 * inline validation error (also toasted, web parity), low-stock
 * suggestions (create only), the item picker + line editor,
 * expected-date picker (clear -> ""), notes, and Cancel /
 * Create PO|Save Changes actions with the "Saving…" busy label.
 * Edit mode seeds from the loaded order (via the VM) and shows
 * the status badge row like web. Item quick-create is
 * deliberately absent (Dv13); the picker scan button (M17)
 * is threaded through [barcodeDetector] /
 * [cameraAccessProvider] test seams (null = production).
 *
 * Event discipline mirrors the Task 7 detail sheet: validation
 * and supplier-created toasts render as a bottom overlay over
 * the weighted scroll viewport (never a squeezable sibling);
 * the success toast is emitted by the VM before Close and the
 * nav host re-shows it over the list once this sheet is gone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PurchaseOrderFormSheet(
    viewModel: PurchaseOrderFormViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    barcodeDetector: BarcodeDetector? = null,
    cameraAccessProvider: CameraAccessProvider? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val suppliers by viewModel.suppliers.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val isEdit = uiState.mode is FormMode.Edit
    // A save in flight must not be abandoned by scrim tap, system
    // Back, the close icon or Cancel: the result would be lost (C7
    // receipt BackHandler precedent). All four dismissal paths go
    // through this single gate.
    val safeDismiss: () -> Unit = { if (!uiState.saving) onDismiss() }

    var message by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var messageSeq by remember { mutableLongStateOf(0L) }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            val text = when (event) {
                is PurchaseOrderFormEvent.Toast -> event.message
                is PurchaseOrderFormEvent.SupplierCreated ->
                    "Supplier \"" + event.name + "\" created"
                is PurchaseOrderFormEvent.Close -> null
            }
            if (text != null) {
                messageSeq++
                message = messageSeq to text
            }
        }
    }

    var showExpectedPicker by remember { mutableStateOf(false) }

    ShoppiAdaptiveSheet(
        onDismiss = safeDismiss,
        modifier = modifier.testTag("purchaseOrderFormSheet"),
    ) {
        Row(
            horizontalArrangement = Arrangement.End,
            modifier = Modifier.fillMaxWidth(),
        ) {
            ShoppiIconButton(
                icon = ShoppiIcons.Close,
                contentDescription = "Close purchase order form",
                onClick = safeDismiss,
                modifier = Modifier.testTag("purchaseOrderFormCloseButton"),
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            ) {
                Column {
                    Text(
                        text = if (isEdit) {
                            "Edit " + (uiState.existingPoNumber ?: "")
                        } else {
                            "New Purchase Order"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.testTag("purchaseOrderFormTitle"),
                    )
                    Text(
                        text = if (isEdit) {
                            "Update purchase order details."
                        } else {
                            "Create a new purchase order for a supplier."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (isEdit) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    ) {
                        Text(
                            text = "Status",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ShoppiBadge(
                            text = (uiState.existingStatus
                                ?: PurchaseOrderStatus.SUBMITTED).label,
                            tone = ShoppiBadgeTone.Warning,
                            modifier = Modifier.testTag("purchaseOrderFormStatus"),
                        )
                    }
                }

                PurchaseOrderSupplierCombobox(
                    suppliers = suppliers,
                    selectedSupplierId = uiState.formState.supplierId,
                    selectedSupplierName = uiState.selectedSupplierName,
                    creatingSupplier = uiState.creatingSupplier,
                    enabled = !uiState.saving,
                    onSupplierSelected = viewModel::onSupplierSelected,
                    onCreateSupplier = { name ->
                        scope.launch { viewModel.createSupplierFromCombobox(name) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                uiState.validationError?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("purchaseOrderFormError"),
                    )
                }

                HorizontalDivider()

                if (!isEdit) {
                    LowStockSuggestions(
                        suggestions = uiState.lowStockSuggestions,
                        onAdd = { suggestion ->
                            viewModel.onAddLowStockItem(
                                suggestion.itemId,
                                suggestion.suggestedQuantityMilli,
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                PurchaseOrderLineEditor(
                    lines = uiState.formState.lines,
                    itemDisplays = uiState.itemDisplays,
                    totalPaise = purchaseOrderFormTotalPaise(uiState.formState),
                    viewModel = viewModel,
                    enabled = !uiState.saving,
                    modifier = Modifier.fillMaxWidth(),
                    barcodeDetector = barcodeDetector,
                    cameraAccessProvider = cameraAccessProvider,
                )

                Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
                    Text(
                        text = "Expected Delivery",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    ) {
                        val expectedIso = uiState.formState.expectedDeliveryDateIso
                        ShoppiOutlinedButton(
                            text = if (expectedIso.isEmpty()) {
                                "Select date"
                            } else {
                                formatPurchaseOrderDate(expectedIso)
                            },
                            onClick = { showExpectedPicker = true },
                            enabled = !uiState.saving,
                            modifier = Modifier.testTag("purchaseOrderExpectedButton"),
                        )
                        if (expectedIso.isNotEmpty()) {
                            ShoppiTextButton(
                                text = "Clear",
                                onClick = { viewModel.onExpectedDateChange("") },
                                enabled = !uiState.saving,
                                modifier = Modifier.testTag("purchaseOrderExpectedClear"),
                            )
                        }
                    }
                }

                ShoppiTextField(
                    value = uiState.formState.notes,
                    onValueChange = viewModel::onNotesChange,
                    label = "Notes",
                    placeholder = "Additional notes\u2026",
                    enabled = !uiState.saving,
                    singleLine = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("purchaseOrderNotesField"),
                )
            }

            val currentMessage = message
            if (currentMessage != null) {
                LaunchedEffect(currentMessage.first) {
                    delay(FORM_MESSAGE_VISIBLE_MILLIS)
                    message = null
                }
                ShoppiSnackbar(
                    text = currentMessage.second,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.medium)
                        .testTag("purchaseOrderFormSnackbar"),
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = ShoppiSpacing.medium),
        ) {
            ShoppiOutlinedButton(
                text = "Cancel",
                onClick = safeDismiss,
                enabled = !uiState.saving,
                modifier = Modifier.testTag("purchaseOrderFormCancelButton"),
            )
            ShoppiButton(
                text = when {
                    uiState.saving -> "Saving\u2026"
                    isEdit -> "Save Changes"
                    else -> "Create PO"
                },
                onClick = viewModel::submit,
                enabled = !uiState.saving,
                modifier = Modifier
                    .padding(start = ShoppiSpacing.small)
                    .testTag("purchaseOrderFormSaveButton"),
            )
        }
    }

    if (showExpectedPicker) {
        val datePickerState = androidx.compose.material3.rememberDatePickerState(
            initialSelectedDateMillis =
                isoToUtcMillis(uiState.formState.expectedDeliveryDateIso),
        )
        ShoppiDatePickerDialog(
            onDismissRequest = { showExpectedPicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            viewModel.onExpectedDateChange(
                                LocalDate.ofEpochDay(millis / MS_PER_DAY).toString(),
                            )
                        }
                        showExpectedPicker = false
                    },
                    modifier = Modifier.testTag("purchaseOrderExpectedDateConfirmButton"),
                ) {
                    Text(text = "OK")
                }
            },
            dismissButton = {
                TextButton(onClick = { showExpectedPicker = false }) {
                    Text(text = "Cancel")
                }
            },
            modifier = Modifier.testTag("purchaseOrderExpectedDateDialog"),
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

/**
 * ISO date -> UTC epoch millis for the M3 picker (list-screen
 * precedent): the picker returns UTC millis, read back with
 * `LocalDate.ofEpochDay(millis / MS_PER_DAY)` — no timezone shift.
 */
private fun isoToUtcMillis(iso: String): Long? = try {
    LocalDate.parse(iso).toEpochDay() * MS_PER_DAY
} catch (e: DateTimeParseException) {
    null
}
