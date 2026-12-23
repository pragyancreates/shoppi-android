package com.shoppi.model.purchase

import com.shoppi.model.Money
import java.math.BigDecimal
import java.math.RoundingMode

/** Port of web `src/lib/purchase-order-form.ts` (with the Dv7 total deviation). */

data class PurchaseOrderFormLine(
    val id: String,
    val itemId: String,
    val quantityOrderedMilli: Long,
    val unitCostPaise: Long,
    val persisted: Boolean = false,
)

data class PurchaseOrderFormState(
    val supplierId: String,
    val expectedDeliveryDateIso: String,
    val notes: String,
    val lines: List<PurchaseOrderFormLine>,
)

data class PurchaseOrderHeaderPayload(
    val supplierId: String,
    val expectedDeliveryDateIso: String?,
    val notes: String?,
)

data class PurchaseOrderLinePayload(
    val id: String?,
    val itemId: String,
    val quantityOrderedMilli: Long,
    val unitCostPaise: Long,
)

fun emptyPurchaseOrderFormState(): PurchaseOrderFormState =
    PurchaseOrderFormState(supplierId = "", expectedDeliveryDateIso = "", notes = "", lines = emptyList())

fun purchaseOrderToFormState(po: PurchaseOrder): PurchaseOrderFormState =
    PurchaseOrderFormState(
        supplierId = po.supplierId,
        expectedDeliveryDateIso = po.expectedDeliveryDateIso?.take(10) ?: "",
        notes = po.notes ?: "",
        lines = po.items.map { line ->
            PurchaseOrderFormLine(
                id = line.id,
                itemId = line.itemId ?: "",
                quantityOrderedMilli = line.quantityOrderedMilli,
                unitCostPaise = line.unitCostPaise,
                persisted = true,
            )
        },
    )

/**
 * Web `addOrIncrementPurchaseOrderLine`: an existing itemId increments in
 * place (id/persisted/unit cost kept); a new item appends a line priced at
 * the item cost. The caller supplies [newLineId] so the model stays pure.
 */
fun addOrIncrementPurchaseOrderLine(
    lines: List<PurchaseOrderFormLine>,
    itemId: String,
    itemCostPricePaise: Long,
    newLineId: String,
    quantityMilli: Long = 1_000L,
): List<PurchaseOrderFormLine> {
    val existingIndex = lines.indexOfFirst { it.itemId == itemId }
    if (existingIndex >= 0) {
        return lines.mapIndexed { index, line ->
            if (index == existingIndex) {
                val current = line.quantityOrderedMilli
                line.copy(quantityOrderedMilli = if (quantityMilli in 0..(MAX_PO_MILLI - current)) {
                    current + quantityMilli
                } else MAX_PO_MILLI + 1)
            } else {
                line
            }
        }
    }
    return lines + PurchaseOrderFormLine(
        id = newLineId,
        itemId = itemId,
        quantityOrderedMilli = quantityMilli,
        unitCostPaise = itemCostPricePaise,
        persisted = false,
    )
}

fun validatePurchaseOrderForm(state: PurchaseOrderFormState): String? {
    if (state.supplierId.isBlank()) return "Select a supplier."
    if (state.lines.isEmpty() || state.lines.any { it.itemId.isBlank() }) {
        return "Add at least one item."
    }
    if (state.lines.any { it.quantityOrderedMilli <= 0 }) {
        return "Quantity must be greater than zero."
    }
    if (state.lines.any { it.unitCostPaise < 0 }) {
        return "Unit cost cannot be negative."
    }
    if (purchaseOrderFormTotalPaise(state) == null) return PO_LIMIT_ERROR
    return null
}

const val PO_LIMIT_ERROR = "Purchase order exceeds the permitted amount."
const val MAX_PO_MILLI = 999_999_999_999_999L // numeric(15,3)

