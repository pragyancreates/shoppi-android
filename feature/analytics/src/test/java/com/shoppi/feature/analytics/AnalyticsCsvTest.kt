package com.shoppi.feature.analytics

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.analytics.AnalyticsItemLite
import com.shoppi.model.analytics.CategoryCost
import com.shoppi.model.purchase.SupplierMetric
import org.junit.Test
import java.time.Instant

/**
 * AnalyticsCsv exact-string pins (M19 Task 8, spec 5.6, web truth
 * app.analytics.tsx handleExportStock/handleExportSupplier):
 * headers verbatim, blank line between sections, money fixed 2dp
 * rupees from paise, quantities via the trimmed milli formatter,
 * escaping via the shipped CsvEngine escaper (commas/quotes quoted,
 * leading '-' formula-guarded exactly as web escapeCsvCell does),
 * supplier nulls as empty cells, category costs descending.
 */
class AnalyticsCsvTest {
    @Test fun streamedStockMatchesLegacyBytes() {
        val rows = stockRows(listOf(item("id", "=A,\"₹\"\nB", "SKU", 1000, 101)), emptySequence())
        val golden = com.shoppi.model.catalog.CsvEngine.format(rows.toList())
        val actual = buildString { com.shoppi.model.catalog.CsvEngine.write(this, rows) }
        assertThat(actual.toByteArray()).isEqualTo(golden.toByteArray())
    }

    private fun item(
        id: String,
        name: String,
        sku: String,
        stockMilli: Long,
        costPaise: Long,
        status: String = "active",
    ): AnalyticsItemLite = AnalyticsItemLite(
        id = id,
        name = name,
        sku = sku,
        status = status,
        categoryId = null,
        supplierId = null,
        currentStockMilli = stockMilli,
        reorderPointMilli = 0,
        costPricePaise = costPaise,
    )

    @Test fun stockCsvExactStringWithEscapingAndMovementSection() {
        val items = listOf(
            item("item-1", "Alpha Mouse", "SKU-1", 10_000, 10_000),
            item("item-2", "Widget, \"Pro\"", "", 1_500, 25_050, status = "archived"),
        )
        val movements = listOf(
            AnalyticsCsvMovement(
                dateMillis = Instant.parse("2026-06-15T10:30:00Z").toEpochMilli(),
                itemName = "Alpha Mouse",
                itemSku = "SKU-1",
                kindLabel = "Received",
                quantityMilli = 2_500,
                referenceNo = "PO-9",
            ),
            AnalyticsCsvMovement(
                dateMillis = Instant.parse("2026-06-14T09:00:00Z").toEpochMilli(),
                itemName = "Widget, \"Pro\"",
                itemSku = "",
                kindLabel = "Shipped",
                quantityMilli = -1_500,
                referenceNo = null,
            ),
        )

        // Item-2 value: 1.5 x Rs.250.50 = Rs.375.75. The negative qty
        // cell emerges formula-guarded ('-1.5) via CsvEngine, exactly
        // as web escapeCsvCell renders it. Blank SKU -> name alone.
        val expected = listOf(
            "Section,Name,SKU,Qty,Cost,Value,Status",
            "Stock,Alpha Mouse,SKU-1,10,100.00,1000.00,active",
            "Stock,\"Widget, \"\"Pro\"\"\",,1.5,250.50,375.75,archived",
            "",
            "Section,Date,Item,Type,Qty,Reference",
            "Movement,2026-06-15T10:30:00Z,Alpha Mouse (SKU-1),Received,2.5,PO-9",
            "Movement,2026-06-14T09:00:00Z,\"Widget, \"\"Pro\"\"\",Shipped,'-1.5,",
        ).joinToString("\n")

        assertThat(buildStockCsv(items, movements)).isEqualTo(expected)
    }

    @Test fun stockCsvEmptyInputsRenderHeadersAndBlankLineOnly() {
        val expected = listOf(
            "Section,Name,SKU,Qty,Cost,Value,Status",
            "",
            "Section,Date,Item,Type,Qty,Reference",
        ).joinToString("\n")

        assertThat(buildStockCsv(emptyList(), emptyList())).isEqualTo(expected)
    }

    @Test fun supplierCsvExactStringNullsEmptyAndCategoryCostsDescending() {
        val metrics = listOf(
            SupplierMetric(
                supplierId = "sup-1",
                supplierName = "Alpha, Traders",
                totalPOs = 3,
                avgLeadTimeDays = 4,
                onTimeRatePercent = 67,
                fulfillmentAccuracyPercent = null,
            ),
            SupplierMetric(
                supplierId = "sup-2",
                supplierName = "Beta",
                totalPOs = 1,
                avgLeadTimeDays = null,
                onTimeRatePercent = null,
                fulfillmentAccuracyPercent = 100,
            ),
        )
        // Input deliberately not descending: the builder sorts desc.
        val categoryCosts = listOf(
            CategoryCost(categoryId = "cat-2", name = "Video", valuePaise = 50_000),
            CategoryCost(categoryId = "cat-1", name = "Audio", valuePaise = 150_050),
            CategoryCost(categoryId = null, name = "Uncategorized", valuePaise = 25_025),
        )

        val expected = listOf(
            "Section,Name,Total POs,Avg Lead Time (days),On-Time Rate (%),Fulfillment Accuracy (%)",
            "Supplier,\"Alpha, Traders\",3,4,67,",
            "Supplier,Beta,1,,,100",
            "",
            "Section,Category,Cost",
            "Category Cost,Audio,1500.50",
            "Category Cost,Video,500.00",
            "Category Cost,Uncategorized,250.25",
        ).joinToString("\n")

        assertThat(buildSupplierCsv(metrics, categoryCosts)).isEqualTo(expected)
    }
}
