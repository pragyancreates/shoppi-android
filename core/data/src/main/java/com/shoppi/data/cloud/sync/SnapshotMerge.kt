package com.shoppi.data.cloud.sync

import com.shoppi.data.cloud.CloudCategoryDto
import com.shoppi.data.cloud.CloudCompanyDto
import com.shoppi.data.cloud.CloudCompanyPresetDto
import com.shoppi.data.cloud.CloudCustomPresetDto
import com.shoppi.data.cloud.CloudDownload
import com.shoppi.data.cloud.CloudDownloader
import com.shoppi.data.cloud.CloudGateway
import com.shoppi.data.cloud.CloudImportMapper
import com.shoppi.data.cloud.CloudInvoiceDto
import com.shoppi.data.cloud.CloudInvoiceItemDto
import com.shoppi.data.cloud.CloudInvoiceSerialDto
import com.shoppi.data.cloud.CloudItemDto
import com.shoppi.data.cloud.CloudPartyDto
import com.shoppi.data.cloud.CloudProfileDto
import com.shoppi.data.cloud.CloudPurchaseOrderDto
import com.shoppi.data.cloud.CloudPurchaseOrderItemDto
import com.shoppi.data.cloud.CloudPurchaseOrderReceiptDto
import com.shoppi.data.cloud.CloudPurchaseOrderReceiptItemDto
import com.shoppi.data.cloud.CloudReceiptAllocationDto
import com.shoppi.data.cloud.CloudStockMovementDto
import com.shoppi.data.cloud.CloudVoucherDto
import com.shoppi.data.cloud.CloudSessionStore
import com.shoppi.data.cloud.cloudJson
import com.shoppi.data.sync.SyncStateKeys
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.dao.SyncStateDao
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Local write seam for pull. Production Room impl is T8 wiring; JVM/Room tests
 * supply their own (using DAOs + withTransaction, reusing T6's inTransaction
 * pattern). All applies are per-entity atomic; [inTransaction] wraps a batch.
 */
interface MergeWriter {
    suspend fun <T> inTransaction(block: suspend () -> T): T
    /** Current local row (including tombstones) for field preservation, or null. */
    suspend fun current(table: String, entityId: String): Any?
    suspend fun currentBatch(table: String, ids: List<String>): Map<String, Any?> =
        ids.associateWith { current(table, it) }
    /** Null selects live per-key checks for writers without a bulk read. */
    suspend fun dirtyKeys(): Set<Pair<String, String>>? = null
    /** Live local (id -> createdAt) rows; the C7 guard skips rows created after pull start. */
    suspend fun localRows(table: String): Map<String, Long>
    suspend fun upsert(table: String, entity: Any)
    suspend fun delete(table: String, entityId: String)
    /** Cloud user id -> local row id (including tombstones, for resurrect). */
    suspend fun localUserIdForCloud(cloudUserId: String): String?
    /**
     * Parent row id for a nested-child table (see [SyncEntityMapping]) used by
     * the pending/conflict deferral guard; null for own-op tables or missing rows.
     */
    suspend fun parentIdOf(table: String, entityId: String): String? = null
    /** Receipt aggregates whose allocations an invoice deletion would remove. */
    suspend fun allocatedReceipts(invoiceId: String): List<String> = emptyList()
}

data class RepairResult(
    val attempted: Boolean,
    /** Incomplete download, unmappable row, or deferred rows: cursor/verified stamp NOT advanced. */
    val incomplete: Boolean = false,
    val upserted: Int = 0,
    val deleted: Int = 0,
    val deferred: Int = 0,
    val cursorSeq: Long = 0L,
    /** Wave #5: custom presets skipped for a null/dangling category (mirrors M22 import). */
    val skipped: Int = 0,
)

/**
 * M23 Task 7 snapshot repair (spec 6.4 / C7). Uses the M22 downloader's COMPLETE
 * snapshot only: a short page / count mismatch aborts with ZERO writes. Merge
 * uses the same [MergeMappings] as delta pull, threading the REAL current local
 * entity into every mapping so local-only fields survive (F1). Absence-deletes
 * exclude users (delta tombstones own user deletion) and receipts (derived from
 * app vouchers), and only touch rows present before [pullStartMillis] (F4).
 */
