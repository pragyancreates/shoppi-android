package com.shoppi.model.purchase

import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

/**
 * Pure PO model goldens. Web truth @ d722949:
 * - `src/lib/purchase-order-status.ts` (derive/gates)
 * - `src/lib/purchase-order-number.ts` (numbering)
 * - `src/lib/purchase-order-mappers.ts:137` (unknown status -> submitted)
 * - `src/components/purchase-orders/purchase-order-display.ts:4-25` (labels/amount/date)
 * - `src/components/purchase-orders/PurchaseOrderDetailSections.tsx:37-40` (percent)
 * - `src/lib/purchase-order-filters.ts` (filter semantics)
 * Money is paise Long, quantities are milli-units Long.
 */
class PurchaseOrderTest {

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

    private fun line(
        orderedMilli: Long,
        receivedMilli: Long,
        id: String = "l1",
        itemId: String? = "item-1",
    ) = PurchaseOrderLine(
        id = id,
        purchaseOrderId = "po-1",
        itemId = itemId,
        itemName = "Widget",
        sku = null,
        modelNo = null,
        quantityOrderedMilli = orderedMilli,
        quantityReceivedMilli = receivedMilli,
        unitCostPaise = 1_000,
        lineTotalPaise = orderedMilli,
    )

    private fun quantities(orderedMilli: Long, receivedMilli: Long) =
        PurchaseOrderLineQuantities(
            quantityOrderedMilli = orderedMilli,
            quantityReceivedMilli = receivedMilli,
        )

    @Test
    fun `status wire values and labels are web verbatim`() {
        assertThat(PurchaseOrderStatus.SUBMITTED.wireValue).isEqualTo("submitted")
        assertThat(PurchaseOrderStatus.RECEIVED.wireValue).isEqualTo("received")
        assertThat(PurchaseOrderStatus.CANCELLED.wireValue).isEqualTo("cancelled")
        assertThat(PurchaseOrderStatus.SUBMITTED.label).isEqualTo("Submitted")
        assertThat(PurchaseOrderStatus.RECEIVED.label).isEqualTo("Received")
        assertThat(PurchaseOrderStatus.CANCELLED.label).isEqualTo("Cancelled")
    }

    @Test
    fun `fromWire maps known values and falls back to submitted`() {
        assertThat(PurchaseOrderStatus.fromWire("submitted")).isEqualTo(PurchaseOrderStatus.SUBMITTED)
        assertThat(PurchaseOrderStatus.fromWire("received")).isEqualTo(PurchaseOrderStatus.RECEIVED)
        assertThat(PurchaseOrderStatus.fromWire("cancelled")).isEqualTo(PurchaseOrderStatus.CANCELLED)
        assertThat(PurchaseOrderStatus.fromWire(null)).isEqualTo(PurchaseOrderStatus.SUBMITTED)
        assertThat(PurchaseOrderStatus.fromWire("")).isEqualTo(PurchaseOrderStatus.SUBMITTED)
        assertThat(PurchaseOrderStatus.fromWire("unknown")).isEqualTo(PurchaseOrderStatus.SUBMITTED)
        assertThat(PurchaseOrderStatus.fromWire("RECEIVED")).isEqualTo(PurchaseOrderStatus.SUBMITTED)
    }

    @Test
    fun `derive status empty submitted all fulfilled received otherwise submitted`() {
        assertThat(derivePurchaseOrderStatus(emptyList())).isEqualTo(PurchaseOrderStatus.SUBMITTED)
        assertThat(
            derivePurchaseOrderStatus(listOf(quantities(2_000, 2_000), quantities(1_000, 1_500))),
        ).isEqualTo(PurchaseOrderStatus.RECEIVED)
        assertThat(
            derivePurchaseOrderStatus(listOf(quantities(2_000, 2_000), quantities(1_000, 999))),
        ).isEqualTo(PurchaseOrderStatus.SUBMITTED)
        assertThat(
            derivePurchaseOrderStatus(listOf(quantities(0, 0))),
        ).isEqualTo(PurchaseOrderStatus.RECEIVED)
    }

