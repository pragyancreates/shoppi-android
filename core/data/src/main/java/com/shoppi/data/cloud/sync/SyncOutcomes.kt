package com.shoppi.data.cloud.sync

import com.shoppi.data.cloud.SyncChange
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException

/** Message prefixes the sync engine kind-maps from (no extra sealed subtypes). */
const val OUTCOME_FINGERPRINT_MISMATCH = "FINGERPRINT_MISMATCH"
const val OUTCOME_VERSION_MISMATCH = "VERSION_MISMATCH"
const val OUTCOME_MALFORMED = "MALFORMED_SYNC_RESPONSE"
const val OUTCOME_UNEXPECTED = "Unexpected sync error"

/** C4 revised: offline edit of an already-pushed invoice is a conflict, not an upload. */
const val OUTCOME_POST_PUSH_EDIT = "post-push-edit"

/**
 * Transport/seam result for every sync write (M23 Task 4).
 *
 * [Applied]/[Duplicate] carry the raw response body as a [JsonElement] rather
 * than [JsonObject] because the applied 00058 `record_stock_movement_v2`
 * returns a numeric scalar, not a jsonb object. The engine reads the keys it
 * needs from the body (ids/numbers/allocations) when acking an op.
 *
 * [Rejected] is a definitive server refusal (no blind retry). Its optional
 * [Rejected.isVersionMismatch] flag drives the pull-then-retry conflict action;
 * [OUTCOME_FINGERPRINT_MISMATCH] and other kinds are carried as message-prefix
 * markers so the taxonomy stays the four shapes the plan pinned.
 */
sealed interface RpcOutcome {
    data class Applied(val body: JsonElement) : RpcOutcome
    data class Duplicate(val body: JsonElement) : RpcOutcome
    data class Rejected(
        val message: String,
        val isVersionMismatch: Boolean = false,
    ) : RpcOutcome
    object Transport : RpcOutcome
}

/**
 * Gate fix (SECONDARY): server-returned `row_version` from a successful
 * conditional/unconditional master upsert. Used by MasterPush/FinancialPush to
 * resync the local entity version in the SAME transaction as the outbox ack, so
 * a crash between server commit and ack re-dedupes and resyncs on retry.
 * A missing/malformed value is null (caller keeps the prior version — no guess).
 */
fun serverRowVersion(body: JsonElement): Long? {
    val obj = body as? JsonObject ?: return null
    val primitive = obj["row_version"] as? JsonPrimitive ?: return null
    if (primitive.isString) return null // postgREST sends a numeric column
    return primitive.content.toLongOrNull()
}

/** Convenience constructor for the engine's optimistic-concurrency conflicts. */
fun versionMismatch(message: String): RpcOutcome.Rejected =
    RpcOutcome.Rejected("$OUTCOME_VERSION_MISMATCH $message", isVersionMismatch = true)

private fun malformed(reason: String): RpcOutcome.Rejected =
    RpcOutcome.Rejected("$OUTCOME_MALFORMED: $reason")

