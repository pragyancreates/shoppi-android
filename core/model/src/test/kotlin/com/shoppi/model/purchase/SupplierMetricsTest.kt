package com.shoppi.model.purchase

import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

/**
 * Pure supplier-metrics goldens. Web truth @ d722949:
 * src/lib/supplier-metrics.ts (computeMetrics, purchaseSpendEvents,
 * receivedPurchaseOrderSpend) and src/lib/purchase-order-dates.ts
 * (isReceivedOnTime, shipped port). Money is paise Long; rates are
 * integer percents via Math.round half-up; a missing basis is null.
 */
class SupplierMetricsTest {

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

    private fun millis(isoInstant: String): Long = Instant.parse(isoInstant).toEpochMilli()

    // Midday UTC is the same local date in Asia/Kolkata.
    private val t0 = millis("2026-12-01T12:00:00Z")
    private val dayMillis = 86_400_000L

    private fun line(id: String, orderedMilli: Long, receivedMilli: Long) = PurchaseOrderLine(
        id = id,
        purchaseOrderId = "po",
        itemId = "item-1",
        itemName = "Widget",
        sku = null,
        modelNo = null,
        quantityOrderedMilli = orderedMilli,
        quantityReceivedMilli = receivedMilli,
        unitCostPaise = 1_000,
        lineTotalPaise = orderedMilli,
    )

    private fun receipt(id: String, amountPaise: Long, createdAtMillis: Long) =
        PurchaseOrderReceipt(
            id = id,
            receiptNumber = 1,
            voucherId = null,
            voucherNo = null,
            totalAmountPaise = amountPaise,
            notes = null,
            createdAtMillis = createdAtMillis,
            lines = emptyList(),
        )

    private fun po(
        id: String = "po-1",
        supplierId: String = "sup-a",
        status: PurchaseOrderStatus = PurchaseOrderStatus.RECEIVED,
        createdAtMillis: Long = t0,
        receivedAtMillis: Long? = createdAtMillis + 2 * dayMillis,
        updatedAtMillis: Long = receivedAtMillis ?: (createdAtMillis + 2 * dayMillis),
        expectedDeliveryDateIso: String? = null,
        totalCostPaise: Long = 10_000,
        items: List<PurchaseOrderLine> = listOf(line("l1", 1_000, 1_000)),
        receipts: List<PurchaseOrderReceipt> = emptyList(),
    ) = PurchaseOrder(
        id = id,
        poNumber = "PO/1",
        supplierId = supplierId,
        supplierName = "Alpha",
        status = status,
        expectedDeliveryDateIso = expectedDeliveryDateIso,
        notes = null,
        totalCostPaise = totalCostPaise,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
        receivedAtMillis = receivedAtMillis,
        cancelledAtMillis = null,
        items = items,
        receipts = receipts,
    )

    @Test
    fun `two received POs give avg lead 3 on-time 50 fulfillment 67 with no three-order gate`() {
        val po1 = po(
            id = "po-1",
            receivedAtMillis = t0 + 4 * dayMillis,
            expectedDeliveryDateIso = "2026-12-05",
            items = listOf(
                line("l1", 2_000, 2_000),
                line("l2", 1_000, 500),
            ),
        )
        val po2 = po(
            id = "po-2",
            receivedAtMillis = t0 + 2 * dayMillis,
            expectedDeliveryDateIso = "2026-12-02",
            items = listOf(line("l3", 1_000, 1_000)),
        )

        val metrics = computeSupplierMetrics(
            suppliers = listOf("sup-a" to "Alpha"),
            purchaseOrders = listOf(po1, po2),
        )

        assertThat(metrics).hasSize(1)
        val metric = metrics.single()
        assertThat(metric.supplierId).isEqualTo("sup-a")
        assertThat(metric.supplierName).isEqualTo("Alpha")
        assertThat(metric.totalPOs).isEqualTo(2)
        assertThat(metric.avgLeadTimeDays).isEqualTo(3)
        assertThat(metric.onTimeRatePercent).isEqualTo(50)
        assertThat(metric.fulfillmentAccuracyPercent).isEqualTo(67)
    }

    @Test
    fun `supplier with no received PO is omitted and submitted or cancelled POs are ignored`() {
        val received = po(id = "po-rec")
        val submitted = po(
            id = "po-sub",
            status = PurchaseOrderStatus.SUBMITTED,
            receivedAtMillis = t0 + 99 * dayMillis,
            expectedDeliveryDateIso = "2026-12-01",
            items = listOf(line("lx", 1_000, 0)),
        )
        val cancelled = po(
            id = "po-can",
            supplierId = "sup-b",
            status = PurchaseOrderStatus.CANCELLED,
        )
        val submittedOnly = po(
            id = "po-sub-b",
            supplierId = "sup-b",
            status = PurchaseOrderStatus.SUBMITTED,
        )
        val unlisted = po(id = "po-unlisted", supplierId = "sup-z")

        val metrics = computeSupplierMetrics(
            suppliers = listOf("sup-b" to "Beta", "sup-a" to "Alpha"),
            purchaseOrders = listOf(submitted, cancelled, submittedOnly, received, unlisted),
        )

        assertThat(metrics).hasSize(1)
        assertThat(metrics.single().supplierId).isEqualTo("sup-a")
        assertThat(metrics.single().totalPOs).isEqualTo(1)
        assertThat(metrics.single().avgLeadTimeDays).isEqualTo(2)
        assertThat(metrics.single().fulfillmentAccuracyPercent).isEqualTo(100)
    }

