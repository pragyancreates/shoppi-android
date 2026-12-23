package com.shoppi.model.purchase

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Form + receive goldens ported to paise/milli from web @ d722949:
 * - `tests/purchase-order-form.test.mjs` + `src/lib/purchase-order-form.ts`
 * - `tests/po-receive-lines.test.mjs` + `src/lib/purchase-order-receive-request.ts`
 * - `src/components/purchase-orders/LowStockSuggestions.tsx:26-30` (suggested qty)
 *
 * Dv7 deviation pinned here: form/receive totals are sums of per-line
 * HALF_UP-rounded line totals, deliberately NOT web's raw-sum-rounded-once
 * client formula.
 */
class PurchaseOrderFormTest {
    @Test fun `server limits apply to fields rounded products and summed lines`() {
        val max = PurchaseOrderFormLine("a", "a", 1000, 999_999_999_999_999L)
        assertThat(validatePurchaseOrderForm(formState(lines = listOf(max)))).isNull()
        assertThat(purchaseOrderFormTotalPaise(formState(lines = listOf(max)))).isEqualTo(999_999_999_999_999L)
        val extra = PurchaseOrderFormLine("b", "b", 500, 1)
        val maxQuantity = extra.copy(quantityOrderedMilli = 999_999_999_999_999L)
        assertThat(purchaseOrderFormTotalPaise(formState(lines = listOf(maxQuantity)))).isEqualTo(1_000_000_000_000L)
        assertThat(purchaseOrderFormTotalPaise(formState(lines = listOf(max, extra.copy(quantityOrderedMilli = 499)))))
            .isEqualTo(999_999_999_999_999L)
        for (lines in listOf(
            listOf(max, extra),
            listOf(max.copy(quantityOrderedMilli = 1001)),
            listOf(max.copy(quantityOrderedMilli = Long.MAX_VALUE, unitCostPaise = 0)),
            listOf(extra.copy(unitCostPaise = 1_000_000_000_000_000L)),
        )) {
            val state = formState(lines = lines)
            assertThat(validatePurchaseOrderForm(state)).isNotNull()
            assertThat(purchaseOrderFormTotalPaise(state)).isNull()
        }
    }


    private val webPo = PurchaseOrder(
        id = "po-1",
        poNumber = "PO/1",
        supplierId = "sup-1",
        supplierName = "Acme Supplies",
        status = PurchaseOrderStatus.SUBMITTED,
        expectedDeliveryDateIso = "2026-12-20T00:00:00.000Z",
        notes = "rush",
        totalCostPaise = 35_000,
        createdAtMillis = 0,
        updatedAtMillis = 0,
        receivedAtMillis = null,
        cancelledAtMillis = null,
        items = listOf(
            PurchaseOrderLine(
                id = "line-1",
                purchaseOrderId = "po-1",
                itemId = "item-a",
                itemName = "Widget A",
                sku = "SKU-A",
                modelNo = "M-A",
                quantityOrderedMilli = 2_000,
                quantityReceivedMilli = 0,
                unitCostPaise = 10_000,
                lineTotalPaise = 20_000,
            ),
            PurchaseOrderLine(
                id = "line-2",
                purchaseOrderId = "po-1",
                itemId = "item-b",
                itemName = "Widget B",
                sku = "SKU-B",
                modelNo = null,
                quantityOrderedMilli = 3_000,
                quantityReceivedMilli = 0,
                unitCostPaise = 5_000,
                lineTotalPaise = 15_000,
            ),
        ),
        receipts = emptyList(),
    )

    private fun formState(
        supplierId: String = "sup-1",
        expectedDeliveryDateIso: String = "2026-12-20",
        notes: String = "rush",
        lines: List<PurchaseOrderFormLine> = listOf(
            PurchaseOrderFormLine("line-1", "item-a", 2_000, 10_000, persisted = true),
            PurchaseOrderFormLine("line-2", "item-b", 3_000, 5_000, persisted = true),
        ),
    ) = PurchaseOrderFormState(supplierId, expectedDeliveryDateIso, notes, lines)

    @Test
    fun `empty state shape`() {
        assertThat(emptyPurchaseOrderFormState()).isEqualTo(
            PurchaseOrderFormState(supplierId = "", expectedDeliveryDateIso = "", notes = "", lines = emptyList()),
        )
    }

