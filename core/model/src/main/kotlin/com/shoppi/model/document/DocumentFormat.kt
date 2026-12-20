package com.shoppi.model.document

import java.text.Normalizer
import java.util.Locale

/**
 * Keep every address part in at most two PDF header rows, preserving the last
 * line (often the pincode) instead of dropping it.
 *
 * Port of web `document-format.ts` `packAddressRows`.
 */
fun packAddressRows(lines: List<String>): List<String> {
    if (lines.size <= 2) return lines
    return listOf(lines.dropLast(1).joinToString(", "), lines.last())
}

private val unsafeFilePartRuns = Regex("""[^\p{L}\p{N}\p{M}]+""")

/**
 * Keep a download name readable but safe on every filesystem: normalize,
 * replace anything that is not a Unicode letter, digit, or mark with `_`, cap
 * at 60 code points, and trim trailing separators. Falls back when empty.
 *
 * Port of web `document-format.ts` `safeFilePart`. The separator class is
 * spelled out explicitly (no `(?U)`) per the M10/M11 Android ICU lesson;
 * device verification lands in Task 9.
 */
fun safeFilePart(name: String, fallback: String): String {
    val normalized = Normalizer.normalize(name, Normalizer.Form.NFKC)
    val cleaned = unsafeFilePartRuns.replace(normalized, "_").trim('_')
    val end = if (cleaned.codePointCount(0, cleaned.length) > 60) {
        cleaned.offsetByCodePoints(0, 60)
    } else {
        cleaned.length
    }
    val limited = cleaned.substring(0, end).trimEnd('_')
    return limited.ifEmpty { fallback }
}

private val addressTagPattern = Regex("""</?ADDRESS[^>]*>""", RegexOption.IGNORE_CASE)
private val noneTokenPattern = Regex("""\bNone\b""", RegexOption.IGNORE_CASE)
private val addressWhitespacePattern = Regex("""\s+""")
private val edgePunctuationPattern = Regex("""^[\s,;:.-]+|[\s,;:.-]+$""")
private val addressTokenSeparators = Regex("""[^\p{L}\p{N}\p{M}]+""")
private val addressLineBreaks = Regex("""\r?\n""")

/** Web `cleanLine` (party-address.ts:14-22): strip tags/None tokens, collapse, strip edge punctuation. */
private fun cleanAddressLine(value: String?): String {
    if (value.isNullOrEmpty()) return ""
    val withoutTags = addressTagPattern.replace(value, " ")
    val withoutNone = noneTokenPattern.replace(withoutTags, " ")
    val collapsed = addressWhitespacePattern.replace(withoutNone, " ")
    return edgePunctuationPattern.replace(collapsed, "").trim()
}

/** Web `tokens` (party-address.ts:29-32): lowercase word tokens of [value]. */
private fun addressTokens(value: String): List<String> {
    val normalized = addressWhitespacePattern.replace(value.lowercase(Locale.ROOT), " ").trim()
    return normalized.split(addressTokenSeparators).filter { it.isNotEmpty() }
}

/** Web `containsTokens` (party-address.ts:35-48): contiguous subsequence check. */
private fun containsAddressTokens(haystack: List<String>, needle: List<String>): Boolean {
    if (needle.isEmpty()) return true
    for (start in 0..haystack.size - needle.size) {
        var matches = true
        for (i in needle.indices) {
            if (haystack[start + i] != needle[i]) {
                matches = false
                break
            }
        }
        if (matches) return true
    }
    return false
}

/** Web `pushLines` (party-address.ts:50-66): split, clean, dedup both directions. */
private fun pushAddressLines(lines: MutableList<String>, raw: String) {
    for (part in addressLineBreaks.split(raw)) {
        val line = cleanAddressLine(part)
        if (line.isEmpty()) continue
        val needle = addressTokens(line)
        if (needle.isNotEmpty()) {
            // Already covered by an existing line (e.g. the city inside a one-line address).
            if (lines.any { existing -> containsAddressTokens(addressTokens(existing), needle) }) {
                continue
            }
            // A fuller line replaces the shorter lines it contains, keeping order stable.
            for (index in lines.indices.reversed()) {
                if (containsAddressTokens(needle, addressTokens(lines[index]))) {
                    lines.removeAt(index)
                }
            }
        }
        lines += line
    }
}

/**
 * Cleaned, deduplicated address lines for printed documents. Tally exports
 * wrap addresses in `<ADDRESS>` tags and pad them with `None` placeholders;
 * neither may reach a document, so every part is cleaned (tags and `None`
 * tokens stripped, whitespace collapsed, dangling edge punctuation
 * removed, trimmed) and deduplicated case-insensitively by word-token
 * containment, in order.
 *
 * Port of web `party-address.ts` `formatAddressLines` (:68-80) with its
 * helpers (`cleanLine` :14-22, `tokens` :29-32, `containsTokens` :35-48,
 * `pushLines` :50-66). The web signature is `(address, locality, region,
 * pincode)`; Android `StatementData` carries address/city/state with no
 * separate pincode field, so this port takes `(address, city, state)` —
 * locality maps to city, region to state, and there is no pincode
 * parameter.
 */
fun formatAddressLines(address: String?, city: String?, state: String?): List<String> {
    val lines = mutableListOf<String>()
    pushAddressLines(lines, address.orEmpty())
    pushAddressLines(lines, city.orEmpty())
    pushAddressLines(lines, state.orEmpty())
    return lines
}
