package com.shoppi.feature.invoices.document

import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.data.invoice.StoredInvoiceLine
import com.shoppi.feature.invoices.detail.storedRateSummary
import com.shoppi.feature.invoices.list.formatInvoiceDate
import com.shoppi.model.Money
import com.shoppi.model.Quantity
import com.shoppi.model.document.packAddressRows
import com.shoppi.model.gst.StoredInvoiceTaxContextInput
import com.shoppi.model.gst.TaxContextInput
import com.shoppi.model.gst.formatPlaceOfSupply
import com.shoppi.model.gst.numberToWordsInr
import com.shoppi.model.gst.resolveStoredInvoiceTaxContext
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/** Text style of a [DocLine]; renderers map each style to a pinned font/size/weight. */
enum class DocTextStyle { NAME, BODY, BODY_BOLD, LABEL, DETAIL, DETAIL_MONO }

/** One printable line of text with its style, in reading order. */
data class DocLine(val text: String, val style: DocTextStyle)

/**
 * One item-table row, fully formatted by the builder (spec section 7
 * item 4): [index] is 0-based (the printed Sl.No. is index + 1),
 * [descriptionLines] are wrapped at [InvoiceLayout.DESC_MAX_CHARS]
 * with nothing truncated, and [detailLines] carry in order the
 * service note, `Model:`, wrapped serials and `HSN/SAC:` sub-lines,
 * each only when present.
 */
data class DocumentLine(
    val index: Int,
    val descriptionLines: List<String>,
    val detailLines: List<DocLine>,
    val quantityLabel: String,
    val rateInclusiveLabel: String,
    val rateTaxableLabel: String,
    val perLabel: String,
    val discountLabel: String,
    val amountLabel: String,
    val amountPaise: Money,
)

/**
 * One GST tax-analysis row (spec section 7 item 7). [rateLabel] is
 * `{rate}%` inter-state, the trimmed halved `{rate/2}%` intra-state,
 * or an em dash for a legacy rate-less row. [totalTax] is always
 * cgst + sgst + igst for the row.
 */
data class TaxAnalysisRow(
    val rateLabel: String,
    val taxable: Money,
    val cgst: Money,
    val sgst: Money,
    val igst: Money,
    val totalTax: Money,
)

/**
 * The whole printable invoice (spec section 7), built once from the
 * stored snapshot so the Compose preview and the PDF renderer draw
 * identical content. Block conventions for renderers:
 * [sellerLines] starts with the uppercased seller name (NAME);
 * [buyerLines] starts with the `Buyer (Bill to)` LABEL line;
 * [bankLines] starts with the `Company's Bank Details` heading and
 * is empty when no bank data renders. [roundOff] is null unless the
 * stored round-off is non-zero. [signatureSellerName] is the raw
 * (trimmed) seller name for the `for {seller}` signature line, which
 * the renderer uppercases.
 */
data class InvoiceDocument(
    val invoiceNo: String,
    val dateLabel: String,
    val paymentTermsLabel: String,
    val sellerLines: List<DocLine>,
    val buyerLines: List<DocLine>,
    val lines: List<DocumentLine>,
    val totalQuantityLabel: String,
    val taxableSubtotal: Money,
    val taxRows: List<Pair<String, Money>>,
    val roundOff: Money?,
    val grandTotal: Money,
    val amountInWords: String,
    val interState: Boolean,
    val taxAnalysisRows: List<TaxAnalysisRow>,
    val taxInWords: String,
    val bankLines: List<DocLine>,
    val signatureSellerName: String,
)

/**
 * Builds the printable [InvoiceDocument] from a stored snapshot
 * (spec section 7). Inter/intra comes from the ported
 * [resolveStoredInvoiceTaxContext] over the stored heads, and the
 * same flag feeds [storedRateSummary] so fallback amounts land
 * under the right heads. Declaration and footer-note text are
 * renderer constants (Tasks 6-7); bank lines are built here.
 */