fun checkedPurchaseLine(quantityMilli: Long, unitCostPaise: Long, subtotal: Long = 0): Long? {
    if (quantityMilli !in 1..MAX_PO_MILLI || unitCostPaise !in 0..Money.MAX_DOCUMENT_PAISE) return null
    val rounded = roundedPurchaseLine(quantityMilli, unitCostPaise)
    if (rounded > BigDecimal.valueOf(Money.MAX_DOCUMENT_PAISE - subtotal)) return null
    return rounded.longValueExact()
}

/** `quantityMilli x unitCostPaise / 1000`, HALF_UP to whole paise, overflow-safe. */
fun purchaseOrderLineTotalPaise(quantityMilli: Long, unitCostPaise: Long): Long =
    roundedPurchaseLine(quantityMilli, unitCostPaise).longValueExact()

private fun roundedPurchaseLine(quantityMilli: Long, unitCostPaise: Long) =
    BigDecimal.valueOf(quantityMilli)
        .multiply(BigDecimal.valueOf(unitCostPaise))
        .divide(BigDecimal.valueOf(1_000L), 0, RoundingMode.HALF_UP)

/**
 * Round [milli] UP to a whole-unit boundary (`ceil(milli / 1000) * 1000`).
 * Web quantities are integer units, so an Android milli value must never
 * produce a fractional-unit suggestion; never negative.
 */
fun wholeUnitsCeilMilli(milli: Long): Long =
    ((milli + 999L) / 1_000L).coerceAtLeast(0L) * 1_000L

/** Stored-consistent total (Dv7): sum of per-line rounded totals.
 *  A negative unit cost is the unparseable-text sentinel (`-1`): it is
 *  still surfaced by validation, but must not render as a negative line
 *  or subtract from the displayed grand total. */
fun purchaseOrderFormTotalPaise(state: PurchaseOrderFormState): Long? {
    var total = 0L
    for (line in state.lines) {
        total += checkedPurchaseLine(line.quantityOrderedMilli, line.unitCostPaise, total) ?: return null
    }
    return total
}

/**
 * Web `LowStockSuggestions.tsx:26-30`: `max(1 unit, ceil(deficit x 1.2))`.
 * Web holds stock/reorder as integer units, so the milli result is rounded
 * up to a whole unit (`ceil(milli / 1000) * 1000`) to match its integer-unit
 * suggestion (C10 whole-unit ceil).
 */
fun suggestedLowStockQuantityMilli(stockMilli: Long, reorderMilli: Long): Long {
    val deficitMilli = BigDecimal.valueOf(reorderMilli).subtract(BigDecimal.valueOf(stockMilli))
    if (deficitMilli <= BigDecimal.ZERO) return 1_000L
    val suggested = deficitMilli
        .multiply(BigDecimal.valueOf(6L))
        .divide(BigDecimal.valueOf(5L), 0, RoundingMode.CEILING)
        .longValueExact()
    return maxOf(1_000L, wholeUnitsCeilMilli(suggested))
}

private fun PurchaseOrderFormState.toHeaderPayload(): PurchaseOrderHeaderPayload =
    PurchaseOrderHeaderPayload(
        supplierId = supplierId,
        expectedDeliveryDateIso = expectedDeliveryDateIso.takeIf { it.isNotEmpty() },
        notes = notes.takeIf { it.isNotBlank() },
    )

fun toCreatePurchaseOrderPayload(
    state: PurchaseOrderFormState,
): Pair<PurchaseOrderHeaderPayload, List<PurchaseOrderLinePayload>> =
    state.toHeaderPayload() to state.lines.map { line ->
        PurchaseOrderLinePayload(
            id = null,
            itemId = line.itemId,
            quantityOrderedMilli = line.quantityOrderedMilli,
            unitCostPaise = line.unitCostPaise,
        )
    }

fun toUpdatePurchaseOrderPayload(
    state: PurchaseOrderFormState,
): Pair<PurchaseOrderHeaderPayload, List<PurchaseOrderLinePayload>> =
    state.toHeaderPayload() to state.lines.map { line ->
        PurchaseOrderLinePayload(
            id = if (line.persisted) line.id else null,
            itemId = line.itemId,
            quantityOrderedMilli = line.quantityOrderedMilli,
            unitCostPaise = line.unitCostPaise,
        )
    }
