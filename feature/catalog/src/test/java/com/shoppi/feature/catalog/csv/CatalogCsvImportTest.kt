package com.shoppi.feature.catalog.csv

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.catalog.ItemFailure
import com.shoppi.data.catalog.ItemInput
import com.shoppi.data.catalog.ItemResult
import com.shoppi.feature.catalog.catTv
import com.shoppi.feature.catalog.testCategories
import com.shoppi.feature.catalog.testItem
import com.shoppi.model.party.SupplierLookupEntry
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * Pure CSV import/export logic pins (web CSVImportSheet.tsx
 * autoMap/validateRows/handleFile, app.catalog.tsx importFields +
 * csvColumns + import handler, mutation-feedback.ts
 * importResultMessage). Android deviations pinned here: no
 * Description field (dropped-on-save),
 * no HSN/GST fields (web dead reads), GST create default 18,
 * unmapped/blank Reorder Point -> settings default (null input).
 */
class CatalogCsvImportTest {
    @Test fun fiveMiBClassPreviewHeap() {
        val csv = ("Name,Quantity,Ignored\n" + ("Widget,2," + "x".repeat(250) + "\n").repeat(20000)).toByteArray()
        val runtime = Runtime.getRuntime()
        fun used(): Long {
            System.gc()
            return runtime.totalMemory() - runtime.freeMemory()
        }
        val before = used()
        val state = loadCatalogCsvText(CatalogCsvWizardState(), "items.csv", csv.decodeToString())
        val preview = state.preview(emptyList(), emptyList())
        println("CSV_HEAP bytes=${csv.size} retained=${used() - before}")
        assertThat(preview.validated).hasSize(20000)
        assertThat(preview.previewRows).hasSize(20)
        assertThat(preview.validated.last().data).doesNotContainKey("ignored")
    }

    @Test fun remapReplaysLogicalRowsAndTracksDuplicatesAcrossRecords() {
        val state = loadCatalogCsvText(CatalogCsvWizardState(), "items.csv",
            "Name,Other,SKU\r\nold,\"new\nname\",A\r\n,,\r\nold,last,a")
        val preview = state.copy(mapping = state.mapping + ("name" to 1)).preview(emptyList(), emptyList())
        assertThat(preview.rowCount).isEqualTo(2)
        assertThat(preview.previewRows.map { it.data["name"] }).containsExactly("new\nname", "last").inOrder()
        assertThat(preview.validated.last().errors).contains("Duplicate SKU")
    }

    @Test
    fun streamAcceptsLimitAndStopsAfterOneOverflowByte() = runTest {
        val limit = CATALOG_CSV_MAX_BYTES.toInt()
        val payload = ByteArray(limit + 10)
        for (size in (limit - 1)..limit) {
            val input = ByteArrayInputStream(payload, 0, size)
            assertThat(input.readCatalogCsvBytes(limit)?.size).isEqualTo(size)
        }
        val oversized = ByteArrayInputStream(payload)
        assertThat(oversized.readCatalogCsvBytes(limit)).isNull()
        assertThat(oversized.available()).isEqualTo(9)
    }

