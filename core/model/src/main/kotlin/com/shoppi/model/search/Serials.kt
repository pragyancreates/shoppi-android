package com.shoppi.model.search

import java.util.Locale

// Portable whitespace class [\\s\\p{Z}\\uFEFF]: no (?U) flag (Android ICU
// regex rejects it, device-verified M10), and on JVM \\s alone is
// ASCII-only, so unicode separators are named explicitly (see
// CustomerSearch WHITESPACE, the shipped pattern).
private val WHITESPACE = Regex("[\\s\\p{Z}\\uFEFF]+")

/**
 * Trim a serial and collapse repeated whitespace. Case is preserved.
 * Web parity: normalizeSerial in src/lib/scan.ts (Shoppi v-1.01).
 */
fun normalizeSerial(serial: String): String =
    serial.replace(WHITESPACE, " ").trim()

/**
 * Manual serial entry gets exactly the scanned normalization: trim,
 * collapse whitespace, drop blanks, and de-duplicate case-insensitively
 * (first wins), preserving input order. The comparison key is never
 * stored or displayed.
 * Web parity: normalizeManualSerials in src/lib/invoice-save-helpers.ts
 * with serialKey in src/lib/scan.ts (Shoppi v-1.01).
 */
fun normalizeSerials(serials: List<String>): List<String> {
    val seen = mutableSetOf<String>()
    val normalized = mutableListOf<String>()
    for (raw in serials) {
        val value = normalizeSerial(raw)
        if (value.isEmpty()) continue
        if (!seen.add(value.uppercase(Locale.ROOT))) continue
        normalized.add(value)
    }
    return normalized
}

/** Web parity: MAX_SCAN_SERIALS in src/lib/scan.ts (Shoppi v-1.01). */
const val MAX_SCAN_SERIALS: Int = 50

/** Web parity: MAX_SERIAL_LENGTH in src/lib/scan.ts (Shoppi v-1.01). */
const val MAX_SERIAL_LENGTH: Int = 120

/**
 * Case-insensitive comparison key; never use this for storage/display.
 * Web parity: serialKey in src/lib/scan.ts (Shoppi v-1.01).
 */
fun serialKey(value: String): String = normalizeSerial(value).uppercase(Locale.ROOT)

data class MergeSerialsResult(
    val serials: List<String>,
    val added: List<String>,
    val duplicates: List<String>,
    val overflow: List<String>,
)

/**
 * Merge incoming scans into the captured list. Duplicates are compared
 * case-insensitively, the first casing wins, and the cap is never exceeded.
 * Web parity: mergeSerials in src/lib/scan.ts (Shoppi v-1.01).
 */
fun mergeSerials(
    existing: List<String>,
    incoming: List<String>,
    max: Int = MAX_SCAN_SERIALS,
): MergeSerialsResult {
    val serials = existing.toMutableList()
    val added = mutableListOf<String>()
    val duplicates = mutableListOf<String>()
    val overflow = mutableListOf<String>()

    for (raw in incoming) {
        val value = normalizeSerial(raw)
        if (value.isEmpty()) continue

        val valueKey = serialKey(value)
        if (serials.any { serialKey(it) == valueKey }) {
            duplicates.add(raw)
            continue
        }

        if (serials.size >= max) {
            overflow.add(raw)
            continue
        }

        serials.add(value)
        added.add(value)
    }

    return MergeSerialsResult(serials, added, duplicates, overflow)
}

enum class SerialCaptureBlockReason { OK, OVERFLOW, QUANTITY_TOO_LOW, INVALID_QUANTITY }

data class SerialCaptureDecision(
    val allowed: Boolean,
    val reason: SerialCaptureBlockReason,
    val serials: List<String>,
    val added: List<String>,
    val duplicates: List<String>,
    val overflow: List<String>,
)

/**
 * Decide whether incoming serial groups may be captured into a line of the
 * given quantity. Overflow is reported, never truncated away; callers must
 * block the write when `allowed` is false.
 * Web parity: decideSerialCapture in src/lib/scan.ts (Shoppi v-1.01).
 */
fun decideSerialCapture(
    existing: List<String>,
    incomingGroups: List<List<String>>,
    quantity: Int,
): SerialCaptureDecision {
    val base = existing.toMutableList()

    if (quantity < 1) {
        return SerialCaptureDecision(
            allowed = false,
            reason = SerialCaptureBlockReason.INVALID_QUANTITY,
            serials = base.toList(),
            added = emptyList(),
            duplicates = emptyList(),
            overflow = emptyList(),
        )
    }
    if (base.size > quantity) {
        return SerialCaptureDecision(
            allowed = false,
            reason = SerialCaptureBlockReason.QUANTITY_TOO_LOW,
            serials = base.toList(),
            added = emptyList(),
            duplicates = emptyList(),
            overflow = base.drop(quantity),
        )
    }

    var serials: List<String> = base
    val added = mutableListOf<String>()
    val duplicates = mutableListOf<String>()
    val overflow = mutableListOf<String>()
    for (group in incomingGroups) {
        val merged = mergeSerials(serials, group, quantity)
        serials = merged.serials
        added.addAll(merged.added)
        duplicates.addAll(merged.duplicates)
        overflow.addAll(merged.overflow)
    }

    return if (overflow.isNotEmpty()) {
        SerialCaptureDecision(
            allowed = false,
            reason = SerialCaptureBlockReason.OVERFLOW,
            serials = serials,
            added = added,
            duplicates = duplicates,
            overflow = overflow,
        )
    } else {
        SerialCaptureDecision(
            allowed = true,
            reason = SerialCaptureBlockReason.OK,
            serials = serials,
            added = added,
            duplicates = duplicates,
            overflow = overflow,
        )
    }
}
