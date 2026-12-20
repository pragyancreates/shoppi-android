package com.shoppi.feature.receipts.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.receipt.ReceiptDetail
import com.shoppi.data.receipt.ReceiptDetailAllocation
import com.shoppi.model.receipt.DebtKind
import org.junit.Test

/**
 * ReceiptDocumentBuilder pins (M13 Task 8, spec section 9): port of web
 * `src/lib/receipt-model.ts:buildReceiptDocument` app path — positive-only
 * allocations with `Opening balance` / invoice-no labels, trimmed-or-null
 * mode/note (and company contact fields), address rows packed via the
 * shared `:core:model` `packAddressRows`, and words via `numberToWordsInr`
 * on the paise amount (M12 invoice words precedent).
 */
class ReceiptDocumentBuilderTest {

    private fun detail(
        amountPaise: Long = 12_345_678L,
        paymentMode: String = " UPI ",
        note: String? = " Paid with thanks ",
        partyPhone: String? = " 9800000001 ",
        allocations: List<ReceiptDetailAllocation> = listOf(
            ReceiptDetailAllocation(DebtKind.OPENING, null, null, 5_345_678L),
            ReceiptDetailAllocation(DebtKind.INVOICE, "inv-1", "INV/2026/001", 7_000_000L),
        ),
    ) = ReceiptDetail(
        id = "rcpt-1",
        receiptNo = "RCPT/20261213/001",
        receiptDateIso = "2026-12-13",
        partyId = "cust-1",
        partyName = " Asha Traders ",
        partyPhone = partyPhone,
        amountPaise = amountPaise,
        paymentMode = paymentMode,
        note = note,
        allocations = allocations,
    )

    private fun build(
        detail: ReceiptDetail = detail(),
        companyName: String = " Test Store ",
        companyAddressLines: List<String> = listOf("1 Main St", "Park Street", "Kolkata", "700001"),
        companyGstin: String? = " 19ABCDE1234F1Z5 ",
        companyPhone: String? = " 03340000000 ",
        companyEmail: String? = " store@example.com ",
    ) = ReceiptDocumentBuilder.build(
        detail = detail,
        companyName = companyName,
        companyAddressLines = companyAddressLines,
        companyGstin = companyGstin,
        companyPhone = companyPhone,
        companyEmail = companyEmail,
    )

    @Test fun labelsAppliedTotalAndSnapshotFields() {
        val doc = build()
        assertThat(doc.companyName).isEqualTo("Test Store")
        // packAddressRows: >2 lines join all but last, preserving the last.
        assertThat(doc.companyAddressRows)
            .containsExactly("1 Main St, Park Street, Kolkata", "700001").inOrder()
        assertThat(doc.companyGstin).isEqualTo("19ABCDE1234F1Z5")
        assertThat(doc.companyPhone).isEqualTo("03340000000")
        assertThat(doc.companyEmail).isEqualTo("store@example.com")
        assertThat(doc.customerName).isEqualTo("Asha Traders")
        assertThat(doc.customerPhone).isEqualTo("9800000001")
        assertThat(doc.receiptNo).isEqualTo("RCPT/20261213/001")
        // d-MMM-yy house display (formatReceiptDate, receipts list precedent).
        assertThat(doc.dateLabel).isEqualTo("13-Dec-26")
        assertThat(doc.amountPaise).isEqualTo(12_345_678L)
        assertThat(doc.amountInWords).isEqualTo(
            "INR One Lakh Twenty Three Thousand Four Hundred Fifty Six and Seventy Eight Paise Only",
        )
        assertThat(doc.paymentMode).isEqualTo("UPI")
        assertThat(doc.note).isEqualTo("Paid with thanks")
        assertThat(doc.allocations).containsExactly(
            ReceiptAllocationRow("Opening balance", 5_345_678L),
            ReceiptAllocationRow("INV/2026/001", 7_000_000L),
        ).inOrder()
        assertThat(doc.appliedTotalPaise).isEqualTo(12_345_678L)
    }

    @Test fun nonPositiveAllocationsSkippedAndInvoiceFallbackLabel() {
        // Web buildReceiptDocument: value <= 0 rows dropped; a non-opening
        // row without an invoice_no labels as plain "Invoice".
        val doc = build(
            detail = detail(
                allocations = listOf(
                    ReceiptDetailAllocation(DebtKind.INVOICE, "inv-0", "INV/2026/000", 0L),
                    ReceiptDetailAllocation(DebtKind.OPENING, null, null, -500L),
                    ReceiptDetailAllocation(DebtKind.INVOICE, "inv-2", null, 1_000L),
                    ReceiptDetailAllocation(DebtKind.INVOICE, "inv-3", "  ", 2_000L),
                ),
            ),
        )
        assertThat(doc.allocations).containsExactly(
            ReceiptAllocationRow("Invoice", 1_000L),
            ReceiptAllocationRow("Invoice", 2_000L),
        ).inOrder()
        assertThat(doc.appliedTotalPaise).isEqualTo(3_000L)
    }

    @Test fun blankModeNoteAndContactFieldsBecomeNull() {
        val doc = build(
            detail = detail(paymentMode = "   ", note = "  ", partyPhone = "   "),
            companyGstin = "  ",
            companyPhone = null,
            companyEmail = "",
        )
        assertThat(doc.paymentMode).isNull()
        assertThat(doc.note).isNull()
        assertThat(doc.customerPhone).isNull()
        assertThat(doc.companyGstin).isNull()
        assertThat(doc.companyPhone).isNull()
        assertThat(doc.companyEmail).isNull()
    }

    @Test fun blankAddressLinesDroppedBeforePacking() {
        val doc = build(
            companyAddressLines = listOf(" 1 Main St ", "", "  ", "Park Street", "700001"),
        )
        assertThat(doc.companyAddressRows)
            .containsExactly("1 Main St, Park Street", "700001").inOrder()
    }

    @Test fun wordsForMaxFixtureAmount() {
        // Largest builder fixture: Rs.99,99,999.99 (999999999 paise).
        val doc = build(detail = detail(amountPaise = 999_999_999L))
        assertThat(doc.amountInWords).isEqualTo(
            "INR Ninety Nine Lakh Ninety Nine Thousand Nine Hundred Ninety Nine and Ninety Nine Paise Only",
        )
    }
}
