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

    /** Inclusive overlap ending at the applied cursor; the gateway uses strict greater-than. */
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

    /** Even a late deferred row inside the overlap must pin the next read. */
    fun advanceCursor(cursor: Long, fetchedMaxSeq: Long, deferredSeqs: List<Long>): Long {
        val cap = deferredSeqs.minOrNull()?.minus(1) ?: fetchedMaxSeq
        return maxOf(cursor, minOf(cap, fetchedMaxSeq))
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
        if (stateDao.getByKey(SyncStateKeys.SYNC_BOOTSTRAPPED)?.value == "1") return currentCursor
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
        var after = (cursorStart - LAG).coerceAtLeast(0)
        while (true) {
            val page = gateway.fetchChangeLog(linkCompanyId, after, PAGE_SIZE)
            if (page.isEmpty()) break
            changes += page
            after = page.maxOf { it.seq }
            if (page.size < PAGE_SIZE) break
        }
        // Group before excluding applied sequences: an older late tombstone must
        // never supersede an already applied recreation of the same entity.
        val seen = stateDao.getByKey(SyncStateKeys.SYNC_APPLIED_SEQS)?.value
            ?.split(',')?.mapNotNullTo(sortedSetOf()) { it.toLongOrNull() } ?: sortedSetOf<Long>()
        val groups = groupLatest(changes).filterNot { it.seq in seen }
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

        suspend fun applyGroup(g: Group, localId: String) {
            val row = rows["${g.table}\u0000${g.entityId}"]
            // Deferral: any non-terminal local op on this entity (or, for
            // nested-child tables, its parent entity) blocks application.
            val parent = SyncEntityMapping.keyForTable(g.table)?.cloudParentColumn?.let {
                (row?.get(it) as? JsonPrimitive)?.content?.takeIf { id -> id.isNotBlank() }
            }
            val deleting = g.op.equals("DELETE", ignoreCase = true)
            suspend fun blocked() = writer.pullBlocked(outboxDao, g.table, localId, parent, deleting)
            if (resolved(g) != localId || blocked()) {
                deferredSeqs += g.seq
                deferred++
                return
            }

            var rowSkipped = false
            if (deleting) {
                        // Tombstone: no row fetch; cascades are owned by the writer.
                        writer.delete(g.table, localId)
                        if (g.table == "vouchers") {
                            // App receipts are synthesized from vouchers with the
                            // same id; a voucher tombstone removes the receipt too.
                            writer.delete("receipts", localId)
                        }
                    } else if (row != null) {
                        // Mirror the import skip rule for dangling presets.
                        rowSkipped = g.table == "company_custom_presets" && run {
                            val cid = MergeMappings.customPresetCategoryId(row)
                            cid == null || writer.current("categories", cid) == null
                        }
                        if (!rowSkipped) {
                            val company = if (g.table == "invoices") {
                                writer.current("companies", linkCompanyId) as? com.shoppi.database.entity.CompanyEntity
                            } else {
                                null
                            }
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
                            if (g.table == "companies") {
                                val status = (row["status"] as? JsonPrimitive)?.content
                                    ?.takeIf { it.isNotBlank() } ?: "active"
                                stateDao.put(
                                    SyncStateEntity(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS, status, now),
                                )
                            }
                        }
                    }
            seen.add(g.seq)
            if (rowSkipped) skipped++ else applied++
            lastApplied = maxOf(lastApplied, g.seq)
        }

        for (batch in groups.chunked(50)) {
            val committed = lastApplied
            val beforeApplied = applied
            val beforeSkipped = skipped
            try {
                val identities = batch.map { resolved(it) }
                writer.inTransaction {
                    batch.forEachIndexed { index, group -> applyGroup(group, identities[index]) }
                    if (applied != beforeApplied || skipped != beforeSkipped) {
                        val next = advanceCursor(cursorStart, lastApplied, deferredSeqs)
                        seen.headSet(next - LAG + 1).clear()
                        stateDao.put(SyncStateEntity(SyncStateKeys.SYNC_APPLIED_SEQS, seen.joinToString(","), now))
                        writeCursor(stateDao, next, now)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Room rolled back the entire current batch, including its cursor.
                stateDao.put(SyncStateEntity(SyncStateKeys.SYNC_LAST_ERROR, "pull-apply", now))
                return PullResult(
                    beforeApplied, deferred + 1,
                    advanceCursor(cursorStart, committed, deferredSeqs),
                    deferredSeqs, failed = true, skipped = beforeSkipped,
                )
            }

        }

        // Previously applied rows beyond a deferral can now advance the prefix.
        val cursor = advanceCursor(cursorStart, after, deferredSeqs)
        if (cursor > lastApplied) writeCursor(stateDao, cursor, now)
        stateDao.put(SyncStateEntity(SyncStateKeys.SYNC_LAST_PULL_AT, now.toString(), now))
        return PullResult(
            applied, deferred,
            cursor, deferredSeqs, skipped = skipped,
        )
    }

    private suspend fun writeCursor(stateDao: SyncStateDao, seq: Long, now: Long?) {
        stateDao.put(SyncStateEntity(SyncStateKeys.SYNC_CURSOR_SEQ, seq.toString(), now ?: 0L))
    }

}
