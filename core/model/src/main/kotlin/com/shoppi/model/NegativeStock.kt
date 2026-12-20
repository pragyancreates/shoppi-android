package com.shoppi.model

/**
 * Per-line stock result feeding negative-stock detection at invoice save.
 *
 * TRIPWIRE (M11, correction C1): wire at M11 invoice save per tracked
 * line, in line (position) order: feed one [NegativeStockInput] per
 * tracked line with its resulting stock set to the intermediate
 * resulting stock after that line, so a repeated item contributes one
 * entry per line. Do not combine lines by itemId upstream. Untracked
 * lines are excluded from stock AND from the warning: pass every line's
 * item with [isStockTracked] set from the item, and only tracked lines
 * whose intermediate resulting stock is below zero reach the warning.
 * Never surface an untracked line here, and never count untracked
 * lines in trackedLineCount.
 *
 * Web parity: src/lib/invoice-save-helpers.ts:48-52 (trackedSuffix),
 * :62-69 (formatNegativeStockDetail), :72-78 (formatNegativeStockWarning)
 * in Shoppi v-1.01; docs/audit/04-catalog-inventory.md section 2.5
 * (invoice RPC returns negative_stock[]; untracked lines skipped, mig 00017).
 * Ported alongside from the same web file: [countTrackedLines],
 * [formatSavedInvoiceMessage], and [formatDuplicateSerialsMessage].
 */
data class NegativeStockInput(
    val itemId: String,
    val name: String,
    val isStockTracked: Boolean,
    val resultingStockMilli: Long,
)

/** A tracked item whose resulting stock went negative. */
data class NegativeStockEntry(
    val itemId: String,
    val name: String,
    val resultingStockMilli: Long,
)

/**
 * Tracked-only negative-stock detection: keep inputs that are stock-tracked
 * and whose resulting stock is below zero, preserving input order.
 */
fun negativeStockEntries(inputs: List<NegativeStockInput>): List<NegativeStockEntry> =
    inputs.filter { it.isStockTracked && it.resultingStockMilli < 0 }
        .map { NegativeStockEntry(it.itemId, it.name, it.resultingStockMilli) }

/**
 * Name/stock detail for negative-stock warnings: "Name: stock" entries
 * joined with ", ", stock rendered as a trimmed quantity
 * (-2500 milli -> "-2.5", -3000 milli -> "-3"). Empty input -> "".
 *
 * Trimming mirrors the web detail shape (name: stock, joined ", ") at
 * src/lib/invoice-save-helpers.ts:62-69; web stock strings come from the
 * RPC, here the trimmed rendering comes from [Quantity].
 */
fun formatNegativeStockDetail(entries: List<NegativeStockEntry>): String =
    entries.joinToString(", ") { entry ->
        "${entry.name}: ${formatTrimmedQuantity(entry.resultingStockMilli)}"
    }

/**
 * Negative-stock warning that still reports the tracked-line count,
 * verbatim with web src/lib/invoice-save-helpers.ts:72-78 and the suffix
 * at :48-52: "Invoice <no> saved<suffix>. Negative stock: <detail>" where
 * suffix is empty for zero tracked lines, else
 * " (stock updated for N tracked line(s))" with singular "line" iff N == 1.
 */
fun formatNegativeStockWarning(invoiceNo: String, trackedLineCount: Int, detail: String): String =
    "Invoice $invoiceNo saved${trackedSuffix(trackedLineCount)}. Negative stock: $detail"

private fun trackedSuffix(trackedLineCount: Int): String =
    if (trackedLineCount > 0) {
        " (stock updated for $trackedLineCount tracked line${if (trackedLineCount == 1) "" else "s"})"
    } else {
        ""
    }

/** Minimal line shape for [countTrackedLines]. */
data class TrackedLineInput(
    val itemId: String?,
    val isStockTracked: Boolean,
    val isService: Boolean,
)

/**
 * Lines the save flow will decrement: linked, stock-tracked,
 * non-service lines. Web parity: countTrackedLines in
 * src/lib/invoice-save-helpers.ts (Shoppi v-1.01).
 */
fun countTrackedLines(lines: List<TrackedLineInput>): Int =
    lines.count { line -> !line.isService && line.itemId != null && line.isStockTracked }

/**
 * Fresh-save success wording, driven by the tracked-line count.
 * Web parity: formatSavedInvoiceMessage in
 * src/lib/invoice-save-helpers.ts:55-59 (Shoppi v-1.01).
 */
fun formatSavedInvoiceMessage(invoiceNo: String, trackedLineCount: Int): String =
    if (trackedLineCount > 0) {
        "Invoice $invoiceNo saved and stock updated for $trackedLineCount tracked " +
            "line${if (trackedLineCount == 1) "" else "s"}."
    } else {
        "Invoice $invoiceNo saved."
    }

/**
 * Duplicate-serial warning wording.
 * Web parity: formatDuplicateSerialsMessage in
 * src/lib/invoice-save-helpers.ts (Shoppi v-1.01).
 */
fun formatDuplicateSerialsMessage(serials: List<String>): String =
    "Serial number already recorded: ${serials.joinToString(", ")}"

private fun formatTrimmedQuantity(milli: Long): String {
    val formatted = Quantity(milli).format(3)
    if (!formatted.contains('.')) return formatted
    return formatted.trimEnd('0').trimEnd('.')
}