    @Test
    fun `purchaseOrderToFormState maps date notes and persisted lines`() {
        val fromPo = purchaseOrderToFormState(webPo)
        assertThat(fromPo.supplierId).isEqualTo("sup-1")
        assertThat(fromPo.expectedDeliveryDateIso).isEqualTo("2026-12-20")
        assertThat(fromPo.notes).isEqualTo("rush")
        assertThat(fromPo.lines).containsExactly(
            PurchaseOrderFormLine("line-1", "item-a", 2_000, 10_000, persisted = true),
            PurchaseOrderFormLine("line-2", "item-b", 3_000, 5_000, persisted = true),
        )
    }

    @Test
    fun `purchaseOrderToFormState null date and notes become empty and null itemId blank`() {
        val sparse = webPo.copy(
            expectedDeliveryDateIso = null,
            notes = null,
            items = listOf(
                webPo.items[0].copy(itemId = null),
            ),
        )
        val fromPo = purchaseOrderToFormState(sparse)
        assertThat(fromPo.expectedDeliveryDateIso).isEqualTo("")
        assertThat(fromPo.notes).isEqualTo("")
        assertThat(fromPo.lines).containsExactly(
            PurchaseOrderFormLine("line-1", "", 2_000, 10_000, persisted = true),
        )
        assertThat(purchaseOrderToFormState(webPo.copy(items = emptyList())).lines).isEmpty()
    }

    @Test
    fun `add or increment existing keeps id persisted and unit cost`() {
        val lines = purchaseOrderToFormState(webPo).lines

        val incremented = addOrIncrementPurchaseOrderLine(lines, "item-a", 99_999, "unused-id")
        assertThat(incremented).hasSize(2)
        assertThat(incremented[0]).isEqualTo(
            PurchaseOrderFormLine("line-1", "item-a", 3_000, 10_000, persisted = true),
        )
        // Input is not mutated (web golden).
        assertThat(lines[0].quantityOrderedMilli).isEqualTo(2_000)

        val incrementedBy5 = addOrIncrementPurchaseOrderLine(
            lines,
            itemId = "item-b",
            itemCostPricePaise = 99_999,
            newLineId = "unused-id",
            quantityMilli = 5_000,
        )
        assertThat(incrementedBy5[1].quantityOrderedMilli).isEqualTo(8_000)
        assertThat(incrementedBy5[1].id).isEqualTo("line-2")
        assertThat(incrementedBy5[1].unitCostPaise).isEqualTo(5_000)
        assertThat(incrementedBy5[1].persisted).isTrue()
    }

    @Test
    fun `add new line priced at item cost with default one unit`() {
        val lines = purchaseOrderToFormState(webPo).lines
        val withNew = addOrIncrementPurchaseOrderLine(lines, "item-c", 25_000, "new-id")
        assertThat(withNew).hasSize(3)
        assertThat(withNew[2]).isEqualTo(
            PurchaseOrderFormLine("new-id", "item-c", 1_000, 25_000, persisted = false),
        )

        val withNewQty = addOrIncrementPurchaseOrderLine(
            emptyList(),
            itemId = "item-c",
            itemCostPricePaise = 25_000,
            newLineId = "new-id",
            quantityMilli = 4_000,
        )
        assertThat(withNewQty).containsExactly(
            PurchaseOrderFormLine("new-id", "item-c", 4_000, 25_000, persisted = false),
        )
    }

    @Test
    fun `validation messages verbatim and in web order`() {
        assertThat(validatePurchaseOrderForm(formState())).isNull()

        // Supplier before lines.
        assertThat(validatePurchaseOrderForm(formState(supplierId = "", lines = emptyList())))
            .isEqualTo("Select a supplier.")
        assertThat(validatePurchaseOrderForm(formState(supplierId = "   ")))
            .isEqualTo("Select a supplier.")

        assertThat(validatePurchaseOrderForm(formState(lines = emptyList())))
            .isEqualTo("Add at least one item.")
        assertThat(
            validatePurchaseOrderForm(
                formState(lines = listOf(PurchaseOrderFormLine("x", "", 1_000, 1_000))),
            ),
        ).isEqualTo("Add at least one item.")
        // Blank item before quantity.
        assertThat(
            validatePurchaseOrderForm(
                formState(lines = listOf(PurchaseOrderFormLine("x", "", 0, -1))),
            ),
        ).isEqualTo("Add at least one item.")

        assertThat(
            validatePurchaseOrderForm(
                formState(lines = listOf(PurchaseOrderFormLine("x", "item-a", 0, 1_000))),
            ),
        ).isEqualTo("Quantity must be greater than zero.")
        assertThat(
            validatePurchaseOrderForm(
                formState(lines = listOf(PurchaseOrderFormLine("x", "item-a", -5, 1_000))),
            ),
        ).isEqualTo("Quantity must be greater than zero.")
        // Quantity before unit cost.
        assertThat(
            validatePurchaseOrderForm(
                formState(lines = listOf(PurchaseOrderFormLine("x", "item-a", 0, -1))),
            ),
        ).isEqualTo("Quantity must be greater than zero.")

        assertThat(
            validatePurchaseOrderForm(
                formState(lines = listOf(PurchaseOrderFormLine("x", "item-a", 1_000, -1))),
            ),
        ).isEqualTo("Unit cost cannot be negative.")
    }

