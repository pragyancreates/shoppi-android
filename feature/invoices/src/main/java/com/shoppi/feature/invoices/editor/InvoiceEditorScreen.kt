package com.shoppi.feature.invoices.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shoppi.feature.invoices.BuildConfig
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.shoppiListImePadding
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiSwitchRow
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.feature.invoices.list.InvoiceMediumBreakpoint
import com.shoppi.feature.invoices.list.paymentStatusLabel
import com.shoppi.model.Money
import com.shoppi.model.gst.GstRate
import com.shoppi.model.gst.InvoiceDate
import com.shoppi.model.gst.InvoiceDateResult
import com.shoppi.scanner.BarcodeDetector
import com.shoppi.scanner.CameraAccessProvider
import com.shoppi.scanner.SerialModelKind
import com.shoppi.scanner.SerialModelResult
import com.shoppi.scanner.SerialScanSheet
import com.shoppi.scanner.SingleShotScannerSheet
import java.time.LocalDate

/** Right-rail width on tablet (totals + catalog panel). */
private val InvoiceEditorRailWidth = 340.dp

private val invoiceDatePickerMonths = listOf(
    "Jan", "Feb", "Mar", "Apr", "May", "Jun",
    "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
)

/** Strict d-Mon-yy display (VM InvoiceDate.parse accepts it back). */
private fun formatEditorDisplayDate(date: LocalDate): String {
    val yy = (date.year % 100).toString().padStart(2, '0')
    return date.dayOfMonth.toString() + "-" + invoiceDatePickerMonths[date.monthValue - 1] + "-" + yy
}

private fun editorDateTextToUtcMillis(text: String): Long {
    val parsed = InvoiceDate.parse(text) as? InvoiceDateResult.Ok
    val date = parsed?.let {
        runCatching { LocalDate.parse(it.isoDate) }.getOrNull()
    } ?: LocalDate.now()
    return date.toEpochDay() * 86_400_000L
}

