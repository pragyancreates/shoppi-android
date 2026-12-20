package com.shoppi.model.ledger

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LedgerFiltersTest {

    // -- sanitizeLedgerSearch -------------------------------------------------

    @Test fun `sanitize replaces specials with space and collapses whitespace`() {
        assertThat(sanitizeLedgerSearch("a,b(c)%d*e  f")).isEqualTo("a b c d e f")
    }

    @Test fun `sanitize blank and only-specials become empty`() {
        assertThat(sanitizeLedgerSearch("")).isEqualTo("")
        assertThat(sanitizeLedgerSearch("   ")).isEqualTo("")
        assertThat(sanitizeLedgerSearch(",(%*)")).isEqualTo("")
        assertThat(sanitizeLedgerSearch(" , ( % * ) ")).isEqualTo("")
    }

    @Test fun `sanitize already-clean input is unchanged`() {
        assertThat(sanitizeLedgerSearch("ravi kumar")).isEqualTo("ravi kumar")
        assertThat(sanitizeLedgerSearch("98765")).isEqualTo("98765")
    }

    @Test fun `sanitize trims surrounding whitespace`() {
        assertThat(sanitizeLedgerSearch("  ravi  kumar ")).isEqualTo("ravi kumar")
    }

    // -- LedgerTypeFilter.matches chip matrix ---------------------------------
    // Counts: (0,0), (1,0), (0,1), (2,3) — web buildLedgerFilterSpec bounds.

    @Test fun `ALL matches every count combination`() {
        assertThat(LedgerTypeFilter.ALL.matches(0, 0)).isTrue()
        assertThat(LedgerTypeFilter.ALL.matches(1, 0)).isTrue()
        assertThat(LedgerTypeFilter.ALL.matches(0, 1)).isTrue()
        assertThat(LedgerTypeFilter.ALL.matches(2, 3)).isTrue()
    }

    @Test fun `SALES_ONLY requires sales at least 1 and receipts 0`() {
        assertThat(LedgerTypeFilter.SALES_ONLY.matches(0, 0)).isFalse()
        assertThat(LedgerTypeFilter.SALES_ONLY.matches(1, 0)).isTrue()
        assertThat(LedgerTypeFilter.SALES_ONLY.matches(0, 1)).isFalse()
        assertThat(LedgerTypeFilter.SALES_ONLY.matches(2, 3)).isFalse()
    }

    @Test fun `RECEIPT_ONLY requires receipts at least 1 and sales 0`() {
        assertThat(LedgerTypeFilter.RECEIPT_ONLY.matches(0, 0)).isFalse()
        assertThat(LedgerTypeFilter.RECEIPT_ONLY.matches(1, 0)).isFalse()
        assertThat(LedgerTypeFilter.RECEIPT_ONLY.matches(0, 1)).isTrue()
        assertThat(LedgerTypeFilter.RECEIPT_ONLY.matches(2, 3)).isFalse()
    }

    @Test fun `BOTH requires sales and receipts at least 1`() {
        assertThat(LedgerTypeFilter.BOTH.matches(0, 0)).isFalse()
        assertThat(LedgerTypeFilter.BOTH.matches(1, 0)).isFalse()
        assertThat(LedgerTypeFilter.BOTH.matches(0, 1)).isFalse()
        assertThat(LedgerTypeFilter.BOTH.matches(2, 3)).isTrue()
    }

    // -- ledgerMatchesQuery ---------------------------------------------------

    @Test fun `debtOnly excludes zero and negative debt but includes 1 paise`() {
        val query = LedgerQuery(debtOnly = true)
        assertThat(
            ledgerMatchesQuery(query, "Ravi Kumar", null, 0, 0, totalDebtPaise = 0),
        ).isFalse()
        assertThat(
            ledgerMatchesQuery(query, "Ravi Kumar", null, 0, 0, totalDebtPaise = -5),
        ).isFalse()
        assertThat(
            ledgerMatchesQuery(query, "Ravi Kumar", null, 0, 0, totalDebtPaise = 1),
        ).isTrue()
    }

    @Test fun `debtOnly false includes zero debt`() {
        assertThat(
            ledgerMatchesQuery(LedgerQuery(), "Ravi Kumar", null, 0, 0, totalDebtPaise = 0),
        ).isTrue()
    }

    @Test fun `search matches name case-insensitively`() {
        assertThat(
            ledgerMatchesQuery(
                LedgerQuery(search = "ravi"), "Ravi Kumar", null, 0, 0, totalDebtPaise = 0,
            ),
        ).isTrue()
        assertThat(
            ledgerMatchesQuery(
                LedgerQuery(search = "RAVI"), "Ravi Kumar", null, 0, 0, totalDebtPaise = 0,
            ),
        ).isTrue()
    }

    @Test fun `search matches phone substring`() {
        assertThat(
            ledgerMatchesQuery(
                LedgerQuery(search = "98765"), "Ravi Kumar", "+91 98765 43210", 0, 0,
                totalDebtPaise = 0,
            ),
        ).isTrue()
    }

    @Test fun `search matches phone substring case-insensitively`() {
        // Web parity: phone is matched with ilike (customer-ledger.ts:117), so
        // letters in a phone-like string match regardless of case.
        assertThat(
            ledgerMatchesQuery(
                LedgerQuery(search = "abc"), "Ravi Kumar", "ABC123", 0, 0,
                totalDebtPaise = 0,
            ),
        ).isTrue()
    }

    @Test fun `search non-match on name and phone is excluded`() {
        assertThat(
            ledgerMatchesQuery(
                LedgerQuery(search = "zzzz"), "Ravi Kumar", "9876500001", 0, 0,
                totalDebtPaise = 0,
            ),
        ).isFalse()
        assertThat(
            ledgerMatchesQuery(
                LedgerQuery(search = "ravi"), "Asha Devi", null, 0, 0, totalDebtPaise = 0,
            ),
        ).isFalse()
    }

    @Test fun `sanitised-empty search matches all names`() {
        assertThat(
            ledgerMatchesQuery(
                LedgerQuery(search = ",("), "Anyone At All", null, 0, 0, totalDebtPaise = 0,
            ),
        ).isTrue()
        assertThat(
            ledgerMatchesQuery(
                LedgerQuery(search = ""), "Anyone At All", null, 0, 0, totalDebtPaise = 0,
            ),
        ).isTrue()
    }

    @Test fun `search is sanitised before matching`() {
        // ",(" style specials inside the term are stripped to spaces, then trimmed/collapsed.
        assertThat(
            ledgerMatchesQuery(
                LedgerQuery(search = " ravi, "), "Ravi Kumar", null, 0, 0, totalDebtPaise = 0,
            ),
        ).isTrue()
    }

    @Test fun `chip, debtOnly and search compose - all must pass`() {
        val query = LedgerQuery(
            search = "ravi",
            filter = LedgerTypeFilter.BOTH,
            debtOnly = true,
        )
        // All three pass.
        assertThat(
            ledgerMatchesQuery(query, "Ravi Kumar", null, 2, 3, totalDebtPaise = 1),
        ).isTrue()
        // Chip fails (sales-only row under BOTH).
        assertThat(
            ledgerMatchesQuery(query, "Ravi Kumar", null, 2, 0, totalDebtPaise = 1),
        ).isFalse()
        // Debt-only fails.
        assertThat(
            ledgerMatchesQuery(query, "Ravi Kumar", null, 2, 3, totalDebtPaise = 0),
        ).isFalse()
        // Search fails.
        assertThat(
            ledgerMatchesQuery(query, "Asha Devi", null, 2, 3, totalDebtPaise = 1),
        ).isFalse()
    }
}