    @Test
    fun `line total rounding half up`() {
        // 2.5 x Rs 100.01 = Rs 250.025 -> HALF_UP 25003 paise.
        assertThat(purchaseOrderLineTotalPaise(2_500, 10_001)).isEqualTo(25_003)
        assertThat(purchaseOrderLineTotalPaise(1, 1)).isEqualTo(0)
        assertThat(purchaseOrderLineTotalPaise(1_000, 10_001)).isEqualTo(10_001)
        assertThat(purchaseOrderLineTotalPaise(0, 10_001)).isEqualTo(0)
    }

    @Test
    fun `line total overflow guard matches independent BigDecimal computation`() {
        assertThat(purchaseOrderLineTotalPaise(999_999_999_999L, 999_999_999L)).isEqualTo(
            BigDecimal("999999999999")
                .multiply(BigDecimal("999999999"))
                .divide(BigDecimal(1000), 0, RoundingMode.HALF_UP)
                .longValueExact(),
        )
    }

    @Test
    fun `form total is sum of rounded lines Dv7`() {
        // Web fixture total: 2 x Rs 100 + 3 x Rs 50 = Rs 350.
        assertThat(purchaseOrderFormTotalPaise(purchaseOrderToFormState(webPo))).isEqualTo(35_000)
        assertThat(purchaseOrderFormTotalPaise(emptyPurchaseOrderFormState())).isEqualTo(0)

        // Each line raw is 0.5 milli x 1p / 1000 = 0.5p -> HALF_UP 1p per line, sum 2p.
        // Web raw-sum-once would give round(1.0p) = 1p: differs by 1p (deliberate Dv7).
        val state = formState(
            lines = listOf(
                PurchaseOrderFormLine("a", "item-a", 500, 1),
                PurchaseOrderFormLine("b", "item-b", 500, 1),
            ),
        )
        assertThat(purchaseOrderLineTotalPaise(500, 1)).isEqualTo(1)
        assertThat(purchaseOrderFormTotalPaise(state)).isEqualTo(2)
    }

    @Test
    fun `create payload carries no line ids and shapes header`() {
        val (header, lines) = toCreatePurchaseOrderPayload(purchaseOrderToFormState(webPo))
        assertThat(header).isEqualTo(
            PurchaseOrderHeaderPayload(supplierId = "sup-1", expectedDeliveryDateIso = "2026-12-20", notes = "rush"),
        )
        assertThat(lines).containsExactly(
            PurchaseOrderLinePayload(id = null, itemId = "item-a", quantityOrderedMilli = 2_000, unitCostPaise = 10_000),
            PurchaseOrderLinePayload(id = null, itemId = "item-b", quantityOrderedMilli = 3_000, unitCostPaise = 5_000),
        )

        val (blankHeader, _) = toCreatePurchaseOrderPayload(
            formState(
                expectedDeliveryDateIso = "",
                notes = "",
                lines = listOf(PurchaseOrderFormLine("temp", "item-a", 1_000, 1_000, persisted = false)),
            ),
        )
        assertThat(blankHeader).isEqualTo(
            PurchaseOrderHeaderPayload(supplierId = "sup-1", expectedDeliveryDateIso = null, notes = null),
        )

        // Notes non-blank after trim stays verbatim untrimmed (web orderPayload).
        val (verbatimHeader, _) = toCreatePurchaseOrderPayload(formState(notes = "  rush  "))
        assertThat(verbatimHeader.notes).isEqualTo("  rush  ")
        val (whitespaceHeader, _) = toCreatePurchaseOrderPayload(formState(notes = "   "))
        assertThat(whitespaceHeader.notes).isNull()
    }