/**
 * Invoice editor screen (spec section 12.2, native presentation):
 * tablet landscape is two-pane (left column scrolls
 * header/customer/lines/payment; right rail holds the catalog
 * add-panel and the sticky totals panel), phone/portrait is a
 * single scrolling column with the catalog panel in a bottom
 * sheet and totals + save in a sticky bottom bar.
 *
 * Save outcomes render in-sheet above the form (never a snackbar,
 * never a pop): Saved carries the full composed message
 * (negative-stock detail and duplicate-serial suffix included)
 * with a View invoice path onward, Conflict offers Save as new,
 * Failed lists its field errors alongside the inline field
 * errors. The code-entry field stays disabled until the VM
 * reports the catalog cache loaded, so a code can never
 * false-miss against the empty cache.
 *
 * [barcodeDetector] / [cameraAccessProvider] are the scanner
 * test seams threaded to the serial-scan sheet and the
 * code-entry single-shot sheet; null means the production
 * ML Kit detector and the real Android camera-access provider.
 * While a scanner sheet is open the ambiguity picker is
 * deferred (spec section 5.2, B2) so sheets never stack.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvoiceEditorScreen(
    viewModel: InvoiceEditorViewModel,
    onSaved: (invoiceId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    barcodeDetector: BarcodeDetector? = null,
    cameraAccessProvider: CameraAccessProvider? = null,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showCatalogSheet by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var scanLineKey by remember { mutableStateOf<String?>(null) }
    var showCodeScan by remember { mutableStateOf(false) }
    var dismissedAmbiguityLines by remember { mutableStateOf<Set<String>>(emptySet()) }
    val serialDrafts = remember { mutableStateMapOf<String, String>() }

    fun fieldError(key: String): String? =
        if (state.validationTouched) state.fieldErrors[key] else null

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isTablet = maxWidth >= InvoiceMediumBreakpoint
        val screenPadding = if (isTablet) {
            ShoppiSpacing.screenHorizontalTablet
        } else {
            ShoppiSpacing.screenHorizontalPhone
        }

        // M21 T4 (21.4 IME insets): pad the editor root by the IME
        // inset so the scroll viewport ends above the keyboard and
        // the phone sticky totals/save bar (outside the scroll
        // column) stays reachable while typing. Zero inset when no
        // keyboard is shown, so this is a no-op in normal rendering.
        Column(modifier = Modifier.fillMaxSize().shoppiListImePadding()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = screenPadding, vertical = ShoppiSpacing.medium),
            ) {
                ShoppiTextButton(
                    text = "Back",
                    onClick = onBack,
                    modifier = Modifier.testTag("editorBackButton"),
                )
                Text(
                    text = "New invoice",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f).testTag("editorTitle"),
                )
            }

            EditorOutcomeCards(
                state = state,
                onSaved = onSaved,
                onSaveAsNew = { viewModel.saveAsNew() },
                modifier = Modifier.padding(horizontal = screenPadding),
            )

            if (isTablet) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = screenPadding),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(end = ShoppiSpacing.medium),
                    ) {
                        EditorFormSections(
                            state = state,
                            viewModel = viewModel,
                            fieldError = ::fieldError,
                            serialDrafts = serialDrafts,
                            onPickDate = { showDatePicker = true },
                            onScanLine = { scanLineKey = it },
                        )
                    }
                    Column(
                        modifier = Modifier
                            .width(InvoiceEditorRailWidth)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        EditorCatalogPanel(
                            state = state,
                            viewModel = viewModel,
                            onCodeScan = { showCodeScan = true },
                        )
                        EditorTotalsPanel(
                            state = state,
                            viewModel = viewModel,
                            modifier = Modifier.padding(top = ShoppiSpacing.medium),
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = screenPadding),
                ) {
                    EditorFormSections(
                        state = state,
                        viewModel = viewModel,
                        fieldError = ::fieldError,
                        serialDrafts = serialDrafts,
                        onPickDate = { showDatePicker = true },
                        onScanLine = { scanLineKey = it },
                    )
                    ShoppiButton(
                        text = "Add from catalog",
                        onClick = { showCatalogSheet = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = ShoppiSpacing.medium)
                            .testTag("catalogPanelButton"),
                    )
                }
                EditorStickyTotalsBar(state = state, viewModel = viewModel)
            }
        }

        if (!isTablet && showCatalogSheet) {
            ShoppiAdaptiveSheet(onDismiss = { showCatalogSheet = false }) {
                EditorCatalogPanel(
                    state = state,
                    viewModel = viewModel,
                    onCodeScan = { showCodeScan = true },
                )
            }
        }

        val ambiguityEntry = state.ambiguityCandidates.entries.firstOrNull { entry ->
            entry.value.isNotEmpty() &&
                (entry.key + "|" + entry.value.joinToString(",") { it.id }) !in dismissedAmbiguityLines
        }
        // Deferred while a scanner sheet is open (spec B2): sheets
        // never stack; closing the scanner reveals pending candidates.
        if (ambiguityEntry != null && scanLineKey == null && !showCodeScan) {
            ShoppiAdaptiveSheet(
                onDismiss = {
                    dismissedAmbiguityLines = dismissedAmbiguityLines +
                        (ambiguityEntry.key + "|" +
                            ambiguityEntry.value.joinToString(",") { it.id })
                },
            ) {
                Text(
                    text = "Multiple items match",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "Pick the item for this line.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ambiguityEntry.value.forEach { item ->
                    ShoppiButton(
                        text = listOfNotNull(item.name, item.modelNo, item.sku)
                            .joinToString(" \u00b7 "),
                        onClick = { viewModel.onAmbiguityPick(ambiguityEntry.key, item) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = ShoppiSpacing.small)
                            .testTag("ambiguityOption-" + item.id),
                    )
                }
            }
        }

        val scanKey = scanLineKey
        if (scanKey != null) {
            val scanLine = state.lines.firstOrNull { it.key == scanKey }
            if (scanLine != null) {
                SerialScanSheet(
                    lineSerials = scanLine.serials,
                    quantityText = scanLine.quantityText,
                    onSerialsChange = { viewModel.onSerialsChange(scanKey, it) },
                    onUseModel = { viewModel.onLineModelChange(scanKey, it).toScannerResult() },
                    onDismiss = { scanLineKey = null },
                    detector = barcodeDetector,
                    cameraAccessProvider = cameraAccessProvider,
                )
            }
        }

        // Code-entry single-shot scan (spec section 5.3): the
        // scanned code feeds the same onCodeSubmitted resolution
        // as typed entry; the host closes the sheet on code so a
        // multi-hit lands on the ambiguity picker below.
        if (showCodeScan) {
            SingleShotScannerSheet(
                onCode = { code ->
                    showCodeScan = false
                    viewModel.onCodeSubmitted(null, code)
                },
                onDismiss = { showCodeScan = false },
                detector = barcodeDetector,
                cameraAccessProvider = cameraAccessProvider,
            )
        }

        if (showDatePicker) {
            val datePickerState = rememberDatePickerState(
                initialSelectedDateMillis = editorDateTextToUtcMillis(state.invoiceDateText),
            )
            ShoppiDatePickerDialog(
                onDismissRequest = { showDatePicker = false },
                confirmButton = {
                    TextButton(
                        onClick = {
                            datePickerState.selectedDateMillis?.let { millis ->
                                val picked = LocalDate.ofEpochDay(millis / 86_400_000L)
                                viewModel.onInvoiceDateChange(formatEditorDisplayDate(picked))
                            }
                            showDatePicker = false
                        },
                        modifier = Modifier.testTag("invoiceDatePickerConfirmButton"),
                    ) {
                        Text(text = "OK")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showDatePicker = false }) {
                        Text(text = "Cancel")
                    }
                },
                modifier = Modifier.testTag("invoiceDatePickerDialog"),
            ) {
                DatePicker(state = datePickerState)
            }
        }
    }
}

/** Maps the VM model-apply outcome onto the scanner sheet's result shape. */
private fun ModelApplyOutcome.toScannerResult(): SerialModelResult = when (this) {
    is ModelApplyOutcome.Filled -> SerialModelResult(SerialModelKind.FILLED, itemName)
    ModelApplyOutcome.NoMatch -> SerialModelResult(SerialModelKind.NO_MATCH)
    ModelApplyOutcome.Multiple -> SerialModelResult(SerialModelKind.MULTIPLE)
}

