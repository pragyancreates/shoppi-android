package com.shoppi.app.documents

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.ledger.StatementAllocationSource
import com.shoppi.data.ledger.StatementData
import com.shoppi.data.ledger.StatementInvoiceSource
import com.shoppi.data.ledger.StatementReceiptSource
import com.shoppi.feature.ledgers.document.StatementCompanyHeader
import com.shoppi.feature.ledgers.document.StatementDocument
import com.shoppi.feature.ledgers.document.buildStatement
import com.shoppi.model.receipt.DebtKind

internal class StatementFixtures {
    fun companyHeader() = StatementCompanyHeader(
        name = "Test Store",
        addressLines = listOf("1 Main St", "Second Line", "Third Line"),
        gstin = "19ABCDE1234F1Z5",
        phone = "03340000000",
        email = "store@example.com",
    )

    fun statementData(
        openingDuePaise: Long = 0L,
        openingDateIso: String? = null,
        openingNote: String? = null,
        totalDebtPaise: Long = 0L,
        invoices: List<StatementInvoiceSource> = emptyList(),
        receipts: List<StatementReceiptSource> = emptyList(),
    ) = StatementData(
        partyId = "cust-1",
        name = "Asha Traders",
        phone = "9800000001",
        email = "asha@example.com",
        address = "12 MG Road\nNear Park",
        city = "Guwahati",
        state = "Assam",
        stateCode = "18",
        gstin = "18ABCDE1234F1Z5",
        openingDuePaise = openingDuePaise,
        openingDateIso = openingDateIso,
        openingNote = openingNote,
        totalDebtPaise = totalDebtPaise,
        invoices = invoices,
        receipts = receipts,
    )

    fun invoiceSource(
        id: String,
        invoiceNo: String,
        dateIso: String,
        grandTotalPaise: Long,
        paidPaise: Long,
    ) = StatementInvoiceSource(
        id = id,
        invoiceNo = invoiceNo,
        dateIso = dateIso,
        grandTotalPaise = grandTotalPaise,
        paidPaise = paidPaise,
    )

    fun receiptSource(
        id: String,
        receiptNo: String,
        dateIso: String,
        paymentMode: String,
        allocations: List<StatementAllocationSource>,
    ) = StatementReceiptSource(
        id = id,
        receiptNo = receiptNo,
        dateIso = dateIso,
        paymentMode = paymentMode,
        allocations = allocations,
    )

    fun openingAlloc(amountPaise: Long) =
        StatementAllocationSource(DebtKind.OPENING, null, null, amountPaise)

    fun invoiceAlloc(invoiceId: String?, invoiceNo: String?, amountPaise: Long) =
        StatementAllocationSource(DebtKind.INVOICE, invoiceId, invoiceNo, amountPaise)

    /**
     * Minimal single-page fixture: opening-only statement (Rs
     * 1,250.00 due, no invoices, no payments) — the builder-test
     * `openingOnly` shape minus its informational payment, so the
     * invoices table and the payments section are both absent and
     * only the opening strip + totals/words render.
     */
    fun minimalDocument(): StatementDocument {
        val document = buildStatement(
            data = statementData(
                openingDuePaise = 125_000L,
                openingDateIso = "2026-01-01",
                openingNote = "Brought forward",
                totalDebtPaise = 125_000L,
            ),
            company = companyHeader(),
            asOfIso = AS_OF_ISO,
        )
        assertThat(document.opening).isNotNull()
        assertThat(document.invoices).isEmpty()
        assertThat(document.payments).isEmpty()
        assertThat(document.adjustmentPaise).isEqualTo(0L)
        return document
    }

