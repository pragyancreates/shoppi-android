package com.shoppi.model.party

import java.util.Locale

/**
 * Normalized party-name key: trim ends and lowercase (web `lower(btrim(name))`).
 * Internal whitespace is preserved.
 */
fun partyNameKey(name: String): String = name.trim().lowercase(Locale.ROOT)

// Portable whitespace class [\s\p{Z}\uFEFF]: no (?U) flag (Android ICU regex
// rejects it, device-verified M10 Task 5); on JVM \s alone is ASCII-only, so
// unicode separators are named explicitly while the union stays harmless on
// Android ICU (CustomerSearch precedent).
private val partyNameWhitespace = Regex("[\\s\\p{Z}\\uFEFF]+")

/**
 * Web-verbatim party-name normalizer for supplier-history matching: trim,
 * collapse whitespace runs to one space, lowercase ([Locale.ROOT]); blank → "".
 * Distinct from [partyNameKey], which preserves internal spacing.
 */
fun normalizePartyName(name: String?): String {
    val trimmed = name?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    return partyNameWhitespace.replace(trimmed, " ").trim().lowercase(Locale.ROOT)
}

/**
 * Normalized phone: digits only, last 10 digits when there are at least 10,
 * otherwise null (web `phone_normalized` generated column).
 */
fun phoneNormalized(phone: String?): String? {
    val digits = phone?.filter { it in '0'..'9' }.orEmpty()
    return if (digits.length >= 10) digits.takeLast(10) else null
}