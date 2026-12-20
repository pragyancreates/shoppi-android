package com.shoppi.data.cloud.sync

import com.shoppi.data.cloud.CloudGateway
import com.shoppi.data.cloud.CloudSessionStore
import com.shoppi.data.cloud.SyncChange
import com.shoppi.data.sync.SyncStateKeys
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.dao.SyncStateDao
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive

/**
 * M23 Task 7 delta pull. Owns cursor math, grouping and deferral; all local
 * writes go through the [MergeWriter] seam (tests supply a Room impl, T8 wires
 * production). Fake gateway only — no live Supabase calls.
 */
object ChangeLogPull {

    /** Overlap window: cursor stays LAG seqs behind the head; replay is idempotent. */
    const val LAG = 500L
    const val PAGE_SIZE = 500
    private const val SEVEN_DAYS_MS = 7L * 24 * 60 * 60 * 1000

    data class Group(val table: String, val entityId: String, val seq: Long, val op: String)

    data class PullResult(
        val applied: Int,
        val deferred: Int,
        val cursorSeq: Long,
        val deferredSeqs: List<Long> = emptyList(),
        /** F5: a contained per-entity failure — never stamp a successful result. */
        val failed: Boolean = false,
        /** Wave #5: custom presets skipped for a null/dangling category (mirrors M22 import). */
        val skipped: Int = 0,
    )

    /**
     * Cursor = min(head - LAG, earliest deferred seq - 1), clamped to
     * [cursor, fetchedMaxSeq]. A deferred seq before the head blocks the
     * cursor so the entry is re-read next pass; the LAG window re-reads the
     * last 500 seqs. Never backwards, never past fetchedMaxSeq.
     */
    fun advanceCursor(cursor: Long, fetchedMaxSeq: Long, deferredSeqs: List<Long>): Long {
        val headCap = if (fetchedMaxSeq > cursor + LAG) fetchedMaxSeq - LAG else fetchedMaxSeq
        val deferredCap = (deferredSeqs.minOrNull() ?: Long.MAX_VALUE) - 1
        return maxOf(cursor, minOf(headCap, deferredCap, fetchedMaxSeq))
    }

    /** One group per (table, entityId), latest seq wins, ascending seq order. */
    fun groupLatest(changes: List<SyncChange>): List<Group> {
        val byKey = LinkedHashMap<Pair<String, String>, Group>()
        changes.forEach { c ->
            val key = c.table to c.entityId
            val existing = byKey[key]
            if (existing == null || c.seq > existing.seq) {
                byKey[key] = Group(c.table, c.entityId, c.seq, c.op)
            }
        }
        return byKey.values.sortedBy { it.seq }
    }

    /**
     * Repair trigger predicates. (a) behind retention; (b) stale weekly verify
     * on a MANUAL/FOREGROUND trigger. Bootstrap is an explicit separate path.
     */
    fun needsRepair(
        cursor: Long,
        minChangeSeq: Long?,
        verifiedAt: Long?,
        now: Long,
        trigger: SyncTrigger,
    ): Boolean {
        if (cursor > 0 && (minChangeSeq == null || cursor < minChangeSeq)) return true
        val stale = verifiedAt == null || now - verifiedAt >= SEVEN_DAYS_MS
        return stale && (trigger == SyncTrigger.MANUAL || trigger == SyncTrigger.FOREGROUND)
    }

    /**
     * Post-import bootstrap: set the cursor to the current log head WITHOUT
     * applying any entries (M22 import already captured state at import time).
     * F6: a non-zero cursor is a hard no-op — entries may still be unapplied,
     * so a late bootstrap must never skip them. A zero head (empty log) leaves
     * the cursor at 0 so normal delta from 0 still works.
     */
    suspend fun bootstrapCursor(
        gateway: CloudGateway,
        stateDao: SyncStateDao,
        linkCompanyId: String,
        currentCursor: Long,
        capturedHeadSeq: Long? = null,
    ): Long {
        // Wave #5: the explicit bootstrapped marker ends the legacy guard even
        // when the cursor legitimately stays 0 (empty change log) or was
        // already advanced by a pre-marker upgrade.
        if (currentCursor > 0L) {
            stateDao.put(SyncStateEntity(SyncStateKeys.SYNC_BOOTSTRAPPED, "1", 0L))
            return currentCursor
        }
        val head = capturedHeadSeq ?: gateway.maxChangeSeq(linkCompanyId)
        writeCursor(stateDao, head, null)
        stateDao.put(SyncStateEntity(SyncStateKeys.SYNC_BOOTSTRAPPED, "1", 0L))
        return head
    }