@Composable
private fun EditorOutcomeCards(
    state: InvoiceEditorUiState,
    onSaved: (String) -> Unit,
    onSaveAsNew: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (val outcome = state.outcome) {
        is InvoiceSaveOutcome.Saved -> {
            ShoppiCard(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(bottom = ShoppiSpacing.medium)
                    .testTag("savedOutcomeCard"),
            ) {
                Column(modifier = Modifier.padding(ShoppiSpacing.medium)) {
                    Text(
                        text = outcome.message,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    ShoppiButton(
                        text = "View invoice",
                        onClick = { onSaved(outcome.invoiceId) },
                        modifier = Modifier
                            .padding(top = ShoppiSpacing.small)
                            .testTag("viewSavedInvoiceButton"),
                    )
                }
            }
        }
        is InvoiceSaveOutcome.Conflict -> {
            ShoppiCard(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(bottom = ShoppiSpacing.medium)
                    .testTag("conflictOutcomeCard"),
            ) {
                Column(modifier = Modifier.padding(ShoppiSpacing.medium)) {
                    Text(
                        text = outcome.message,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    ShoppiButton(
                        text = "Save as new invoice",
                        onClick = onSaveAsNew,
                        modifier = Modifier
                            .padding(top = ShoppiSpacing.small)
                            .testTag("saveAsNewButton"),
                    )
                }
            }
        }
        is InvoiceSaveOutcome.Failed -> {
            ShoppiCard(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(bottom = ShoppiSpacing.medium)
                    .testTag("failedOutcomeCard"),
            ) {
                Column(modifier = Modifier.padding(ShoppiSpacing.medium)) {
                    Text(
                        text = outcome.message,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                    outcome.fieldErrors.values.distinct().forEach { error ->
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = ShoppiSpacing.extraSmall),
                        )
                    }
                }
            }
        }
        InvoiceSaveOutcome.Saving -> {
            Text(
                text = "Saving invoice...",
                style = MaterialTheme.typography.bodyMedium,
                modifier = modifier
                    .padding(bottom = ShoppiSpacing.medium)
                    .testTag("savingIndicator"),
            )
        }
        InvoiceSaveOutcome.Idle -> Unit
    }
}

@Composable
private fun EditorFormSections(
    state: InvoiceEditorUiState,
    viewModel: InvoiceEditorViewModel,
    fieldError: (String) -> String?,
    serialDrafts: MutableMap<String, String>,
    onPickDate: () -> Unit,
    onScanLine: (String) -> Unit,
) {
    // ---- Header ----
    EditorSectionCard(title = "Invoice") {
        ShoppiTextField(
            value = state.invoiceNoText,
            onValueChange = { viewModel.onInvoiceNoChange(it) },
            label = "Invoice number",
            placeholder = "Auto",
            isError = fieldError("invoiceNo") != null,
            supportingText = fieldError("invoiceNo"),
            modifier = Modifier.fillMaxWidth().testTag("invoiceNoField"),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            modifier = Modifier.fillMaxWidth(),
        ) {
            ShoppiTextField(
                value = state.invoiceDateText,
                onValueChange = { viewModel.onInvoiceDateChange(it) },
                label = "Invoice date",
                isError = fieldError("date") != null,
                supportingText = fieldError("date"),
                modifier = Modifier.weight(1f).testTag("invoiceDateField"),
            )
            ShoppiTextButton(
                text = "Pick date",
                onClick = onPickDate,
                modifier = Modifier.testTag("invoiceDatePickerButton"),
            )
        }
        ShoppiDropdownField(
            value = state.paymentTerms.takeIf { it in INVOICE_PAYMENT_TERMS },
            onSelect = { viewModel.onPaymentTermsChange(it) },
            options = INVOICE_PAYMENT_TERMS,
            optionLabel = { it },
            label = "Payment terms",
            placeholder = state.paymentTerms,
            modifier = Modifier.fillMaxWidth().testTag("paymentTermsField"),
        )
    }

    // ---- Customer combobox ----
    EditorSectionCard(title = "Customer") {
        ShoppiTextField(
            value = state.buyerName,
            onValueChange = { viewModel.onBuyerNameChange(it) },
            label = "Buyer / customer name",
            isError = fieldError("buyer") != null,
            supportingText = fieldError("buyer"),
            modifier = Modifier.fillMaxWidth().testTag("buyerNameField"),
        )
        if (state.similarCustomer != null) {
            ShoppiCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.small)
                    .testTag("similarCustomerBanner"),
            ) {
                Column(modifier = Modifier.padding(ShoppiSpacing.medium)) {
                    ShoppiBadge(
                        text = "Similar name",
                        tone = ShoppiBadgeTone.Warning,
                        leadingIcon = ShoppiIcons.Info,
                    )
                    Text(
                        text = "Similar customer found \u2014 select it to avoid a duplicate",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = ShoppiSpacing.small),
                    )
                }
            }
        }
        if (state.selectedPartyId == null &&
            state.customerSuggestions.isNotEmpty()
        ) {
            Column(modifier = Modifier.padding(top = ShoppiSpacing.small)) {
                state.customerSuggestions.forEach { row ->
                    ShoppiCard(
                        onClick = { viewModel.onCustomerSelected(row.summary) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = ShoppiSpacing.extraSmall)
                            .testTag("customerSuggestion-" + row.summary.partyId),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(ShoppiSpacing.small),
                        ) {
                            Text(
                                text = row.summary.name,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                            )
                            if (row.similar) {
                                ShoppiBadge(text = "Similar", tone = ShoppiBadgeTone.Warning)
                            }
                        }
                    }
                }
            }
        }
        if (state.selectedPartyId != null) {
            Text(
                text = "Customer selected",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = ShoppiSpacing.extraSmall),
            )
        }
        ShoppiTextField(
            value = state.buyerPhone,
            onValueChange = { viewModel.onBuyerFieldChange(phone = it) },
            label = "Phone",
            placeholder = "+91 \u2026",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth().testTag("buyerPhoneField"),
        )
        ShoppiTextField(
            value = state.buyerAddress,
            onValueChange = { viewModel.onBuyerFieldChange(address = it) },
            label = "Address",
            singleLine = false,
            modifier = Modifier.fillMaxWidth().testTag("buyerAddressField"),
        )
        ShoppiTextField(
            value = state.buyerGstin,
            onValueChange = { viewModel.onBuyerFieldChange(gstin = it) },
            label = "GSTIN (optional)",
            supportingText = state.gstinWarning,
            modifier = Modifier.fillMaxWidth().testTag("buyerGstinField"),
        )
        ShoppiTextField(
            value = state.buyerStateName,
            onValueChange = { viewModel.onBuyerFieldChange(stateName = it) },
            label = "Buyer state",
            isError = fieldError("taxState") != null,
            supportingText = fieldError("taxState"),
            modifier = Modifier.fillMaxWidth().testTag("buyerStateField"),
        )
        ShoppiTextField(
            value = state.placeOfSupplyName,
            onValueChange = { viewModel.onPlaceOfSupplyChange(placeOfSupplyName = it) },
            label = "Place of supply",
            modifier = Modifier.fillMaxWidth().testTag("placeOfSupplyField"),
        )
        if (state.customerStateWarning != null) {
            Text(
                text = state.customerStateWarning.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(top = ShoppiSpacing.extraSmall)
                    .testTag("customerStateWarning"),
            )
        }
    }

    // ---- Lines ----
    EditorSectionCard(title = "Items") {
        fieldError("lines")?.let { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(bottom = ShoppiSpacing.small),
            )
        }
        state.lines.forEachIndexed { index, line ->
            androidx.compose.runtime.key(line.key) {
                val errors = remember(state.validationTouched, state.fieldErrors, line.key) {
                    if (state.validationTouched) state.fieldErrors.filterKeys { it.startsWith("lines.${line.key}.") }
                    else emptyMap()
                }
                EditorLineEditor(
                    suggestions = state.dropdownSuggestions[line.key].orEmpty(),
                    lineTotal = state.totals.lineResults.getOrNull(index)?.lineTotal,
                    line = line,
                    lineIndex = index,
                    viewModel = viewModel,
                    fieldError = remember(errors) { { key -> errors[key] } },
                    serialDraft = serialDrafts[line.key].orEmpty(),
                    onSerialDraftChange = { serialDrafts[line.key] = it },
                    onScanLine = onScanLine,
                )
            }
        }
        ShoppiButton(
            text = "Add line",
            onClick = {
                viewModel.flushPendingEdits()
                viewModel.onAddLine()
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = ShoppiSpacing.small)
                .testTag("addLineButton"),
        )
    }

    // ---- Payment ----
    EditorSectionCard(title = "Payment") {
        ShoppiSwitchRow(
            text = "Pay later",
            checked = state.payLater,
            onCheckedChange = { viewModel.onPayLaterChange(it) },
            modifier = Modifier.testTag("payLaterSwitch"),
        )
        if (state.payLater) {
            ShoppiTextField(
                value = state.amountPaidNowText,
                onValueChange = { viewModel.onAmountPaidNowChange(it) },
                label = "Amount paid now (\u20b9)",
                isError = fieldError("amountPaid") != null,
                supportingText = fieldError("amountPaid") ?: fieldError("creditSale"),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().testTag("amountPaidNowField"),
            )
            if (state.totals.computable) {
                Text(
                    text = "Status: " + paymentStatusLabel(state.totals.paymentStatus),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .padding(top = ShoppiSpacing.small)
                        .testTag("paymentStatusPreview"),
                )
            }
        }
    }
}

