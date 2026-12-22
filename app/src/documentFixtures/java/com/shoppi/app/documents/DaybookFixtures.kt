package com.shoppi.app.documents

import com.google.common.truth.Truth.assertThat
import com.shoppi.feature.daybook.document.DaybookDocument
import com.shoppi.feature.daybook.document.DaybookDocumentBuilder
import com.shoppi.model.Money
import com.shoppi.model.daybook.DaybookEntry
import java.time.LocalDate

internal class DaybookFixtures {
    fun buildDocument(entries: List<DaybookEntry>): DaybookDocument =
        DaybookDocumentBuilder.build(
            companyName = "Test Store",
            companyAddressLines = listOf("1 Main St", "Second Line", "Third Line"),
            companyGstin = "18ABCDE1234F1Z5",
            companyPhone = "03340000000",
            entries = entries,
            fromIso = "2026-12-01",
            toIso = "2026-12-14",
            today = LocalDate.of(2026, 12, 14),
        )

    fun entry(
        id: String,
        dateIso: String = "2026-12-01",
        voucherType: String = "Sales",
        voucherNumber: String = "INV/2026/001",
        partyName: String = "Asha Traders",
        particulars: String = "Tax invoice for goods",
        totalAmountPaise: Long = 118_000L,
    ): DaybookEntry = DaybookEntry(
        id = id,
        companyId = "company-1",
        dateIso = dateIso,
        voucherType = voucherType,
        voucherNumber = voucherNumber,
        partyName = partyName,
        particulars = particulars,
        totalAmountPaise = totalAmountPaise,
        storedPaymentMode = null,
        source = "app",
        tallyGuid = null,
        invoiceId = null,
        receiptId = null,
    )

    /** Minimal single-page fixture: one Sales row (Rs 1,180.00 debit). */
    fun minimalDocument(): DaybookDocument {
        val document = buildDocument(entries = listOf(entry(id = "v-1")))
        assertThat(document.entries).hasSize(1)
        assertThat(document.entries[0].voucherType).isEqualTo("Sales")
        assertThat(document.entries[0].debitPaise).isEqualTo(118_000L)
        assertThat(document.entries[0].creditPaise).isNull()
        assertThat(document.totals.voucherCount).isEqualTo(1)
        return document
    }

