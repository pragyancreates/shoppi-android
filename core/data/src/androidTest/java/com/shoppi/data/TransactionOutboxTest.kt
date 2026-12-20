package com.shoppi.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.DeviceIdProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.sync.SyncStateRepository
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.security.DatabaseKeyManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TransactionOutboxTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var testDataStores: TestDataStores
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: TestClock

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dataStoreFile = File(context.cacheDir, "shoppi_data_test_" + System.nanoTime() + ".preferences_pb")
        databaseName = "shoppi_transaction_test_" + System.nanoTime() + ".db"
        testDataStores = TestDataStores()
        keyManager = DatabaseKeyManager(testDataStores.create(dataStoreFile))
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = TestClock(now = 1_700_000_000_000L)
        db = runBlocking { dbProvider.database() }
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) {
            db.close()
        }
        context.deleteDatabase(databaseName)
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete()
        File(dbPath + "-shm").delete()
        runBlocking { keyManager.clearForTests() }
        testDataStores.close()
        dataStoreFile.delete()
    }

    @Test
    fun transactionRollsBackCompanyAndOutboxOnThrow() = runBlocking {
        val runner = TransactionRunner(dbProvider)
        val outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock)

        try {
            runner.inTransaction { transactionDb ->
                transactionDb.companyDao().insert(company(id = "company-1"))
                outboxWriter.record(
                    entityType = "company",
                    entityId = "company-1",
                    opType = "UPSERT",
                    payloadJson = PAYLOAD,
                )
                throw IllegalStateException("boom")
            }
            throw AssertionError("Expected inTransaction to propagate the exception")
        } catch (expected: IllegalStateException) {
            assertThat(expected.message).isEqualTo("boom")
        }

        assertThat(db.companyDao().getById("company-1")).isNull()
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun transactionCommitsCompanyAndOutbox() = runBlocking {
        val runner = TransactionRunner(dbProvider)
        val outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock)

        runner.inTransaction { transactionDb ->
            transactionDb.companyDao().insert(company(id = "company-1"))
            outboxWriter.record(
                entityType = "company",
                entityId = "company-1",
                opType = "UPSERT",
                payloadJson = PAYLOAD,
            )
        }

        assertThat(db.companyDao().getById("company-1")?.name).isEqualTo("Acme Traders")
        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending).hasSize(1)
        assertThat(pending.single().entityType).isEqualTo("company")
        assertThat(pending.single().entityId).isEqualTo("company-1")
    }

    @Test
    fun deviceIdIsStableAcrossCallsAndPersisted() = runBlocking {
        val provider = DeviceIdProvider(db.appSettingDao(), clock)

        val first = provider.getOrCreate()
        val second = provider.getOrCreate()

        assertThat(first).isNotEmpty()
        assertThat(UUID.fromString(first).toString()).isEqualTo(first)
        assertThat(second).isEqualTo(first)
        assertThat(db.appSettingDao().getByKey("device_id")?.value).isEqualTo(first)
    }

    @Test
    fun recordedOutboxRowHasPendingStatusUuidAndGivenFields() = runBlocking {
        val outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock)

        outboxWriter.record(
            entityType = "company",
            entityId = "company-1",
            opType = "UPSERT",
            payloadJson = PAYLOAD,
            baseRowVersion = 7L,
        )

        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending).hasSize(1)
        val row = pending.single()
        assertThat(row.status).isEqualTo("PENDING")
        assertThat(row.opId).isNotEmpty()
        assertThat(UUID.fromString(row.opId).toString()).isEqualTo(row.opId)
        assertThat(row.entityType).isEqualTo("company")
        assertThat(row.entityId).isEqualTo("company-1")
        assertThat(row.opType).isEqualTo("UPSERT")
        assertThat(row.payloadJson).isEqualTo(PAYLOAD)
        assertThat(row.baseRowVersion).isEqualTo(7L)
        assertThat(row.createdAt).isEqualTo(clock.now)
        assertThat(row.error).isNull()
    }

    @Test
    fun syncStateRepositoryPutAndGetStampsUpdatedAt() = runBlocking {
        val repository = SyncStateRepository(db.syncStateDao(), clock)

        assertThat(repository.get("last_pull_cursor")).isNull()

        repository.put("last_pull_cursor", "cursor-1")
        assertThat(repository.get("last_pull_cursor")).isEqualTo("cursor-1")
        assertThat(db.syncStateDao().getByKey("last_pull_cursor")?.updatedAt).isEqualTo(clock.now)

        clock.now = 1_700_000_001_000L
        repository.put("last_pull_cursor", "cursor-2")
        assertThat(repository.get("last_pull_cursor")).isEqualTo("cursor-2")
        assertThat(db.syncStateDao().getByKey("last_pull_cursor")?.updatedAt).isEqualTo(clock.now)
    }

    private fun company(id: String): CompanyEntity = CompanyEntity(
        id = id,
        name = "Acme Traders",
        gstin = "18ABCDE1234F1Z5",
        phone = null,
        email = null,
        addressLine1 = null,
        addressLine2 = null,
        city = null,
        state = null,
        stateCode = null,
        pincode = null,
        invoicePrefix = "A/",
        bankName = null,
        bankAccountHolder = null,
        bankAccountNumber = null,
        bankBranch = null,
        bankIfsc = null,
        shopType = null,
        onboardingCompletedAt = null,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val PAYLOAD = "{\"id\":\"company-1\"}"
    }
}
