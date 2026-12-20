package com.shoppi.data.cloud.sync

import com.shoppi.data.cloud.CloudCompanySnapshot
import com.shoppi.data.cloud.CloudGateway
import com.shoppi.data.cloud.CloudProfile
import com.shoppi.data.cloud.GatewayAuthResult
import com.shoppi.data.cloud.SyncChange
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * M23 Task 5: scriptable in-memory [CloudGateway] for Room sync tests. Fake only —
 * never talks to Supabase. Every write/read sync method records a [Call] so tests
 * can assert gateway call order (RF1/RF3) and zero-call eligibility pins (RF4).
 */
class FakeSyncGateway : CloudGateway {

    data class Call(val method: String, val args: Map<String, String?>) {
        fun arg(key: String): String? = args[key]
    }

    val calls = mutableListOf<Call>()

    /**
     * Default verdict for every write; override per method via [enqueue].
     * Strict: an unscripted call throws instead of silently applying (M23 T6).
     */
    var defaultOutcome: RpcOutcome? = null

    private val queued = mutableMapOf<String, MutableList<RpcOutcome>>()

    /** Rows returned by [fetchRowsByIds]; keyed by table, value is the full row list. */
    var rowsByTable: (String) -> List<JsonObject> = { emptyList() }

    /** Optional per-call override for fetchRowsByIds (table, ids) -> rows. */
    var rowsFor: (String, List<String>) -> List<JsonObject> = { table, _ -> rowsByTable(table) }

    /** Throw from a named write method (cancellation pin). */
    var throwOn: (String) -> Throwable? = { null }

    /**
     * Gate fix (SECONDARY regression): when true, [upsertMaster] simulates
     * 00058's trigger-bumped row_version. Conditional upserts with a stale
     * expected version fail as versionMismatch; a match bumps the tracked
     * version and returns it in the applied row. Off by default so existing
     * scripted tests keep their exact verdicts.
     */
    var simulateServerVersions: Boolean = false
    /** "$table:$id" -> server row_version; seed with the imported value. */
    val serverVersions: MutableMap<String, Long> = mutableMapOf()

    fun enqueue(method: String, vararg outcomes: RpcOutcome) {
        queued.getOrPut(method) { mutableListOf() }.addAll(outcomes)
    }

    private fun record(method: String, vararg args: Pair<String, String?>): Call {
        val call = Call(method, args.toMap())
        calls.add(call)
        return call
    }

    private fun verdict(method: String): RpcOutcome {
        throwOn(method)?.let { throw it }
        val list = queued[method]
        if (!list.isNullOrEmpty()) return list.removeAt(0)
        return defaultOutcome ?: throw IllegalStateException("Unscripted gateway call: $method")
    }

    // ---- auth/download surface: inert by default; Wave #4 relink test scripts these ----

    var authResult: GatewayAuthResult = GatewayAuthResult.InvalidCredentials
    var profileResult: CloudProfile? = null
    var companySnapshotResult: CloudCompanySnapshot? = null
    var companyByIdCalls: Int = 0

    override suspend fun signInWithPassword(email: String, password: String): GatewayAuthResult =
        authResult

    override suspend fun signInWithGoogleIdToken(idToken: String): GatewayAuthResult =
        GatewayAuthResult.InvalidCredentials

    override suspend fun fetchProfileAndCompany(authUserId: String): Pair<CloudProfile?, CloudCompanySnapshot?> =
        profileResult to companySnapshotResult

    override suspend fun isMaintenanceMode(): Boolean = false
    override suspend fun currentUserEmail(): String? = null
    override suspend fun revokeSession() = Unit
    /** Scripted COMPLETE-snapshot download for SnapshotRepairRoomTest. */
    var companyRow: JsonObject? = null
    var pageFor: (String, Int) -> List<JsonObject> = { _, _ -> emptyList() }
    var countFor: (String) -> Int = { 0 }

    override suspend fun fetchCompanyById(companyId: String): JsonObject? {
        companyByIdCalls++
        return companyRow
    }
    override suspend fun fetchPage(table: String, companyId: String, from: Int, to: Int): List<JsonObject> =
        pageFor(table, from)
    override suspend fun fetchCount(table: String, companyId: String): Int = countFor(table)

    // ---- M23 write/read surface ----