fun buildInvoiceDocument(detail: InvoiceDetail): InvoiceDocument {
    val cgstTotal = Money(detail.cgstTotalPaise)
    val sgstTotal = Money(detail.sgstTotalPaise)
    val igstTotal = Money(detail.igstTotalPaise)
    val taxContext = resolveStoredInvoiceTaxContext(
        StoredInvoiceTaxContextInput(
            context = TaxContextInput(
                sellerStateCode = detail.sellerStateCode,
                sellerState = detail.sellerStateName,
                sellerGstin = detail.sellerGstin,
                buyerStateCode = detail.buyer.stateCode,
                buyerState = detail.buyer.stateName,
                buyerGstin = detail.buyer.gstin,
                placeOfSupplyCode = detail.buyer.placeOfSupplyCode,
                placeOfSupply = detail.buyer.placeOfSupplyName,
            ),
            cgstTotal = cgstTotal,
            sgstTotal = sgstTotal,
            igstTotal = igstTotal,
        ),
    )
    val interState = taxContext.interState
    val grandTotal = Money(detail.invoice.grandTotalPaise)
    val totalTax = cgstTotal + sgstTotal + igstTotal

    return InvoiceDocument(
        invoiceNo = detail.invoice.invoiceNo,
        dateLabel = formatInvoiceDate(detail.invoice.invoiceDateIso),
        paymentTermsLabel = detail.paymentTerms.trim().ifEmpty { "Cash / UPI" },
        sellerLines = sellerLines(detail),
        buyerLines = buyerLines(detail),
        lines = detail.lines.mapIndexed { index, line -> documentLine(line, index) },
        totalQuantityLabel = Quantity(detail.lines.sumOf { it.quantityMilli }).formatTrimmed() + " Nos",
        taxableSubtotal = Money(detail.taxableSubtotalPaise),
        taxRows = if (interState) {
            listOf("IGST" to igstTotal)
        } else {
            listOf("CGST" to cgstTotal, "SGST" to sgstTotal)
        },
        roundOff = if (detail.roundOffPaise != 0L) Money(detail.roundOffPaise) else null,
        grandTotal = grandTotal,
        amountInWords = numberToWordsInr(grandTotal),
        interState = interState,
        taxAnalysisRows = storedRateSummary(detail, interState).map { row ->
            TaxAnalysisRow(
                rateLabel = analysisRateLabel(row.rate, interState),
                taxable = row.taxable,
                cgst = row.cgst,
                sgst = row.sgst,
                igst = row.igst,
                totalTax = row.cgst + row.sgst + row.igst,
            )
        },
        taxInWords = numberToWordsInr(totalTax),
        bankLines = bankLines(detail),
        signatureSellerName = detail.sellerName.trim(),
    )
}

/** Removes the last occurrence of [value] from this list, if present. */
private fun MutableList<String>.removeLastOccurrence(value: String) {
    val index = lastIndexOf(value)
    if (index >= 0) removeAt(index)
}

private fun sellerLines(detail: InvoiceDetail): List<DocLine> {
    val lines = mutableListOf<DocLine>()
    val name = detail.sellerName.trim()
    if (name.isNotEmpty()) {
        lines += DocLine(name.uppercase(Locale.ROOT), DocTextStyle.NAME)
    }
    // Address parts are line1/line2/pincode (spec section 7 item 2):
    // sellerAddressLines also carries city/state entries, which print
    // as their own lines below, so drop their last occurrences (those
    // entries follow line1/line2 in repository order) and re-append
    // the pincode last before packing to at most two rows.
    val addressParts = detail.sellerAddressLines.map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
    addressParts.removeLastOccurrence(detail.sellerCity.trim())
    addressParts.removeLastOccurrence(detail.sellerStateName.trim())
    val pincode = detail.sellerPincode.trim()
    if (pincode.isNotEmpty()) {
        addressParts.removeLastOccurrence(pincode)
        addressParts += pincode
    }
    packAddressRows(addressParts).forEach { lines += DocLine(it, DocTextStyle.BODY) }
    val city = detail.sellerCity.trim()
    if (city.isNotEmpty()) {
        lines += DocLine(city.uppercase(Locale.ROOT), DocTextStyle.BODY)
    }
    val gstin = detail.sellerGstin.trim()
    if (gstin.isNotEmpty()) {
        lines += DocLine("GSTIN/UIN: $gstin", DocTextStyle.BODY_BOLD)
    }
    stateLine(detail.sellerStateName, detail.sellerStateCode)?.let {
        lines += DocLine(it, DocTextStyle.BODY)
    }
    val phone = detail.sellerPhone.trim()
    if (phone.isNotEmpty()) {
        lines += DocLine("Contact : $phone", DocTextStyle.BODY)
    }
    val email = detail.sellerEmail.trim()
    if (email.isNotEmpty()) {
        lines += DocLine("E-Mail : $email", DocTextStyle.BODY)
    }
    return lines
}

