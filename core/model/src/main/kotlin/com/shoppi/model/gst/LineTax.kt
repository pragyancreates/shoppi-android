package com.shoppi.model.gst

import com.shoppi.model.Money
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * Inputs for one tax-inclusive billable line.
 *
 * Preconditions, enforced in init: quantity is non-negative,
 * discountBps is in 0..10000 (0..100%), and rateInclusive is
 * non-negative. v1 ruling: there are no adjustment lines (Tally
 * import is deferred), so every input here is billable and no adjustment
 * marker exists in v1; the Tally phase will add one with its imported-line
 * model.
 */
data class TaxLineInput(
    val quantity: Int,
    val rateInclusive: Money,
    val discountBps: Int,
    val gstRate: GstRate,
) {
    init {
        require(quantity >= 0) { "quantity must be non-negative: $quantity" }
        require(discountBps in 0..10_000) { "discountBps must be in 0..10000: $discountBps" }
        require(rateInclusive.paise >= 0) { "rateInclusive must be non-negative: $rateInclusive" }
    }
}

/** Computed tax for a billable line (see the v1 no-adjustment-lines ruling on TaxLineInput). */
data class TaxLineResult(
    val taxable: Money,
    val cgst: Money,
    val sgst: Money,
    val igst: Money,
    val lineTotal: Money,
    val gstRate: GstRate,
)

data class ProcessedTaxTotals(
    val taxable: Money,
    val cgst: Money,
    val sgst: Money,
    val igst: Money,
    val rawGrandTotal: Money,
    val grandTotal: Money,
    val roundOff: Money,
)

/** rate is whole percent, or null for a legacy row with no stored rate. */
data class TaxSummaryRow(
    val rate: Int?,
    val taxable: Money,
    val cgst: Money,
    val sgst: Money,
    val igst: Money,
)

data class SnapshotTax(
    val cgst: Money,
    val sgst: Money,
    val igst: Money,
)

private val DIVISION_CONTEXT = MathContext(34, RoundingMode.HALF_UP)

/** Round a paise-precision BigDecimal to whole paise (2dp rupees), HALF_UP. */
private fun roundToPaise(value: BigDecimal): Long = value
    .setScale(0, RoundingMode.HALF_UP)
    .longValueExact()

/**
 * Tax-inclusive line engine, ported from the website computeLineTax.
 *
 * The taxable amount is rounded from the unrounded back-out, the heads are
 * rounded from the unrounded GST, and the line total is the sum of the
 * rounded parts. Intra-state halves are each rounded, so twice the half can
 * differ from the rounded total GST by a paise; that quirk is preserved.
 */
fun computeLineTax(input: TaxLineInput, interState: Boolean): TaxLineResult {
    require(input.rateInclusive.paise <= Money.MAX_DOCUMENT_PAISE)
    val percent = input.gstRate.percent
    val grossPaise = BigDecimal(input.rateInclusive.paise)
        .multiply(BigDecimal(input.quantity))
        .multiply(BigDecimal((10_000 - input.discountBps).toLong()))
        .divide(BigDecimal(10_000L))
    require(grossPaise.setScale(0, RoundingMode.HALF_UP) <= BigDecimal.valueOf(Money.MAX_DOCUMENT_PAISE))
    val taxablePaiseExact = grossPaise
        .multiply(BigDecimal(100))
        .divide(BigDecimal(100 + percent), DIVISION_CONTEXT)
    val totalGstPaiseExact = grossPaise.subtract(taxablePaiseExact)

    var cgst = Money.ZERO
    var sgst = Money.ZERO
    var igst = Money.ZERO
    if (percent > 0) {
        if (interState) {
            igst = Money(roundToPaise(totalGstPaiseExact))
        } else {
            val half = Money(roundToPaise(totalGstPaiseExact.divide(BigDecimal(2))))
            cgst = half
            sgst = half
        }
    }
    val taxable = Money(roundToPaise(taxablePaiseExact))
    return TaxLineResult(
        taxable = taxable,
        cgst = cgst,
        sgst = sgst,
        igst = igst,
        lineTotal = (taxable + cgst + sgst + igst).also { require(it.paise <= Money.MAX_DOCUMENT_PAISE) },
        gstRate = input.gstRate,
    )
}

fun sumProcessedTax(lines: List<TaxLineResult>): ProcessedTaxTotals {
    fun sum(field: (TaxLineResult) -> Money) = lines.fold(Money.ZERO) { acc, line ->
        val amount = field(line)
        require(amount.paise in 0..(Money.MAX_DOCUMENT_PAISE - acc.paise))
        acc + amount
    }
    val taxable = sum { it.taxable }
    val cgst = sum { it.cgst }
    val sgst = sum { it.sgst }
    val igst = sum { it.igst }
    val rawGrandTotal = taxable + cgst + sgst + igst
    val grandTotal = rawGrandTotal.roundToRupee()
    require(grandTotal.paise <= Money.MAX_DOCUMENT_PAISE)
    return ProcessedTaxTotals(
        taxable = taxable,
        cgst = cgst,
        sgst = sgst,
        igst = igst,
        rawGrandTotal = rawGrandTotal,
        grandTotal = grandTotal,
        roundOff = grandTotal - rawGrandTotal,
    )
}

