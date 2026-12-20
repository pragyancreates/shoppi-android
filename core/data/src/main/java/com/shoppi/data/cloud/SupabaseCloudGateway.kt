package com.shoppi.data.cloud

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.SignOutScope
import io.github.jan.supabase.auth.exception.AuthRestException
import io.github.jan.supabase.auth.providers.Google
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.providers.builtin.IDToken
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Count
import io.github.jan.supabase.postgrest.query.Order
import com.shoppi.data.cloud.sync.PushPayloads
import com.shoppi.data.cloud.sync.RpcOutcome

import com.shoppi.data.cloud.sync.classifySyncFailure
import com.shoppi.data.cloud.sync.decodeSyncChange
import com.shoppi.data.cloud.sync.deleteOutcome
import com.shoppi.data.cloud.sync.invoiceOutcome
import com.shoppi.data.cloud.sync.movementOutcome
import com.shoppi.data.cloud.sync.purchaseOrderOutcome
import com.shoppi.data.cloud.sync.receiveOutcome
import com.shoppi.data.cloud.sync.receiptOutcome
import com.shoppi.data.cloud.sync.versionMismatch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import kotlin.time.Instant

/**
 * supabase-kt 3.9.0 implementation of [CloudGateway] (M22 T2).
 *
 * Built only when [CloudConfig.isConfigured] is true (fail-closed, spec §6.1).
 * Auth persistence uses [EncryptedSessionManager] and [EncryptedCodeVerifierCache]
 * — the SDK's plaintext `SettingsSessionManager` / `SettingsCodeVerifierCache`
 * defaults are explicitly overridden on Android.
 *
 * Web parity: `src/hooks/useRoleSession.ts:282-350` (email/password sign-in,
 * profile+company mandatory); `src/lib/company-settings.ts:113-122` and
 * `src/lib/role-mapping.ts:59-80` (company columns `name`, `status`,
 * `shop_type`, `onboarding_completed_at`); maintenance RPC per migration 00036.
 */