private fun buyerLines(detail: InvoiceDetail): List<DocLine> {
    val buyer = detail.buyer
    val lines = mutableListOf<DocLine>()
    lines += DocLine("Buyer (Bill to)", DocTextStyle.LABEL)
    val name = buyer.name.trim()
    if (name.isNotEmpty()) {
        lines += DocLine(name, DocTextStyle.NAME)
    }
    val address = buyer.address.trim()
    if (address.isNotEmpty()) {
        lines += DocLine(address, DocTextStyle.BODY)
    }
    stateLine(buyer.stateName, buyer.stateCode)?.let {
        lines += DocLine(it, DocTextStyle.BODY)
    }
    val placeOfSupply = formatPlaceOfSupply(buyer.placeOfSupplyName, buyer.placeOfSupplyCode)
    if (placeOfSupply.isNotEmpty()) {
        lines += DocLine("Place of Supply : $placeOfSupply", DocTextStyle.BODY)
    }
    val phone = buyer.phone.trim()
    if (phone.isNotEmpty()) {
        lines += DocLine("Contact : $phone", DocTextStyle.BODY)
    }
    val gstin = buyer.gstin.trim()
    if (gstin.isNotEmpty()) {
        lines += DocLine("GSTIN/UIN: $gstin", DocTextStyle.BODY_BOLD)
    }
    return lines
}

/** `State Name : X, Code : Y` with blank segments omitted; null when both are blank. */
private fun stateLine(stateName: String, stateCode: String): String? {
    val state = stateName.trim()
    val code = stateCode.trim()
    val segments = listOfNotNull(
        state.ifEmpty { null }?.let { "State Name : $it" },
        code.ifEmpty { null }?.let { "Code : $it" },
    )
    return segments.joinToString(", ").ifEmpty { null }
}

private fun bankLines(detail: InvoiceDetail): List<DocLine> {
    val holder = detail.sellerBankAccountHolder.trim()
    val bankName = detail.sellerBankName.trim()
    val accountNumber = detail.sellerBankAccountNumber.trim()
    val branch = detail.sellerBankBranch.trim()
    val ifsc = detail.sellerBankIfsc.trim()
    if (holder.isEmpty() && bankName.isEmpty() && accountNumber.isEmpty() && branch.isEmpty() && ifsc.isEmpty()) {
        return emptyList()
    }
    val lines = mutableListOf<DocLine>()
    lines += DocLine("Company's Bank Details", DocTextStyle.BODY_BOLD)
    // Web PDF rule: a blank holder falls back to the seller name.
    val holderName = holder.ifEmpty { detail.sellerName.trim() }
    if (holderName.isNotEmpty()) {
        lines += DocLine("A/c Holder's Name: ${holderName.uppercase(Locale.ROOT)}", DocTextStyle.BODY_BOLD)
    }
    if (bankName.isNotEmpty()) {
        lines += DocLine("Bank Name : $bankName", DocTextStyle.BODY)
    }
    if (accountNumber.isNotEmpty()) {
        lines += DocLine("A/c No. : $accountNumber", DocTextStyle.DETAIL_MONO)
    }
    val branchIfsc = listOfNotNull(branch.ifEmpty { null }, ifsc.ifEmpty { null }).joinToString(" / ")
    if (branchIfsc.isNotEmpty()) {
        lines += DocLine("Branch & IFS Code : $branchIfsc", DocTextStyle.BODY)
    }
    return lines
}

private fun documentLine(line: StoredInvoiceLine, index: Int): DocumentLine {
    val unit = line.unit.trim().ifEmpty { "Nos" }
    val taxable = Money(line.taxableAmountPaise)
    return DocumentLine(
        index = index,
        descriptionLines = wrapText(line.description, InvoiceLayout.DESC_MAX_CHARS),
        detailLines = detailLines(line),
        quantityLabel = "${Quantity(line.quantityMilli).formatTrimmed()} $unit",
        rateInclusiveLabel = Money(line.rateInclusivePaise).formatInrPlain(),
        rateTaxableLabel = rateTaxableLabel(line),
        perLabel = unit,
        discountLabel = discountLabel(line.discountBps),
        amountLabel = taxable.formatInrPlain(),
        amountPaise = taxable,
    )
}

private fun detailLines(line: StoredInvoiceLine): List<DocLine> {
    val lines = mutableListOf<DocLine>()
    val serviceNote = line.serviceNote?.trim().orEmpty()
    if (serviceNote.isNotEmpty()) {
        wrapText(serviceNote, InvoiceLayout.DETAIL_MAX_CHARS).forEach {
            lines += DocLine(it, DocTextStyle.DETAIL)
        }
    }
    val modelNo = line.modelNo?.trim().orEmpty()
    if (modelNo.isNotEmpty()) {
        wrapText("Model: $modelNo", InvoiceLayout.DETAIL_MAX_CHARS).forEach {
            lines += DocLine(it, DocTextStyle.DETAIL)
        }
    }
    serialDetailLines(line.serials, InvoiceLayout.SERIAL_MAX_CHARS).forEach {
        lines += DocLine(it, DocTextStyle.DETAIL_MONO)
    }
    val hsnSac = line.hsnSac?.trim().orEmpty()
    if (hsnSac.isNotEmpty()) {
        wrapText("HSN/SAC: $hsnSac", InvoiceLayout.DETAIL_MAX_CHARS).forEach {
            lines += DocLine(it, DocTextStyle.DETAIL)
        }
    }
    return lines
}

