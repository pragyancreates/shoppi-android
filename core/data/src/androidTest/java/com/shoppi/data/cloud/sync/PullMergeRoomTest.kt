package com.shoppi.data.cloud.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.SyncChange
import com.shoppi.data.sync.SyncStateKeys
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.InvoiceSerialEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.SyncStateEntity
import com.shoppi.database.entity.VoucherEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** M23 Task 7: delta pull with real Room + [FakeSyncGateway] (fake only). */
@RunWith(AndroidJUnit4::class)
class PullMergeRoomTest {
    private lateinit var db: ShoppiDatabase
    private val now = 1_800_000_000_000L
    private val link = "c1"

    private class RoomReader(private val db: ShoppiDatabase) : MasterEntityReader {
        override suspend fun company(id: String) = db.companyDao().getById(id)
        override suspend fun category(id: String) = db.categoryDao().getById(id)
        override suspend fun party(id: String) = db.partyDao().getById(id)
        override suspend fun stockItem(id: String) = db.stockItemDao().getById(id)
        override suspend fun companyPreset(c: String, key: String) = db.companyPresetDao().getByKey(c, key)
        override suspend fun customPreset(id: String) = db.companyCustomPresetDao().getById(id)
        override suspend fun user(id: String) = db.localUserDao().getById(id)
    }

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, ShoppiDatabase::class.java).allowMainThreadQueries().build()
        runBlocking {
            db.syncStateDao().put(SyncStateEntity("cloud_session", "s", 1L))
            db.syncStateDao().put(SyncStateEntity("cloud_company_id", link, 1L))
            db.syncStateDao().put(SyncStateEntity("cloud_company_status", "active", 1L))
            db.companyDao().insert(company())
        }
    }

    @After fun tearDown() { db.close() }

    private fun engine(gw: FakeSyncGateway) = SyncEngine(
        db.syncOutboxDao(), db.syncStateDao(), gw, RoomReader(db), { true },
        object : Clock { override fun nowMillis() = now },
        mergeWriter = RoomMergeWriter(db, link),
        financialReader = ProductionFinancialEntityReader(db) { link },
        financialWriter = ProductionFinancialEntityWriter(db) { link },
        hasLocalBusinessRows = { false },
    )

    private fun partyJson(id: String, version: Long, name: String = "Acme") = json(
        """{"id":"$id","company_id":"$link","name":"$name","party_type":"customer","balance_type":"Dr","opening_balance":"12.50","tally_guid":"G-1","row_version":$version}"""
    )

    private fun user(id: String = "u1", role: String = "admin", cloudId: String? = "cloud-u1") = LocalUserEntity(
        id = id, companyId = link, username = "admin", email = "a@b.c", displayName = "Admin",
        role = role, passwordHash = "h", passwordSalt = "s", passwordParams = "p", isActive = true,
        failedAttempts = 7, lockedUntil = 999L, lastLoginAt = 888L, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null, cloudUserId = cloudId,
    )

    private fun op(entityType: String, entityId: String, stamp: String? = "other") = SyncOutboxEntity(
        opId = UUID.randomUUID().toString(), entityType = entityType, entityId = entityId,
        opType = "UPSERT", payloadJson = "{}", baseRowVersion = null, createdAt = 1L,
        status = "PENDING", error = null, companyId = stamp,
    )

    private fun company() = CompanyEntity(
        id = link, name = "Test Co", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "INV", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = null,
        onboardingCompletedAt = null, cloudCompanyId = link, createdAt = 1L,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    @Test fun deltaInsertAppliesMapperDerivationsAndRowVersion() = runBlocking {
        val gw = FakeSyncGateway()
        gw.changeLog = listOf(SyncChange(5L, "parties", "p1", "INSERT"))
        gw.rowsFor = { table, _ -> if (table == "parties") listOf(partyJson("p1", 5L)) else emptyList() }

        val result = engine(gw).runSyncPass(SyncTrigger.PERIODIC)

        assertThat(result.pullApplied).isEqualTo(1)
        val p = db.partyDao().getById("p1")!!
        assertThat(p.name).isEqualTo("Acme")
        assertThat(p.openingBalancePaise).isEqualTo(1_250L) // Money.fromRupees derivation
        assertThat(p.rowVersion).isEqualTo(5L) // server row_version aligned
        assertThat(p.tallyGuid).isEqualTo("G-1") // mapper-derived key preserved
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.value).isEqualTo("5")
    }

    @Test fun deltaUpdatePreservesUserLockoutAndChangesRole() = runBlocking {
        db.localUserDao().insert(user())
        val gw = FakeSyncGateway()
        gw.changeLog = listOf(SyncChange(5L, "user_profiles", "cloud-u1", "UPDATE"))
        gw.rowsFor = { table, _ ->
            if (table == "user_profiles") listOf(json(
                """{"id":"cloud-u1","company_id":"$link","username":"admin","role":"manager","row_version":3}"""
            )) else emptyList()
        }

        engine(gw).runSyncPass(SyncTrigger.PERIODIC)

        val u = db.localUserDao().getById("u1")!!
        assertThat(u.role).isEqualTo("manager")
        assertThat(u.rowVersion).isEqualTo(3L)
        assertThat(u.failedAttempts).isEqualTo(7) // local-only lockout preserved
        assertThat(u.lockedUntil).isEqualTo(999L)
        assertThat(u.lastLoginAt).isEqualTo(888L)
        assertThat(u.passwordHash).isEqualTo("h")
        assertThat(u.cloudUserId).isEqualTo("cloud-u1")
        assertThat(db.localUserDao().findByCloudUserId("cloud-u1")?.id).isEqualTo("u1")
    }

    @Test fun tombstoneDeleteCascadesInvoiceChildrenWithoutRowFetch() = runBlocking {
        db.invoiceDao().insert(InvoiceEntity(
            id = "inv1", companyId = link, invoiceNo = "INV/1", invoiceDate = "2026-01-01",
            buyerName = "Acme", buyerNameKey = "acme", buyerContact = null, buyerAddress = null,
            buyerGstin = null, buyerState = null, buyerStateCode = null, placeOfSupply = null,
            placeOfSupplyCode = null, paymentTerms = "Cash", taxableSubtotalPaise = 0L,
            cgstTotalPaise = 0L, sgstTotalPaise = 0L, igstTotalPaise = 0L, grandTotalPaise = 100L,
            roundOffPaise = 0L, amountPaidPaise = 0L, partyId = null, sellerName = "S",
            sellerGstin = null, sellerAddressLine1 = null, sellerAddressLine2 = null, sellerCity = null,
            sellerState = null, sellerStateCode = null, sellerPincode = null, sellerPhone = null,
            sellerEmail = null, sellerBankName = null, sellerBankAccountHolder = null,
            sellerBankAccountNumber = null, sellerBankBranch = null, sellerBankIfsc = null,
            voucherId = null, idempotencyKey = "inv1", payloadFingerprint = "", source = "app",
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        ))
        db.invoiceLineDao().insertAll(listOf(InvoiceLineEntity(
            id = "line1", companyId = link, invoiceId = "inv1", itemId = null, position = 1,
            description = "x", modelNo = null, hsnSac = null, quantityMilli = 1L, unit = "Nos", rateInclusivePaise = 100L,
            gstRatePercent = 0, discountBps = 0, taxableAmountPaise = 100L, cgstAmountPaise = 0L,
            sgstAmountPaise = 0L, igstAmountPaise = 0L, lineTotalPaise = 100L, serialNo = "",
            isStockTracked = false, serviceNote = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )))
        db.invoiceSerialDao().insertAll(listOf(InvoiceSerialEntity(
            id = "ser1", companyId = link, invoiceId = "inv1", invoiceLineId = "line1",
            serialNumber = "S1", serialNormalized = "S1", createdAt = 1L, updatedAt = 1L,
            rowVersion = 1L, deletedAt = null,
        )))
        db.voucherDao().insert(VoucherEntity(
            id = "v1", companyId = link, voucherNumber = "INV/1", voucherType = "Sales",
            voucherDate = "2026-01-01", partyId = null, partyName = "Acme", totalAmountPaise = 100L,
            narration = "", stateName = null, paymentMode = null, source = "app", tallyGuid = null,
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        ))
        val gw = FakeSyncGateway()
        gw.changeLog = listOf(
            SyncChange(5L, "invoices", "inv1", "DELETE"),
            SyncChange(6L, "vouchers", "v1", "DELETE"),
        )
        var fetches = 0
        gw.rowsFor = { _, _ -> fetches++; emptyList() }

        val revisions = com.shoppi.data.invoiceCheck(db, link)
        engine(gw).runSyncPass(SyncTrigger.PERIODIC)
        revisions(true)

        assertThat(db.invoiceDao().getById(link, "inv1")).isNull()
        assertThat(db.invoiceLineDao().listForInvoice(link, "inv1")).isEmpty()
        assertThat(db.invoiceSerialDao().listForInvoice(link, "inv1")).isEmpty()
        assertThat(db.voucherDao().getById(link, "v1")).isNull()
        assertThat(fetches).isEqualTo(0) // tombstones never fetch rows
    }

    @Test fun deferredSeqBlocksCursorThenAppliesAfterAckAndReplayIsIdempotent() = runBlocking {
        db.syncOutboxDao().insert(op("party", "p2"))
        val gw = FakeSyncGateway()
        gw.changeLog = listOf(
            SyncChange(1L, "parties", "p1", "INSERT"),
            SyncChange(2L, "parties", "p2", "INSERT"),
            SyncChange(3L, "parties", "p3", "INSERT"),
        )
        gw.rowsFor = { table, ids ->
            if (table == "parties") ids.map { partyJson(it, 1L, "Party-$it") } else emptyList()
        }

        engine(gw).runSyncPass(SyncTrigger.PERIODIC)

        assertThat(db.partyDao().getById("p1")).isNotNull()
        assertThat(db.partyDao().getById("p2")).isNull() // deferred (non-terminal op)
        assertThat(db.partyDao().getById("p3")).isNotNull()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.value).isEqualTo("1")

        db.syncOutboxDao().ack(db.syncOutboxDao().due(now, 10).map { it.opId })
        // Log is non-empty in this fake, so advertise its true min seq; otherwise
        // a null min seq with cursor>0 correctly triggers snapshot repair instead.
        gw.minSeq = 1L
        engine(gw).runSyncPass(SyncTrigger.PERIODIC)

        assertThat(db.partyDao().getById("p2")).isNotNull()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.value).isEqualTo("3")
        // The overlap includes p3 again; its prior application survives replay.
        assertThat(db.partyDao().getById("p3")?.name).isEqualTo("Party-p3")
        assertThat(db.partyDao().countLiveByCompany(link)).isEqualTo(3)
    }
    @Test fun batchFetchOncePerTableOutsideTransaction() = runBlocking {
        val gw = FakeSyncGateway()
        gw.changeLog = listOf(
            SyncChange(1L, "parties", "p1", "INSERT"),
            SyncChange(2L, "parties", "p2", "INSERT"),
            SyncChange(3L, "categories", "cat1", "INSERT"),
        )
        gw.rowsFor = { table, ids -> when (table) {
            "parties" -> ids.map { partyJson(it, 1L, "Party-$it") }
            "categories" -> listOf(json("""{"id":"cat1","company_id":"$link","name":"General"}"""))
            else -> emptyList()
        } }

        engine(gw).runSyncPass(SyncTrigger.PERIODIC)

        assertThat(db.partyDao().countLiveByCompany(link)).isEqualTo(2)
        assertThat(db.categoryDao().getById("cat1")).isNotNull()
        // F2: one batched fetch per table, never one fetch per entity, and no
        // fetch inside the write transaction (writer records tx markers).
        assertThat(gw.calls.filter { it.method == "fetchRowsByIds" }.map { it.arg("table") })
            .containsExactly("parties", "categories").inOrder()
    }

    @Test fun malformedRowAbortsDeltaBeforeAdvancingCursor() = runBlocking {
        val gw = FakeSyncGateway()
        gw.changeLog = listOf(SyncChange(5L, "parties", "p1", "INSERT"))
        // A JSON array cannot decode into a CloudPartyDto -> decode failure (F3).
        gw.rowsFor = { _, _ -> listOf(json("""{"id":{"bad":1},"party_type":"customer"}""")) }

        val result = engine(gw).runSyncPass(SyncTrigger.PERIODIC)

        assertThat(db.partyDao().getById("p1")).isNull()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)).isNull()
        assertThat(result.pullApplied).isEqualTo(0)
        // F5: a contained pull failure stamps PULL_FAILED, never OK.
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_LAST_RESULT)?.value).isEqualTo("PULL_FAILED")
    }

    @Test fun deltaUserInsertCreatesLocalUserWithGeneratedLocalId() = runBlocking {
        val gw = FakeSyncGateway()
        gw.changeLog = listOf(SyncChange(5L, "user_profiles", "cloud-new", "INSERT"))
        gw.rowsFor = { table, _ ->
            if (table == "user_profiles") listOf(json(
                """{"id":"cloud-new","company_id":"$link","username":"newuser","role":"inventor","row_version":2}"""
            )) else emptyList()
        }

        engine(gw).runSyncPass(SyncTrigger.PERIODIC)

        val created = db.localUserDao().findByCloudUserId("cloud-new")!!
        assertThat(created.id).isNotEqualTo("cloud-new") // generated LOCAL id
        assertThat(created.username).isEqualTo("newuser")
        assertThat(created.role).isEqualTo("inventor")
        assertThat(created.failedAttempts).isEqualTo(0)
        assertThat(created.cloudUserId).isEqualTo("cloud-new")
    }


    private fun party1() = com.shoppi.database.entity.PartyEntity(
        id = "p1", companyId = link, name = "Acme", nameKey = "acme", partyType = "customer",
        parentGroup = "", balanceType = "Dr", phone = null, phoneNormalized = null, email = null,
        address = null, city = null, state = null, stateCode = null, gstin = null,
        openingBalancePaise = 0L, openingBalanceDate = null, openingBalanceNote = null,
        currentBalancePaise = 0L, contactPerson = null, notes = null, leadTimeDays = null,
        paymentTerms = null, minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    @Test fun voucherTombstoneRemovesDerivedReceiptAndAllocations() = runBlocking {
        db.partyDao().insert(party1())
        db.voucherDao().insert(VoucherEntity(
            id = "v1", companyId = link, voucherNumber = "RCPT/1", voucherType = "Receipt",
            voucherDate = "2026-01-01", partyId = null, partyName = "Acme", totalAmountPaise = 100L,
            narration = "", stateName = null, paymentMode = "Cash", source = "app", tallyGuid = null,
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        ))
        db.receiptDao().insert(ReceiptEntity(
            id = "v1", companyId = link, receiptNo = "RCPT/1", receiptDate = "2026-01-01",
            partyId = "p1", partyName = "Acme", partyPhone = null, amountPaise = 100L,
            paymentMode = "Cash", note = null, idempotencyKey = "v1", createdAt = 1L,
            updatedAt = 1L, rowVersion = 1L, deletedAt = null, voucherId = "v1",
        ))
        db.receiptAllocationDao().insertAll(listOf(ReceiptAllocationEntity(
            id = "a1", companyId = link, receiptId = "v1", invoiceId = null,
            allocationType = "opening", invoiceNo = null, amountPaise = 100L,
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )))
        val gw = FakeSyncGateway()
        gw.changeLog = listOf(SyncChange(5L, "vouchers", "v1", "DELETE"))

        engine(gw).runSyncPass(SyncTrigger.PERIODIC)

        // Receipts are synthesized from app vouchers; a voucher tombstone must
        // remove the derived receipt locally (allocations cascade via FK).
        assertThat(db.voucherDao().getById(link, "v1")).isNull()
        assertThat(db.receiptDao().getById(link, "v1")).isNull()
        assertThat(db.receiptAllocationDao().listForReceipt(link, "v1")).isEmpty()
    }

    @Test
    fun deltaWebCreatedAppReceiptSynthesizesLocalReceiptAndAllocationWithCursorAdvance() = runBlocking {
        val gw = FakeSyncGateway()
        gw.changeLog = listOf(
            SyncChange(4L, "parties", "p1", "INSERT"),
            SyncChange(5L, "vouchers", "v1", "INSERT"),
            SyncChange(6L, "receipt_allocations", "a1", "INSERT"),
        )
        gw.rowsFor = { table, _ ->
            when (table) {
                "parties" -> listOf(json(
                    """{"id":"p1","company_id":"$link","name":"Acme","party_type":"customer","phone":"999","row_version":1}""",
                ))
                "vouchers" -> listOf(json(
                    """{"id":"v1","company_id":"$link","voucher_number":"RCPT/W1","voucher_type":"Receipt","voucher_date":"2026-01-02","party_id":"p1","party_name":"Acme","total_amount":"50.00","idempotency_key":"idem-w1","raw_payload":{"source":"app","payment_mode":"UPI","note":"thanks"},"created_at":"2026-01-02T00:00:00Z","updated_at":"2026-01-02T00:00:00Z","source":"app"}""",
                ))
                "receipt_allocations" -> listOf(json(
                    """{"id":"a1","company_id":"$link","receipt_voucher_id":"v1","invoice_id":null,"allocation_type":"opening","amount":"50.00","created_at":"2026-01-02T00:00:00Z","updated_at":"2026-01-02T00:00:00Z"}""",
                ))
                else -> emptyList()
            }
        }

        val result = engine(gw).runSyncPass(SyncTrigger.PERIODIC)

        assertThat(result.pullApplied).isEqualTo(3)
        val receipt = db.receiptDao().getById(link, "v1")!!
        assertThat(receipt.receiptNo).isEqualTo("RCPT/W1")
        assertThat(receipt.partyId).isEqualTo("p1")
        assertThat(receipt.partyName).isEqualTo("Acme")
        assertThat(receipt.partyPhone).isEqualTo("999")
        assertThat(receipt.amountPaise).isEqualTo(5_000L)
        assertThat(receipt.paymentMode).isEqualTo("UPI")
        assertThat(receipt.note).isEqualTo("thanks")
        assertThat(receipt.voucherId).isEqualTo("v1")
        assertThat(receipt.idempotencyKey).isEqualTo("idem-w1")
        assertThat(db.voucherDao().getById(link, "v1")!!.paymentMode).isEqualTo("UPI")
        val allocation = db.receiptAllocationDao().listForReceipt(link, "v1").single()
        assertThat(allocation.id).isEqualTo("a1")
        assertThat(allocation.receiptId).isEqualTo("v1")
        assertThat(allocation.allocationType).isEqualTo("opening")
        assertThat(allocation.amountPaise).isEqualTo(5_000L)
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.value).isEqualTo("6")
    }

    @Test
    fun deltaWebSourceReceiptVoucherDoesNotSynthesizeLocalReceiptOrPaymentMode() = runBlocking {
        val gw = FakeSyncGateway()
        gw.changeLog = listOf(
            SyncChange(4L, "parties", "p1", "INSERT"),
            SyncChange(5L, "vouchers", "v2", "INSERT"),
        )
        gw.rowsFor = { table, _ ->
            when (table) {
                "parties" -> listOf(json(
                    """{"id":"p1","company_id":"$link","name":"Acme","party_type":"customer","row_version":1}""",
                ))
                "vouchers" -> listOf(json(
                    """{"id":"v2","company_id":"$link","voucher_number":"RCPT/2","voucher_type":"Receipt","voucher_date":"2026-01-02","party_id":"p1","party_name":"Acme","total_amount":"50.00","raw_payload":{"source":"web","payment_mode":"UPI"},"source":"web"}""",
                ))
                else -> emptyList()
            }
        }

        engine(gw).runSyncPass(SyncTrigger.PERIODIC)

        assertThat(db.voucherDao().getById(link, "v2")).isNotNull()
        assertThat(db.voucherDao().getById(link, "v2")!!.paymentMode).isNull()
        assertThat(db.receiptDao().getById(link, "v2")).isNull()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.value).isEqualTo("5")
    }

    @Test
    fun deltaDanglingCategoryCustomPresetIsSkippedCountedAndCursorAdvances() = runBlocking {
        val gw = FakeSyncGateway()
        gw.changeLog = listOf(SyncChange(5L, "company_custom_presets", "cp1", "INSERT"))
        gw.rowsFor = { table, _ ->
            if (table == "company_custom_presets") listOf(json(
                """{"id":"cp1","company_id":"$link","key":"k","label":"L","category_id":null}""",
            )) else emptyList()
        }

        val result = ChangeLogPull.pullDelta(
            gw, db.syncOutboxDao(), RoomMergeWriter(db, link), db.syncStateDao(), link, 0L, now,
        )

        assertThat(result.failed).isFalse()
        assertThat(result.skipped).isEqualTo(1)
        assertThat(result.applied).isEqualTo(0)
        assertThat(db.companyCustomPresetDao().getById("cp1")).isNull()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.value).isEqualTo("5")
    }

    @Test
    fun deltaCompaniesRowRefreshesSuspendedLinkStatusAndPausesNextPush() = runBlocking {
        val gw = FakeSyncGateway()
        gw.changeLog = listOf(SyncChange(5L, "companies", link, "UPDATE"))
        gw.rowsFor = { table, _ ->
            if (table == "companies") listOf(json(
                """{"id":"$link","name":"Test Co","invoice_prefix":"INV","status":"suspended","row_version":2}""",
            )) else emptyList()
        }

        engine(gw).runSyncPass(SyncTrigger.PERIODIC)

        assertThat(db.syncStateDao().getByKey("cloud_company_status")?.value).isEqualTo("suspended")
        gw.calls.clear()
        val push = engine(gw).runPushOnly()
        assertThat(push.pausedSuspended).isTrue()
        assertThat(gw.calls).isEmpty()
    }
}