class SupabaseCloudGateway(
    private val config: CloudConfig,
    sessionStore: CloudSessionStore,
) : CloudGateway {

    private val client: SupabaseClient = createSupabaseClient(
        supabaseUrl = config.url,
        supabaseKey = config.anonKey,
    ) {
        install(Auth) {
            sessionManager = EncryptedSessionManager(
                sessionStore.forKey(CloudSessionStore.KEY_CLOUD_SESSION),
            )
            codeVerifierCache = EncryptedCodeVerifierCache(
                sessionStore.forKey(CloudSessionStore.KEY_PKCE_VERIFIER),
            )
            autoLoadFromStorage = true
            autoSaveToStorage = true
            alwaysAutoRefresh = true
        }
        install(Postgrest)
    }

    override suspend fun signInWithPassword(email: String, password: String): GatewayAuthResult =
        try {
            client.auth.signInWith(Email) {
                this.email = email
                this.password = password
            }
            GatewayAuthResult.Success(currentAuthUserId())
        } catch (e: AuthRestException) {
            // Wrong password / unknown email / unconfirmed email: web shows one
            // generic credentials error (useRoleSession.ts:303-313), no enumeration.
            GatewayAuthResult.InvalidCredentials
        } catch (e: IOException) {
            GatewayAuthResult.TransportError(e)
        } catch (e: Exception) {
            GatewayAuthResult.TransportError(e)
        }

    override suspend fun signInWithGoogleIdToken(idToken: String): GatewayAuthResult =
        try {
            // Native Google path: the system credential picker returns an ID
            // token; Supabase exchanges it with provider=google (docs 3.9.0).
            // Account selection is owned by Credential Manager in the feature
            // module, so no OAuth prompt parameter is needed here.
            client.auth.signInWith(IDToken) {
                this.idToken = idToken
                this.provider = Google
            }
            GatewayAuthResult.Success(currentAuthUserId())
        } catch (e: AuthRestException) {
            GatewayAuthResult.InvalidCredentials
        } catch (e: IOException) {
            GatewayAuthResult.TransportError(e)
        } catch (e: Exception) {
            GatewayAuthResult.TransportError(e)
        }

    /** signInWith returns Unit; the auth uid lives on the session. */
    private suspend fun currentAuthUserId(): String =
        client.auth.currentUserOrNull()?.id
            ?: client.auth.retrieveUserForCurrentSession().id

    override suspend fun fetchProfileAndCompany(authUserId: String): Pair<CloudProfile?, CloudCompanySnapshot?> {
        val profileRows = client.from("user_profiles")
            .select(
                columns = Columns.list("id", "company_id", "username", "email", "full_name", "role"),
            ) {
                filter { eq("id", authUserId) }
            }
            .decodeList<JsonObject>()
        val row = profileRows.firstOrNull() ?: return null to null

        val companyId = row.string("company_id") ?: return null to null
        val profile = CloudProfile(
            authUserId = row.string("id") ?: authUserId,
            companyId = companyId,
            username = row.string("username") ?: "",
            email = row.string("email"),
            fullName = row.string("full_name"),
            role = row.string("role") ?: "",
        )

        val companyRows = client.from("companies")
            .select(
                columns = Columns.list("id", "name", "status", "onboarding_completed_at", "shop_type"),
            ) {
                filter { eq("id", companyId) }
            }
            .decodeList<JsonObject>()
        val companyRow = companyRows.firstOrNull() ?: return profile to null
        val company = CloudCompanySnapshot(
            id = companyRow.string("id") ?: companyId,
            name = companyRow.string("name") ?: "",
            status = companyRow.string("status") ?: "active",
            onboardingCompletedAtEpochMs = companyRow.string("onboarding_completed_at")?.let(::toEpochMillisOrNull),
            shopType = companyRow.string("shop_type"),
        )
        return profile to company
    }

    override suspend fun isMaintenanceMode(): Boolean {
        val status = client.postgrest.rpc("get_app_access_status").decodeSingle<JsonObject>()
        return status["maintenance_mode"]?.jsonPrimitive?.boolean ?: false
    }

    override suspend fun currentUserEmail(): String? = try {
        client.auth.currentUserOrNull()?.email
    } catch (_: Exception) {
        // Display-only accessor: no session or a transient SDK failure is
        // simply "email not available"; the block still shows company/status.
        null
    }

    override suspend fun revokeSession() {
        // C7: GLOBAL revokes the server session; the repository clears local
        // storage regardless of the outcome. Default LOCAL would not revoke.
        client.auth.signOut(scope = SignOutScope.GLOBAL)
    }

    // ---- M22 Task 3: paged reads (web fetchAllRows parity, §6.6) ----

    override suspend fun fetchCompanyById(companyId: String): JsonObject? =
        client.from("companies")
            .select(columns = Columns.ALL) { filter { eq("id", companyId) } }
            .decodeList<JsonObject>()
            .firstOrNull()

    override suspend fun fetchPage(table: String, companyId: String, from: Int, to: Int): List<JsonObject> =
        client.from(table)
            .select(columns = Columns.ALL) {
                filter { eq("company_id", companyId) }
                // Deterministic order so successive ranges never duplicate or
                // skip a row. company_presets has no id (T1 incident 3).
                order(column = if (table == "company_presets") "preset_key" else "id", order = Order.ASCENDING)
                range(from.toLong()..to.toLong())
            }
            .decodeList<JsonObject>()

    override suspend fun fetchCount(table: String, companyId: String): Int =
        client.from(table)
            .select(columns = Columns.ALL) {
                filter { eq("company_id", companyId) }
                limit(0L)
                count(Count.EXACT)
            }
            .countOrNull()?.toInt() ?: 0

    // ---- M23 Task 4: master writes + v2 RPCs + change-log reads ----

    override suspend fun upsertMaster(table: String, row: JsonObject, expectedVersion: Long?): RpcOutcome =
        try {
            if (expectedVersion == null) {
                // Prefer: resolution=merge-duplicates (ignoreDuplicates=false)
                // with return=representation. Client id is the PK/conflict key.
                val written = client.from(table).upsert(JsonArray(listOf(row))) {
                    ignoreDuplicates = false
                    select()
                }.decodeSingleOrNull<JsonObject>()
                RpcOutcome.Applied(written ?: row)
            } else {
                // I4: mirror deleteMasterRow — company_presets has no id column.
                val idColumn = PushPayloads.masterIdColumn(table)
                val key = row.key(idColumn)
                val updated = client.from(table).update(row) {
                    select()
                    filter {
                        eq(idColumn, key)
                        eq("row_version", expectedVersion)
                    }
                }.decodeList<JsonObject>()
                if (updated.isEmpty()) {
                    versionMismatch("row_version mismatch for $table $key")
                } else {
                    RpcOutcome.Applied(updated.first())
                }
            }
        } catch (cause: Throwable) {
            // I3: classifySyncFailure rethrows CancellationException first.
            classifySyncFailure(cause)
        }

    override suspend fun deleteMasterRow(table: String, id: String, expectedVersion: Long?): RpcOutcome =
        try {
            val idColumn = PushPayloads.masterIdColumn(table)
            if (expectedVersion == null) {
                client.from(table).delete {
                    filter { eq(idColumn, id) }
                }
                RpcOutcome.Applied(JsonObject(emptyMap()))
            } else {
                val deleted = client.from(table).delete {
                    select()
                    filter {
                        eq(idColumn, id)
                        eq("row_version", expectedVersion)
                    }
                }.decodeList<JsonObject>()
                if (deleted.isEmpty()) versionMismatch("row_version mismatch for $table $id")
                else RpcOutcome.Applied(deleted.first())
            }
        } catch (cause: Throwable) {
            // I3: classifySyncFailure rethrows CancellationException first.
            classifySyncFailure(cause)
        }

    override suspend fun createInvoiceV2(
        payload: JsonObject,
        items: JsonArray,
        idempotencyKey: String,
        clientInvoiceId: String,
    ): RpcOutcome = rpcOutcome("create_sales_invoice_v2", buildJsonObject {
        put("p_invoice", payload)
        put("p_items", items)
        put("p_idempotency_key", idempotencyKey)
        put("p_client_invoice_id", clientInvoiceId)
    }, ::invoiceOutcome)

    override suspend fun deleteInvoiceRpc(invoiceId: String): RpcOutcome =
        rpcOutcome("delete_sales_invoice", buildJsonObject {
            put("p_invoice_id", invoiceId)
        }, ::deleteOutcome)

    override suspend fun createReceiptV2(
        payload: JsonObject,
        idempotencyKey: String,
        clientVoucherId: String,
    ): RpcOutcome = rpcOutcome("create_receipt_voucher_v2", buildJsonObject {
        put("p_receipt", payload)
        put("p_idempotency_key", idempotencyKey)
        put("p_client_voucher_id", clientVoucherId)
    }, ::receiptOutcome)

    override suspend fun deleteReceiptRpc(voucherId: String): RpcOutcome =
        rpcOutcome("delete_receipt_voucher", buildJsonObject {
            put("p_voucher_id", voucherId)
        }, ::deleteOutcome)

    override suspend fun setOpeningDebt(
        partyId: String,
        amountRupees: String,
        dateIso: String,
        note: String?,
    ): RpcOutcome = rpcOutcome("set_customer_opening_debt", buildJsonObject {
        put("p_party_id", partyId)
        put("p_amount", amountRupees)
        put("p_date", dateIso)
        put("p_note", nullable(note))
    }, ::deleteOutcome)

    override suspend fun createPurchaseOrderV2(
        payload: JsonObject,
        items: JsonArray,
        idempotencyKey: String,
        clientPoId: String,
    ): RpcOutcome = rpcOutcome("create_purchase_order_v2", buildJsonObject {
        put("p_order", payload)
        put("p_items", items)
        put("p_idempotency_key", idempotencyKey)
        put("p_client_po_id", clientPoId)
    }, ::purchaseOrderOutcome)

    override suspend fun updatePurchaseOrderRpc(
        poId: String,
        payload: JsonObject,
        items: JsonArray,
    ): RpcOutcome = rpcOutcome("update_purchase_order", buildJsonObject {
        put("p_po_id", poId)
        put("p_order", payload)
        put("p_items", items)
    }, ::purchaseOrderOutcome)

    override suspend fun cancelPurchaseOrderRpc(poId: String): RpcOutcome =
        rpcOutcome("cancel_purchase_order", buildJsonObject {
            put("p_po_id", poId)
        }, ::deleteOutcome)

    override suspend fun receivePurchaseOrderV2(
        poId: String,
        items: JsonArray,
        idempotencyKey: String,
        notes: String?,
        clientReceiptId: String,
    ): RpcOutcome = rpcOutcome("receive_purchase_order_v2", buildJsonObject {
        put("p_po_id", poId)
        put("p_items", items)
        put("p_idempotency_key", idempotencyKey)
        put("p_notes", nullable(notes))
        put("p_client_receipt_id", clientReceiptId)
    }, ::receiveOutcome)

    override suspend fun recordMovementV2(call: PushPayloads.MovementCall): RpcOutcome =
        rpcOutcome("record_stock_movement_v2", buildJsonObject {
            put("p_item_id", call.itemId)
            put("p_movement_type", call.movementType)
            put("p_quantity", call.quantity)
            put("p_notes", nullable(call.notes))
            put("p_client_ref", call.clientRef)
            put("p_client_movement_id", nullable(call.clientMovementId))
        }, ::movementOutcome)

    override suspend fun fetchChangeLog(companyId: String, afterSeq: Long, limit: Int): List<SyncChange> =
        client.from("sync_change_log")
            .select(columns = Columns.list("seq", "table_name", "entity_id", "op")) {
                filter {
                    eq("company_id", companyId)
                    gt("seq", afterSeq)
                }
                order("seq", Order.ASCENDING)
                limit(limit.toLong())
            }
            .decodeList<JsonObject>()
            // M3: strict decode — a malformed row propagates so the caller
            // aborts the pass without advancing the cursor past a hidden gap.
            .map(::decodeSyncChange)

    override suspend fun fetchRowsByIds(
        table: String,
        companyId: String,
        ids: List<String>,
        idColumn: String,
    ): List<JsonObject> {
        if (ids.isEmpty()) return emptyList()
        val rows = mutableListOf<JsonObject>()
        for (chunk in fetchRowsChunks(ids)) {
            rows += client.from(table)
                .select(columns = Columns.ALL) {
                    filter {
                        // Wave #5: companies has no company_id column; match by id only.
                        if (tableFiltersByCompany(table)) eq("company_id", companyId)
                        isIn(idColumn, chunk)
                    }
                }
                .decodeList<JsonObject>()
        }
        return rows
    }

    override suspend fun minChangeSeq(companyId: String): Long? =
        client.from("sync_change_log")
            .select(columns = Columns.list("seq")) {
                filter { eq("company_id", companyId) }
                order("seq", Order.ASCENDING)
                limit(1L)
            }
            .decodeList<JsonObject>()
            .firstOrNull()
            ?.let { it["seq"]?.asLong() }

    override suspend fun maxChangeSeq(companyId: String): Long =
        client.from("sync_change_log")
            .select(columns = Columns.list("seq")) {
                filter { eq("company_id", companyId) }
                order("seq", Order.DESCENDING)
                limit(1L)
            }
            .decodeList<JsonObject>()
            .firstOrNull()
            ?.let { it["seq"]?.asLong() } ?: 0L

    /** One rpc() wrapper: decode to JsonElement (object or scalar) then pure parser. */
    private suspend fun rpcOutcome(
        function: String,
        params: JsonObject,
        parse: (JsonElement?) -> RpcOutcome,
    ): RpcOutcome = try {
        parse(client.postgrest.rpc(function, params).decodeAsOrNull<JsonElement>())
    } catch (cause: Throwable) {
        // I3: cancellation must escape, never become a false Rejected.
        classifySyncFailure(cause)
    }

    private fun nullable(value: String?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull

    private fun JsonObjectBuilder.put(key: String, value: String) {
        put(key, JsonPrimitive(value))
    }

    private fun JsonObjectBuilder.put(key: String, value: Long) {
        put(key, JsonPrimitive(value))
    }

    private fun JsonObject.key(name: String): String = this[name]?.asText() ?: ""

    private fun JsonElement.asText(): String? = (this as? JsonPrimitive)?.content?.takeIf { it.isNotEmpty() }

    private fun JsonElement.asLong(): Long? = asText()?.toLongOrNull()
    private fun toEpochMillisOrNull(value: String): Long? = try {
        Instant.parse(value).toEpochMilliseconds()
    } catch (_: Exception) {
        null
    }

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }
}
