package com.shoppi.feature.catalog.csv

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.shoppi.data.catalog.ItemInput
import com.shoppi.data.catalog.ItemResult
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLinearProgress
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.shoppiPoliteLiveRegion
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.Money
import com.shoppi.model.Quantity
import com.shoppi.model.party.SupplierLookupEntry
import com.shoppi.model.party.resolveSupplierId
import com.shoppi.model.catalog.CsvEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/**
 * Catalog CSV import (Plan 07 Task 10): pure mapping/validation/
 * execution logic plus the 4-step wizard (source -> mapping ->
 * preview -> result), mirroring web src/components/data/
 * CSVImportSheet.tsx and the catalog route handler in
 * src/routes/app.catalog.tsx.
 *
 * Fields are web's catalog import set MINUS the recorded deviation:
 * - Description omitted (web real mode drops it on save, audit 1.1).
 * Supplier names resolve via resolveSupplierId (web
 * item-supplier.ts, ported to :core:model): trim/case-insensitive
 * exact match against live suppliers; empty saves without a
 * supplier silently, inactive-only / unknown / ambiguous saves
 * without one plus a per-row warning. Never guesses.
 * - No HSN/GST fields: web reads row.hsnSac/row.gstRate in the
 *   handler but those keys are never in importFields (dead reads).
 *
 * Create defaults for the preset-less CSV path (web item-create /
 * item-row): GST 18 (item-row.ts preset-default-or-18 fallback),
 * unit blank -> "Nos" (ItemRepository DEFAULT_UNIT), HSN omitted ->
 * legacy "8528" fallback inside ItemRepository, status active,
 * opening movement via the create path when tracked stock != 0.
 * Reorder Point unmapped or blank uses the M7 settings default
 * (ItemRepository loads ReorderDefaultsRepository when the input
 * reorderPoint is null) - recorded deviation from web CSV's
 * hardcoded 0 (spec: "CSV import with the column unmapped uses the
 * same settings value").
 */
data class CsvImportFieldDef(
    val key: String,
    val label: String,
    val required: Boolean = false,
    val numeric: Boolean = false,
)

/** Web app.catalog.tsx importFields minus Description. */
val CATALOG_CSV_IMPORT_FIELDS: List<CsvImportFieldDef> = listOf(
    CsvImportFieldDef("name", "Name", required = true),
    CsvImportFieldDef("sku", "SKU", required = true),
    CsvImportFieldDef("brand", "Brand"),
    CsvImportFieldDef("modelNo", "Model"),
    CsvImportFieldDef("category", "Category"),
    CsvImportFieldDef("supplier", "Supplier"),
    CsvImportFieldDef("quantity", "Quantity", numeric = true),
    CsvImportFieldDef("reorderPoint", "Reorder Point", numeric = true),
    CsvImportFieldDef("unit", "Unit"),
    CsvImportFieldDef("costPrice", "Unit Cost", numeric = true),
    CsvImportFieldDef("sellingPrice", "Price", numeric = true),
    CsvImportFieldDef("barcode", "Barcode"),
)

/** Web handleFile size gate: 5 * 1024 * 1024 bytes. */
const val CATALOG_CSV_MAX_BYTES: Long = 5L * 1024 * 1024

/** Returns null on overflow and consumes at most one byte past the limit. */
internal suspend fun InputStream.readCatalogCsvBytes(limit: Int): ByteArray? {
    val coroutine = kotlin.coroutines.coroutineContext
    val buffer = ByteArray(8192)
    val output = ByteArrayOutputStream()
    while (output.size() < limit) {
        coroutine.ensureActive()
        val count = read(buffer, 0, minOf(buffer.size, limit - output.size()))
        coroutine.ensureActive()
        if (count < 0) return output.toByteArray()
        output.write(buffer, 0, count)
    }
    coroutine.ensureActive()
    val overflow = read() != -1
    coroutine.ensureActive()
    return if (overflow) null else output.toByteArray()
}