class SnapshotMerge(
    private val downloader: CloudDownloader,
    private val gateway: CloudGateway,
    private val writer: MergeWriter,
    private val outboxDao: SyncOutboxDao,
    private val stateDao: SyncStateDao,
    private val linkCompanyId: String,
    /** Captured from the caller's clock at repair start (the F4 pull-start guard). */
    private val now: Long,
) {

    suspend fun repair(): RepairResult = try {
        // Any page failure throws before any Room write (downloader contract).
        // Wave #5: the downloader captures maxChangeSeq BEFORE paging; the
        // repair cursor is set to THAT pre-download head, never post-download.
        val download = downloader.downloadMasterAndCounts(linkCompanyId) { }
        if (!complete(download)) return incomplete()
        val capturedHead = download.capturedHeadSeq ?: gateway.maxChangeSeq(linkCompanyId)

        val (rows, skipped) = snapshotRows(download, now, writer)
        val preflight = writer.dirtyKeys()
        val candidates = rows.filterNot {
            writer.pullBlocked(outboxDao, it.table, it.entityId, it.incomingParent, dirtyKeys = preflight)
        }
        var deferred = rows.size - candidates.size

        val snapshotIds = mutableMapOf<String, MutableSet<String>>()
        rows.forEach { snapshotIds.getOrPut(it.table) { hashSetOf() }.add(it.entityId) }
        val absent = mutableListOf<Pair<String, String>>()
        for (table in DELETE_ORDER) {
            val keep = snapshotIds[table].orEmpty()
            for ((localId, createdAt) in writer.localRows(table)) {
                if (localId in keep || createdAt > now) continue
                if (writer.pullBlocked(outboxDao, table, localId, deleting = true, dirtyKeys = preflight)) {
                    deferred++
                    continue
                }
                absent += table to localId
            }
        }

        val (upserts, deletes) = writer.inTransaction {
            // Validate before any write can change the local parent lookup.
            val live = writer.dirtyKeys()
            val safeRows = candidates.filterNot { row ->
                writer.pullBlocked(outboxDao, row.table, row.entityId, row.incomingParent, dirtyKeys = live) ||
                    (row.cloudUserId != null &&
                    (writer.localUserIdForCloud(row.cloudUserId) ?: row.cloudUserId) != row.entityId)
            }
            val safeDeletes = absent.filterNot { (table, id) ->
                writer.pullBlocked(outboxDao, table, id, deleting = true, dirtyKeys = live)
            }
            safeRows.forEach { writer.upsert(it.table, it.entity) }
            // C7: all upserts first, then deletes children-before-parents.
            safeDeletes.forEach { (table, id) -> writer.delete(table, id) }
            safeRows to safeDeletes
        }
        deferred += (candidates.size - upserts.size) + (absent.size - deletes.size)
        // Wave #5: pull-applied companies row keeps the link status mirror fresh
        // (suspended/archived pauses the next push pass).
        if (upserts.any { it.table == "companies" }) {
            stateDao.put(
                SyncStateEntity(
                    CloudSessionStore.KEY_CLOUD_COMPANY_STATUS,
                    download.company.status?.takeIf { it.isNotBlank() } ?: "active",
                    now,
                ),
            )
        }

        // Wave #5: any deferred row means the snapshot was NOT complete for this
        // device state: do not stamp verified_at/counts and do not advance the
        // cursor (leave it untouched so delta re-delivers and repair can retry).
        if (deferred > 0) {
            return RepairResult(true, true, upserts.size, deletes.size, deferred, 0L, skipped)
        }
        stateDao.put(SyncStateEntity(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT, now.toString(), now))
        stateDao.put(
            SyncStateEntity(
                SyncStateKeys.SYNC_LAST_SNAPSHOT_COUNTS,
                listOf(
                    download.counts.items, download.counts.parties, download.counts.invoices,
                    download.counts.vouchers, download.counts.purchaseOrders, download.counts.movements,
                ).joinToString(":"),
                now,
            ),
        )
        val previous = stateDao.getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.value?.toLongOrNull() ?: 0L
        val cursor = maxOf(previous, capturedHead)
        stateDao.put(SyncStateEntity(SyncStateKeys.SYNC_CURSOR_SEQ, cursor.toString(), now))
        stateDao.put(SyncStateEntity(SyncStateKeys.SYNC_LAST_PULL_AT, now.toString(), now))
        RepairResult(true, false, upserts.size, deletes.size, deferred, cursor, skipped)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // F3: a decode/mapping failure aborts the whole repair with no writes.
        incomplete()
    }

    private fun incomplete() = RepairResult(attempted = true, incomplete = true)

    /** Exact-count parity with the downloader: a truncated snapshot is never merged. */
    private fun complete(d: CloudDownload): Boolean =
        d.counts.items == d.items.size &&
            d.counts.parties == d.parties.size &&
            d.counts.invoices == d.invoices.size &&
            d.counts.vouchers == d.vouchers.size &&
            d.counts.purchaseOrders == d.purchaseOrders.size &&
            d.counts.movements == d.movements.size

    private data class Row(
        val table: String,
        val entityId: String,
        val entity: Any,
        val incomingParent: String? = null,
        val cloudUserId: String? = null,
    )

    /**
     * DTO -> JsonObject -> the SAME mapper used by delta pull, with the REAL
     * current local entity (cloud->local id resolution for users) so local-only
     * fields are preserved. A null/unmappable row throws (F3) instead of being
     * dropped into the absence-delete candidate set.
     */
    private suspend fun snapshotRows(d: CloudDownload, now: Long, writer: MergeWriter): Pair<List<Row>, Int> {
        val out = mutableListOf<Row>()
        val companyEntity: CompanyEntity = CloudImportMapper.mapCompany(d.company, d.company.id, now)
        val categoryIds = d.categories.map { it.id }.toSet()
        var skipped = 0
        suspend fun <T : Any> add(
            table: String,
            dto: T,
            s: KSerializer<T>,
            cloudId: String,
            batch: Map<String, Any?>? = null,
            categoryExists: (String) -> Boolean = { true },
        ) {
            val row: JsonObject = cloudJson.encodeToJsonElement(s, dto) as JsonObject
            val id = if (table == "user_profiles") writer.localUserIdForCloud(cloudId) else cloudId
            val localId = id ?: cloudId
            val current = if (batch == null) writer.current(table, localId) else batch[localId]
            val entity = MergeMappings.map(
                table, row, d.company.id, current, now, companyEntity, categoryExists,
            ) ?: throw MergeMappingException(table, cloudId, "unmappable snapshot row")
            val parentColumn = SyncEntityMapping.keyForTable(table)?.cloudParentColumn
            val parent = parentColumn?.let { column ->
                (row[column] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            }
            out += Row(table, localId, entity, parent, cloudId.takeIf { table == "user_profiles" })
        }
        add("companies", d.company, CloudCompanyDto.serializer(), d.company.id)
        d.profiles.forEach { add("user_profiles", it, CloudProfileDto.serializer(), it.id) }
        d.categories.forEach { add("categories", it, CloudCategoryDto.serializer(), it.id) }
        d.companyPresets.forEach { add("company_presets", it, CloudCompanyPresetDto.serializer(), it.presetKey) }
        // Wave #5 (mirror import I3 ruling): null/dangling category presets are
        // skipped + counted, never mapped/thrown.
        d.customPresets.forEach { p ->
            val categoryId = p.categoryId
            if (categoryId.isNullOrBlank() || categoryId !in categoryIds) {
                skipped++
            } else {
                add("company_custom_presets", p, CloudCustomPresetDto.serializer(), p.id)
            }
        }
        d.parties.forEach { add("parties", it, CloudPartyDto.serializer(), it.id) }
        d.items.forEach { add("stock_items", it, CloudItemDto.serializer(), it.id) }
        for (page in d.invoices.asSequence().chunked(500)) {
            val current = writer.currentBatch("invoices", page.map { it.id })
            page.forEach { add("invoices", it, CloudInvoiceDto.serializer(), it.id, current) }
        }
        for (page in d.invoiceItems.asSequence().chunked(500)) {
            val current = writer.currentBatch("invoice_items", page.map { it.id })
            page.forEach { add("invoice_items", it, CloudInvoiceItemDto.serializer(), it.id, current) }
        }
        // Serial mapping uses only the incoming row.
        d.serials.forEach { add("invoice_item_serial_numbers", it, CloudInvoiceSerialDto.serializer(), it.id, emptyMap()) }
        d.vouchers.forEach { add("vouchers", it, CloudVoucherDto.serializer(), it.id) }
        // Wave #5 receipt synthesis: mirror M22 import — every app-source
        // Receipt voucher gets its local ReceiptEntity (same id, party snapshot).
        val partyById = d.parties.associateBy { it.id }
        d.vouchers.filter { CloudImportMapper.isAppReceiptVoucher(it) }.forEach { v ->
            val party = v.partyId?.let { partyById[it] }
            if (party == null || party.partyType != "customer") {
                throw MergeMappingException("receipts", v.id, "missing customer party")
            }
            val receipt = CloudImportMapper.mapReceipt(v, d.company.id, party.name, party.phone, now)
            out += Row("receipts", receipt.id, receipt)
        }
        d.allocations.forEach { add("receipt_allocations", it, CloudReceiptAllocationDto.serializer(), it.id) }
        d.purchaseOrders.forEach { add("purchase_orders", it, CloudPurchaseOrderDto.serializer(), it.id) }
        d.purchaseOrderItems.forEach { add("purchase_order_items", it, CloudPurchaseOrderItemDto.serializer(), it.id) }
        d.purchaseOrderReceipts.forEach { add("purchase_order_receipts", it, CloudPurchaseOrderReceiptDto.serializer(), it.id) }
        d.purchaseOrderReceiptItems.forEach { add("purchase_order_receipt_items", it, CloudPurchaseOrderReceiptItemDto.serializer(), it.id) }
        d.movements.forEach { add("stock_movements", it, CloudStockMovementDto.serializer(), it.id) }
        return out to skipped
    }

    private companion object {
        /**
         * Children before parents (Room FK RESTRICT/NO_ACTION). EXCLUDED:
         * user_profiles (user deletion arrives via delta tombstones, never by
         * snapshot absence). Wave #5: receipts are now derived for every
         * app-receipt voucher row in the snapshot and participate in
         * absence-delete (voucher absent -> receipt removed, FK-order safe).
         */
        val DELETE_ORDER = listOf(
            "invoice_item_serial_numbers", "invoice_items", "receipt_allocations", "receipts", "vouchers",
            "invoices", "parties", "purchase_order_receipt_items", "purchase_order_receipts",
            "purchase_order_items", "purchase_orders", "stock_movements", "stock_items",
            "company_custom_presets", "company_presets", "categories", "companies",
        )
    }
}
