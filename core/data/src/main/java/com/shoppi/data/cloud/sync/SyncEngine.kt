package com.shoppi.data.cloud.sync

import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.CloudDownloader
import com.shoppi.data.cloud.CloudGateway
import com.shoppi.data.cloud.CloudSessionStore
import com.shoppi.data.sync.SyncStateKeys
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.dao.scanOutbox
import com.shoppi.database.dao.SyncStateDao
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive

/** Trigger origin; the engine does not throttle (Task 8's scheduler does). */
enum class SyncTrigger { MANUAL, PERIODIC, CONNECTIVITY, FOREGROUND }

/** Outcome of one push-only pass. Counts are per outbox op, not per gateway call. */
data class PushReport(
    val acked: Int,
    val failed: Int,
    val conflicts: Int,
    /** Financial ops (Task 6) and wrong/unknown-link stamped ops, left inert. */
    val deferred: Int,
    /** Local-only identities (company/user without cloud id): skipped, never acked. */
    val skippedLocalOnly: Int,
    val pausedSuspended: Boolean,
    /** T8: the coverage probe failed; a pass must not pull after a local probe fault. */
    val coverageFailed: Boolean = false,
)

/** A full pass: push then pull (Task 7). */
data class SyncPassResult(
    val push: PushReport,
    val pullApplied: Int = 0,
    val pulledDeferred: Int = 0,
    val cursorSeq: Long,
    /** Task 7: true when the pass performed a complete snapshot repair. */
    val repairPerformed: Boolean = false,
    val retry: Boolean = false,
)

/**
 * Reads CURRENT local master state for coalesced push (C1). Production implementation
 * over the real DAOs is Task 8 wiring; the JVM/Room tests supply their own.
 * A null result means the entity is absent locally (soft-deleted tombstone):
 * the group becomes a server delete unit.
 */
interface MasterEntityReader {
    suspend fun company(id: String): CompanyEntity?
    suspend fun category(id: String): CategoryEntity?
    suspend fun party(id: String): PartyEntity?
    suspend fun stockItem(id: String): StockItemEntity?
    suspend fun companyPreset(companyId: String, presetKey: String): CompanyPresetEntity?
    suspend fun customPreset(id: String): CompanyCustomPresetEntity?
    suspend fun user(id: String): LocalUserEntity?
}

/**
 * M23 Task 5/7 sync engine. Configured/session gates are caller-owned (Task 8);
 * this class adds the imported-link company-id check and suspended status so
 * stale ops can never be pushed under a different company (RF4). Push is paused
 * while suspended but PULL STILL RUNS (C8/Dv8).
 */