    @Test
    fun `update payload keeps id only for persisted lines`() {
        val state = formState(
            lines = listOf(
                PurchaseOrderFormLine("line-1", "item-a", 5_000, 9_000, persisted = true),
                PurchaseOrderFormLine("client-generated", "item-c", 1_000, 25_000, persisted = false),
                PurchaseOrderFormLine("unflagged", "item-b", 2_000, 5_000),
            ),
        )
        val (header, lines) = toUpdatePurchaseOrderPayload(state)
        assertThat(header).isEqualTo(
            PurchaseOrderHeaderPayload(supplierId = "sup-1", expectedDeliveryDateIso = "2026-12-20", notes = "rush"),
        )
        assertThat(lines).containsExactly(
            PurchaseOrderLinePayload(id = "line-1", itemId = "item-a", quantityOrderedMilli = 5_000, unitCostPaise = 9_000),
            PurchaseOrderLinePayload(id = null, itemId = "item-c", quantityOrderedMilli = 1_000, unitCostPaise = 25_000),
            PurchaseOrderLinePayload(id = null, itemId = "item-b", quantityOrderedMilli = 2_000, unitCostPaise = 5_000),
        )
    }

    @Test
    fun `low stock suggested quantity ceil deficit times 1_2 min one unit`() {
        // deficit 0 -> ceil(0) clamped to 1 unit = 1000 milli.
        assertThat(suggestedLowStockQuantityMilli(stockMilli = 5_000, reorderMilli = 5_000)).isEqualTo(1_000)
        // deficit 2500 milli -> 2500 * 6/5 = 3000.
        assertThat(suggestedLowStockQuantityMilli(stockMilli = 2_500, reorderMilli = 5_000)).isEqualTo(3_000)
        // deficit 1 milli -> ceil(1.2) = 2 milli clamped to 1000.
        assertThat(suggestedLowStockQuantityMilli(stockMilli = 4_999, reorderMilli = 5_000)).isEqualTo(1_000)
        // deficit 2001 -> ceil(2401.2) = 2402 milli -> whole-unit ceil 3000.
        assertThat(suggestedLowStockQuantityMilli(stockMilli = 2_999, reorderMilli = 5_000)).isEqualTo(3_000)
        // No deficit (stock above reorder) -> 1 unit floor.
        assertThat(suggestedLowStockQuantityMilli(stockMilli = 9_000, reorderMilli = 5_000)).isEqualTo(1_000)
    }

    @Test
    fun `lowStockSuggestedQtyCeilsWholeUnits`() {
        // Web LowStockSuggestions.tsx:26-30: `Math.ceil(deficit * 1.2)`
        // where deficit is a whole number of units, then `Math.max(1, qty)`.
        // Android holds stock/reorder in milli, so the suggested milli must
        // be rounded UP to a whole-unit boundary (ceil(milli / 1000) * 1000)
        // to match the web's integer-unit result.
        assertThat(suggestedLowStockQuantityMilli(stockMilli = 5_000, reorderMilli = 5_000))
            .isEqualTo(1_000) // web max(1, ceil(0)) = 1 unit
        assertThat(suggestedLowStockQuantityMilli(stockMilli = 2_500, reorderMilli = 5_000))
            .isEqualTo(3_000) // deficit 2.5 units -> ceil(3) = 3
        assertThat(suggestedLowStockQuantityMilli(stockMilli = 3_000, reorderMilli = 5_000))
            .isEqualTo(3_000) // deficit 2 units -> ceil(2.4) = 3 (was 2400 milli)
        assertThat(suggestedLowStockQuantityMilli(stockMilli = 4_000, reorderMilli = 5_000))
            .isEqualTo(2_000) // deficit 1 unit -> ceil(1.2) = 2 (was 1200 milli)
        assertThat(suggestedLowStockQuantityMilli(stockMilli = -1_000, reorderMilli = 5_000))
            .isEqualTo(8_000) // deficit 6 units -> ceil(7.2) = 8 (was 7200 milli)
        assertThat(suggestedLowStockQuantityMilli(stockMilli = 4_999, reorderMilli = 5_000))
            .isEqualTo(1_000) // sub-unit deficit -> clamp to 1 whole unit
    }

    @Test
    fun `receive good path skips zero lines web golden adapted`() {
        // Web po-receive-lines.test.mjs good case, in milli/paise.
        val request = buildReceiveRequest(
            listOf(
                ReceiveDraftLine(
                    purchaseOrderItemId = "l1",
                    remainingMilli = 5_000,
                    unitCostPaise = 10_000,
                    quantityMilli = 2_000,
                ),
                ReceiveDraftLine(
                    purchaseOrderItemId = "l2",
                    remainingMilli = 3_000,
                    unitCostPaise = 5_000,
                    quantityMilli = 0,
                ),
            ),
            notes = null,
        )
        assertThat(request).isEqualTo(
            ReceiveRequest.Ok(
                items = listOf(ReceiveLineRequest(purchaseOrderItemId = "l1", quantityMilli = 2_000)),
                totalPaise = 20_000,
                notes = null,
            ),
        )
    }

