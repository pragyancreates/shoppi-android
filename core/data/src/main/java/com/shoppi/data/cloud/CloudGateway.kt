package com.shoppi.data.cloud

import com.shoppi.data.cloud.sync.PushPayloads
import com.shoppi.data.cloud.sync.RpcOutcome
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * Transport seam for Supabase Auth + PostgREST (M22 T2). SDK types are kept
 * behind [SupabaseCloudGateway]; callers only see these plain models/results.
 *
 * Web truth for the profile/company fetch:
 * `src/hooks/useRoleSession.ts:315-331` (user_profiles by auth uid, mandatory
 * company_id, sign-out on missing profile/company).
 */
interface CloudGateway {

    suspend fun signInWithPassword(email: String, password: String): GatewayAuthResult

    /**
     * M22 T8: native Google sign-in. The ID token comes from Credential
     * Manager in the cloud feature module, never from this module. Same
     * auth-result mapping as signInWithPassword so the repository shares one
     * post-auth pipeline for both providers.
     */
    suspend fun signInWithGoogleIdToken(idToken: String): GatewayAuthResult

    suspend fun fetchProfileAndCompany(authUserId: String): Pair<CloudProfile?, CloudCompanySnapshot?>

    /** RPC `get_app_access_status`; may throw — the repository fails open. */
    suspend fun isMaintenanceMode(): Boolean

    /** Narrow, display-only read of the SDK current user's email (no password). */
    suspend fun currentUserEmail(): String?

    suspend fun revokeSession()

    // ---- M22 Task 3: paged, deterministic read seam for the downloader ----

    /**
     * One company row by primary key (`companies.id`), whole row via `select=*`.
     * Null when the row is absent — the downloader fails closed rather than
     * synthesizing a company (spec §6.6).
     */
    suspend fun fetchCompanyById(companyId: String): JsonObject?

    /**
     * Inclusive PostgREST range `[from, to]` of rows for a company-scoped
     * table. Rows are ordered deterministically (by `id`, or by `preset_key`
     * for `company_presets`, which has no `id`). The downloader owns the
     * 1000-row paging loop (web `fetchAllRows` parity); this seam only moves
     * one page of raw rows.
     */
    suspend fun fetchPage(table: String, companyId: String, from: Int, to: Int): List<JsonObject>

    /**
     * Exact PostgREST count (`Prefer: count=exact`) for a company-scoped
     * table. Uses `select=*` — `company_presets` has no selectable `id` (T1
     * incident 3) and is not counted here anyway.
     */
    suspend fun fetchCount(table: String, companyId: String): Int

    // ---- M23 Task 4: two-way sync write surface (applied 00058 contract) ----

    /** Unconditional upsert when expectedVersion is null; otherwise a version-guarded update. */
    suspend fun upsertMaster(table: String, row: JsonObject, expectedVersion: Long?): RpcOutcome

    /** Mirror of [upsertMaster] for a deleted master row (company-presets key by preset_key). */
    suspend fun deleteMasterRow(table: String, id: String, expectedVersion: Long?): RpcOutcome

    /** p_items is a JSONB ARRAY per 00043, hence JsonArray (plan's JsonObject was imprecise). */
    suspend fun createInvoiceV2(
        payload: JsonObject,
        items: JsonArray,
        idempotencyKey: String,
        clientInvoiceId: String,
    ): RpcOutcome

    suspend fun deleteInvoiceRpc(invoiceId: String): RpcOutcome

    suspend fun createReceiptV2(
        payload: JsonObject,
        idempotencyKey: String,
        clientVoucherId: String,
    ): RpcOutcome

    suspend fun deleteReceiptRpc(voucherId: String): RpcOutcome

    suspend fun setOpeningDebt(
        partyId: String,
        amountRupees: String,
        dateIso: String,
        note: String?,
    ): RpcOutcome

    suspend fun createPurchaseOrderV2(
        payload: JsonObject,
        items: JsonArray,
        idempotencyKey: String,
        clientPoId: String,
    ): RpcOutcome

    /** v1 update_purchase_order is reused; line ids are carried in the items array. */
    suspend fun updatePurchaseOrderRpc(poId: String, payload: JsonObject, items: JsonArray): RpcOutcome

    suspend fun cancelPurchaseOrderRpc(poId: String): RpcOutcome

    suspend fun receivePurchaseOrderV2(
        poId: String,
        items: JsonArray,
        idempotencyKey: String,
        notes: String?,
        clientReceiptId: String,
    ): RpcOutcome

    /** Scalar params of record_stock_movement_v2; p_client_ref is the idempotency carrier. */
    suspend fun recordMovementV2(call: PushPayloads.MovementCall): RpcOutcome

    suspend fun fetchChangeLog(companyId: String, afterSeq: Long, limit: Int): List<SyncChange>

    suspend fun fetchRowsByIds(
        table: String,
        companyId: String,
        ids: List<String>,
        idColumn: String = "id",
    ): List<JsonObject>

    /** Lowest change-log seq for a company, or null when the log has no rows (retention probe). */
    suspend fun minChangeSeq(companyId: String): Long?

    /**
     * Highest change-log seq for a company, or 0 when the log is empty. Task 7
     * uses this to set the cursor at import bootstrap and after a snapshot repair
     * WITHOUT replaying the log (the snapshot already captured that state).
     */
    suspend fun maxChangeSeq(companyId: String): Long
}

/** Authenticated profile row (web `user_profiles` by auth uid). */
data class CloudProfile(
    val authUserId: String,
    val companyId: String,
    val username: String,
    val email: String?,
    val fullName: String?,
    val role: String,
)

/** The profile's company row, reduced to what sign-in/detection needs. */
data class CloudCompanySnapshot(
    val id: String,
    val name: String,
    val status: String,
    val onboardingCompletedAtEpochMs: Long?,
    val shopType: String?,
)

/**
 * Only auth-rejection and transport outcomes cross the seam; concrete SDK
 * exceptions never do. [TransportError] includes IO/offline and any unexpected
 * server-side failure, which the repository surfaces as a network error.
 */
sealed interface GatewayAuthResult {
    /** Carries the auth uid so the repository can fetch the profile by uid. */
    data class Success(val authUserId: String) : GatewayAuthResult
    data object InvalidCredentials : GatewayAuthResult
    data class TransportError(val cause: Throwable) : GatewayAuthResult
}
