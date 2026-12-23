package com.shoppi.data.cloud

import androidx.room.Room
import androidx.room.RoomDatabase
import com.shoppi.data.cloud.sync.SnapshotMerge
import java.util.concurrent.atomic.AtomicInteger

import com.shoppi.data.cloud.sync.FakeSyncGateway
import com.shoppi.data.cloud.sync.ProductionFinancialEntityReader
import com.shoppi.data.cloud.sync.ProductionFinancialEntityWriter
import com.shoppi.data.cloud.sync.ProductionMasterEntityReader
import com.shoppi.data.cloud.sync.ProductionRoomMergeWriter
import com.shoppi.data.cloud.sync.SyncEngine
import com.shoppi.data.cloud.sync.SyncTrigger

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.sync.SyncStateKeys
import com.shoppi.data.voucher.VoucherBackfillRepository
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.NotificationEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.SyncStateEntity
import com.shoppi.database.security.DatabaseKeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * M22 Task 5: the atomic import repository. Everything here is synthetic
 * (`example.invalid`, `Synthetic Store`, `synthetic-*`) — no real store data.
 * Bundles are assembled through the real T3/T4 mapper + derivation pipeline so
 * the DB-side re-derivation is checked against the exact predicates it mirrors.
 */
@RunWith(AndroidJUnit4::class)
class CloudImportRepositoryTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: TestClock

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_cloud_import_test_$suffix.preferences_pb")
        databaseName = "shoppi_cloud_import_test_$suffix.db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = TestClock(NOW)
        db = runBlocking { dbProvider.database() }
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) db.close()
        try { runBlocking { keyManager.clearForTests() } } catch (_: Exception) {}
        if (::dataStoreScope.isInitialized) {
            dataStoreScope.cancel()
            runBlocking { dataStoreScope.coroutineContext[Job]?.join() }
        }
        context.deleteDatabase(databaseName)
        val path = context.getDatabasePath(databaseName).path
        File(path).delete(); File("$path-journal").delete()
        File("$path-wal").delete(); File("$path-shm").delete()
        if (::dataStoreFile.isInitialized) dataStoreFile.delete()
    }

    // ---------------------------------------------------------------- tests

    @Test fun stagedImportAndRepair20k(): Unit = runBlocking {
        val name = "scale-$databaseName"
        val sql = AtomicInteger()
        val store = Room.databaseBuilder(context, ShoppiDatabase::class.java, name)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .setQueryCallback(object : RoomDatabase.QueryCallback {
                override fun onQuery(sqlQuery: String, bindArgs: List<Any?>) { sql.incrementAndGet() }
            }, java.util.concurrent.Executor { it.run() })
            .build()
        val wal = File(context.getDatabasePath(name).path + "-wal")
        val runtime = Runtime.getRuntime()
        suspend fun measure(label: String, block: suspend () -> Unit) {
            sql.set(0)
            var peak = 0L
            var bytes = 0L
            val timer = java.util.Timer(true)
            val sample = object : java.util.TimerTask() {
                @Synchronized override fun run() {
                    peak = maxOf(peak, runtime.totalMemory() - runtime.freeMemory())
                    bytes = maxOf(bytes, wal.length())
                }
            }
            timer.schedule(sample, 0L, 20L)
            try { block() } finally {
                timer.cancel()
                sample.run()
                android.util.Log.i("SY08", "$label heap=$peak sql=${sql.get()} wal=$bytes")
            }
        }
        fun row(i: Int) = invoice().copy(id = "scale$i", invoiceNo = "INV/$i", voucherId = null)
        try {
            store.openHelper.writableDatabase
            measure("import") {
                val bundle = mapped(fullDownload(
                    invoices = List(20000, ::row), invoiceItems = emptyList(), serials = emptyList(),
                    vouchers = emptyList(), allocations = emptyList(),
                    purchaseOrders = emptyList(), purchaseOrderItems = emptyList(),
                    purchaseOrderReceipts = emptyList(), purchaseOrderReceiptItems = emptyList(),
                    movements = emptyList(), items = emptyList(),
                ))
                val result = CloudImportRepository(TransactionRunner { store }, clock)
                    .importStore(bundle, ImportTarget.FIRST_RUN, ADMIN_ID)
                check(result is CloudImportResult.Success) { result.toString() }
            }
            repeat(100) {
                store.syncOutboxDao().insert(SyncOutboxEntity(
                    opId = "op$it", entityType = "invoice", entityId = "scale$it",
                    opType = "UPSERT", payloadJson = "{}", baseRowVersion = null, createdAt = 1L,
                    status = "CONFLICT", error = null, companyId = COMPANY_ID,
                ))
            }
            val gw = FakeSyncGateway()
            gw.companyRow = cloudJson.encodeToJsonElement(CloudCompanyDto.serializer(), fullDownload().company) as kotlinx.serialization.json.JsonObject
            gw.countFor = { if (it == "invoices") 20000 else if (it == "parties") 1 else 0 }
            gw.pageFor = { table, from ->
                when (table) {
                    "invoices" -> (from until minOf(from + 1000, 20000)).map {
                        cloudJson.encodeToJsonElement(CloudInvoiceDto.serializer(), row(it).copy(buyerName = "Updated")) as kotlinx.serialization.json.JsonObject
                    }
                    "parties" -> listOf(cloudJson.encodeToJsonElement(CloudPartyDto.serializer(), customer()) as kotlinx.serialization.json.JsonObject)
                    else -> emptyList()
                }
            }
            measure("repair") {
                val result = SnapshotMerge(CloudDownloader(gw), gw, ProductionRoomMergeWriter(store) { COMPANY_ID },
                    store.syncOutboxDao(), store.syncStateDao(), COMPANY_ID, NOW - 1).repair()
                check(result.deferred == 100 && result.upserted == 19902) { result.toString() }
            }
            store.query("SELECT count(*), sum(buyer_name = 'Updated') FROM invoices", null).use {
                check(it.moveToFirst() && it.getInt(0) == 20000 && it.getInt(1) == 19900)
            }
        } finally {
            store.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun happyPathImportsAllTablesReconcilesSyncStateAndWritesNoOutbox(): Unit = runBlocking {
        val revisions = com.shoppi.data.invoiceCheck(db, COMPANY_ID)
        val bundle = mapped(fullDownload())

        val result = repository().importStore(bundle, ImportTarget.FIRST_RUN, ADMIN_ID)
        revisions(true)

        val success = result as? CloudImportResult.Success
        assertThat(success).isNotNull()
        val summary = success!!.summary
        assertThat(summary.companyId).isEqualTo(COMPANY_ID)
        assertThat(summary.counts).isEqualTo(CloudCounts(1, 1, 1, 3, 1, 1))
        assertThat(summary.invoiceGrandTotalPaise).isEqualTo(118_000L)
        assertThat(summary.stockSumMilli).isEqualTo(12_500L)
        assertThat(summary.derivedDebtPaise).isEqualTo(140_000L)
        assertThat(summary.skippedPartyCount).isEqualTo(0)
        assertThat(summary.stockDriftWarnings).isEqualTo(0)

        // Every inserted table has rows, sequences seeded, outbox untouched.
        for (table in BUSINESS_TABLES) assertThat(countRows(table)).isGreaterThan(0)
        assertThat(db.numberSequenceDao().get(COMPANY_ID, "INV", "20261216")).isNotNull()
        assertThat(db.numberSequenceDao().get(COMPANY_ID, "RCPT", "20261216")).isNotNull()
        assertThat(countRows("sync_outbox")).isEqualTo(0)

        // sync_state keys (Dv6 status carrier + device id).
        assertThat(db.syncStateDao().getByKey("cloud_company_id")?.value).isEqualTo(COMPANY_ID)
        assertThat(db.syncStateDao().getByKey("cloud_company_status")?.value).isEqualTo("active")
        assertThat(db.syncStateDao().getByKey("cloud_last_company_id")?.value).isEqualTo(COMPANY_ID)
        val deviceId = db.syncStateDao().getByKey("device_id")?.value
        assertThat(deviceId).isNotEmpty()
        assertThat(UUID.fromString(deviceId)).isNotNull()
    }

    /** M23 T8: bootstrap hook fires once, AFTER commit, with the imported company id. */
    @Test
    fun afterCommitHookInvokedOnceWithImportedCompanyId(): Unit = runBlocking {
        var calls = 0
        var seen: String? = null
        val repo = CloudImportRepository(TransactionRunner(dbProvider), clock) { companyId, _ ->
            calls++
            seen = companyId
        }

        val result = repo.importStore(mapped(fullDownload()), ImportTarget.FIRST_RUN, ADMIN_ID)

        assertThat(result).isInstanceOf(CloudImportResult.Success::class.java)
        assertThat(calls).isEqualTo(1)
        assertThat(seen).isEqualTo(COMPANY_ID)
        // The hook sees committed state.
        assertThat(db.companyDao().getById(COMPANY_ID)).isNotNull()
    }

    /** M23 T8: a failing bootstrap must not fail a committed import. */
    @Test
    fun afterCommitFailureDoesNotFailCommittedImport(): Unit = runBlocking {
        val repo = CloudImportRepository(TransactionRunner(dbProvider), clock) { _, _ ->
            throw IllegalStateException("bootstrap failed")
        }

        val result = repo.importStore(mapped(fullDownload()), ImportTarget.FIRST_RUN, ADMIN_ID)

        assertThat(result).isInstanceOf(CloudImportResult.Success::class.java)
        assertThat(db.companyDao().getById(COMPANY_ID)).isNotNull()
    }

    @Test
    fun importClearsCursorProvenanceAndHookReceivesCapturedPreDownloadHead(): Unit = runBlocking {
        val staleKeys = listOf(
            SyncStateKeys.SYNC_CURSOR_SEQ,
            SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT,
            SyncStateKeys.SYNC_LAST_SNAPSHOT_COUNTS,
            SyncStateKeys.SYNC_LAST_PULL_AT,
            SyncStateKeys.SYNC_LAST_PUSH_AT,
            SyncStateKeys.SYNC_LAST_RESULT,
            SyncStateKeys.SYNC_LAST_ERROR,
            SyncStateKeys.SYNC_BOOTSTRAPPED,
        )
        staleKeys.forEach { db.syncStateDao().put(SyncStateEntity(it, "stale", 1L)) }
        var seenHead: Long? = -1L
        val repo = CloudImportRepository(TransactionRunner(dbProvider), clock) { _, head ->
            seenHead = head
        }
        val base = mapped(fullDownload())

        val result = repo.importStore(
            base.copy(capturedHeadSeq = 77L), ImportTarget.FIRST_RUN, ADMIN_ID,
        )

        assertThat(result).isInstanceOf(CloudImportResult.Success::class.java)
        assertThat(seenHead).isEqualTo(77L)
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.value).isEqualTo("77")
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_BOOTSTRAPPED)?.value).isEqualTo("1")
        staleKeys.filterNot { it == SyncStateKeys.SYNC_CURSOR_SEQ || it == SyncStateKeys.SYNC_BOOTSTRAPPED }.forEach { key ->
            assertThat(db.syncStateDao().getByKey(key)).isNull()
        }
        assertThat(db.syncStateDao().getByKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID)?.value)
            .isEqualTo(COMPANY_ID)
        assertThat(db.syncStateDao().getByKey(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID)?.value)
            .isEqualTo(COMPANY_ID)
    }

    @Test
    fun restartBeforeCallbackAtZeroReplaysNewTombstone() = runBlocking {
        val result = repository().importStore(
            mapped(fullDownload()).copy(capturedHeadSeq = 0L), ImportTarget.FIRST_RUN, ADMIN_ID,
        )
        assertThat(result).isInstanceOf(CloudImportResult.Success::class.java)
        dbProvider.closeForRestore()
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        db = dbProvider.database()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.value).isEqualTo("0")
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_BOOTSTRAPPED)?.value).isEqualTo("1")
        assertThat(db.localUserDao().findByCloudUserIdIncludingTombstoned(INVENTOR_ID)).isNotNull()
        val gateway = FakeSyncGateway().apply {
            minSeq = 101L
            maxSeq = 101L
            changeLog = listOf(SyncChange(101L, "user_profiles", INVENTOR_ID, "DELETE"))
        }
        val engine = SyncEngine(
            db.syncOutboxDao(), db.syncStateDao(), gateway, ProductionMasterEntityReader(db),
            { true }, clock, ProductionFinancialEntityReader(db) { COMPANY_ID },
            ProductionFinancialEntityWriter(db) { COMPANY_ID }, ProductionRoomMergeWriter(db) { COMPANY_ID },
            hasLocalBusinessRows = { true },
        )
        assertThat(engine.runSyncPass(SyncTrigger.PERIODIC).cursorSeq).isEqualTo(101L)
        assertThat(db.localUserDao().findByCloudUserIdIncludingTombstoned(INVENTOR_ID)).isNull()
    }

    @Test
    fun firstRunWithExistingCompanyFailsAndLeavesDbByteUnchanged(): Unit = runBlocking {
        val shell = mapped(fullDownload(companyId = "shell-company-1")).master
        db.companyDao().insert(shell.company)
        shell.users.forEach { db.localUserDao().insert(it) }
        val before = snapshot()

        val result = repository().importStore(mapped(fullDownload()), ImportTarget.FIRST_RUN, ADMIN_ID)

        assertThat(result).isInstanceOf(CloudImportResult.Failure::class.java)
        assertThat((result as CloudImportResult.Failure).reason).isEqualTo(CloudImportFailure.TargetNotEmpty)
        assertThat(snapshot()).isEqualTo(before)
    }

    @Test
    fun settingsReplaceWithBusinessRowsFailsAndLeavesDbByteUnchanged(): Unit = runBlocking {
        val shell = mapped(fullDownload(companyId = "shell-company-1")).master
        db.companyDao().insert(shell.company)
        shell.users.forEach { db.localUserDao().insert(it) }
        shell.parties.forEach { db.partyDao().insert(it) } // a business row
        val before = snapshot()

        val result = repository().importStore(mapped(fullDownload()), ImportTarget.SETTINGS_REPLACE, ADMIN_ID)

        assertThat((result as CloudImportResult.Failure).reason).isEqualTo(CloudImportFailure.TargetNotEmpty)
        assertThat(snapshot()).isEqualTo(before)
    }

    @Test
    fun settingsReplaceOnCompanyOnlyShellSucceedsAndRemovesAllShellRows(): Unit = runBlocking {
        val shell = mapped(fullDownload(companyId = "shell-company-1")).master
        db.companyDao().insert(shell.company)
        shell.users.forEach { db.localUserDao().insert(it) }
        shell.categories.forEach { db.categoryDao().insert(it) }
        shell.companyPresets.forEach { db.companyPresetDao().insertIgnore(it) }
        shell.customPresets.forEach { db.companyCustomPresetDao().insert(it) }
        db.notificationDao().insertAll(listOf(notification("shell-company-1")))
        assertThat(countRows("company_custom_presets")).isEqualTo(1)
        assertThat(countRows("notifications")).isEqualTo(1)

        val result = repository().importStore(mapped(fullDownload()), ImportTarget.SETTINGS_REPLACE, ADMIN_ID)

        assertThat(result).isInstanceOf(CloudImportResult.Success::class.java)
        // Shell rows are gone (cascade), imported rows are present.
        assertThat(db.companyDao().getById("shell-company-1")).isNull()
        assertThat(countWhere("local_users", "company_id", "shell-company-1")).isEqualTo(0)
        assertThat(countWhere("categories", "company_id", "shell-company-1")).isEqualTo(0)
        assertThat(countWhere("company_presets", "company_id", "shell-company-1")).isEqualTo(0)
        assertThat(countWhere("company_custom_presets", "company_id", "shell-company-1")).isEqualTo(0)
        assertThat(countWhere("notifications", "company_id", "shell-company-1")).isEqualTo(0)
        assertThat(db.companyDao().getById(COMPANY_ID)).isNotNull()
    }

    @Test
    fun signerNotAdminFailsWithAdminRequiredAndRollsBack(): Unit = runBlocking {
        val before = snapshot()
        val result = repository().importStore(
            mapped(fullDownload()), ImportTarget.FIRST_RUN, INVENTOR_ID,
        )
        assertThat((result as CloudImportResult.Failure).reason).isEqualTo(CloudImportFailure.AdminRequired)
        assertThat(snapshot()).isEqualTo(before)
    }

    @Test
    fun bundleWithoutAdminFailsWithAdminRequiredAndRollsBack(): Unit = runBlocking {
        val noAdmin = fullDownload(profiles = listOf(inventorProfile()))
        val before = snapshot()
        val result = repository().importStore(mapped(noAdmin), ImportTarget.FIRST_RUN, ADMIN_ID)
        assertThat((result as CloudImportResult.Failure).reason).isEqualTo(CloudImportFailure.AdminRequired)
        assertThat(snapshot()).isEqualTo(before)
    }

    @Test
    fun tamperedGrandTotalFailsWithSumMismatchAndCompleteRollback(): Unit = runBlocking {
        val revisions = com.shoppi.data.invoiceCheck(db, COMPANY_ID)
        val good = mapped(fullDownload())
        val tampered = good.copy(
            derivations = good.derivations.copy(invoiceGrandTotalPaise = good.derivations.invoiceGrandTotalPaise + 1),
        )
        val before = snapshot()

        val result = repository().importStore(tampered, ImportTarget.FIRST_RUN, ADMIN_ID)
        revisions(false)

        assertThat((result as CloudImportResult.Failure).reason).isInstanceOf(CloudImportFailure.SumMismatch::class.java)
        assertThat(snapshot()).isEqualTo(before)
    }

    @Test
    fun orphanPartyAppReceiptThrowsInMapperBeforeRepositoryWritesAnything(): Unit = runBlocking {
        val orphanVoucher = CloudVoucherDto(
            id = "v-rcpt-orphan", companyId = COMPANY_ID,
            voucherNumber = "RCPT/20261216/001", voucherType = "Receipt",
            voucherDate = "2026-12-16", partyId = null, partyName = "Orphan",
            totalAmount = "180.00", rawPayload = payload("app"),
        )
        val download = fullDownload(
            vouchers = listOf(
                salesVoucher(), receiptVoucher(), purchaseVoucher(), orphanVoucher,
            ),
        )
        val before = snapshot()

        val mappedResult = runCatching { mapped(download) }

        assertThat(mappedResult.isFailure).isTrue()
        val ex = mappedResult.exceptionOrNull()
        assertThat(ex).isInstanceOf(ImportMappingException::class.java)
        assertThat((ex as ImportMappingException).entityKind).isEqualTo("receipts")
        // Mapper throws before the repository is reached: no local writes at all.
        assertThat(snapshot()).isEqualTo(before)
    }

    @Test
    fun stockSnapshotDriftProducesWarningButStillSucceeds(): Unit = runBlocking {
        val bundle = mapped(fullDownload(movements = listOf(movement("1.000"))))

        val result = repository().importStore(bundle, ImportTarget.FIRST_RUN, ADMIN_ID)

        val success = result as? CloudImportResult.Success
        assertThat(success).isNotNull()
        assertThat(success!!.summary.stockDriftWarnings).isGreaterThan(0)
        assertThat(success.summary.stockSumMilli).isEqualTo(12_500L)
    }

    @Test
    fun suspendedCompanyStatusIsWrittenToSyncState(): Unit = runBlocking {
        val result = repository().importStore(
            mapped(fullDownload(status = "suspended")), ImportTarget.FIRST_RUN, ADMIN_ID,
        )
        assertThat(result).isInstanceOf(CloudImportResult.Success::class.java)
        assertThat(db.syncStateDao().getByKey("cloud_company_status")?.value).isEqualTo("suspended")
    }

    @Test
    fun backfillAfterImportIsANoOp(): Unit = runBlocking {
        assertThat(repository().importStore(mapped(fullDownload()), ImportTarget.FIRST_RUN, ADMIN_ID))
            .isInstanceOf(CloudImportResult.Success::class.java)
        val vouchersBefore = countRows("vouchers")
        val outboxBefore = countRows("sync_outbox")

        VoucherBackfillRepository(
            transactionRunner = TransactionRunner(dbProvider),
            outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
            clock = clock,
        ).ensureBackfilled()

        assertThat(countRows("vouchers")).isEqualTo(vouchersBefore)
        assertThat(countRows("sync_outbox")).isEqualTo(outboxBefore)
    }

    @Test
    fun isLocalStoreEmptyForImportMirrorsTheGuard(): Unit = runBlocking {
        val repo = repository()
        assertThat(repo.isLocalStoreEmptyForImport(ImportTarget.FIRST_RUN)).isTrue()
        assertThat(repo.isLocalStoreEmptyForImport(ImportTarget.SETTINGS_REPLACE)).isTrue()

        val shell = mapped(fullDownload(companyId = "shell-company-1")).master
        db.companyDao().insert(shell.company)
        shell.users.forEach { db.localUserDao().insert(it) }
        assertThat(repo.isLocalStoreEmptyForImport(ImportTarget.FIRST_RUN)).isFalse()
        assertThat(repo.isLocalStoreEmptyForImport(ImportTarget.SETTINGS_REPLACE)).isTrue()

        db.partyDao().insert(shell.parties.first().copy(id = "shell-party", companyId = "shell-company-1"))
        assertThat(repo.isLocalStoreEmptyForImport(ImportTarget.SETTINGS_REPLACE)).isFalse()
    }

    // --------------------------- fix round 1 covering tests -------------------

    @Test
    fun settingsReplacePurgesTombstonedBusinessRowsBeforeShellDelete(): Unit = runBlocking {
        val shell = mapped(fullDownload(companyId = "shell-company-1"))
        insertShellMaster(shell.master)
        insertTombstonedBusiness(shell)
        seedOutbox()
        // Guard is live-row based: physical tombstones must not block replace.
        assertThat(countRows("stock_items")).isEqualTo(1)
        assertThat(db.stockItemDao().countLiveByCompany("shell-company-1")).isEqualTo(0)
        assertThat(countRows("sync_outbox")).isEqualTo(1)

        val result = repository().importStore(mapped(fullDownload()), ImportTarget.SETTINGS_REPLACE, ADMIN_ID)

        assertThat(result).isInstanceOf(CloudImportResult.Success::class.java)
        for (table in BUSINESS_TABLES) {
            assertThat(countWhere(table, "company_id", "shell-company-1")).isEqualTo(0)
        }
        assertThat(countWhere("companies", "id", "shell-company-1")).isEqualTo(0)
        assertThat(countRows("sync_outbox")).isEqualTo(0)
        assertThat(db.companyDao().getById(COMPANY_ID)).isNotNull()
    }

    @Test
    fun firstRunOverTombstonedCompanyPurgesItAndImportsCleanly(): Unit = runBlocking {
        val dead = mapped(fullDownload(companyId = "dead-company-1"))
        insertShellMaster(dead.master, companyTombstoned = true)
        insertTombstonedBusiness(dead)
        seedOutbox()
        assertThat(db.companyDao().getFirstLiveCompany()).isNull()
        assertThat(countRows("stock_items")).isEqualTo(1)
        assertThat(countRows("sync_outbox")).isEqualTo(1)

        val result = repository().importStore(mapped(fullDownload()), ImportTarget.FIRST_RUN, ADMIN_ID)

        assertThat(result).isInstanceOf(CloudImportResult.Success::class.java)
        assertThat(countWhere("companies", "id", "dead-company-1")).isEqualTo(0)
        for (table in BUSINESS_TABLES) {
            assertThat(countWhere(table, "company_id", "dead-company-1")).isEqualTo(0)
        }
        assertThat(countRows("sync_outbox")).isEqualTo(0)
        assertThat(db.companyDao().getById(COMPANY_ID)).isNotNull()
        assertThat(repository().isLocalStoreEmptyForImport(ImportTarget.FIRST_RUN)).isFalse()
    }

    @Test
    fun firstRunClearsPriorOutboxRowsOnAnOtherwiseEmptyDb(): Unit = runBlocking {
        seedOutbox()
        assertThat(countRows("sync_outbox")).isEqualTo(1)

        val result = repository().importStore(mapped(fullDownload()), ImportTarget.FIRST_RUN, ADMIN_ID)

        assertThat(result).isInstanceOf(CloudImportResult.Success::class.java)
        assertThat(countRows("sync_outbox")).isEqualTo(0)
    }

    @Test
    fun uniqueConstraintViolationReturnsWriteFailedAndRollsBack(): Unit = runBlocking {
        val good = mapped(fullDownload())
        val duplicate = good.master.parties.first().copy(id = "party-duplicate")
        val bad = good.copy(master = good.master.copy(parties = good.master.parties + duplicate))
        val before = snapshot()

        val result = repository().importStore(bad, ImportTarget.FIRST_RUN, ADMIN_ID)

        val failure = result as? CloudImportResult.Failure
        assertThat(failure).isNotNull()
        assertThat(failure!!.reason).isInstanceOf(CloudImportFailure.WriteFailed::class.java)
        assertThat((failure.reason as CloudImportFailure.WriteFailed).entityKind).isEqualTo("parties")
        assertThat(snapshot()).isEqualTo(before)
    }

    // ---------------------------------------------------------------- harness

    private fun repository(): CloudImportRepository =
        CloudImportRepository(TransactionRunner(dbProvider), clock)

    /** A shell (live or tombstoned company) with master rows, no business rows. */
    private suspend fun insertShellMaster(master: MappedMasterData, companyTombstoned: Boolean = false) {
        db.companyDao().insert(master.company.copy(deletedAt = if (companyTombstoned) 999L else null))
        master.users.forEach { db.localUserDao().insert(it) }
        master.categories.forEach { db.categoryDao().insert(it) }
        master.companyPresets.forEach { db.companyPresetDao().insertIgnore(it) }
        master.customPresets.forEach { db.companyCustomPresetDao().insert(it) }
    }

    /** Physically present but tombstoned business rows — invisible to the guard. */
    private suspend fun insertTombstonedBusiness(shell: MappedImport) {
        val t = 999L
        shell.master.parties.forEach { db.partyDao().insert(it.copy(deletedAt = t)) }
        shell.master.items.forEach { db.stockItemDao().insert(it.copy(deletedAt = t)) }
        shell.financial.invoices.forEach { db.invoiceDao().insert(it.copy(deletedAt = t)) }
        if (shell.financial.invoiceItems.isNotEmpty()) {
            db.invoiceLineDao().insertAll(shell.financial.invoiceItems.map { it.copy(deletedAt = t) })
        }
        if (shell.financial.serials.isNotEmpty()) {
            db.invoiceSerialDao().insertAll(shell.financial.serials.map { it.copy(deletedAt = t) })
        }
        shell.financial.vouchers.forEach { db.voucherDao().insert(it.copy(deletedAt = t)) }
        shell.financial.receipts.forEach { db.receiptDao().insert(it.copy(deletedAt = t)) }
        if (shell.financial.allocations.isNotEmpty()) {
            db.receiptAllocationDao().insertAll(shell.financial.allocations.map { it.copy(deletedAt = t) })
        }
        shell.financial.purchaseOrders.forEach { db.purchaseOrderDao().insert(it.copy(deletedAt = t)) }
        if (shell.financial.purchaseOrderItems.isNotEmpty()) {
            db.purchaseOrderItemDao().insertAll(shell.financial.purchaseOrderItems.map { it.copy(deletedAt = t) })
        }
        shell.financial.purchaseOrderReceipts.forEach {
            db.purchaseOrderReceiptDao().insert(it.copy(deletedAt = t))
        }
        if (shell.financial.purchaseOrderReceiptItems.isNotEmpty()) {
            db.purchaseOrderReceiptItemDao().insertAll(
                shell.financial.purchaseOrderReceiptItems.map { it.copy(deletedAt = t) },
            )
        }
        shell.financial.movements.forEach { db.stockMovementDao().insert(it.copy(deletedAt = t)) }
        shell.financial.sequences.forEach { db.numberSequenceDao().upsert(it) }
    }

    private suspend fun seedOutbox() {
        db.syncOutboxDao().insert(
            SyncOutboxEntity(
                opId = "ghost-op", entityType = "invoice", entityId = "dead-entity",
                opType = "UPSERT", payloadJson = "{}", baseRowVersion = null,
                createdAt = NOW, status = "PENDING", error = null,
            ),
        )
    }

    private fun mapped(download: CloudDownload, signer: String = ADMIN_ID): MappedImport {
        val master = CloudImportMapper.mapMaster(
            download = download,
            signingAuthUserId = signer,
            signingPasswordHash = "signing-hash",
            randomUserPasswordHash = { "random-hash" },
            nowMillis = NOW,
        )
        val financial = CloudImportMapper.mapFinancial(download, master, NOW)
        return MappedImport(master, financial, CloudReconciliation.deriveFromDownload(download))
    }

    private fun countRows(table: String): Int {
        db.query("SELECT COUNT(*) FROM $table", null).use { c ->
            assertThat(c.moveToFirst()).isTrue()
            return c.getInt(0)
        }
    }

    private fun countWhere(table: String, column: String, value: String): Int {
        db.query("SELECT COUNT(*) FROM $table WHERE $column = ?", arrayOf(value)).use { c ->
            assertThat(c.moveToFirst()).isTrue()
            return c.getInt(0)
        }
    }

    private fun snapshot(): Map<String, Int> = ALL_TABLES.associateWith { countRows(it) }

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    // ---------------------------------------------------------------- fixtures

    private fun fullDownload(
        companyId: String = COMPANY_ID,
        status: String? = "active",
        profiles: List<CloudProfileDto> = listOf(adminProfile(), inventorProfile()),
        parties: List<CloudPartyDto> = listOf(customer()),
        items: List<CloudItemDto> = listOf(item()),
        invoices: List<CloudInvoiceDto> = listOf(invoice()),
        invoiceItems: List<CloudInvoiceItemDto> = listOf(invoiceItem()),
        serials: List<CloudInvoiceSerialDto> = listOf(serial()),
        vouchers: List<CloudVoucherDto> = listOf(salesVoucher(), receiptVoucher(), purchaseVoucher()),
        allocations: List<CloudReceiptAllocationDto> = listOf(openingAllocation(), invoiceAllocation()),
        purchaseOrders: List<CloudPurchaseOrderDto> = listOf(po()),
        purchaseOrderItems: List<CloudPurchaseOrderItemDto> = listOf(poItem()),
        purchaseOrderReceipts: List<CloudPurchaseOrderReceiptDto> = listOf(poReceipt()),
        purchaseOrderReceiptItems: List<CloudPurchaseOrderReceiptItemDto> = listOf(poReceiptItem()),
        movements: List<CloudStockMovementDto> = listOf(movement("12.500")),
    ) = CloudDownload(
        company = CloudCompanyDto(
            id = companyId, name = "Synthetic Store", state = "Assam", stateCode = "18",
            invoicePrefix = "INV", status = status, onboardingCompletedAt = TS,
            createdAt = TS, updatedAt = TS,
        ),
        profiles = profiles,
        categories = listOf(
            CloudCategoryDto(id = "cat-1", companyId = companyId, name = "General", slug = "general", createdAt = TS),
        ),
        companyPresets = listOf(
            CloudCompanyPresetDto(companyId = companyId, presetKey = "billing", source = "system"),
        ),
        customPresets = listOf(
            CloudCustomPresetDto(
                id = "cust-pre-1", companyId = companyId, key = "custom-1", label = "Custom",
                categoryId = "cat-1", createdAt = TS,
            ),
        ),
        parties = parties,
        items = items,
        counts = CloudCounts(
            items.size, parties.size, invoices.size, vouchers.size, purchaseOrders.size, movements.size,
        ),
        invoices = invoices,
        invoiceItems = invoiceItems,
        serials = serials,
        vouchers = vouchers,
        allocations = allocations,
        purchaseOrders = purchaseOrders,
        purchaseOrderItems = purchaseOrderItems,
        purchaseOrderReceipts = purchaseOrderReceipts,
        purchaseOrderReceiptItems = purchaseOrderReceiptItems,
        movements = movements,
    )

    private fun adminProfile() = CloudProfileDto(
        id = ADMIN_ID, companyId = COMPANY_ID, username = "owner",
        email = "owner@example.invalid", role = "admin", createdAt = TS,
    )

    private fun inventorProfile() = CloudProfileDto(
        id = INVENTOR_ID, companyId = COMPANY_ID, username = "staff",
        email = "staff@example.invalid", role = "inventor", createdAt = TS,
    )

    private fun customer() = CloudPartyDto(
        id = PARTY_ID, companyId = COMPANY_ID, name = "Synthetic Customer",
        partyType = "customer", phone = "9876543210", openingBalance = "500.00", createdAt = TS,
    )

    private fun item() = CloudItemDto(
        id = ITEM_ID, companyId = COMPANY_ID, name = "Synthetic Item", sku = "SKU-1",
        categoryId = "cat-1", currentStock = "12.500", unit = "Nos", createdAt = TS,
    )

    private fun invoice() = CloudInvoiceDto(
        id = INV_ID, companyId = COMPANY_ID, invoiceNo = "INV/20261216/001",
        invoiceDate = "2026-12-16", buyerName = "Synthetic Customer", partyId = PARTY_ID,
        grandTotal = "1180.00", amountPaid = "180.00", source = "app",
        voucherId = SALES_VOUCHER_ID, createdAt = TS, updatedAt = TS,
    )

    private fun invoiceItem() = CloudInvoiceItemDto(
        id = "line-1", companyId = COMPANY_ID, invoiceId = INV_ID, itemId = ITEM_ID,
        description = "Widget", quantity = "1.000", unit = "Nos",
        rateInclusive = "1180.00", taxableAmount = "1000.00", createdAt = TS,
    )

    private fun serial() = CloudInvoiceSerialDto(
        id = "ser-1", companyId = COMPANY_ID, invoiceId = INV_ID,
        invoiceItemId = "line-1", serialNumber = "SN-1", createdAt = TS,
    )

    private fun salesVoucher() = CloudVoucherDto(
        id = SALES_VOUCHER_ID, companyId = COMPANY_ID, voucherNumber = "INV/20261216/001",
        voucherType = "Sales", voucherDate = "2026-12-16", partyId = PARTY_ID,
        partyName = "Synthetic Customer", totalAmount = "1180.00", createdAt = TS,
    )

    private fun receiptVoucher() = CloudVoucherDto(
        id = RECEIPT_VOUCHER_ID, companyId = COMPANY_ID, voucherNumber = "RCPT/20261216/001",
        voucherType = "Receipt", voucherDate = "2026-12-16", partyId = PARTY_ID,
        partyName = "Synthetic Customer", totalAmount = "180.00",
        rawPayload = payload("app", "UPI", "Synthetic receipt"), createdAt = TS,
    )

    private fun purchaseVoucher() = CloudVoucherDto(
        id = "v-purchase-1", companyId = COMPANY_ID, voucherNumber = "PO/1-R1",
        voucherType = "Purchase", voucherDate = "2026-12-16", partyId = PARTY_ID,
        partyName = "Synthetic Customer", totalAmount = "1000.00", createdAt = TS,
    )

    private fun payload(source: String, mode: String? = null, note: String? = null) = buildJsonObject {
        put("source", JsonPrimitive(source))
        if (mode != null) put("payment_mode", JsonPrimitive(mode))
        if (note != null) put("note", JsonPrimitive(note))
        put("allocations", buildJsonObject { })
    }

    private fun openingAllocation() = CloudReceiptAllocationDto(
        id = "alloc-open-1", companyId = COMPANY_ID, receiptVoucherId = RECEIPT_VOUCHER_ID,
        allocationType = "opening", amount = "100.00", createdAt = TS,
    )

    private fun invoiceAllocation() = CloudReceiptAllocationDto(
        id = "alloc-inv-1", companyId = COMPANY_ID, receiptVoucherId = RECEIPT_VOUCHER_ID,
        invoiceId = INV_ID, allocationType = "invoice", amount = "80.00", createdAt = TS,
    )

    private fun po() = CloudPurchaseOrderDto(
        id = "po-1", companyId = COMPANY_ID, poNumber = "PO/1", idempotencyKey = "po-1",
        supplierId = PARTY_ID, supplierName = "Synthetic Customer", status = "submitted",
        totalCost = "1000.00", createdAt = TS,
    )

    private fun poItem() = CloudPurchaseOrderItemDto(
        id = "poi-1", companyId = COMPANY_ID, purchaseOrderId = "po-1", itemId = ITEM_ID,
        itemName = "Synthetic Item", quantityOrdered = "1.000", quantityReceived = "0.000",
        unitCost = "1000.00", lineTotal = "1000.00", createdAt = TS,
    )

    private fun poReceipt() = CloudPurchaseOrderReceiptDto(
        id = "por-1", companyId = COMPANY_ID, purchaseOrderId = "po-1", receiptNumber = 1,
        voucherId = "v-purchase-1", idempotencyKey = "por-1", totalAmount = "1000.00", createdAt = TS,
    )

    private fun poReceiptItem() = CloudPurchaseOrderReceiptItemDto(
        id = "pori-1", companyId = COMPANY_ID, receiptId = "por-1",
        purchaseOrderItemId = "poi-1", quantity = "1.000", unitCost = "1000.00",
        lineTotal = "1000.00", createdAt = TS,
    )

    private fun movement(quantity: String) = CloudStockMovementDto(
        id = "mov-1", companyId = COMPANY_ID, itemId = ITEM_ID,
        movementType = "opening", quantityDelta = quantity, createdAt = TS,
    )

    private fun notification(companyId: String) = NotificationEntity(
        id = "notif-shell", companyId = companyId, userId = ADMIN_ID, type = "system",
        title = "Shell", message = "Synthetic", isRead = false,
        referenceType = "system", referenceId = null, createdAt = NOW,
    )

    private companion object {
        const val NOW = 1_800_000_000_000L
        const val TS = "2026-12-16T10:00:00Z"
        const val COMPANY_ID = "cloud-company-1"
        const val ADMIN_ID = "user-admin"
        const val INVENTOR_ID = "user-inventor"
        const val PARTY_ID = "party-1"
        const val ITEM_ID = "item-1"
        const val INV_ID = "inv-1"
        const val SALES_VOUCHER_ID = "v-sales-1"
        const val RECEIPT_VOUCHER_ID = "v-rcpt-1"
        val BUSINESS_TABLES = listOf(
            "parties", "stock_items", "invoices", "invoice_lines", "invoice_serials",
            "vouchers", "receipts", "receipt_allocations", "purchase_orders",
            "purchase_order_items", "purchase_order_receipts", "purchase_order_receipt_items",
            "stock_movements",
        )
        val ALL_TABLES = listOf(
            "companies", "local_users", "categories", "company_presets", "company_custom_presets",
            "parties", "stock_items", "invoices", "invoice_lines", "invoice_serials",
            "vouchers", "receipts", "receipt_allocations", "purchase_orders",
            "purchase_order_items", "purchase_order_receipts", "purchase_order_receipt_items",
            "stock_movements", "number_sequences", "notifications", "invoice_drafts",
            "sync_outbox", "sync_state", "app_settings",
        )
    }
}