/**
 * Rate-wise summary over billable computed lines, sorted by rate ascending.
 *
 * Contract: [items] are billable computed lines only. v1 has no adjustment
 * lines (controller ruling; see TaxLineInput), so nothing is excluded here
 * and a genuine 0% billable line still produces a 0% row. The rate-less row
 * is reserved for legacy snapshots whose lines carry no tax while the
 * header does.
 *
 * Drift against the header totals is absorbed into the largest-taxable row
 * so the printed table reconciles. The smallest nonzero drift between two
 * whole-paise totals is 1 paise (0.01 rupees), already over the 0.005
 * threshold. Legacy snapshots whose lines carry no tax but whose header
 * does collapse to a single rate-less row carrying the header totals.
 */
fun buildRateSummary(items: List<TaxLineResult>, totals: ProcessedTaxTotals): List<TaxSummaryRow> {
    val headerTaxPositive = totals.cgst.paise > 0 || totals.sgst.paise > 0 || totals.igst.paise > 0
    if (items.isEmpty()) {
        return if (headerTaxPositive) {
            listOf(
                TaxSummaryRow(
                    rate = null,
                    taxable = totals.taxable,
                    cgst = totals.cgst,
                    sgst = totals.sgst,
                    igst = totals.igst,
                ),
            )
        } else {
            emptyList()
        }
    }
    val linesHaveNoTax = items.all { it.cgst == Money.ZERO && it.sgst == Money.ZERO && it.igst == Money.ZERO }
    if (linesHaveNoTax && headerTaxPositive) {
        return listOf(
            TaxSummaryRow(
                rate = null,
                taxable = totals.taxable,
                cgst = totals.cgst,
                sgst = totals.sgst,
                igst = totals.igst,
            ),
        )
    }

    val rows = items.groupBy { it.gstRate.percent }.entries
        .sortedBy { it.key }
        .map { (rate, linesInGroup) ->
            TaxSummaryRow(
                rate = rate,
                taxable = linesInGroup.fold(Money.ZERO) { acc, line -> acc + line.taxable },
                cgst = linesInGroup.fold(Money.ZERO) { acc, line -> acc + line.cgst },
                sgst = linesInGroup.fold(Money.ZERO) { acc, line -> acc + line.sgst },
                igst = linesInGroup.fold(Money.ZERO) { acc, line -> acc + line.igst },
            )
        }
        .toMutableList()

    val taxableDiff = totals.taxable - rows.fold(Money.ZERO) { acc, row -> acc + row.taxable }
    val cgstDiff = totals.cgst - rows.fold(Money.ZERO) { acc, row -> acc + row.cgst }
    val sgstDiff = totals.sgst - rows.fold(Money.ZERO) { acc, row -> acc + row.sgst }
    val igstDiff = totals.igst - rows.fold(Money.ZERO) { acc, row -> acc + row.igst }
    val hasDrift = taxableDiff.paise != 0L || cgstDiff.paise != 0L || sgstDiff.paise != 0L || igstDiff.paise != 0L
    if (hasDrift) {
        val largestIndex = rows.indices.reduce { best, index ->
            if (rows[index].taxable.paise > rows[best].taxable.paise) index else best
        }
        val largest = rows[largestIndex]
        rows[largestIndex] = largest.copy(
            taxable = largest.taxable + taxableDiff,
            cgst = largest.cgst + cgstDiff,
            sgst = largest.sgst + sgstDiff,
            igst = largest.igst + igstDiff,
        )
    }
    return rows
}

/**
 * Tax heads for a stored line: the stored heads win when any is nonzero;
 * otherwise a positive whole-percent gstRate is applied to the taxable
 * amount, and a nil-rated line stays zero.
 */
fun lineTaxFromSnapshot(
    amount: Money,
    gstRate: Int,
    cgst: Money?,
    sgst: Money?,
    igst: Money?,
    interState: Boolean,
): SnapshotTax {
    val storedCgst = cgst ?: Money.ZERO
    val storedSgst = sgst ?: Money.ZERO
    val storedIgst = igst ?: Money.ZERO
    if (storedCgst != Money.ZERO || storedSgst != Money.ZERO || storedIgst != Money.ZERO) {
        return SnapshotTax(cgst = storedCgst, sgst = storedSgst, igst = storedIgst)
    }
    if (gstRate <= 0) {
        return SnapshotTax(cgst = Money.ZERO, sgst = Money.ZERO, igst = Money.ZERO)
    }
    val totalTaxPaise = roundToPaise(
        BigDecimal(amount.paise)
            .multiply(BigDecimal(gstRate))
            .divide(BigDecimal(100)),
    )
    if (interState) {
        return SnapshotTax(cgst = Money.ZERO, sgst = Money.ZERO, igst = Money(totalTaxPaise))
    }
    val half = Money(roundToPaise(BigDecimal(totalTaxPaise).divide(BigDecimal(2))))
    return SnapshotTax(cgst = half, sgst = half, igst = Money.ZERO)
}