    override suspend fun upsertMaster(table: String, row: JsonObject, expectedVersion: Long?): RpcOutcome {
        record("upsertMaster", "table" to table, "row" to row.toString(), "expectedVersion" to expectedVersion?.toString())
        if (!simulateServerVersions) return verdict("upsertMaster")
        val id = listOf("id", "preset_key").firstNotNullOfOrNull { key ->
            (row[key] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
        } ?: return verdict("upsertMaster")
        val mapKey = "$table:$id"
        val tracked = serverVersions[mapKey] ?: 1L
        if (expectedVersion != null && expectedVersion != tracked) {
            return versionMismatch("row_version mismatch for $table $id")
        }
        val bumped = tracked + 1
        serverVersions[mapKey] = bumped
        return RpcOutcome.Applied(JsonObject(mapOf("row_version" to JsonPrimitive(bumped))))
    }

    override suspend fun deleteMasterRow(table: String, id: String, expectedVersion: Long?): RpcOutcome {
        record("deleteMasterRow", "table" to table, "id" to id, "expectedVersion" to expectedVersion?.toString())
        return verdict("deleteMasterRow")
    }

    override suspend fun createInvoiceV2(
        payload: JsonObject, items: JsonArray, idempotencyKey: String, clientInvoiceId: String,
    ): RpcOutcome {
        record("createInvoiceV2", "key" to idempotencyKey, "clientId" to clientInvoiceId)
        return verdict("createInvoiceV2")
    }

    override suspend fun deleteInvoiceRpc(invoiceId: String): RpcOutcome {
        record("deleteInvoiceRpc", "id" to invoiceId)
        return verdict("deleteInvoiceRpc")
    }

    override suspend fun createReceiptV2(
        payload: JsonObject, idempotencyKey: String, clientVoucherId: String,
    ): RpcOutcome {
        record("createReceiptV2", "key" to idempotencyKey, "clientId" to clientVoucherId)
        return verdict("createReceiptV2")
    }

    override suspend fun deleteReceiptRpc(voucherId: String): RpcOutcome {
        record("deleteReceiptRpc", "id" to voucherId)
        return verdict("deleteReceiptRpc")
    }

    override suspend fun setOpeningDebt(
        partyId: String, amountRupees: String, dateIso: String, note: String?,
    ): RpcOutcome {
        record("setOpeningDebt", "partyId" to partyId, "amount" to amountRupees, "date" to dateIso, "note" to note)
        return verdict("setOpeningDebt")
    }

    override suspend fun createPurchaseOrderV2(
        payload: JsonObject, items: JsonArray, idempotencyKey: String, clientPoId: String,
    ): RpcOutcome {
        record("createPurchaseOrderV2", "key" to idempotencyKey, "clientId" to clientPoId)
        return verdict("createPurchaseOrderV2")
    }

    override suspend fun updatePurchaseOrderRpc(poId: String, payload: JsonObject, items: JsonArray): RpcOutcome {
        record("updatePurchaseOrderRpc", "id" to poId)
        return verdict("updatePurchaseOrderRpc")
    }

    override suspend fun cancelPurchaseOrderRpc(poId: String): RpcOutcome {
        record("cancelPurchaseOrderRpc", "id" to poId)
        return verdict("cancelPurchaseOrderRpc")
    }

    override suspend fun receivePurchaseOrderV2(
        poId: String, items: JsonArray, idempotencyKey: String, notes: String?, clientReceiptId: String,
    ): RpcOutcome {
        record("receivePurchaseOrderV2", "id" to poId, "clientId" to clientReceiptId)
        return verdict("receivePurchaseOrderV2")
    }

    override suspend fun recordMovementV2(call: PushPayloads.MovementCall): RpcOutcome {
        record("recordMovementV2", "itemId" to call.itemId, "ref" to call.clientRef, "mid" to call.clientMovementId)
        return verdict("recordMovementV2")
    }

    override suspend fun fetchChangeLog(companyId: String, afterSeq: Long, limit: Int): List<SyncChange> {
        record("fetchChangeLog", "companyId" to companyId, "afterSeq" to afterSeq.toString())
        return changeLog.filter { it.seq > afterSeq }.sortedBy { it.seq }.take(limit)
    }

    override suspend fun fetchRowsByIds(
        table: String, companyId: String, ids: List<String>, idColumn: String,
    ): List<JsonObject> {
        record("fetchRowsByIds", "table" to table, "companyId" to companyId, "ids" to ids.joinToString(","), "idColumn" to idColumn)
        return rowsFor(table, ids)
    }

    override suspend fun minChangeSeq(companyId: String): Long? {
        record("minChangeSeq", "companyId" to companyId)
        return minSeq
    }

    /** Scripted change-log head for bootstrap/repair (fake only). */
    var maxSeq: Long = 0L

    /** Scripted lowest change-log seq; null = empty log. */
    var minSeq: Long? = null

    /** Scripted change-log rows consumed by [fetchChangeLog]; paged by afterSeq. */
    var changeLog: List<SyncChange> = emptyList()

    override suspend fun maxChangeSeq(companyId: String): Long {
        record("maxChangeSeq", "companyId" to companyId)
        return maxSeq
    }
}

/** Json helpers shared by sync tests (kept here to avoid duplication). */
internal fun json(text: String): JsonObject = kotlinx.serialization.json.Json.parseToJsonElement(text) as JsonObject

internal fun stringField(row: JsonObject, key: String): String? =
    (row[key] as? JsonPrimitive)?.content