/** Web item-create default GST for the preset-less path (18%). */
internal const val CATALOG_CSV_DEFAULT_GST_PERCENT = 18

/** Unit fallback when the CSV unit cell is blank (ItemRepository "Nos"). */
internal const val CATALOG_CSV_DEFAULT_UNIT = "Nos"

/**
 * File gates with web copy (CSVImportSheet.tsx handleFile):
 * extension first ("Only .csv files are accepted."), then size
 * ("File exceeds 5 MB limit."). [limitBytes] is a test seam so the
 * 5MB branch needs no large fixture. Null fileName/size skip that
 * gate (SAF may not report them).
 */
fun csvImportFileError(
    fileName: String?,
    sizeBytes: Long,
    limitBytes: Long = CATALOG_CSV_MAX_BYTES,
): String? {
    if (fileName != null && !fileName.lowercase(Locale.ROOT).endsWith(".csv")) {
        return "Only .csv files are accepted."
    }
    if (sizeBytes > limitBytes) {
        return "File exceeds 5 MB limit."
    }
    return null
}

private fun normalizeHeader(value: String): String =
    value.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

/**
 * Auto-mapping with exact-match priority and exclusive claiming
 * (fix round 1 ruling: do NOT reproduce the web autoMap double-claim
 * bug, CSVImportSheet.tsx:127-136, where per-field independent
 * includes-matching maps BOTH unit and costPrice onto "Unit Cost").
 * Pass 1 claims exact normalized matches; pass 2 runs the web
 * includes/reverse-includes heuristic only for still-unmapped
 * fields against still-unclaimed headers. Returns fieldKey ->
 * header index.
 */
fun autoMapCsvHeaders(
    csvHeaders: List<String>,
    fields: List<CsvImportFieldDef> = CATALOG_CSV_IMPORT_FIELDS,
): Map<String, Int> {
    val normalizedHeaders = csvHeaders.map { normalizeHeader(it) }
    val claimed = BooleanArray(csvHeaders.size)
    val mapping = LinkedHashMap<String, Int>()
    // Pass 1: exact normalized equality, exclusive.
    for (field in fields) {
        val normalizedLabel = normalizeHeader(field.label)
        val index = normalizedHeaders.indices.firstOrNull { i ->
            !claimed[i] && normalizedHeaders[i].isNotEmpty() && normalizedHeaders[i] == normalizedLabel
        } ?: continue
        mapping[field.key] = index
        claimed[index] = true
    }
    // Pass 2: web includes heuristic (either direction), unclaimed only.
    for (field in fields) {
        if (field.key in mapping) continue
        val normalizedLabel = normalizeHeader(field.label)
        val index = normalizedHeaders.indices.firstOrNull { i ->
            val normalized = normalizedHeaders[i]
            !claimed[i] && normalized.isNotEmpty() &&
                (normalized.contains(normalizedLabel) || normalizedLabel.contains(normalized))
        } ?: continue
        mapping[field.key] = index
        claimed[index] = true
    }
    return mapping
}

/**
 * Project parsed rows through [mapping] (web mappedRows): only
 * mapped fields appear; missing cells read as "".
 */
fun mapCsvRows(
    headers: List<String>,
    rows: List<List<String>>,
    mapping: Map<String, Int>,
    fields: List<CsvImportFieldDef> = CATALOG_CSV_IMPORT_FIELDS,
): List<Map<String, String>> = rows.map { mapRow(headers, it, mapping, fields) }

private fun mapRow(
    headers: List<String>,
    row: List<String>,
    mapping: Map<String, Int>,
    fields: List<CsvImportFieldDef>,
): Map<String, String> {
    val obj = LinkedHashMap<String, String>()
    for (field in fields) {
        val index = mapping[field.key]
        if (index != null && index in headers.indices) {
            obj[field.key] = row.getOrElse(index) { "" }
        }
    }
    return obj
}