    suspend fun pullDelta(
        gateway: CloudGateway,
        outboxDao: SyncOutboxDao,
        writer: MergeWriter,
        stateDao: SyncStateDao,
        linkCompanyId: String,
        cursorStart: Long,
        now: Long,
    ): PullResult {
        val changes = mutableListOf<SyncChange>()
        var after = cursorStart
        while (true) {
            val page = gateway.fetchChangeLog(linkCompanyId, after, PAGE_SIZE)
            if (page.isEmpty()) break
            changes += page
            after = page.maxOf { it.seq }
            if (page.size < PAGE_SIZE) break
        }
        val groups = groupLatest(changes)
        val deferredSeqs = mutableListOf<Long>()
        var applied = 0
        var deferred = 0
        var skipped = 0
        var lastApplied = cursorStart

        suspend fun resolved(g: Group): String =
            if (g.table == "user_profiles") writer.localUserIdForCloud(g.entityId) ?: g.entityId
            else g.entityId

        // F2: batch all row fetches by table BEFORE any write transaction —
        // one fetchRowsByIds call per table per page, never one per entity and
        // never a network call while a Room transaction is held open.
        val rowFetches = groups.filter { !it.op.equals("DELETE", ignoreCase = true) }
            .groupBy({ it.table }, { it.entityId })
        val rows = HashMap<String, kotlinx.serialization.json.JsonObject>()
        for ((table, ids) in rowFetches) {
            val idColumn = PushPayloads.masterIdColumn(table)
            gateway.fetchRowsByIds(table, linkCompanyId, ids.distinct(), idColumn)
                .forEachIndexed { index, row ->
                    // Fall back to the requested id when the row's id is malformed:
                    // the mapper then fails loudly (F3), never silently drops it.
                    val id = (row[idColumn] as? JsonPrimitive)?.content ?: ids.getOrNull(index)
                    if (id != null) rows["$table\u0000$id"] = row
                }
        }

        // Wave #5 receipt synthesis prefetch: app-receipt vouchers need their
        // customer party row (server-authoritative name/phone snapshot). Fetch
        // missing party rows in one batched call before any write transaction.
        val receiptPartyIds = LinkedHashSet<String>()
        for (g in groups) {
            if (g.table != "vouchers" || g.op.equals("DELETE", ignoreCase = true)) continue
            val voucherRow = rows["vouchers\u0000${g.entityId}"] ?: continue
            val isAppReceipt = try {
                MergeMappings.isAppReceiptVoucherRow(voucherRow)
            } catch (_: Exception) {
                false // mapped later: the corrupt row fails loudly inside apply
            }
            if (!isAppReceipt) continue
            (voucherRow["party_id"] as? JsonPrimitive)?.content
                ?.takeIf { it.isNotBlank() }
                ?.let { receiptPartyIds += it }
        }
        val missingParties = receiptPartyIds.filter { rows["parties\u0000$it"] == null }
        if (missingParties.isNotEmpty()) {
            gateway.fetchRowsByIds("parties", linkCompanyId, missingParties, "id")
                .forEach { row ->
                    val id = (row["id"] as? JsonPrimitive)?.content
                    if (id != null && id in receiptPartyIds) rows["parties\u0000$id"] = row
                }
        }

        for (g in groups) {
            val localId = resolved(g)
            val row = rows["${g.table}\u0000${g.entityId}"]
            // Deferral: any non-terminal local op on this entity (or, for
            // nested-child tables, its parent entity) blocks application.
            val key = SyncEntityMapping.keyForTable(g.table)
            val parentColumn = key?.cloudParentColumn
            val blockingId = when {
                key == null -> null
                parentColumn == null -> localId
                row != null -> (row[parentColumn] as? JsonPrimitive)?.content
                    ?.takeIf { it.isNotBlank() }
                    ?: writer.parentIdOf(g.table, localId)
                else -> writer.parentIdOf(g.table, localId)
            }
            // Wave #5 receipt synthesis guard: a local pending/conflicting receipt
            // op for an app-receipt voucher blocks the voucher group too.
            val receiptBlocked = g.table == "vouchers" && (
                outboxDao.pendingForEntity("receipt", g.entityId).isNotEmpty() ||
                    outboxDao.conflicts().any { it.entityType == "receipt" && it.entityId == g.entityId }
                )
            val blocked = receiptBlocked || (key != null && blockingId != null && (
                outboxDao.pendingForEntity(key.entityType, blockingId).isNotEmpty() ||
                    outboxDao.conflicts().any { it.entityType == key.entityType && it.entityId == blockingId }
                ))
            if (blocked) {
                deferredSeqs += g.seq
                deferred++
                continue
            }

            var rowSkipped = false
            try {
                if (g.op.equals("DELETE", ignoreCase = true)) {
                    writer.inTransaction {
                        // Tombstone: no row fetch; cascades are owned by the writer.
                        writer.delete(g.table, localId)
                        if (g.table == "vouchers") {
                            // App receipts are synthesized from vouchers with the
                            // same id; a voucher tombstone removes the receipt too.
                            writer.delete("receipts", localId)
                        }
                    }
                } else if (row != null) {
                    // Wave #5: null/dangling-category custom presets mirror the
                    // M22 import skip rule (counted, never thrown).
                    val presetSkip = g.table == "company_custom_presets" && run {
                        val cid = MergeMappings.customPresetCategoryId(row)
                        cid == null || writer.current("categories", cid) == null
                    }
                    if (presetSkip) {
                        rowSkipped = true
                    } else {
                        val company = if (g.table == "invoices") {
                            writer.current("companies", linkCompanyId) as? com.shoppi.database.entity.CompanyEntity
                        } else {
                            null
                        }
                        writer.inTransaction {
                            // F3: an unmappable row throws into the contained
                            // failure path; the cursor never advances over it.
                            val entity = MergeMappings.map(
                                g.table, row, linkCompanyId, writer.current(g.table, localId), now,
                                company = company,
                            ) ?: throw MergeMappingException(g.table, g.entityId, "unmappable row")
                            writer.upsert(g.table, entity)
                            if (g.table == "vouchers") {
                                // Wave #5 receipt synthesis (mirror M22 import):
                                // app-receipt vouchers create/update the derived
                                // local receipt in the same transaction.
                                val partyId = (row["party_id"] as? JsonPrimitive)?.content
                                    ?.takeIf { it.isNotBlank() }
                                val partyRow = partyId?.let { rows["parties\u0000$it"] }
                                val localParty = partyId?.let { writer.current("parties", it) }
                                val receipt = MergeMappings.receiptForVoucher(
                                    row, linkCompanyId, partyRow, localParty, now,
                                )
                                if (receipt != null) writer.upsert("receipts", receipt)
                            }
                        }
                        if (g.table == "companies") {
                            // Wave #5: pull-applied company row refreshes the
                            // link status mirror (suspended pauses next push).
                            val status = (row["status"] as? JsonPrimitive)?.content
                                ?.takeIf { it.isNotBlank() } ?: "active"
                            stateDao.put(
                                SyncStateEntity(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS, status, now),
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Per-entity containment: earlier batches are committed; the
                // cursor already reflects that applied prefix. Stop here.
                stateDao.put(SyncStateEntity(SyncStateKeys.SYNC_LAST_ERROR, "pull-apply", now))
                return PullResult(
                    applied, deferred + 1,
                    advanceCursor(cursorStart, lastApplied, deferredSeqs),
                    deferredSeqs, failed = true, skipped = skipped,
                )
            }

            if (rowSkipped) skipped++ else applied++
            lastApplied = g.seq
            // Cursor written after each batch so a later throw cannot advance it.
            writeCursor(stateDao, advanceCursor(cursorStart, lastApplied, deferredSeqs), now)
        }

        stateDao.put(SyncStateEntity(SyncStateKeys.SYNC_LAST_PULL_AT, now.toString(), now))
        return PullResult(
            applied, deferred,
            advanceCursor(cursorStart, lastApplied, deferredSeqs), deferredSeqs, skipped = skipped,
        )
    }

    private suspend fun writeCursor(stateDao: SyncStateDao, seq: Long, now: Long?) {
        stateDao.put(SyncStateEntity(SyncStateKeys.SYNC_CURSOR_SEQ, seq.toString(), now ?: 0L))
    }

}