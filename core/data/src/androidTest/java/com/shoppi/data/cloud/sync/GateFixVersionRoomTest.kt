package com.shoppi.data.cloud.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Gate-fix regression (PRIMARY + SECONDARY + TERTIARY): a server row_version
 * that advanced beyond 1 at import, then successive offline edits, must push
 * with zero VERSION_MISMATCH conflicts. Uses real Room + the version-aware fake.
 */
@RunWith(AndroidJUnit4::class)
class GateFixVersionRoomTest {
    private lateinit var db: ShoppiDatabase
    private val now = 1_800_000_000_000L
    private val linkId = "cloud-company-1"

    private class RoomReader(private val db: ShoppiDatabase) : MasterEntityReader {
        override suspend fun company(id: String) = db.companyDao().getById(id)
        override suspend fun category(id: String) = db.categoryDao().getById(id)
        override suspend fun party(id: String) = db.partyDao().getById(id)
        override suspend fun stockItem(id: String) = db.stockItemDao().getById(id)
        override suspend fun companyPreset(companyId: String, key: String) =
            db.companyPresetDao().getByKey(companyId, key)
        override suspend fun customPreset(id: String) = db.companyCustomPresetDao().getById(id)
        override suspend fun user(id: String) = db.localUserDao().getById(id)
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ShoppiDatabase::class.java)
            .allowMainThreadQueries().build()
        runBlocking {
            db.syncStateDao().put(SyncStateEntity("cloud_session", "session-json", 1L))
            db.syncStateDao().put(SyncStateEntity("cloud_company_id", linkId, 1L))
            db.syncStateDao().put(SyncStateEntity("cloud_company_status", "active", 1L))
            db.companyDao().insert(company())
            db.categoryDao().insert(category())
        }
    }

    @After
    fun tearDown() { db.close() }

    private fun engine(gateway: FakeSyncGateway) = SyncEngine(
        db.syncOutboxDao(), db.syncStateDao(), gateway, RoomReader(db), { true },
        object : Clock { override fun nowMillis() = now },
        financialReader = ProductionFinancialEntityReader(db) { linkId },
        financialWriter = ProductionFinancialEntityWriter(db) { linkId },
        mergeWriter = ProductionRoomMergeWriter(db) { linkId },
        hasLocalBusinessRows = { false },
        versionWriter = ProductionMasterVersionWriter(db),
    ).also {
        gateway.defaultOutcome = RpcOutcome.Applied(Json.parseToJsonElement("{}") as JsonObject)
    }

    private fun op(
        entityType: String, entityId: String, base: Long? = null, opType: String = "UPSERT",
        payload: String = "{}",
    ) = SyncOutboxEntity(
        opId = UUID.randomUUID().toString(), entityType = entityType, entityId = entityId,
        opType = opType, payloadJson = payload, baseRowVersion = base, createdAt = 1L,
        status = "PENDING", error = null, companyId = linkId,
    )

    private fun company() = CompanyEntity(
        id = linkId, name = "Test Co", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "INV", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = null,
        onboardingCompletedAt = null, cloudCompanyId = "cloud-c1", createdAt = 1L,
        updatedAt = 1L, rowVersion = 3L, deletedAt = null,
    )
    private fun category() = CategoryEntity(
        id = "cat1", companyId = linkId, name = "General", slug = "general",
        createdAt = 1L, updatedAt = 1L, rowVersion = 5L, deletedAt = null,
    )
    private fun item(version: Long = 4L) = StockItemEntity(
        id = "i1", companyId = linkId, sku = "SKU-i1", barcode = null, barcodeKey = null,
        name = "Gate Item", brand = null, modelNo = null, categoryId = "cat1",
        sourceName = "manual", hsnSac = null, gstRateBp = 1800L, unit = "pcs",
        currentStockMilli = 5000L, reorderPointMilli = 1000L, costPricePaise = 10000L,
        sellingPricePaise = 15000L, supplierId = null, status = "active",
        isStockTracked = true, attributesJson = "{}", presetKey = null,
        modelNoNotApplicable = false, needsReview = false, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = version, deletedAt = null,
    )
    private fun party(id: String = "p1", openingPaise: Long = 0L) = PartyEntity(
        id = id, companyId = linkId, name = "Gate Party", nameKey = "gate party",
        partyType = "customer", parentGroup = "", balanceType = "Dr", phone = null,
        phoneNormalized = null, email = null, address = null, city = null, state = null,
        stateCode = null, gstin = null, openingBalancePaise = openingPaise,
        openingBalanceDate = "2026-12-17", openingBalanceNote = null,
        currentBalancePaise = 0L, contactPerson = null, notes = null, leadTimeDays = null,
        paymentTerms = null, minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 4L, deletedAt = null,
    )

    /** PRIMARY + SECONDARY: imported version 4, two edits, then a third edit. */
    @Test
    fun importedVersionAdoptedAndAckResyncsAcrossPasses() = runBlocking {
        db.stockItemDao().insert(item(version = 4L))
        db.syncOutboxDao().insert(op("stock_item", "i1", base = 4L))
        db.syncOutboxDao().insert(op("stock_item", "i1", base = 4L))
        val gw = FakeSyncGateway().apply {
            simulateServerVersions = true
            serverVersions["stock_items:i1"] = 4L
        }

        val first = engine(gw).runPushOnly()

        assertThat(first.acked).isEqualTo(2)
        assertThat(first.conflicts).isEqualTo(0)
        assertThat(db.stockItemDao().getById("i1")!!.rowVersion).isEqualTo(5L)
        assertThat(gw.calls.single().arg("expectedVersion")).isEqualTo("4")

        db.syncOutboxDao().insert(op("stock_item", "i1", base = 5L))
        val second = engine(gw).runPushOnly()

        assertThat(second.acked).isEqualTo(1)
        assertThat(second.conflicts).isEqualTo(0)
        assertThat(db.stockItemDao().getById("i1")!!.rowVersion).isEqualTo(6L)
    }

    /** TERTIARY: opening-debt RPC bumps server version; upsert uses refreshed value. */
    @Test
    fun openingDebtRefreshUsesServerVersionAndDoesNotConflict() = runBlocking {
        db.partyDao().insert(party(openingPaise = 5_000L))
        db.syncOutboxDao().insert(op("party", "p1", base = 4L))
        val gw = FakeSyncGateway().apply {
            simulateServerVersions = true
            // Server tracked version is already 9 after the debt RPC in this
            // fixture; local is still 4, so only the refreshed expected matches.
            serverVersions["parties:p1"] = 9L
            enqueue("setOpeningDebt", RpcOutcome.Applied(Json.parseToJsonElement("""{"success":true}""") as JsonObject))
            rowsFor = { table, _ ->
                if (table == "parties") listOf(
                    JsonObject(mapOf("id" to JsonPrimitive("p1"), "row_version" to JsonPrimitive(9L))),
                ) else emptyList()
            }
        }

        val report = engine(gw).runPushOnly()

        assertThat(report.acked).isEqualTo(1)
        assertThat(report.conflicts).isEqualTo(0)
        assertThat(gw.calls.first { it.method == "setOpeningDebt" }).isNotNull()
        assertThat(gw.calls.first { it.method == "upsertMaster" }.arg("expectedVersion")).isEqualTo("9")
        // Fake simulation bumps 9 -> 10 and the ack resync adopts it.
        assertThat(db.partyDao().getById("p1")!!.rowVersion).isEqualTo(10L)
    }

    /**
     * SECONDARY: a stale imported version on a MASTER-path stock_item upsert
     * acks with no version mismatch and resyncs. Renamed from the misleading
     * `coveredItemCoveredPathDoesNotConflict` — the real covered (FinancialPush)
     * path is exercised by `FinancialPushRoomTest.coveredAdjustmentAndInvoiceOnSameItemPushTogetherOverRealRoom`.
     */
    @Test
    fun staleImportedItemVersionAcksWithoutConflictOnMasterPath() = runBlocking {
        db.stockItemDao().insert(item(version = 4L))
        db.syncOutboxDao().insert(op("stock_item", "i1", base = 4L))
        val gw = FakeSyncGateway().apply {
            simulateServerVersions = true
            serverVersions["stock_items:i1"] = 4L
        }

        val report = engine(gw).runPushOnly()

        assertThat(report.conflicts).isEqualTo(0)
        assertThat(report.acked).isEqualTo(1)
        assertThat(db.stockItemDao().getById("i1")!!.rowVersion).isEqualTo(5L)
    }
}
