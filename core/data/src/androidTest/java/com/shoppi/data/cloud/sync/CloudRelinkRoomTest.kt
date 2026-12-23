package com.shoppi.data.cloud.sync

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.CloudAuthOutcome
import com.shoppi.data.cloud.CloudAuthRepository
import com.shoppi.data.cloud.CloudCompanySnapshot
import com.shoppi.data.cloud.CloudConfig
import com.shoppi.data.cloud.CloudProfile
import com.shoppi.data.cloud.CloudSessionStore
import com.shoppi.data.cloud.GatewayAuthResult
import com.shoppi.data.sync.SyncStateKeys
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * M23 Wave #4: same-company cloud relink over real Room + fake gateway.
 * Signing out clears cloud_company_id/status/session but keeps cloud_last_company_id;
 * a same-company sign-in restores the link keys without touching the cursor or
 * local outbox, and the pending edit then pushes normally.
 */
@RunWith(AndroidJUnit4::class)
class CloudRelinkRoomTest {
    private lateinit var db: ShoppiDatabase
    private val now = 1_800_000_000_000L
    private val link = "cloud-c1"
    private val clock = object : Clock { override fun nowMillis() = now }

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, ShoppiDatabase::class.java)
            .allowMainThreadQueries().build()
        runBlocking {
            db.companyDao().insert(company())
            db.categoryDao().insert(CategoryEntity("cat1", link, "General", "general", 1L, 1L, 1L, null))
            db.stockItemDao().insert(item())
            // Signed-out-but-previously-linked state: session + cloud id/status
            // cleared, last-linked company id retained, cursor intact.
            db.syncStateDao().put(SyncStateEntity(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID, link, 1L))
            db.syncStateDao().put(SyncStateEntity(SyncStateKeys.SYNC_CURSOR_SEQ, "42", 1L))
            db.syncOutboxDao().insert(
                SyncOutboxEntity(
                    opId = UUID.randomUUID().toString(),
                    entityType = "stock_item",
                    entityId = "i1",
                    opType = "UPSERT",
                    payloadJson = "{}",
                    baseRowVersion = null,
                    createdAt = 1L,
                    status = "PENDING",
                    error = null,
                    companyId = link,
                ),
            )
        }
    }

    @After
    fun tearDown() { db.close() }

    private fun company() = CompanyEntity(
        id = link, name = "Test Co", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "INV", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = null,
        onboardingCompletedAt = null, cloudCompanyId = link, createdAt = 1L,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun item() = StockItemEntity(
        id = "i1", companyId = link, sku = "SKU-i1", barcode = null, barcodeKey = null,
        name = "Widget", brand = null, modelNo = null, categoryId = "cat1", sourceName = "manual",
        hsnSac = null, gstRateBp = 1800L, unit = "pcs", currentStockMilli = 5000L,
        reorderPointMilli = 1000L, costPricePaise = 10000L, sellingPricePaise = 15000L,
        supplierId = null, status = "active", isStockTracked = true, attributesJson = "{}",
        presetKey = null, modelNoNotApplicable = false, needsReview = false, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun relinkGateway() = FakeSyncGateway().apply {
        authResult = GatewayAuthResult.Success("auth-1")
        profileResult = CloudProfile(
            authUserId = "auth-1", companyId = link, username = "owner",
            email = "owner@example.invalid", fullName = "Owner", role = "admin",
        )
        companySnapshotResult = CloudCompanySnapshot(
            id = link, name = "Test Co", status = "active",
            onboardingCompletedAtEpochMs = null, shopType = null,
        )
        companyRow = json("""{"id":"$link","company_id":"$link","name":"Test Co","status":"active"}""")
        defaultOutcome = RpcOutcome.Applied(JsonObject(mapOf("row_version" to JsonPrimitive(2))))
    }

    @Test
    fun interruptedRelinkRollsBackHealingAndPublication(): Unit = runBlocking {
        db.openHelper.writableDatabase.execSQL("UPDATE sync_outbox SET company_id = NULL")
        val auth = CloudAuthRepository(
            relinkGateway(), CloudSessionStore(db.syncStateDao(), clock), clock,
            CloudConfig("https://example.invalid", "dummy-key"),
            canRelinkLocalStore = { it == link },
            healNullStampedOutbox = { db.syncOutboxDao().stampNullCompany(it) },
            activeRelinkUser = { true },
            relinkTransaction = { block ->
                db.withTransaction {
                    block()
                    error("interrupted before commit")
                }
            },
        )
        assertThat(auth.signIn("owner@example.invalid", "pw")).isEqualTo(CloudAuthOutcome.NetworkError)
        assertThat(db.syncOutboxDao().pendingForEntity("stock_item", "i1").single().companyId).isNull()
        assertThat(db.syncStateDao().getByKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID)).isNull()
        assertThat(db.syncStateDao().getByKey(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS)).isNull()
    }

    @Test
    fun sameCompanySignInRestoresLinkKeysKeepsCursorAndPendingEditPushes() = runBlocking {
        val gateway = relinkGateway()
        val auth = CloudAuthRepository(
            gateway,
            CloudSessionStore(db.syncStateDao(), clock),
            clock,
            CloudConfig("https://example.invalid", "dummy-key"),
            canRelinkLocalStore = { detected ->
                db.companyDao().getFirstLiveCompany()?.id == detected
            },
            activeRelinkUser = { true },
            relinkTransaction = { block -> db.withTransaction { block() } },
        )

        val outcome = auth.signIn("owner@example.invalid", "pw")

        assertThat(outcome).isInstanceOf(CloudAuthOutcome.SignedIn::class.java)
        assertThat((outcome as CloudAuthOutcome.SignedIn).relinked).isTrue()
        assertThat(db.syncStateDao().getByKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID)?.value)
            .isEqualTo(link)
        assertThat(db.syncStateDao().getByKey(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS)?.value)
            .isEqualTo("active")
        assertThat(db.syncStateDao().getByKey(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID)?.value)
            .isEqualTo(link)
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.value)
            .isEqualTo("42")
        assertThat(db.syncOutboxDao().countPending()).isEqualTo(1)

        val engine = SyncEngine(
            outboxDao = db.syncOutboxDao(), syncStateDao = db.syncStateDao(), gateway = gateway,
            entityReader = ProductionMasterEntityReader(db), hasSession = { true },
            clock = clock,
            financialReader = ProductionFinancialEntityReader(db) { link },
            financialWriter = ProductionFinancialEntityWriter(db) { link },
            mergeWriter = RoomMergeWriter(db, link),
            hasLocalBusinessRows = { false },
        )
        val report = engine.runPushOnly()

        assertThat(report.acked).isEqualTo(1)
        assertThat(gateway.calls.map { it.method }).containsExactly("upsertMaster")
        assertThat(db.syncOutboxDao().countPending()).isEqualTo(0)
    }

    @Test
    fun relinkHealsNullStampedOpsAndPushLandsWhileWrongCompanyStampStaysUntouched() = runBlocking {
        db.openHelper.writableDatabase.execSQL("DELETE FROM sync_outbox")
        val nullOpId = UUID.randomUUID().toString()
        val wrongOpId = UUID.randomUUID().toString()
        db.syncOutboxDao().insert(
            SyncOutboxEntity(
                opId = nullOpId, entityType = "stock_item", entityId = "i1", opType = "UPSERT",
                payloadJson = "{}", baseRowVersion = null, createdAt = 1L, status = "PENDING",
                error = null, companyId = null,
            ),
        )
        db.syncOutboxDao().insert(
            SyncOutboxEntity(
                opId = wrongOpId, entityType = "stock_item", entityId = "i1", opType = "UPSERT",
                payloadJson = "{}", baseRowVersion = null, createdAt = 2L, status = "PENDING",
                error = null, companyId = "other-company",
            ),
        )
        val gateway = relinkGateway()
        val auth = CloudAuthRepository(
            gateway,
            CloudSessionStore(db.syncStateDao(), clock),
            clock,
            CloudConfig("https://example.invalid", "dummy-key"),
            canRelinkLocalStore = { detected ->
                db.companyDao().getFirstLiveCompany()?.id == detected
            },
            healNullStampedOutbox = { companyId ->
                db.syncOutboxDao().stampNullCompany(companyId)
            },
            activeRelinkUser = { true },
            relinkTransaction = { block -> db.withTransaction { block() } },
        )

        val outcome = auth.signIn("owner@example.invalid", "pw")

        assertThat((outcome as CloudAuthOutcome.SignedIn).relinked).isTrue()
        val healed = db.syncOutboxDao().pendingForEntity("stock_item", "i1")
        assertThat(healed.first { it.opId == nullOpId }.companyId).isEqualTo(link)
        assertThat(healed.first { it.opId == wrongOpId }.companyId).isEqualTo("other-company")

        val engine = SyncEngine(
            outboxDao = db.syncOutboxDao(), syncStateDao = db.syncStateDao(), gateway = gateway,
            entityReader = ProductionMasterEntityReader(db), hasSession = { true },
            clock = clock,
            financialReader = ProductionFinancialEntityReader(db) { link },
            financialWriter = ProductionFinancialEntityWriter(db) { link },
            mergeWriter = RoomMergeWriter(db, link),
            hasLocalBusinessRows = { false },
        )
        val report = engine.runPushOnly()

        assertThat(report.acked).isEqualTo(1)
        assertThat(report.deferred).isEqualTo(1)
        val remaining = db.syncOutboxDao().pendingForEntity("stock_item", "i1")
        assertThat(remaining.map { it.opId }).containsExactly(wrongOpId)
        assertThat(remaining.single().companyId).isEqualTo("other-company")
    }
}
