package com.shoppi.feature.invoices.detail

import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.model.Money
import com.shoppi.model.gst.GstRate
import com.shoppi.model.gst.ProcessedTaxTotals
import com.shoppi.model.gst.TaxLineResult
import com.shoppi.model.gst.TaxSummaryRow
import com.shoppi.model.gst.buildRateSummary
import com.shoppi.model.gst.lineTaxFromSnapshot

/**
 * Stored-head rate summary: each stored line contributes its
 * stored taxable/heads through lineTaxFromSnapshot (the
 * fallback covers legacy zero-head lines), then
 * buildRateSummary groups by slab against the stored header
 * totals with its drift absorption. Non-slab stored rates
 * (legacy imports) cannot build a GstRate, so those lines
 * group manually by their raw percent without drift shaping.
 *
 * [interState] only selects the fallback head for zero-head
 * lines; callers derive it from the stored IGST heads (or the
 * seller/buyer states, for freshly composed documents).
 */
internal fun storedRateSummary(detail: InvoiceDetail, interState: Boolean): List<TaxSummaryRow> {
    val snapshotTaxes = detail.lines.map { line ->
        line to lineTaxFromSnapshot(
            amount = Money(line.taxableAmountPaise),
            gstRate = line.gstRatePercent,
            cgst = Money(line.cgstAmountPaise),
            sgst = Money(line.sgstAmountPaise),
            igst = Money(line.igstAmountPaise),
            interState = interState,
        )
    }
    val allSlab = snapshotTaxes.all { (line, _) -> line.gstRatePercent in GstRate.ALLOWED }
    if (!allSlab) {
        return snapshotTaxes
            .groupBy { it.first.gstRatePercent }
            .entries.sortedBy { it.key }
            .map { (rate, rows) ->
                TaxSummaryRow(
                    rate = rate,
                    taxable = rows.fold(Money.ZERO) { acc, r -> acc + Money(r.first.taxableAmountPaise) },
                    cgst = rows.fold(Money.ZERO) { acc, r -> acc + r.second.cgst },
                    sgst = rows.fold(Money.ZERO) { acc, r -> acc + r.second.sgst },
                    igst = rows.fold(Money.ZERO) { acc, r -> acc + r.second.igst },
                )
            }
    }
    val lineResults = snapshotTaxes.map { (line, tax) ->
        TaxLineResult(
            taxable = Money(line.taxableAmountPaise),
            cgst = tax.cgst,
            sgst = tax.sgst,
            igst = tax.igst,
            lineTotal = Money(line.lineTotalPaise),
            gstRate = GstRate(line.gstRatePercent),
        )
    }
    val taxable = Money(detail.taxableSubtotalPaise)
    val cgst = Money(detail.cgstTotalPaise)
    val sgst = Money(detail.sgstTotalPaise)
    val igst = Money(detail.igstTotalPaise)
    val rawGrand = taxable + cgst + sgst + igst
    val totals = ProcessedTaxTotals(
        taxable = taxable,
        cgst = cgst,
        sgst = sgst,
        igst = igst,
        rawGrandTotal = rawGrand,
        grandTotal = rawGrand + Money(detail.roundOffPaise),
        roundOff = Money(detail.roundOffPaise),
    )
    return buildRateSummary(lineResults, totals)
}
