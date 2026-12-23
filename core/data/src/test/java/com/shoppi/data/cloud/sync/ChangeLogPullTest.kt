@file:Suppress("unused")
package com.shoppi.data.cloud.sync

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.cloud.CloudCompanySnapshot
import com.shoppi.data.cloud.CloudGateway
import com.shoppi.data.cloud.CloudProfile
import com.shoppi.data.cloud.GatewayAuthResult
import com.shoppi.data.cloud.SyncChange
import com.shoppi.database.dao.SyncStateDao
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Test

/** JVM-task-7: pure cursor math, grouping, bootstrap, repair predicates. Fake gateway only. */
class ChangeLogPullTest {

    private class StateDao : SyncStateDao {
        val map = linkedMapOf<String, String>()
        override suspend fun getByKey(key: String) = map[key]?.let { SyncStateEntity(key, it, 1L) }
        override suspend fun put(state: SyncStateEntity) { map[state.key] = state.value }
        override suspend fun deleteByKey(key: String) { map.remove(key) }
    }

    internal open class StubGateway : CloudGateway {
        override suspend fun signInWithPassword(e: String, p: String): GatewayAuthResult = GatewayAuthResult.InvalidCredentials
        override suspend fun signInWithGoogleIdToken(t: String): GatewayAuthResult = GatewayAuthResult.InvalidCredentials
        override suspend fun fetchProfileAndCompany(a: String): Pair<CloudProfile?, CloudCompanySnapshot?> = null to null
        override suspend fun isMaintenanceMode() = false
        override suspend fun currentUserEmail() = null
        override suspend fun revokeSession() = Unit
        override suspend fun fetchCompanyById(id: String): JsonObject? = null
        override suspend fun fetchPage(t: String, c: String, f: Int, to: Int) = emptyList<JsonObject>()
        override suspend fun fetchCount(t: String, c: String) = 0
        override suspend fun upsertMaster(t: String, r: JsonObject, v: Long?) = RpcOutcome.Transport
        override suspend fun deleteMasterRow(t: String, id: String, v: Long?) = RpcOutcome.Transport
        override suspend fun createInvoiceV2(p: JsonObject, i: JsonArray, k: String, c: String) = RpcOutcome.Transport
        override suspend fun deleteInvoiceRpc(id: String) = RpcOutcome.Transport
        override suspend fun createReceiptV2(p: JsonObject, k: String, c: String) = RpcOutcome.Transport
        override suspend fun deleteReceiptRpc(id: String) = RpcOutcome.Transport
        override suspend fun setOpeningDebt(p: String, a: String, d: String, n: String?) = RpcOutcome.Transport
        override suspend fun createPurchaseOrderV2(p: JsonObject, i: JsonArray, k: String, c: String) = RpcOutcome.Transport
        override suspend fun updatePurchaseOrderRpc(id: String, p: JsonObject, i: JsonArray) = RpcOutcome.Transport
        override suspend fun cancelPurchaseOrderRpc(id: String) = RpcOutcome.Transport
        override suspend fun receivePurchaseOrderV2(p: String, i: JsonArray, k: String, n: String?, c: String) = RpcOutcome.Transport
        override suspend fun recordMovementV2(call: PushPayloads.MovementCall) = RpcOutcome.Transport
        override suspend fun fetchChangeLog(c: String, a: Long, l: Int) = emptyList<SyncChange>()
        override suspend fun fetchRowsByIds(t: String, c: String, ids: List<String>, col: String) = emptyList<JsonObject>()
        override suspend fun minChangeSeq(c: String): Long? = null
        override suspend fun maxChangeSeq(c: String): Long = 0L
    }

    @Test fun appliedCursorReachesSparseHead() {
        assertThat(ChangeLogPull.advanceCursor(0L, 1200L, emptyList())).isEqualTo(1200L)
        assertThat(ChangeLogPull.advanceCursor(400L, 1000L, emptyList())).isEqualTo(1000L)
    }

    @Test fun advanceCursorStopsBeforeDeferredSeq() {
        // Deferred seq 200 -> cursor must stop at 199, even though max is 900.
        assertThat(ChangeLogPull.advanceCursor(0L, 900L, listOf(200L, 450L))).isEqualTo(199L)
    }

    @Test fun advanceCursorNeverGoesBackwards() {
        // Deferred seq at/below cursor cannot drag the cursor back.
        // A stale deferred seq (<= cursor) clamps to the cursor, never backwards.
        assertThat(ChangeLogPull.advanceCursor(500L, 520L, listOf(100L, 500L))).isEqualTo(500L)
        assertThat(ChangeLogPull.advanceCursor(700L, 700L, emptyList())).isEqualTo(700L)
    }

    @Test fun advanceCursorEmptyFetch() {
        // No new rows: fetchedMaxSeq == cursor -> cursor unchanged.
        assertThat(ChangeLogPull.advanceCursor(42L, 42L, emptyList())).isEqualTo(42L)
    }

