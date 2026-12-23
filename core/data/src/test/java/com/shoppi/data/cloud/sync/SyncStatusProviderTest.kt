package com.shoppi.data.cloud.sync

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.sync.SyncStateKeys
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.dao.SyncStateDao
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** M23 Task 9: sync status read model and version-conflict ordering (fake seams). */
class SyncStatusProviderTest {

    private val state = LinkedHashMap<String, String>()
    private val stateDao = object : SyncStateDao {
        override suspend fun getByKey(key: String): SyncStateEntity? =
            state[key]?.let { SyncStateEntity(key, it, 1L) }
        override suspend fun put(value: SyncStateEntity) { state[value.key] = value.value }
        override suspend fun deleteByKey(key: String) { state.remove(key) }
    }
    private val ops = mutableListOf<SyncOutboxEntity>()
    private val outboxDao = object : SyncOutboxDao {
        override suspend fun scanPage(after: Long, through: Long, now: Long, limit: Int, type: String?, company: String?) =
            fakePage(after, through, now, limit, type, company)
        override suspend fun insert(entry: SyncOutboxEntity) { ops += entry }
        override suspend fun pending(limit: Int): List<SyncOutboxEntity> = ops.take(limit)
        override suspend fun updateStatus(opId: String, status: String, error: String?) = Unit
        override suspend fun due(nowMillis: Long, limit: Int): List<SyncOutboxEntity> = emptyList()
        override suspend fun ack(opIds: List<String>) { ops.removeAll { it.opId in opIds } }
        override suspend fun markFailed(opId: String, attempt: Int, nextAttemptAt: Long, error: String) = Unit
        override suspend fun markConflict(opId: String, error: String) = Unit
        override suspend fun pendingForEntity(entityType: String, entityId: String): List<SyncOutboxEntity> = emptyList()
        override suspend fun allNonTerminalForType(entityType: String, limit: Int): List<SyncOutboxEntity> = emptyList()
        override suspend fun countPending(): Int = ops.count { it.status != "CONFLICT" }
        override suspend fun conflicts(): List<SyncOutboxEntity> = ops.filter { it.status == "CONFLICT" }
        override suspend fun stampNullCompany(companyId: String): Int = 0
    }

    @Test
    fun `snapshot reads stamps counts company status and latest sync time`() = runBlocking {
        state[SyncStateKeys.SYNC_LAST_PULL_AT] = "2000"
        state[SyncStateKeys.SYNC_LAST_PUSH_AT] = "3000"
        state[SyncStateKeys.SYNC_LAST_RESULT] = "PULL_FAILED"
        state["cloud_company_id"] = "cloud-company-1"
        state["cloud_company_status"] = "suspended"
        ops += op("p1", "PENDING")
        ops += op("c1", "CONFLICT")

        val snapshot = SyncStatusProvider(
            stateDao, outboxDao, SyncEntityTitleReader { _, _ -> "Synthetic Store" },
        ).snapshot()

        assertThat(snapshot.linkedCompanyName).isEqualTo("Synthetic Store")
        assertThat(snapshot.lastSyncAtMillis).isEqualTo(3000L)
        assertThat(snapshot.lastResult).isEqualTo("PULL_FAILED")
        assertThat(snapshot.pendingCount).isEqualTo(1)
        assertThat(snapshot.conflictCount).isEqualTo(1)
        assertThat(snapshot.suspended).isTrue()
    }

    @Test
    fun `conflict row uses resolved title and falls back defensively when reader throws`() = runBlocking {
        ops += op("c1", "CONFLICT", entityType = "invoices", entityId = "abcdef1234567890")
        ops += op("c2", "CONFLICT", entityType = "parties", entityId = "zzzzzzzz1111")
        val reader = SyncEntityTitleReader { _, id ->
            if (id.startsWith("abc")) "INV-42" else throw IllegalStateException("missing entity")
        }

        val rows = SyncStatusProvider(stateDao, outboxDao, reader).conflicts()

        assertThat(rows).hasSize(2)
        assertThat(rows[0].title).isEqualTo("INV-42")
        assertThat(rows[1].title).isEqualTo("parties zzzzzzzz")
        assertThat(rows[0].opId).isEqualTo("c1")
    }

    @Test
    fun `conflict kind classifier pins the engine markers`() {
        assertThat(classifySyncConflict("$OUTCOME_FINGERPRINT_MISMATCH server text")).isEqualTo(SyncConflictKind.FINGERPRINT)
        assertThat(classifySyncConflict("$OUTCOME_POST_PUSH_EDIT Invoice changed locally")).isEqualTo(SyncConflictKind.POST_PUSH_EDIT)
        assertThat(classifySyncConflict("Invoice number INV-1 is already in use. Refresh the invoice number and try again."))
            .isEqualTo(SyncConflictKind.INVOICE_NUMBER)
        assertThat(classifySyncConflict(versionMismatch("stale").message)).isEqualTo(SyncConflictKind.VERSION)
        assertThat(classifySyncConflict("some other refusal")).isEqualTo(SyncConflictKind.OTHER)
        assertThat(classifySyncConflict(null)).isEqualTo(SyncConflictKind.OTHER)
    }

    @Test
    fun `version conflict discards before the manual pass and reports unknown op`() = runBlocking {
        val log = mutableListOf<String>()
        val conflict = op("op-1", "CONFLICT", entityType = "invoices", entityId = "inv-1")

        val found = resolveVersionConflictOps(
            opId = "op-1",
            conflicts = { listOf(conflict) },
            discard = { type, id -> log += "discard:$type:$id"; 1 },
            runPass = { trigger -> log += "pass:$trigger"; SyncPassResult(SyncEngine.EMPTY_REPORT, cursorSeq = 0) },
        )
        assertThat(found).isTrue()
        assertThat(log).containsExactly("discard:invoices:inv-1", "pass:MANUAL").inOrder()

        log.clear()
        val missing = resolveVersionConflictOps(
            opId = "nope",
            conflicts = { listOf(conflict) },
            discard = { _, _ -> log += "discard"; 0 },
            runPass = { log += "pass"; SyncPassResult(SyncEngine.EMPTY_REPORT, cursorSeq = 0) },
        )
        assertThat(missing).isFalse()
        assertThat(log).isEmpty()
    }

    private fun op(
        id: String,
        status: String,
        entityType: String = "companies",
        entityId: String = "entity-$id",
    ) = SyncOutboxEntity(
        opId = id,
        entityType = entityType,
        entityId = entityId,
        opType = "UPDATE",
        payloadJson = "{}",
        baseRowVersion = null,
        createdAt = 100L,
        status = status,
        error = "server message",
    )
}