/** One validated row (web ValidatedRow). */
data class ValidatedCsvRow(
    val data: Map<String, String>,
    val errors: List<String>,
    val warnings: List<String>,
)

/**
 * Validation (web validateRows plus supplier resolution): required
 * non-blank ("Missing required field: <label>"), numeric parse
 * ("<label> must be a number"), SKU uniqueness case-insensitive vs
 * existing + within-file ("Duplicate SKU"), unknown category warns
 * only: New category: "<name>". A mapped Supplier cell resolves via
 * resolveSupplierId against [suppliers]; its warning (inactive /
 * unknown / ambiguous) is appended to the row warnings. An empty
 * cell or an unmapped Supplier field warns never.
 */
fun validateCsvRows(
    mappedRows: List<Map<String, String>>,
    fields: List<CsvImportFieldDef> = CATALOG_CSV_IMPORT_FIELDS,
    existingSkus: List<String>,
    knownCategories: List<String>,
    suppliers: List<SupplierLookupEntry> = emptyList(),
): List<ValidatedCsvRow> = validateRecords(mappedRows.asSequence(), fields, existingSkus, knownCategories, suppliers)

private fun validateRecords(
    mappedRows: Sequence<Map<String, String>>,
    fields: List<CsvImportFieldDef>,
    existingSkus: List<String>,
    knownCategories: List<String>,
    suppliers: List<SupplierLookupEntry>,
): List<ValidatedCsvRow> {
    val seenSkus = existingSkus.map { it.lowercase(Locale.ROOT) }.toMutableSet()
    val fileSkus = mutableSetOf<String>()
    val categorySet = knownCategories.map { it.lowercase(Locale.ROOT) }.toSet()

    return mappedRows.mapTo(mutableListOf()) { row ->
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        for (field in fields) {
            if (field.required && row[field.key]?.trim().isNullOrEmpty()) {
                errors += "Missing required field: ${field.label}"
            }
        }
        for (field in fields) {
            val raw = row[field.key]?.trim()
            if (field.numeric && !raw.isNullOrEmpty()) {
                val value = raw.toDoubleOrNull()
                if (value == null || !value.isFinite()) {
                    errors += "${field.label} must be a number"
                }
            }
        }

        val sku = row["sku"]?.trim()?.lowercase(Locale.ROOT)
        if (!sku.isNullOrEmpty()) {
            if (sku in seenSkus || sku in fileSkus) {
                errors += "Duplicate SKU"
            } else {
                fileSkus += sku
            }
        }

        val category = row["category"]?.trim()
        if (!category.isNullOrEmpty() && category.lowercase(Locale.ROOT) !in categorySet) {
            warnings += "New category: \"$category\""
        }

        row["supplier"]?.let { cell ->
            resolveSupplierId(suppliers, cell).warning?.let { warnings += it }
        }

        ValidatedCsvRow(data = row, errors = errors, warnings = warnings)
    }
}

/**
 * Result summary (web src/lib/mutation-feedback.ts
 * importResultMessage, verbatim semantics).
 */
fun importResultMessage(created: Int, failed: Int, reasons: List<String>): String {
    val firstReason = reasons.firstOrNull { it.trim().isNotEmpty() }?.trim()
    return when {
        failed == 0 && firstReason == null -> "Imported $created successfully."
        failed == 0 -> "Imported $created with warnings. First warning: $firstReason"
        firstReason != null -> "Imported $created, $failed failed. First failure: $firstReason"
        else -> "Imported $created, $failed failed."
    }
}

/** Execution outcome (web onImport return shape). */
data class CsvImportOutcome(
    val created: Int,
    val failed: Int,
    val reasons: List<String>,
)

/**
 * A mapped numeric cell passed validation (finite double) but does
 * not convert to milli/paise Long (e.g. 1e30, hex-float). Surfaced
 * as a per-row failure reason by the executor - never silently 0.
 */
