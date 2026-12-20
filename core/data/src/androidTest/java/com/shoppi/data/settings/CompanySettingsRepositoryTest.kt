package com.shoppi.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.security.DatabaseKeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class CompanySettingsRepositoryTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_company_settings_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_company_settings_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = TestClock(now = NOW)
        db = runBlocking { dbProvider.database() }
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) {
            db.close()
        }
        try {
            runBlocking { keyManager.clearForTests() }
        } catch (_: Exception) {
        }
        if (::dataStoreScope.isInitialized) {
            dataStoreScope.cancel()
            runBlocking { dataStoreScope.coroutineContext[Job]?.join() }
        }
        context.deleteDatabase(databaseName)
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath).delete()
        File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete()
        File(dbPath + "-shm").delete()
        if (::dataStoreFile.isInitialized) {
            dataStoreFile.delete()
        }
    }

    @Test
    fun saveShopOwnerHappyPathUpdatesRowBumpsVersionAndEnqueuesOneOutboxRow() = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val result = repository.saveShopOwner(
            companyId = SEED_ID,
            input = ShopOwnerInput(
                name = "  Acme Traders  ",
                gstin = " 18abcde1234f1z5 ",
                phone = "   ",
                email = "  user4@example.com ",
                addressLine1 = " 1 Market Street ",
                addressLine2 = "  ",
                city = " Ahmedabad ",
                state = "  ",
                stateCode = "",
                pincode = " 380001 ",
                invoicePrefix = " ac-me ",
                bankName = " HDFC Bank ",
                bankAccountHolder = " Acme Traders ",
                bankAccountNumber = "  ",
                bankBranch = " Ahmedabad Main ",
                bankIfsc = " HDFC0000002 ",
            ),
        )

        assertThat(result).isInstanceOf(SettingsResult.Success::class.java)
        assertThat((result as SettingsResult.Success).companyId).isEqualTo(SEED_ID)

        val stored = db.companyDao().getById(SEED_ID)
        assertThat(stored).isNotNull()
        assertThat(stored!!.name).isEqualTo("Acme Traders")
        assertThat(stored.gstin).isEqualTo("18ABCDE1234F1Z5")
        assertThat(stored.phone).isNull()
        assertThat(stored.email).isEqualTo("user4@example.com")
        assertThat(stored.addressLine1).isEqualTo("1 Market Street")
        assertThat(stored.addressLine2).isNull()
        assertThat(stored.city).isEqualTo("Ahmedabad")
        // Web partial-save semantics: blank state/state_code leave the
        // stored values untouched (company-settings.ts:68-71).
        assertThat(stored.state).isEqualTo("SeedState")
        assertThat(stored.stateCode).isEqualTo("99")
        assertThat(stored.pincode).isEqualTo("380001")
        assertThat(stored.invoicePrefix).isEqualTo("ACME")
        assertThat(stored.bankName).isEqualTo("HDFC Bank")
        assertThat(stored.bankAccountHolder).isEqualTo("Acme Traders")
        assertThat(stored.bankAccountNumber).isNull()
        assertThat(stored.bankBranch).isEqualTo("Ahmedabad Main")
        assertThat(stored.bankIfsc).isEqualTo("HDFC0000002")
        assertThat(stored.shopType).isEqualTo("grocery")
        assertThat(stored.onboardingCompletedAt).isEqualTo(555L)
        assertThat(stored.cloudCompanyId).isNull()
        assertThat(stored.createdAt).isEqualTo(SEED_CREATED_AT)
        assertThat(stored.updatedAt).isEqualTo(NOW)
        assertThat(stored.rowVersion).isEqualTo(2L)
        assertThat(stored.deletedAt).isNull()

        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending).hasSize(1)
        val row = pending.single()
        assertThat(row.entityType).isEqualTo("company")
        assertThat(row.entityId).isEqualTo(SEED_ID)
        assertThat(row.opType).isEqualTo("UPSERT")
        assertThat(row.status).isEqualTo("PENDING")
        assertThat(row.baseRowVersion).isEqualTo(1L)
        assertThat(row.createdAt).isEqualTo(NOW)
        assertThat(row.error).isNull()

        val payload = JSONObject(row.payloadJson)
        assertThat(payload.getString("id")).isEqualTo(SEED_ID)
        assertThat(payload.getString("name")).isEqualTo("Acme Traders")
        assertThat(payload.getString("gstin")).isEqualTo("18ABCDE1234F1Z5")
        assertThat(payload.isNull("phone")).isTrue()
        assertThat(payload.getString("email")).isEqualTo("user4@example.com")
        assertThat(payload.getString("addressLine1")).isEqualTo("1 Market Street")
        assertThat(payload.isNull("addressLine2")).isTrue()
        assertThat(payload.getString("city")).isEqualTo("Ahmedabad")
        assertThat(payload.getString("state")).isEqualTo("SeedState")
        assertThat(payload.getString("stateCode")).isEqualTo("99")
        assertThat(payload.getString("pincode")).isEqualTo("380001")
        assertThat(payload.getString("invoicePrefix")).isEqualTo("ACME")
        assertThat(payload.getString("bankName")).isEqualTo("HDFC Bank")
        assertThat(payload.getString("bankAccountHolder")).isEqualTo("Acme Traders")
        assertThat(payload.isNull("bankAccountNumber")).isTrue()
        assertThat(payload.getString("bankBranch")).isEqualTo("Ahmedabad Main")
        assertThat(payload.getString("bankIfsc")).isEqualTo("HDFC0000002")
        assertThat(payload.getString("shopType")).isEqualTo("grocery")
        assertThat(payload.optLong("onboardingCompletedAt")).isEqualTo(555L)
        assertThat(payload.isNull("cloudCompanyId")).isTrue()
        assertThat(payload.optLong("createdAt")).isEqualTo(SEED_CREATED_AT)
        assertThat(payload.optLong("updatedAt")).isEqualTo(NOW)
        assertThat(payload.optLong("rowVersion")).isEqualTo(2L)
        assertThat(payload.isNull("deletedAt")).isTrue()
    }

    @Test
    fun validationFailureLeavesRowAndOutboxUntouched() = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val result = repository.saveShopOwner(
            companyId = SEED_ID,
            input = validInput().copy(name = " ", gstin = "bad", pincode = "123"),
        )

        assertThat(result).isInstanceOf(SettingsResult.Failure::class.java)
        val failure = result as SettingsResult.Failure
        assertThat(failure.reason).isEqualTo(SettingsFailure.VALIDATION)
        assertThat(failure.message).isEqualTo("Store Name is required.")
        assertThat(failure.fieldErrors.keys)
            .containsExactly("name", "gstin", "pincode")
            .inOrder()
        assertThat(failure.fieldErrors["gstin"])
            .isEqualTo("Enter a 15-character GSTIN or leave it blank.")
        assertThat(failure.fieldErrors["pincode"])
            .isEqualTo("Enter a 6-digit pincode or leave it blank.")

        val stored = db.companyDao().getById(SEED_ID)
        assertThat(stored!!.name).isEqualTo("Seed Traders")
        assertThat(stored.rowVersion).isEqualTo(1L)
        assertThat(stored.updatedAt).isEqualTo(SEED_CREATED_AT)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        assertThat(countRows("sync_outbox")).isEqualTo(0)
    }

    @Test
    fun missingCompanyFailsCleanlyWithoutWrites() = runBlocking {
        val repository = repository()

        val result = repository.saveShopOwner(companyId = "no-such-company", input = validInput())

        assertThat(result).isInstanceOf(SettingsResult.Failure::class.java)
        val failure = result as SettingsResult.Failure
        assertThat(failure.reason).isEqualTo(SettingsFailure.NOT_FOUND)
        assertThat(failure.fieldErrors).isEmpty()
        assertThat(countRows("companies")).isEqualTo(0)
        assertThat(countRows("sync_outbox")).isEqualTo(0)
    }

    @Test
    fun softDeletedCompanyFailsCleanlyWithoutWrites() = runBlocking {
        db.companyDao().insert(seedCompany(deletedAt = 20L))
        val repository = repository()

        val result = repository.saveShopOwner(companyId = SEED_ID, input = validInput())

        assertThat(result).isInstanceOf(SettingsResult.Failure::class.java)
        assertThat((result as SettingsResult.Failure).reason)
            .isEqualTo(SettingsFailure.NOT_FOUND)
        assertThat(db.companyDao().getById(SEED_ID)).isNull()
        assertThat(countRows("companies")).isEqualTo(1)
        assertThat(countRows("sync_outbox")).isEqualTo(0)
    }

    @Test
    fun blankGstinStoresNullBlankPrefixFallsBackToInvAndNullPrefixKeepsExisting() = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val first = repository.saveShopOwner(
            companyId = SEED_ID,
            input = validInput().copy(gstin = "   ", invoicePrefix = null),
        )
        assertThat(first).isInstanceOf(SettingsResult.Success::class.java)
        var stored = db.companyDao().getById(SEED_ID)
        assertThat(stored!!.gstin).isNull()
        assertThat(stored.invoicePrefix).isEqualTo("SEED")
        assertThat(stored.rowVersion).isEqualTo(2L)

        val second = repository.saveShopOwner(
            companyId = SEED_ID,
            input = validInput().copy(gstin = null, invoicePrefix = " - "),
        )
        assertThat(second).isInstanceOf(SettingsResult.Success::class.java)
        stored = db.companyDao().getById(SEED_ID)
        assertThat(stored!!.gstin).isNull()
        assertThat(stored.invoicePrefix).isEqualTo("INV")
        assertThat(stored.rowVersion).isEqualTo(3L)

        assertThat(db.syncOutboxDao().pending(limit = 10)).hasSize(2)
    }

    @Test
    fun observeCompanyEmitsSeededRow() = runBlocking {
        db.companyDao().insert(seedCompany())

        assertThat(repository().observeCompany(SEED_ID).first()).isEqualTo(seedCompany())
        assertThat(repository().observeCompany("no-such-company").first()).isNull()
    }

    private fun repository(): CompanySettingsRepository = CompanySettingsRepository(
        transactionRunner = TransactionRunner(dbProvider),
        companyDao = db.companyDao(),
        outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        clock = clock,
    )

    private fun validInput(): ShopOwnerInput = ShopOwnerInput(
        name = "Acme Traders",
        gstin = "18ABCDE1234F1ZZ",
        phone = "+91 98765 43210",
        email = "user4@example.com",
        addressLine1 = "1 Market Street",
        addressLine2 = "Floor 2",
        city = "Ahmedabad",
        state = "Gujarat",
        stateCode = "24",
        pincode = "380001",
        invoicePrefix = "ACME",
        bankName = "HDFC Bank",
        bankAccountHolder = "Acme Traders",
        bankAccountNumber = "50200012345678",
        bankBranch = "Ahmedabad Main",
        bankIfsc = "HDFC0000002",
    )

    private fun seedCompany(deletedAt: Long? = null): CompanyEntity = CompanyEntity(
        id = SEED_ID,
        name = "Seed Traders",
        gstin = "18ABCDE1234F1ZZ",
        phone = "9000000000",
        email = "seed@example.com",
        addressLine1 = "Seed Line 1",
        addressLine2 = "Seed Line 2",
        city = "Seed City",
        state = "SeedState",
        stateCode = "99",
        pincode = "700001",
        invoicePrefix = "SEED",
        bankName = "Seed Bank",
        bankAccountHolder = "Seed Holder",
        bankAccountNumber = "111",
        bankBranch = "Seed Branch",
        bankIfsc = "SEED0000001",
        shopType = "grocery",
        onboardingCompletedAt = 555L,
        cloudCompanyId = null,
        createdAt = SEED_CREATED_AT,
        updatedAt = SEED_CREATED_AT,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )

    private fun countRows(table: String): Int {
        db.query("SELECT COUNT(*) FROM " + table, null).use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            return cursor.getInt(0)
        }
    }

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val SEED_ID = "seed-company"
        const val SEED_CREATED_AT = 1L
    }
}
