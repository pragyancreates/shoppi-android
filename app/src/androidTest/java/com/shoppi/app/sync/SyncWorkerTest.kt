package com.shoppi.app.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker.Result
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.cloud.CloudCompanySnapshot
import com.shoppi.data.cloud.CloudGateway
import com.shoppi.data.cloud.CloudProfile
import com.shoppi.data.cloud.GatewayAuthResult
import com.shoppi.data.cloud.SyncChange
import com.shoppi.data.cloud.sync.ProductionFinancialEntityReader
import com.shoppi.data.cloud.sync.ProductionFinancialEntityWriter
import com.shoppi.data.cloud.sync.ProductionMasterEntityReader
import com.shoppi.data.cloud.sync.ProductionRoomMergeWriter
import com.shoppi.data.cloud.sync.PushPayloads
import com.shoppi.data.cloud.sync.RpcOutcome
import com.shoppi.data.cloud.sync.SyncEngine
import com.shoppi.data.cloud.sync.SyncTrigger
import com.shoppi.data.sync.SyncStateKeys
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** M23 T8 instrumented worker test: TestWorkerBuilder + a fake engine provider. */
@RunWith(AndroidJUnit4::class)
class SyncWorkerTest {
    private lateinit var context: Context
    private lateinit var db: ShoppiDatabase
    private val originalProvider = SyncWorker.provider
    private val link = "cloud-company-1"
    private val now = 1_800_000_000_000L

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ShoppiDatabase::class.java)
            .allowMainThreadQueries().build()
        SyncGraph.clearForTests()
    }

    @After fun tearDown() {
        SyncWorker.provider = originalProvider
        SyncGraph.clearForTests()
        db.close()
    }

    private fun link(hasSession: Boolean) = runBlocking {
        if (hasSession) db.syncStateDao().put(SyncStateEntity("cloud_session", "s", now))
        db.syncStateDao().put(SyncStateEntity("cloud_company_id", link, now))
        db.syncStateDao().put(SyncStateEntity(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT, now.toString(), now))
    }

    private fun engine(gw: FakeGateway, hasSession: Boolean) = SyncEngine(
        outboxDao = db.syncOutboxDao(),
        syncStateDao = db.syncStateDao(),
        gateway = gw,
        entityReader = ProductionMasterEntityReader(db),
        hasSession = { hasSession },
        clock = object : com.shoppi.data.clock.Clock { override fun nowMillis() = now },
        financialReader = ProductionFinancialEntityReader(db) { link },
        financialWriter = ProductionFinancialEntityWriter(db) { link },
        mergeWriter = ProductionRoomMergeWriter(db) { link },
        hasLocalBusinessRows = { false },
    )

    private fun worker(hasSession: Boolean, gw: FakeGateway): SyncWorker {
        SyncWorker.provider = object : SyncEngineProvider {
            override suspend fun current() = engine(gw, hasSession)
        }
        return TestListenableWorkerBuilder.from(context, SyncWorker::class.java)
            .setInputData(SyncWorker.inputData(SyncTrigger.MANUAL))
            .build()
    }

    @Test fun ineligibleWorkerSucceedsWithZeroEngineCalls() {
        link(hasSession = false)
        val gw = FakeGateway()
        val result = runBlocking { worker(hasSession = false, gw).doWork() }

        assertThat(result).isEqualTo(Result.success())
        assertThat(gw.calls).isEmpty()
    }

    @Test fun eligibleWorkerRunsPassOnce() {
        link(hasSession = true)
        val gw = FakeGateway()
        val result = runBlocking { worker(hasSession = true, gw).doWork() }

        assertThat(result).isEqualTo(Result.success())
        assertThat(gw.calls.count { it == "fetchChangeLog" }).isEqualTo(1)
    }

    @Test fun containedEngineFailureRetries() {
        link(hasSession = true)
        val gw = FakeGateway().also { it.failWith = IllegalStateException("transport") }
        val result = runBlocking { worker(hasSession = true, gw).doWork() }

        assertThat(result).isEqualTo(Result.retry())
        assertThat(runBlocking { db.syncStateDao().getByKey(SyncStateKeys.SYNC_LAST_RESULT)?.value })
            .isEqualTo("PULL_ERROR")
    }

    @Test fun cancellationPropagatesFromEngine() {
        link(hasSession = true)
        val gw = FakeGateway().also { it.failWith = CancellationException("cancelled") }
        val thrown = runCatching { runBlocking { worker(hasSession = true, gw).doWork() } }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(CancellationException::class.java)
    }

    @Test fun headlessDefaultProviderResolvesEngineWithoutActivity() = runBlocking {
        // Simulates a WorkManager-only process start: no MainActivity has been
        // created, SyncGraph was cleared, and the default provider must lazily
        // initialize/re-publish the process graph from Application's appContext.
        SyncWorker.provider = originalProvider
        // A worker can reopen a store, but cannot perform first installation.
        com.shoppi.app.di.processAppGraph(context).init(allowFirstInstall = true)
        SyncGraph.clearForTests()
        SyncGraph.appContext = context

        val resolved = originalProvider.current()

        val configured = com.shoppi.app.di.AppGraph(context).isCloudConfigured()
        if (configured) {
            assertThat(resolved).isNotNull()
            assertThat(SyncGraph.engineProvider).isNotNull()
            assertThat(SyncGraph.schedulingDeps).isNotNull()
        } else {
            assertThat(resolved).isNull()
        }
    }

    @Test fun constrainedRequestsAndCoalescing() {
        val request = SyncScheduling.request(SyncTrigger.MANUAL).workSpec
        assertThat(request.expedited).isEqualTo(android.os.Build.VERSION.SDK_INT >= 31)
        assertThat(request.constraints.requiredNetworkType).isEqualTo(androidx.work.NetworkType.CONNECTED)
        assertThat(SyncScheduling.periodicRequest().workSpec.constraints.requiresBatteryNotLow()).isTrue()
        try {
            WorkManagerTestInitHelper.initializeTestWorkManager(context)
        } catch (_: Exception) {
            // The app Application may already have initialized WorkManager.
        }
        // If the app process already initialized WorkManager, the default
        // singleton is still usable for the unique-work assertion.
        // The first expedited worker can start before the second enqueue.
        // Keep it from bootstrapping the process graph over our test eligibility.
        SyncWorker.provider = object : SyncEngineProvider {
            override suspend fun current(): SyncEngine? = null
        }
        SyncGraph.schedulingDeps = object : SyncSchedulingDeps {
            override fun isConfigured() = true
            override suspend fun isEligible() = true
            override suspend fun lastForegroundAt(): Long? = null
            override suspend fun stampForeground(nowMillis: Long) = Unit
        }
        runBlocking<Unit> {
            val manager = androidx.work.WorkManager.getInstance(context)
            fun infos(): List<androidx.work.WorkInfo> =
                manager.getWorkInfosForUniqueWork(SyncScheduling.UNIQUE_NOW).get(10, java.util.concurrent.TimeUnit.SECONDS)
            suspend fun enqueue(trigger: SyncTrigger) {
                checkNotNull(SyncScheduling.enqueueNow(context, trigger)).result
                    .get(10, java.util.concurrent.TimeUnit.SECONDS)
            }
            enqueue(SyncTrigger.FOREGROUND)
            val firstId = infos().single().id
            enqueue(SyncTrigger.CONNECTIVITY)
            val second = infos()
            assertThat(second).hasSize(1) // unique name coalesced
            assertThat(second[0].id).isEqualTo(firstId)
        }
    }

    /** Minimal gateway: no live Supabase; only the change-log read is exercised. */
    private class FakeGateway : CloudGateway {
        val calls = mutableListOf<String>()
        var failWith: Throwable? = null

        private fun record(name: String) {
            calls += name
            failWith?.let { throw it }
        }
        override suspend fun signInWithPassword(email: String, password: String): GatewayAuthResult =
            GatewayAuthResult.InvalidCredentials
        override suspend fun signInWithGoogleIdToken(idToken: String): GatewayAuthResult =
            GatewayAuthResult.InvalidCredentials
        override suspend fun fetchProfileAndCompany(authUserId: String): Pair<CloudProfile?, CloudCompanySnapshot?> =
            null to null
        override suspend fun isMaintenanceMode(): Boolean = false
        override suspend fun currentUserEmail(): String? = null
        override suspend fun revokeSession() = Unit
        override suspend fun fetchCompanyById(companyId: String): JsonObject? = null
        override suspend fun fetchPage(table: String, companyId: String, from: Int, to: Int): List<JsonObject> = emptyList()
        override suspend fun fetchCount(table: String, companyId: String): Int = 0
        override suspend fun upsertMaster(table: String, row: JsonObject, expectedVersion: Long?): RpcOutcome =
            RpcOutcome.Transport
        override suspend fun deleteMasterRow(table: String, id: String, expectedVersion: Long?): RpcOutcome =
            RpcOutcome.Transport
        override suspend fun createInvoiceV2(payload: JsonObject, items: JsonArray, idempotencyKey: String, clientInvoiceId: String): RpcOutcome =
            RpcOutcome.Transport
        override suspend fun deleteInvoiceRpc(invoiceId: String): RpcOutcome = RpcOutcome.Transport
        override suspend fun createReceiptV2(payload: JsonObject, idempotencyKey: String, clientVoucherId: String): RpcOutcome =
            RpcOutcome.Transport
        override suspend fun deleteReceiptRpc(voucherId: String): RpcOutcome = RpcOutcome.Transport
        override suspend fun setOpeningDebt(partyId: String, amountRupees: String, dateIso: String, note: String?): RpcOutcome =
            RpcOutcome.Transport
        override suspend fun createPurchaseOrderV2(payload: JsonObject, items: JsonArray, idempotencyKey: String, clientPoId: String): RpcOutcome =
            RpcOutcome.Transport
        override suspend fun updatePurchaseOrderRpc(poId: String, payload: JsonObject, items: JsonArray): RpcOutcome =
            RpcOutcome.Transport
        override suspend fun cancelPurchaseOrderRpc(poId: String): RpcOutcome = RpcOutcome.Transport
        override suspend fun receivePurchaseOrderV2(poId: String, items: JsonArray, idempotencyKey: String, notes: String?, clientReceiptId: String): RpcOutcome =
            RpcOutcome.Transport
        override suspend fun recordMovementV2(call: PushPayloads.MovementCall): RpcOutcome = RpcOutcome.Transport
        override suspend fun fetchChangeLog(companyId: String, afterSeq: Long, limit: Int): List<SyncChange> {
            record("fetchChangeLog")
            return emptyList()
        }
        override suspend fun fetchRowsByIds(table: String, companyId: String, ids: List<String>, idColumn: String): List<JsonObject> =
            emptyList()
        override suspend fun minChangeSeq(companyId: String): Long? = 0L
        override suspend fun maxChangeSeq(companyId: String): Long = 0L
    }
}