    /**
     * Rich two-page fixture: 44 rows cycling Sales/Receipt/
     * Purchase (Sales = debit side; Receipt/Purchase = credit),
     * mostly short single-line cells at Rs 420.00 + Rs 11.50 per
     * row index, with wrap/print exercises placed deterministically:
     *
     * - index 1 (second row, forced Sales): the Rs 1-crore cell
     *   (1_000_000_000 paise, `₹1,00,00,000.00`, 15 chars) the plan
     *   budgets as 2 lines in the 70pt money column;
     * - index 5: [LONG_PARTY] (57 chars, 3 lines at the 20-char
     *   party cap);
     * - index 9: [LONG_PARTICULARS] (5 lines at the 24-char
     *   particulars cap);
     * - index 37: [LATE_LONG_PARTICULARS] (5 lines) and index 41:
     *   [LATE_LONG_PARTY] (2 lines), repeating the wrap exercise
     *   on the continuation page.
     *
     * With the plan's 1-line row height of 18.45pt (2/3/5-line
     * rows at 28.85/39.25/60.05pt) against the first page's
     * 633.89pt rows capacity (148pt top to 781.89pt bottom), the
     * volume paginates to 2 pages with the totals whole on the
     * final page; the expectedPages assert in capture() pins
     * that count.
     */
    fun richDocument(): DaybookDocument {
        val parties = listOf(
            "Asha Traders",
            "Rohan Stores",
            "Priya General Store",
            "Kunal Electronics",
            "Meera Textiles",
            "Arjun Hardware",
            "Divya Traders",
            "Sana Provision Store",
        )
        val entries = (0 until RICH_ENTRY_COUNT).map { index ->
            val type = when {
                index == CRORE_INDEX -> "Sales"
                index % 3 == 0 -> "Sales"
                index % 3 == 1 -> "Receipt"
                else -> "Purchase"
            }
            val voucherNumber = when (type) {
                "Sales" -> "INV/2026/${(index + 1).toString().padStart(3, '0')}"
                "Receipt" -> "RCPT/2026/${(index + 1).toString().padStart(3, '0')}"
                else -> "PUR/2026/${(index + 1).toString().padStart(3, '0')}"
            }
            entry(
                id = "v-${index + 1}",
                dateIso = "2026-12-${((index % 14) + 1).toString().padStart(2, '0')}",
                voucherType = type,
                voucherNumber = voucherNumber,
                partyName = when (index) {
                    LONG_PARTY_INDEX -> LONG_PARTY
                    LATE_LONG_PARTY_INDEX -> LATE_LONG_PARTY
                    else -> parties[index % parties.size]
                },
                particulars = when (index) {
                    LONG_PARTICULARS_INDEX -> LONG_PARTICULARS
                    LATE_LONG_PARTICULARS_INDEX -> LATE_LONG_PARTICULARS
                    else -> when (type) {
                        "Sales" -> "Tax invoice for goods"
                        "Receipt" -> if (index % 2 == 0) {
                            "Payment received via UPI"
                        } else {
                            "Payment received in cash"
                        }
                        else -> "Purchase of stock items"
                    }
                },
                totalAmountPaise = if (index == CRORE_INDEX) {
                    ONE_CRORE_PAISE
                } else {
                    42_000L + index * 1_150L
                },
            )
        }
        val document = buildDocument(entries = entries)
        assertThat(Money(ONE_CRORE_PAISE).formatInr()).isEqualTo("₹1,00,00,000.00")
        assertThat(document.entries).hasSize(RICH_ENTRY_COUNT)
        assertThat(document.entries.any { it.voucherType == "Sales" }).isTrue()
        assertThat(document.entries.any { it.voucherType == "Receipt" }).isTrue()
        assertThat(document.entries.any { it.voucherType == "Purchase" }).isTrue()
        assertThat(document.entries[CRORE_INDEX].voucherType).isEqualTo("Sales")
        assertThat(document.entries[CRORE_INDEX].debitPaise).isEqualTo(ONE_CRORE_PAISE)
        assertThat(document.entries[LONG_PARTY_INDEX].partyName).isEqualTo(LONG_PARTY)
        assertThat(document.entries[LATE_LONG_PARTY_INDEX].partyName).isEqualTo(LATE_LONG_PARTY)
        assertThat(document.entries[LONG_PARTICULARS_INDEX].particulars)
            .isEqualTo(LONG_PARTICULARS)
        assertThat(document.entries[LATE_LONG_PARTICULARS_INDEX].particulars)
            .isEqualTo(LATE_LONG_PARTICULARS)
        assertThat(document.totals.voucherCount).isEqualTo(RICH_ENTRY_COUNT)
        return document
    }

    private companion object {
        const val RICH_ENTRY_COUNT: Int = 44

        /** Rs 1,00,00,000.00 in paise (plan goldens, DaybookLayoutPlanTest). */
        const val ONE_CRORE_PAISE: Long = 1_000_000_000L

        const val CRORE_INDEX: Int = 1
        const val LONG_PARTY_INDEX: Int = 5
        const val LONG_PARTICULARS_INDEX: Int = 9
        const val LATE_LONG_PARTICULARS_INDEX: Int = 37
        const val LATE_LONG_PARTY_INDEX: Int = 41

        /** 57 chars: wraps to 3 lines at the 20-char party cap. */
        const val LONG_PARTY: String =
            "Mahatma Gandhi Road Wholesale Textiles And General Store"

        /** 2 lines at the 20-char party cap. */
        const val LATE_LONG_PARTY: String = "Asha Traders And Sons Private Limited"

        /** 5 lines at the 24-char particulars cap. */
        const val LONG_PARTICULARS: String =
            "Tax Invoice INV/2026/024 issued to the party for goods " +
                "supplied during the month against purchase order"

        /** 5 lines at the 24-char particulars cap. */
        const val LATE_LONG_PARTICULARS: String =
            "Payment received for the invoice issued against supply " +
                "of goods during December month via bank transfer"
    }
}