/**
 * Greedy word wrap at [maxChars]: words keep their order, a word
 * longer than the line is hard-chunked, and no non-space character
 * is ever dropped.
 */
private fun wrapText(text: String, maxChars: Int): List<String> {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return emptyList()
    val lines = mutableListOf<String>()
    var current = ""
    fun flush() {
        if (current.isNotEmpty()) {
            lines += current
            current = ""
        }
    }
    for (word in trimmed.split(Regex("\\s+"))) {
        if (word.length > maxChars) {
            flush()
            val chunks = word.chunked(maxChars)
            chunks.dropLast(1).forEach { lines += it }
            current = chunks.last()
        } else {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (candidate.length > maxChars) {
                flush()
                current = word
            } else {
                current = candidate
            }
        }
    }
    flush()
    return lines
}

/**
 * Serials wrapped into several detail lines instead of one long
 * string: nothing is truncated, and a single serial longer than the
 * line is hard-chunked onto continuation lines aligned under the
 * first. Port of web `serialDetailLines` (invoice-pdf-core.ts:44-77)
 * with the Android [InvoiceLayout.SERIAL_MAX_CHARS] passed in.
 */
private fun serialDetailLines(serials: List<String>, maxChars: Int): List<String> {
    val prefix = "Serial: "
    val lines = mutableListOf<String>()
    var current = ""
    fun flush() {
        if (current.isNotEmpty()) {
            lines += current
            current = ""
        }
    }
    for (raw in serials) {
        val serial = raw.trim()
        if (serial.isEmpty()) continue
        if (prefix.length + serial.length > maxChars) {
            flush()
            val size = maxOf(1, maxChars - prefix.length)
            serial.chunked(size).forEachIndexed { chunkIndex, chunk ->
                lines += if (chunkIndex == 0) "$prefix$chunk" else "${" ".repeat(prefix.length)}$chunk"
            }
            continue
        }
        val candidate = if (current.isNotEmpty()) "$current, $serial" else "$prefix$serial"
        if (candidate.length > maxChars) {
            flush()
            current = "$prefix$serial"
        } else {
            current = candidate
        }
    }
    flush()
    return lines
}

/** Per-unit taxable rate in paise (HALF_UP); an em dash when the quantity is zero. */
private fun rateTaxableLabel(line: StoredInvoiceLine): String {
    if (line.quantityMilli == 0L) return "\u2014"
    val perUnitPaise = BigDecimal.valueOf(line.taxableAmountPaise)
        .multiply(BigDecimal(1000))
        .divide(BigDecimal.valueOf(line.quantityMilli), 0, RoundingMode.HALF_UP)
        .longValueExact()
    return Money(perUnitPaise).formatInrPlain()
}

/** Trimmed `bps/100` percent (1250 bps -> `12.5%`); an em dash at zero discount. */
private fun discountLabel(discountBps: Int): String {
    if (discountBps == 0) return "\u2014"
    val percent = BigDecimal.valueOf(discountBps.toLong()).movePointLeft(2).stripTrailingZeros().toPlainString()
    return "$percent%"
}

/** Inter: `{rate}%`; intra: trimmed halved `{rate/2}%`; legacy null rate: an em dash. */
private fun analysisRateLabel(rate: Int?, interState: Boolean): String {
    if (rate == null) return "\u2014"
    if (interState) return "$rate%"
    val half = BigDecimal.valueOf(rate.toLong()).divide(BigDecimal(2)).stripTrailingZeros().toPlainString()
    return "$half%"
}

/**
 * Grand-total amount label shared by both renderers (spec Dv12):
 * rupee sign + Indian-grouped plain amount, rendered at 10pt mono
 * with `.00` dropped when [grandTotal] is whole rupees, so a
 * 13-glyph whole-rupee crore label ("₹ 1,00,00,000") fits the
 * 78.28pt Amount column on one line at 10pt mono; labels at or
 * above ₹10 crore wrap gracefully inside the row via the
 * renderers' never-discard laid-out height rule. `.00` is kept
 * otherwise.
 */
fun formatGrandTotalLabel(grandTotal: Money): String {
    val plain = grandTotal.formatInrPlain()
    val trimmed = if (grandTotal.paise % 100L == 0L) plain.removeSuffix(".00") else plain
    return "\u20B9 $trimmed"
}