    @Test
    fun `receive total is sum of rounded lines paise exact equivalent of web 2 by 10_005`() {
        // Web golden: qty 2 x unitCost 10.005 -> 20.01 raw-sum. Half-paise is not
        // representable in paise integers, so the paise-exact equivalent is
        // qty 2000 milli x 1001p -> 2002p (2 x Rs 10.01 = Rs 20.02).
        val request = buildReceiveRequest(
            listOf(
                ReceiveDraftLine(
                    purchaseOrderItemId = "l1",
                    remainingMilli = 5_000,
                    unitCostPaise = 1_001,
                    quantityMilli = 2_000,
                ),
            ),
            notes = null,
        )
        assertThat(request).isEqualTo(
            ReceiveRequest.Ok(
                items = listOf(ReceiveLineRequest(purchaseOrderItemId = "l1", quantityMilli = 2_000)),
                totalPaise = 2_002,
                notes = null,
            ),
        )

        // Dv7: two 0.5p-raw lines sum to 2p rounded-per-line, not 1p raw-sum.
        val rounded = buildReceiveRequest(
            listOf(
                ReceiveDraftLine("l1", remainingMilli = 5_000, unitCostPaise = 1, quantityMilli = 500),
                ReceiveDraftLine("l2", remainingMilli = 5_000, unitCostPaise = 1, quantityMilli = 500),
            ),
            notes = null,
        )
        assertThat(rounded).isEqualTo(
            ReceiveRequest.Ok(
                items = listOf(
                    ReceiveLineRequest(purchaseOrderItemId = "l1", quantityMilli = 500),
                    ReceiveLineRequest(purchaseOrderItemId = "l2", quantityMilli = 500),
                ),
                totalPaise = 2,
                notes = null,
            ),
        )
    }

    @Test
    fun `receive errors verbatim`() {
        assertThat(
            buildReceiveRequest(
                listOf(ReceiveDraftLine("l1", remainingMilli = 5_000, unitCostPaise = 10_000, quantityMilli = -1)),
                notes = null,
            ),
        ).isEqualTo(ReceiveRequest.Error("Quantities must be positive numbers."))

        assertThat(
            buildReceiveRequest(
                listOf(ReceiveDraftLine("l1", remainingMilli = 5_000, unitCostPaise = 10_000, quantityMilli = 0)),
                notes = null,
            ),
        ).isEqualTo(ReceiveRequest.Error("Enter a quantity to receive."))

        assertThat(buildReceiveRequest(emptyList(), notes = null))
            .isEqualTo(ReceiveRequest.Error("Enter a quantity to receive."))

        assertThat(
            buildReceiveRequest(
                listOf(ReceiveDraftLine("l1", remainingMilli = 5_000, unitCostPaise = 10_000, quantityMilli = 6_000)),
                notes = null,
            ),
        ).isEqualTo(ReceiveRequest.Error("Quantity cannot exceed the remaining amount."))
    }

    @Test
    fun `receive first error wins in line order`() {
        // Task 1 review ledger pin: with two invalid lines the
        // builder reports the FIRST line's error in both orders
        // (web purchase-order-receive-request.ts loop order).
        val overRemaining = ReceiveDraftLine("l1", remainingMilli = 5_000, unitCostPaise = 100, quantityMilli = 6_000)
        val negative = ReceiveDraftLine("l2", remainingMilli = 5_000, unitCostPaise = 100, quantityMilli = -1)
        assertThat(buildReceiveRequest(listOf(overRemaining, negative), notes = null))
            .isEqualTo(ReceiveRequest.Error("Quantity cannot exceed the remaining amount."))
        assertThat(buildReceiveRequest(listOf(negative, overRemaining), notes = null))
            .isEqualTo(ReceiveRequest.Error("Quantities must be positive numbers."))
    }

    @Test
    fun `receive notes trimmed to null when blank`() {
        val line = ReceiveDraftLine("l1", remainingMilli = 5_000, unitCostPaise = 100, quantityMilli = 1_000)
        assertThat(buildReceiveRequest(listOf(line), notes = "  note "))
            .isEqualTo(
                ReceiveRequest.Ok(
                    items = listOf(ReceiveLineRequest("l1", 1_000)),
                    totalPaise = 100,
                    notes = "note",
                ),
            )
        assertThat(
            (buildReceiveRequest(listOf(line), notes = "   ") as ReceiveRequest.Ok).notes,
        ).isNull()
        assertThat(
            (buildReceiveRequest(listOf(line), notes = null) as ReceiveRequest.Ok).notes,
        ).isNull()
    }
}