internal class CsvImportConversionException(message: String) : Exception(message)

private fun csvQuantityMilli(raw: String?, label: String): Long {
    val text = raw?.trim().takeIf { !it.isNullOrEmpty() } ?: return 0L
    return try {
        BigDecimal(text).movePointRight(3)
            .setScale(0, RoundingMode.HALF_UP).longValueExact()
    } catch (e: ArithmeticException) {
        throw CsvImportConversionException("$label is too large")
    } catch (e: NumberFormatException) {
        // Finite per Double.parseDouble (validation) but not a
        // decimal BigDecimal can read, e.g. hex-float "0x1.8p1".
        throw CsvImportConversionException("$label must be a number")
    }
}

private fun csvMoneyPaise(raw: String?, label: String): Long {
    val text = raw?.trim().takeIf { !it.isNullOrEmpty() } ?: return 0L
    return try {
        BigDecimal(text).movePointRight(2)
            .setScale(0, RoundingMode.HALF_UP).longValueExact()
    } catch (e: ArithmeticException) {
        throw CsvImportConversionException("$label is too large")
    } catch (e: NumberFormatException) {
        throw CsvImportConversionException("$label must be a number")
    }
}

/**
 * Build the preset-less create input for one valid row (web
 * app.catalog.tsx onImport via itemFromFormSaveData): category by
 * case-insensitive exact live name else null (ItemRepository then
 * seeds/falls back to Uncategorized); blank numerics read as 0
 * except Reorder Point, where unmapped/blank stays null so the
 * settings default applies.
 */
fun buildCatalogImportInput(
    row: Map<String, String>,
    categories: List<CategoryEntity>,
    suppliers: List<SupplierLookupEntry> = emptyList(),
): ItemInput {
    fun text(key: String): String? =
        row[key]?.trim()?.takeIf { it.isNotEmpty() }

    val categoryName = text("category")
    val categoryId = categoryName?.let { name ->
        categories.firstOrNull { it.name.equals(name, ignoreCase = true) }?.id
    }
    val reorderText = row["reorderPoint"]?.trim()?.takeIf { it.isNotEmpty() }

    return ItemInput(
        name = text("name") ?: "",
        brand = text("brand"),
        modelNo = text("modelNo"),
        categoryId = categoryId,
        gstRatePercent = CATALOG_CSV_DEFAULT_GST_PERCENT,
        unit = text("unit") ?: CATALOG_CSV_DEFAULT_UNIT,
        currentStock = Quantity(csvQuantityMilli(row["quantity"], "Quantity")),
        reorderPoint = reorderText?.let { Quantity(csvQuantityMilli(it, "Reorder Point")) },
        costPrice = Money(csvMoneyPaise(row["costPrice"], "Unit Cost")),
        sellingPrice = Money(csvMoneyPaise(row["sellingPrice"], "Price")),
        barcode = text("barcode"),
        sku = text("sku"),
        supplierId = resolveSupplierId(suppliers, row["supplier"] ?: "").id,
    )
}

/**
 * Execute valid rows sequentially via [createItem] (web handler:
 * per-row try/catch, NOT atomic). Reasons use the web format
 * "Row <n>: <name|sku|Row>: <message>" with n counting valid rows
 * only; category warnings (preview-only in web) are also recorded
 * as reasons so an Uncategorized landing is visible in the result.
 * [onRowProcessed] reports completed attempts, successful or not, in order.
 */
