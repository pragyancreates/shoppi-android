package com.shoppi.data.cloud.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** M23 Task 5: real-Room master push with the in-memory [FakeSyncGateway]. */
@RunWith(AndroidJUnit4::class)
class MasterPushRoomTest {

    private lateinit var db: ShoppiDatabase
    private val now = 1_800_000_000_000L
    private val linkId = "cloud-company-1"

    private class RoomReader(private val db: ShoppiDatabase) : MasterEntityReader {
        override suspend fun company(id: String) = db.companyDao().getById(id)
        override suspend fun category(id: String) = db.categoryDao().getById(id)
        override suspend fun party(id: String) = db.partyDao().getById(id)
        override suspend fun stockItem(id: String) = db.stockItemDao().getById(id)
        override suspend fun companyPreset(companyId: String, presetKey: String) =
            db.companyPresetDao().getByKey(companyId, presetKey)
        override suspend fun customPreset(id: String) = db.companyCustomPresetDao().getById(id)
        override suspend fun user(id: String) = db.localUserDao().getById(id)
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ShoppiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        link()
        runBlocking {
            db.companyDao().insert(company())
            db.categoryDao().insert(category())
        }
    }

    @After
    fun tearDown() { db.close() }

    private fun link(status: String = "active") = runBlocking {
        db.syncStateDao().put(SyncStateEntity("cloud_session", "session-json", 1L))
        db.syncStateDao().put(SyncStateEntity("cloud_company_id", linkId, 1L))
        db.syncStateDao().put(SyncStateEntity("cloud_company_status", status, 1L))
    }

    private fun engine(gateway: FakeSyncGateway) = SyncEngine(
        db.syncOutboxDao(), db.syncStateDao(), gateway, RoomReader(db), { true },
        object : Clock { override fun nowMillis() = now },
        financialReader = ProductionFinancialEntityReader(db) { linkId },
        financialWriter = ProductionFinancialEntityWriter(db) { linkId },
        mergeWriter = ProductionRoomMergeWriter(db) { linkId },
        hasLocalBusinessRows = { false },
    ).also { gateway.defaultOutcome = RpcOutcome.Applied(Json.parseToJsonElement("{}") as kotlinx.serialization.json.JsonObject) }

    private fun op(
        entityType: String, entityId: String, base: Long? = null, stamp: String? = linkId,
        opType: String = "UPSERT", payload: String = "{}",
    ) = SyncOutboxEntity(
        opId = UUID.randomUUID().toString(), entityType = entityType, entityId = entityId,
        opType = opType, payloadJson = payload, baseRowVersion = base, createdAt = 1L,
        status = "PENDING", error = null, companyId = stamp,
    )

