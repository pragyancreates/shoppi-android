package com.shoppi.data.voucher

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
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.database.security.DatabaseKeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * M15 Task 5: the one-time startup backfill (spec Dv2) creates Sales/Receipt
 * vouchers with deterministic ids, sets invoice/receipt backlinks and writes
 * refreshed source snapshots plus voucher UPSERTs to the outbox — all in one
 * transaction, adoption-aware and idempotent. Expected voucher ids are
 * computed independently here (never via the production helpers), and outbox
 * assertions are order-free (R2): presence and payload contents only.
 */
@RunWith(AndroidJUnit4::class)
class VoucherBackfillTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_voucher_backfill_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_voucher_backfill_test_" + suffix + ".db"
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
        if (::db.isInitialized) db.close()
        try { runBlocking { keyManager.clearForTests() } } catch (_: Exception) {}
        if (::dataStoreScope.isInitialized) {
            dataStoreScope.cancel()
            runBlocking { dataStoreScope.coroutineContext[Job]?.join() }
        }
        context.deleteDatabase(databaseName)
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath).delete(); File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete(); File(dbPath + "-shm").delete()
        if (::dataStoreFile.isInitialized) dataStoreFile.delete()
    }

    @Test
    fun backfillsInvoiceAndReceiptVouchersBacklinksAndOutboxSnapshots(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        // Blank (whitespace) party state: the receipt voucher state must be
        // NULL, never web's hardcoded 'Assam' (M13 Dv10).
        db.partyDao().insert(customer(name = "Jiban Das", state = "   "))
        db.invoiceDao().insert(directInvoice())
        db.invoiceLineDao().insertAll(listOf(directLine()))
        db.receiptDao().insert(directReceipt())
        db.receiptAllocationDao().insertAll(listOf(directAllocation()))

        val revisions = com.shoppi.data.invoiceCheck(db, SEED_ID)
        backfill().ensureBackfilled()
        revisions(true)

        val salesVoucherId = UUID.nameUUIDFromBytes(
            "shoppi:voucher:sales:inv-1".toByteArray(Charsets.UTF_8),
        ).toString()
        val receiptVoucherId = UUID.nameUUIDFromBytes(
            "shoppi:voucher:receipt:rcpt-1".toByteArray(Charsets.UTF_8),
        ).toString()

        // ---- voucher rows, exact ----
        assertThat(countRows("vouchers")).isEqualTo(2)

        val sales = db.voucherDao().getById(SEED_ID, salesVoucherId)
        assertThat(sales).isNotNull()
        assertThat(sales!!.companyId).isEqualTo(SEED_ID)
        assertThat(sales.voucherNumber).isEqualTo("INV/20260115/001")
        assertThat(sales.voucherType).isEqualTo("Sales")
        assertThat(sales.voucherDate).isEqualTo("2026-01-15")
        assertThat(sales.partyId).isEqualTo("cust-1")
        assertThat(sales.partyName).isEqualTo("Jiban Das")
        assertThat(sales.totalAmountPaise).isEqualTo(118_000L)
        assertThat(sales.narration).isEqualTo("Tax Invoice INV/20260115/001 to Jiban Das")
        assertThat(sales.stateName).isNull()
        assertThat(sales.paymentMode).isNull()
        assertThat(sales.source).isEqualTo("app")
        assertThat(sales.tallyGuid).isNull()
        assertThat(sales.createdAt).isEqualTo(NOW)
        assertThat(sales.updatedAt).isEqualTo(NOW)
        assertThat(sales.rowVersion).isEqualTo(1L)
        assertThat(sales.deletedAt).isNull()

        val receiptVoucher = db.voucherDao().getById(SEED_ID, receiptVoucherId)
        assertThat(receiptVoucher).isNotNull()
        assertThat(receiptVoucher!!.companyId).isEqualTo(SEED_ID)
        assertThat(receiptVoucher.voucherNumber).isEqualTo("RCPT/20260115/001")
        assertThat(receiptVoucher.voucherType).isEqualTo("Receipt")
        assertThat(receiptVoucher.voucherDate).isEqualTo("2026-01-15")
        assertThat(receiptVoucher.partyId).isEqualTo("cust-1")
        assertThat(receiptVoucher.partyName).isEqualTo("Jiban Das")
        assertThat(receiptVoucher.totalAmountPaise).isEqualTo(50_000L)
        // Note null -> default narration (spec Dv2 coalesce).
        assertThat(receiptVoucher.narration).isEqualTo("Receipt against outstanding dues")
        assertThat(receiptVoucher.stateName).isNull()
        assertThat(receiptVoucher.stateName).isNotEqualTo("Assam")
        assertThat(receiptVoucher.paymentMode).isEqualTo("UPI")
        assertThat(receiptVoucher.source).isEqualTo("app")
        assertThat(receiptVoucher.tallyGuid).isNull()
        assertThat(receiptVoucher.createdAt).isEqualTo(NOW)
        assertThat(receiptVoucher.updatedAt).isEqualTo(NOW)
        assertThat(receiptVoucher.rowVersion).isEqualTo(1L)
        assertThat(receiptVoucher.deletedAt).isNull()

        // ---- backlinks + source bumps (pre-bump versions were 3 and 4) ----
        val storedInvoice = db.invoiceDao().getById(SEED_ID, "inv-1")!!
        assertThat(storedInvoice.voucherId).isEqualTo(salesVoucherId)
        assertThat(storedInvoice.rowVersion).isEqualTo(INVOICE_SEED_VERSION + 1)
        assertThat(storedInvoice.updatedAt).isEqualTo(NOW)
        assertThat(storedInvoice.createdAt).isEqualTo(1L)

        val storedReceipt = db.receiptDao().getById(SEED_ID, "rcpt-1")!!
        assertThat(storedReceipt.voucherId).isEqualTo(receiptVoucherId)
        assertThat(storedReceipt.rowVersion).isEqualTo(RECEIPT_SEED_VERSION + 1)
        assertThat(storedReceipt.updatedAt).isEqualTo(NOW)
        assertThat(storedReceipt.createdAt).isEqualTo(1L)

        // ---- outbox: exactly one voucher UPSERT + one refreshed source
        // UPSERT per source row, order-free (R2) ----
        val pending = db.syncOutboxDao().pending(limit = 50)
        assertThat(pending).hasSize(4)

        val salesVoucherRow = pending.single {
            it.entityType == "voucher" && it.entityId == salesVoucherId
        }
        assertThat(salesVoucherRow.opType).isEqualTo("UPSERT")
        // New row_version=1 insert: create-path base is null.
        assertThat(salesVoucherRow.baseRowVersion).isNull()
        val salesPayload = JSONObject(salesVoucherRow.payloadJson)
        assertThat(salesPayload.length()).isEqualTo(17)
        assertThat(salesPayload.getString("id")).isEqualTo(salesVoucherId)
        assertThat(salesPayload.getString("company_id")).isEqualTo(SEED_ID)
        assertThat(salesPayload.getString("voucher_number")).isEqualTo("INV/20260115/001")
        assertThat(salesPayload.getString("voucher_type")).isEqualTo("Sales")
        assertThat(salesPayload.getString("voucher_date")).isEqualTo("2026-01-15")
        assertThat(salesPayload.getString("party_id")).isEqualTo("cust-1")
        assertThat(salesPayload.getString("party_name")).isEqualTo("Jiban Das")
        assertThat(salesPayload.getLong("total_amount_paise")).isEqualTo(118_000L)
        assertThat(salesPayload.getString("narration"))
            .isEqualTo("Tax Invoice INV/20260115/001 to Jiban Das")
        assertThat(salesPayload.isNull("state_name")).isTrue()
        assertThat(salesPayload.isNull("payment_mode")).isTrue()
        assertThat(salesPayload.getString("source")).isEqualTo("app")
        assertThat(salesPayload.isNull("tally_guid")).isTrue()
        assertThat(salesPayload.getLong("created_at")).isEqualTo(NOW)
        assertThat(salesPayload.getLong("updated_at")).isEqualTo(NOW)
        assertThat(salesPayload.getLong("row_version")).isEqualTo(1L)
        assertThat(salesPayload.isNull("deleted_at")).isTrue()

        val invoiceRow = pending.single {
            it.entityType == "invoice" && it.entityId == "inv-1"
        }
        assertThat(invoiceRow.opType).isEqualTo("UPSERT")
        assertThat(invoiceRow.baseRowVersion).isEqualTo(INVOICE_SEED_VERSION)
        val invoicePayload = JSONObject(invoiceRow.payloadJson)
        assertThat(invoicePayload.getString("voucher_id")).isEqualTo(salesVoucherId)
        assertThat(invoicePayload.getString("invoice_no")).isEqualTo("INV/20260115/001")
        assertThat(invoicePayload.getLong("grand_total_paise")).isEqualTo(118_000L)
        assertThat(invoicePayload.getLong("amount_paid_paise")).isEqualTo(18_000L)
        assertThat(invoicePayload.getLong("row_version")).isEqualTo(INVOICE_SEED_VERSION + 1)
        assertThat(invoicePayload.getLong("updated_at")).isEqualTo(NOW)
        val lines = invoicePayload.getJSONArray("lines")
        assertThat(lines.length()).isEqualTo(1)
        assertThat(lines.getJSONObject(0).getString("description")).isEqualTo("Widget")

        val receiptVoucherRow = pending.single {
            it.entityType == "voucher" && it.entityId == receiptVoucherId
        }
        assertThat(receiptVoucherRow.opType).isEqualTo("UPSERT")
        assertThat(receiptVoucherRow.baseRowVersion).isNull()
        val receiptVoucherPayload = JSONObject(receiptVoucherRow.payloadJson)
        assertThat(receiptVoucherPayload.length()).isEqualTo(17)
        assertThat(receiptVoucherPayload.getString("id")).isEqualTo(receiptVoucherId)
        assertThat(receiptVoucherPayload.getString("voucher_number")).isEqualTo("RCPT/20260115/001")
        assertThat(receiptVoucherPayload.getString("voucher_type")).isEqualTo("Receipt")
        assertThat(receiptVoucherPayload.getString("narration"))
            .isEqualTo("Receipt against outstanding dues")
        assertThat(receiptVoucherPayload.isNull("state_name")).isTrue()
        assertThat(receiptVoucherPayload.getString("payment_mode")).isEqualTo("UPI")
        assertThat(receiptVoucherPayload.getLong("total_amount_paise")).isEqualTo(50_000L)
        assertThat(receiptVoucherPayload.getLong("row_version")).isEqualTo(1L)

        val receiptRow = pending.single {
            it.entityType == "receipt" && it.entityId == "rcpt-1"
        }
        assertThat(receiptRow.opType).isEqualTo("UPSERT")
        assertThat(receiptRow.baseRowVersion).isEqualTo(RECEIPT_SEED_VERSION)
        val receiptPayload = JSONObject(receiptRow.payloadJson)
        assertThat(receiptPayload.getString("voucher_id")).isEqualTo(receiptVoucherId)
        assertThat(receiptPayload.getString("receipt_no")).isEqualTo("RCPT/20260115/001")
        assertThat(receiptPayload.getLong("amount_paise")).isEqualTo(50_000L)
        assertThat(receiptPayload.getString("payment_mode")).isEqualTo("UPI")
        assertThat(receiptPayload.getLong("row_version")).isEqualTo(RECEIPT_SEED_VERSION + 1)
        assertThat(receiptPayload.getLong("updated_at")).isEqualTo(NOW)
        val allocations = receiptPayload.getJSONArray("allocations")
        assertThat(allocations.length()).isEqualTo(1)
        assertThat(allocations.getJSONObject(0).getLong("amount_paise")).isEqualTo(50_000L)
        assertThat(allocations.getJSONObject(0).getString("invoice_no"))
            .isEqualTo("INV/20260115/001")
    }

    @Test
    fun largeLegacyStoreRepairsOnce(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(state = "West Bengal"))
        repeat(1000) { index ->
            db.invoiceDao().insert(directInvoice().copy(
                id = "legacy-$index", invoiceNo = "INV/$index", idempotencyKey = "legacy-$index",
            ))
        }
        repeat(2) {
            backfill().ensureBackfilled()
            assertThat(db.invoiceDao().listMissingVoucher()).isEmpty()
            assertThat(countRows("vouchers")).isEqualTo(1000)
            assertThat(countRows("sync_outbox")).isEqualTo(2000)
        }
    }

    @Test
    fun secondRunWritesNothing(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(state = "West Bengal"))
        db.invoiceDao().insert(directInvoice())
        db.receiptDao().insert(directReceipt())

        val repository = backfill()
        repository.ensureBackfilled()
        val voucherCountAfterFirst = countRows("vouchers")
        val outboxCountAfterFirst = countRows("sync_outbox")
        assertThat(voucherCountAfterFirst).isEqualTo(2)
        assertThat(outboxCountAfterFirst).isEqualTo(4)
        assertThat(db.invoiceDao().listMissingVoucher()).isEmpty()
        assertThat(db.receiptDao().listMissingVoucher()).isEmpty()

        repository.ensureBackfilled()

        assertThat(countRows("vouchers")).isEqualTo(voucherCountAfterFirst)
        assertThat(countRows("sync_outbox")).isEqualTo(outboxCountAfterFirst)
        // No second bump either: versions stay at first-run values.
        assertThat(db.invoiceDao().getById(SEED_ID, "inv-1")!!.rowVersion)
            .isEqualTo(INVOICE_SEED_VERSION + 1)
        assertThat(db.receiptDao().getById(SEED_ID, "rcpt-1")!!.rowVersion)
            .isEqualTo(RECEIPT_SEED_VERSION + 1)
    }

    @Test
    fun adoptsExistingVoucherNumberWithoutDuplicating(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(state = "West Bengal"))
        db.invoiceDao().insert(directInvoice())
        // Pre-existing voucher with the same (company, Sales, number) but a
        // different id and distinctive field values.
        db.voucherDao().insert(
            VoucherEntity(
                id = "existing-voucher-1",
                companyId = SEED_ID,
                voucherNumber = "INV/20260115/001",
                voucherType = "Sales",
                voucherDate = "2026-01-15",
                partyId = null,
                partyName = "Pre Existing Party",
                totalAmountPaise = 999_999L,
                narration = "Pre-existing narration",
                stateName = null,
                paymentMode = null,
                source = "app",
                tallyGuid = null,
                createdAt = 111L,
                updatedAt = 222L,
                rowVersion = 7L,
                deletedAt = null,
            ),
        )

        backfill().ensureBackfilled()

        assertThat(countRows("vouchers")).isEqualTo(1)
        val adopted = db.voucherDao().getById(SEED_ID, "existing-voucher-1")!!
        // Adopted row is untouched: no overwrite, no version bump.
        assertThat(adopted.voucherNumber).isEqualTo("INV/20260115/001")
        assertThat(adopted.partyName).isEqualTo("Pre Existing Party")
        assertThat(adopted.totalAmountPaise).isEqualTo(999_999L)
        assertThat(adopted.narration).isEqualTo("Pre-existing narration")
        assertThat(adopted.createdAt).isEqualTo(111L)
        assertThat(adopted.updatedAt).isEqualTo(222L)
        assertThat(adopted.rowVersion).isEqualTo(7L)
        // The deterministic-id row was never created.
        val deterministicId = UUID.nameUUIDFromBytes(
            "shoppi:voucher:sales:inv-1".toByteArray(Charsets.UTF_8),
        ).toString()
        assertThat(db.voucherDao().getById(SEED_ID, deterministicId)).isNull()

        val storedInvoice = db.invoiceDao().getById(SEED_ID, "inv-1")!!
        assertThat(storedInvoice.voucherId).isEqualTo("existing-voucher-1")
        assertThat(storedInvoice.rowVersion).isEqualTo(INVOICE_SEED_VERSION + 1)
        assertThat(storedInvoice.updatedAt).isEqualTo(NOW)

        val pending = db.syncOutboxDao().pending(limit = 50)
        assertThat(pending).hasSize(2)
        val voucherRow = pending.single { it.entityType == "voucher" }
        assertThat(voucherRow.entityId).isEqualTo("existing-voucher-1")
        assertThat(voucherRow.opType).isEqualTo("UPSERT")
        // Existing row refresh: base is its current version, not null.
        assertThat(voucherRow.baseRowVersion).isEqualTo(7L)
        val voucherPayload = JSONObject(voucherRow.payloadJson)
        assertThat(voucherPayload.getString("id")).isEqualTo("existing-voucher-1")
        assertThat(voucherPayload.getString("narration")).isEqualTo("Pre-existing narration")
        assertThat(voucherPayload.getLong("total_amount_paise")).isEqualTo(999_999L)
        assertThat(voucherPayload.getLong("row_version")).isEqualTo(7L)

        val invoiceRow = pending.single { it.entityType == "invoice" }
        assertThat(invoiceRow.opType).isEqualTo("UPSERT")
        assertThat(invoiceRow.baseRowVersion).isEqualTo(INVOICE_SEED_VERSION)
        assertThat(JSONObject(invoiceRow.payloadJson).getString("voucher_id"))
            .isEqualTo("existing-voucher-1")
    }

    @Test
    fun tombstonedOrDeletedRowsAreSkipped(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer())
        db.invoiceDao().insert(directInvoice(deletedAt = 999L))
        db.receiptDao().insert(directReceipt(deletedAt = 999L))

        backfill().ensureBackfilled()

        assertThat(countRows("vouchers")).isEqualTo(0)
        assertThat(countRows("sync_outbox")).isEqualTo(0)
        assertThat(db.invoiceDao().listMissingVoucher()).isEmpty()
        assertThat(db.receiptDao().listMissingVoucher()).isEmpty()
    }

    @Test
    fun forcedLateFailureRollsBackAllBackfillWrites(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer())
        db.invoiceDao().insert(directInvoice())
        db.receiptDao().insert(directReceipt())
        val realOutbox = db.syncOutboxDao()
        // Fails on the voucher outbox row, after the voucher insert and the
        // invoice backlink update in this implementation's per-row order:
        // zero counts below prove rollback, not absence of writes.
        val failingOnVoucher = OutboxWriter(
            {
                object : SyncOutboxDao by realOutbox {
                    override suspend fun insertAll(rows: List<SyncOutboxEntity>) { rows.forEach { insert(it) } }

                    override suspend fun insert(entry: SyncOutboxEntity) {
                        if (entry.entityType == "voucher") {
                            throw RuntimeException("outbox boom on voucher")
                        }
                        realOutbox.insert(entry)
                    }

                    override suspend fun pending(limit: Int): List<SyncOutboxEntity> =
                        realOutbox.pending(limit)

                    override suspend fun updateStatus(opId: String, status: String, error: String?) {
                        realOutbox.updateStatus(opId, status, error)
                    }

                    override suspend fun due(nowMillis: Long, limit: Int): List<SyncOutboxEntity> =
                        realOutbox.due(nowMillis, limit)

                    override suspend fun ack(opIds: List<String>) = realOutbox.ack(opIds)

                    override suspend fun markFailed(opId: String, attempt: Int, nextAttemptAt: Long, error: String) =
                        realOutbox.markFailed(opId, attempt, nextAttemptAt, error)

                    override suspend fun markConflict(opId: String, error: String) =
                        realOutbox.markConflict(opId, error)

                    override suspend fun pendingForEntity(entityType: String, entityId: String): List<SyncOutboxEntity> =
                        realOutbox.pendingForEntity(entityType, entityId)

                    override suspend fun allNonTerminalForType(entityType: String, limit: Int): List<SyncOutboxEntity> =
                        realOutbox.allNonTerminalForType(entityType, limit)

                    override suspend fun countPending(): Int = realOutbox.countPending()

                    override suspend fun conflicts(): List<SyncOutboxEntity> = realOutbox.conflicts()
                    override suspend fun stampNullCompany(companyId: String): Int = realOutbox.stampNullCompany(companyId)
                }
            },
            clock,
        )

        val revisions = com.shoppi.data.invoiceCheck(db, SEED_ID)
        val thrown = runCatching { backfill(failingOnVoucher).ensureBackfilled() }
        revisions(false)

        assertThat(thrown.isFailure).isTrue()
        assertThat(thrown.exceptionOrNull()?.message).isEqualTo("outbox boom on voucher")
        assertThat(countRows("vouchers")).isEqualTo(0)
        assertThat(countRows("sync_outbox")).isEqualTo(0)
        val invoice = db.invoiceDao().getById(SEED_ID, "inv-1")!!
        assertThat(invoice.voucherId).isNull()
        assertThat(invoice.rowVersion).isEqualTo(INVOICE_SEED_VERSION)
        assertThat(invoice.updatedAt).isEqualTo(1L)
        val receipt = db.receiptDao().getById(SEED_ID, "rcpt-1")!!
        assertThat(receipt.voucherId).isNull()
        assertThat(receipt.rowVersion).isEqualTo(RECEIPT_SEED_VERSION)
        assertThat(receipt.updatedAt).isEqualTo(1L)
    }

    // ---------- fixtures ----------

    private fun backfill(
        outboxWriter: OutboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
    ): VoucherBackfillRepository = VoucherBackfillRepository(
        transactionRunner = TransactionRunner(dbProvider),
        outboxWriter = outboxWriter,
        clock = clock,
    )

    private fun directInvoice(deletedAt: Long? = null): InvoiceEntity = InvoiceEntity(
        id = "inv-1", companyId = SEED_ID, invoiceNo = "INV/20260115/001",
        invoiceDate = "2026-01-15",
        buyerName = "Jiban Das", buyerNameKey = "jiban das", buyerContact = null,
        buyerAddress = null, buyerGstin = null, buyerState = null, buyerStateCode = null,
        placeOfSupply = null, placeOfSupplyCode = null, paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100_000L, cgstTotalPaise = 9_000L, sgstTotalPaise = 9_000L,
        igstTotalPaise = 0L, grandTotalPaise = 118_000L, roundOffPaise = 0L,
        amountPaidPaise = 18_000L, partyId = "cust-1",
        sellerName = "Seed Traders", sellerGstin = null, sellerAddressLine1 = null,
        sellerAddressLine2 = null, sellerCity = null, sellerState = null,
        sellerStateCode = null, sellerPincode = null, sellerPhone = null, sellerEmail = null,
        sellerBankName = null, sellerBankAccountHolder = null, sellerBankAccountNumber = null,
        sellerBankBranch = null, sellerBankIfsc = null, voucherId = null,
        idempotencyKey = "seed-inv-1", payloadFingerprint = "seed-inv-1", source = "app",
        createdAt = 1L, updatedAt = 1L, rowVersion = INVOICE_SEED_VERSION, deletedAt = deletedAt,
    )

    private fun directLine(): InvoiceLineEntity = InvoiceLineEntity(
        id = "line-1", companyId = SEED_ID, invoiceId = "inv-1", itemId = null,
        position = 1, description = "Widget", modelNo = null, hsnSac = null,
        quantityMilli = 1_000L, unit = "Nos", rateInclusivePaise = 118_000L,
        gstRatePercent = 18, discountBps = 0, taxableAmountPaise = 100_000L,
        cgstAmountPaise = 9_000L, sgstAmountPaise = 9_000L, igstAmountPaise = 0L,
        lineTotalPaise = 118_000L, serialNo = "", isStockTracked = false,
        serviceNote = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun directReceipt(deletedAt: Long? = null): ReceiptEntity = ReceiptEntity(
        id = "rcpt-1", companyId = SEED_ID, receiptNo = "RCPT/20260115/001",
        receiptDate = "2026-01-15", partyId = "cust-1", partyName = "Jiban Das",
        partyPhone = "9000000001", amountPaise = 50_000L, paymentMode = "UPI",
        note = null, idempotencyKey = "seed-rcpt-1",
        createdAt = 1L, updatedAt = 1L, rowVersion = RECEIPT_SEED_VERSION,
        deletedAt = deletedAt, voucherId = null,
    )

    private fun directAllocation(): ReceiptAllocationEntity = ReceiptAllocationEntity(
        id = "alloc-1", companyId = SEED_ID, receiptId = "rcpt-1", invoiceId = "inv-1",
        allocationType = "invoice", invoiceNo = "INV/20260115/001",
        amountPaise = 50_000L, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun seedCompany(): CompanyEntity = CompanyEntity(
        id = SEED_ID,
        name = "Seed Traders",
        gstin = "19AAAAA0000A1Z5",
        phone = "9000000000",
        email = null,
        addressLine1 = "1 MG Road",
        addressLine2 = null,
        city = "Kolkata",
        state = "West Bengal",
        stateCode = "19",
        pincode = "700001",
        invoicePrefix = "INV",
        bankName = "HDFC Bank",
        bankAccountHolder = "Seed Traders",
        bankAccountNumber = "123456789",
        bankBranch = "Park Street",
        bankIfsc = "HDFC0000001",
        shopType = "grocery",
        onboardingCompletedAt = 555L,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun customer(
        id: String = "cust-1",
        name: String = "Jiban Das",
        state: String? = null,
    ): PartyEntity = PartyEntity(
        id = id, companyId = SEED_ID, name = name,
        nameKey = name.trim().lowercase(),
        partyType = "customer", parentGroup = "Sundry Debtors", balanceType = "Dr",
        phone = "9000000001", phoneNormalized = "9000000001",
        email = null, address = null, city = null, state = state, stateCode = null,
        gstin = null, openingBalancePaise = 0L,
        openingBalanceDate = null, openingBalanceNote = null, currentBalancePaise = 0L,
        contactPerson = null, notes = null, leadTimeDays = null, paymentTerms = null,
        minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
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
        const val INVOICE_SEED_VERSION = 3L
        const val RECEIPT_SEED_VERSION = 4L
    }
}
