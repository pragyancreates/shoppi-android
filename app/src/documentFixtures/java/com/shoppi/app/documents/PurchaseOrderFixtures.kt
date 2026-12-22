package com.shoppi.app.documents

import com.google.common.truth.Truth.assertThat
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.feature.purchaseorders.document.PurchaseOrderDocument
import com.shoppi.feature.purchaseorders.document.purchaseOrderDocument
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderStatus
import java.time.LocalDateTime
import java.time.ZoneId

internal class PurchaseOrderFixtures {
    fun company(): CompanyEntity = CompanyEntity(
        id = "company-1",
        name = "Test Store",
        gstin = "18ABCDE1234F1Z5",
        phone = "03340000000",
        email = null,
        addressLine1 = "1 Main St",
        addressLine2 = "Second Line",
        city = "Kolkata",
        state = "West Bengal",
        stateCode = "19",
        pincode = "700001",
        invoicePrefix = "INV",
        bankName = null,
        bankAccountHolder = null,
        bankAccountNumber = null,
        bankBranch = null,
        bankIfsc = null,
        shopType = null,
        onboardingCompletedAt = 1L,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    fun poLine(
        id: String,
        itemName: String = "Widget",
        sku: String? = "SKU-1",
        modelNo: String? = null,
        quantityOrderedMilli: Long = 2_000L,
        unitCostPaise: Long = 5_900L,
        lineTotalPaise: Long = 11_800L,
    ): PurchaseOrderLine = PurchaseOrderLine(
        id = id,
        purchaseOrderId = "po-1",
        itemId = "item-1",
        itemName = itemName,
        sku = sku,
        modelNo = modelNo,
        quantityOrderedMilli = quantityOrderedMilli,
        quantityReceivedMilli = 0L,
        unitCostPaise = unitCostPaise,
        lineTotalPaise = lineTotalPaise,
    )

    fun buildDocument(
        lines: List<PurchaseOrderLine>,
        notes: String?,
        totalCostPaise: Long,
    ): PurchaseOrderDocument {
        val order = PurchaseOrder(
            id = "po-1",
            poNumber = "PO/7",
            supplierId = "supplier-1",
            supplierName = "Asha Suppliers",
            status = PurchaseOrderStatus.SUBMITTED,
            expectedDeliveryDateIso = "2026-12-20",
            notes = notes,
            totalCostPaise = totalCostPaise,
            createdAtMillis = LocalDateTime.of(2026, 12, 14, 12, 0)
                .atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli(),
            updatedAtMillis = 1L,
            receivedAtMillis = null,
            cancelledAtMillis = null,
            items = lines,
            receipts = emptyList(),
        )
        return purchaseOrderDocument(
            detail = order,
            company = company(),
            generatedDisplay = "Dec 14, 2026 1:30 PM",
        )
    }

    /** Minimal single-page fixture: one Widget line + short notes. */
    fun minimalDocument(): PurchaseOrderDocument {
        val document = buildDocument(
            lines = listOf(poLine(id = "line-1")),
            notes = "Handle with care.",
            totalCostPaise = 11_800L,
        )
        assertThat(document.lines).hasSize(1)
        assertThat(document.totalDisplay).isEqualTo("₹118.00")
        return document
    }

    /**
     * Rich two-page fixture: 40 lines, mostly short single-line
     * cells at Rs 118.00, with wrap/print exercises placed
     * deterministically (see class KDoc): crore line total at
     * index 1, 3-line long item names at indexes 5 and 37
     * (page 1 / page 2), 2-line long SKU token at index 9, and
     * blank-line notes billed whole on the final page after the
     * single-line full-width totals row.
     */
    fun richDocument(): PurchaseOrderDocument {
        val lines = (0 until RICH_LINE_COUNT).map { index ->
            when (index) {
                CRORE_INDEX -> poLine(
                    id = "line-${index + 1}",
                    itemName = "Premium Widget",
                    sku = "SKU-PREM",
                    quantityOrderedMilli = 100_000L,
                    unitCostPaise = 10_000_000L,
                    lineTotalPaise = ONE_CRORE_PAISE,
                )
                LONG_ITEM_INDEX, LATE_LONG_ITEM_INDEX -> poLine(
                    id = "line-${index + 1}",
                    itemName = LONG_ITEM_NAME,
                )
                LONG_SKU_INDEX -> poLine(
                    id = "line-${index + 1}",
                    sku = LONG_SKU,
                )
                else -> poLine(id = "line-${index + 1}")
            }
        }
        val totalCostPaise = ONE_CRORE_PAISE + 39L * 11_800L
        val document = buildDocument(
            lines = lines,
            notes = RICH_NOTES,
            totalCostPaise = totalCostPaise,
        )
        assertThat(document.lines).hasSize(RICH_LINE_COUNT)
        assertThat(document.lines[CRORE_INDEX].lineTotalDisplay)
            .isEqualTo("₹1,00,00,000.00")
        assertThat(document.lines[LONG_ITEM_INDEX].itemName).isEqualTo(LONG_ITEM_NAME)
        assertThat(document.lines[LATE_LONG_ITEM_INDEX].itemName)
            .isEqualTo(LONG_ITEM_NAME)
        assertThat(document.lines[LONG_SKU_INDEX].skuOrModel).isEqualTo(LONG_SKU)
        // Stored header total verbatim (single-line full width).
        assertThat(document.totalDisplay).isEqualTo("₹1,00,04,602.00")
        return document
    }

    private companion object {
        const val RICH_LINE_COUNT: Int = 40

        /** Rs 1,00,00,000.00 in paise (plan goldens, Task 11 tests). */
        const val ONE_CRORE_PAISE: Long = 1_000_000_000L

        const val CRORE_INDEX: Int = 1
        const val LONG_ITEM_INDEX: Int = 5
        const val LONG_SKU_INDEX: Int = 9
        const val LATE_LONG_ITEM_INDEX: Int = 37

        /** Wraps to 3 lines at the 43-char item cap. */
        const val LONG_ITEM_NAME: String =
            "Mahatma Gandhi Road Wholesale Textiles And General Store " +
                "Private Limited Company"

        /** 34-char single token: hard-chunks to 2 lines at cap 26. */
        val LONG_SKU: String = "SKU-" + "X".repeat(30)

        /** Blank-line break: drawn normalized (2 body lines), as counted. */
        const val RICH_NOTES: String =
            "Delivered to the godown behind the main market road.\n\n" +
                "Call the supplier before dispatch and confirm the " +
                "vehicle number at the gate."
    }
}
