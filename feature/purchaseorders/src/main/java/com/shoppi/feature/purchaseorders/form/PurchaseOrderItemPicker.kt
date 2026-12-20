package com.shoppi.feature.purchaseorders.form

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.shoppiMinTouchTarget
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.designsystem.theme.withShoppiMono
import com.shoppi.model.purchase.formatPurchaseOrderAmount
import com.shoppi.scanner.BarcodeDetector
import com.shoppi.scanner.CameraAccessProvider
import com.shoppi.scanner.SingleShotScannerSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val PICKER_SEARCH_DEBOUNCE_MILLIS = 250L

/**
 * Search-or-code item picker (M16 Task 8, spec Dv10/Dv13; web
 * `PurchaseOrderItemPicker.tsx` semantics minus the
 * quick-create affordance): typing searches the visible catalog
 * (top 8, debounced); tapping a row adds/increments; IME-done
 * resolves the typed code exactly (barcode -> model -> SKU via
 * the VM): a unique hit adds, multiple hits stay listed as
 * candidates, and no hit leaves the search results (or the
 * native empty state when there are none). The trailing scan
 * button (M17 Task 6, spec section 5.4) opens the single-shot
 * scanner sheet; the first scanned code feeds the same shared
 * [handleResolvedCode] outcome handling as IME-done, except a
 * scanned no-hit also surfaces the `poPickerScanMessage`
 * guidance (the typed path keeps its shipped no-hit behavior
 * exactly). There is deliberately no create-item path (Dv13).
 *
 * [barcodeDetector] / [cameraAccessProvider] are the scanner
 * test seams; null means the production ML Kit detector and
 * the real Android camera-access provider.
 */