    @Test
    fun `status gates match web`() {
        assertThat(canEditPurchaseOrder(PurchaseOrderStatus.SUBMITTED, hasReceipts = false)).isTrue()
        assertThat(canEditPurchaseOrder(PurchaseOrderStatus.SUBMITTED, hasReceipts = true)).isFalse()
        assertThat(canEditPurchaseOrder(PurchaseOrderStatus.RECEIVED, hasReceipts = false)).isFalse()
        assertThat(canEditPurchaseOrder(PurchaseOrderStatus.CANCELLED, hasReceipts = false)).isFalse()

        assertThat(canReceivePurchaseOrder(PurchaseOrderStatus.SUBMITTED)).isTrue()
        assertThat(canReceivePurchaseOrder(PurchaseOrderStatus.RECEIVED)).isFalse()
        assertThat(canReceivePurchaseOrder(PurchaseOrderStatus.CANCELLED)).isFalse()

        assertThat(canCancelPurchaseOrder(PurchaseOrderStatus.SUBMITTED)).isTrue()
        assertThat(canCancelPurchaseOrder(PurchaseOrderStatus.RECEIVED)).isFalse()
        assertThat(canCancelPurchaseOrder(PurchaseOrderStatus.CANCELLED)).isFalse()
    }

    @Test
    fun `remaining milli floors at zero`() {
        assertThat(line(orderedMilli = 3_000, receivedMilli = 1_000).remainingMilli).isEqualTo(2_000)
        assertThat(line(orderedMilli = 1_000, receivedMilli = 1_000).remainingMilli).isEqualTo(0)
        assertThat(line(orderedMilli = 1_000, receivedMilli = 2_500).remainingMilli).isEqualTo(0)
    }

    @Test
    fun `line received percent goldens with half up`() {
        assertThat(lineReceivedPercent(line(0, 0))).isEqualTo(0)
        assertThat(lineReceivedPercent(line(0, 1_000))).isEqualTo(0)
        assertThat(lineReceivedPercent(line(3_000, 1_000))).isEqualTo(33)
        assertThat(lineReceivedPercent(line(3_000, 2_000))).isEqualTo(67)
        // 1/8 = 12.5% pins .5 rounds up.
        assertThat(lineReceivedPercent(line(8_000, 1_000))).isEqualTo(13)
        assertThat(lineReceivedPercent(line(1_000, 2_500))).isEqualTo(100)
        assertThat(lineReceivedPercent(line(1_000, 1_000))).isEqualTo(100)
        assertThat(lineReceivedPercent(line(1_000, 0))).isEqualTo(0)
    }

    @Test
    fun `numbering parse format and next`() {
        assertThat(formatPurchaseOrderNumber(7)).isEqualTo("PO/7")
        assertThat(parsePurchaseOrderSequence("PO/12")).isEqualTo(12)
        assertThat(parsePurchaseOrderSequence("PO/12/R3")).isEqualTo(12)
        assertThat(parsePurchaseOrderSequence("PO/x")).isNull()
        assertThat(parsePurchaseOrderSequence("PO/12/R")).isNull()
        assertThat(parsePurchaseOrderSequence("po/12")).isNull()
        assertThat(parsePurchaseOrderSequence("")).isNull()
        assertThat(parsePurchaseOrderSequence("INV/9")).isNull()
        assertThat(
            nextPurchaseOrderNumber(listOf("PO/2", "PO/10/R1", "INV/9")),
        ).isEqualTo("PO/11")
        assertThat(nextPurchaseOrderNumber(emptyList())).isEqualTo("PO/1")
        assertThat(nextPurchaseOrderNumber(listOf("INV/9", "junk"))).isEqualTo("PO/1")
    }

    @Test
    fun `receipt voucher number first receipt is bare otherwise suffixed`() {
        assertThat(formatReceiptVoucherNumber("PO/4", 1)).isEqualTo("PO/4")
        assertThat(formatReceiptVoucherNumber("PO/4", 2)).isEqualTo("PO/4/R2")
        assertThat(formatReceiptVoucherNumber("PO/4", 3)).isEqualTo("PO/4/R3")
    }

    @Test
    fun `amount formatting uses indian grouping via Money`() {
        assertThat(formatPurchaseOrderAmount(123_456_789)).isEqualTo("₹12,34,567.89")
        assertThat(formatPurchaseOrderAmount(0)).isEqualTo("₹0.00")
        assertThat(formatPurchaseOrderAmount(100)).isEqualTo("₹1.00")
    }