    /**
     * Rich three-page fixture: opening Rs 600.00 + 60 open invoices
     * (59 at Rs 900.00 due; one at Rs 1,000.00 due carrying the
     * 64-char [LONG_INVOICE_NO], which the plan budgets as a
     * 3-line wrap-counted row) + 6 informational receipts (the
     * first applied to the opening balance and the long-number
     * invoice, so its applied-to cell wraps too). Itemized dues
     * sum to the authoritative total (5,470,000 paise), so the
     * adjustment row stays hidden; under the current plan
     * (per-block rounding allowance + 40.7pt stacked-footer
     * reserve) this volume paginates to 3 pages — payments start
     * on page 2 and continue on page 3 under a repeated header,
     * with the whole totals block on the final page; the
     * expectedPages assert in capture() pins that count.
     */
    fun richDocument(): StatementDocument {
        val normalInvoices = (1..59).map { i ->
            invoiceSource(
                id = "inv-$i",
                invoiceNo = "INV/2026/${i.toString().padStart(3, '0')}",
                dateIso = "2026-12-01",
                grandTotalPaise = 100_000L,
                paidPaise = 10_000L,
            )
        }
        val longInvoice = invoiceSource(
            id = "inv-long",
            invoiceNo = LONG_INVOICE_NO,
            dateIso = "2026-12-01",
            grandTotalPaise = 150_000L,
            paidPaise = 50_000L,
        )
        val receipts = listOf(
            receiptSource(
                id = "rcpt-1",
                receiptNo = "RCPT/2026/001",
                dateIso = "2026-12-05",
                paymentMode = "UPI",
                allocations = listOf(
                    openingAlloc(10_000L),
                    invoiceAlloc("inv-long", LONG_INVOICE_NO, 5_000L),
                    invoiceAlloc("inv-1", "INV/2026/001", 2_500L),
                ),
            ),
            receiptSource(
                id = "rcpt-2",
                receiptNo = "RCPT/2026/002",
                dateIso = "2026-12-06",
                paymentMode = "Cash",
                allocations = listOf(invoiceAlloc("inv-2", "INV/2026/002", 5_000L)),
            ),
            receiptSource(
                id = "rcpt-3",
                receiptNo = "RCPT/2026/003",
                dateIso = "2026-12-07",
                paymentMode = "Bank Transfer",
                allocations = listOf(invoiceAlloc("inv-3", "INV/2026/003", 5_000L)),
            ),
            receiptSource(
                id = "rcpt-4",
                receiptNo = "RCPT/2026/004",
                dateIso = "2026-12-08",
                paymentMode = "UPI",
                allocations = listOf(invoiceAlloc("inv-4", "INV/2026/004", 5_000L)),
            ),
            receiptSource(
                id = "rcpt-5",
                receiptNo = "RCPT/2026/005",
                dateIso = "2026-12-09",
                paymentMode = "Cash",
                allocations = listOf(invoiceAlloc("inv-5", "INV/2026/005", 5_000L)),
            ),
            receiptSource(
                id = "rcpt-6",
                receiptNo = "RCPT/2026/006",
                dateIso = "2026-12-10",
                paymentMode = "UPI",
                allocations = listOf(invoiceAlloc("inv-6", "INV/2026/006", 5_000L)),
            ),
        )
        val document = buildStatement(
            data = statementData(
                openingDuePaise = 60_000L,
                openingDateIso = "2026-04-01",
                openingNote = "Opening from notebook",
                // 60_000 opening + 100_000 long due + 59 x 90_000.
                totalDebtPaise = 5_470_000L,
                invoices = normalInvoices + longInvoice,
                receipts = receipts,
            ),
            company = companyHeader(),
            asOfIso = AS_OF_ISO,
        )
        assertThat(LONG_INVOICE_NO).hasLength(64)
        assertThat(document.opening).isNotNull()
        assertThat(document.invoices).hasSize(60)
        assertThat(document.invoices.map { it.invoiceNo }).contains(LONG_INVOICE_NO)
        assertThat(document.payments).hasSize(6)
        assertThat(document.adjustmentPaise).isEqualTo(0L)
        return document
    }

    private companion object {
        const val AS_OF_ISO = "2026-12-13"

        /** Single-token 64-char invoice number (9 + 52 + 3): at the
         * 150pt invoice-no column cap (31 chars) it hard-chunks to
         * 3 lines in both the plan budget and the sheet layout. */
        val LONG_INVOICE_NO: String = "INV/2026/" + "0".repeat(52) + "001"
    }
}