    @Test fun groupLatestWinsPerEntity() {
        val changes = listOf(
            SyncChange(1L, "parties", "p1", "INSERT"),
            SyncChange(2L, "parties", "p2", "INSERT"),
            SyncChange(3L, "parties", "p1", "UPDATE"),
            SyncChange(4L, "stock_items", "i1", "DELETE"),
        )
        val groups = ChangeLogPull.groupLatest(changes)
        assertThat(groups).hasSize(3)
        assertThat(groups.map { it.seq }).containsExactly(2L, 3L, 4L).inOrder()
        assertThat(groups.first { it.entityId == "p1" }.op).isEqualTo("UPDATE")
        assertThat(groups.first { it.table == "stock_items" }.op).isEqualTo("DELETE")
    }

    @Test fun bootstrapSetsMaxSeqWithoutApplying() = runBlocking {
        val state = StateDao()
        var logCalls = 0
        val gw = object : StubGateway() {
            override suspend fun maxChangeSeq(c: String): Long = 42L
            override suspend fun fetchChangeLog(c: String, a: Long, l: Int): List<SyncChange> {
                logCalls++
                return emptyList()
            }
        }
        val seq = ChangeLogPull.bootstrapCursor(gw, state, "c1", 0L)
        assertThat(seq).isEqualTo(42L)
        assertThat(state.map[com.shoppi.data.sync.SyncStateKeys.SYNC_CURSOR_SEQ]).isEqualTo("42")
        assertThat(logCalls).isEqualTo(0) // no apply of pre-import history
    }

    @Test fun behindRetentionDetection() {
        assertThat(ChangeLogPull.needsRepair(5L, 10L, null, 0L, SyncTrigger.PERIODIC)).isTrue()
        assertThat(ChangeLogPull.needsRepair(10L, 10L, null, 0L, SyncTrigger.PERIODIC)).isFalse()
        // Null min seq with a live cursor => purged log => repair needed.
        assertThat(ChangeLogPull.needsRepair(5L, null, null, 0L, SyncTrigger.PERIODIC)).isTrue()
        // Fresh device (cursor==0) uses bootstrap/delta, not retention repair.
        assertThat(ChangeLogPull.needsRepair(0L, 10L, null, 0L, SyncTrigger.PERIODIC)).isFalse()
    }

    @Test fun repairTriggerByAgeAndTrigger() {
        val old = 1_000_000L
        val now = old + 8L * 24 * 60 * 60 * 1000L
        assertThat(ChangeLogPull.needsRepair(0L, 1L, old, now, SyncTrigger.MANUAL)).isTrue()
        assertThat(ChangeLogPull.needsRepair(0L, 1L, old, now, SyncTrigger.FOREGROUND)).isTrue()
        assertThat(ChangeLogPull.needsRepair(0L, 1L, old, now, SyncTrigger.PERIODIC)).isFalse()
        assertThat(ChangeLogPull.needsRepair(0L, 1L, old, old + 1000L, SyncTrigger.MANUAL)).isFalse()
    }
    @Test fun bootstrapIsNoOpWhenCursorAlreadyAdvanced() = runBlocking {
        val state = StateDao()
        state.map[com.shoppi.data.sync.SyncStateKeys.SYNC_CURSOR_SEQ] = "10"
        var headCalls = 0
        val gw = object : StubGateway() {
            override suspend fun maxChangeSeq(c: String): Long { headCalls++; return 42L }
        }
        // F6: a non-zero cursor means entries may still be unapplied; never skip them.
        assertThat(ChangeLogPull.bootstrapCursor(gw, state, "c1", 10L)).isEqualTo(10L)
        assertThat(headCalls).isEqualTo(0)
        assertThat(state.map[com.shoppi.data.sync.SyncStateKeys.SYNC_CURSOR_SEQ]).isEqualTo("10")
        // Wave #5: explicit marker still stamped so the legacy guard never re-fires.
        assertThat(state.map[com.shoppi.data.sync.SyncStateKeys.SYNC_BOOTSTRAPPED]).isEqualTo("1")
    }

    @Test fun bootstrapStampsMarkerForLegitimateEmptyLogZeroCursor() = runBlocking {
        val state = StateDao()
        val gw = object : StubGateway() {
            override suspend fun maxChangeSeq(c: String): Long = 0L
        }
        assertThat(ChangeLogPull.bootstrapCursor(gw, state, "c1", 0L)).isEqualTo(0L)
        assertThat(state.map[com.shoppi.data.sync.SyncStateKeys.SYNC_BOOTSTRAPPED]).isEqualTo("1")
        assertThat(state.map[com.shoppi.data.sync.SyncStateKeys.SYNC_CURSOR_SEQ]).isEqualTo("0")
    }

    @Test fun bootstrapUsesCapturedPreDownloadHeadWithoutProbingGateway() = runBlocking {
        val state = StateDao()
        var headCalls = 0
        val gw = object : StubGateway() {
            override suspend fun maxChangeSeq(c: String): Long { headCalls++; return 99L }
        }
        val seq = ChangeLogPull.bootstrapCursor(gw, state, "c1", 0L, capturedHeadSeq = 42L)
        assertThat(seq).isEqualTo(42L)
        assertThat(headCalls).isEqualTo(0)
        assertThat(state.map[com.shoppi.data.sync.SyncStateKeys.SYNC_CURSOR_SEQ]).isEqualTo("42")
        assertThat(state.map[com.shoppi.data.sync.SyncStateKeys.SYNC_BOOTSTRAPPED]).isEqualTo("1")
    }
}