@Composable
fun PurchaseOrderItemPicker(
    viewModel: PurchaseOrderFormViewModel,
    onItemPicked: (StockItemEntity) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    barcodeDetector: BarcodeDetector? = null,
    cameraAccessProvider: CameraAccessProvider? = null,
) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<StockItemEntity>>(emptyList()) }
    var candidates by remember { mutableStateOf<List<StockItemEntity>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }
    var scanMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun pick(item: StockItemEntity) {
        onItemPicked(item)
        query = ""
        results = emptyList()
        candidates = emptyList()
        scanMessage = null
    }

    /**
     * Shared exact-code outcome handling for typed (IME-done)
     * and scanned codes: Picked adds/increments via [pick],
     * Candidates stay listed for a tap pick, None clears
     * candidates (leaving any search results). A scanned code
     * additionally reports a no-hit through [scanMessage] and
     * clears a stale one on Candidates; the typed path never
     * sets it, so IME behavior is unchanged.
     */
    fun handleResolvedCode(code: String, fromScan: Boolean) {
        scope.launch {
            val resolution = try {
                viewModel.resolveTypedCode(code)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ExactResolution.None
            }
            when (resolution) {
                is ExactResolution.Picked -> pick(resolution.item)
                is ExactResolution.Candidates -> {
                    if (fromScan) scanMessage = null
                    candidates = resolution.items
                }
                ExactResolution.None -> {
                    // No exact match: leave any search results
                    // visible for a tap pick; with none, the
                    // empty state below shows (web parity).
                    candidates = emptyList()
                    if (fromScan) {
                        scanMessage = "No item found for code \"" + code.trim() + "\"."
                    }
                }
            }
        }
    }

    fun handleEnter() {
        val code = query.trim()
        if (code.isEmpty() || !enabled) return
        handleResolvedCode(code, fromScan = false)
    }

    LaunchedEffect(query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            results = emptyList()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(PICKER_SEARCH_DEBOUNCE_MILLIS)
        results = try {
            viewModel.searchItems(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        searching = false
    }

    Column(modifier = modifier) {
        ShoppiTextField(
            value = query,
            onValueChange = { text ->
                query = text
                scanMessage = null
                if (candidates.isNotEmpty()) candidates = emptyList()
                // Drop the previous query's rows immediately
                // rather than showing them through the debounce
                // window; the effect owns `searching` from here.
                results = emptyList()
                searching = text.trim().isNotEmpty()
            },
            label = "Item",
            placeholder = "Search or scan barcode / model / SKU\u2026",
            leadingIcon = ShoppiIcons.Search,
            trailingIcon = {
                ShoppiIconButton(
                    icon = ShoppiIcons.QrCodeScanner,
                    contentDescription = "Scan item code",
                    onClick = { showScanner = true },
                    enabled = enabled,
                    modifier = Modifier.testTag("poPickerScanButton"),
                )
            },
            enabled = enabled,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { handleEnter() }),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("purchaseOrderItemPickerField"),
        )

        scanMessage?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = ShoppiSpacing.small)
                    .testTag("poPickerScanMessage"),
            )
        }

        when {
            candidates.isNotEmpty() -> {
                ShoppiCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.small)
                        .testTag("purchaseOrderPickerCandidates"),
                ) {
                    Column(modifier = Modifier.padding(ShoppiSpacing.small)) {
                        Text(
                            text = "Multiple items match this code \u2014 pick one:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(ShoppiSpacing.small),
                        )
                        candidates.forEach { item ->
                            PickerRow(
                                item = item,
                                // Web candidate rows: sku plus an
                                // optional model suffix only
                                // (PurchaseOrderItemPicker.tsx:182-183).
                                subtitle = item.sku +
                                    (item.modelNo?.takeIf { it.isNotBlank() }
                                        ?.let { " \u00b7 $it" } ?: ""),
                                trailing = formatPurchaseOrderAmount(item.costPricePaise),
                                enabled = enabled,
                                tag = "purchaseOrderPickerCandidate-" + item.id,
                                onClick = { pick(item) },
                            )
                        }
                    }
                }
            }
            query.trim().isNotEmpty() && results.isNotEmpty() -> {
                ShoppiCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.small),
                ) {
                    Column(modifier = Modifier.padding(ShoppiSpacing.small)) {
                        results.forEach { item ->
                            PickerRow(
                                item = item,
                                // Web result rows: sku plus model
                                // or the no-model suffix, trailing
                                // the item cost (tsx:202-207).
                                subtitle = item.sku +
                                    (item.modelNo?.takeIf { it.isNotBlank() }
                                        ?.let { " \u00b7 $it" }
                                        ?: " \u00b7 No model number"),
                                trailing = formatPurchaseOrderAmount(item.costPricePaise),
                                enabled = enabled,
                                tag = "purchaseOrderPickerResult-" + item.id,
                                onClick = { pick(item) },
                            )
                        }
                    }
                }
            }
            query.trim().isNotEmpty() && !searching -> {
                Text(
                    text = "No items match this search.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = ShoppiSpacing.small)
                        .testTag("purchaseOrderPickerEmpty"),
                )
            }
        }

        // Single-shot scan (spec section 5.4): first code wins;
        // the host closes the sheet on any outcome (web parity)
        // and routes through the shared resolution handling.
        if (showScanner) {
            SingleShotScannerSheet(
                onCode = { code ->
                    showScanner = false
                    handleResolvedCode(code.trim(), fromScan = true)
                },
                onDismiss = { showScanner = false },
                detector = barcodeDetector,
                cameraAccessProvider = cameraAccessProvider,
            )
        }
    }
}

@Composable
private fun PickerRow(
    item: StockItemEntity,
    subtitle: String,
    trailing: String,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onClick() }
            .shoppiMinTouchTarget()
            .padding(
                horizontal = ShoppiSpacing.small,
                vertical = ShoppiSpacing.medium,
            )
            .testTag(tag),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.withShoppiMono(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = trailing,
            style = MaterialTheme.typography.bodySmall.withShoppiMono(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