@Composable
private fun EditorLineEditor(
    suggestions: List<CatalogItemSummary>,
    lineTotal: Money?,
    line: InvoiceDraftLine,
    lineIndex: Int,
    viewModel: InvoiceEditorViewModel,
    fieldError: (String) -> String?,
    serialDraft: String,
    onSerialDraftChange: (String) -> Unit,
    onScanLine: (String) -> Unit,
) {
    val key = line.key
    val prefix = "lines." + key + "."
    val qty = line.quantityText.toIntOrNull()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = ShoppiSpacing.small)
            .then(
                if (BuildConfig.BENCHMARK_TEST_TAG_IDS) {
                    Modifier.semantics { testTagsAsResourceId = true }
                } else {
                    Modifier
                },
            )
            .testTag("lineEditor-" + key),
    ) {
        Text(
            text = "Line " + (lineIndex + 1),
            style = MaterialTheme.typography.titleSmall,
        )
        ShoppiTextField(
            value = line.description,
            onValueChange = { viewModel.onLineDescriptionChange(key, it) },
            label = "Description",
            isError = fieldError(prefix + "description") != null || fieldError(prefix + "rate") != null,
            supportingText = fieldError(prefix + "description") ?: fieldError(prefix + "rate"),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focus ->
                    if (!focus.isFocused) viewModel.onLineBlur(key)
                }
                .testTag(
                    if (BuildConfig.BENCHMARK_TEST_TAG_IDS && lineIndex == 0) {
                        "benchmarkInvoiceFirstLineDescription"
                    } else {
                        "lineDescription-" + key
                    },
                ),
        )
        if (suggestions.isNotEmpty() && !line.isService) {
            Column(modifier = Modifier.padding(top = ShoppiSpacing.extraSmall)) {
                suggestions.forEach { item ->
                    ShoppiOutlinedButton(
                        text = listOfNotNull(item.name, item.modelNo)
                            .joinToString(" \u00b7 "),
                        onClick = {
                            if (item in viewModel.uiState.value.dropdownSuggestions[key].orEmpty()) {
                                viewModel.onDropdownPick(key, item)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = ShoppiSpacing.extraSmall)
                            .testTag("dropdownSuggestion-" + key + "-" + item.id),
                    )
                }
            }
        }
        if (!line.isService) {
            ShoppiTextField(
                value = line.modelNo,
                onValueChange = { viewModel.onLineFieldChange(key, modelNo = it) },
                label = "Model number",
                trailingIcon = {
                    ShoppiIconButton(
                        icon = ShoppiIcons.QrCodeScanner,
                        contentDescription = "Scan model number",
                        onClick = { onScanLine(key) },
                        modifier = Modifier.testTag("lineModelScan-" + key),
                    )
                },
                modifier = Modifier.fillMaxWidth().testTag("lineModel-" + key),
            )
        }
        ShoppiTextField(
            value = line.hsnSac,
            onValueChange = { viewModel.onLineFieldChange(key, hsnSac = it) },
            label = "HSN/SAC",
            modifier = Modifier.fillMaxWidth().testTag("lineHsn-" + key),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            modifier = Modifier.fillMaxWidth(),
        ) {
            ShoppiOutlinedButton(
                text = "-",
                onClick = {
                    val next = ((qty ?: 1) - 1).coerceAtLeast(1)
                    viewModel.onLineFieldChange(key, quantityText = next.toString())
                },
                modifier = Modifier.testTag("lineQtyMinus-" + key),
            )
            ShoppiTextField(
                value = line.quantityText,
                onValueChange = { viewModel.onLineFieldChange(key, quantityText = it) },
                label = "Qty",
                isError = fieldError(prefix + "quantity") != null,
                supportingText = fieldError(prefix + "quantity"),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f).testTag("lineQty-" + key),
            )
            ShoppiOutlinedButton(
                text = "+",
                onClick = {
                    val next = (qty ?: 0) + 1
                    viewModel.onLineFieldChange(key, quantityText = next.toString())
                },
                modifier = Modifier.testTag("lineQtyPlus-" + key),
            )
        }
        ShoppiTextField(
            value = line.unit,
            onValueChange = { viewModel.onLineFieldChange(key, unit = it) },
            label = "Unit",
            isError = fieldError(prefix + "unit") != null,
            supportingText = fieldError(prefix + "unit"),
            modifier = Modifier.fillMaxWidth().testTag("lineUnit-" + key),
        )
        ShoppiTextField(
            value = line.rateText,
            onValueChange = { viewModel.onLineFieldChange(key, rateText = it) },
            label = "Rate (inclusive, \u20b9)",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth().testTag("lineRate-" + key),
        )
        ShoppiDropdownField(
            value = line.gstRatePercent.takeIf { it in GstRate.ALLOWED },
            onSelect = { viewModel.onLineFieldChange(key, gstRatePercent = it) },
            options = GstRate.ALLOWED.sorted(),
            optionLabel = { it.toString() + "%" },
            label = "GST rate",
            placeholder = if (line.gstRateIsSlab) null else line.gstRatePercent.toString() + "% (not a slab)",
            modifier = Modifier.fillMaxWidth().testTag("lineGst-" + key),
        )
        fieldError(prefix + "gstRate")?.let { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("lineGstError-" + key),
            )
        }
        ShoppiTextField(
            value = line.discountPercentText,
            onValueChange = { viewModel.onLineFieldChange(key, discountPercentText = it) },
            label = "Discount %",
            isError = fieldError(prefix + "discount") != null,
            supportingText = fieldError(prefix + "discount"),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth().testTag("lineDiscount-" + key),
        )
        Text(
            text = "Line total: " + (lineTotal?.formatInr() ?: "\u2014"),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier
                .padding(top = ShoppiSpacing.extraSmall)
                .testTag("lineTotal-" + key),
        )

        if (line.isService) {
            ShoppiTextField(
                value = line.serviceNote,
                onValueChange = { viewModel.onLineFieldChange(key, serviceNote = it) },
                label = "Service note",
                singleLine = false,
                isError = fieldError(prefix + "serviceNote") != null,
                supportingText = fieldError(prefix + "serviceNote"),
                modifier = Modifier.fillMaxWidth().testTag("serviceNote-" + key),
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.small),
            ) {
                Text(
                    text = "Serial numbers",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                ShoppiIconButton(
                    icon = ShoppiIcons.QrCodeScanner,
                    contentDescription = "Scan serial number",
                    onClick = { onScanLine(key) },
                    modifier = Modifier.testTag("serialScan-" + key),
                )
            }
            line.serials.forEachIndexed { serialIndex, serial ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = serial,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    ShoppiTextButton(
                        text = "Remove",
                        onClick = {
                            viewModel.onSerialsChange(
                                key,
                                line.serials.filterIndexed { i, _ -> i != serialIndex },
                            )
                        },
                        modifier = Modifier.testTag("serialRemove-" + key + "-" + serialIndex),
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier.fillMaxWidth(),
            ) {
                ShoppiTextField(
                    value = serialDraft,
                    onValueChange = onSerialDraftChange,
                    label = "Serial number",
                    modifier = Modifier.weight(1f).testTag("serialInput-" + key),
                )
                ShoppiOutlinedButton(
                    text = "Add",
                    onClick = {
                        val value = serialDraft.trim()
                        if (value.isNotEmpty()) {
                            viewModel.onSerialsChange(key, line.serials + value)
                            onSerialDraftChange("")
                        }
                    },
                    modifier = Modifier.testTag("serialAddButton-" + key),
                )
            }
            if (qty != null && qty >= 1 && line.serials.size >= qty) {
                Text(
                    text = "Serial numbers are capped at the quantity ($qty). " +
                        "Remove one to add another.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = ShoppiSpacing.extraSmall)
                        .testTag("serialCapMessage-" + key),
                )
            }
            fieldError(prefix + "serials")?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("serialsError-" + key),
                )
            }
        }

        ShoppiTextButton(
            text = "Remove line",
            onClick = { viewModel.onRemoveLine(key) },
            modifier = Modifier.testTag("removeLine-" + key),
        )
    }
}

