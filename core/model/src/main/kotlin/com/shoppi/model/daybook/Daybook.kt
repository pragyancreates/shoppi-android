package com.shoppi.model.daybook

import java.time.LocalDate
import java.util.Locale

/** Date-range presets offered by the Daybook page (web `DaybookPreset`, daybook-range.ts). */
enum class DaybookPreset { TODAY, MONTH, ALL, CUSTOM }

/** Inclusive voucher-date bounds; `null` means no bound (web `DaybookRange`). */
data class DaybookRange(val fromIso: String?, val toIso: String?)

/**
 * Resolve a preset into query bounds (web `getDaybookRange`, src/lib/daybook-range.ts).
 * Only local calendar parts are used — never a UTC-shifted instant. Custom bounds
 * come from the page's date inputs, so that preset has no computed range.
 */
fun daybookRangeFor(preset: DaybookPreset, today: LocalDate): DaybookRange = when (preset) {
    DaybookPreset.TODAY -> DaybookRange(today.toString(), today.toString())
    DaybookPreset.MONTH -> DaybookRange(today.withDayOfMonth(1).toString(), today.toString())
    DaybookPreset.ALL, DaybookPreset.CUSTOM -> DaybookRange(null, null)
}

/** Voucher-type tabs from the web Daybook page; [wireValue] null = All. */
enum class DaybookTypeFilter(val wireValue: String?) {
    ALL(null),
    SALES("Sales"),
    PURCHASE("Purchase"),
    PAYMENT("Payment"),
    RECEIPT("Receipt");

    /** Case-insensitive voucher-type match; ALL matches every type. */
    fun matches(voucherType: String): Boolean =
        wireValue == null || voucherType.equals(wireValue, ignoreCase = true)
}

/**
 * Resolved Daybook filters. Matching intentionally uses [trimmedSearch] while the
 * web page compares its untrimmed search after a `trim()` gate (deliberate
 * deviation: surrounding whitespace must not narrow rows).
 */
data class DaybookQuery(
    val fromIso: String? = null,
    val toIso: String? = null,
    val type: DaybookTypeFilter = DaybookTypeFilter.ALL,
    val search: String = "",
) {
    /** Web `reversedRange`: both bounds present and the lower bound is later. */
    val isReversedRange: Boolean
        get() = !fromIso.isNullOrEmpty() && !toIso.isNullOrEmpty() && fromIso > toIso

    val trimmedSearch: String
        get() = search.trim()
}

/** One register row, already mapped to display-ready fields. */
data class DaybookEntry(
    val id: String,
    val companyId: String,
    val dateIso: String,
    val voucherType: String,
    val voucherNumber: String,
    val partyName: String,
    val particulars: String,
    val totalAmountPaise: Long,
    val storedPaymentMode: String?,
    val source: String,
    val tallyGuid: String?,
    val invoiceId: String?,
    val receiptId: String?,
)

/** Web `isDebit`: Sales and Payment are debit-side vouchers, compared exactly. */
private fun isDebitType(voucherType: String): Boolean =
    voucherType == "Sales" || voucherType == "Payment"

/** Web Dr cell (app.daybook.tsx): positive amounts only; ≤ 0 renders blank but still counts. */
fun debitPaise(entry: DaybookEntry): Long? =
    entry.totalAmountPaise.takeIf { it > 0 && isDebitType(entry.voucherType) }

/** Web Cr cell (app.daybook.tsx): positive amounts only; ≤ 0 renders blank but still counts. */
fun creditPaise(entry: DaybookEntry): Long? =
    entry.totalAmountPaise.takeIf { it > 0 && !isDebitType(entry.voucherType) }

/**
 * Stored mode (trimmed, non-blank) wins; otherwise the web narration heuristic:
 * lowercased particulars containing "upi" → UPI, else "bank" → Bank (SBI), else Cash.
 */
fun daybookPaymentMode(entry: DaybookEntry): String {
    val stored = entry.storedPaymentMode?.trim()
    if (!stored.isNullOrEmpty()) return stored
    val narration = entry.particulars.lowercase(Locale.ROOT)
    return when {
        "upi" in narration -> "UPI"
        "bank" in narration -> "Bank (SBI)"
        else -> "Cash"
    }
}

private val monthNames = listOf(
    "Jan", "Feb", "Mar", "Apr", "May", "Jun",
    "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
)
private val isoDatePrefix = Regex("^(\\d{4})-(\\d{2})-(\\d{2})")

/**
 * Web `formatToTallyDate` (app.daybook.tsx): empty → em dash; a `yyyy-MM-dd`
 * prefix renders `dd-Mon-yyyy`; anything else passes through unchanged. This is
 * deliberately a prefix match, not a strict date parse (web parity).
 */
fun daybookDisplayDate(iso: String): String {
    if (iso.isEmpty()) return "—"
    val match = isoDatePrefix.find(iso) ?: return iso
    val (year, monthNumber, day) = match.destructured
    val month = monthNames.getOrNull(monthNumber.toInt() - 1) ?: monthNumber
    return "$day-$month-$year"
}

/** Tally-imported voucher: source is tally, or any non-blank Tally GUID. */
fun isImported(entry: DaybookEntry): Boolean =
    entry.source == "tally" || !entry.tallyGuid.isNullOrBlank()

/** Filtered view totals: sum positive Dr/Cr cells; every row counts as a voucher. */
data class DaybookTotals(val debitPaise: Long, val creditPaise: Long, val voucherCount: Int)

fun daybookTotals(entries: List<DaybookEntry>): DaybookTotals = DaybookTotals(
    debitPaise = entries.sumOf { debitPaise(it) ?: 0L },
    creditPaise = entries.sumOf { creditPaise(it) ?: 0L },
    voucherCount = entries.size,
)

/**
 * Full row predicate: a reversed range rejects everything; date bounds are
 * inclusive; the type tab applies; trimmed lowercased search is a literal
 * substring over party name, voucher number, and narration.
 */
fun daybookMatchesQuery(entry: DaybookEntry, query: DaybookQuery): Boolean {
    if (query.isReversedRange) return false
    if (!query.fromIso.isNullOrEmpty() && entry.dateIso < query.fromIso) return false
    if (!query.toIso.isNullOrEmpty() && entry.dateIso > query.toIso) return false
    if (!query.type.matches(entry.voucherType)) return false

    val search = query.trimmedSearch.lowercase(Locale.ROOT)
    if (search.isEmpty()) return true
    return entry.partyName.lowercase(Locale.ROOT).contains(search) ||
        entry.voucherNumber.lowercase(Locale.ROOT).contains(search) ||
        entry.particulars.lowercase(Locale.ROOT).contains(search)
}