    @Test
    fun `date formatting iso prefix tolerant and dash fallback`() {
        assertThat(formatPurchaseOrderDate("2026-12-20")).isEqualTo("Dec 20, 2026")
        assertThat(formatPurchaseOrderDate("2026-12-05")).isEqualTo("Dec 5, 2026")
        assertThat(formatPurchaseOrderDate("2026-12-20T00:00:00.000Z")).isEqualTo("Dec 20, 2026")
        assertThat(formatPurchaseOrderDate(null)).isEqualTo("—")
        assertThat(formatPurchaseOrderDate("")).isEqualTo("—")
        assertThat(formatPurchaseOrderDate("   ")).isEqualTo("—")
        assertThat(formatPurchaseOrderDate("garbage")).isEqualTo("—")
        assertThat(formatPurchaseOrderDate("2026-13-01")).isEqualTo("—")
        assertThat(formatPurchaseOrderDate("2026-02-30")).isEqualTo("—")
    }

    @Test
    fun `date millis formatting uses local zone`() {
        // 2026-12-20T19:00Z is 2026-12-21T00:30 in Asia/Kolkata (pinned in setUp).
        val millis = Instant.parse("2026-12-20T19:00:00Z").toEpochMilli()
        assertThat(formatPurchaseOrderDateMillis(millis)).isEqualTo("Dec 21, 2026")
    }

    @Test
    fun `filters status supplier and inclusive day bounds`() {
        // 2026-12-20T18:00Z is 2026-12-20T23:30 in Asia/Kolkata: late-in-day on Dec 20.
        val createdMillis = Instant.parse("2026-12-20T18:00:00Z").toEpochMilli()

        val all = PurchaseOrderFilters()
        assertThat(
            purchaseOrderMatchesFilters(createdMillis, PurchaseOrderStatus.SUBMITTED, "sup-1", all),
        ).isTrue()
        assertThat(
            purchaseOrderMatchesFilters(createdMillis, PurchaseOrderStatus.CANCELLED, "sup-2", all),
        ).isTrue()

        val receivedOnly = PurchaseOrderFilters(statuses = setOf(PurchaseOrderStatus.RECEIVED))
        assertThat(
            purchaseOrderMatchesFilters(createdMillis, PurchaseOrderStatus.RECEIVED, "sup-1", receivedOnly),
        ).isTrue()
        assertThat(
            purchaseOrderMatchesFilters(createdMillis, PurchaseOrderStatus.SUBMITTED, "sup-1", receivedOnly),
        ).isFalse()

        val sup1 = PurchaseOrderFilters(supplierId = "sup-1")
        assertThat(
            purchaseOrderMatchesFilters(createdMillis, PurchaseOrderStatus.SUBMITTED, "sup-1", sup1),
        ).isTrue()
        assertThat(
            purchaseOrderMatchesFilters(createdMillis, PurchaseOrderStatus.SUBMITTED, "sup-2", sup1),
        ).isFalse()

        val onDay = PurchaseOrderFilters(dateFromIso = "2026-12-20", dateToIso = "2026-12-20")
        assertThat(
            purchaseOrderMatchesFilters(createdMillis, PurchaseOrderStatus.SUBMITTED, "sup-1", onDay),
        ).isTrue()
        val fromNextDay = PurchaseOrderFilters(dateFromIso = "2026-12-21")
        assertThat(
            purchaseOrderMatchesFilters(createdMillis, PurchaseOrderStatus.SUBMITTED, "sup-1", fromNextDay),
        ).isFalse()
        val toPrevDay = PurchaseOrderFilters(dateToIso = "2026-12-19")
        assertThat(
            purchaseOrderMatchesFilters(createdMillis, PurchaseOrderStatus.SUBMITTED, "sup-1", toPrevDay),
        ).isFalse()
    }

    @Test
    fun `active filter count groups statuses once`() {
        assertThat(activePurchaseOrderFilterCount(PurchaseOrderFilters())).isEqualTo(0)
        assertThat(
            activePurchaseOrderFilterCount(
                PurchaseOrderFilters(statuses = setOf(PurchaseOrderStatus.SUBMITTED, PurchaseOrderStatus.RECEIVED)),
            ),
        ).isEqualTo(1)
        assertThat(
            activePurchaseOrderFilterCount(
                PurchaseOrderFilters(
                    statuses = setOf(PurchaseOrderStatus.SUBMITTED),
                    supplierId = "sup-1",
                    dateFromIso = "2026-12-01",
                    dateToIso = "2026-12-31",
                ),
            ),
        ).isEqualTo(4)
        assertThat(activePurchaseOrderFilterCount(PurchaseOrderFilters(supplierId = ""))).isEqualTo(0)
    }
}