    @Test
    fun `received PO without expected date leaves on-time null and PO without lines leaves fulfillment null`() {
        val noExpected = po(
            id = "po-no-expected",
            supplierId = "sup-c",
            expectedDeliveryDateIso = null,
        )
        val noLines = po(
            id = "po-no-lines",
            supplierId = "sup-d",
            expectedDeliveryDateIso = "2026-12-03",
            items = emptyList(),
        )

        val metrics = computeSupplierMetrics(
            suppliers = listOf("sup-c" to "Gamma", "sup-d" to "Delta"),
            purchaseOrders = listOf(noExpected, noLines),
        )

        assertThat(metrics).hasSize(2)
        assertThat(metrics[0].supplierId).isEqualTo("sup-c")
        assertThat(metrics[0].onTimeRatePercent).isNull()
        assertThat(metrics[0].fulfillmentAccuracyPercent).isEqualTo(100)
        assertThat(metrics[1].supplierId).isEqualTo("sup-d")
        assertThat(metrics[1].onTimeRatePercent).isEqualTo(100)
        assertThat(metrics[1].fulfillmentAccuracyPercent).isNull()
    }

    @Test
    fun `lead time rounds half up on a 36 hour diff and floors at one day`() {
        val thirtySixHours = po(
            id = "po-36h",
            supplierId = "sup-e",
            receivedAtMillis = t0 + 36 * 3_600_000L,
        )
        val sameMoment = po(
            id = "po-0h",
            supplierId = "sup-f",
            receivedAtMillis = t0,
        )

        val metrics = computeSupplierMetrics(
            suppliers = listOf("sup-e" to "Epsilon", "sup-f" to "Zeta"),
            purchaseOrders = listOf(thirtySixHours, sameMoment),
        )

        assertThat(metrics).hasSize(2)
        assertThat(metrics[0].avgLeadTimeDays).isEqualTo(2)
        assertThat(metrics[1].avgLeadTimeDays).isEqualTo(1)
    }

    @Test
    fun `lead and on-time fall back to updatedAt when receivedAt is null`() {
        val legacy = po(
            id = "po-legacy-date",
            supplierId = "sup-g",
            receivedAtMillis = null,
            updatedAtMillis = t0 + 3 * dayMillis,
            expectedDeliveryDateIso = "2026-12-04",
        )

        val metrics = computeSupplierMetrics(
            suppliers = listOf("sup-g" to "Eta"),
            purchaseOrders = listOf(legacy),
        )

        assertThat(metrics.single().avgLeadTimeDays).isEqualTo(3)
        assertThat(metrics.single().onTimeRatePercent).isEqualTo(100)
    }

    @Test
    fun `spend events follow receipts for any status and only received no-receipt POs fall back to total`() {
        val t1 = t0 + 1 * dayMillis
        val t2 = t0 + 2 * dayMillis
        val receivedAt = t0 + 5 * dayMillis
        val updatedAt = t0 + 6 * dayMillis

        val submittedWithReceipts = po(
            id = "po-sub-receipts",
            status = PurchaseOrderStatus.SUBMITTED,
            receipts = listOf(
                receipt("r1", 10_000, t1),
                receipt("r2", 5_025, t2),
            ),
        )
        val receivedNoReceipts = po(
            id = "po-rec-no-receipts",
            supplierId = "sup-b",
            totalCostPaise = 77_777,
            receivedAtMillis = receivedAt,
            updatedAtMillis = updatedAt,
        )
        val receivedLegacyDate = po(
            id = "po-rec-legacy",
            supplierId = "sup-c",
            totalCostPaise = 1_234,
            receivedAtMillis = null,
            updatedAtMillis = updatedAt,
        )
        val submittedNoReceipts = po(
            id = "po-sub-none",
            status = PurchaseOrderStatus.SUBMITTED,
        )
        val cancelledNoReceipts = po(
            id = "po-can-none",
            supplierId = "sup-b",
            status = PurchaseOrderStatus.CANCELLED,
        )
        val cancelledWithReceipt = po(
            id = "po-can-receipt",
            supplierId = "sup-b",
            status = PurchaseOrderStatus.CANCELLED,
            receipts = listOf(receipt("r3", 2_500, t2)),
        )

        val events = purchaseSpendEvents(
            listOf(
                submittedWithReceipts,
                receivedNoReceipts,
                receivedLegacyDate,
                submittedNoReceipts,
                cancelledNoReceipts,
                cancelledWithReceipt,
            ),
        )

        assertThat(events).containsExactly(
            PurchaseSpendEvent("sup-a", 10_000, t1),
            PurchaseSpendEvent("sup-a", 5_025, t2),
            PurchaseSpendEvent("sup-b", 77_777, receivedAt),
            PurchaseSpendEvent("sup-c", 1_234, updatedAt),
            PurchaseSpendEvent("sup-b", 2_500, t2),
        ).inOrder()
    }

    @Test
    fun `received spend sums receipt paise when receipts exist otherwise uses total cost`() {
        val withReceipts = po(
            totalCostPaise = 99_999,
            receipts = listOf(
                receipt("r1", 10_000, t0),
                receipt("r2", 5_025, t0),
            ),
        )
        val withoutReceipts = po(totalCostPaise = 42_424)

        assertThat(receivedSpendPaise(withReceipts)).isEqualTo(15_025)
        assertThat(receivedSpendPaise(withoutReceipts)).isEqualTo(42_424)
    }
}