class SyncEngine(
    private val outboxDao: SyncOutboxDao,
    private val syncStateDao: SyncStateDao,
    private val gateway: CloudGateway,
    private val entityReader: MasterEntityReader,
    /** Caller-owned session predicate (Task 8 wires the session store). */
    private val hasSession: suspend () -> Boolean,
    private val clock: Clock,
    /**
     * M23 T8 fail-loud seams: financial reader/writer and the pull [MergeWriter]
     * (which owns the write transaction) are REQUIRED. A missing writer must be
     * a compile-time error, never a silent pull skip. Tests supply explicit
     * fakes/impls; production :app supplies the real Room-backed ones.
     */
    private val financialReader: FinancialEntityReader,
    private val financialWriter: FinancialEntityWriter,
    private val mergeWriter: MergeWriter,
    /** FIX R2: REQUIRED — omitting it would silently disable the legacy guard. */
    private val hasLocalBusinessRows: suspend () -> Boolean,
    /** Gate fix SECONDARY: production wires a Room-backed version resync writer. */
    private val versionWriter: MasterVersionWriter = NoOpMasterVersionWriter,
) {

    private val database = StoreSync.databaseGeneration

    private fun linkedGateway(company: String) = LinkedGateway(gateway) { currentLinkCompanyId() == company }

    suspend fun runSyncPass(trigger: SyncTrigger): SyncPassResult =
        StoreSync.run(database) {
            if (currentLinkCompanyId() == null) return@run SyncPassResult(EMPTY_REPORT, cursorSeq = getCursor())
            val start = clock.nowMillis()
            mergeWriter.inTransaction {
                syncStateDao.put(SyncStateEntity(SyncStateKeys.SYNC_LAST_ATTEMPT, start.toString(), start))
                stamp("RUNNING")
            }
            try {
                kotlinx.coroutines.withTimeoutOrNull(120_000L) { pass(trigger) } ?: run {
                    stamp("TIMEOUT")
                    SyncPassResult(EMPTY_REPORT, cursorSeq = getCursor(), retry = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                stamp("SYNC_ERROR")
                throw e
            }
        }

    private suspend fun finish(pass: SyncPassResult, error: String? = null): SyncPassResult {
        val push = pass.push
        val result = when {
            error != null -> error
            push.failed > 0 -> "PUSH_FAILED"
            push.pausedSuspended || push.conflicts > 0 || pass.pulledDeferred > 0 ||
                outboxDao.countPending() > 0 || outboxDao.countConflicts() > 0 -> "PARTIAL"
            else -> "OK"
        }
        mergeWriter.inTransaction {
            stamp(result)
            if (result == "OK") {
                val now = clock.nowMillis()
                syncStateDao.put(SyncStateEntity(SyncStateKeys.SYNC_LAST_SUCCESS, now.toString(), now))
            }
        }
        return pass.copy(retry = error != null || push.failed > 0)
    }

    private suspend fun pass(trigger: SyncTrigger): SyncPassResult {
        // Wave #5: explicit bootstrapped marker replaces the cursor==0 legacy
        // heuristic. The guard fires only when the marker is absent AND local
        // business rows exist; bootstrap/import stamps `sync_bootstrapped=1`
        // even when cursor is legitimately 0 (empty change log).
        if (!isBootstrapped() && hasLocalBusinessRows()) bootstrap(null)
        val beforeCursor = getCursor()
        val push = pushDue()
        // A contained coverage probe failure means the push phase could not
        // establish what is covered: do not pull and do not touch the gateway.
        if (push.coverageFailed) return SyncPassResult(push, 0, 0, beforeCursor, retry = true)
        // Ineligible (no session/link) = whole pass empty.
        val link = currentLinkCompanyId()
            ?: return SyncPassResult(push, 0, 0, beforeCursor)
        val gateway = linkedGateway(link)
        val now = clock.nowMillis()
        return try {
            val verifiedAt = syncStateDao.getByKey(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT)
                ?.value?.toLongOrNull()
            val minSeq = gateway.minChangeSeq(link)
            if (ChangeLogPull.needsRepair(beforeCursor, minSeq, verifiedAt, now, trigger)) {
                val repair = SnapshotMerge(
                    CloudDownloader(gateway), gateway, mergeWriter, outboxDao, syncStateDao, link, now,
                ).repair()
                // F5: only an incomplete repair is a failure; success stamps the
                // normal result and an incomplete pass keeps the STORED cursor.
                finish(SyncPassResult(
                    push, repair.upserted, repair.deferred,
                    if (repair.incomplete) beforeCursor else repair.cursorSeq,
                    !repair.incomplete,
                ), if (repair.incomplete) "REPAIR_INCOMPLETE" else null)
            } else {
                val delta = ChangeLogPull.pullDelta(
                    gateway, outboxDao, mergeWriter, syncStateDao, link, beforeCursor, now,
                )
                // F5: a contained pull-apply failure must not be reported as OK.
                finish(SyncPassResult(push, delta.applied, delta.deferred, delta.cursorSeq),
                    if (delta.failed) "PULL_FAILED" else null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Pull failure: push report intact, no gateway writes, cursor untouched
            // beyond already-committed per-entity prefix batches.
            syncStateDao.put(SyncStateEntity(SyncStateKeys.SYNC_LAST_ERROR, "pull", now))
            stamp("PULL_ERROR")
            SyncPassResult(push, 0, 0, getCursor(), retry = true)
        }
    }

    suspend fun runPushOnly(): PushReport = StoreSync.run(database) { pushDue() }

    private suspend fun pushDue(): PushReport {
        val linkCompanyId = currentLinkCompanyId() ?: return EMPTY_REPORT
        val gateway = linkedGateway(linkCompanyId)
        if (isSuspended()) return EMPTY_REPORT.copy(pausedSuspended = true)
        var totalAcked = 0
        var totalFailed = 0
        var totalConflicts = 0
        var lastDeferred = 0
        var lastSkipped = 0
        var iterations = 0
        while (true) {
            val now = clock.nowMillis()
            val due = outboxDao.scanOutbox(now, DUE_LIMIT)
            if (due.isEmpty()) break
            val financial = FinancialPush(
                outboxDao, gateway, entityReader, financialReader, financialWriter, linkCompanyId, now,
                versionWriter,
            )
            // N2: coverage runs before any gateway call; contain its failure.
            val coverage = try {
                financial.coverage(due)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                syncStateDao.put(SyncStateEntity(SyncStateKeys.SYNC_LAST_ERROR, "coverage", now))
                syncStateDao.put(SyncStateEntity(SyncStateKeys.SYNC_LAST_RESULT, "COVERAGE_ERROR", now))
                return PushReport(
                    totalAcked, totalFailed, totalConflicts, lastDeferred, lastSkipped,
                    pausedSuspended = false, coverageFailed = true,
                )
            }
            // INV-A/INV-B: covered stock_item groups leave the master phase and are
            // pushed (stock adjusted back) by the financial phase instead.
            val masterDue = due.filter { op ->
                op.entityType in MasterPush.TABLE.keys &&
                    !(op.entityType == "stock_item" && op.entityId in coverage.coveredItems)
            }
            val masterReport = MasterPush(outboxDao, gateway, entityReader, versionWriter)
                .push(masterDue, linkCompanyId, now)
            val financialReport = financial.push(due, coverage)
            val batchAcked = masterReport.acked + financialReport.acked
            val batchFailed = masterReport.failed + financialReport.failed
            val batchConflicts = masterReport.conflicts + financialReport.conflicts
            totalAcked += batchAcked
            totalFailed += batchFailed
            totalConflicts += batchConflicts
            lastDeferred = masterReport.deferred + financialReport.deferred
            lastSkipped = masterReport.skippedLocalOnly + financialReport.skippedLocalOnly
            iterations++
            // Only retry deferred groups when another operation made progress.
            if (batchAcked + batchFailed + batchConflicts == 0 || iterations >= MAX_PUSH_ITERATIONS) break
        }
        // Wave #5: stamp SYNC_LAST_PUSH_AT on every successful linked push pass
        // (SyncStatus last-sync uses max(pull, push)).
        val pushNow = clock.nowMillis()
        if (totalFailed == 0 && totalConflicts == 0 && totalAcked > 0) syncStateDao.put(
            SyncStateEntity(SyncStateKeys.SYNC_LAST_PUSH_AT, pushNow.toString(), pushNow),
        )
        return PushReport(
            acked = totalAcked,
            failed = totalFailed,
            conflicts = totalConflicts,
            deferred = lastDeferred,
            skippedLocalOnly = lastSkipped,
            pausedSuspended = false,
        )
    }

    /** CONFLICT -> PENDING due now (retry action); other states are not retryable here. */
    suspend fun retryOp(opId: String): Boolean = StoreSync.run(database) {
        val conflict = outboxDao.conflicts().firstOrNull { it.opId == opId } ?: return@run false
        outboxDao.updateStatus(conflict.opId, STATUS_PENDING, null)
        true
    }

    /** Select by operation, including only effects owned by this aggregate. */
    suspend fun discardConflict(opId: String): Int = StoreSync.run(database) {
        mergeWriter.inTransaction {
            val row = outboxDao.conflicts().firstOrNull { it.opId == opId } ?: return@inTransaction 0
            if (row.companyId != currentLinkCompanyId()) return@inTransaction 0
            discard(row.entityType, row.entityId, opId)
        }
    }

    suspend fun discardUpload(entityType: String, entityId: String): Int =
        StoreSync.run(database) { mergeWriter.inTransaction { discard(entityType, entityId, null) } }

    private suspend fun discard(entityType: String, entityId: String, selected: String?): Int {
        val link = currentLinkCompanyId() ?: return 0
        val financial = FinancialPush(
            outboxDao, gateway, entityReader, financialReader, financialWriter, link,
            clock.nowMillis(), versionWriter,
        )
        val ids = financial.discardSideEffectOpIds(entityType, entityId, selected)
        if (selected != null && selected !in ids) return 0
        ids.chunked(500).forEach { outboxDao.ack(it) }
        return ids.size
    }

    suspend fun pendingCount(): Int = outboxDao.countPending()

    /** A direct read bypasses the snapshot throttle and never pushes unrelated work. */
    suspend fun resolveVersionConflict(opId: String): Boolean = StoreSync.run(database) {
        try {
            val link = currentLinkCompanyId() ?: return@run false
            val conflicts = outboxDao.conflicts()
            val op = conflicts.singleOrNull { it.opId == opId && it.companyId == link }
                ?: return@run false
            if (classifySyncConflict(op.error) != SyncConflictKind.VERSION) return@run false
            val table = MasterPush.TABLE[op.entityType] ?: return@run false
            val id = op.entityId
            // MasterPush marks every coalesced upload with the same refusal.
            // Only this exact set may be replaced; recheck after the network read.
            val selected = conflicts.filter {
                it.entityType == op.entityType && it.entityId == id && it.companyId == link && it.error == op.error
            }.toSet()
            val remoteId = if (table == "user_profiles") {
                entityReader.user(id)?.cloudUserId ?: return@run false
            } else id
            if (table == "companies" && id != link) return@run false
            val column = PushPayloads.masterIdColumn(table)
            val cloud = linkedGateway(link)
            val rows = cloud.fetchRowsByIds(table, link, listOf(remoteId), column)
            val row = rows.singleOrNull()
            if (row == null) {
                // An empty result alone can mean lost visibility. Require a tombstone.
                if (rows.isNotEmpty() || table == "companies") return@run false
                val changes = cloud.fetchChangeLog(link, getCursor(), DUE_LIMIT)
                if (changes.size >= DUE_LIMIT || changes.filter { it.table == table && it.entityId == remoteId }
                        .maxByOrNull { it.seq }?.op?.equals("DELETE", true) != true) return@run false
            } else if ((row[column] as? JsonPrimitive)?.content != remoteId ||
                (table != "companies" && (row["company_id"] as? JsonPrimitive)?.content != link)
            ) return@run false

            mergeWriter.inTransaction {
                if (currentLinkCompanyId() != link || outboxDao.pendingForEntity(op.entityType, id).isNotEmpty() ||
                    outboxDao.conflicts().filter { it.entityType == op.entityType && it.entityId == id }.toSet() != selected
                ) return@inTransaction false
                if (table == "user_profiles" && entityReader.user(id)?.cloudUserId != remoteId) {
                    return@inTransaction false
                }
                if (row == null) {
                    mergeWriter.delete(table, id)
                } else {
                    val now = clock.nowMillis()
                    val entity = MergeMappings.map(table, row, link, mergeWriter.current(table, id), now)
                        ?: return@inTransaction false
                    mergeWriter.upsert(table, entity)
                    if (table == "companies") {
                        val status = (row["status"] as? JsonPrimitive)?.content ?: error("Missing status")
                        syncStateDao.put(SyncStateEntity(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS, status, now))
                    }
                }
                selected.map { it.opId }.chunked(500).forEach { outboxDao.ack(it) }
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Explicit post-import bootstrap (T8 wiring): set cursor to the log head, no
     * apply. Wave #5: prefers the pre-download head captured by the downloader;
     * falls back to a gateway maxChangeSeq probe only when none was captured.
     */
    suspend fun bootstrapCursor(capturedHeadSeq: Long? = null): Long =
        StoreSync.run(database) { bootstrap(capturedHeadSeq) }

    private suspend fun bootstrap(capturedHeadSeq: Long?): Long =
        currentLinkCompanyId()?.let {
            ChangeLogPull.bootstrapCursor(linkedGateway(it), syncStateDao, it, getCursor(), capturedHeadSeq)
        } ?: 0L

    private suspend fun getCursor(): Long =
        syncStateDao.getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.value?.toLongOrNull() ?: 0L

    private suspend fun isBootstrapped(): Boolean =
        syncStateDao.getByKey(SyncStateKeys.SYNC_BOOTSTRAPPED)?.value == "1"

    private suspend fun stamp(result: String) {
        syncStateDao.put(SyncStateEntity(SyncStateKeys.SYNC_LAST_RESULT, result, clock.nowMillis()))
    }

    /**
     * Imported-link half of CloudAuthRepository.isImportedLink(): linkedCloudCompanyId()
     * requires a non-blank cloud_company_id. The session half is supplied by [hasSession].
     */
    private suspend fun currentLinkCompanyId(): String? {
        if (!hasSession()) return null
        return syncStateDao.getByKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID)?.value
            ?.takeIf { it.isNotBlank() }
    }

    /** C8/Dv8: suspended + archived pause push; pull stays allowed. */
    private suspend fun isSuspended(): Boolean {
        val status = syncStateDao.getByKey(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS)
            ?.value?.trim()?.lowercase()
        return status == "suspended" || status == "archived"
    }

    companion object {
        internal const val DUE_LIMIT = 500
        private const val MAX_PUSH_ITERATIONS = 20
        private const val STATUS_PENDING = "PENDING"
        val EMPTY_REPORT = PushReport(0, 0, 0, 0, 0, false)
    }
}
