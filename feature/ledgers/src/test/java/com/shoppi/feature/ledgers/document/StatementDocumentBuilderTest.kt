package com.shoppi.feature.ledgers.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.ledger.StatementAllocationSource
import com.shoppi.data.ledger.StatementData
import com.shoppi.data.ledger.StatementInvoiceSource
import com.shoppi.data.ledger.StatementReceiptSource
import com.shoppi.model.Money
import com.shoppi.model.gst.numberToWordsInr
import com.shoppi.model.receipt.DebtKind
import org.junit.Test

/**
 * Statement builder pins (M14 Task 6, spec Dv5/Dv9): rule-for-rule port of
 * web `src/lib/statement-model.ts:110-194` (`buildCustomerStatement`) in
 * exact paise — web float epsilons (MONEY_EPSILON 0.005, ADJUSTMENT_EPSILON
 * 0.01 rupees) become paise rules (inclusion > 0, adjustment zeroed unless
 * |adj| > 1). All expectations hand-computed in paise (₹1 = 100 paise).
 * Customer/company blocks mirror web `document-types.ts`
 * (`partyToDocumentCustomer` / `companyToDocumentHeader`, lines 43-69) as
 * rendered by `CustomerStatementDocument.tsx:32-52` and
 * `ThermalStatementDocument.tsx:21-23,47-53`.
 */
class StatementDocumentBuilderTest {

    private fun companyHeader(
        name: String = " Test Store ",
        addressLines: List<String> = listOf(" 1 Main St ", "", "Second Line", "Third Line"),
        gstin: String? = " 19ABCDE1234F1Z5 ",
        phone: String? = " 03340000000 ",
        email: String? = " store@example.com ",
    ) = StatementCompanyHeader(
        name = name,
        addressLines = addressLines,
        gstin = gstin,
        phone = phone,
        email = email,
    )

    private fun statementData(
        name: String = " Asha Traders ",
        phone: String? = " 9800000001 ",
        address: String? = "12 MG Road\nNear Park",
        city: String? = "Guwahati",
        state: String? = "Assam",
        stateCode: String? = "18",
        gstin: String? = " 18ABCDE1234F1Z5 ",
        openingDuePaise: Long = 0L,
        openingDateIso: String? = null,
        openingNote: String? = null,
        totalDebtPaise: Long = 0L,
        invoices: List<StatementInvoiceSource> = emptyList(),
        receipts: List<StatementReceiptSource> = emptyList(),
    ) = StatementData(
        partyId = "cust-1",
        name = name,
        phone = phone,
        email = "asha@example.com",
        address = address,
        city = city,
        state = state,
        stateCode = stateCode,
        gstin = gstin,
        openingDuePaise = openingDuePaise,
        openingDateIso = openingDateIso,
        openingNote = openingNote,
        totalDebtPaise = totalDebtPaise,
        invoices = invoices,
        receipts = receipts,
    )

