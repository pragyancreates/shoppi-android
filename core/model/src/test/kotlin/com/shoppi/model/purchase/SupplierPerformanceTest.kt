package com.shoppi.model.purchase

import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

/**
 * Supplier performance goldens ported from web @ d722949
 * `src/components/suppliers/SupplierPerformance.tsx:23-69` (MIN_POS = 3,
 * lead = max(1, round(days)), fulfillment over lines, on-time via
 * `isReceivedOnTime` in local calendar days). Millis are always finite on
 * Android, so no PO is skipped for unparseable dates.
 */
class SupplierPerformanceTest {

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

    private fun line(id: String, orderedMilli: Long, receivedMilli: Long) = PurchaseOrderLine(
        id = id,
        purchaseOrderId = "po-$id",
        itemId = "item-$id",
        itemName = "Widget $id",
        sku = null,
        modelNo = null,
        quantityOrderedMilli = orderedMilli,
        quantityReceivedMilli = receivedMilli,
        unitCostPaise = 1_000,
        lineTotalPaise = orderedMilli,
    )

    private fun po(
        id: String,
        status: PurchaseOrderStatus = PurchaseOrderStatus.RECEIVED,
        createdAtMillis: Long,
        receivedAtMillis: Long? = null,
        updatedAtMillis: Long = receivedAtMillis ?: createdAtMillis,
        expectedDeliveryDateIso: String? = null,
        items: List<PurchaseOrderLine> = emptyList(),
    ) = PurchaseOrder(
        id = id,
        poNumber = "PO/$id",
        supplierId = "sup-1",
        supplierName = "Acme Supplies",
        status = status,
        expectedDeliveryDateIso = expectedDeliveryDateIso,
        notes = null,
        totalCostPaise = 0,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
        receivedAtMillis = receivedAtMillis,
        cancelledAtMillis = null,
        items = items,
        receipts = emptyList(),
    )

    private val created = millis("2026-12-01T12:00:00Z")

    @Test
    fun `fewer than three received gives nulls and count`() {
        val metrics = computeSupplierPerformance(
            listOf(
                po("1", createdAtMillis = created, receivedAtMillis = millis("2026-12-03T12:00:00Z")),
                po("2", createdAtMillis = created, receivedAtMillis = millis("2026-12-04T12:00:00Z")),
                po(
                    "3",
                    status = PurchaseOrderStatus.SUBMITTED,
                    createdAtMillis = created,
                ),
            ),
        )
        assertThat(metrics.receivedOrderCount).isEqualTo(2)
        assertThat(metrics.avgLeadTimeDays).isNull()
        assertThat(metrics.fulfillmentAccuracyPercent).isNull()
        assertThat(metrics.onTimeRatePercent).isNull()

        val empty = computeSupplierPerformance(emptyList())
        assertThat(empty.receivedOrderCount).isEqualTo(0)
        assertThat(empty.avgLeadTimeDays).isNull()
        assertThat(empty.fulfillmentAccuracyPercent).isNull()
        assertThat(empty.onTimeRatePercent).isNull()
    }

    @Test
    fun `exactly three received hand computed metrics`() {
        // PO1: 10-day lead, received Dec 11 vs expected Dec 5 -> late.
        //      2 lines, both fulfilled.
        // PO2: same-day receipt (1 hour) -> lead floors to max(1, round(0.04)) = 1.
        //      Received Dec 1 vs expected Dec 10 -> on time.
        //      2 lines, one under-received.
        // PO3: 2-day lead, no expected date -> excluded from on-time basis.
        //      1 line, fulfilled.
        // Avg lead = (10 + 1 + 2) / 3, fulfillment = 4/5, on-time = 1/2.
        val metrics = computeSupplierPerformance(
            listOf(
                po(
                    "1",
                    createdAtMillis = created,
                    receivedAtMillis = millis("2026-12-11T12:00:00Z"),
                    expectedDeliveryDateIso = "2026-12-05",
                    items = listOf(
                        line("a", 2_000, 2_000),
                        line("b", 1_000, 1_000),
                    ),
                ),
                po(
                    "2",
                    createdAtMillis = created,
                    receivedAtMillis = millis("2026-12-01T13:00:00Z"),
                    expectedDeliveryDateIso = "2026-12-10",
                    items = listOf(
                        line("c", 2_000, 2_000),
                        line("d", 3_000, 1_000),
                    ),
                ),
                po(
                    "3",
                    createdAtMillis = created,
                    receivedAtMillis = millis("2026-12-03T12:00:00Z"),
                    expectedDeliveryDateIso = null,
                    items = listOf(line("e", 1_000, 1_000)),
                ),
            ),
        )
        assertThat(metrics.receivedOrderCount).isEqualTo(3)
        assertThat(metrics.avgLeadTimeDays).isWithin(1e-9).of(13.0 / 3.0)
        assertThat(metrics.fulfillmentAccuracyPercent).isWithin(1e-9).of(80.0)
        assertThat(metrics.onTimeRatePercent).isWithin(1e-9).of(50.0)
    }

    @Test
    fun `zero line received orders give null fulfillment`() {
        val metrics = computeSupplierPerformance(
            listOf(
                po(
                    "1",
                    createdAtMillis = created,
                    receivedAtMillis = millis("2026-12-02T12:00:00Z"),
                    items = emptyList(),
                ),
                po(
                    "2",
                    createdAtMillis = created,
                    receivedAtMillis = millis("2026-12-02T12:00:00Z"),
                    items = emptyList(),
                ),
                po(
                    "3",
                    createdAtMillis = created,
                    receivedAtMillis = millis("2026-12-02T12:00:00Z"),
                    items = emptyList(),
                ),
            ),
        )
        assertThat(metrics.receivedOrderCount).isEqualTo(3)
        assertThat(metrics.fulfillmentAccuracyPercent).isNull()
        // Lead is still computable: each PO took exactly 1 day.
        assertThat(metrics.avgLeadTimeDays).isWithin(1e-9).of(1.0)
        // No expected dates anywhere: no on-time basis.
        assertThat(metrics.onTimeRatePercent).isNull()
    }

    @Test
    fun `lead and on-time fall back to updatedAt when receivedAt missing`() {
        // Legacy rows: status received, receivedAt null, updatedAt = created + 5 days.
        val updated = millis("2026-12-06T12:00:00Z")
        val metrics = computeSupplierPerformance(
            (1..3).map { i ->
                po(
                    "$i",
                    createdAtMillis = created,
                    receivedAtMillis = null,
                    updatedAtMillis = updated,
                    expectedDeliveryDateIso = "2026-12-06",
                    items = listOf(line("l$i", 1_000, 1_000)),
                )
            },
        )
        assertThat(metrics.receivedOrderCount).isEqualTo(3)
        assertThat(metrics.avgLeadTimeDays).isWithin(1e-9).of(5.0)
        assertThat(metrics.fulfillmentAccuracyPercent).isWithin(1e-9).of(100.0)
        assertThat(metrics.onTimeRatePercent).isWithin(1e-9).of(100.0)
    }
}