    private fun company() = CompanyEntity(
        id = linkId, name = "Test Co", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "INV", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = null,
        onboardingCompletedAt = null, cloudCompanyId = "cloud-c1", createdAt = 1L,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun category(id: String = "cat1", name: String = "General") = CategoryEntity(
        id = id, companyId = linkId, name = name, slug = name.lowercase(), createdAt = 1L,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun party(id: String = "p1", deleted: Boolean = false) = PartyEntity(
        id = id, companyId = linkId, name = "Acme", nameKey = "acme", partyType = "customer",
        parentGroup = "", balanceType = "debit", phone = null, phoneNormalized = null, email = null,
        address = null, city = null, state = null, stateCode = null, gstin = null,
        openingBalancePaise = 0L, openingBalanceDate = null, openingBalanceNote = null,
        currentBalancePaise = 0L, contactPerson = null, notes = null, leadTimeDays = null,
        paymentTerms = null, minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = if (deleted) 5L else null,
    )
    private fun item(id: String = "i1", name: String = "Widget") = StockItemEntity(
        id = id, companyId = linkId, sku = "SKU-$id", barcode = null, barcodeKey = null, name = name,
        brand = null, modelNo = null, categoryId = "cat1", sourceName = "manual", hsnSac = null,
        gstRateBp = 1800L, unit = "pcs", currentStockMilli = 5000L, reorderPointMilli = 1000L,
        costPricePaise = 10000L, sellingPricePaise = 15000L, supplierId = null, status = "active",
        isStockTracked = true, attributesJson = "{}", presetKey = null,
        modelNoNotApplicable = false, needsReview = false, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun preset() = CompanyPresetEntity(linkId, "general", "builtin", 1L)
    private fun customPreset() = CompanyCustomPresetEntity(
        id = "cp1", companyId = linkId, key = "custom", label = "Custom", basePresetKey = null,
        fieldsJson = "{}", defaultHsn = null, defaultGstPercent = 18, defaultUnit = "pcs",
        defaultIsStockTracked = true, hasModelNo = false, categoryId = "cat1", isActive = true,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun user(cloudId: String? = "cloud-u1") = LocalUserEntity(
        id = "u1", companyId = linkId, username = "admin", email = "a@b.c", displayName = "Admin",
        role = "admin", passwordHash = "h", passwordSalt = "s", passwordParams = "p",
        isActive = true, failedAttempts = 0, lockedUntil = null, lastLoginAt = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null, cloudUserId = cloudId,
    )

    @Test
    fun ackWithEmptyIdListIsANoOp() = runBlocking {
        db.syncOutboxDao().insert(op("party", "p1"))
        db.syncOutboxDao().ack(emptyList())
        assertThat(db.syncOutboxDao().countPending()).isEqualTo(1)
        assertThat(db.syncOutboxDao().due(now, 10).single().entityId).isEqualTo("p1")
    }

    @Test
    fun allMasterTypesPushEndToEndAndAck() = runBlocking {
        db.localUserDao().insert(user())
        db.partyDao().insert(party())
        db.stockItemDao().insert(item())
        db.companyPresetDao().upsert(preset())
        db.companyCustomPresetDao().insert(customPreset())
        listOf(
            op("company", linkId), op("user", "u1"), op("category", "cat1"),
            op("party", "p1"), op("stock_item", "i1"), op("company_preset", "general"),
            op("company_custom_preset", "cp1"),
        ).forEach { db.syncOutboxDao().insert(it) }
        val gw = FakeSyncGateway()

        val report = engine(gw).runPushOnly()

        assertThat(report.acked).isEqualTo(7)
        assertThat(report.failed).isEqualTo(0)
        assertThat(report.conflicts).isEqualTo(0)
        assertThat(db.syncOutboxDao().countPending()).isEqualTo(0)
        assertThat(gw.calls.map { it.arg("table") })
            .containsExactly("companies", "user_profiles", "categories", "parties",
                "stock_items", "company_presets", "company_custom_presets")
        assertThat(gw.calls.all { it.method == "upsertMaster" }).isTrue()
    }

    @Test
    fun threeEditsCoalesceToOneUpsertWithLatestStateAndOldestBase() = runBlocking {
        db.stockItemDao().insert(item(name = "Final Name"))
        listOf(1L, 2L, 3L).forEach { base -> db.syncOutboxDao().insert(op("stock_item", "i1", base = base)) }
        val gw = FakeSyncGateway()

        val report = engine(gw).runPushOnly()

        assertThat(report.acked).isEqualTo(3)
        assertThat(gw.calls).hasSize(1)
        assertThat(gw.calls.single().arg("expectedVersion")).isEqualTo("1")
        assertThat(gw.calls.single().arg("row")).contains("Final Name")
        assertThat(db.syncOutboxDao().due(now, 10)).isEmpty()
    }

    @Test
    fun partyDeleteTombstoneCallsDeleteMasterRowAndAcks() = runBlocking {
        db.partyDao().insert(party(id = "p-deleted", deleted = true))
        db.syncOutboxDao().insert(op("party", "p-deleted", base = 7L, opType = "DELETE"))
        val gw = FakeSyncGateway()

        val report = engine(gw).runPushOnly()

        assertThat(report.acked).isEqualTo(1)
        assertThat(gw.calls.single().method).isEqualTo("deleteMasterRow")
        assertThat(gw.calls.single().arg("table")).isEqualTo("parties")
        assertThat(gw.calls.single().arg("id")).isEqualTo("p-deleted")
        assertThat(gw.calls.single().arg("expectedVersion")).isEqualTo("7")
        assertThat(db.syncOutboxDao().due(now, 10)).isEmpty()
    }

    @Test
    fun dueOrderAcrossGroupsIsPreservedInGatewayCallLog() = runBlocking {
        db.partyDao().insert(party())
        db.stockItemDao().insert(item())
        db.syncOutboxDao().insert(op("category", "cat1"))
        db.syncOutboxDao().insert(op("party", "p1"))
        db.syncOutboxDao().insert(op("stock_item", "i1"))
        val gw = FakeSyncGateway()

        assertThat(engine(gw).runPushOnly().acked).isEqualTo(3)
        assertThat(gw.calls.map { it.arg("table") })
            .containsExactly("categories", "parties", "stock_items").inOrder()
    }

    @Test
    fun absentImportedUserDeleteUsesPayloadCloudId() = runBlocking {
        db.localUserDao().insert(user().copy(deletedAt = 5L))
        db.syncOutboxDao().insert(op("user", "u1", base = 4L, opType = "DELETE",
            payload = """{"cloudUserId":"cloud-u1"}"""))
        val gw = FakeSyncGateway()

        val report = engine(gw).runPushOnly()

        assertThat(report.acked).isEqualTo(1)
        assertThat(gw.calls.single().method).isEqualTo("deleteMasterRow")
        assertThat(gw.calls.single().arg("table")).isEqualTo("user_profiles")
        assertThat(gw.calls.single().arg("id")).isEqualTo("cloud-u1")
        assertThat(gw.calls.single().arg("expectedVersion")).isEqualTo("4")
        assertThat(db.syncOutboxDao().due(now, 10)).isEmpty()
    }
    @Test
    fun wrongLinkStampStaysInertEvenWithRealRoom() = runBlocking {
        db.syncOutboxDao().insert(op("category", "cat1", stamp = "other-company"))
        val gw = FakeSyncGateway()

        val report = engine(gw).runPushOnly()

        assertThat(report.deferred).isEqualTo(1)
        assertThat(gw.calls).isEmpty()
        assertThat(db.syncOutboxDao().due(now, 10).single().status).isEqualTo("PENDING")
    }
}