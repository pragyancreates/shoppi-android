package com.shoppi.feature.receipts.document

import com.shoppi.data.receipt.ReceiptDetail
import com.shoppi.feature.receipts.list.formatReceiptDate
import com.shoppi.model.Money
import com.shoppi.model.document.packAddressRows
import com.shoppi.model.gst.numberToWordsInr
import com.shoppi.model.receipt.DebtKind

/** One allocation-table row, fully labelled by the builder (spec section 9). */
data class ReceiptAllocationRow(val label: String, val amountPaise: Long)

/**
 * The whole printable receipt (spec section 9), built once from the
 * stored [ReceiptDetail] snapshot plus the company settings read, so
 * the Compose preview and the PDF renderer (Task 9) draw identical
 * content. [companyAddressRows] are already packed to at most two rows
 * by the builder; [dateLabel] is the house `d-Mon-yy` display form.
 */
data class ReceiptDocument(
    val companyName: String,
    val companyAddressRows: List<String>,
    val companyGstin: String?,
    val companyPhone: String?,
    val companyEmail: String?,
    val customerName: String,
    val customerPhone: String?,
    val receiptNo: String,
    val dateLabel: String,
    val amountPaise: Long,
    val amountInWords: String,
    val paymentMode: String?,
    val note: String?,
    val allocations: List<ReceiptAllocationRow>,
    val appliedTotalPaise: Long,
)

/** Trimmed-or-null (web `cleanText` in receipt-model.ts). */
private fun String?.cleaned(): String? = this?.trim()?.ifEmpty { null }

/**
 * Builds the printable [ReceiptDocument]. Port of web
 * `src/lib/receipt-model.ts:buildReceiptDocument` (app path only; the
 * imported/reference-copy variant is M26, spec section 9): allocations
 * keep positive rows only, labelled `Opening balance` for opening rows
 * and the snapshot invoice number (web fallback `Invoice`) otherwise;
 * [appliedTotalPaise] sums the kept rows. Company address lines are
 * trimmed, blanks dropped, then packed with the shared `:core:model`
 * [packAddressRows]; amount words come from [numberToWordsInr] on the
 * paise amount, exactly the M12 invoice words call.
 */
object ReceiptDocumentBuilder {
    fun build(
        detail: ReceiptDetail,
        companyName: String,
        companyAddressLines: List<String>,
        companyGstin: String?,
        companyPhone: String?,
        companyEmail: String?,
    ): ReceiptDocument {
        val allocations = detail.allocations.flatMap { allocation ->
            if (allocation.amountPaise <= 0L) {
                emptyList()
            } else {
                val label = if (allocation.kind == DebtKind.OPENING) {
                    "Opening balance"
                } else {
                    allocation.invoiceNo?.trim()?.ifEmpty { null } ?: "Invoice"
                }
                listOf(ReceiptAllocationRow(label, allocation.amountPaise))
            }
        }
        return ReceiptDocument(
            companyName = companyName.trim(),
            companyAddressRows = packAddressRows(
                companyAddressLines.map { it.trim() }.filter { it.isNotEmpty() },
            ),
            companyGstin = companyGstin.cleaned(),
            companyPhone = companyPhone.cleaned(),
            companyEmail = companyEmail.cleaned(),
            customerName = detail.partyName.trim(),
            customerPhone = detail.partyPhone.cleaned(),
            receiptNo = detail.receiptNo,
            dateLabel = formatReceiptDate(detail.receiptDateIso),
            amountPaise = detail.amountPaise,
            amountInWords = numberToWordsInr(Money(detail.amountPaise)),
            paymentMode = detail.paymentMode.cleaned(),
            note = detail.note.cleaned(),
            allocations = allocations,
            appliedTotalPaise = allocations.sumOf { it.amountPaise },
        )
    }
}
