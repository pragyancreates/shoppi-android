package com.shoppi.data.cloud.sync

import com.shoppi.data.cloud.CloudGateway
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.model.Money
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal

/**
 * Master-data units of the Task 5 push. Due ops are coalesced per (entityType,
 * entityId) in first-appearance order (C1); each group is rebuilt from CURRENT
 * local state, never from the stored payload JSON, and acked/failed/conflicted
 * as one unit. Financial and wrong-link groups are deferred untouched (Task 6 /
 * RF4). No live gateway knowledge lives here — all writes go through CloudGateway.
 */
internal class MasterPush(
    private val outboxDao: SyncOutboxDao,
    private val gateway: CloudGateway,
    private val reader: MasterEntityReader,
    /** Gate fix SECONDARY: resyncs server row_version in the ack transaction. */
    private val versionWriter: MasterVersionWriter = NoOpMasterVersionWriter,
) {

    private data class Group(
        val entityType: String,
        val entityId: String,
        val ops: List<SyncOutboxEntity>,
        /** Wave #5: groups are split by stamp so a mixed null+stamped entity never wedges the stamped ops. */
        val companyId: String? = null,
    )

    private sealed interface UnitResult {
        data class Ack(val serverVersion: Long? = null) : UnitResult
        data class Fail(val error: String) : UnitResult
        data class Conflict(val error: String) : UnitResult
        data object SkipLocal : UnitResult
        data object Deferred : UnitResult
    }

    suspend fun push(due: List<SyncOutboxEntity>, linkCompanyId: String, now: Long): PushReport {
        var acked = 0
        var failed = 0
        var conflicts = 0
        var deferred = 0
        var skippedLocalOnly = 0

        for (group in coalesce(due)) {
            val result = try {
                process(group, linkCompanyId, now)
            } catch (e: CancellationException) {
                throw e // cancellation is never counted or marked
            } catch (e: Exception) {
                // Unexpected transport/SDK failure: keep the pass alive, fail this group.
                UnitResult.Fail(e::class.java.simpleName)
            }
            when (result) {
                is UnitResult.Ack -> {
                    // Gate fix SECONDARY: ack + local version resync are one
                    // transaction. A crash between the server commit and this
                    // tx replays the keyed/conditional upsert (dedupe) and
                    // resyncs then — never a guessed +1 version.
                    versionWriter.inTransaction {
                        group.ops.map { it.opId }.chunked(SyncEngine.DUE_LIMIT).forEach { outboxDao.ack(it) }
                        result.serverVersion?.let {
                            versionWriter.updateRowVersion(group.entityType, group.entityId, it)
                        }
                    }
                    acked += group.ops.size
                }
                is UnitResult.Fail -> {
                    versionWriter.inTransaction { failGroup(group.ops, result.error, now) }
                    failed += group.ops.size
                }
                is UnitResult.Conflict -> {
                    versionWriter.inTransaction {
                        group.ops.forEach { outboxDao.markConflict(it.opId, result.error) }
                    }
                    conflicts += group.ops.size
                }
                is UnitResult.SkipLocal -> skippedLocalOnly += group.ops.size
                is UnitResult.Deferred -> deferred += group.ops.size
            }
        }
        return PushReport(acked, failed, conflicts, deferred, skippedLocalOnly, false)
    }

    /**
     * LinkedHashMap preserves first appearance; due() already carries rowid
     * order. Wave #5: key includes the company stamp — a legacy mixed group
     * (null-stamped op + relinked-stamped op for the same entity) splits, so
     * the stamped ops push normally and only the inert null/other-stamp ops
     * stay deferred (healing stamps them on relink).
     */
    private fun coalesce(due: List<SyncOutboxEntity>): List<Group> {
        val groups = LinkedHashMap<Triple<String, String, String?>, MutableList<SyncOutboxEntity>>()
        due.forEach { op ->
            groups.getOrPut(Triple(op.entityType, op.entityId, op.companyId)) { mutableListOf() }.add(op)
        }
        return groups.map { (key, ops) -> Group(key.first, key.second, ops, key.third) }
    }

    private suspend fun process(group: Group, linkCompanyId: String, now: Long): UnitResult {
        val table = TABLE[group.entityType]
            ?: return UnitResult.Deferred // financial + unknown types: Task 6 owns them
        // Wrong/unknown company stamp -> inert: never push under a new link (RF4).
        // Null stamp (pre-link/local-mode op, before relink healing) is inert for
        // the same reason; coalesce() keeps it isolated from stamped ops.
        if (group.companyId == null || group.companyId != linkCompanyId) {
            return UnitResult.Deferred
        }

        // expectedVersion = baseRowVersion of the OLDEST op (null -> unconditional).
        // Gate fix TERTIARY: a successful opening-debt RPC bumps the server
        // row_version, so the debt branch refreshes this value from a re-fetch.
        var expected = group.ops.first().baseRowVersion
        val present: Any? = when (group.entityType) {
            "company" -> reader.company(group.entityId)
            "category" -> reader.category(group.entityId)
            "party" -> reader.party(group.entityId)
            "stock_item" -> reader.stockItem(group.entityId)
            "company_preset" -> reader.companyPreset(linkCompanyId, group.entityId)
            "company_custom_preset" -> reader.customPreset(group.entityId)
            "user" -> reader.user(group.entityId)
            else -> null
        }

        // Dv3: local-only identities never leave the device and stay PENDING.
        if (group.entityType == "company" && (present as? CompanyEntity)?.cloudCompanyId == null) {
            // R-T5-1: no company-delete writer exists in this codebase (grep:
            // no OP_DELETE with entityType="company"), so absent-company groups
            // are unreachable in practice; keep them inert rather than guessing.
            return UnitResult.SkipLocal
        }
        // Absent user (soft-deleted): the cloud id was in the row, so resolve the
        // delete target from the oldest op's stored local snapshot (R-T5-1).
        if (group.entityType == "user" && present == null) {
            return absentUserResult(group, expected)
        }
        if (group.entityType == "user" && (present as? LocalUserEntity)?.cloudUserId == null) {
            return UnitResult.SkipLocal
        }

        // Absent locally (soft-deleted tombstone) => server delete unit.
        if (present == null) {
            return outcomeToResult(gateway.deleteMasterRow(table, group.entityId, expected))
        }

        // C5 / Wave #5 opening debt.
        // (i) Locally-created customer (base null) with opening debt set before
        // first push: party payload excludes opening fields, so the party must
        // exist FIRST; then setOpeningDebt; then ack. Any debt failure returns
        // FAILED (retryable) — the retry re-upserts the same PK (dedupe) and
        // retries the debt RPC.
        if (group.entityType == "party" && expected == null) {
            val party = present as PartyEntity
            val row = try {
                PushPayloads.partyPayload(party)
            } catch (e: Exception) {
                return UnitResult.Fail("$MAPPING_ERROR ${e::class.java.simpleName}")
            }
            val upsert = gateway.upsertMaster(table, row, null)
            when (upsert) {
                is RpcOutcome.Rejected -> return UnitResult.Conflict(upsert.message)
                RpcOutcome.Transport -> return UnitResult.Fail(TRANSPORT_ERROR)
                is RpcOutcome.Applied, is RpcOutcome.Duplicate -> Unit
            }
            if (party.openingBalancePaise != 0L) {
                val debt = gateway.setOpeningDebt(
                    partyId = group.entityId,
                    amountRupees = rupees(party.openingBalancePaise),
                    dateIso = party.openingBalanceDate.orEmpty(),
                    note = party.openingBalanceNote,
                )
                when (debt) {
                    is RpcOutcome.Rejected -> return UnitResult.Fail(debt.message)
                    RpcOutcome.Transport -> return UnitResult.Fail(TRANSPORT_ERROR)
                    is RpcOutcome.Applied, is RpcOutcome.Duplicate -> Unit
                }
            }
            return outcomeToResult(upsert)
        }

        // C5: conditional party update -> fetch once, compare opening debt, and
        // apply a debt change BEFORE the upsert (payload excludes opening fields).
        if (group.entityType == "party" && expected != null) {
            val server = gateway.fetchRowsByIds("parties", linkCompanyId, listOf(group.entityId)).firstOrNull()
            val party = present as PartyEntity
            val differs = try {
                server != null && openingDiffers(server, party)
            } catch (e: Exception) {
                return UnitResult.Fail("$MAPPING_ERROR ${e::class.java.simpleName}")
            }
            if (differs) {
                val debt = gateway.setOpeningDebt(
                    partyId = group.entityId,
                    amountRupees = rupees(party.openingBalancePaise),
                    dateIso = party.openingBalanceDate.orEmpty(),
                    note = party.openingBalanceNote,
                )
                if (debt is RpcOutcome.Rejected) return UnitResult.Conflict(debt.message)
                if (debt is RpcOutcome.Transport) return UnitResult.Fail(TRANSPORT_ERROR)
                // Applied/Duplicate: the debt RPC updated the party row, so the
                // pre-debt expected version is stale. Re-fetch the exact server
                // row_version; never assume +1. Missing/malformed -> loud CONFLICT.
                val refreshed = gateway.fetchRowsByIds("parties", linkCompanyId, listOf(group.entityId))
                    .firstOrNull() as? JsonObject
                val fresh = refreshed?.let(::serverRowVersion)
                    ?: return UnitResult.Conflict("$MAPPING_ERROR opening-debt refresh did not return row_version")
                expected = fresh
            } else if (server != null) {
                // Wave #5 (ii): lost-response retry. The debt RPC succeeded
                // server-side (opening now matches -> differs==false) but its
                // response/ack was lost, so the op's base version predates the
                // debt bump. Refresh expected from the current server row_version
                // so the retry upserts clean instead of false VERSION_MISMATCH.
                expected = serverRowVersion(server) ?: expected
            }
        }

        val row = try {
            when (present) {
                is CompanyEntity -> PushPayloads.companyPayload(present)
                is CategoryEntity -> PushPayloads.categoryPayload(present)
                is PartyEntity -> PushPayloads.partyPayload(present)
                is StockItemEntity -> PushPayloads.stockItemPayload(present)
                is CompanyPresetEntity -> PushPayloads.companyPresetPayload(present)
                is CompanyCustomPresetEntity -> PushPayloads.customPresetPayload(present)
                is LocalUserEntity -> PushPayloads.userProfilePayload(present)
                else -> return UnitResult.Fail("$MAPPING_ERROR unsupported entity")
            }
        } catch (e: Exception) {
            // Task 4 M4 deferral: stored-JSON parse failures must never crash the pass.
            return UnitResult.Fail("$MAPPING_ERROR ${e::class.java.simpleName}")
        } ?: return UnitResult.SkipLocal // userProfilePayload null = no cloud id

        return outcomeToResult(gateway.upsertMaster(table, row, expected))
    }

    private fun outcomeToResult(outcome: RpcOutcome): UnitResult = when (outcome) {
        is RpcOutcome.Applied -> UnitResult.Ack(serverRowVersion(outcome.body))
        is RpcOutcome.Duplicate -> UnitResult.Ack(serverRowVersion(outcome.body))
        is RpcOutcome.Rejected -> UnitResult.Conflict(outcome.message)
        RpcOutcome.Transport -> UnitResult.Fail(TRANSPORT_ERROR)
    }

    private suspend fun failGroup(ops: List<SyncOutboxEntity>, error: String, now: Long) {
        ops.forEach { op ->
            val attempt = op.attemptCount + 1
            outboxDao.markFailed(op.opId, attempt, nextAttemptAt(attempt, now), error)
        }
    }

    /**
     * Mirrors CloudImportMapper.rupees(): null/blank server amount is 0 paise;
     * the server's decimal-rupee text converts via Money.fromRupees (2dp HALF_UP).
     */
    private fun openingDiffers(server: JsonObject, party: PartyEntity): Boolean {
        val amount = server.textOrNull("opening_balance")
        val serverPaise = if (amount == null) 0L else Money.fromRupees(amount).paise
        val serverDate = server.textOrNull("opening_balance_date")
        val serverNote = server.textOrNull("opening_balance_note")
        return serverPaise != party.openingBalancePaise ||
            serverDate != party.openingBalanceDate?.takeIf { it.isNotBlank() } ||
            serverNote != party.openingBalanceNote?.takeIf { it.isNotBlank() }
    }

    /**
     * Absent-user delete resolution (R-T5-1). The stored delete payload is the
     * local snapshot: `cloudUserId` is a string for an imported user, an explicit
     * JSON null for a local-only delete (no server counterpart -> ack silently),
     * and absent/unparseable for pre-fix imported ops (stay inert, never guessed).
     */
    private suspend fun absentUserResult(group: Group, expected: Long?): UnitResult {
        val payload = try {
            Json.parseToJsonElement(group.ops.first().payloadJson) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return UnitResult.SkipLocal
        val cloudId = when (val value = payload["cloudUserId"]) {
            null -> return UnitResult.SkipLocal
            JsonNull -> return UnitResult.Ack() // local-only delete: nothing server-side
            is JsonPrimitive -> value.content.takeIf { it.isNotBlank() && it != "null" }
                ?: return UnitResult.SkipLocal
            else -> return UnitResult.SkipLocal
        }
        return outcomeToResult(gateway.deleteMasterRow("user_profiles", cloudId, expected))
    }

    /** JsonNull / blank primitives are null; a literal "null" text is null too. */
    private fun JsonObject.textOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.content
            ?.takeIf { it.isNotBlank() && it != "null" }

    /** Paise -> decimal rupee string (mirror of PushPayloads.rupees). */
    private fun rupees(paise: Long): String =
        BigDecimal.valueOf(paise).movePointLeft(2).toPlainString()

    companion object {
        internal val TABLE = mapOf(
            "company" to "companies",
            "category" to "categories",
            "party" to "parties",
            "stock_item" to "stock_items",
            "company_preset" to "company_presets",
            "company_custom_preset" to "company_custom_presets",
            "user" to "user_profiles",
        )

        internal val BACKOFF_MS = longArrayOf(60_000L, 300_000L, 900_000L, 3_600_000L)
        internal const val MAPPING_ERROR = "mapping"
        internal const val TRANSPORT_ERROR = "Transport"

        internal fun nextAttemptAt(attempt: Int, now: Long): Long {
            val cap = BACKOFF_MS[(attempt - 1).coerceIn(0, BACKOFF_MS.lastIndex)]
            return now + kotlin.random.Random.nextLong(cap * 4 / 5, cap + 1)
        }
    }
}
