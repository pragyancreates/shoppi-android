package com.shoppi.app.documents

import com.shoppi.feature.receipts.document.ReceiptAllocationRow
import com.shoppi.feature.receipts.document.ReceiptDocument

internal class ReceiptFixtures {
    /** Task 9 `baselineDocument` shape, parameterized only by the
     * allocation rows and their matching amount in words. */
    fun document(
        allocations: List<ReceiptAllocationRow>,
        amountInWords: String,
    ) = ReceiptDocument(
        companyName = "Test Store",
        companyAddressRows = listOf("1 Main St"),
        companyGstin = "18ABCDE1234F1Z5",
        companyPhone = null,
        companyEmail = null,
        customerName = "Asha Traders",
        customerPhone = "9800000001",
        receiptNo = "RCPT/20261213/001",
        dateLabel = "13-Dec-26",
        amountPaise = allocations.sumOf { it.amountPaise },
        amountInWords = amountInWords,
        paymentMode = "Cash",
        note = null,
        allocations = allocations,
        appliedTotalPaise = allocations.sumOf { it.amountPaise },
    )

    /**
     * Minimal single-page fixture: the Task 9 two-row shape
     * (Opening balance + one invoice, Rs500 each = Rs1,000). The
     * device fixture's hardcoded three-hundred-forty words belong
     * to the 34-row fixture below, so this baseline carries the
     * words matching its own amount.
     */
    fun minimalDocument() = document(
        allocations = listOf(
            ReceiptAllocationRow("Opening balance", 50_000L),
            ReceiptAllocationRow("INV/2026/001", 50_000L),
        ),
        amountInWords = "INR One Thousand Only",
    )

    /**
     * Rich fixture: the Task 9 34-allocation multi-page shape
     * (34 x Rs10 = Rs340; 20 rows page 1, 14 + signature page 2).
     */
    fun richDocument() = document(
        allocations = (1..34).map {
            ReceiptAllocationRow("INV/2026/${it.toString().padStart(3, '0')}", 1_000L)
        },
        amountInWords = "INR Three Hundred Forty Only",
    )
}
