package com.shoppi.model.idempotency

import java.math.BigDecimal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val VOLATILE_KEYS = setOf(
    "idempotency_key",
    "idempotencyKey",
    "created_at",
    "createdAt",
    "updated_at",
    "updatedAt",
    "timestamp",
    "_timestamp",
    "saved_at",
    "savedAt",
    "request_id",
    "requestId",
)

/**
 * Canonical JSON fingerprint of an invoice payload: object keys sorted
 * recursively, array order preserved, and volatile keys skipped at any
 * depth. The canonical string itself is the fingerprint (no hashing).
 */
fun fingerprintInvoicePayload(payload: JsonElement): String =
    buildString { appendCanonical(payload, this) }

private fun appendCanonical(element: JsonElement, out: StringBuilder) {
    when (element) {
        is JsonObject -> {
            out.append('{')
            val entries = element.entries
                .filter { it.key !in VOLATILE_KEYS }
                .sortedBy { it.key }
            entries.forEachIndexed { index, (key, value) ->
                if (index > 0) out.append(',')
                out.append(
                    Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(key)),
                )
                out.append(':')
                appendCanonical(value, out)
            }
            out.append('}')
        }
        is JsonArray -> {
            out.append('[')
            element.forEachIndexed { index, item ->
                if (index > 0) out.append(',')
                appendCanonical(item, out)
            }
            out.append(']')
        }
        is JsonNull -> out.append("null")
        is JsonPrimitive -> {
            if (element.isString) {
                out.append(Json.encodeToString(JsonPrimitive.serializer(), element))
            } else {
                out.append(canonicalNumberOrFallback(element.content))
            }
        }
    }
}

/**
 * Collapse numeric spellings (1, 1.0, 1.00, 1e2) to one canonical form,
 * matching the website. Non-numeric primitives (true/false) fall back to
 * their raw content when BigDecimal parsing fails.
 */
private fun canonicalNumberOrFallback(content: String): String = try {
    BigDecimal(content).stripTrailingZeros().toPlainString()
} catch (e: NumberFormatException) {
    content
}

enum class DuplicateDecision { MATCH, CONFLICT, UNKNOWN }

/**
 * Duplicate decision mirroring the website precedence: a server
 * fingerprint verdict wins; otherwise the local fingerprints decide,
 * unless either is null or blank, which is unknown.
 */
fun duplicateDecision(
    fingerprint: String?,
    storedFingerprint: String?,
    serverFingerprintMatches: Boolean?,
): DuplicateDecision = when (serverFingerprintMatches) {
    true -> DuplicateDecision.MATCH
    false -> DuplicateDecision.CONFLICT
    null -> when {
        fingerprint.isNullOrBlank() || storedFingerprint.isNullOrBlank() ->
            DuplicateDecision.UNKNOWN
        fingerprint == storedFingerprint -> DuplicateDecision.MATCH
        else -> DuplicateDecision.CONFLICT
    }
}