@Composable
private fun EditorCatalogPanel(
    state: InvoiceEditorUiState,
    viewModel: InvoiceEditorViewModel,
    onCodeScan: () -> Unit,
) {
    var codeText by remember { mutableStateOf("") }
    ShoppiCard(
        modifier = Modifier.fillMaxWidth().testTag("catalogPanel"),
    ) {
        Column(modifier = Modifier.padding(ShoppiSpacing.medium)) {
            Text(
                text = "Add from catalog",
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = "Search items or scan/type a code to append a line.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = ShoppiSpacing.extraSmall),
            )
            ShoppiTextField(
                value = state.catalogSearchQuery,
                onValueChange = { viewModel.onCatalogSearchChange(it) },
                label = "Search items",
                enabled = state.catalogLoaded,
                supportingText = if (!state.catalogLoaded) "Loading catalog..." else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.small)
                    .testTag("catalogSearchField"),
            )
            state.catalogSearchSuggestions.forEach { item ->
                ShoppiOutlinedButton(
                    text = listOfNotNull(item.name, item.modelNo)
                        .joinToString(" \u00b7 "),
                    onClick = {
                        if (item in viewModel.uiState.value.catalogSearchSuggestions) {
                            viewModel.onCatalogSearchPick(item)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.extraSmall)
                        .testTag("catalogSuggestion-" + item.id),
                )
            }
            ShoppiTextField(
                value = codeText,
                onValueChange = { codeText = it },
                label = "Item code (barcode / model / SKU)",
                enabled = state.catalogLoaded,
                trailingIcon = {
                    ShoppiIconButton(
                        icon = ShoppiIcons.QrCodeScanner,
                        contentDescription = "Scan item code",
                        onClick = onCodeScan,
                        enabled = state.catalogLoaded,
                        modifier = Modifier.testTag("codeScanButton"),
                    )
                },
                supportingText = if (!state.catalogLoaded) {
                    "Loading catalog..."
                } else {
                    state.codeMessage
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.small)
                    .testTag("codeEntryField"),
            )
            ShoppiButton(
                text = "Add by code",
                onClick = {
                    viewModel.onCodeSubmitted(null, codeText)
                    codeText = ""
                },
                enabled = state.catalogLoaded && codeText.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.small)
                    .testTag("codeSubmitButton"),
            )
        }
    }
}

