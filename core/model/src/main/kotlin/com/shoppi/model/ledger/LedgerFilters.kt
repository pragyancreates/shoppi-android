package com.shoppi.model.ledger

enum class LedgerTypeFilter { ALL, SALES_ONLY, RECEIPT_ONLY, BOTH }

data class LedgerQuery(
    val search: String = "",
    val filter: LedgerTypeFilter = LedgerTypeFilter.ALL,
    val debtOnly: Boolean = false,
)

private val ledgerSearchSpecials = Regex("""[,()%*]""")
private val ledgerSearchWhitespace = Regex("""\s+""")

/** Web sanitizeLedgerSearch (ledger-filters.ts:45-47): replace [,()%*] with space, collapse whitespace, trim. */
fun sanitizeLedgerSearch(raw: String): String =
    ledgerSearchWhitespace
        .replace(ledgerSearchSpecials.replace(raw, " "), " ")
        .trim()

/** Web buildLedgerFilterSpec chip predicates (ledger-filters.ts:25-36):
 *  SALES_ONLY ⇔ salesCount>=1 && receiptCount==0; RECEIPT_ONLY ⇔ receiptCount>=1 && salesCount==0;
 *  BOTH ⇔ both >=1; ALL ⇔ true. */
fun LedgerTypeFilter.matches(salesCount: Int, receiptCount: Int): Boolean = when (this) {
    LedgerTypeFilter.ALL -> true
    LedgerTypeFilter.SALES_ONLY -> salesCount >= 1 && receiptCount == 0
    LedgerTypeFilter.RECEIPT_ONLY -> receiptCount >= 1 && salesCount == 0
    LedgerTypeFilter.BOTH -> salesCount >= 1 && receiptCount >= 1
}

/** Full row predicate: sanitised-search substring (name ignoreCase OR phone substring;
 *  empty sanitised search matches all) AND chip predicate AND (query.debtOnly ⇒ totalDebtPaise > 0 — exact paise, spec Dv5). */
fun ledgerMatchesQuery(
    query: LedgerQuery,
    name: String,
    phone: String?,
    salesCount: Int,
    receiptCount: Int,
    totalDebtPaise: Long,
): Boolean {
    val sanitised = sanitizeLedgerSearch(query.search)
    val searchMatches = sanitised.isEmpty() ||
        name.contains(sanitised, ignoreCase = true) ||
        phone?.contains(sanitised, ignoreCase = true) == true
    val chipMatches = query.filter.matches(salesCount, receiptCount)
    val debtMatches = !query.debtOnly || totalDebtPaise > 0
    return searchMatches && chipMatches && debtMatches
}