suspend fun executeCatalogCsvImport(
    validatedRows: List<ValidatedCsvRow>,
    categories: List<CategoryEntity>,
    suppliers: List<SupplierLookupEntry> = emptyList(),
    onRowProcessed: (Int) -> Unit = {},
    createItem: suspend (ItemInput) -> ItemResult,
): CsvImportOutcome {
    val validRows = validatedRows.filter { it.errors.isEmpty() }
    var created = 0
    var failed = 0
    val reasons = mutableListOf<String>()
    validRows.forEachIndexed { index, validated ->
        val row = validated.data
        val label = row["name"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: row["sku"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Row"
        val result = try {
            createItem(buildCatalogImportInput(row, categories, suppliers))
        } catch (e: CancellationException) {
            throw e
        } catch (e: CsvImportConversionException) {
            ItemResult.Failure(
                com.shoppi.data.catalog.ItemFailure.STORAGE,
                e.message ?: "Import failed.",
            )
        } catch (e: Exception) {
            ItemResult.Failure(
                com.shoppi.data.catalog.ItemFailure.STORAGE,
                e.message ?: "Import failed.",
            )
        }
        when (result) {
            is ItemResult.Success -> {
                created++
                for (warning in validated.warnings) {
                    reasons += "Row ${index + 1}: $label: $warning"
                }
            }
            is ItemResult.Failure -> {
                failed++
                reasons += "Row ${index + 1}: $label: ${result.message}"
            }
        }
        onRowProcessed(index + 1)
    }
    return CsvImportOutcome(created = created, failed = failed, reasons = reasons)
}

// ---------- wizard state (pure transitions, JVM-tested) ----------

enum class CsvImportStep { SOURCE, MAPPING, PREVIEW, RESULT }

/** Hoisted wizard state (web CSVImportSheet useState cluster). */
data class CatalogCsvWizardState(
    val step: CsvImportStep = CsvImportStep.SOURCE,
    val fileName: String = "",
    val fileError: String? = null,
    val headers: List<String> = emptyList(),
    val rowCount: Int = 0,
    // Replay the bounded snapshot for manual remapping without reopening a mutable URI.
    internal val source: ByteArray = byteArrayOf(),
    val mapping: Map<String, Int> = emptyMap(),
    val validated: List<ValidatedCsvRow> = emptyList(),
    val importing: Boolean = false,
    val outcome: CsvImportOutcome? = null,
) {
    val validRows: List<ValidatedCsvRow> get() = validated.filter { it.errors.isEmpty() }
    val previewRows: List<ValidatedCsvRow> get() = validated.take(20)
    val validCount: Int get() = validated.count { it.errors.isEmpty() }
    val errorCount: Int get() = validated.count { it.errors.isNotEmpty() }
    val warningCount: Int get() =
        validated.count { it.warnings.isNotEmpty() && it.errors.isEmpty() }
    val unmappedRequired: List<CsvImportFieldDef>
        get() = CATALOG_CSV_IMPORT_FIELDS.filter { it.required && it.key !in mapping }
}

/**
 * Parse picked file [text] into [state] (web reader.onload): no
 * detectable columns keeps step SOURCE with web copy; otherwise
 * auto-map and advance to MAPPING.
 */
fun loadCatalogCsvText(
    state: CatalogCsvWizardState,
    fileName: String,
    text: String,
): CatalogCsvWizardState = loadCatalogCsv(state, fileName, text.toByteArray()) {}

private fun loadCatalogCsv(
    state: CatalogCsvWizardState,
    fileName: String,
    bytes: ByteArray,
    checkActive: () -> Unit,
): CatalogCsvWizardState {
    val records = CsvEngine.rows(bytes.inputStream().reader(Charsets.UTF_8), checkActive).iterator()
    if (!records.hasNext()) {
        return state.copy(
            fileName = fileName,
            fileError = "Could not detect any columns. Check the file format.",
            step = CsvImportStep.SOURCE,
        )
    }
    val headers = records.next()
    return state.copy(
        fileName = fileName,
        fileError = null,
        headers = headers,
        source = bytes,
        rowCount = records.asSequence().count(),
        mapping = autoMapCsvHeaders(headers),
        validated = emptyList(),
        outcome = null,
        importing = false,
        step = CsvImportStep.MAPPING,
    )
}

internal fun CatalogCsvWizardState.preview(
    existingSkus: List<String>,
    knownCategories: List<String>,
    suppliers: List<SupplierLookupEntry> = emptyList(),
    checkActive: () -> Unit = {},
): CatalogCsvWizardState {
    val rows = CsvEngine.rows(source.inputStream().reader(Charsets.UTF_8), checkActive)
        .drop(1).map { mapRow(headers, it, mapping, CATALOG_CSV_IMPORT_FIELDS) }
    return copy(
        validated = validateRecords(rows, CATALOG_CSV_IMPORT_FIELDS, existingSkus, knownCategories, suppliers),
        step = CsvImportStep.PREVIEW,
    )
}

// ---------- wizard UI ----------

/**
 * Import wizard sheet (web CSVImportSheet steps + copy; native
 * Material 3 layout via ShoppiAdaptiveSheet). File picking uses SAF
 * OpenDocument (text/csv + wildcard fallback); bytes are read on
 * Dispatchers.IO. [existingSkus] is fetched at validate time;
 * execution delegates to [onImport] (CatalogViewModel performs the
 * sequential creates and refreshes the list).
 */
@Composable
fun CatalogCsvImportSheet(
    knownCategories: List<String>,
    suppliers: List<SupplierLookupEntry> = emptyList(),
    existingSkus: suspend () -> List<String>,
    onImport: suspend (List<ValidatedCsvRow>, (Int) -> Unit) -> CsvImportOutcome,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val wizardState = remember { mutableStateOf(CatalogCsvWizardState()) }
    var wizard by wizardState
    var processedRows by remember { mutableStateOf<Int?>(null) }
    var importingRows by remember { mutableStateOf(0) }
    var intakeJob by remember { mutableStateOf<Job?>(null) }

    val openDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            intakeJob?.cancel()
            intakeJob = scope.launch {
                val current = wizard
                wizard = try {
                    withContext(Dispatchers.IO) {
                        val resolver = context.contentResolver
                        val displayName = try {
                            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                                ?.use { cursor ->
                                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                    if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                                }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null // Provider metadata is optional.
                        }
                        val fileName = displayName.orEmpty()
                        val gateError = csvImportFileError(displayName, 0)
                        if (gateError != null) {
                            return@withContext current.copy(fileName = fileName, fileError = gateError)
                        }
                        val stream = resolver.openInputStream(uri)
                            ?: return@withContext current.copy(fileError = "Failed to read file.")
                        val bytes = stream.use { it.readCatalogCsvBytes(CATALOG_CSV_MAX_BYTES.toInt()) }
                            ?: return@withContext current.copy(
                                fileName = fileName,
                                fileError = "File exceeds 5 MB limit.",
                            )
                        withContext(Dispatchers.Default) {
                            loadCatalogCsv(current, fileName, bytes) { coroutineContext.ensureActive() }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    current.copy(fileError = "Failed to read file.")
                }
            }
        }
    }

    ShoppiAdaptiveSheet(
        onDismiss = { if (!wizard.importing) onDismiss() },
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        ) {
            Text(
                text = "Import items",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.testTag("csvImportTitle"),
            )
            if (!wizard.importing) {
                Text(
                    text = when (wizard.step) {
                        CsvImportStep.SOURCE -> "Upload a CSV file to import."
                        CsvImportStep.MAPPING -> "Map CSV columns to fields."
                        CsvImportStep.PREVIEW -> "Review validation results before importing."
                        CsvImportStep.RESULT -> "Import complete."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            when (wizard.step) {
                CsvImportStep.SOURCE -> {
                    ShoppiButton(
                        text = "Choose CSV file",
                        onClick = {
                            openDocument.launch(arrayOf("text/csv", "*/*"))
                        },
                        leadingIcon = ShoppiIcons.UploadFile,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("csvChooseFileButton"),
                    )
                    Text(
                        text = ".csv only, max 5 MB",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    wizard.fileError?.let { error ->
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("csvFileError").shoppiPoliteLiveRegion(),
                        )
                    }
                }

                CsvImportStep.MAPPING -> {
                    Text(
                        text = "${wizard.fileName} — ${wizard.rowCount} rows, ${wizard.headers.size} columns",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("csvFileSummary"),
                    )
                    val headerOptions = listOf(-1) + wizard.headers.indices.toList()
                    for (field in CATALOG_CSV_IMPORT_FIELDS) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.weight(0.6f)) {
                                Text(text = field.label, style = MaterialTheme.typography.bodyMedium)
                                if (field.required) {
                                    Text(
                                        text = "Required",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            ShoppiDropdownField(
                                value = wizard.mapping[field.key],
                                onSelect = { selected ->
                                    wizard = wizard.copy(
                                        mapping = wizard.mapping.toMutableMap().apply {
                                            if (selected < 0) remove(field.key) else put(field.key, selected)
                                        },
                                    )
                                },
                                options = headerOptions,
                                optionLabel = { index ->
                                    if (index < 0) "— Skip —" else wizard.headers[index]
                                },
                                label = field.label,
                                placeholder = "Skip",
                                modifier = Modifier.weight(1f).testTag("csvMap-${field.key}"),
                            )
                        }
                    }
                    if (wizard.unmappedRequired.isNotEmpty()) {
                        Text(
                            text = "Required fields not mapped: " +
                                wizard.unmappedRequired.joinToString(", ") { it.label },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("csvUnmappedRequired"),
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ShoppiTextButton(
                            text = "Back",
                            onClick = {
                                wizard = CatalogCsvWizardState()
                            },
                        )
                        ShoppiButton(
                            text = "Validate",
                            enabled = wizard.unmappedRequired.isEmpty(),
                            onClick = {
                                scope.launch {
                                    val current = wizard
                                    val skus = existingSkus()
                                    val validated = withContext(Dispatchers.Default) {
                                        current.preview(skus, knownCategories, suppliers) {
                                            coroutineContext.ensureActive()
                                        }
                                    }
                                    if (wizard !== current) return@launch
                                    wizard = validated
                                }
                            },
                            modifier = Modifier.testTag("csvValidateButton"),
                        )
                    }
                }

                CsvImportStep.PREVIEW -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                        modifier = Modifier.testTag("csvPreviewCounts"),
                    ) {
                        Text(
                            text = "${wizard.validCount} valid",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.testTag("csvValidCount"),
                        )
                        if (wizard.errorCount > 0) {
                            Text(
                                text = "${wizard.errorCount} errors",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("csvErrorCount"),
                            )
                        }
                        if (wizard.warningCount > 0) {
                            Text(
                                text = "${wizard.warningCount} warnings",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("csvWarningCount"),
                            )
                        }
                    }
                    val previewFields = CATALOG_CSV_IMPORT_FIELDS
                        .filter { it.key in wizard.mapping }
                        .take(5)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .testTag("csvPreviewTable"),
                    ) {
                        Row(modifier = Modifier.padding(vertical = ShoppiSpacing.small)) {
                            Text(text = "#", modifier = Modifier.padding(end = ShoppiSpacing.medium))
                            for (field in previewFields) {
                                Text(
                                    text = field.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(end = ShoppiSpacing.medium),
                                )
                            }
                            Text(text = "Status", style = MaterialTheme.typography.labelMedium)
                        }
                        wizard.previewRows.forEachIndexed { index, validatedRow ->
                            Row(
                                modifier = Modifier
                                    .padding(vertical = ShoppiSpacing.small)
                                    .testTag("csvPreviewRow-$index"),
                            ) {
                                Text(
                                    text = "${index + 1}",
                                    modifier = Modifier.padding(end = ShoppiSpacing.medium),
                                )
                                for (field in previewFields) {
                                    Text(
                                        text = validatedRow.data[field.key]?.takeIf { it.isNotEmpty() } ?: "—",
                                        modifier = Modifier.padding(end = ShoppiSpacing.medium),
                                    )
                                }
                                val statusText = validatedRow.errors.firstOrNull()
                                    ?: validatedRow.warnings.firstOrNull()
                                    ?: "OK"
                                Text(
                                    text = statusText,
                                    color = if (validatedRow.errors.isNotEmpty()) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                            }
                        }
                    }
                    if (wizard.validated.size > 20) {
                        Text(
                            text = "Showing first 20 of ${wizard.validated.size} rows",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ShoppiTextButton(
                            text = "Back",
                            onClick = {
                                wizard = wizard.copy(step = CsvImportStep.MAPPING, validated = emptyList())
                            },
                        )
                        if (wizard.validCount == 0) {
                            ShoppiButton(
                                text = "No valid rows",
                                enabled = false,
                                onClick = {},
                                modifier = Modifier.testTag("csvStartImportButton"),
                            )
                        } else {
                            ShoppiButton(
                                text = if (wizard.errorCount > 0) {
                                    "Import ${wizard.validCount} Valid Rows"
                                } else {
                                    "Import ${wizard.validCount} Rows"
                                },
                                onClick = {
                                    val rowsToImport = wizard.validRows
                                    importingRows = rowsToImport.size
                                    processedRows = null
                                    wizard = CatalogCsvWizardState(
                                        step = CsvImportStep.RESULT,
                                        importing = true,
                                        outcome = null,
                                    )
                                    scope.launch {
                                        val outcome = onImport(rowsToImport) { processedRows = it }
                                        wizard = wizard.copy(importing = false, outcome = outcome)
                                    }
                                },
                                modifier = Modifier.testTag("csvStartImportButton"),
                            )
                        }
                    }
                }

                CsvImportStep.RESULT -> {
                    if (wizard.importing) {
                        CatalogCsvImportProgress(processedRows, importingRows)
                    } else {
                        val outcome = wizard.outcome
                        if (outcome != null) {
                            val title = when {
                                outcome.failed > 0 -> "Import finished with errors"
                                outcome.reasons.isNotEmpty() -> "Import Complete with warnings"
                                else -> "Import Complete"
                            }
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.testTag("csvResultTitle"),
                            )
                            Text(
                                text = "${outcome.created} items created" +
                                    if (outcome.failed > 0) ", ${outcome.failed} failed" else "",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("csvResultSummary"),
                            )
                            Text(
                                text = importResultMessage(
                                    outcome.created, outcome.failed, outcome.reasons,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("csvResultMessage"),
                            )
                            if (outcome.reasons.isNotEmpty()) {
                                Text(text = "Row issues", style = MaterialTheme.typography.labelLarge)
                                Column(
                                    modifier = Modifier.testTag("csvResultReasons"),
                                    verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                                ) {
                                    for (reason in outcome.reasons) {
                                        Text(
                                            text = reason,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                        }
                        ShoppiButton(
                            text = "Done",
                            onClick = onDismiss,
                            modifier = Modifier.testTag("csvDoneButton"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun CatalogCsvImportProgress(processed: Int?, total: Int) {
    val modifier = Modifier.fillMaxWidth().testTag("csvImportingText")
    val label = "Importing rows…"
    if (processed == null || total <= 0) {
        ShoppiLoadingState(message = label, modifier = modifier)
    } else {
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
            Text("$label $processed of $total processed", style = MaterialTheme.typography.bodyMedium)
            ShoppiLinearProgress(
                progress = { processed.toFloat() / total },
                modifier = Modifier.fillMaxWidth().testTag("csvImportProgress")
                    .semantics { contentDescription = "CSV rows processed" },
            )
        }
    }
}