private fun JsonObject.message(): String = listOf("message", "error", "detail", "error_message")
    .firstNotNullOfOrNull { key ->
        (this[key] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
    } ?: OUTCOME_UNEXPECTED

private fun JsonObject.flag(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()

private fun baseOutcome(body: JsonElement?, kind: String, fingerprintAware: Boolean = false): RpcOutcome {
    val obj = body as? JsonObject ?: return malformed("$kind response is not a JSON object")
    val success = obj.flag("success") ?: return malformed("$kind response is missing success flag")
    if (!success) return RpcOutcome.Rejected(obj.message())
    val duplicate = obj.flag("duplicate") ?: false
    if (duplicate) {
        if (fingerprintAware && obj.flag("fingerprint_matches") == false) {
            // Applied 00058 returns duplicate:true with fingerprint_matches:false
            // when a keyed retry carries a different payload. The engine maps
            // this marker to the fingerprint conflict kind (RF1: never double-apply).
            return RpcOutcome.Rejected(
                "$OUTCOME_FINGERPRINT_MISMATCH Invoice fingerprint changed on the server; the original submission was kept.",
            )
        }
        return RpcOutcome.Duplicate(obj)
    }
    return RpcOutcome.Applied(obj)
}

/** create_sales_invoice_v2 / create_sales_invoice duplicate + fingerprint verdict. */
fun invoiceOutcome(body: JsonElement?): RpcOutcome = baseOutcome(body, "invoice", fingerprintAware = true)

/** create_receipt_voucher_v2 duplicate/apply verdict. */
fun receiptOutcome(body: JsonElement?): RpcOutcome = baseOutcome(body, "receipt")

/** create_purchase_order_v2 duplicate/apply verdict. */
fun purchaseOrderOutcome(body: JsonElement?): RpcOutcome = baseOutcome(body, "purchase order")

/** receive_purchase_order_v2 duplicate/apply verdict. */
fun receiveOutcome(body: JsonElement?): RpcOutcome = baseOutcome(body, "receive")

/** record_stock_movement_v2 returns the new stock as a numeric scalar. */
fun movementOutcome(body: JsonElement?): RpcOutcome = when (body) {
    // M1: toDoubleOrNull accepts NaN/Infinity, which applied 00058 rejects.
    is JsonPrimitive if body.content.toBigDecimalOrNull() != null -> RpcOutcome.Applied(body)
    else -> malformed("movement response is not a numeric scalar")
}

/** delete_sales_invoice / delete_receipt_voucher / set_customer_opening_debt. */
fun deleteOutcome(body: JsonElement?): RpcOutcome = baseOutcome(body, "delete")

/**
 * Pure classifier core so tests can exercise it without constructing SDK
 * exceptions. IO/timeout is retryable transport; anything else that carries
 * a message is a definitive server rejection; a blank message is generic.
 */
fun classifyRpcErrorCore(causeIsIo: Boolean, message: String?): RpcOutcome = when {
    causeIsIo -> RpcOutcome.Transport
    message.isNullOrBlank() -> RpcOutcome.Rejected(OUTCOME_UNEXPECTED)
    else -> RpcOutcome.Rejected(extractServerMessage(message))
}

/**
 * M2: an SDK exception message can embed raw JSON (code, message, details,
 * SQLSTATE). Prefer the server `message` field when the whole text parses as
 * a JSON object with one; otherwise use the trimmed raw message.
 */
private fun extractServerMessage(raw: String): String {
    val trimmed = raw.trim()
    val parsed = try {
        Json.parseToJsonElement(trimmed)
    } catch (_: Exception) {
        null
    }
    val serverMessage = (parsed as? JsonObject)?.get("message") as? JsonPrimitive
    return serverMessage?.content?.takeIf { it.isNotBlank() } ?: trimmed
}

/** SDK Throwable -> classifier core adapter used by SupabaseCloudGateway. */
fun classifyRpcError(cause: Throwable): RpcOutcome = classifyRpcErrorCore(
    causeIsIo = cause is IOException || cause is SocketTimeoutException || cause is TimeoutException,
    message = cause.message,
)

/**
 * I3: gateway catch-all sites must rethrow cancellation (including
 * TimeoutCancellationException) instead of turning it into a false Rejected.
 * The rule is unit-testable without constructing a live SDK request.
 */
fun classifySyncFailure(cause: Throwable): RpcOutcome {
    if (cause is CancellationException) throw cause
    return classifyRpcError(cause)
}

/** M3: strict change-log decode — a bad row aborts the pass instead of vanishing. */
fun decodeSyncChange(row: JsonObject): SyncChange {
    fun required(key: String): String =
        (row[key] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Malformed sync_change_log row: missing $key")
    val seq = required("seq").toLongOrNull()
        ?: throw IllegalArgumentException("Malformed sync_change_log row: invalid seq")
    return SyncChange(seq, required("table_name"), required("entity_id"), required("op"))
}