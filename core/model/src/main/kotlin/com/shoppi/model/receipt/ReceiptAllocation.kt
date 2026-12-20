package com.shoppi.model.receipt

/** Kind of outstanding debt a receipt can be applied to. */
enum class DebtKind { OPENING, INVOICE }

/**
 * An outstanding amount a receipt can be applied to. For an opening item
 * [invoiceId] and [invoiceNo] are null and [dateIso] is ignored for
 * ordering (opening debt is always first).
 */
data class ReceiptDebtItem(
    val kind: DebtKind,
    val invoiceId: String?,
    val invoiceNo: String?,
    val dateIso: String,
    val balancePaise: Long,
)

/** Advisory preview of one allocation produced by [allocateReceipt]. */
data class ReceiptAllocationPreview(
    val kind: DebtKind,
    val invoiceId: String?,
    val invoiceNo: String?,
    val amountPaise: Long,
)

/** Outcome of [allocateReceipt]; failures mirror the web error order. */
sealed interface ReceiptAllocationResult {
    data class Allocated(val allocations: List<ReceiptAllocationPreview>) : ReceiptAllocationResult

    /** Amount was not positive ("Receipt amount must be greater than zero."). */
    data object InvalidAmount : ReceiptAllocationResult

    /**
     * Amount exceeded the total outstanding debt; [totalPaise] carries the
     * maximum (sum of positive balances) for the exceeds-debt message.
     */
    data class ExceedsDebt(val totalPaise: Long) : ReceiptAllocationResult
}

// Opening first (regardless of its dateIso), then dateIso, invoiceNo and
// invoiceId ascending. String comparison is exact for ISO yyyy-MM-dd dates;
// null invoice fields (opening items) sort before non-null.
private val RECEIPT_DEBT_ORDER: Comparator<ReceiptDebtItem> = compareBy(
    { if (it.kind == DebtKind.OPENING) 0 else 1 },
    { it.dateIso },
    { it.invoiceNo },
    { it.invoiceId },
)

/**
 * Applies a receipt oldest-first: opening debt first, then invoices by
 * date. The input list is never mutated (a sorted copy is used).
 *
 * Port of web `src/lib/receipts.ts` `allocateOldestFirst`/`compareDebtItems`
 * with the server order from `docs/migrations/00050` (latest body of
 * `00031_receipt_and_debt_rpcs.sql`): `invoice_date, invoice_no, id`
 * ascending (spec Dv6, not the web preview's label tie-break). Deliberate
 * differences from the float-based web client: integer-paise arithmetic
 * with no tolerance or rounding (web `MONEY_TOLERANCE`), typed results
 * instead of exceptions, and [ReceiptAllocationResult.ExceedsDebt.totalPaise]
 * summing positive balances only (web sums raw balances, but its items are
 * non-negative by construction; callers pass positive dues only).
 */
fun allocateReceipt(items: List<ReceiptDebtItem>, amountPaise: Long): ReceiptAllocationResult {
    if (amountPaise <= 0L) return ReceiptAllocationResult.InvalidAmount

    val totalPaise = items.sumOf { if (it.balancePaise > 0L) it.balancePaise else 0L }
    if (amountPaise > totalPaise) return ReceiptAllocationResult.ExceedsDebt(totalPaise)

    var remaining = amountPaise
    val allocations = mutableListOf<ReceiptAllocationPreview>()
    for (item in items.sortedWith(RECEIPT_DEBT_ORDER)) {
        if (remaining <= 0L) break
        if (item.balancePaise <= 0L) continue
        val applied = minOf(remaining, item.balancePaise)
        allocations += ReceiptAllocationPreview(
            kind = item.kind,
            invoiceId = item.invoiceId,
            invoiceNo = item.invoiceNo,
            amountPaise = applied,
        )
        remaining -= applied
    }
    return ReceiptAllocationResult.Allocated(allocations.toList())
}