    private fun invoice(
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

    private fun receipt(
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

    private fun openingAlloc(amountPaise: Long) =
        StatementAllocationSource(DebtKind.OPENING, null, null, amountPaise)

    private fun invoiceAlloc(invoiceId: String?, invoiceNo: String?, amountPaise: Long) =
        StatementAllocationSource(DebtKind.INVOICE, invoiceId, invoiceNo, amountPaise)

    @Test fun openingOnly() {
        // Opening due Rs.1,250.00 = 125_000 paise; receipt opening alloc
        // Rs.250.00 = 25_000 paise. totalDue is the authoritative input.
        val doc = buildStatement(
            data = statementData(
                openingDuePaise = 125_000L,
                openingDateIso = "2026-01-01",
                openingNote = "Brought forward",
                totalDebtPaise = 125_000L,
                receipts = listOf(
                    receipt(
                        id = "r1",
                        receiptNo = "RCPT/1",
                        dateIso = "2026-02-01",
                        paymentMode = "UPI",
                        allocations = listOf(openingAlloc(25_000L)),
                    ),
                ),
            ),
            company = companyHeader(),
            asOfIso = "2026-12-13",
        )

        assertThat(doc.asOfIso).isEqualTo("2026-12-13")
        // Company header: trimmed/cleaned, address packed via packAddressRows
        // (3 non-blank lines -> join all but last, preserve last).
        assertThat(doc.company).isEqualTo(
            StatementCompanyHeader(
                name = "Test Store",
                addressLines = listOf("1 Main St, Second Line", "Third Line"),
                gstin = "19ABCDE1234F1Z5",
                phone = "03340000000",
                email = "store@example.com",
            ),
        )
        // Customer block (web partyToDocumentCustomer + statement rendering):
        // address lines from formatAddressLines(address, city, state) —
        // split on newlines, cleaned, deduped, NOT packed (web joins the
        // lines uncapped) -> ["12 MG Road", "Near Park", "Guwahati",
        // "Assam"]; stateLine follows the web renderers: state + " (code)"
        // when both present.
        assertThat(doc.customer).isEqualTo(
            StatementCustomerBlock(
                name = "Asha Traders",
                addressLines = listOf("12 MG Road", "Near Park", "Guwahati", "Assam"),
                phone = "9800000001",
                gstin = "18ABCDE1234F1Z5",
                stateLine = "Assam (18)",
            ),
        )
        assertThat(doc.opening).isEqualTo(
            StatementOpeningRow(
                dateIso = "2026-01-01",
                note = "Brought forward",
                amountPaise = 125_000L,
            ),
        )
        assertThat(doc.invoices).isEmpty()
        assertThat(doc.payments).containsExactly(
            StatementPaymentRow(
                id = "r1",
                receiptNo = "RCPT/1",
                dateIso = "2026-02-01",
                mode = "UPI",
                appliedTo = listOf("Opening balance"),
                amountPaise = 25_000L,
            ),
        ).inOrder()
        assertThat(doc.adjustmentPaise).isEqualTo(0L)
        assertThat(doc.totalDuePaise).isEqualTo(125_000L)
        assertThat(doc.hasOutstanding).isTrue()
        assertThat(doc.amountInWords)
            .isEqualTo("INR One Thousand Two Hundred Fifty Only")
    }

    @Test fun mixedOpeningInvoicesAndPayments() {
        // Opening due Rs.300.00 = 30_000. INV-A grand 50_000 paid 10_000
        // (due 40_000); INV-B grand 40_000 paid 0 (due 40_000); INV-C grand
        // 30_000 paid 30_000 (due 0, excluded). Itemized = 30_000 + 40_000 +
        // 40_000 = 110_000 = totalDebtPaise, so adjustment is 0.
        // receipt1: opening 30_000 + INV-A 10_000 = 40_000, labels in
        // allocation order. receipt2 allocates only to fully-paid INV-C:
        // the payment vanishes (deliberate web behaviour, statement-model
        // lines 148-159). receipt3: INV-B 15_000 included.
        val doc = buildStatement(
            data = statementData(
                openingDuePaise = 30_000L,
                openingDateIso = "2026-01-01",
                openingNote = "Brought forward",
                totalDebtPaise = 110_000L,
                invoices = listOf(
                    // Input deliberately unsorted (date order C, B, A).
                    invoice("inv-c", "INV/C", "2026-03-01", 30_000L, 30_000L),
                    invoice("inv-b", "INV/B", "2026-02-10", 40_000L, 0L),
                    invoice("inv-a", "INV/A", "2026-01-15", 50_000L, 10_000L),
                ),
                receipts = listOf(
                    // Input deliberately unsorted (date order r2, r3, r1).
                    receipt(
                        id = "r2",
                        receiptNo = "RCPT/2",
                        dateIso = "2026-02-03",
                        paymentMode = "Cash",
                        allocations = listOf(invoiceAlloc("inv-c", "INV/C", 30_000L)),
                    ),
                    receipt(
                        id = "r3",
                        receiptNo = "RCPT/3",
                        dateIso = "2026-02-04",
                        paymentMode = "UPI",
                        allocations = listOf(invoiceAlloc("inv-b", "INV/B", 15_000L)),
                    ),
                    receipt(
                        id = "r1",
                        receiptNo = "RCPT/1",
                        dateIso = "2026-02-01",
                        paymentMode = " Bank Transfer ",
                        allocations = listOf(
                            openingAlloc(30_000L),
                            invoiceAlloc("inv-a", "INV/A", 10_000L),
                        ),
                    ),
                ),
            ),
            company = companyHeader(),
            asOfIso = "2026-12-13",
        )

        assertThat(doc.opening).isEqualTo(
            StatementOpeningRow("2026-01-01", "Brought forward", 30_000L),
        )
        // Invoice rows sorted (dateIso, invoiceNo, id); INV-C excluded.
        assertThat(doc.invoices).containsExactly(
            StatementInvoiceRow("inv-a", "INV/A", "2026-01-15", 50_000L, 10_000L, 40_000L),
            StatementInvoiceRow("inv-b", "INV/B", "2026-02-10", 40_000L, 0L, 40_000L),
        ).inOrder()
        // Payments sorted (dateIso, receiptNo, id); r2 vanished with INV-C.
        assertThat(doc.payments).containsExactly(
            StatementPaymentRow(
                id = "r1",
                receiptNo = "RCPT/1",
                dateIso = "2026-02-01",
                mode = "Bank Transfer",
                appliedTo = listOf("Opening balance", "INV/A"),
                amountPaise = 40_000L,
            ),
            StatementPaymentRow(
                id = "r3",
                receiptNo = "RCPT/3",
                dateIso = "2026-02-04",
                mode = "UPI",
                appliedTo = listOf("INV/B"),
                amountPaise = 15_000L,
            ),
        ).inOrder()
        assertThat(doc.totalDuePaise).isEqualTo(110_000L)
        assertThat(doc.adjustmentPaise).isEqualTo(0L)
        assertThat(doc.hasOutstanding).isTrue()
        assertThat(doc.amountInWords)
            .isEqualTo("INR One Thousand One Hundred Only")
    }

    @Test fun adjustmentSyntheticDrift() {
        // Itemized is fixed at the opening due Rs.300.00 = 30_000 paise
        // (no invoices). totalDebtPaise is authoritative and never
        // re-summed; adjustment = totalDue - itemized, zeroed unless
        // |adjustment| > 1 paise (Dv5).
        fun docFor(totalDebtPaise: Long) = buildStatement(
            data = statementData(
                openingDuePaise = 30_000L,
                totalDebtPaise = totalDebtPaise,
            ),
            company = companyHeader(),
            asOfIso = "2026-12-13",
        )

        // +Rs.5.00 drift -> +500 shown.
        assertThat(docFor(30_500L).adjustmentPaise).isEqualTo(500L)
        assertThat(docFor(30_500L).totalDuePaise).isEqualTo(30_500L)
        // +2 paise -> shown (boundary: |adj| > 1).
        assertThat(docFor(30_002L).adjustmentPaise).isEqualTo(2L)
        // +1 paise -> zeroed, but totalDuePaise passes through unchanged.
        assertThat(docFor(30_001L).adjustmentPaise).isEqualTo(0L)
        assertThat(docFor(30_001L).totalDuePaise).isEqualTo(30_001L)
        // -1 paise -> zeroed.
        assertThat(docFor(29_999L).adjustmentPaise).isEqualTo(0L)
        assertThat(docFor(29_999L).totalDuePaise).isEqualTo(29_999L)
        // -Rs.5.00 drift -> -500 shown.
        assertThat(docFor(29_500L).adjustmentPaise).isEqualTo(-500L)
        assertThat(docFor(29_500L).totalDuePaise).isEqualTo(29_500L)
    }

    @Test fun zeroDebt() {
        // Shipped helper zero pin, verified against web
        // number-to-words.ts line 5 (amount === 0 -> "INR Zero Only") and
        // core AmountInWordsTest: Money(0) -> "INR Zero Only".
        assertThat(numberToWordsInr(Money(0L))).isEqualTo("INR Zero Only")

        // Fully-paid invoice and payments allocated to closed items (an
        // opening allocation with no opening row, an invoice allocation to
        // the fully-paid invoice) all vanish: statement is empty.
        val doc = buildStatement(
            data = statementData(
                state = "  ",
                totalDebtPaise = 0L,
                invoices = listOf(
                    invoice("inv-c", "INV/C", "2026-01-01", 10_000L, 10_000L),
                ),
                receipts = listOf(
                    receipt(
                        id = "r1",
                        receiptNo = "RCPT/1",
                        dateIso = "2026-02-01",
                        paymentMode = "UPI",
                        allocations = listOf(
                            openingAlloc(5_000L),
                            invoiceAlloc("inv-c", "INV/C", 10_000L),
                        ),
                    ),
                ),
            ),
            company = companyHeader(),
            asOfIso = "2026-12-13",
        )

        assertThat(doc.hasOutstanding).isFalse()
        assertThat(doc.amountInWords).isEqualTo("INR Zero Only")
        assertThat(doc.opening).isNull()
        assertThat(doc.invoices).isEmpty()
        assertThat(doc.payments).isEmpty()
        assertThat(doc.totalDuePaise).isEqualTo(0L)
        assertThat(doc.adjustmentPaise).isEqualTo(0L)
        // Blank state -> no stateLine even though stateCode "18" is present
        // (web renderers key the state segment on the state name alone);
        // the blank state also cleans to nothing in formatAddressLines.
        assertThat(doc.customer.stateLine).isNull()
        assertThat(doc.customer.addressLines)
            .containsExactly("12 MG Road", "Near Park", "Guwahati").inOrder()
    }

    @Test fun sortPins() {
        // Same-date invoices -> invoiceNo asc, then id asc:
        // INV/A(inv-3) < INV/B(inv-1) < INV/B(inv-2). Dues 30_000 + 20_000 +
        // 10_000 = 60_000 itemized = totalDebtPaise (adjustment 0).
        // Same-date payments -> receiptNo asc, then id asc:
        // RCPT/A(r-3) < RCPT/B(r-1) < RCPT/B(r-2).
        val doc = buildStatement(
            data = statementData(
                totalDebtPaise = 60_000L,
                invoices = listOf(
                    invoice("inv-2", "INV/B", "2026-01-01", 10_000L, 0L),
                    invoice("inv-1", "INV/B", "2026-01-01", 20_000L, 0L),
                    invoice("inv-3", "INV/A", "2026-01-01", 30_000L, 0L),
                ),
                receipts = listOf(
                    receipt(
                        id = "r-2",
                        receiptNo = "RCPT/B",
                        dateIso = "2026-02-01",
                        paymentMode = "UPI",
                        allocations = listOf(invoiceAlloc("inv-3", "INV/A", 1_000L)),
                    ),
                    receipt(
                        id = "r-1",
                        receiptNo = "RCPT/B",
                        dateIso = "2026-02-01",
                        paymentMode = "UPI",
                        allocations = listOf(invoiceAlloc("inv-3", "INV/A", 2_000L)),
                    ),
                    receipt(
                        id = "r-3",
                        receiptNo = "RCPT/A",
                        dateIso = "2026-02-01",
                        paymentMode = "UPI",
                        allocations = listOf(invoiceAlloc("inv-3", "INV/A", 3_000L)),
                    ),
                ),
            ),
            company = companyHeader(),
            asOfIso = "2026-12-13",
        )

        assertThat(doc.invoices.map { it.id })
            .containsExactly("inv-3", "inv-1", "inv-2").inOrder()
        assertThat(doc.payments.map { it.id })
            .containsExactly("r-3", "r-1", "r-2").inOrder()
        assertThat(doc.adjustmentPaise).isEqualTo(0L)
    }

    @Test fun fallbackMatchUnmatchedDroppedAndBlankMode() {
        // INV-A due 40_000 (grand 50_000 paid 10_000) is the only open row;
        // totalDebtPaise 40_000 == itemized.
        // r1: allocation with unknown invoiceId falls back to invoiceNo
        // (5_000 kept under "INV/A"); allocations matching nothing (unknown
        // number 7_000, both keys null 3_000) are dropped. Blank payment
        // mode -> null. r2 allocates only to a ghost invoice -> the whole
        // receipt is excluded.
        val doc = buildStatement(
            data = statementData(
                totalDebtPaise = 40_000L,
                invoices = listOf(
                    invoice("inv-a", "INV/A", "2026-01-01", 50_000L, 10_000L),
                ),
                receipts = listOf(
                    receipt(
                        id = "r1",
                        receiptNo = "RCPT/1",
                        dateIso = "2026-02-01",
                        paymentMode = "   ",
                        allocations = listOf(
                            invoiceAlloc("unknown-id", "INV/A", 5_000L),
                            invoiceAlloc("nope", "INV/ZZZ", 7_000L),
                            invoiceAlloc(null, null, 3_000L),
                        ),
                    ),
                    receipt(
                        id = "r2",
                        receiptNo = "RCPT/2",
                        dateIso = "2026-02-02",
                        paymentMode = "Cash",
                        allocations = listOf(invoiceAlloc("ghost", "INV/GHOST", 9_000L)),
                    ),
                ),
            ),
            company = companyHeader(),
            asOfIso = "2026-12-13",
        )

        assertThat(doc.payments).containsExactly(
            StatementPaymentRow(
                id = "r1",
                receiptNo = "RCPT/1",
                dateIso = "2026-02-01",
                mode = null,
                appliedTo = listOf("INV/A"),
                amountPaise = 5_000L,
            ),
        ).inOrder()
        assertThat(doc.adjustmentPaise).isEqualTo(0L)
    }

    @Test fun duplicateAllocationsDedupLabelsAndSumAmounts() {
        // Opening due 10_000 + INV-A due 40_000 = 50_000 itemized =
        // totalDebtPaise. r1 allocations: INV-A 5_000 + INV-A 7_000 +
        // opening 1_000 + opening 2_000 = 15_000 matched; labels deduped
        // preserving first-seen order ["INV/A", "Opening balance"].
        // Non-positive allocations are dropped before matching (web
        // readAllocations, statement-model.ts line 90): the 0 and -500
        // rows below contribute nothing.
        val doc = buildStatement(
            data = statementData(
                openingDuePaise = 10_000L,
                openingDateIso = "2026-01-01",
                totalDebtPaise = 50_000L,
                invoices = listOf(
                    invoice("inv-a", "INV/A", "2026-01-01", 50_000L, 10_000L),
                ),
                receipts = listOf(
                    receipt(
                        id = "r1",
                        receiptNo = "RCPT/1",
                        dateIso = "2026-02-01",
                        paymentMode = "UPI",
                        allocations = listOf(
                            invoiceAlloc("inv-a", "INV/A", 5_000L),
                            invoiceAlloc("inv-a", "INV/A", 7_000L),
                            openingAlloc(1_000L),
                            openingAlloc(2_000L),
                            invoiceAlloc("inv-a", "INV/A", 0L),
                            openingAlloc(-500L),
                        ),
                    ),
                ),
            ),
            company = companyHeader(),
            asOfIso = "2026-12-13",
        )

        assertThat(doc.payments).containsExactly(
            StatementPaymentRow(
                id = "r1",
                receiptNo = "RCPT/1",
                dateIso = "2026-02-01",
                mode = "UPI",
                appliedTo = listOf("INV/A", "Opening balance"),
                amountPaise = 15_000L,
            ),
        ).inOrder()
        assertThat(doc.adjustmentPaise).isEqualTo(0L)
    }

    @Test fun idMatchWinsOverConflictingInvoiceNo() {
        // Allocation points at inv-a by invoiceId but at INV/B by
        // invoiceNo (both rows open: A due 50_000, B due 60_000, itemized
        // 110_000 = totalDebtPaise). Web matching tries invoiceId first
        // (statement-model.ts:149-152), so the portion follows row A:
        // label "INV/A", never "INV/B".
        val doc = buildStatement(
            data = statementData(
                totalDebtPaise = 110_000L,
                invoices = listOf(
                    invoice("inv-a", "INV/A", "2026-01-01", 50_000L, 0L),
                    invoice("inv-b", "INV/B", "2026-01-02", 60_000L, 0L),
                ),
                receipts = listOf(
                    receipt(
                        id = "r1",
                        receiptNo = "RCPT/1",
                        dateIso = "2026-02-01",
                        paymentMode = "UPI",
                        allocations = listOf(invoiceAlloc("inv-a", "INV/B", 7_000L)),
                    ),
                ),
            ),
            company = companyHeader(),
            asOfIso = "2026-12-13",
        )

        assertThat(doc.payments).containsExactly(
            StatementPaymentRow(
                id = "r1",
                receiptNo = "RCPT/1",
                dateIso = "2026-02-01",
                mode = "UPI",
                appliedTo = listOf("INV/A"),
                amountPaise = 7_000L,
            ),
        ).inOrder()
        assertThat(doc.adjustmentPaise).isEqualTo(0L)
    }

    @Test fun allocationToOpenRowWithEmptyInvoiceNoDropped() {
        // Open row inv-x has an empty invoiceNo (due: grand 20_000 - paid
        // 5_000 = 15_000 = totalDebtPaise). An allocation matching it by
        // invoiceId labels with the row's invoice number — empty — which
        // the web treats as no label and drops the portion
        // (statement-model.ts:152-154). That was the receipt's only
        // portion, so the receipt is excluded; the invoice row itself
        // still lists.
        val doc = buildStatement(
            data = statementData(
                totalDebtPaise = 15_000L,
                invoices = listOf(
                    invoice("inv-x", "", "2026-01-01", 20_000L, 5_000L),
                ),
                receipts = listOf(
                    receipt(
                        id = "r1",
                        receiptNo = "RCPT/1",
                        dateIso = "2026-02-01",
                        paymentMode = "UPI",
                        allocations = listOf(invoiceAlloc("inv-x", null, 5_000L)),
                    ),
                ),
            ),
            company = companyHeader(),
            asOfIso = "2026-12-13",
        )

        assertThat(doc.invoices).containsExactly(
            StatementInvoiceRow("inv-x", "", "2026-01-01", 20_000L, 5_000L, 15_000L),
        ).inOrder()
        assertThat(doc.payments).isEmpty()
        assertThat(doc.adjustmentPaise).isEqualTo(0L)
    }
}
