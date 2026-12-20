package com.shoppi.data.cloud.sync

import com.shoppi.data.cloud.CloudSessionStore
import com.shoppi.data.sync.SyncStateKeys
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.dao.SyncStateDao
import com.shoppi.database.entity.SyncOutboxEntity

/**
 * M23 Task 9 read model for the Settings sync status block and conflict report.
 * All values are derived from sync_state + the outbox; no cloud/network call and
 * no live entity object ever enters UI state.
 */
data class SyncStatusSnapshot(
    val linkedCompanyName: String?,
    val lastSyncAtMillis: Long?,
    val lastResult: String?,
    val pendingCount: Int,
    val conflictCount: Int,
    val suspended: Boolean,
)

data class SyncReportRow(
    val opId: String,
    val entityType: String,
    val entityId: String,
    val title: String,
    val message: String,
    val createdAtMillis: Long,
)

/** Kind is derived from the verbatim server error the engine persisted. */
enum class SyncConflictKind { FINGERPRINT, POST_PUSH_EDIT, INVOICE_NUMBER, VERSION, OTHER }

/** Exact 00058 refusal shape: "Invoice number % is already in use. Refresh…". */
internal const val INVOICE_NUMBER_COLLISION_MARKER = "is already in use"

fun classifySyncConflict(message: String?): SyncConflictKind {
    val text = message.orEmpty()
    return when {
        text.contains(OUTCOME_FINGERPRINT_MISMATCH) -> SyncConflictKind.FINGERPRINT
        text.contains(OUTCOME_POST_PUSH_EDIT) -> SyncConflictKind.POST_PUSH_EDIT
        text.contains(OUTCOME_VERSION_MISMATCH) -> SyncConflictKind.VERSION
        text.contains(INVOICE_NUMBER_COLLISION_MARKER) &&
            text.contains("invoice number", ignoreCase = true) -> SyncConflictKind.INVOICE_NUMBER
        else -> SyncConflictKind.OTHER
    }
}

/** Entity-title seam; a null/blank result means "use the id fallback". */
fun interface SyncEntityTitleReader {
    suspend fun title(entityType: String, entityId: String): String?
}

class SyncStatusProvider(
    private val syncStateDao: SyncStateDao,
    private val outboxDao: SyncOutboxDao,
    private val titleReader: SyncEntityTitleReader,
) {
    suspend fun snapshot(): SyncStatusSnapshot {
        suspend fun get(key: String): String? = syncStateDao.getByKey(key)?.value
        val lastPull = get(SyncStateKeys.SYNC_LAST_PULL_AT)?.toLongOrNull()?.takeIf { it > 0L }
        val lastPush = get(SyncStateKeys.SYNC_LAST_PUSH_AT)?.toLongOrNull()?.takeIf { it > 0L }
        val status = get(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS)?.trim()?.lowercase()
        val companyId = get(CloudSessionStore.KEY_CLOUD_COMPANY_ID)
        val companyName = companyId?.takeIf { it.isNotBlank() }?.let {
            try { titleReader.title("company", it) } catch (_: Exception) { null }
        }
        return SyncStatusSnapshot(
            linkedCompanyName = companyName?.takeIf { it.isNotBlank() },
            lastSyncAtMillis = listOfNotNull(lastPull, lastPush).maxOrNull(),
            lastResult = get(SyncStateKeys.SYNC_LAST_RESULT)?.takeIf { it.isNotBlank() },
            pendingCount = outboxDao.countPending(),
            conflictCount = outboxDao.conflicts().size,
            suspended = status == "suspended" || status == "archived",
        )
    }

    suspend fun conflicts(): List<SyncReportRow> {
        val rows = mutableListOf<SyncReportRow>()
        for (op in outboxDao.conflicts()) rows += op.toRow()
        return rows
    }

    private suspend fun SyncOutboxEntity.toRow(): SyncReportRow {
        val resolved = try { titleReader.title(entityType, entityId) } catch (_: Exception) { null }
        return SyncReportRow(
            opId = opId,
            entityType = entityType,
            entityId = entityId,
            title = resolved?.takeIf { it.isNotBlank() }
                ?: "$entityType ${entityId.take(FALLBACK_ID_LENGTH)}",
            message = error.orEmpty(),
            createdAtMillis = createdAt,
        )
    }

    companion object {
        const val FALLBACK_ID_LENGTH = 8
    }
}

/**
 * Production title reader over the existing DAOs. Every lookup is defensive:
 * a missing row or a DAO fault falls back to "<Type> <first8 of id>" instead of
 * throwing, so a conflict report can never crash the Settings screen.
 */
class ProductionSyncEntityTitleReader(
    private val database: suspend () -> ShoppiDatabase,
    private val linkCompanyId: suspend () -> String?,
) : SyncEntityTitleReader {
    override suspend fun title(entityType: String, entityId: String): String? = try {
        val db = database()
        when (entityType.lowercase()) {
            "company", "companies" -> db.companyDao().getById(entityId)?.name
            "category", "categories" -> db.categoryDao().getById(entityId)?.name
            "party", "parties" -> db.partyDao().getById(entityId)?.name
            "stock_item", "stock_items" -> db.stockItemDao().getById(entityId)?.name
            "company_preset", "company_presets" ->
                linkCompanyId()?.let { db.companyPresetDao().getByKey(it, entityId)?.presetKey }
            "company_custom_preset", "company_custom_presets" ->
                db.companyCustomPresetDao().getById(entityId)?.label
            "user", "user_profiles" -> db.localUserDao().getById(entityId)?.displayName
            "invoice", "invoices" ->
                linkCompanyId()?.let { db.invoiceDao().getById(it, entityId)?.invoiceNo }
            "receipt", "receipts" ->
                linkCompanyId()?.let { db.receiptDao().getById(it, entityId)?.receiptNo }
            "purchase_order", "purchase_orders" ->
                linkCompanyId()?.let { db.purchaseOrderDao().getById(it, entityId)?.poNumber }
            else -> null
        }
    } catch (_: Exception) {
        null
    }
}