@Composable
private fun EditorTotalsContent(state: InvoiceEditorUiState) {
    val totals = state.totals
    if (!totals.computable) {
        Text(
            text = "Totals unavailable until lines are valid.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    EditorMoneyRow("Taxable", totals.taxablePaise)
    if (totals.interState) {
        EditorMoneyRow("IGST", totals.igstPaise)
    } else {
        EditorMoneyRow("CGST", totals.cgstPaise)
        EditorMoneyRow("SGST", totals.sgstPaise)
    }
    totals.rateSummary.forEach { row ->
        Text(
            text = (if (row.rate != null) row.rate.toString() + "%" else "\u2014") +
                "  Taxable " + row.taxable.formatInr() +
                "  Tax " + (row.cgst + row.sgst + row.igst).formatInr(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    EditorMoneyRow("Round off", totals.roundOffPaise, signed = true)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = "Grand total",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = Money(totals.grandTotalPaise).formatInr(),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("grandTotalText"),
        )
    }
    if (totals.amountInWords.isNotBlank()) {
        Text(
            text = totals.amountInWords,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = ShoppiSpacing.extraSmall),
        )
    }
}

@Composable
private fun EditorMoneyRow(label: String, paise: Long, signed: Boolean = false) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (signed && paise < 0) {
                "-" + Money(-paise).formatInr()
            } else {
                Money(paise).formatInr()
            },
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun EditorSaveButton(state: InvoiceEditorUiState, viewModel: InvoiceEditorViewModel, modifier: Modifier = Modifier) {
    val saving = state.outcome is InvoiceSaveOutcome.Saving
    val saved = state.outcome is InvoiceSaveOutcome.Saved
    ShoppiButton(
        text = if (saving) "Saving..." else "Save invoice",
        onClick = {
            // save() is the single owner of the pre-save draft write: it
            // commits blurred service lines itself and flushes the latest
            // snapshot under draftMutex before the repository call. Calling
            // flushPendingEdits() here would consume autosavePending outside
            // that lock, and a contended flush chord could then be skipped by
            // save()'s generation bump without returning the token (R2).
            // flushPendingEdits() remains for Back/dispose/Add-line only.
            viewModel.save()
        },
        enabled = !saving && !saved,
        modifier = modifier.testTag("saveInvoiceButton"),
    )
}

@Composable
private fun EditorTotalsPanel(
    state: InvoiceEditorUiState,
    viewModel: InvoiceEditorViewModel,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(modifier = modifier.fillMaxWidth().testTag("totalsPanel")) {
        Column(modifier = Modifier.padding(ShoppiSpacing.medium)) {
            Text(
                text = "Totals",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(bottom = ShoppiSpacing.small),
            )
            EditorTotalsContent(state = state)
            EditorSaveButton(
                state = state,
                viewModel = viewModel,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium),
            )
        }
    }
}

@Composable
private fun EditorStickyTotalsBar(state: InvoiceEditorUiState, viewModel: InvoiceEditorViewModel) {
    ShoppiCard(
        modifier = Modifier.fillMaxWidth().testTag("stickyTotalsBar"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ShoppiSpacing.medium, vertical = ShoppiSpacing.small),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Grand total",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.totals.computable) {
                    Text(
                        text = Money(state.totals.grandTotalPaise).formatInr(),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.testTag("grandTotalText"),
                    )
                } else {
                    Text(
                        text = "\u2014",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.testTag("grandTotalText"),
                    )
                }
            }
            EditorSaveButton(state = state, viewModel = viewModel)
        }
    }
}

@Composable
private fun EditorSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    ShoppiCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = ShoppiSpacing.medium),
    ) {
        Column(modifier = Modifier.padding(ShoppiSpacing.medium)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(bottom = ShoppiSpacing.small),
            )
            content()
        }
    }
}