    @Test
    fun cancelledStreamStopsAfterTheInFlightChunk() = runTest {
        var reads = 0
        var returned = false
        val reader = launch {
            val readerJob = coroutineContext.job
            val input = object : ByteArrayInputStream(ByteArray(16_384)) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    reads++
                    return super.read(buffer, offset, length).also { readerJob.cancel() }
                }
            }
            input.use { it.readCatalogCsvBytes(16_384) }
            returned = true
        }
        reader.join()

        assertThat(reader.isCancelled).isTrue()
        assertThat(reads).isEqualTo(1)
        assertThat(returned).isFalse()
    }

    @Test
    fun importFieldsMatchWebCatalogSetMinusDeviations() {
        assertThat(CATALOG_CSV_IMPORT_FIELDS.map { it.key to it.label }).containsExactly(
            "name" to "Name",
            "sku" to "SKU",
            "brand" to "Brand",
            "modelNo" to "Model",
            "category" to "Category",
            "supplier" to "Supplier",
            "quantity" to "Quantity",
            "reorderPoint" to "Reorder Point",
            "unit" to "Unit",
            "costPrice" to "Unit Cost",
            "sellingPrice" to "Price",
            "barcode" to "Barcode",
        ).inOrder()
        assertThat(CATALOG_CSV_IMPORT_FIELDS.filter { it.required }.map { it.key })
            .containsExactly("name", "sku")
        assertThat(CATALOG_CSV_IMPORT_FIELDS.filter { it.numeric }.map { it.key })
            .containsExactly("quantity", "reorderPoint", "costPrice", "sellingPrice")
    }

    @Test
    fun autoMapMatchesByNormalizedEqualityAndIncludes() {
        val headers = listOf("Item Name", "SKU Code", "Price (INR)", "Ignored")
        val mapping = autoMapCsvHeaders(headers)
        assertThat(mapping["name"]).isEqualTo(0)
        assertThat(mapping["sku"]).isEqualTo(1)
        assertThat(mapping["sellingPrice"]).isEqualTo(2)
        assertThat(mapping).doesNotContainKey("brand")
    }

    @Test
    fun autoMapOnExportHeadersDoesNotDoubleClaimUnitCost() {
        // Export-shaped headers: "Unit Cost" present, no exact "Unit".
        // Exact claims win exclusively, so costPrice takes Unit Cost
        // and unit stays unmapped (Nos fallback downstream).
        val headers = listOf(
            "Name", "SKU", "Model", "Brand", "Category", "Supplier",
            "Quantity", "Reorder Point", "Unit Cost", "Price", "Status",
        )
        val mapping = autoMapCsvHeaders(headers)
        assertThat(mapping["costPrice"]).isEqualTo(8)
        assertThat(mapping).doesNotContainKey("unit")
        assertThat(mapping.values.toSet()).hasSize(mapping.size)
        assertThat(mapping["name"]).isEqualTo(0)
        assertThat(mapping["category"]).isEqualTo(4)
        assertThat(mapping["supplier"]).isEqualTo(5)
        assertThat(mapping["reorderPoint"]).isEqualTo(7)
        assertThat(mapping["sellingPrice"]).isEqualTo(9)
    }

    @Test
    fun manualOverrideMappingWinsOverAutoMap() {
        val headers = listOf("Col A", "Col B")
        val rows = listOf(listOf("va", "vb"))
        val mapping = mapOf("name" to 1, "sku" to 0)
        val mapped = mapCsvRows(headers, rows, mapping)
        assertThat(mapped.single()["name"]).isEqualTo("vb")
        assertThat(mapped.single()["sku"]).isEqualTo("va")
        assertThat(mapped.single()).doesNotContainKey("brand")
    }

    @Test
    fun validateReportsRequiredNumericDuplicateSkuAndCategoryWarning() {
        val fields = CATALOG_CSV_IMPORT_FIELDS
        fun row(vararg pairs: Pair<String, String>) = validateCsvRows(
            listOf(mapOf(*pairs)), fields,
            existingSkus = listOf("SKU-1"),
            knownCategories = listOf("Televisions"),
        ).single()

        val blankName = row("name" to " ", "sku" to "X1")
        assertThat(blankName.errors).containsExactly("Missing required field: Name")

        val badNumeric = row("name" to "N", "sku" to "X2", "quantity" to "abc")
        assertThat(badNumeric.errors).containsExactly("Quantity must be a number")

        val dupExisting = row("name" to "N", "sku" to "sku-1")
        assertThat(dupExisting.errors).containsExactly("Duplicate SKU")

        val unknownCat = row("name" to "N", "sku" to "X3", "category" to "Widgets")
        assertThat(unknownCat.errors).isEmpty()
        assertThat(unknownCat.warnings).containsExactly("New category: \"Widgets\"")

        val knownCat = row("name" to "N", "sku" to "X4", "category" to "televisions")
        assertThat(knownCat.warnings).isEmpty()
    }

    @Test
    fun validateDuplicateSkuWithinFileIsCaseInsensitive() {
        val rows = listOf(
            mapOf("name" to "A", "sku" to "DUP-1"),
            mapOf("name" to "B", "sku" to "dup-1"),
        )
        val validated = validateCsvRows(rows, CATALOG_CSV_IMPORT_FIELDS, emptyList(), emptyList())
        assertThat(validated[0].errors).isEmpty()
        assertThat(validated[1].errors).containsExactly("Duplicate SKU")
    }

    @Test
    fun fileGateUsesWebMessagesAndLimitSeam() {
        assertThat(csvImportFileError("items.txt", 10)).isEqualTo("Only .csv files are accepted.")
        assertThat(csvImportFileError("items.csv", CATALOG_CSV_MAX_BYTES + 1))
            .isEqualTo("File exceeds 5 MB limit.")
        assertThat(csvImportFileError("items.CSV", CATALOG_CSV_MAX_BYTES)).isNull()
        // Small-limit seam: no 5MB fixture needed.
        assertThat(csvImportFileError("items.csv", 101, limitBytes = 100))
            .isEqualTo("File exceeds 5 MB limit.")
        assertThat(csvImportFileError("items.csv", 100, limitBytes = 100)).isNull()
    }

    @Test
    fun importResultMessageMirrorsWebMutationFeedback() {
        assertThat(importResultMessage(3, 0, emptyList()))
            .isEqualTo("Imported 3 successfully.")
        assertThat(importResultMessage(3, 0, listOf("Row 1: X: warn")))
            .isEqualTo("Imported 3 with warnings. First warning: Row 1: X: warn")
        assertThat(importResultMessage(2, 1, listOf("Row 3: Y: boom")))
            .isEqualTo("Imported 2, 1 failed. First failure: Row 3: Y: boom")
        assertThat(importResultMessage(0, 2, emptyList()))
            .isEqualTo("Imported 0, 2 failed.")
    }

    @Test
    fun loadTextRejectsUndetectableColumns() {
        val state = loadCatalogCsvText(CatalogCsvWizardState(), "empty.csv", "")
        assertThat(state.fileError).isEqualTo("Could not detect any columns. Check the file format.")
        assertThat(state.step).isEqualTo(CsvImportStep.SOURCE)
    }

    @Test
    fun loadTextAutoMapsAndAdvancesToMapping() {
        val state = loadCatalogCsvText(
            CatalogCsvWizardState(),
            "items.csv",
            "SKU,Name,Quantity\nS1,Widget,2",
        )
        assertThat(state.step).isEqualTo(CsvImportStep.MAPPING)
        assertThat(state.mapping["sku"]).isEqualTo(0)
        assertThat(state.mapping["name"]).isEqualTo(1)
        assertThat(state.mapping["quantity"]).isEqualTo(2)
        assertThat(state.rowCount).isEqualTo(1)
    }

    @Test
    fun executeBuildsInputsSequentiallyWithPerRowReasons() = runTest {
        val created = mutableListOf<ItemInput>()
        val createItem: suspend (ItemInput) -> ItemResult = { input ->
            created += input
            if (input.sku == "BAD-1") {
                ItemResult.Failure(ItemFailure.VALIDATION, "boom")
            } else {
                ItemResult.Success("id-" + input.sku)
            }
        }
        val valid = listOf(
            ValidatedCsvRow(
                data = mapOf(
                    "name" to "Known Cat Item", "sku" to "K1",
                    "category" to "televisions", "quantity" to "2.5",
                    "costPrice" to "1499.50", "sellingPrice" to "1999",
                    "barcode" to "  ", "unit" to " ",
                ),
                errors = emptyList(), warnings = emptyList(),
            ),
            ValidatedCsvRow(
                data = mapOf(
                    "name" to "Unknown Cat Item", "sku" to "U1",
                    "category" to "Widgets", "quantity" to "3",
                    "reorderPoint" to "4",
                ),
                errors = emptyList(),
                warnings = listOf("New category: \"Widgets\""),
            ),
            ValidatedCsvRow(
                data = mapOf("name" to "Bad", "sku" to "BAD-1"),
                errors = emptyList(), warnings = emptyList(),
            ),
            ValidatedCsvRow(
                data = mapOf("name" to "Skipped", "sku" to "S1"),
                errors = listOf("Duplicate SKU"), warnings = emptyList(),
            ),
        )

        val progress = mutableListOf<Pair<Int, Int>>()
        val outcome = executeCatalogCsvImport(
            valid,
            testCategories,
            onRowProcessed = { count -> progress += count to created.size },
            createItem = createItem,
        )

        assertThat(outcome.created).isEqualTo(2)
        assertThat(outcome.failed).isEqualTo(1)
        assertThat(created.map { it.sku }).containsExactly("K1", "U1", "BAD-1").inOrder()
        assertThat(progress).containsExactly(1 to 1, 2 to 2, 3 to 3).inOrder()
        // Known category: CI exact-name live match.
        assertThat(created[0].categoryId).isEqualTo(catTv.id)
        // Unknown category: null -> repository falls back to Uncategorized.
        assertThat(created[1].categoryId).isNull()
        // Conversions + defaults.
        assertThat(created[0].currentStock.milli).isEqualTo(2500L)
        assertThat(created[0].costPrice.paise).isEqualTo(149950L)
        assertThat(created[0].sellingPrice.paise).isEqualTo(199900L)
        assertThat(created[0].barcode).isNull()
        assertThat(created[0].unit).isEqualTo("Nos")
        assertThat(created[0].gstRatePercent).isEqualTo(18)
        // Reorder Point unmapped -> null (settings default in repository);
        // mapped value used verbatim.
        assertThat(created[0].reorderPoint).isNull()
        assertThat(created[1].reorderPoint?.milli).isEqualTo(4000L)
        // Reasons: web handler format, failure + category warning.
        assertThat(outcome.reasons).containsExactly(
            "Row 2: Unknown Cat Item: New category: \"Widgets\"",
            "Row 3: Bad: boom",
        ).inOrder()
    }

    @Test
    fun executeOverflowNumericsFailPerRowInsteadOfZeroing() = runTest {
        var createCalls = 0
        val valid = listOf(
            ValidatedCsvRow(
                data = mapOf("name" to "BigQty", "sku" to "B1", "quantity" to "1e30"),
                errors = emptyList(), warnings = emptyList(),
            ),
            ValidatedCsvRow(
                data = mapOf("name" to "BigPrice", "sku" to "B2", "sellingPrice" to "1e30"),
                errors = emptyList(), warnings = emptyList(),
            ),
            ValidatedCsvRow(
                // Hex-float: finite via Double.parseDouble validation
                // but unreadable by BigDecimal - must fail per-row,
                // never silently convert to a zero cost price.
                data = mapOf("name" to "HexCost", "sku" to "B3", "costPrice" to "0x1.8p1"),
                errors = emptyList(), warnings = emptyList(),
            ),
            ValidatedCsvRow(
                data = mapOf("name" to "Ok", "sku" to "B4", "quantity" to "2"),
                errors = emptyList(), warnings = emptyList(),
            ),
        )
        val outcome = executeCatalogCsvImport(valid, testCategories) {
            createCalls++
            ItemResult.Success("id")
        }
        assertThat(outcome.created).isEqualTo(1)
        assertThat(outcome.failed).isEqualTo(3)
        assertThat(createCalls).isEqualTo(1)
        assertThat(outcome.reasons).containsExactly(
            "Row 1: BigQty: Quantity is too large",
            "Row 2: BigPrice: Price is too large",
            "Row 3: HexCost: Unit Cost must be a number",
        ).inOrder()
    }

    @Test
    fun executeCancellationPropagatesInsteadOfPerRowFailure() = runTest {
        val valid = listOf(
            ValidatedCsvRow(
                data = mapOf("name" to "X", "sku" to "X1"),
                errors = emptyList(), warnings = emptyList(),
            ),
        )
        var propagated = false
        val progress = mutableListOf<Int>()
        try {
            executeCatalogCsvImport(valid, testCategories, onRowProcessed = { progress += it }) {
                throw kotlinx.coroutines.CancellationException("stop")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            propagated = true
        }
        assertThat(propagated).isTrue()
        assertThat(progress).isEmpty()
    }

    @Test
    fun streamedCatalogMatchesBomAndLegacyBytes() {
        val items = listOf(testItem(
            id = "csv", name = "=SUM(1,2)\n\"₹\"", categoryId = catTv.id,
            sellingPaise = 101L, costPaise = 1L,
        ))
        val golden = CATALOG_CSV_BOM + buildCatalogCsvText(items, emptyMap(), emptyMap())
        val rows = catalogExportRowsSequence(items, emptyMap(), emptyMap())
        val actual = buildString { com.shoppi.model.catalog.CsvEngine.write(this, rows, bom = true) }
        assertThat(actual.toByteArray()).isEqualTo(golden.toByteArray())
    }

    @Test
    fun exportRowsUseWebVisibleColumnsWithSupplierNameLookup() {
        val item = testItem(
            id = "item-1", name = "LG TV X100", brand = "LG", modelNo = "X100",
            categoryId = catTv.id, stockMilli = 5000L, reorderMilli = 1000L,
            sellingPaise = 2199900L, costPaise = 1800000L,
        ).copy(supplierId = "sup-1")
        val noSupplier = testItem(id = "item-2", name = "No Supplier TV", categoryId = catTv.id)
        val rows = catalogExportRows(
            listOf(item, noSupplier),
            mapOf(catTv.id to "Televisions"),
            mapOf("sup-1" to "Alpha Supplies"),
        )
        assertThat(rows[0]).containsExactly(
            "Name", "SKU", "Model", "Brand", "Category", "Supplier",
            "Quantity", "Reorder Point", "Unit Cost", "Price", "Status",
        ).inOrder()
        assertThat(rows[1]).containsExactly(
            "LG TV X100", "SKU-item-1", "X100", "LG", "Televisions", "Alpha Supplies",
            "5", "1", "18000", "21999", "active",
        ).inOrder()
        // Null supplierId (and unknown ids) export blank, never fabricated.
        assertThat(rows[2][5]).isEmpty()
    }

    @Test
    fun validateSupplierResolutionWarningsMatchWebItemSupplier() {
        val suppliers = listOf(
            SupplierLookupEntry("sup-alpha", "Alpha Supplies", isActive = true),
            SupplierLookupEntry("sup-old", "Old Partner", isActive = false),
            SupplierLookupEntry("sup-twin-1", "Twin Traders", isActive = true),
            SupplierLookupEntry("sup-twin-2", "twin traders", isActive = true),
        )
        fun row(vararg pairs: Pair<String, String>) = validateCsvRows(
            listOf(mapOf(*pairs)), CATALOG_CSV_IMPORT_FIELDS,
            existingSkus = emptyList(), knownCategories = emptyList(),
            suppliers = suppliers,
        ).single()

        val known = row("name" to "A", "sku" to "S1", "supplier" to " alpha supplies ")
        assertThat(known.warnings).isEmpty()

        val inactive = row("name" to "B", "sku" to "S2", "supplier" to "Old Partner")
        assertThat(inactive.warnings).containsExactly(
            "Supplier \"Old Partner\" is inactive. Saving without a supplier.",
        )

        val unknown = row("name" to "C", "sku" to "S3", "supplier" to "Ghost Co")
        assertThat(unknown.warnings).containsExactly(
            "Supplier \"Ghost Co\" was not found. Saving without a supplier.",
        )

        val ambiguous = row("name" to "D", "sku" to "S4", "supplier" to "TWIN TRADERS")
        assertThat(ambiguous.warnings).containsExactly(
            "Supplier \"TWIN TRADERS\" is ambiguous (multiple active suppliers share this name). Saving without a supplier.",
        )

        val empty = row("name" to "E", "sku" to "S5", "supplier" to "  ")
        assertThat(empty.warnings).isEmpty()

        val unmapped = row("name" to "F", "sku" to "S6")
        assertThat(unmapped.warnings).isEmpty()
    }

    @Test
    fun executeResolvesSupplierIdIntoItemInputAndReasons() = runTest {
        val suppliers = listOf(
            SupplierLookupEntry("sup-alpha", "Alpha Supplies", isActive = true),
            SupplierLookupEntry("sup-old", "Old Partner", isActive = false),
        )
        val validated = validateCsvRows(
            mappedRows = listOf(
                mapOf("name" to "Known", "sku" to "K1", "supplier" to "Alpha Supplies"),
                mapOf("name" to "Inactive", "sku" to "I1", "supplier" to "Old Partner"),
                mapOf("name" to "Blank", "sku" to "B1", "supplier" to ""),
            ),
            fields = CATALOG_CSV_IMPORT_FIELDS,
            existingSkus = emptyList(),
            knownCategories = emptyList(),
            suppliers = suppliers,
        )
        val created = mutableListOf<ItemInput>()
        val outcome = executeCatalogCsvImport(validated, testCategories, suppliers) { input ->
            created += input
            ItemResult.Success("id-" + input.sku)
        }
        assertThat(outcome.created).isEqualTo(3)
        assertThat(created.map { it.supplierId })
            .containsExactly("sup-alpha", null, null).inOrder()
        assertThat(outcome.reasons).containsExactly(
            "Row 2: Inactive: Supplier \"Old Partner\" is inactive. Saving without a supplier.",
        )
    }

    @Test
    fun exportHasNoHsnGstBarcodeUnitOrPresetColumns() {
        val item = testItem(id = "i1", name = "N", hsnSac = "9999", unit = "Kg")
        val header = catalogExportRows(listOf(item), emptyMap(), emptyMap())[0]
        assertThat(header).doesNotContain("HSN")
        assertThat(header).doesNotContain("GST")
        assertThat(header).doesNotContain("Barcode")
        assertThat(header).doesNotContain("Unit")
        assertThat(header).doesNotContain("Preset")
    }
}
