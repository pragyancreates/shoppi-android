package com.shoppi.data.party

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.PartyPagingSource
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.receipt.ReceiptCreateInput
import com.shoppi.data.receipt.ReceiptCreateResult
import com.shoppi.data.receipt.ReceiptRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.Money
import com.shoppi.model.Quantity
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PartyRepositoryTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_party_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_party_test_" + suffix + ".db"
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
    fun createCustomerAppliesDefaultsKeysAndEnqueuesSnakeCaseUpsert(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()

        val result = repository.createCustomer(
            SEED_ID,
            Role.INVENTOR,
            customerInput(
                name = "  Jiban Das ",
                phone = " +91 98765 43210 ",
                email = " jiban@example.com ",
                address = " 12 MG Road ",
                city = " Kolkata ",
                state = "West Bengal",
                stateCode = "99",
                gstin = " 19AAAAA0000A1Z5 ",
            ),
        )

        assertThat(result).isInstanceOf(PartyResult.Success::class.java)
        val partyId = (result as PartyResult.Success).partyId
        val stored = db.partyDao().getById(partyId)
        assertThat(stored).isNotNull()
        assertThat(stored!!.companyId).isEqualTo(SEED_ID)
        assertThat(stored.name).isEqualTo("Jiban Das")
        assertThat(stored.nameKey).isEqualTo("jiban das")
        assertThat(stored.partyType).isEqualTo("customer")
        assertThat(stored.parentGroup).isEqualTo("Sundry Debtors")
        assertThat(stored.balanceType).isEqualTo("Dr")
        assertThat(stored.phone).isEqualTo("+91 98765 43210")
        assertThat(stored.phoneNormalized).isEqualTo("9876543210")
        assertThat(stored.email).isEqualTo("jiban@example.com")
        assertThat(stored.address).isEqualTo("12 MG Road")
        assertThat(stored.city).isEqualTo("Kolkata")
        assertThat(stored.state).isEqualTo("West Bengal")
        assertThat(stored.stateCode).isEqualTo("19")
        assertThat(stored.gstin).isEqualTo("19AAAAA0000A1Z5")
        assertThat(stored.openingBalancePaise).isEqualTo(0L)
        assertThat(stored.openingBalanceDate).isNull()
        assertThat(stored.openingBalanceNote).isNull()
        assertThat(stored.currentBalancePaise).isEqualTo(0L)
        assertThat(stored.contactPerson).isNull()
        assertThat(stored.notes).isNull()
        assertThat(stored.leadTimeDays).isNull()
        assertThat(stored.paymentTerms).isNull()
        assertThat(stored.minOrderQtyMilli).isNull()
        assertThat(stored.isActive).isTrue()
        assertThat(stored.tallyGuid).isNull()
        assertThat(stored.createdAt).isEqualTo(NOW)
        assertThat(stored.updatedAt).isEqualTo(NOW)
        assertThat(stored.rowVersion).isEqualTo(1L)
        assertThat(stored.deletedAt).isNull()

        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending).hasSize(1)
        val row = pending.single()
        assertThat(row.entityType).isEqualTo("party")
        assertThat(row.entityId).isEqualTo(partyId)
        assertThat(row.opType).isEqualTo("UPSERT")
        assertThat(row.baseRowVersion).isNull()
        assertThat(row.createdAt).isEqualTo(NOW)
        val payload = JSONObject(row.payloadJson)
        assertThat(payload.getString("id")).isEqualTo(partyId)
        assertThat(payload.getString("company_id")).isEqualTo(SEED_ID)
        assertThat(payload.getString("name")).isEqualTo("Jiban Das")
        assertThat(payload.getString("name_key")).isEqualTo("jiban das")
        assertThat(payload.getString("party_type")).isEqualTo("customer")
        assertThat(payload.getString("parent_group")).isEqualTo("Sundry Debtors")
        assertThat(payload.getString("balance_type")).isEqualTo("Dr")
        assertThat(payload.getString("phone_normalized")).isEqualTo("9876543210")
        assertThat(payload.getString("state_code")).isEqualTo("19")
        assertThat(payload.optLong("opening_balance_paise")).isEqualTo(0L)
        assertThat(payload.optBoolean("is_active")).isTrue()
        assertThat(payload.isNull("deleted_at")).isTrue()
    }

    @Test
    fun createCustomerDuplicateNormalizedNameRejectedAndNothingExtraWritten(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()
        val first = repository.createCustomer(SEED_ID, Role.ADMIN, customerInput(name = "  JIBAN "))
        assertThat(first).isInstanceOf(PartyResult.Success::class.java)

        val result = repository.createCustomer(SEED_ID, Role.ADMIN, customerInput(name = "jiban"))

        assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
        val failure = result as PartyResult.Failure
        assertThat(failure.reason).isEqualTo(PartyFailure.DUPLICATE_NAME)
        assertThat(failure.message).isEqualTo("Customer already exists")
        assertThat(countRows("parties")).isEqualTo(1)
        assertThat(db.syncOutboxDao().pending(limit = 10)).hasSize(1)
    }

    @Test
    fun createCustomerSameNameInOtherCompanySucceeds(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        val repository = repository()
        assertThat(
            repository.createCustomer(SEED_ID, Role.ADMIN, customerInput(name = "Jiban")),
        ).isInstanceOf(PartyResult.Success::class.java)

        val result = repository.createCustomer(OTHER_COMPANY_ID, Role.ADMIN, customerInput(name = "jiban"))

        assertThat(result).isInstanceOf(PartyResult.Success::class.java)
        assertThat(countRows("parties")).isEqualTo(2)
    }

    @Test
    fun createCustomerBlankNameAndInvalidEmailRejectedWithWebMessages(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()

        val blank = repository.createCustomer(SEED_ID, Role.ADMIN, customerInput(name = "   "))
        assertThat(blank).isInstanceOf(PartyResult.Failure::class.java)
        val blankFailure = blank as PartyResult.Failure
        assertThat(blankFailure.reason).isEqualTo(PartyFailure.VALIDATION)
        assertThat(blankFailure.message).isEqualTo("Name is required")
        assertThat(blankFailure.fieldErrors).containsEntry("name", "Name is required")

        val email = repository.createCustomer(
            SEED_ID, Role.ADMIN, customerInput(name = "Jiban", email = "not-an-email"),
        )
        assertThat(email).isInstanceOf(PartyResult.Failure::class.java)
        val emailFailure = email as PartyResult.Failure
        assertThat(emailFailure.reason).isEqualTo(PartyFailure.VALIDATION)
        assertThat(emailFailure.message).isEqualTo("Invalid email")
        assertThat(emailFailure.fieldErrors).containsEntry("email", "Invalid email")

        assertThat(countRows("parties")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun createCustomerForMissingCompanyFailsNotFoundWithoutWrites(): Unit = runBlocking {
        val repository = repository()

        val result = repository.createCustomer("no-such-company", Role.ADMIN, customerInput(name = "Jiban"))

        assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
        val failure = result as PartyResult.Failure
        assertThat(failure.reason).isEqualTo(PartyFailure.NOT_FOUND)
        assertThat(failure.message).isEqualTo("Company not found.")
        assertThat(countRows("parties")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun permissionDeniedCustomerCreateWritesNothing(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository(permissionAllows = { _, _ -> false })

        val result = repository.createCustomer(SEED_ID, Role.INVENTOR, customerInput(name = "Jiban"))

        assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
        val failure = result as PartyResult.Failure
        assertThat(failure.reason).isEqualTo(PartyFailure.PERMISSION_DENIED)
        assertThat(failure.message).isEqualTo("You do not have permission to manage customers.")
        assertThat(countRows("parties")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun updateCustomerCaseOnlyRenameSucceedsAndBumpsVersion(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()
        val created = repository.createCustomer(SEED_ID, Role.ADMIN, customerInput(name = "Jiban"))
        val partyId = (created as PartyResult.Success).partyId

        val result = repository.updateCustomer(
            SEED_ID, Role.ADMIN, partyId, customerInput(name = "  JIBAN ", phone = "12345"),
        )

        assertThat(result).isInstanceOf(PartyResult.Success::class.java)
        val stored = db.partyDao().getById(partyId)
        assertThat(stored!!.name).isEqualTo("JIBAN")
        assertThat(stored.nameKey).isEqualTo("jiban")
        assertThat(stored.phone).isEqualTo("12345")
        assertThat(stored.phoneNormalized).isNull()
        assertThat(stored.rowVersion).isEqualTo(2L)
        assertThat(stored.updatedAt).isEqualTo(NOW)
        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending).hasSize(2)
        val row = pending.single { it.opType == "UPSERT" && it.baseRowVersion == 1L }
        assertThat(row.entityType).isEqualTo("party")
        assertThat(row.entityId).isEqualTo(partyId)
    }

    @Test
    fun updateCustomerTouchesContactFieldsOnlyOpeningTrioUntouched(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(
            party(
                id = "cust-1",
                companyId = SEED_ID,
                name = "Jiban",
                partyType = "customer",
                parentGroup = "Sundry Debtors",
                balanceType = "Dr",
                openingBalancePaise = 50_000L,
                openingBalanceDate = "2026-04-01",
                openingBalanceNote = "old note",
                currentBalancePaise = 777L,
                phone = "1111111111",
            ),
        )
        val repository = repository()

        val result = repository.updateCustomer(
            SEED_ID,
            Role.ADMIN,
            "cust-1",
            customerInput(name = "Jiban Das", phone = "2222222222", city = "Howrah"),
        )

        assertThat(result).isInstanceOf(PartyResult.Success::class.java)
        val stored = db.partyDao().getById("cust-1")
        assertThat(stored!!.name).isEqualTo("Jiban Das")
        assertThat(stored.phone).isEqualTo("2222222222")
        assertThat(stored.phoneNormalized).isEqualTo("2222222222")
        assertThat(stored.city).isEqualTo("Howrah")
        assertThat(stored.openingBalancePaise).isEqualTo(50_000L)
        assertThat(stored.openingBalanceDate).isEqualTo("2026-04-01")
        assertThat(stored.openingBalanceNote).isEqualTo("old note")
        assertThat(stored.currentBalancePaise).isEqualTo(777L)
        assertThat(stored.parentGroup).isEqualTo("Sundry Debtors")
        assertThat(stored.balanceType).isEqualTo("Dr")
        assertThat(stored.createdAt).isEqualTo(1L)
        assertThat(stored.rowVersion).isEqualTo(2L)
    }

    @Test
    fun updateCustomerDuplicateRenameRejectedAndRowUntouched(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()
        val first = repository.createCustomer(SEED_ID, Role.ADMIN, customerInput(name = "Alpha"))
        val firstId = (first as PartyResult.Success).partyId
        val second = repository.createCustomer(SEED_ID, Role.ADMIN, customerInput(name = "Beta"))
        val secondId = (second as PartyResult.Success).partyId

        val result = repository.updateCustomer(
            SEED_ID, Role.ADMIN, secondId, customerInput(name = " alpha "),
        )

        assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
        val failure = result as PartyResult.Failure
        assertThat(failure.reason).isEqualTo(PartyFailure.DUPLICATE_NAME)
        assertThat(failure.message).isEqualTo("Customer already exists")
        assertThat(db.partyDao().getById(secondId)!!.name).isEqualTo("Beta")
        assertThat(db.partyDao().getById(secondId)!!.rowVersion).isEqualTo(1L)
        assertThat(db.syncOutboxDao().pending(limit = 10)).hasSize(2)
        assertThat(db.partyDao().getById(firstId)).isNotNull()
    }

    @Test
    fun crossCompanyCustomerUpdateAndSupplierDeleteResolveNotFound(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.partyDao().insert(party(id = "cust-other", companyId = OTHER_COMPANY_ID, name = "Jiban", partyType = "customer"))
        db.partyDao().insert(party(id = "sup-other", companyId = OTHER_COMPANY_ID, name = "Acme", partyType = "supplier"))
        val repository = repository()

        val update = repository.updateCustomer(
            SEED_ID, Role.ADMIN, "cust-other", customerInput(name = "Fresh"),
        )
        assertThat(update).isInstanceOf(PartyResult.Failure::class.java)
        val updateFailure = update as PartyResult.Failure
        assertThat(updateFailure.reason).isEqualTo(PartyFailure.NOT_FOUND)
        assertThat(updateFailure.message).isEqualTo("Customer not found.")

        val delete = repository.deleteSupplier(SEED_ID, Role.ADMIN, "sup-other")
        assertThat(delete).isInstanceOf(PartyResult.Failure::class.java)
        val deleteFailure = delete as PartyResult.Failure
        assertThat(deleteFailure.reason).isEqualTo(PartyFailure.NOT_FOUND)
        assertThat(deleteFailure.message).isEqualTo("Supplier not found.")

        assertThat(db.partyDao().getById("cust-other")!!.name).isEqualTo("Jiban")
        assertThat(db.partyDao().getById("sup-other")).isNotNull()
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun createSupplierAppliesDefaultsTrimsAndNormalizesBlankToNull(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()

        val result = repository.createSupplier(
            SEED_ID,
            Role.INVENTOR,
            supplierInput(
                name = "  Acme Traders ",
                contactName = "  ",
                email = " ",
                phone = " +91 90000 11111 ",
                address = " ",
                city = " ",
                state = " ",
                stateCode = "19",
                gstin = " ",
                paymentTerms = " 30 days ",
                notes = " ",
                leadTimeDays = 0,
                minOrderQty = Quantity(5_000L),
            ),
        )

        assertThat(result).isInstanceOf(PartyResult.Success::class.java)
        val partyId = (result as PartyResult.Success).partyId
        val stored = db.partyDao().getById(partyId)
        assertThat(stored).isNotNull()
        assertThat(stored!!.name).isEqualTo("Acme Traders")
        assertThat(stored.nameKey).isEqualTo("acme traders")
        assertThat(stored.partyType).isEqualTo("supplier")
        assertThat(stored.parentGroup).isEqualTo("Sundry Creditors")
        assertThat(stored.balanceType).isEqualTo("Cr")
        assertThat(stored.contactPerson).isNull()
        assertThat(stored.email).isNull()
        assertThat(stored.phone).isEqualTo("+91 90000 11111")
        assertThat(stored.phoneNormalized).isEqualTo("9000011111")
        assertThat(stored.address).isNull()
        assertThat(stored.city).isNull()
        assertThat(stored.state).isNull()
        assertThat(stored.stateCode).isNull()
        assertThat(stored.gstin).isNull()
        assertThat(stored.paymentTerms).isEqualTo("30 days")
        assertThat(stored.notes).isNull()
        assertThat(stored.leadTimeDays).isEqualTo(0)
        assertThat(stored.minOrderQtyMilli).isEqualTo(5_000L)
        assertThat(stored.isActive).isTrue()
        assertThat(stored.openingBalancePaise).isEqualTo(0L)
        assertThat(stored.currentBalancePaise).isEqualTo(0L)
        assertThat(stored.rowVersion).isEqualTo(1L)

        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending).hasSize(1)
        val payload = JSONObject(pending.single().payloadJson)
        assertThat(payload.getString("party_type")).isEqualTo("supplier")
        assertThat(payload.optInt("lead_time_days")).isEqualTo(0)
        assertThat(payload.optLong("min_order_qty_milli")).isEqualTo(5_000L)
        assertThat(payload.isNull("contact_person")).isTrue()
    }

    @Test
    fun createSupplierWithActiveStoresStatusAtomicallyAndFailureLeavesNoRow(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()

        val created = repository.createSupplierWithActive(
            SEED_ID, Role.ADMIN, supplierInput(name = "Dormant"), active = false,
        )
        assertThat(created).isInstanceOf(PartyResult.Success::class.java)
        val originalId = (created as PartyResult.Success).partyId
        val stored = db.partyDao().getById(originalId)
        assertThat(stored!!.isActive).isFalse()
        // One insert, one outbox row: no follow-up activation flip.
        assertThat(db.syncOutboxDao().pending(limit = 10)).hasSize(1)

        val duplicate = repository.createSupplierWithActive(
            SEED_ID, Role.ADMIN, supplierInput(name = "Dormant"), active = true,
        )
        assertThat(duplicate).isInstanceOf(PartyResult.Failure::class.java)
        // The original "Dormant" row IS live: the failed duplicate must
        // leave exactly that one row, with its original id, untouched.
        val live = db.partyDao().getLiveByCompany(SEED_ID, "supplier")
        assertThat(live).hasSize(1)
        assertThat(live.single().id).isEqualTo(originalId)
        assertThat(live.single().isActive).isFalse()
        assertThat(db.syncOutboxDao().pending(limit = 10)).hasSize(1)
    }

    @Test
    fun createSupplierWithActiveRollsBackWhenOutboxRecordThrows(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val throwingWriter = OutboxWriter(
            syncOutboxDao = { throw IllegalStateException("outbox boom") },
            clock = clock,
        )
        val repository = repository(outboxWriter = throwingWriter)

        var thrown: Exception? = null
        try {
            repository.createSupplierWithActive(
                SEED_ID, Role.ADMIN, supplierInput(name = "Ghost"), active = false,
            )
            fail("expected the outbox failure to propagate after rollback")
        } catch (e: IllegalStateException) {
            thrown = e
        }

        assertThat(thrown?.message).isEqualTo("outbox boom")
        // The insert and the outbox write share one transaction: a failed
        // outbox write leaves no partial supplier row behind.
        assertThat(db.partyDao().getLiveByNameKey(SEED_ID, "supplier", "ghost")).isNull()
        assertThat(db.partyDao().getLiveByCompany(SEED_ID, "supplier")).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun createSupplierNonCanonicalStateKeepsSubmittedCodeAndLeadUpperBoundAccepted(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()

        val result = repository.createSupplier(
            SEED_ID,
            Role.ADMIN,
            supplierInput(name = "Acme", state = " Old Province ", stateCode = " 77 ", leadTimeDays = 365),
        )

        assertThat(result).isInstanceOf(PartyResult.Success::class.java)
        val stored = db.partyDao().getById((result as PartyResult.Success).partyId)
        assertThat(stored!!.state).isEqualTo("Old Province")
        assertThat(stored.stateCode).isEqualTo("77")
        assertThat(stored.leadTimeDays).isEqualTo(365)
    }

    @Test
    fun createSupplierLeadAndMinOrderBoundsRejectedWithWebMessages(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()

        val negativeLead = repository.createSupplier(
            SEED_ID, Role.ADMIN, supplierInput(name = "Acme", leadTimeDays = -1),
        )
        assertThat(negativeLead).isInstanceOf(PartyResult.Failure::class.java)
        val leadFailure = negativeLead as PartyResult.Failure
        assertThat(leadFailure.reason).isEqualTo(PartyFailure.VALIDATION)
        assertThat(leadFailure.message).isEqualTo("Must be 0 or more")
        assertThat(leadFailure.fieldErrors).containsEntry("leadTimeDays", "Must be 0 or more")

        val bigLead = repository.createSupplier(
            SEED_ID, Role.ADMIN, supplierInput(name = "Acme", leadTimeDays = 366),
        )
        assertThat(bigLead).isInstanceOf(PartyResult.Failure::class.java)
        val bigLeadFailure = bigLead as PartyResult.Failure
        assertThat(bigLeadFailure.reason).isEqualTo(PartyFailure.VALIDATION)
        assertThat(bigLeadFailure.message).isEqualTo("Must be 365 or less")
        assertThat(bigLeadFailure.fieldErrors).containsEntry("leadTimeDays", "Must be 365 or less")

        val negativeMin = repository.createSupplier(
            SEED_ID, Role.ADMIN, supplierInput(name = "Acme", minOrderQty = Quantity(-1L)),
        )
        assertThat(negativeMin).isInstanceOf(PartyResult.Failure::class.java)
        val minFailure = negativeMin as PartyResult.Failure
        assertThat(minFailure.reason).isEqualTo(PartyFailure.VALIDATION)
        assertThat(minFailure.message).isEqualTo("Must be 0 or more")
        assertThat(minFailure.fieldErrors).containsEntry("minOrderQty", "Must be 0 or more")

        val badEmail = repository.createSupplier(
            SEED_ID, Role.ADMIN, supplierInput(name = "Acme", email = "nope"),
        )
        assertThat(badEmail).isInstanceOf(PartyResult.Failure::class.java)
        assertThat((badEmail as PartyResult.Failure).fieldErrors)
            .containsEntry("email", "Invalid email")

        assertThat(countRows("parties")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun createSupplierDuplicateNameRejectedWithSupplierMessage(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()
        assertThat(
            repository.createSupplier(SEED_ID, Role.ADMIN, supplierInput(name = "Acme")),
        ).isInstanceOf(PartyResult.Success::class.java)

        val result = repository.createSupplier(SEED_ID, Role.ADMIN, supplierInput(name = " ACME "))

        assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
        val failure = result as PartyResult.Failure
        assertThat(failure.reason).isEqualTo(PartyFailure.DUPLICATE_NAME)
        assertThat(failure.message).isEqualTo("Supplier already exists")
        assertThat(countRows("parties")).isEqualTo(1)
    }

    @Test
    fun updateSupplierWritesSupplierFieldsAndLeavesActiveUntouched(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()
        val created = repository.createSupplier(SEED_ID, Role.ADMIN, supplierInput(name = "Acme", leadTimeDays = 7))
        val partyId = (created as PartyResult.Success).partyId
        val deactivated = repository.setSupplierActive(SEED_ID, Role.ADMIN, partyId, active = false)
        assertThat(deactivated).isInstanceOf(PartyResult.Success::class.java)

        val result = repository.updateSupplier(
            SEED_ID,
            Role.ADMIN,
            partyId,
            supplierInput(
                name = "Acme Infra",
                contactName = "Rahul",
                leadTimeDays = 14,
                minOrderQty = Quantity(2_500L),
                paymentTerms = "15 days",
            ),
        )

        assertThat(result).isInstanceOf(PartyResult.Success::class.java)
        val stored = db.partyDao().getById(partyId)
        assertThat(stored!!.name).isEqualTo("Acme Infra")
        assertThat(stored.nameKey).isEqualTo("acme infra")
        assertThat(stored.contactPerson).isEqualTo("Rahul")
        assertThat(stored.leadTimeDays).isEqualTo(14)
        assertThat(stored.minOrderQtyMilli).isEqualTo(2_500L)
        assertThat(stored.paymentTerms).isEqualTo("15 days")
        assertThat(stored.isActive).isFalse()
        assertThat(stored.rowVersion).isEqualTo(3L)
        assertThat(stored.parentGroup).isEqualTo("Sundry Creditors")
    }

    @Test
    fun setSupplierActiveFlipsOnlyIsActiveWithOutboxRow(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(
            party(id = "sup-1", companyId = SEED_ID, name = "Acme", partyType = "supplier", isActive = true),
        )
        val repository = repository()

        val result = repository.setSupplierActive(SEED_ID, Role.ADMIN, "sup-1", active = false)

        assertThat(result).isInstanceOf(PartyResult.Success::class.java)
        val stored = db.partyDao().getById("sup-1")
        assertThat(stored!!.isActive).isFalse()
        assertThat(stored.name).isEqualTo("Acme")
        assertThat(stored.updatedAt).isEqualTo(NOW)
        assertThat(stored.rowVersion).isEqualTo(2L)
        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending).hasSize(1)
        assertThat(pending.single().entityType).isEqualTo("party")
        assertThat(pending.single().opType).isEqualTo("UPSERT")
        assertThat(pending.single().baseRowVersion).isEqualTo(1L)
        assertThat(JSONObject(pending.single().payloadJson).optBoolean("is_active")).isFalse()

        val missing = repository.setSupplierActive(SEED_ID, Role.ADMIN, "no-such", active = false)
        assertThat(missing).isInstanceOf(PartyResult.Failure::class.java)
        assertThat((missing as PartyResult.Failure).reason).isEqualTo(PartyFailure.NOT_FOUND)
        assertThat(db.syncOutboxDao().pending(limit = 10)).hasSize(1)
    }

    @Test
    fun inventorDeniedDeleteSupplierWritesNothing(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(party(id = "sup-1", companyId = SEED_ID, name = "Acme", partyType = "supplier"))
        val repository = repository()
        assertThat(RolePermissions.allows(Role.INVENTOR, Permission.DELETE_SUPPLIER)).isFalse()

        val result = repository.deleteSupplier(SEED_ID, Role.INVENTOR, "sup-1")

        assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
        val failure = result as PartyResult.Failure
        assertThat(failure.reason).isEqualTo(PartyFailure.PERMISSION_DENIED)
        assertThat(failure.message).isEqualTo("Only an admin can delete suppliers.")
        assertThat(db.partyDao().getById("sup-1")).isNotNull()
        assertThat(db.partyDao().getById("sup-1")!!.deletedAt).isNull()
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun deleteSupplierNullsActiveAndArchivedItemsTombstonesAndFreesName(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-1", companyId = SEED_ID, name = "Grocery", slug = "grocery",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        db.partyDao().insert(party(id = "sup-1", companyId = SEED_ID, name = "Acme", partyType = "supplier"))
        db.stockItemDao().insert(stockItem(id = "item-active", categoryId = "cat-1", supplierId = "sup-1", sku = "SKU-A"))
        db.stockItemDao().insert(
            stockItem(id = "item-archived", categoryId = "cat-1", supplierId = "sup-1", sku = "SKU-B", status = "archived"),
        )
        db.stockItemDao().insert(
            stockItem(id = "item-gone", categoryId = "cat-1", supplierId = "sup-1", sku = "SKU-C", deletedAt = 5L),
        )
        val repository = repository()

        val result = repository.deleteSupplier(SEED_ID, Role.ADMIN, "sup-1")

        assertThat(result).isInstanceOf(PartyResult.Success::class.java)
        assertThat(db.partyDao().getById("sup-1")).isNull()
        val tombstone = db.partyDao().getByIdIncludingTombstoned("sup-1")
        assertThat(tombstone).isNotNull()
        assertThat(tombstone!!.name).isEqualTo("Acme")
        assertThat(tombstone.nameKey).isEqualTo("deleted:sup-1")
        assertThat(tombstone.deletedAt).isEqualTo(NOW)
        assertThat(tombstone.updatedAt).isEqualTo(NOW)
        assertThat(tombstone.rowVersion).isEqualTo(2L)

        for (itemId in listOf("item-active", "item-archived")) {
            val item = db.stockItemDao().getById(itemId)
            assertThat(item!!.supplierId).isNull()
            assertThat(item.rowVersion).isEqualTo(2L)
            assertThat(item.updatedAt).isEqualTo(NOW)
        }
        val gone = db.query("SELECT supplier_id, row_version FROM stock_items WHERE id = 'item-gone'", null)
        gone.use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            assertThat(cursor.getString(0)).isEqualTo("sup-1")
            assertThat(cursor.getLong(1)).isEqualTo(1L)
        }

        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending).hasSize(3)
        val itemRows = pending.filter { it.entityType == "stock_item" }
        assertThat(itemRows).hasSize(2)
        assertThat(itemRows.map { it.opType }).containsExactly("UPSERT", "UPSERT")
        assertThat(itemRows.map { it.entityId }).containsExactly("item-active", "item-archived")
        for (row in itemRows) {
            assertThat(row.baseRowVersion).isEqualTo(1L)
            assertThat(JSONObject(row.payloadJson).isNull("supplierId")).isTrue()
        }
        val partyRows = pending.filter { it.entityType == "party" }
        assertThat(partyRows).hasSize(1)
        assertThat(partyRows.single().opType).isEqualTo("DELETE")
        assertThat(partyRows.single().baseRowVersion).isEqualTo(1L)
        val partyPayload = JSONObject(partyRows.single().payloadJson)
        assertThat(partyPayload.getString("name_key")).isEqualTo("deleted:sup-1")
        assertThat(partyPayload.optLong("deleted_at")).isEqualTo(NOW)

        val recreated = repository.createSupplier(SEED_ID, Role.ADMIN, supplierInput(name = "acme"))
        assertThat(recreated).isInstanceOf(PartyResult.Success::class.java)
    }

    // ---- M15 Task 4: the guard counts real purchase vouchers (web rule) ----

    @Test
    fun deleteSupplierBlockedWhenPurchaseVoucherLinksPartyId(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(party(id = "sup-1", companyId = SEED_ID, name = "Acme Traders", partyType = "supplier"))
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-1", companyId = SEED_ID, name = "Grocery", slug = "grocery",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        db.stockItemDao().insert(
            stockItem(id = "item-1", categoryId = "cat-1", supplierId = "sup-1", sku = "SKU-1"),
        )
        db.voucherDao().insert(
            voucher(id = "v-purchase", voucherType = "Purchase", partyId = "sup-1", partyName = "Acme Traders"),
        )
        val repository = repository()

        val result = repository.deleteSupplier(SEED_ID, Role.ADMIN, "sup-1")

        assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
        val failure = result as PartyResult.Failure
        assertThat(failure.reason).isEqualTo(PartyFailure.HAS_HISTORY)
        assertThat(failure.message)
            .isEqualTo("This supplier has purchase history and cannot be deleted. Deactivate it instead.")
        assertThat(db.partyDao().getById("sup-1")).isNotNull()
        assertThat(db.partyDao().getById("sup-1")!!.deletedAt).isNull()
        assertThat(db.stockItemDao().getById("item-1")!!.supplierId).isEqualTo("sup-1")
        assertThat(db.voucherDao().getById(SEED_ID, "v-purchase")).isNotNull()
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun deleteSupplierBlockedByNormalizedNameMatchOnUnlinkedVoucher(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        // Doubled internal space on the supplier vs different spacing and
        // case on the imported voucher name: normalizePartyName makes them
        // equal, while the name_key comparison would not.
        db.partyDao().insert(
            party(id = "sup-1", companyId = SEED_ID, name = "Acme  Traders", partyType = "supplier"),
        )
        db.voucherDao().insert(
            voucher(
                id = "v-imported",
                voucherType = "Payment",
                partyId = null,
                partyName = "  acme   TRADERS  ",
            ),
        )
        val repository = repository()

        val result = repository.deleteSupplier(SEED_ID, Role.ADMIN, "sup-1")

        assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
        val failure = result as PartyResult.Failure
        assertThat(failure.reason).isEqualTo(PartyFailure.HAS_HISTORY)
        assertThat(failure.message)
            .isEqualTo("This supplier has purchase history and cannot be deleted. Deactivate it instead.")
        assertThat(db.partyDao().getById("sup-1")).isNotNull()
        assertThat(db.partyDao().getById("sup-1")!!.deletedAt).isNull()
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun deleteSupplierBlockedByNameMatchEvenWhenVoucherLinksAnotherParty(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(party(id = "sup-1", companyId = SEED_ID, name = "Acme Traders", partyType = "supplier"))
        db.partyDao().insert(party(id = "cust-1", companyId = SEED_ID, name = "Jiban Das", partyType = "customer"))
        // Web has no party_id predicate on the name fallback: the voucher
        // points elsewhere but still carries the supplier's name.
        db.voucherDao().insert(
            voucher(id = "v-debit-note", voucherType = "Debit Note", partyId = "cust-1", partyName = "acme traders"),
        )
        val repository = repository()

        val result = repository.deleteSupplier(SEED_ID, Role.ADMIN, "sup-1")

        assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
        val failure = result as PartyResult.Failure
        assertThat(failure.reason).isEqualTo(PartyFailure.HAS_HISTORY)
        assertThat(failure.message)
            .isEqualTo("This supplier has purchase history and cannot be deleted. Deactivate it instead.")
        assertThat(db.partyDao().getById("sup-1")).isNotNull()
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun deleteSupplierWithoutMatchingPurchaseVouchersTombstonesAsToday(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(party(id = "sup-1", companyId = SEED_ID, name = "Acme Traders", partyType = "supplier"))
        db.partyDao().insert(party(id = "sup-2", companyId = SEED_ID, name = "Bravo Supplies", partyType = "supplier"))
        // Different linked party, prefix-only name (no wildcard matching),
        // blank name, and a tombstoned exact match: none keep "Acme
        // Traders" alive.
        db.voucherDao().insert(
            voucher(id = "v-other-party", voucherType = "Purchase", partyId = "sup-2", partyName = "Bravo Supplies"),
        )
        db.voucherDao().insert(
            voucher(id = "v-prefix", voucherType = "Purchase", partyId = null, partyName = "Acme Traders Ltd"),
        )
        db.voucherDao().insert(
            voucher(id = "v-blank", voucherType = "Purchase", partyId = null, partyName = "   "),
        )
        db.voucherDao().insert(
            voucher(
                id = "v-deleted",
                voucherType = "Purchase",
                partyId = "sup-1",
                partyName = "Acme Traders",
                deletedAt = 5L,
            ),
        )
        val repository = repository()

        val result = repository.deleteSupplier(SEED_ID, Role.ADMIN, "sup-1")

        assertThat(result).isInstanceOf(PartyResult.Success::class.java)
        assertThat((result as PartyResult.Success).partyId).isEqualTo("sup-1")
        assertThat(db.partyDao().getById("sup-1")).isNull()
        val tombstone = db.partyDao().getByIdIncludingTombstoned("sup-1")
        assertThat(tombstone).isNotNull()
        assertThat(tombstone!!.nameKey).isEqualTo("deleted:sup-1")
        assertThat(tombstone.deletedAt).isEqualTo(NOW)
        assertThat(tombstone.rowVersion).isEqualTo(2L)
        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending).hasSize(1)
        assertThat(pending.single().entityType).isEqualTo("party")
        assertThat(pending.single().opType).isEqualTo("DELETE")
    }

    @Test
    fun deleteSupplierIgnoresSalesReceiptAndJournalVouchers(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(party(id = "sup-1", companyId = SEED_ID, name = "Acme Traders", partyType = "supplier"))
        // Only Purchase/Payment/Debit Note block (web PURCHASE_VOUCHER_TYPES).
        for ((id, type) in listOf("v-sales" to "Sales", "v-receipt" to "Receipt", "v-journal" to "Journal")) {
            db.voucherDao().insert(
                voucher(id = id, voucherType = type, partyId = "sup-1", partyName = "Acme Traders"),
            )
        }
        val repository = repository()

        val result = repository.deleteSupplier(SEED_ID, Role.ADMIN, "sup-1")

        assertThat(result).isInstanceOf(PartyResult.Success::class.java)
        val tombstone = db.partyDao().getByIdIncludingTombstoned("sup-1")
        assertThat(tombstone).isNotNull()
        assertThat(tombstone!!.nameKey).isEqualTo("deleted:sup-1")
        assertThat(tombstone.deletedAt).isEqualTo(NOW)
        // The non-purchase vouchers stay untouched.
        for (id in listOf("v-sales", "v-receipt", "v-journal")) {
            assertThat(db.voucherDao().getById(SEED_ID, id)).isNotNull()
        }
    }

    @Test
    fun deleteSupplierRollsBackWhenOutboxRecordThrows(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(party(id = "sup-1", companyId = SEED_ID, name = "Acme", partyType = "supplier"))
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-1", companyId = SEED_ID, name = "Grocery", slug = "grocery",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        db.stockItemDao().insert(
            stockItem(id = "item-1", categoryId = "cat-1", supplierId = "sup-1", sku = "SKU-1"),
        )
        db.stockItemDao().insert(
            stockItem(id = "item-2", categoryId = "cat-1", supplierId = "sup-1", sku = "SKU-2", status = "archived"),
        )
        val throwingWriter = OutboxWriter(
            syncOutboxDao = { throw IllegalStateException("outbox boom") },
            clock = clock,
        )
        val repository = repository(outboxWriter = throwingWriter)

        var thrown: Exception? = null
        try {
            repository.deleteSupplier(SEED_ID, Role.ADMIN, "sup-1")
            fail("expected the outbox failure to propagate after rollback")
        } catch (e: IllegalStateException) {
            thrown = e
        }

        assertThat(thrown?.message).isEqualTo("outbox boom")
        val partyRow = db.partyDao().getById("sup-1")
        assertThat(partyRow).isNotNull()
        assertThat(partyRow!!.deletedAt).isNull()
        assertThat(partyRow.nameKey).isEqualTo("acme")
        assertThat(partyRow.rowVersion).isEqualTo(1L)
        for (itemId in listOf("item-1", "item-2")) {
            val item = db.stockItemDao().getById(itemId)
            assertThat(item!!.supplierId).isEqualTo("sup-1")
            assertThat(item.rowVersion).isEqualTo(1L)
            assertThat(item.updatedAt).isEqualTo(1L)
        }
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun deleteCustomerIdAsSupplierResolvesNotFound(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(party(id = "cust-1", companyId = SEED_ID, name = "Jiban", partyType = "customer"))
        val repository = repository()

        val result = repository.deleteSupplier(SEED_ID, Role.ADMIN, "cust-1")

        assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
        assertThat((result as PartyResult.Failure).reason).isEqualTo(PartyFailure.NOT_FOUND)
        assertThat(db.partyDao().getById("cust-1")).isNotNull()
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    // ---- Task 4: debt derivation, opening debt, party reads ----

    @Test
    fun customerDebtSummaryDerivesOpeningDueAndTotalWithZeroPaidAndInvoiceDebt(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.partyDao().insert(
            party(
                id = "cust-bravo",
                companyId = SEED_ID,
                name = "Bravo Stores",
                partyType = "customer",
                phone = "9876543210",
                openingBalancePaise = 150_00L,
                openingBalanceDate = "2026-04-01",
                openingBalanceNote = "carried forward",
                currentBalancePaise = 999_999L,
            ).copy(
                email = "bravo@example.com",
                address = "12 MG Road",
                city = "Kolkata",
                state = "West Bengal",
                stateCode = "19",
                gstin = "19AAAAA0000A1Z5",
            ),
        )
        db.partyDao().insert(party(id = "cust-alpha", companyId = SEED_ID, name = "alpha stores", partyType = "customer"))
        db.partyDao().insert(party(id = "sup-1", companyId = SEED_ID, name = "Charlie Supplies", partyType = "supplier"))
        db.partyDao().insert(
            party(id = "cust-tomb", companyId = SEED_ID, name = "Delta Deleted", partyType = "customer", openingBalancePaise = 42_00L)
                .copy(deletedAt = 99L),
        )
        db.partyDao().insert(
            party(id = "cust-other", companyId = OTHER_COMPANY_ID, name = "Echo Other", partyType = "customer", openingBalancePaise = 42_00L),
        )
        val repository = repository()

        val summary = repository.customerById(SEED_ID, "cust-bravo")
        assertThat(summary).isNotNull()
        assertThat(summary!!.partyId).isEqualTo("cust-bravo")
        assertThat(summary.name).isEqualTo("Bravo Stores")
        assertThat(summary.phone).isEqualTo("9876543210")
        assertThat(summary.email).isEqualTo("bravo@example.com")
        assertThat(summary.address).isEqualTo("12 MG Road")
        assertThat(summary.city).isEqualTo("Kolkata")
        assertThat(summary.state).isEqualTo("West Bengal")
        assertThat(summary.stateCode).isEqualTo("19")
        assertThat(summary.gstin).isEqualTo("19AAAAA0000A1Z5")
        assertThat(summary.openingBalancePaise).isEqualTo(150_00L)
        // M13/M11 derivation seams pinned pre-implementation: no
        // allocations or invoices exist yet, so both terms are 0 and
        // due/total are the full opening balance (current_balance
        // 999999 above is never read for debt).
        assertThat(summary.openingPaidPaise).isEqualTo(0L)
        assertThat(summary.openingDuePaise).isEqualTo(150_00L)
        assertThat(summary.invoiceDebtPaise).isEqualTo(0L)
        assertThat(summary.totalDebtPaise).isEqualTo(150_00L)
        assertThat(summary.openingBalanceDate).isEqualTo("2026-04-01")
        assertThat(summary.openingBalanceNote).isEqualTo("carried forward")
        assertThat(summary.isActive).isTrue()

        val observed = repository.observeCustomers(SEED_ID).first()
        assertThat(observed.map { it.partyId }).containsExactly("cust-alpha", "cust-bravo").inOrder()
        assertThat(observed.first { it.partyId == "cust-alpha" }.totalDebtPaise).isEqualTo(0L)

        assertThat(repository.customerById(SEED_ID, "sup-1")).isNull()
        assertThat(repository.customerById(OTHER_COMPANY_ID, "cust-bravo")).isNull()
        assertThat(repository.customerById(SEED_ID, "cust-other")).isNull()
        assertThat(repository.customerById(SEED_ID, "cust-tomb")).isNull()
        assertThat(repository.customerById(SEED_ID, "missing")).isNull()
    }

    @Test
    fun createCustomerThenCustomerByIdIsAllZeroSummary(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()
        val created = repository.createCustomer(SEED_ID, Role.ADMIN, customerInput(name = "Jiban"))
        val partyId = (created as PartyResult.Success).partyId

        val summary = repository.customerById(SEED_ID, partyId)

        assertThat(summary).isNotNull()
        assertThat(summary!!.openingBalancePaise).isEqualTo(0L)
        assertThat(summary.openingPaidPaise).isEqualTo(0L)
        assertThat(summary.openingDuePaise).isEqualTo(0L)
        assertThat(summary.invoiceDebtPaise).isEqualTo(0L)
        assertThat(summary.totalDebtPaise).isEqualTo(0L)
        assertThat(summary.openingBalanceDate).isNull()
        assertThat(summary.openingBalanceNote).isNull()
        assertThat(summary.isActive).isTrue()
    }

    @Test
    fun setOpeningDebtHappyPathWritesOnlyOpeningTrioAndBlankNoteBecomesNull(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val before = party(
            id = "cust-1",
            companyId = SEED_ID,
            name = "Jiban Das",
            partyType = "customer",
            phone = "9876543210",
            openingBalancePaise = 50_00L,
            openingBalanceDate = "2026-01-01",
            openingBalanceNote = "old note",
            currentBalancePaise = 777L,
        ).copy(email = "jiban@example.com", city = "Kolkata", gstin = "19AAAAA0000A1Z5")
        db.partyDao().insert(before)
        val repository = repository()

        val result = repository.setOpeningDebt(
            SEED_ID, Role.ADMIN, "cust-1",
            grossPaise = 150_00L, dateIso = "2026-04-15", note = "  carried forward  ",
        )

        assertThat(result).isInstanceOf(PartyResult.Success::class.java)
        assertThat((result as PartyResult.Success).partyId).isEqualTo("cust-1")
        val stored = db.partyDao().getById("cust-1")
        assertThat(stored).isEqualTo(
            before.copy(
                openingBalancePaise = 150_00L,
                openingBalanceDate = "2026-04-15",
                openingBalanceNote = "carried forward",
                updatedAt = NOW,
                rowVersion = 2L,
            ),
        )
        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending).hasSize(1)
        assertThat(pending.single().entityType).isEqualTo("party")
        assertThat(pending.single().entityId).isEqualTo("cust-1")
        assertThat(pending.single().opType).isEqualTo("UPSERT")
        assertThat(pending.single().baseRowVersion).isEqualTo(1L)
        val payload = JSONObject(pending.single().payloadJson)
        assertThat(payload.optLong("opening_balance_paise")).isEqualTo(150_00L)
        assertThat(payload.getString("opening_balance_date")).isEqualTo("2026-04-15")
        assertThat(payload.getString("opening_balance_note")).isEqualTo("carried forward")
        assertThat(repository.customerById(SEED_ID, "cust-1")!!.totalDebtPaise).isEqualTo(150_00L)

        val blanked = repository.setOpeningDebt(
            SEED_ID, Role.ADMIN, "cust-1",
            grossPaise = 0L, dateIso = "2026-04-16", note = "   ",
        )
        assertThat(blanked).isInstanceOf(PartyResult.Success::class.java)
        val cleared = db.partyDao().getById("cust-1")
        assertThat(cleared!!.openingBalancePaise).isEqualTo(0L)
        assertThat(cleared.openingBalanceDate).isEqualTo("2026-04-16")
        assertThat(cleared.openingBalanceNote).isNull()
        assertThat(cleared.rowVersion).isEqualTo(3L)
        assertThat(cleared.name).isEqualTo("Jiban Das")
        assertThat(cleared.currentBalancePaise).isEqualTo(777L)
    }

    @Test
    fun inventorSetOpeningDebtPermissionDeniedAndNothingWritten(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val before = party(
            id = "cust-1", companyId = SEED_ID, name = "Jiban", partyType = "customer",
            openingBalancePaise = 50_00L, openingBalanceDate = "2026-01-01", openingBalanceNote = "old note",
        )
        db.partyDao().insert(before)
        val repository = repository()
        assertThat(RolePermissions.allows(Role.INVENTOR, Permission.EDIT_OPENING_DEBT)).isFalse()

        val result = repository.setOpeningDebt(
            SEED_ID, Role.INVENTOR, "cust-1",
            grossPaise = 150_00L, dateIso = "2026-04-15", note = "fresh",
        )

        assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
        val failure = result as PartyResult.Failure
        assertThat(failure.reason).isEqualTo(PartyFailure.PERMISSION_DENIED)
        assertThat(failure.message).isEqualTo("Only an admin can edit opening debt.")
        assertThat(db.partyDao().getById("cust-1")).isEqualTo(before)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun setOpeningDebtSupplierCrossCompanyAndMissingResolveNotFound(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        val supplier = party(id = "sup-1", companyId = SEED_ID, name = "Acme", partyType = "supplier")
        val otherCustomer = party(id = "cust-other", companyId = OTHER_COMPANY_ID, name = "Jiban", partyType = "customer")
        db.partyDao().insert(supplier)
        db.partyDao().insert(otherCustomer)
        val repository = repository()

        for (partyId in listOf("sup-1", "cust-other", "missing")) {
            val result = repository.setOpeningDebt(
                SEED_ID, Role.ADMIN, partyId,
                grossPaise = 150_00L, dateIso = "2026-04-15", note = null,
            )
            assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
            val failure = result as PartyResult.Failure
            assertThat(failure.reason).isEqualTo(PartyFailure.NOT_FOUND)
            assertThat(failure.message).isEqualTo("Customer not found.")
        }
        assertThat(db.partyDao().getById("sup-1")).isEqualTo(supplier)
        assertThat(db.partyDao().getById("cust-other")).isEqualTo(otherCustomer)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun setOpeningDebtNegativeGrossValidatedWithAlreadyPaidTemplateMessage(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val before = party(id = "cust-1", companyId = SEED_ID, name = "Jiban", partyType = "customer", openingBalancePaise = 50_00L)
        db.partyDao().insert(before)
        val repository = repository()

        val result = repository.setOpeningDebt(
            SEED_ID, Role.ADMIN, "cust-1",
            grossPaise = -1L, dateIso = "2026-04-15", note = null,
        )

        assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
        val failure = result as PartyResult.Failure
        assertThat(failure.reason).isEqualTo(PartyFailure.VALIDATION)
        // This fixture seeds no opening allocations, so opening_paid
        // is 0 and the web template renders ₹0.00.
        assertThat(failure.message).isEqualTo("Opening balance cannot be less than the ₹0.00 already paid.")
        assertThat(db.partyDao().getById("cust-1")).isEqualTo(before)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun setOpeningDebtRefusesGrossBelowOpeningAllocationsPaidAndAllowsEqual(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(
            party(
                id = "cust-1", companyId = SEED_ID, name = "Jiban Das", partyType = "customer",
                openingBalancePaise = 1_000_000L, openingBalanceDate = "2026-01-01",
            ),
        )
        val created = receiptRepository().createReceipt(
            SEED_ID, Role.ADMIN,
            ReceiptCreateInput(
                partyId = "cust-1", receiptDateIso = "2026-01-15",
                amountPaise = 400_000L, paymentMode = "Cash", note = null,
                idempotencyKey = "opening-paid-4000",
            ),
        )
        assertThat(created).isInstanceOf(ReceiptCreateResult.Success::class.java)
        val repository = repository()

        val refused = repository.setOpeningDebt(
            SEED_ID, Role.ADMIN, "cust-1",
            grossPaise = 300_000L, dateIso = "2026-04-15", note = null,
        )
        assertThat(refused).isInstanceOf(PartyResult.Failure::class.java)
        val failure = refused as PartyResult.Failure
        assertThat(failure.reason).isEqualTo(PartyFailure.VALIDATION)
        assertThat(failure.message).isEqualTo(
            "Opening balance cannot be less than the ${Money(400_000L).formatInr()} already paid.",
        )
        assertThat(db.partyDao().getById("cust-1")!!.openingBalancePaise).isEqualTo(1_000_000L)

        val allowed = repository.setOpeningDebt(
            SEED_ID, Role.ADMIN, "cust-1",
            grossPaise = 400_000L, dateIso = "2026-04-15", note = null,
        )
        assertThat(allowed).isInstanceOf(PartyResult.Success::class.java)
        assertThat(db.partyDao().getById("cust-1")!!.openingBalancePaise).isEqualTo(400_000L)
        val summary = repository.customerById(SEED_ID, "cust-1")
        assertThat(summary!!.openingPaidPaise).isEqualTo(400_000L)
        assertThat(summary.openingDuePaise).isEqualTo(0L)
    }

    @Test
    fun setOpeningDebtImpossibleAndMalformedDatesRejectedWithoutRollover(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val before = party(id = "cust-1", companyId = SEED_ID, name = "Jiban", partyType = "customer", openingBalancePaise = 50_00L)
        db.partyDao().insert(before)
        val repository = repository()

        for (badDate in listOf("2026-02-31", "15-04-2026")) {
            val result = repository.setOpeningDebt(
                SEED_ID, Role.ADMIN, "cust-1",
                grossPaise = 150_00L, dateIso = badDate, note = null,
            )
            assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
            val failure = result as PartyResult.Failure
            assertThat(failure.reason).isEqualTo(PartyFailure.VALIDATION)
            assertThat(failure.message).isEqualTo("Enter a valid as-of date.")
        }
        assertThat(db.partyDao().getById("cust-1")).isEqualTo(before)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun observeSuppliersReemitsCountAfterItemOnlyUpdate(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-1", companyId = SEED_ID, name = "Grocery", slug = "grocery",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        db.partyDao().insert(
            party(id = "sup-alpha", companyId = SEED_ID, name = "alpha Traders", partyType = "supplier"),
        )
        val first = stockItem(id = "item-1", categoryId = "cat-1", supplierId = "sup-alpha", sku = "SKU-1")
        db.stockItemDao().insert(first)
        val repository = repository()

        // Subscribe before the item-only change: with the Task 4
        // bug, counts recomputed only on party emissions, so the
        // second emission would never arrive (timeout below).
        val emissions = async { repository.observeSuppliers(SEED_ID).take(2).toList() }
        delay(500L)
        db.stockItemDao().insert(
            stockItem(id = "item-2", categoryId = "cat-1", supplierId = "sup-alpha", sku = "SKU-2", status = "archived"),
        )
        val lists = withTimeout(10_000L) { emissions.await() }
        assertThat(lists).hasSize(2)
        assertThat(lists[0].single().itemCount).isEqualTo(1)
        assertThat(lists[1].single().itemCount).isEqualTo(2)

        // Linking an item away is also an item-only change and
        // must re-emit with the decremented count.
        val emissions2 = async { repository.observeSuppliers(SEED_ID).take(2).toList() }
        delay(500L)
        db.stockItemDao().update(first.copy(supplierId = null))
        val lists2 = withTimeout(10_000L) { emissions2.await() }
        assertThat(lists2[0].single().itemCount).isEqualTo(2)
        assertThat(lists2[1].single().itemCount).isEqualTo(1)
    }

    @Test
    fun observeSuppliersCountsLiveAnyStatusItemsAndScopesReads(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-1", companyId = SEED_ID, name = "Grocery", slug = "grocery",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-2", companyId = OTHER_COMPANY_ID, name = "Grocery", slug = "grocery",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        db.partyDao().insert(
            party(id = "sup-alpha", companyId = SEED_ID, name = "alpha Traders", partyType = "supplier", phone = "9000011111")
                .copy(
                    contactPerson = "Rahul",
                    email = "alpha@example.com",
                    address = "1 Park Street",
                    city = "Kolkata",
                    state = "West Bengal",
                    stateCode = "19",
                    gstin = "19AAAAA0000A1Z5",
                    paymentTerms = "30 days",
                    leadTimeDays = 7,
                    minOrderQtyMilli = 5_000L,
                    notes = "preferred",
                ),
        )
        db.partyDao().insert(
            party(id = "sup-bravo", companyId = SEED_ID, name = "Bravo Supplies", partyType = "supplier", isActive = false),
        )
        db.partyDao().insert(party(id = "cust-1", companyId = SEED_ID, name = "Charlie Customer", partyType = "customer"))
        db.partyDao().insert(
            party(id = "sup-tomb", companyId = SEED_ID, name = "Delta Deleted", partyType = "supplier").copy(deletedAt = 99L),
        )
        db.stockItemDao().insert(stockItem(id = "item-active", categoryId = "cat-1", supplierId = "sup-alpha", sku = "SKU-A"))
        db.stockItemDao().insert(
            stockItem(id = "item-archived", categoryId = "cat-1", supplierId = "sup-alpha", sku = "SKU-B", status = "archived"),
        )
        db.stockItemDao().insert(
            stockItem(id = "item-tomb", categoryId = "cat-1", supplierId = "sup-alpha", sku = "SKU-C", deletedAt = 5L),
        )
        db.stockItemDao().insert(
            stockItem(id = "item-other-company", categoryId = "cat-2", supplierId = "sup-alpha", sku = "SKU-D")
                .copy(companyId = OTHER_COMPANY_ID),
        )
        db.stockItemDao().insert(stockItem(id = "item-bravo", categoryId = "cat-1", supplierId = "sup-bravo", sku = "SKU-E"))
        val repository = repository()

        val observed = repository.observeSuppliers(SEED_ID).first()
        assertThat(observed.map { it.partyId }).containsExactly("sup-alpha", "sup-bravo").inOrder()
        assertThat(observed.map { it.itemCount }).containsExactly(2, 1).inOrder()

        val alpha = repository.supplierById(SEED_ID, "sup-alpha")
        assertThat(repository.linkedItems(SEED_ID, "sup-alpha", 1))
            .isEqualTo(repository.linkedItems(SEED_ID, "sup-alpha").take(1))
        assertThat(repository.linkedItemCount(SEED_ID, "sup-alpha")).isEqualTo(2)
        assertThat(alpha).isNotNull()
        assertThat(alpha!!.partyId).isEqualTo("sup-alpha")
        assertThat(alpha.name).isEqualTo("alpha Traders")
        assertThat(alpha.contactPerson).isEqualTo("Rahul")
        assertThat(alpha.email).isEqualTo("alpha@example.com")
        assertThat(alpha.phone).isEqualTo("9000011111")
        assertThat(alpha.address).isEqualTo("1 Park Street")
        assertThat(alpha.city).isEqualTo("Kolkata")
        assertThat(alpha.state).isEqualTo("West Bengal")
        assertThat(alpha.stateCode).isEqualTo("19")
        assertThat(alpha.gstin).isEqualTo("19AAAAA0000A1Z5")
        assertThat(alpha.paymentTerms).isEqualTo("30 days")
        assertThat(alpha.leadTimeDays).isEqualTo(7)
        assertThat(alpha.minOrderQtyMilli).isEqualTo(5_000L)
        assertThat(alpha.notes).isEqualTo("preferred")
        assertThat(alpha.isActive).isTrue()
        assertThat(alpha.itemCount).isEqualTo(2)

        assertThat(repository.supplierById(OTHER_COMPANY_ID, "sup-alpha")).isNull()
        assertThat(repository.supplierById(SEED_ID, "cust-1")).isNull()
        assertThat(repository.supplierById(SEED_ID, "sup-tomb")).isNull()
        assertThat(repository.supplierById(SEED_ID, "missing")).isNull()
    }

    @Test
    fun suppliersForResolutionIncludesInactiveInNameOrderAndScopesCompany(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.partyDao().insert(party(id = "sup-bravo", companyId = SEED_ID, name = "Bravo Supplies", partyType = "supplier", isActive = false))
        db.partyDao().insert(party(id = "sup-alpha", companyId = SEED_ID, name = "alpha Traders", partyType = "supplier"))
        db.partyDao().insert(party(id = "cust-1", companyId = SEED_ID, name = "Charlie Customer", partyType = "customer"))
        db.partyDao().insert(
            party(id = "sup-tomb", companyId = SEED_ID, name = "Delta Deleted", partyType = "supplier").copy(deletedAt = 99L),
        )
        db.partyDao().insert(party(id = "sup-other", companyId = OTHER_COMPANY_ID, name = "Echo Other", partyType = "supplier"))
        val repository = repository()

        val entries = repository.suppliersForResolution(SEED_ID)

        assertThat(entries.map { it.id }).containsExactly("sup-alpha", "sup-bravo").inOrder()
        assertThat(entries[0].name).isEqualTo("alpha Traders")
        assertThat(entries[0].isActive).isTrue()
        assertThat(entries[1].name).isEqualTo("Bravo Supplies")
        assertThat(entries[1].isActive).isFalse()
    }

    // ---------- customer directory paging (M10 Task 5) ----------

    @Test
    fun partyRefreshPreservesOrderedIdsAfterPageDrops(): Unit = runBlocking {
        val ids = List(123) { "party-$it" }
        fun source(rows: List<String>) = PartyPagingSource({ db.invalidationTracker }) { rows }
        suspend fun PartyPagingSource<String>.page(params: PagingSource.LoadParams<Int>) =
            load(params) as PagingSource.LoadResult.Page<Int, String>

        for (expected in listOf(ids, ids.reversed())) {
            val old = source(expected)
            val first = old.page(PagingSource.LoadParams.Refresh(null, 60, false))
            val retained = old.page(PagingSource.LoadParams.Append(first.nextKey!!, 17, false))
            val last = old.page(PagingSource.LoadParams.Append(retained.nextKey!!, 23, false))
            fun key(pages: List<PagingSource.LoadResult.Page<Int, String>>, anchor: Int, initial: Int) =
                old.getRefreshKey(PagingState(pages, anchor,
                    PagingConfig(20, enablePlaceholders = false, initialLoadSize = initial), 0))
            assertThat(key(listOf(first), 7, 20)).isEqualTo(0)
            val pages = listOf(retained, last)
            assertThat(key(pages, 7, 20)).isEqualTo(60)
            val start = key(pages, 25, 60)
            assertThat(start).isEqualTo(60)
            val fresh = source(expected)
            val middle = fresh.page(PagingSource.LoadParams.Refresh(start, 60, false))
            val left = fresh.page(PagingSource.LoadParams.Prepend(middle.prevKey!!, 37, false))
            val head = fresh.page(PagingSource.LoadParams.Prepend(left.prevKey!!, 41, false))
            val tail = fresh.page(PagingSource.LoadParams.Append(middle.nextKey!!, 11, false))
            assertThat(head.prevKey).isNull()
            assertThat(tail.nextKey).isNull()
            assertThat(head.data + left.data + middle.data + tail.data)
                .containsExactlyElementsIn(expected).inOrder()
            for (remaining in listOf(37, 0)) {
                val smaller = expected.take(remaining)
                val page = source(smaller).page(PagingSource.LoadParams.Refresh(start, 60, false))
                assertThat(page.data).containsExactlyElementsIn(smaller).inOrder()
                assertThat(page.prevKey).isNull()
                assertThat(page.nextKey).isNull()
            }
        }
    }

    @Test
    fun customerPagingSourceDefaultsToNameAscendingWithinCompany(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.partyDao().insert(party(id = "cust-zoya", companyId = SEED_ID, name = "Zoya Khan", partyType = "customer"))
        db.partyDao().insert(party(id = "cust-arav", companyId = SEED_ID, name = "arav shah", partyType = "customer"))
        db.partyDao().insert(party(id = "cust-meera", companyId = SEED_ID, name = "Meera Nair", partyType = "customer"))
        db.partyDao().insert(party(id = "cust-other", companyId = OTHER_COMPANY_ID, name = "Aaa Other", partyType = "customer"))
        val repository = repository()

        val rows = loadCustomerPage(repository, SEED_ID, "", CustomerSort.NAME, true)

        assertThat(rows.map { it.summary.name }).containsExactly("arav shah", "Meera Nair", "Zoya Khan").inOrder()
        assertThat(rows.map { it.similar }).containsExactly(false, false, false).inOrder()
    }

    @Test
    fun customerPagingSourceRanksSearchAndFlagsSimilar(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(
            party(id = "cust-jiban", companyId = SEED_ID, name = "Jiban Das", partyType = "customer", phone = "9876500001")
                .copy(address = "12 Market Road", gstin = "27AABCU9603R1ZM"),
        )
        db.partyDao().insert(party(id = "cust-jibon", companyId = SEED_ID, name = "Jibon Paul", partyType = "customer", phone = "9876500002"))
        db.partyDao().insert(party(id = "cust-rohan", companyId = SEED_ID, name = "Rohan Sharma", partyType = "customer", phone = "9876500003"))
        val repository = repository()

        // rankCustomers pin (CustomerSearchTest): "Jibon" prefix-ranks
        // Jibon Paul first and fuzzy-matches Jiban Das as similar;
        // non-matches are excluded and sort is ignored while searching.
        val jibonRows = loadCustomerPage(repository, SEED_ID, "Jibon", CustomerSort.BALANCE, false)
        assertThat(jibonRows.map { it.summary.name }).containsExactly("Jibon Paul", "Jiban Das").inOrder()
        assertThat(jibonRows.map { it.similar }).containsExactly(false, true).inOrder()

        val jibanRows = loadCustomerPage(repository, SEED_ID, "Jiban", CustomerSort.NAME, true)
        assertThat(jibanRows.map { it.summary.name }).containsExactly("Jiban Das", "Jibon Paul").inOrder()
        assertThat(jibanRows.map { it.similar }).containsExactly(false, true).inOrder()

        val none = loadCustomerPage(repository, SEED_ID, "zzzz", CustomerSort.NAME, true)
        assertThat(none).isEmpty()
    }

    @Test
    fun customerPagingSourceBalanceSortOrdersByDebtThenName(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(party(id = "cust-zoya", companyId = SEED_ID, name = "Zoya Khan", partyType = "customer", openingBalancePaise = 500_00L))
        db.partyDao().insert(party(id = "cust-arav", companyId = SEED_ID, name = "Aarav Shah", partyType = "customer", openingBalancePaise = 500_00L))
        db.partyDao().insert(party(id = "cust-meera", companyId = SEED_ID, name = "Meera Nair", partyType = "customer", openingBalancePaise = 900_00L))
        val repository = repository()

        // Direction applies to debt only; the name tie-break stays asc.
        val desc = loadCustomerPage(repository, SEED_ID, "", CustomerSort.BALANCE, false)
        assertThat(desc.map { it.summary.name }).containsExactly("Meera Nair", "Aarav Shah", "Zoya Khan").inOrder()
        assertThat(desc.map { it.summary.totalDebtPaise }).containsExactly(900_00L, 500_00L, 500_00L).inOrder()

        val asc = loadCustomerPage(repository, SEED_ID, "", CustomerSort.BALANCE, true)
        assertThat(asc.map { it.summary.name }).containsExactly("Aarav Shah", "Zoya Khan", "Meera Nair").inOrder()
    }

    @Test
    fun customerPagingSourceIsCompanyScoped(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.partyDao().insert(party(id = "cust-jiban", companyId = SEED_ID, name = "Jiban Das", partyType = "customer"))
        db.partyDao().insert(party(id = "cust-other-jibon", companyId = OTHER_COMPANY_ID, name = "Jibon Other", partyType = "customer"))
        val repository = repository()

        val seedRows = loadCustomerPage(repository, SEED_ID, "Jibon", CustomerSort.NAME, true)
        assertThat(seedRows.map { it.summary.partyId }).containsExactly("cust-jiban").inOrder()

        val otherRows = loadCustomerPage(repository, OTHER_COMPANY_ID, "", CustomerSort.NAME, true)
        assertThat(otherRows.map { it.summary.partyId }).containsExactly("cust-other-jibon").inOrder()
    }

    private suspend fun loadCustomerPage(
        repository: PartyRepository,
        companyId: String,
        query: String,
        sort: CustomerSort,
        ascending: Boolean,
    ): List<CustomerDirectoryRow> {
        val source = repository.customerPagingSource(companyId, query, sort, ascending)
        val result = source.load(
            androidx.paging.PagingSource.LoadParams.Refresh(
                key = null,
                loadSize = 25,
                placeholdersEnabled = false,
            ),
        )
        assertThat(result).isInstanceOf(androidx.paging.PagingSource.LoadResult.Page::class.java)
        @Suppress("UNCHECKED_CAST")
        return (result as androidx.paging.PagingSource.LoadResult.Page<Int, CustomerDirectoryRow>).data
    }

    private fun receiptRepository(): ReceiptRepository = ReceiptRepository(
        transactionRunner = TransactionRunner(dbProvider),
        receiptDao = db.receiptDao(),
        receiptAllocationDao = db.receiptAllocationDao(),
        invoiceDao = db.invoiceDao(),
        invoiceLineDao = db.invoiceLineDao(),
        invoiceSerialDao = db.invoiceSerialDao(),
        partyDao = db.partyDao(),
        outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        clock = clock,
    )

    private fun repository(
        permissionAllows: (Role, Permission) -> Boolean = RolePermissions::allows,
        outboxWriter: OutboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
    ): PartyRepository = PartyRepository(
        transactionRunner = TransactionRunner(dbProvider),
        partyDao = db.partyDao(),
        stockItemDao = db.stockItemDao(),
        invoiceDao = db.invoiceDao(),
        receiptAllocationDao = db.receiptAllocationDao(),
        outboxWriter = outboxWriter,
        clock = clock,
        softDelete = SoftDelete(clock),
        permissionAllows = permissionAllows,
    )

    private fun customerInput(
        name: String,
        phone: String = "",
        email: String = "",
        address: String = "",
        city: String = "",
        state: String = "",
        stateCode: String = "",
        gstin: String = "",
    ): CustomerInput = CustomerInput(
        name = name, phone = phone, email = email, address = address,
        city = city, state = state, stateCode = stateCode, gstin = gstin,
    )

    private fun supplierInput(
        name: String,
        contactName: String = "",
        email: String = "",
        phone: String = "",
        address: String = "",
        city: String = "",
        state: String = "",
        stateCode: String = "",
        gstin: String = "",
        paymentTerms: String = "",
        notes: String = "",
        leadTimeDays: Int? = null,
        minOrderQty: Quantity? = null,
    ): SupplierInput = SupplierInput(
        name = name, contactName = contactName, email = email, phone = phone,
        address = address, city = city, state = state, stateCode = stateCode,
        gstin = gstin, paymentTerms = paymentTerms, notes = notes,
        leadTimeDays = leadTimeDays, minOrderQty = minOrderQty,
    )

    private fun party(
        id: String,
        companyId: String,
        name: String,
        partyType: String,
        parentGroup: String = if (partyType == "supplier") "Sundry Creditors" else "Sundry Debtors",
        balanceType: String = if (partyType == "supplier") "Cr" else "Dr",
        phone: String? = null,
        openingBalancePaise: Long = 0L,
        openingBalanceDate: String? = null,
        openingBalanceNote: String? = null,
        currentBalancePaise: Long = 0L,
        isActive: Boolean = true,
    ): PartyEntity = PartyEntity(
        id = id,
        companyId = companyId,
        name = name,
        nameKey = name.trim().lowercase(),
        partyType = partyType,
        parentGroup = parentGroup,
        balanceType = balanceType,
        phone = phone,
        phoneNormalized = phone?.filter { it in '0'..'9' }?.takeLast(10),
        email = null,
        address = null,
        city = null,
        state = null,
        stateCode = null,
        gstin = null,
        openingBalancePaise = openingBalancePaise,
        openingBalanceDate = openingBalanceDate,
        openingBalanceNote = openingBalanceNote,
        currentBalancePaise = currentBalancePaise,
        contactPerson = null,
        notes = null,
        leadTimeDays = null,
        paymentTerms = null,
        minOrderQtyMilli = null,
        isActive = isActive,
        tallyGuid = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun stockItem(
        id: String,
        categoryId: String,
        supplierId: String?,
        sku: String,
        status: String = "active",
        deletedAt: Long? = null,
    ): StockItemEntity = StockItemEntity(
        id = id, companyId = SEED_ID, sku = sku, barcode = null, barcodeKey = null,
        name = "Widget", brand = null, modelNo = null, categoryId = categoryId,
        sourceName = "Widget", hsnSac = null, gstRateBp = 1800L, unit = "Nos",
        currentStockMilli = 0L, reorderPointMilli = 10000L, costPricePaise = 0L,
        sellingPricePaise = 0L, supplierId = supplierId, status = status, isStockTracked = true,
        attributesJson = "{}", presetKey = null, modelNoNotApplicable = false,
        needsReview = false, tallyGuid = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = deletedAt,
    )

    private fun voucher(
        id: String,
        voucherType: String,
        partyId: String?,
        partyName: String,
        deletedAt: Long? = null,
    ): VoucherEntity = VoucherEntity(
        id = id,
        companyId = SEED_ID,
        voucherNumber = "V/" + id,
        voucherType = voucherType,
        voucherDate = "2026-01-02",
        partyId = partyId,
        partyName = partyName,
        totalAmountPaise = 118_000L,
        narration = "Seeded voucher",
        stateName = null,
        paymentMode = null,
        source = "app",
        tallyGuid = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )

    private fun seedCompany(id: String): CompanyEntity = CompanyEntity(
        id = id,
        name = "Seed Traders",
        gstin = null,
        phone = null,
        email = null,
        addressLine1 = null,
        addressLine2 = null,
        city = null,
        state = null,
        stateCode = null,
        pincode = null,
        invoicePrefix = "SEED",
        bankName = null,
        bankAccountHolder = null,
        bankAccountNumber = null,
        bankBranch = null,
        bankIfsc = null,
        shopType = "grocery",
        onboardingCompletedAt = 555L,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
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
        const val OTHER_COMPANY_ID = "other-company"
    }
}
