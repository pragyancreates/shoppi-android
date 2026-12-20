package com.shoppi.feature.purchaseorders.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderStatus
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * PO document builder goldens (M16 Task 11; web parity
 * `POPrintView.tsx` A4 branch + `purchase-order-display.ts`):
 * sku/model precedence (`sku ?: modelNo ?: "—"`, POPrintView.tsx:121),
 * trimmed-milli quantity display, stored header total carried verbatim
 * (never re-summed, spec Dv12), Created from epoch millis, Expected
 * date-only when present, company address packing mirroring the
 * daybook VM mapping (line1/line2/city/state/pincode -> packed rows,
 * DaybookDocumentViewModel.kt:92-95) via the shared
 * `:core:model` `packAddressRows`.
 */
class PurchaseOrderDocumentBuilderTest {

    private lateinit var originalZone: TimeZone

    @Before
    fun setUp() {
        originalZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(originalZone)
    }

    private fun company(
        name: String = " Shoppi Traders ",
        gstin: String? = " 18ABCDE1234F1Z5 ",
        phone: String? = " ",
        addressLine1: String? = " 12 MG Road ",
        addressLine2: String? = "Sector 5",
        city: String? = "Guwahati",
        state: String? = " Assam ",
        stateCode: String? = "18",
        pincode: String? = "781001",
    ): CompanyEntity = CompanyEntity(
        id = "company-1",
        name = name,
        gstin = gstin,
        phone = phone,
        email = null,
        addressLine1 = addressLine1,
        addressLine2 = addressLine2,
        city = city,
        state = state,
        stateCode = stateCode,
        pincode = pincode,
        invoicePrefix = "INV",
        bankName = null,
        bankAccountHolder = null,
        bankAccountNumber = null,
        bankBranch = null,
        bankIfsc = null,
        shopType = null,
        onboardingCompletedAt = null,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun line(
        id: String = "line-1",
        itemName: String = "Widget",
        sku: String? = "SKU-1",
        modelNo: String? = "M-1",
        quantityOrderedMilli: Long = 2_500L,
        unitCostPaise: Long = 1_001L,
        lineTotalPaise: Long = 2_503L,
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

    private fun order(
        status: PurchaseOrderStatus = PurchaseOrderStatus.SUBMITTED,
        expectedDeliveryDateIso: String? = null,
        notes: String? = "Handle with care",
        totalCostPaise: Long = 5_505L,
        items: List<PurchaseOrderLine> = listOf(line()),
    ): PurchaseOrder = PurchaseOrder(
        id = "po-1",
        poNumber = "PO/7",
        supplierId = "supplier-1",
        supplierName = "Asha Suppliers",
        status = status,
        expectedDeliveryDateIso = expectedDeliveryDateIso,
        notes = notes,
        totalCostPaise = totalCostPaise,
        createdAtMillis = LocalDateTime.of(2026, 12, 14, 12, 0)
            .atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli(),
        updatedAtMillis = 1L,
        receivedAtMillis = null,
        cancelledAtMillis = null,
        items = items,
        receipts = emptyList(),
    )

    private fun build(
        detail: PurchaseOrder = order(),
        company: CompanyEntity = company(),
        generatedDisplay: String = "Dec 14, 2026 1:30 PM",
    ): PurchaseOrderDocument = purchaseOrderDocument(detail, company, generatedDisplay)

    @Test
    fun skuModelPrecedence_skuWinsModelFallbackEmDashWhenNeither() {
        // POPrintView.tsx:121: `sku ?? modelNo ?? "—"` (brief:
        // `line.sku ?: line.modelNo ?: "—"`).
        val doc = build(
            detail = order(
                items = listOf(
                    line(id = "l1", sku = "SKU-1", modelNo = "M-1"),
                    line(id = "l2", sku = null, modelNo = "M-2"),
                    line(id = "l3", sku = null, modelNo = null),
                ),
            ),
        )
        assertThat(doc.lines.map { it.skuOrModel })
            .containsExactly("SKU-1", "M-2", "—")
            .inOrder()
    }

    @Test
    fun quantityDisplay_trimmedMilliAndMoneyViaStoredPaise() {
        // 2500 milli -> "2.5", 2000 -> "2" (Quantity.formatTrimmed);
        // money is the stored paise formatted verbatim (line total
        // 2503p -> ₹25.03 even though 2.5 x ₹10.01 = ₹25.025 -> 25.03
        // happens to agree here; the stored-total test below pins the
        // header separately). Unit cost 1001p -> ₹10.01.
        val doc = build(
            detail = order(
                items = listOf(
                    line(id = "l1", quantityOrderedMilli = 2_500L),
                    line(id = "l2", quantityOrderedMilli = 2_000L, itemName = "Gadget"),
                ),
            ),
        )
        assertThat(doc.lines[0].quantityOrderedDisplay).isEqualTo("2.5")
        assertThat(doc.lines[1].quantityOrderedDisplay).isEqualTo("2")
        assertThat(doc.lines[0].unitCostDisplay).isEqualTo("₹10.01")
        assertThat(doc.lines[0].lineTotalDisplay).isEqualTo("₹25.03")
        assertThat(doc.lines[0].itemName).isEqualTo("Widget")
    }

    @Test
    fun storedTotalCarriedVerbatim_evenWhenLinesSumDifferently() {
        // Hand-corrupted fixture: header total 999999p (₹9,999.99)
        // while the single line totals 2503p. The builder must carry
        // the stored header figure, never re-sum (spec Dv12).
        val doc = build(detail = order(totalCostPaise = 999_999L))
        assertThat(doc.totalCostPaise).isEqualTo(999_999L)
        assertThat(doc.totalDisplay).isEqualTo("₹9,999.99")
    }

    @Test
    fun expectedAbsent_nullDisplayPresent_formattedDateOnly() {
        assertThat(build(detail = order(expectedDeliveryDateIso = null)).expectedDisplay).isNull()
        assertThat(
            build(detail = order(expectedDeliveryDateIso = "2026-12-20")).expectedDisplay,
        ).isEqualTo("Dec 20, 2026")
    }

    @Test
    fun headerFields_statusLabelDatesSupplierPoNumberAndGeneratedPassthrough() {
        val doc = build(
            detail = order(status = PurchaseOrderStatus.RECEIVED),
            generatedDisplay = "Dec 14, 2026 1:30 PM",
        )
        assertThat(doc.poNumber).isEqualTo("PO/7")
        assertThat(doc.statusLabel).isEqualTo("Received")
        assertThat(doc.supplierName).isEqualTo("Asha Suppliers")
        // Created from epoch millis, local zone pinned in setUp:
        // 2026-12-14 12:00 Asia/Kolkata -> "Dec 14, 2026".
        assertThat(doc.createdDisplay).isEqualTo("Dec 14, 2026")
        assertThat(doc.generatedDisplay).isEqualTo("Dec 14, 2026 1:30 PM")
        assertThat(doc.notes).isEqualTo("Handle with care")
        assertThat(build(detail = order(notes = null)).notes).isNull()
        assertThat(build(detail = order(status = PurchaseOrderStatus.CANCELLED)).statusLabel)
            .isEqualTo("Cancelled")
        assertThat(build(detail = order(status = PurchaseOrderStatus.SUBMITTED)).statusLabel)
            .isEqualTo("Submitted")
    }

    @Test
    fun companyMeta_trimmedPackedAddressAndCleanedContacts() {
        // Daybook VM mapping (DaybookDocumentViewModel.kt:92-95):
        // lines line1/line2/city/state/pincode trimmed, blanks
        // dropped, then packAddressRows (>2 lines join all but last
        // with ", ", last preserved): 5 lines ->
        // ["12 MG Road, Sector 5, Guwahati, Assam", "781001"].
        val doc = build()
        assertThat(doc.companyName).isEqualTo("Shoppi Traders")
        assertThat(doc.companyAddressRows)
            .containsExactly("12 MG Road, Sector 5, Guwahati, Assam", "781001")
            .inOrder()
        assertThat(doc.companyGstin).isEqualTo("18ABCDE1234F1Z5")
        // Blank phone -> null (trimmed-or-null, daybook precedent).
        assertThat(doc.companyPhone).isNull()
        assertThat(doc.companyState).isEqualTo("Assam")
    }
}
