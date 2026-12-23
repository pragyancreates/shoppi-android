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
import com.shoppi.data.invoice.DeleteInvoiceResult
import com.shoppi.data.invoice.InvoiceBuyerInput
import com.shoppi.data.invoice.InvoiceLineInput
import com.shoppi.data.invoice.InvoiceRepository
import com.shoppi.data.invoice.InvoiceResult
import com.shoppi.data.invoice.InvoiceSaveInput
import com.shoppi.data.receipt.ReceiptCreateInput
import com.shoppi.data.receipt.ReceiptCreateResult
import com.shoppi.data.receipt.ReceiptRepository
import com.shoppi.data.receipt.ReceiptResult
import com.shoppi.data.receipt.ReverseReceiptResult
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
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
 * M15 Task 3: invoice save/delete and receipt create/reverse write Daybook
 * vouchers, backlinks and outbox rows inside their existing transactions.
 * Expectations are pinned against the web RPC columns (mig 00020/00043/00050
 * in Shoppi v-1.01) and the deterministic voucher-id formula; the test never
 * calls the production helpers so RED/GREEN is behavioural, not a compile
 * tautology. Outbox assertions are order-free (R2): row presence and exact
 * payload contents only.
 */
@RunWith(AndroidJUnit4::class)
class VoucherWriteTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_voucher_write_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_voucher_write_test_" + suffix + ".db"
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
    fun invoiceSaveWritesSalesVoucherBacklinkAndBothOutboxRows(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = invoiceRepository()

        val saved = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "voucher-save-1",
                amountPaidPaise = 10_000L,
                buyer = buyer(name = "Jiban Das"),
                lines = listOf(line(itemId = null, isStockTracked = false)),
            ),
        )
        assertThat(saved).isInstanceOf(InvoiceResult.Success::class.java)
        val success = saved as InvoiceResult.Success

        // Deterministic sales-voucher id: a valid UUID over the docs seed.
        val expectedVoucherId = UUID.nameUUIDFromBytes(
            "shoppi:voucher:sales:${success.invoiceId}".toByteArray(Charsets.UTF_8),
        ).toString()
        assertThat(expectedVoucherId)
            .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        val storedInvoice = db.invoiceDao().getById(SEED_ID, success.invoiceId)!!
        assertThat(storedInvoice.voucherId).isEqualTo(expectedVoucherId)

        assertThat(countRows("vouchers")).isEqualTo(1)
        val voucher = db.voucherDao().getById(SEED_ID, expectedVoucherId)
        assertThat(voucher).isNotNull()
        val stored = voucher!!
        assertThat(stored.companyId).isEqualTo(SEED_ID)
        assertThat(stored.voucherNumber).isEqualTo("INV/20260115/001")
        assertThat(stored.voucherType).isEqualTo("Sales")
        assertThat(stored.voucherDate).isEqualTo("2026-01-15")
        assertThat(stored.partyId).isEqualTo(storedInvoice.partyId)
        assertThat(stored.partyId).isNotNull()
        assertThat(stored.partyName).isEqualTo("Jiban Das")
        assertThat(stored.totalAmountPaise).isEqualTo(10_000L)
        assertThat(stored.narration).isEqualTo("Tax Invoice INV/20260115/001 to Jiban Das")
        assertThat(stored.stateName).isNull()
        assertThat(stored.paymentMode).isNull()
        assertThat(stored.source).isEqualTo("app")
        assertThat(stored.tallyGuid).isNull()
        assertThat(stored.createdAt).isEqualTo(NOW)
        assertThat(stored.updatedAt).isEqualTo(NOW)
        assertThat(stored.rowVersion).isEqualTo(1L)
        assertThat(stored.deletedAt).isNull()

        val pending = db.syncOutboxDao().pending(limit = 50)
        val voucherRows = pending.filter { it.entityType == "voucher" }
        assertThat(voucherRows).hasSize(1)
        val voucherRow = voucherRows.single()
        assertThat(voucherRow.entityId).isEqualTo(expectedVoucherId)
        assertThat(voucherRow.opType).isEqualTo("UPSERT")
        assertThat(voucherRow.baseRowVersion).isNull()
        val payload = JSONObject(voucherRow.payloadJson)
        // Exact web-column set: 17 keys, each asserted below.
        assertThat(payload.length()).isEqualTo(17)
        assertThat(payload.getString("id")).isEqualTo(expectedVoucherId)
        assertThat(payload.getString("company_id")).isEqualTo(SEED_ID)
        assertThat(payload.getString("voucher_number")).isEqualTo("INV/20260115/001")
        assertThat(payload.getString("voucher_type")).isEqualTo("Sales")
        assertThat(payload.getString("voucher_date")).isEqualTo("2026-01-15")
        assertThat(payload.getString("party_id")).isEqualTo(storedInvoice.partyId)
        assertThat(payload.getString("party_name")).isEqualTo("Jiban Das")
        assertThat(payload.getLong("total_amount_paise")).isEqualTo(10_000L)
        assertThat(payload.getString("narration"))
            .isEqualTo("Tax Invoice INV/20260115/001 to Jiban Das")
        assertThat(payload.isNull("state_name")).isTrue()
        assertThat(payload.isNull("payment_mode")).isTrue()
        assertThat(payload.getString("source")).isEqualTo("app")
        assertThat(payload.isNull("tally_guid")).isTrue()
        assertThat(payload.getLong("created_at")).isEqualTo(NOW)
        assertThat(payload.getLong("updated_at")).isEqualTo(NOW)
        assertThat(payload.getLong("row_version")).isEqualTo(1L)
        assertThat(payload.isNull("deleted_at")).isTrue()

        val invoiceRows = pending.filter { it.entityType == "invoice" }
        assertThat(invoiceRows).hasSize(1)
        assertThat(invoiceRows.single().opType).isEqualTo("UPSERT")
        assertThat(JSONObject(invoiceRows.single().payloadJson).getString("voucher_id"))
            .isEqualTo(expectedVoucherId)
    }

    @Test
    fun invoiceDeleteRemovesVoucherAndWritesDeleteOutbox(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = invoiceRepository()
        val success = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "voucher-delete-1",
                amountPaidPaise = 10_000L,
                buyer = buyer(name = "Jiban Das"),
                lines = listOf(line(itemId = null, isStockTracked = false)),
            ),
        ).let { it as InvoiceResult.Success }
        val voucherId = UUID.nameUUIDFromBytes(
            "shoppi:voucher:sales:${success.invoiceId}".toByteArray(Charsets.UTF_8),
        ).toString()
        val preDelete = db.voucherDao().getById(SEED_ID, voucherId)
        assertThat(preDelete).isNotNull()
        val upsertPayload = db.syncOutboxDao().pending(limit = 50).single {
            it.entityType == "voucher" && it.entityId == voucherId
        }.payloadJson

        clock.now = LATER
        val deleted = repository.deleteInvoice(SEED_ID, Role.ADMIN, success.invoiceId)
        assertThat(deleted).isInstanceOf(DeleteInvoiceResult.Success::class.java)

        assertThat(db.invoiceDao().getById(SEED_ID, success.invoiceId)).isNull()
        assertThat(db.voucherDao().getById(SEED_ID, voucherId)).isNull()
        assertThat(countRows("vouchers")).isEqualTo(0)

        val pending = db.syncOutboxDao().pending(limit = 50)
        val voucherDeletes = pending.filter { it.entityType == "voucher" && it.opType == "DELETE" }
        assertThat(voucherDeletes).hasSize(1)
        val deleteRow = voucherDeletes.single()
        assertThat(deleteRow.entityId).isEqualTo(voucherId)
        assertThat(deleteRow.baseRowVersion).isEqualTo(1L)
        // Full-snapshot DELETE convention: the payload is the row as it was.
        assertThat(deleteRow.payloadJson).isEqualTo(upsertPayload)
        val payload = JSONObject(deleteRow.payloadJson)
        assertThat(payload.getString("voucher_number")).isEqualTo("INV/20260115/001")
        assertThat(payload.getString("voucher_type")).isEqualTo("Sales")
        assertThat(payload.getLong("total_amount_paise")).isEqualTo(10_000L)
        assertThat(payload.getString("party_name")).isEqualTo("Jiban Das")
        assertThat(payload.getString("narration"))
            .isEqualTo("Tax Invoice INV/20260115/001 to Jiban Das")
        assertThat(pending.count { it.entityType == "invoice" && it.opType == "DELETE" })
            .isEqualTo(1)
    }

    @Test
    fun invoiceDeleteFallsBackToNumberWhenBacklinkNull(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.invoiceDao().insert(
            directInvoice(
                id = "legacy-inv",
                invoiceNo = "INV/20260115/007",
                voucherId = null,
            ),
        )
        db.voucherDao().insert(
            VoucherEntity(
                id = "legacy-voucher",
                companyId = SEED_ID,
                voucherNumber = "INV/20260115/007",
                voucherType = "Sales",
                voucherDate = "2026-01-15",
                partyId = null,
                partyName = "Cash Customer",
                totalAmountPaise = 10_000L,
                narration = "Tax Invoice INV/20260115/007 to Cash Customer",
                stateName = null,
                paymentMode = null,
                source = "app",
                tallyGuid = null,
                createdAt = NOW,
                updatedAt = NOW,
                rowVersion = 1L,
                deletedAt = null,
            ),
        )

        val deleted = invoiceRepository().deleteInvoice(SEED_ID, Role.ADMIN, "legacy-inv")

        assertThat(deleted).isInstanceOf(DeleteInvoiceResult.Success::class.java)
        assertThat(db.invoiceDao().getById(SEED_ID, "legacy-inv")).isNull()
        assertThat(db.voucherDao().getById(SEED_ID, "legacy-voucher")).isNull()
        assertThat(countRows("vouchers")).isEqualTo(0)
        val voucherDeletes = db.syncOutboxDao().pending(limit = 50)
            .filter { it.entityType == "voucher" && it.opType == "DELETE" }
        assertThat(voucherDeletes).hasSize(1)
        assertThat(voucherDeletes.single().entityId).isEqualTo("legacy-voucher")
        assertThat(voucherDeletes.single().baseRowVersion).isEqualTo(1L)
        val payload = JSONObject(voucherDeletes.single().payloadJson)
        assertThat(payload.getString("voucher_number")).isEqualTo("INV/20260115/007")
        assertThat(payload.isNull("party_id")).isTrue()
        assertThat(payload.getString("party_name")).isEqualTo("Cash Customer")
    }

    @Test
    fun missingVoucherDeleteAndReverseAreNoOpSuccesses(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        // An invoice with no voucher at all (legacy/tally-shaped): delete
        // proceeds without a voucher DELETE outbox row and never crashes.
        db.invoiceDao().insert(
            directInvoice(
                id = "orphan-inv", invoiceNo = "INV/20260115/009", voucherId = null,
            ),
        )
        val invoiceDelete = invoiceRepository().deleteInvoice(SEED_ID, Role.ADMIN, "orphan-inv")
        assertThat(invoiceDelete).isInstanceOf(DeleteInvoiceResult.Success::class.java)
        assertThat(db.invoiceDao().getById(SEED_ID, "orphan-inv")).isNull()
        assertThat(countRows("vouchers")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 50).count {
            it.entityType == "voucher" && it.opType == "DELETE"
        }).isEqualTo(0)

        // A created receipt whose voucher row vanished before reverse:
        // reverse succeeds, removes the receipt, writes no voucher DELETE.
        db.partyDao().insert(customer(openingBalancePaise = 10_000L))
        val repository = receiptRepository()
        val created = repository.createReceipt(
            SEED_ID, Role.ADMIN,
            receiptInput(amountPaise = 5_000L, key = "orphan-receipt"),
        ).successResult()
        db.voucherDao().deleteById(
            SEED_ID,
            UUID.nameUUIDFromBytes(
                "shoppi:voucher:receipt:${created.receiptId}".toByteArray(Charsets.UTF_8),
            ).toString(),
        )
        val reversed = repository.reverseReceipt(SEED_ID, Role.ADMIN, created.receiptId)
        assertThat(reversed)
            .isInstanceOf(ReverseReceiptResult.Success::class.java)
        assertThat(db.receiptDao().getById(SEED_ID, created.receiptId)).isNull()
        assertThat(countRows("vouchers")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 100).count {
            it.entityType == "voucher" && it.opType == "DELETE"
        }).isEqualTo(0)
    }

    @Test
    fun receiptCreateWritesReceiptVoucherBacklinkAndOutbox(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(
            customer(name = "Jiban Das", state = "West Bengal", openingBalancePaise = 80_000L),
        )
        db.partyDao().insert(
            customer(
                id = "cust-blank", name = "Blank State", state = null,
                openingBalancePaise = 10_000L,
            ),
        )
        val repository = receiptRepository()

        val created = repository.createReceipt(
            SEED_ID, Role.ADMIN,
            receiptInput(
                amountPaise = 50_000L, paymentMode = " UPI ", note = "  paid  ", key = "rc-1",
            ),
        ).successResult()
        val voucherId = UUID.nameUUIDFromBytes(
            "shoppi:voucher:receipt:${created.receiptId}".toByteArray(Charsets.UTF_8),
        ).toString()
        assertThat(voucherId)
            .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        val storedReceipt = db.receiptDao().getById(SEED_ID, created.receiptId)!!
        assertThat(storedReceipt.voucherId).isEqualTo(voucherId)
        val voucher = db.voucherDao().getById(SEED_ID, voucherId)
        assertThat(voucher).isNotNull()
        val stored = voucher!!
        assertThat(stored.companyId).isEqualTo(SEED_ID)
        assertThat(stored.voucherNumber).isEqualTo("RCPT/20260115/001")
        assertThat(stored.voucherType).isEqualTo("Receipt")
        assertThat(stored.voucherDate).isEqualTo("2026-01-15")
        assertThat(stored.partyId).isEqualTo("cust-1")
        assertThat(stored.partyName).isEqualTo("Jiban Das")
        assertThat(stored.totalAmountPaise).isEqualTo(50_000L)
        assertThat(stored.narration).isEqualTo("paid")
        assertThat(stored.stateName).isEqualTo("West Bengal")
        assertThat(stored.paymentMode).isEqualTo("UPI")
        assertThat(stored.source).isEqualTo("app")
        assertThat(stored.tallyGuid).isNull()
        assertThat(stored.createdAt).isEqualTo(NOW)
        assertThat(stored.updatedAt).isEqualTo(NOW)
        assertThat(stored.rowVersion).isEqualTo(1L)
        assertThat(stored.deletedAt).isNull()

        // Blank party state -> NULL, never web's hardcoded 'Assam' (M13 Dv10);
        // blank mode -> Cash; blank note -> default narration.
        val blank = repository.createReceipt(
            SEED_ID, Role.ADMIN,
            receiptInput(
                partyId = "cust-blank", amountPaise = 5_000L,
                paymentMode = "   ", note = "   ", key = "rc-2",
            ),
        ).successResult()
        assertThat(blank.receiptNo).isEqualTo("RCPT/20260115/002")
        val blankVoucher = db.voucherDao().getById(
            SEED_ID,
            UUID.nameUUIDFromBytes(
                "shoppi:voucher:receipt:${blank.receiptId}".toByteArray(Charsets.UTF_8),
            ).toString(),
        )
        assertThat(blankVoucher).isNotNull()
        assertThat(blankVoucher!!.stateName).isNull()
        assertThat(blankVoucher.stateName).isNotEqualTo("Assam")
        assertThat(blankVoucher.paymentMode).isEqualTo("Cash")
        assertThat(blankVoucher.narration).isEqualTo("Receipt against outstanding dues")
        assertThat(countRows("vouchers")).isEqualTo(2)

        val pending = db.syncOutboxDao().pending(limit = 50)
        val voucherRow = pending.single {
            it.entityType == "voucher" && it.entityId == voucherId
        }
        assertThat(voucherRow.opType).isEqualTo("UPSERT")
        assertThat(voucherRow.baseRowVersion).isNull()
        val payload = JSONObject(voucherRow.payloadJson)
        // Exact web-column set: 17 keys, each asserted below.
        assertThat(payload.length()).isEqualTo(17)
        assertThat(payload.getString("id")).isEqualTo(voucherId)
        assertThat(payload.getString("voucher_number")).isEqualTo("RCPT/20260115/001")
        assertThat(payload.getString("voucher_type")).isEqualTo("Receipt")
        assertThat(payload.getString("voucher_date")).isEqualTo("2026-01-15")
        assertThat(payload.getString("party_id")).isEqualTo("cust-1")
        assertThat(payload.getString("party_name")).isEqualTo("Jiban Das")
        assertThat(payload.getLong("total_amount_paise")).isEqualTo(50_000L)
        assertThat(payload.getString("narration")).isEqualTo("paid")
        assertThat(payload.getString("state_name")).isEqualTo("West Bengal")
        assertThat(payload.getString("payment_mode")).isEqualTo("UPI")
        assertThat(payload.getString("source")).isEqualTo("app")
        assertThat(payload.isNull("tally_guid")).isTrue()

        val receiptRow = pending.single {
            it.entityType == "receipt" && it.entityId == created.receiptId
        }
        assertThat(receiptRow.opType).isEqualTo("UPSERT")
        val receiptPayload = JSONObject(receiptRow.payloadJson)
        assertThat(receiptPayload.getString("receipt_no")).isEqualTo("RCPT/20260115/001")
        assertThat(receiptPayload.getLong("amount_paise")).isEqualTo(50_000L)
        assertThat(receiptPayload.getString("payment_mode")).isEqualTo("UPI")
        assertThat(receiptPayload.getString("voucher_id")).isEqualTo(voucherId)
    }

    @Test
    fun receiptReverseRemovesReceiptVoucher(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 80_000L))
        val repository = receiptRepository()
        val created = repository.createReceipt(
            SEED_ID, Role.ADMIN, receiptInput(amountPaise = 50_000L, key = "rev-1"),
        ).successResult()
        val voucherId = UUID.nameUUIDFromBytes(
            "shoppi:voucher:receipt:${created.receiptId}".toByteArray(Charsets.UTF_8),
        ).toString()
        assertThat(db.voucherDao().getById(SEED_ID, voucherId)).isNotNull()
        val upsertPayload = db.syncOutboxDao().pending(limit = 50).single {
            it.entityType == "voucher" && it.entityId == voucherId
        }.payloadJson

        clock.now = LATER
        val reversed = repository.reverseReceipt(SEED_ID, Role.ADMIN, created.receiptId)

        assertThat(reversed).isInstanceOf(ReverseReceiptResult.Success::class.java)
        assertThat(db.receiptDao().getById(SEED_ID, created.receiptId)).isNull()
        assertThat(db.voucherDao().getById(SEED_ID, voucherId)).isNull()
        assertThat(countRows("vouchers")).isEqualTo(0)
        val voucherDeletes = db.syncOutboxDao().pending(limit = 50)
            .filter { it.entityType == "voucher" && it.opType == "DELETE" }
        assertThat(voucherDeletes).hasSize(1)
        val deleteRow = voucherDeletes.single()
        assertThat(deleteRow.entityId).isEqualTo(voucherId)
        assertThat(deleteRow.baseRowVersion).isEqualTo(1L)
        assertThat(deleteRow.payloadJson).isEqualTo(upsertPayload)
        val payload = JSONObject(deleteRow.payloadJson)
        assertThat(payload.getString("voucher_number")).isEqualTo("RCPT/20260115/001")
        assertThat(payload.getString("voucher_type")).isEqualTo("Receipt")
        assertThat(payload.getLong("total_amount_paise")).isEqualTo(50_000L)

        // Legacy null-backlink fallback: reverse resolves the voucher by
        // (company, 'Receipt', receipt_no) and still removes it.
        val second = repository.createReceipt(
            SEED_ID, Role.ADMIN, receiptInput(amountPaise = 10_000L, key = "rev-2"),
        ).successResult()
        val secondVoucherId = UUID.nameUUIDFromBytes(
            "shoppi:voucher:receipt:${second.receiptId}".toByteArray(Charsets.UTF_8),
        ).toString()
        db.receiptDao().update(
            db.receiptDao().getById(SEED_ID, second.receiptId)!!.copy(voucherId = null),
        )
        val secondReverse = repository.reverseReceipt(SEED_ID, Role.ADMIN, second.receiptId)
        assertThat(secondReverse)
            .isInstanceOf(ReverseReceiptResult.Success::class.java)
        assertThat(db.voucherDao().getById(SEED_ID, secondVoucherId)).isNull()
        assertThat(countRows("vouchers")).isEqualTo(0)
        val secondDelete = db.syncOutboxDao().pending(limit = 100).single {
            it.entityType == "voucher" && it.opType == "DELETE" &&
                it.entityId == secondVoucherId
        }
        assertThat(secondDelete.baseRowVersion).isEqualTo(1L)
        assertThat(JSONObject(secondDelete.payloadJson).getString("voucher_number"))
            .isEqualTo("RCPT/20260115/002")
    }

    @Test
    fun lateVoucherOutboxFailureRollsBackInvoiceSaveAndReceiptCreate(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 50_000L))
        val realOutbox = db.syncOutboxDao()
        // Fails on the voucher outbox row, which is recorded after the party /
        // invoice / line writes (and, for receipts, after allocations and paid
        // bumps): the zero counts prove rollback, not absence of writes.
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

        val invoiceRepo = invoiceRepository(outboxWriter = failingOnVoucher)
        val invoiceThrown = runCatching {
            invoiceRepo.saveInvoice(
                SEED_ID, Role.ADMIN,
                saveInput(
                    key = "rollback-invoice",
                    amountPaidPaise = 10_000L,
                    buyer = buyer(name = "Rollback Buyer"),
                    lines = listOf(line(itemId = null, isStockTracked = false)),
                ),
            )
        }
        assertThat(invoiceThrown.isFailure).isTrue()
        assertThat(countRows("invoices")).isEqualTo(0)
        assertThat(countRows("invoice_lines")).isEqualTo(0)
        assertThat(countRows("vouchers")).isEqualTo(0)
        assertThat(countRows("sync_outbox")).isEqualTo(0)
        assertThat(countRows("parties")).isEqualTo(1)
        assertThat(db.partyDao().getLiveByNameKey(SEED_ID, "customer", "rollback buyer")).isNull()

        val receiptRepo = receiptRepository(outboxWriter = failingOnVoucher)
        val receiptThrown = runCatching {
            receiptRepo.createReceipt(
                SEED_ID, Role.ADMIN, receiptInput(amountPaise = 10_000L, key = "rollback-receipt"),
            )
        }
        assertThat(receiptThrown.isFailure).isTrue()
        assertThat(countRows("receipts")).isEqualTo(0)
        assertThat(countRows("receipt_allocations")).isEqualTo(0)
        assertThat(countRows("vouchers")).isEqualTo(0)
        assertThat(countRows("sync_outbox")).isEqualTo(0)
        assertThat(db.receiptAllocationDao().openingPaidPaise(SEED_ID, "cust-1")).isEqualTo(0L)
    }

    // ---------- fixtures ----------

    private fun invoiceRepository(
        outboxWriter: OutboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
    ): InvoiceRepository = InvoiceRepository(
        transactionRunner = TransactionRunner(dbProvider),
        invoiceDao = db.invoiceDao(),
        invoiceLineDao = db.invoiceLineDao(),
        invoiceSerialDao = db.invoiceSerialDao(),
        invoiceDraftDao = db.invoiceDraftDao(),
        partyDao = db.partyDao(),
        outboxWriter = outboxWriter,
        clock = clock,
        permissionAllows = RolePermissions::allows,
    )

    private fun receiptRepository(
        outboxWriter: OutboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        permissionAllows: (Role, Permission) -> Boolean = RolePermissions::allows,
    ): ReceiptRepository = ReceiptRepository(
        transactionRunner = TransactionRunner(dbProvider),
        receiptDao = db.receiptDao(),
        receiptAllocationDao = db.receiptAllocationDao(),
        invoiceDao = db.invoiceDao(),
        invoiceLineDao = db.invoiceLineDao(),
        invoiceSerialDao = db.invoiceSerialDao(),
        partyDao = db.partyDao(),
        outboxWriter = outboxWriter,
        clock = clock,
        permissionAllows = permissionAllows,
    )

    private fun buyer(name: String): InvoiceBuyerInput = InvoiceBuyerInput(
        name = name, phone = "", address = "", gstin = "",
        stateName = "", stateCode = "", placeOfSupplyName = "", placeOfSupplyCode = "",
    )

    private fun line(
        itemId: String? = null,
        isStockTracked: Boolean = false,
    ): InvoiceLineInput = InvoiceLineInput(
        itemId = itemId, description = "Widget", modelNo = null, hsnSac = null,
        quantity = 1, unit = "Nos", rateInclusivePaise = 10_000L, gstRatePercent = 0,
        discountBps = 0, serials = emptyList(), isStockTracked = isStockTracked,
        isService = false, serviceNote = null,
    )

    private fun saveInput(
        key: String,
        amountPaidPaise: Long,
        buyer: InvoiceBuyerInput,
        lines: List<InvoiceLineInput>,
    ): InvoiceSaveInput = InvoiceSaveInput(
        draftId = null, idempotencyKey = key, invoiceDateIso = "2026-01-15",
        manualInvoiceNo = null, paymentTerms = "Cash / UPI",
        amountPaidPaise = amountPaidPaise, buyer = buyer, selectedPartyId = null,
        lines = lines,
    )

    private fun receiptInput(
        partyId: String = "cust-1",
        amountPaise: Long,
        paymentMode: String = "Cash",
        note: String? = null,
        key: String = "r-key-1",
    ): ReceiptCreateInput = ReceiptCreateInput(
        partyId = partyId, receiptDateIso = "2026-01-15", amountPaise = amountPaise,
        paymentMode = paymentMode, note = note, idempotencyKey = key,
    )

    private fun ReceiptCreateResult.successResult(): ReceiptResult {
        assertThat(this).isInstanceOf(ReceiptCreateResult.Success::class.java)
        return (this as ReceiptCreateResult.Success).result
    }

    private fun directInvoice(
        id: String,
        invoiceNo: String,
        voucherId: String?,
    ): InvoiceEntity = InvoiceEntity(
        id = id, companyId = SEED_ID, invoiceNo = invoiceNo, invoiceDate = "2026-01-15",
        buyerName = "Cash Customer", buyerNameKey = "cash customer", buyerContact = null,
        buyerAddress = null, buyerGstin = null, buyerState = null, buyerStateCode = null,
        placeOfSupply = null, placeOfSupplyCode = null, paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 10_000L, cgstTotalPaise = 0L, sgstTotalPaise = 0L,
        igstTotalPaise = 0L, grandTotalPaise = 10_000L, roundOffPaise = 0L,
        amountPaidPaise = 10_000L, partyId = null,
        sellerName = "Seed Traders", sellerGstin = null, sellerAddressLine1 = null,
        sellerAddressLine2 = null, sellerCity = null, sellerState = null,
        sellerStateCode = null, sellerPincode = null, sellerPhone = null, sellerEmail = null,
        sellerBankName = null, sellerBankAccountHolder = null, sellerBankAccountNumber = null,
        sellerBankBranch = null, sellerBankIfsc = null, voucherId = voucherId,
        idempotencyKey = "seed-$id", payloadFingerprint = "seed-$id", source = "app",
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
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
        openingBalancePaise: Long = 0L,
    ): PartyEntity = PartyEntity(
        id = id, companyId = SEED_ID, name = name,
        nameKey = name.trim().lowercase(),
        partyType = "customer", parentGroup = "Sundry Debtors", balanceType = "Dr",
        phone = "9000000001", phoneNormalized = "9000000001",
        email = null, address = null, city = null, state = state, stateCode = null,
        gstin = null, openingBalancePaise = openingBalancePaise,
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
        const val LATER = 1_700_000_100_000L
        const val SEED_ID = "seed-company"
    }
}
