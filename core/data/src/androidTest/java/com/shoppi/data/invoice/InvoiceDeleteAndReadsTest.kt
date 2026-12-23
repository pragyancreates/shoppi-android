package com.shoppi.data.invoice

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.receipt.ReceiptCreateInput
import com.shoppi.data.receipt.ReceiptCreateResult
import com.shoppi.data.receipt.ReceiptRepository
import com.shoppi.data.receipt.ReverseReceiptResult
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.InvoiceSerialEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Task 4 (M11): delete transaction + list/detail/draft reads.
 * Web pins: delete guards/notes from docs/migrations/00050
 * (tally refusal 'Imported invoice % cannot be deleted.',
 * receipt message, reversal notes 'Invoice N deleted; stock
 * restored'); list order/search from src/hooks/queries/
 * useInvoices.ts (invoice_date DESC, id DESC) and mig 00055
 * invoice_list search_text (lowercased concat of invoice_no,
 * buyer_name, buyer_contact, invoice_date and line
 * description/model_no/serial_no; trimmed-lowercased query
 * substring, invoice-list-rows.ts filterInvoiceRows).
 */
@RunWith(AndroidJUnit4::class)
class InvoiceDeleteAndReadsTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: com.shoppi.database.security.DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: TestClock

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_invoice_delete_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_invoice_delete_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = com.shoppi.database.security.DatabaseKeyManager(dataStore)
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

    // ---------- delete ----------

    @Test
    fun deleteRestoresStockWritesReversalMovementAndFreesNumber(): Unit = runBlocking {
        seedCompanyAndCatalog(stockMilli = 5_000L)
        val repository = repository()
        val saved = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "del-1", amountPaidPaise = 25_000L, buyer = buyer(name = "Jiban Das"),
                lines = listOf(
                    line(quantity = 2, serials = listOf("SN-1")),
                    line(
                        itemId = null, description = "Delivery", quantity = 1,
                        rateInclusivePaise = 5_000L, isStockTracked = false, isService = true,
                    ),
                ),
            ),
        )
        assertThat(saved).isInstanceOf(InvoiceResult.Success::class.java)
        val success = saved as InvoiceResult.Success
        assertThat(stockOf("item-1")).isEqualTo(3_000L)

        val deleted = repository.deleteInvoice(SEED_ID, Role.ADMIN, success.invoiceId)

        assertThat(deleted).isInstanceOf(DeleteInvoiceResult.Success::class.java)
        assertThat((deleted as DeleteInvoiceResult.Success).invoiceNo)
            .isEqualTo("INV/20260115/001")
        assertThat(stockOf("item-1")).isEqualTo(5_000L)
        assertThat(db.invoiceDao().getById(SEED_ID, success.invoiceId)).isNull()
        assertThat(countRows("invoices")).isEqualTo(0)
        assertThat(countRows("invoice_lines")).isEqualTo(0)
        assertThat(countRows("invoice_serials")).isEqualTo(0)

        val movements = db.stockMovementDao().observeByItem(SEED_ID, "item-1").first()
        assertThat(movements.map { it.movementType }).containsExactly("sale", "invoice_reversal")
        val reversal = movements.single { it.movementType == "invoice_reversal" }
        assertThat(reversal.quantityDeltaMilli).isEqualTo(2_000L)
        assertThat(reversal.referenceType).isEqualTo("invoice")
        assertThat(reversal.referenceId).isEqualTo(success.invoiceId)
        assertThat(reversal.referenceNo).isEqualTo("INV/20260115/001")
        assertThat(reversal.notes).isEqualTo("Invoice INV/20260115/001 deleted; stock restored")
        assertThat(reversal.performedBy).isNull()

        val pending = db.syncOutboxDao().pending(limit = 50)
        val invoiceRows = pending.filter { it.entityType == "invoice" }
        assertThat(invoiceRows.map { it.opType }).containsExactly("UPSERT", "DELETE")
        val deletePayload = JSONObject(
            invoiceRows.single { it.opType == "DELETE" }.payloadJson,
        )
        assertThat(deletePayload.getString("invoice_no")).isEqualTo("INV/20260115/001")
        assertThat(deletePayload.getJSONArray("lines").length()).isEqualTo(2)
        val movementRows = pending.filter { it.entityType == "stock_movement" }
        assertThat(movementRows).hasSize(2)
        val stockRows = pending.filter { it.entityType == "stock_item" }
        assertThat(stockRows).hasSize(2)
        // Save (3000) + delete-restore (5000); pending order is
        // unspecified at equal timestamps, so assert the set.
        assertThat(
            stockRows.map { JSONObject(it.payloadJson).getLong("currentStockMilli") },
        ).containsExactly(3_000L, 5_000L)

        // Number freed: recreate with the same manual number succeeds.
        val recreated = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "del-2", amountPaidPaise = 10_000L, manualInvoiceNo = "INV/20260115/001",
                buyer = buyer(name = ""),
                lines = listOf(line(quantity = 1)),
            ),
        )
        assertThat(recreated).isInstanceOf(InvoiceResult.Success::class.java)
        assertThat((recreated as InvoiceResult.Success).invoiceNo).isEqualTo("INV/20260115/001")
    }

    @Test
    fun deleteDeniedForNonAdminWritesNothing(): Unit = runBlocking {
        seedCompanyAndCatalog(stockMilli = 5_000L)
        val repository = repository()
        val saved = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "del-denied", amountPaidPaise = 10_000L, buyer = buyer(name = ""),
                lines = listOf(line(quantity = 1)),
            ),
        ) as InvoiceResult.Success
        assertThat(stockOf("item-1")).isEqualTo(4_000L)

        val result = repository.deleteInvoice(SEED_ID, Role.INVENTOR, saved.invoiceId)

        assertThat(result).isInstanceOf(DeleteInvoiceResult.Error::class.java)
        val error = result as DeleteInvoiceResult.Error
        assertThat(error.code).isEqualTo(InvoiceErrorCode.PERMISSION_DENIED)
        assertThat(db.invoiceDao().getById(SEED_ID, saved.invoiceId)).isNotNull()
        assertThat(stockOf("item-1")).isEqualTo(4_000L)
        assertThat(countRows("stock_movements")).isEqualTo(1)
    }

    @Test
    fun revisionFollowsOnlyCommittedHeaderAndLineWritesForItsCompany(): Unit = runBlocking {
        seedCompanyAndCatalog(stockMilli = 5_000L)
        db.companyDao().insert(seedCompany().copy(id = "company-2"))
        val repo = repository()
        val other = repo.listRevision("company-2")
        val sql = db.openHelper.writableDatabase
        suspend fun verify(write: suspend () -> Unit) {
            val before = repo.listRevision(SEED_ID)
            try {
                db.withTransaction {
                    write()
                    check(repo.listRevision(SEED_ID) != before)
                    throw Rollback()
                }
            } catch (_: Rollback) {
                assertThat(repo.listRevision(SEED_ID)).isEqualTo(before)
            }
            write()
            assertThat(repo.listRevision(SEED_ID)).isNotEqualTo(before)
            assertThat(repo.listRevision("company-2")).isEqualTo(other)
        }
        val header = invoiceEntity("revision", "REV-1")
        verify { db.invoiceDao().insert(header) }
        verify { db.invoiceDao().update(header.copy(invoiceNo = "REV-2")) }
        verify { db.invoiceDao().updateVoucherId(SEED_ID, header.id, "voucher") }
        verify { db.invoiceDao().upsert(header.copy(amountPaidPaise = 0)) }
        val line = lineEntity("revision-line", header.id, 0)
        verify { db.invoiceLineDao().insertAll(listOf(line)) }
        verify { db.invoiceLineDao().upsertAll(listOf(line.copy(description = "edited"))) }
        verify { sql.execSQL("DELETE FROM invoice_lines WHERE id='revision-line'") }
        verify { sql.execSQL("DELETE FROM invoices WHERE id='revision'") }
    }

    private class Rollback : RuntimeException()

    @Test
    fun deleteBlockedByRealReceiptAllocationUntilReversed(): Unit = runBlocking {
        seedCompanyAndCatalog(stockMilli = 5_000L)
        db.partyDao().insert(party(id = "cust-1", name = "Asha Rao"))
        val repository = repository()
        val initial = repository.listRevision(SEED_ID)
        val saved = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "del-guard", amountPaidPaise = 0L, buyer = buyer(name = "Asha Rao"),
                selectedPartyId = "cust-1",
                lines = listOf(line(quantity = 1)),
            ),
        ) as InvoiceResult.Success
        assertThat(stockOf("item-1")).isEqualTo(4_000L)

        val afterSave = repository.listRevision(SEED_ID)
        assertThat(afterSave).isNotEqualTo(initial)
        val created = receiptRepository().createReceipt(
            SEED_ID, Role.ADMIN,
            ReceiptCreateInput(
                partyId = "cust-1", receiptDateIso = "2026-01-15",
                amountPaise = 4_000L, paymentMode = "Cash", note = null,
                idempotencyKey = "del-guard-receipt",
            ),
        )
        assertThat(created).isInstanceOf(ReceiptCreateResult.Success::class.java)
        val receiptId = (created as ReceiptCreateResult.Success).result.receiptId
        val afterPayment = repository.listRevision(SEED_ID)
        assertThat(afterPayment).isNotEqualTo(afterSave)
        assertThat(db.receiptAllocationDao().countForInvoice(SEED_ID, saved.invoiceId))
            .isEqualTo(1)

        val result = repository.deleteInvoice(SEED_ID, Role.ADMIN, saved.invoiceId)

        assertThat(result).isInstanceOf(DeleteInvoiceResult.Error::class.java)
        val error = result as DeleteInvoiceResult.Error
        assertThat(error.code).isEqualTo(InvoiceErrorCode.HAS_HISTORY)
        assertThat(error.message)
            .isEqualTo("This invoice has receipts applied. Reverse the receipts first.")
        assertThat(db.invoiceDao().getById(SEED_ID, saved.invoiceId)).isNotNull()
        assertThat(stockOf("item-1")).isEqualTo(4_000L)
        assertThat(countRows("stock_movements")).isEqualTo(1)

        assertThat(repository.listRevision(SEED_ID)).isEqualTo(afterPayment)
        val reversed = receiptRepository().reverseReceipt(SEED_ID, Role.ADMIN, receiptId)
        val afterReverse = repository.listRevision(SEED_ID)
        assertThat(afterReverse).isNotEqualTo(afterPayment)
        assertThat(reversed).isInstanceOf(ReverseReceiptResult.Success::class.java)
        assertThat(db.receiptAllocationDao().countForInvoice(SEED_ID, saved.invoiceId))
            .isEqualTo(0)

        val deleted = repository.deleteInvoice(SEED_ID, Role.ADMIN, saved.invoiceId)
        assertThat(repository.listRevision(SEED_ID)).isNotEqualTo(afterReverse)
        assertThat(deleted).isInstanceOf(DeleteInvoiceResult.Success::class.java)
        assertThat(db.invoiceDao().getById(SEED_ID, saved.invoiceId)).isNull()
        assertThat(stockOf("item-1")).isEqualTo(5_000L)
    }

    @Test
    fun tallyInvoiceRefusedAndMissingInvoiceNotFound(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.invoiceDao().insert(
            invoiceEntity(id = "inv-tally", invoiceNo = "INV/TALLY/001", source = "tally"),
        )
        val repository = repository()

        val tally = repository.deleteInvoice(SEED_ID, Role.ADMIN, "inv-tally")
        assertThat(tally).isInstanceOf(DeleteInvoiceResult.Error::class.java)
        val tallyError = tally as DeleteInvoiceResult.Error
        assertThat(tallyError.code).isEqualTo(InvoiceErrorCode.HAS_HISTORY)
        assertThat(tallyError.message).isEqualTo("Imported invoice INV/TALLY/001 cannot be deleted.")
        assertThat(db.invoiceDao().getById(SEED_ID, "inv-tally")).isNotNull()
        assertThat(countRows("stock_movements")).isEqualTo(0)

        val missing = repository.deleteInvoice(SEED_ID, Role.ADMIN, "no-such-invoice")
        assertThat(missing).isInstanceOf(DeleteInvoiceResult.Error::class.java)
        val missingError = missing as DeleteInvoiceResult.Error
        assertThat(missingError.code).isEqualTo(InvoiceErrorCode.NOT_FOUND)
        assertThat(missingError.message).isEqualTo("Invoice not found for this company.")
    }

    // ---------- list paging ----------

    @Test
    fun encryptedPagingReadAndWriteCosts(): Unit = runBlocking {
        seedFourInvoices()
        val dao = db.invoiceDao()
        val repo = repository()
        TransactionRunner(dbProvider).inTransaction {
            repeat(196) { dao.insert(invoiceEntity("page-$it", "PAGE-$it")) }
        }
        suspend fun measureUpdates(phase: String) {
            val row = dao.listForListQuery(SEED_ID, null, null).first()
            repeat(5) {
                val start = System.nanoTime()
                TransactionRunner(dbProvider).inTransaction {
                    repeat(20) { dao.update(row) }
                }
                android.util.Log.i("InvoicePagingTest", "$phase updates20Us=${(System.nanoTime()-start)/1000}")
            }
        }
        measureUpdates("before")
        repeat(5) {
            val start = System.nanoTime()
            val expected = dao.listForListQuery(SEED_ID, null, null)
            val middle = System.nanoTime()
            val source = repo.invoicePagingSource(SEED_ID, "", null)
            val first = source.load(PagingSource.LoadParams.Refresh<Int>(null, 20, false))
                as PagingSource.LoadResult.Page<Int, InvoiceListRow>
            val split = System.nanoTime()
            val second = source.load(PagingSource.LoadParams.Append(first.nextKey!!, 20, false))
                as PagingSource.LoadResult.Page<Int, InvoiceListRow>
            val end = System.nanoTime()
            val count = dao.countForListQuery(SEED_ID, null, null)
            val counted = System.nanoTime()
            val tail = dao.pageForListQuery(SEED_ID, null, null, 20, 180)
            val done = System.nanoTime()
            assertThat(count).isEqualTo(expected.size)
            assertThat(tail.map { it.id }).containsExactlyElementsIn(expected.takeLast(20).map { it.id }).inOrder()
            android.util.Log.i("InvoicePagingTest", "rows=${expected.size}/${first.data.size}/${second.data.size} " +
                "count/tailUs=${(counted-end)/1000}/${(done-counted)/1000} " +
                "full/refresh/appendUs=${(middle-start)/1000}/${(split-middle)/1000}/${(end-split)/1000}")
            assertThat(second.itemsAfter).isEqualTo(160)
            assertThat((first.data + second.data).map { it.id })
                .containsExactlyElementsIn(expected.take(40).map { it.id }).inOrder()
        }
        measureUpdates("after")
    }

    @Test
    fun refreshAfterDropsPreservesOrderedInvoiceWindows(): Unit = runBlocking {
        seedCompanyAndCatalog(1000L)
        val dao = db.invoiceDao()
        val repo = repository()
        val runner = TransactionRunner(dbProvider)
        runner.inTransaction {
            repeat(123) { dao.insert(invoiceEntity("page-$it", "PAGE-$it")) }
        }
        suspend fun verify(expected: List<String>) {
            val source = repo.invoicePagingSource(SEED_ID, "", null)
            suspend fun load(params: PagingSource.LoadParams<Int>) =
                source.load(params) as PagingSource.LoadResult.Page<Int, InvoiceListRow>
            val first = load(PagingSource.LoadParams.Refresh(null, 60, false))
            val retained = load(PagingSource.LoadParams.Append(first.nextKey!!, 17, false))
            val last = load(PagingSource.LoadParams.Append(retained.nextKey!!, 23, false))
            fun key(pages: List<PagingSource.LoadResult.Page<Int, InvoiceListRow>>, anchor: Int, initial: Int) =
                source.getRefreshKey(PagingState(pages, anchor, PagingConfig(20, initialLoadSize = initial,
                    enablePlaceholders = false), 0))
            assertThat(key(listOf(first), 7, 20)).isEqualTo(0)
            val pages = listOf(retained, last)
            assertThat(key(pages, 7, 20)).isEqualTo(60)
            val start = key(pages, 25, 60)
            assertThat(start).isEqualTo(60)
            val middle = load(PagingSource.LoadParams.Refresh(start, 60, false))
            val left = load(PagingSource.LoadParams.Prepend(middle.prevKey!!, 37, false))
            val head = load(PagingSource.LoadParams.Prepend(left.prevKey!!, 41, false))
            val tail = load(PagingSource.LoadParams.Append(middle.nextKey!!, 11, false))
            assertThat(head.prevKey).isNull()
            assertThat(tail.nextKey).isNull()
            assertThat((head.data + left.data + middle.data + tail.data).map { it.id })
                .containsExactlyElementsIn(expected).inOrder()
        }
        val original = dao.listForListQuery(SEED_ID, null, null)
        verify(original.map { it.id })
        runner.inTransaction {
            val base = java.time.LocalDate.of(2026, 1, 1)
            original.forEachIndexed { i, row ->
                dao.update(row.copy(invoiceDate = base.plusDays(i.toLong()).toString()))
            }
        }
        val reversed = dao.listForListQuery(SEED_ID, null, null).map { it.id }
        assertThat(reversed).containsExactlyElementsIn(original.map { it.id }.reversed()).inOrder()
        verify(reversed)
        for (remaining in listOf(37, 0)) {
            runner.inTransaction { reversed.drop(remaining).forEach { dao.deleteById(SEED_ID, it) } }
            val source = repo.invoicePagingSource(SEED_ID, "", null)
            val page = source.load(PagingSource.LoadParams.Refresh(60, 60, false))
                as PagingSource.LoadResult.Page<Int, InvoiceListRow>
            assertThat(page.data.map { it.id }).containsExactlyElementsIn(reversed.take(remaining)).inOrder()
            assertThat(page.prevKey).isNull()
            assertThat(page.nextKey).isNull()
        }
    }

    @Test
    fun concurrentInsertAllowsOnlyOldSnapshotOrInvalid(): Unit = runBlocking {
        seedFourInvoices()
        val repo = repository()
        val dao = db.invoiceDao()
        val source = repo.invoicePagingSource(SEED_ID, "", null)
        val old = dao.listForListQuery(SEED_ID, null, null)
        source.load(PagingSource.LoadParams.Refresh<Int>(null, 2, false))
        val writer = async(Dispatchers.IO) { dao.insert(invoiceEntity("new", "NEW", date = "2027-01-01")) }
        val race = source.load(PagingSource.LoadParams.Append(2, 2, false))
        writer.await()
        if (race is PagingSource.LoadResult.Page) {
            assertThat(race.data.map { it.id }).containsExactlyElementsIn(old.drop(2).map { it.id }).inOrder()
            assertThat(race.itemsAfter).isEqualTo(0)
        } else {
            assertThat(race).isInstanceOf(PagingSource.LoadResult.Invalid::class.java)
        }
        assertThat(source.load(PagingSource.LoadParams.Append(4, 2, false)))
            .isInstanceOf(PagingSource.LoadResult.Invalid::class.java)
        val fresh = loadAllPages(repo.invoicePagingSource(SEED_ID, "", null), 2).flatten()
        assertThat(fresh.map { it.id }).containsExactlyElementsIn(
            dao.listForListQuery(SEED_ID, null, null).map { it.id },
        ).inOrder()
    }

    @Test
    fun lineOnlyWriteInvalidatesSearchAndPrependStopsAtRefreshBoundary(): Unit = runBlocking {
        seedFourInvoices()
        val repo = repository()
        val ordered = db.invoiceDao().listForListQuery(SEED_ID, null, null)
        val source = repo.invoicePagingSource(SEED_ID, "", null)
        val middle = source.load(PagingSource.LoadParams.Refresh(1, 3, false))
            as PagingSource.LoadResult.Page<Int, InvoiceListRow>
        val previous = source.load(PagingSource.LoadParams.Prepend(middle.prevKey!!, 2, false))
            as PagingSource.LoadResult.Page<Int, InvoiceListRow>
        assertThat(previous.data.single().id).isEqualTo(ordered.first().id)
        assertThat(previous.itemsAfter).isEqualTo(3)
        val search = repo.invoicePagingSource(SEED_ID, "uniquefixture", null)
        assertThat(loadAll(search)).isEmpty()
        db.invoiceLineDao().insertAll(listOf(
            lineEntity("extra-line", ordered.first().id, 99).copy(description = "uniquefixture"),
        ))
        assertThat(search.load(PagingSource.LoadParams.Refresh<Int>(null, 2, false)))
            .isInstanceOf(PagingSource.LoadResult.Invalid::class.java)
        assertThat(loadAll(repo.invoicePagingSource(SEED_ID, "uniquefixture", null)).single().id)
            .isEqualTo(ordered.first().id)
    }

    @Test
    fun balancedReorderRejectsOldOffsetAndFreshPagesEndExactly(): Unit = runBlocking {
        seedFourInvoices()
        val dao = db.invoiceDao()
        val before = dao.listForListQuery(SEED_ID, null, null)
        val repo = repository()
        val source = repo.invoicePagingSource(SEED_ID, "", null)
        val first = source.load(PagingSource.LoadParams.Refresh<Int>(null, 2, false))
            as PagingSource.LoadResult.Page<Int, InvoiceListRow>
        assertThat(first.data.map { it.id }).containsExactlyElementsIn(before.take(2).map { it.id }).inOrder()
        assertThat(first.itemsAfter).isEqualTo(2)
        dao.update(before.last().copy(invoiceDate = "2026-02-01"))
        val next = source.load(PagingSource.LoadParams.Append(first.nextKey!!, 2, false))
        assertThat(next).isInstanceOf(PagingSource.LoadResult.Invalid::class.java)
        val after = dao.listForListQuery(SEED_ID, null, null)
        assertThat(after.first().id).isEqualTo(before.last().id)
        val pages = loadAllPages(repo.invoicePagingSource(SEED_ID, "", null), 2)
        assertThat(pages.map { it.size }).containsExactly(2, 2)
        assertThat(pages.flatten().map { it.id }).containsExactlyElementsIn(after.map { it.id }).inOrder()
    }

    @Test
    fun listPagingOrdersByDateDescIdDescAndPages(): Unit = runBlocking {
        seedFourInvoices()
        val repository = repository()

        val pages = loadAllPages(repository.invoicePagingSource(SEED_ID, "", null), loadSize = 3)

        assertThat(pages.map { it.size }).containsExactly(3, 1).inOrder()
        val rows = pages.flatten()
        assertThat(rows.map { it.invoiceDateIso })
            .containsExactly("2026-01-15", "2026-01-15", "2026-01-12", "2026-01-10").inOrder()
        // Same-date tiebreak is id DESC (web useInvoices order).
        assertThat(rows[0].id > rows[1].id).isTrue()
        val unpaid = rows.single { it.invoiceNo.contains("20260115") && it.paymentStatus == PaymentStatus.UNPAID }
        assertThat(unpaid.buyerName).isEqualTo("Bikram Shah")
        assertThat(unpaid.grandTotalPaise).isEqualTo(10_000L)
        assertThat(unpaid.amountPaidPaise).isEqualTo(0L)
        assertThat(unpaid.balanceDuePaise).isEqualTo(10_000L)
    }

    @Test
    fun listSearchMatchesWebSearchTextFieldsCaseInsensitively(): Unit = runBlocking {
        seedFourInvoices()
        val repository = repository()

        // buyer_name substring, case-insensitive, date DESC order.
        val asha = loadAll(repository.invoicePagingSource(SEED_ID, "ASHA", null))
        assertThat(asha.map { it.invoiceDateIso })
            .containsExactly("2026-01-12", "2026-01-10").inOrder()

        // Line description is part of web search_text (mig 00055).
        val brass = loadAll(repository.invoicePagingSource(SEED_ID, "brass lamp", null))
        assertThat(brass.map { it.invoiceDateIso })
            .containsExactly("2026-01-12", "2026-01-10").inOrder()

        // buyer_contact is part of search_text.
        val contact = loadAll(repository.invoicePagingSource(SEED_ID, "9000000001", null))
        assertThat(contact).hasSize(1)
        assertThat(contact[0].invoiceDateIso).isEqualTo("2026-01-10")

        // invoice_no substring (date segment of the number).
        val byNumber = loadAll(repository.invoicePagingSource(SEED_ID, "20260115", null))
        assertThat(byNumber).hasSize(2)

        val noMatch = loadAll(repository.invoicePagingSource(SEED_ID, "zzzznope", null))
        assertThat(noMatch).isEmpty()
    }

    @Test
    fun listStatusFilterUsesDerivedStatus(): Unit = runBlocking {
        seedFourInvoices()
        val repository = repository()

        val paid = loadAll(repository.invoicePagingSource(SEED_ID, "", PaymentStatus.PAID))
        assertThat(paid.map { it.invoiceDateIso })
            .containsExactly("2026-01-15", "2026-01-10").inOrder()
        assertThat(paid.all { it.paymentStatus == PaymentStatus.PAID }).isTrue()

        val partial = loadAll(repository.invoicePagingSource(SEED_ID, "", PaymentStatus.PARTIAL))
        assertThat(partial).hasSize(1)
        assertThat(partial[0].invoiceDateIso).isEqualTo("2026-01-12")
        assertThat(partial[0].balanceDuePaise).isEqualTo(6_000L)

        val unpaid = loadAll(repository.invoicePagingSource(SEED_ID, "", PaymentStatus.UNPAID))
        assertThat(unpaid).hasSize(1)
        assertThat(unpaid[0].buyerName).isEqualTo("Bikram Shah")
    }

    // ---------- detail ----------

    @Test
    fun detailRoundTripsSnapshotLinesOrderedAndSerialsGrouped(): Unit = runBlocking {
        seedCompanyAndCatalog(stockMilli = 5_000L)
        val repository = repository()
        val saved = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "detail-1", amountPaidPaise = 28_600L,
                buyer = buyer(
                    name = "Meera Nair", phone = "9000000002", address = "44 Residency Rd",
                    gstin = "29AAAAA0000A1Z5", stateName = "Karnataka", stateCode = "29",
                ),
                lines = listOf(
                    line(
                        quantity = 2, rateInclusivePaise = 11_800L, gstRatePercent = 18,
                        modelNo = "M1", serials = listOf("SN-2", "SN-1"),
                    ),
                    line(
                        itemId = null, description = "Installation", quantity = 1,
                        rateInclusivePaise = 5_000L, gstRatePercent = 0, hsnSac = "9987",
                        isStockTracked = false, isService = true,
                        serviceNote = "On-site installation",
                    ),
                ),
            ),
        ) as InvoiceResult.Success

        val detail = repository.invoiceById(SEED_ID, saved.invoiceId)

        assertThat(detail).isNotNull()
        detail!!
        assertThat(detail.invoice.id).isEqualTo(saved.invoiceId)
        assertThat(detail.invoice.invoiceNo).isEqualTo("INV/20260115/001")
        assertThat(detail.invoice.invoiceDateIso).isEqualTo("2026-01-15")
        assertThat(detail.invoice.buyerName).isEqualTo("Meera Nair")
        assertThat(detail.invoice.grandTotalPaise).isEqualTo(28_600L)
        assertThat(detail.invoice.amountPaidPaise).isEqualTo(28_600L)
        assertThat(detail.invoice.balanceDuePaise).isEqualTo(0L)
        assertThat(detail.invoice.paymentStatus).isEqualTo(PaymentStatus.PAID)
        assertThat(detail.buyer.name).isEqualTo("Meera Nair")
        assertThat(detail.buyer.phone).isEqualTo("9000000002")
        assertThat(detail.buyer.address).isEqualTo("44 Residency Rd")
        assertThat(detail.buyer.gstin).isEqualTo("29AAAAA0000A1Z5")
        assertThat(detail.buyer.stateName).isEqualTo("Karnataka")
        assertThat(detail.buyer.stateCode).isEqualTo("29")
        assertThat(detail.buyer.placeOfSupplyName).isEqualTo("Karnataka")
        assertThat(detail.paymentTerms).isEqualTo("Cash / UPI")
        assertThat(detail.taxableSubtotalPaise).isEqualTo(25_000L)
        assertThat(detail.cgstTotalPaise).isEqualTo(0L)
        assertThat(detail.sgstTotalPaise).isEqualTo(0L)
        assertThat(detail.igstTotalPaise).isEqualTo(3_600L)
        assertThat(detail.roundOffPaise).isEqualTo(0L)
        assertThat(detail.partyId).isNotNull()
        assertThat(detail.sellerName).isEqualTo("Seed Traders")
        assertThat(detail.sellerGstin).isEqualTo("19AAAAA0000A1Z5")
        assertThat(detail.sellerAddressLines)
            .containsExactly("1 MG Road", "Kolkata", "West Bengal", "700001").inOrder()
        assertThat(detail.sellerStateName).isEqualTo("West Bengal")

        assertThat(detail.lines.map { it.position }).containsExactly(1, 2).inOrder()
        val first = detail.lines[0]
        assertThat(first.itemId).isEqualTo("item-1")
        assertThat(first.description).isEqualTo("Widget")
        assertThat(first.modelNo).isEqualTo("M1")
        assertThat(first.hsnSac).isEqualTo("8528")
        assertThat(first.quantityMilli).isEqualTo(2_000L)
        assertThat(first.unit).isEqualTo("Nos")
        assertThat(first.rateInclusivePaise).isEqualTo(11_800L)
        assertThat(first.gstRatePercent).isEqualTo(18)
        assertThat(first.discountBps).isEqualTo(0)
        assertThat(first.taxableAmountPaise).isEqualTo(20_000L)
        assertThat(first.cgstAmountPaise).isEqualTo(0L)
        assertThat(first.sgstAmountPaise).isEqualTo(0L)
        assertThat(first.igstAmountPaise).isEqualTo(3_600L)
        assertThat(first.lineTotalPaise).isEqualTo(23_600L)
        assertThat(first.serials).containsExactly("SN-2", "SN-1").inOrder()
        assertThat(first.isStockTracked).isTrue()
        assertThat(first.serviceNote).isNull()
        val second = detail.lines[1]
        assertThat(second.itemId).isNull()
        assertThat(second.serials).isEmpty()
        assertThat(second.isStockTracked).isFalse()
        assertThat(second.serviceNote).isEqualTo("On-site installation")

        // Company-scoped: another company / unknown id see nothing.
        assertThat(repository.invoiceById("other-company", saved.invoiceId)).isNull()
        assertThat(repository.invoiceById(SEED_ID, "no-such-invoice")).isNull()
    }

    // ---------- customer invoices ----------

    @Test
    fun customerInvoicesUsesLinkedOrUnlinkedNameKeyPredicateNewestFirst(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.companyDao().insert(seedCompany().copy(id = "company-2", name = "Other Traders"))
        db.partyDao().insert(party(id = "cust-1", name = "Asha Rao"))
        db.partyDao().insert(party(id = "cust-2", name = "Other Person"))
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-linked", invoiceNo = "INV/20260112/001", date = "2026-01-12",
                buyerName = "Asha R.", buyerNameKey = "asha r.", partyId = "cust-1",
            ),
        )
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-name-match", invoiceNo = "INV/20260113/001", date = "2026-01-13",
                buyerName = "asha RAO", buyerNameKey = "asha rao", partyId = null,
            ),
        )
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-other-name", invoiceNo = "INV/20260114/001", date = "2026-01-14",
                buyerName = "Someone Else", buyerNameKey = "someone else", partyId = null,
            ),
        )
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-other-party", invoiceNo = "INV/20260115/001", date = "2026-01-15",
                buyerName = "Asha Rao", buyerNameKey = "asha rao", partyId = "cust-2",
            ),
        )
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-other-company", companyId = "company-2",
                invoiceNo = "INV/20260116/001", date = "2026-01-16",
                buyerName = "Asha Rao", buyerNameKey = "asha rao", partyId = null,
            ),
        )
        val repository = repository()

        val rows = repository.customerInvoices(SEED_ID, "cust-1")
        assertThat(repository.customerInvoices(SEED_ID, "cust-1", limit = 1)).isEqualTo(rows.take(1))

        assertThat(rows.map { it.id })
            .containsExactly("inv-name-match", "inv-linked").inOrder()
        assertThat(repository.customerInvoices(SEED_ID, "no-such-party")).isEmpty()
    }

    // ---------- serial ordering (Task 2 minor) ----------

    @Test
    fun serialDaoOrdersByLinePositionThenCaptureOrder(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.invoiceDao().insert(invoiceEntity(id = "inv-s", invoiceNo = "INV/S/1"))
        db.invoiceLineDao().insertAll(
            listOf(
                lineEntity(id = "line-pos2", invoiceId = "inv-s", position = 2),
                lineEntity(id = "line-pos1", invoiceId = "inv-s", position = 1),
            ),
        )
        // Capture order interleaved across lines; rowid preserves it
        // per line. UUID/alphabetical orderings would differ.
        db.invoiceSerialDao().insertAll(
            listOf(
                serialEntity(id = "s-1", lineId = "line-pos2", serial = "M-1"),
                serialEntity(id = "s-2", lineId = "line-pos1", serial = "Z-9"),
                serialEntity(id = "s-3", lineId = "line-pos1", serial = "A-1"),
            ),
        )

        val serials = db.invoiceSerialDao().listForInvoice(SEED_ID, "inv-s")

        assertThat(serials.map { it.serialNumber })
            .containsExactly("Z-9", "A-1", "M-1").inOrder()
    }

    // ---------- drafts ----------

    @Test
    fun draftUpsertObserveDeletePreservesIdAndKeyAcrossUpserts(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val firstId = repository.upsertDraft(SEED_ID, "key-A", "payload-v1")
        val observed = repository.observeDraft(SEED_ID).first()
        assertThat(observed).isNotNull()
        assertThat(observed!!.id).isEqualTo(firstId)
        assertThat(observed.idempotencyKey).isEqualTo("key-A")
        assertThat(observed.payloadJson).isEqualTo("payload-v1")
        assertThat(observed.rowVersion).isEqualTo(1L)

        clock.now = NOW + 5_000L
        val secondId = repository.upsertDraft(SEED_ID, "key-B", "payload-v2")
        assertThat(secondId).isEqualTo(firstId)
        val updated = repository.observeDraft(SEED_ID).first()
        assertThat(updated).isNotNull()
        assertThat(updated!!.idempotencyKey).isEqualTo("key-A")
        assertThat(updated.payloadJson).isEqualTo("payload-v2")
        assertThat(updated.createdAt).isEqualTo(NOW)
        assertThat(updated.updatedAt).isEqualTo(NOW + 5_000L)
        assertThat(updated.rowVersion).isEqualTo(2L)

        repository.deleteDraft(SEED_ID)
        assertThat(repository.observeDraft(SEED_ID).first()).isNull()
        assertThat(db.invoiceDraftDao().getForCompany(SEED_ID)).isNull()
    }

    @Test
    fun draftRotateKeyUpdatesColumnAndPayloadAtomically(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val firstId = repository.upsertDraft(SEED_ID, "key-A", draftPayload("key-A"))
        clock.now = NOW + 5_000L
        val rotatedId = repository.rotateDraftKey(SEED_ID, "key-B", draftPayload("key-B"))
        assertThat(rotatedId).isEqualTo(firstId)
        val rotated = repository.observeDraft(SEED_ID).first()
        assertThat(rotated).isNotNull()
        assertThat(rotated!!.idempotencyKey).isEqualTo("key-B")
        assertThat(rotated.payloadJson).isEqualTo(draftPayload("key-B"))
        assertThat(rotated.createdAt).isEqualTo(NOW)
        assertThat(rotated.updatedAt).isEqualTo(NOW + 5_000L)
        assertThat(rotated.rowVersion).isEqualTo(2L)

        // Ordinary autosave after rotation preserves the rotated column key.
        repository.upsertDraft(SEED_ID, "key-B", draftPayload("key-B"))
        val afterUpsert = repository.observeDraft(SEED_ID).first()
        assertThat(afterUpsert!!.idempotencyKey).isEqualTo("key-B")
        assertThat(afterUpsert.rowVersion).isEqualTo(3L)

        // Rotation with no draft row seeds one with the new key.
        repository.deleteDraft(SEED_ID)
        repository.rotateDraftKey(SEED_ID, "key-C", draftPayload("key-C"))
        val seeded = repository.observeDraft(SEED_ID).first()
        assertThat(seeded).isNotNull()
        assertThat(seeded!!.idempotencyKey).isEqualTo("key-C")
        assertThat(seeded.payloadJson).isEqualTo(draftPayload("key-C"))
        assertThat(seeded.rowVersion).isEqualTo(1L)
    }

    private fun draftPayload(key: String): String =
        "{\"version\":1,\"idempotencyKey\":\"" + key + "\"}"

    // ---------- fixtures ----------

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
    ): InvoiceRepository = InvoiceRepository(
        transactionRunner = TransactionRunner(dbProvider),
        invoiceDao = db.invoiceDao(),
        invoiceLineDao = db.invoiceLineDao(),
        invoiceSerialDao = db.invoiceSerialDao(),
        invoiceDraftDao = db.invoiceDraftDao(),
        partyDao = db.partyDao(),
        outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        clock = clock,
        permissionAllows = permissionAllows,
    )

    private suspend fun seedFourInvoices() {
        db.companyDao().insert(seedCompany())
        val repository = repository()
        fun manualLine(desc: String) = line(
            itemId = null, description = desc, quantity = 1, rateInclusivePaise = 10_000L,
            gstRatePercent = 0, isStockTracked = false,
        )
        val a = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "list-a", date = "2026-01-10", amountPaidPaise = 10_000L,
                buyer = buyer(name = "Asha Rao", phone = "9000000001"),
                lines = listOf(manualLine("Brass Lamp")),
            ),
        )
        assertThat(a).isInstanceOf(InvoiceResult.Success::class.java)
        val b = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "list-b", date = "2026-01-15", amountPaidPaise = 0L,
                buyer = buyer(name = "Bikram Shah"),
                lines = listOf(manualLine("Ceiling Fan")),
            ),
        )
        assertThat(b).isInstanceOf(InvoiceResult.Success::class.java)
        val c = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "list-c", date = "2026-01-15", amountPaidPaise = 10_000L,
                buyer = buyer(name = "Cyrus M"),
                lines = listOf(manualLine("Desk Mat")),
            ),
        )
        assertThat(c).isInstanceOf(InvoiceResult.Success::class.java)
        val d = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "list-d", date = "2026-01-12", amountPaidPaise = 4_000L,
                buyer = buyer(name = "Asha Rao"),
                lines = listOf(manualLine("Brass Lamp")),
            ),
        )
        assertThat(d).isInstanceOf(InvoiceResult.Success::class.java)
    }

    private suspend fun loadAllPages(
        source: PagingSource<Int, InvoiceListRow>,
        loadSize: Int,
    ): List<List<InvoiceListRow>> {
        val pages = mutableListOf<List<InvoiceListRow>>()
        var key: Int? = null
        while (true) {
            val result = source.load(
                PagingSource.LoadParams.Refresh(key = key, loadSize = loadSize, placeholdersEnabled = false),
            )
            assertThat(result).isInstanceOf(PagingSource.LoadResult.Page::class.java)
            val page = result as PagingSource.LoadResult.Page<Int, InvoiceListRow>
            pages.add(page.data)
            key = page.nextKey ?: break
        }
        return pages
    }

    private suspend fun loadAll(source: PagingSource<Int, InvoiceListRow>): List<InvoiceListRow> =
        loadAllPages(source, loadSize = 50).flatten()

    private fun buyer(
        name: String,
        phone: String = "",
        address: String = "",
        gstin: String = "",
        stateName: String = "",
        stateCode: String = "",
        placeOfSupplyName: String = "",
        placeOfSupplyCode: String = "",
    ): InvoiceBuyerInput = InvoiceBuyerInput(
        name = name, phone = phone, address = address, gstin = gstin,
        stateName = stateName, stateCode = stateCode,
        placeOfSupplyName = placeOfSupplyName, placeOfSupplyCode = placeOfSupplyCode,
    )

    private fun line(
        itemId: String? = "item-1",
        description: String = "Widget",
        modelNo: String? = null,
        hsnSac: String? = "8528",
        quantity: Int = 1,
        unit: String = "Nos",
        rateInclusivePaise: Long = 10_000L,
        gstRatePercent: Int = 0,
        discountBps: Int = 0,
        serials: List<String> = emptyList(),
        isStockTracked: Boolean = true,
        isService: Boolean = false,
        serviceNote: String? = null,
    ): InvoiceLineInput = InvoiceLineInput(
        itemId = itemId, description = description, modelNo = modelNo, hsnSac = hsnSac,
        quantity = quantity, unit = unit, rateInclusivePaise = rateInclusivePaise,
        gstRatePercent = gstRatePercent, discountBps = discountBps, serials = serials,
        isStockTracked = isStockTracked, isService = isService, serviceNote = serviceNote,
    )

    private fun saveInput(
        key: String = "key-1",
        draftId: String? = null,
        date: String = "2026-01-15",
        manualInvoiceNo: String? = null,
        paymentTerms: String = "Cash / UPI",
        amountPaidPaise: Long,
        buyer: InvoiceBuyerInput,
        selectedPartyId: String? = null,
        lines: List<InvoiceLineInput>,
    ): InvoiceSaveInput = InvoiceSaveInput(
        draftId = draftId, idempotencyKey = key, invoiceDateIso = date,
        manualInvoiceNo = manualInvoiceNo, paymentTerms = paymentTerms,
        amountPaidPaise = amountPaidPaise, buyer = buyer,
        selectedPartyId = selectedPartyId, lines = lines,
    )

    private fun invoiceEntity(
        id: String,
        invoiceNo: String,
        companyId: String = SEED_ID,
        date: String = "2026-01-15",
        buyerName: String = "Fixture Buyer",
        buyerNameKey: String = "fixture buyer",
        partyId: String? = null,
        source: String = "app",
        grandTotalPaise: Long = 10_000L,
        amountPaidPaise: Long = 10_000L,
    ): InvoiceEntity = InvoiceEntity(
        id = id, companyId = companyId, invoiceNo = invoiceNo, invoiceDate = date,
        buyerName = buyerName, buyerNameKey = buyerNameKey, buyerContact = null,
        buyerAddress = null, buyerGstin = null, buyerState = null, buyerStateCode = null,
        placeOfSupply = null, placeOfSupplyCode = null, paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = grandTotalPaise, cgstTotalPaise = 0L, sgstTotalPaise = 0L,
        igstTotalPaise = 0L, grandTotalPaise = grandTotalPaise, roundOffPaise = 0L,
        amountPaidPaise = amountPaidPaise, partyId = partyId,
        sellerName = "Seed Traders", sellerGstin = null, sellerAddressLine1 = null,
        sellerAddressLine2 = null, sellerCity = null, sellerState = null,
        sellerStateCode = null, sellerPincode = null, sellerPhone = null, sellerEmail = null,
        sellerBankName = null, sellerBankAccountHolder = null, sellerBankAccountNumber = null,
        sellerBankBranch = null, sellerBankIfsc = null, voucherId = null,
        idempotencyKey = "fixture-$id", payloadFingerprint = "fp-$id", source = source,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun lineEntity(
        id: String,
        invoiceId: String,
        position: Int,
        companyId: String = SEED_ID,
    ): InvoiceLineEntity = InvoiceLineEntity(
        id = id, companyId = companyId, invoiceId = invoiceId, itemId = null,
        position = position, description = "Fixture line", modelNo = null, hsnSac = null,
        quantityMilli = 1_000L, unit = "Nos", rateInclusivePaise = 10_000L,
        gstRatePercent = 0, discountBps = 0, taxableAmountPaise = 10_000L,
        cgstAmountPaise = 0L, sgstAmountPaise = 0L, igstAmountPaise = 0L,
        lineTotalPaise = 10_000L, serialNo = "", isStockTracked = false, serviceNote = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun serialEntity(
        id: String,
        lineId: String,
        serial: String,
        invoiceId: String = "inv-s",
        companyId: String = SEED_ID,
    ): InvoiceSerialEntity = InvoiceSerialEntity(
        id = id, companyId = companyId, invoiceId = invoiceId, invoiceLineId = lineId,
        serialNumber = serial, serialNormalized = serial.uppercase(),
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private suspend fun seedCompanyAndCatalog(stockMilli: Long) {
        db.companyDao().insert(seedCompany())
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-1", companyId = SEED_ID, name = "Grocery", slug = "grocery",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        db.stockItemDao().insert(
            StockItemEntity(
                id = "item-1", companyId = SEED_ID, sku = "SKU-1", barcode = null,
                barcodeKey = null, name = "Widget", brand = null, modelNo = null,
                categoryId = "cat-1", sourceName = "Widget", hsnSac = "8528", gstRateBp = 0L,
                unit = "Nos", currentStockMilli = stockMilli, reorderPointMilli = 0L,
                costPricePaise = 0L, sellingPricePaise = 10_000L, supplierId = null,
                status = "active", isStockTracked = true, attributesJson = "{}", presetKey = null,
                modelNoNotApplicable = false, needsReview = false, tallyGuid = null,
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
    }

    private fun seedCompany(): CompanyEntity = CompanyEntity(
        id = SEED_ID, name = "Seed Traders", gstin = "19AAAAA0000A1Z5", phone = "9000000000",
        email = null, addressLine1 = "1 MG Road", addressLine2 = null, city = "Kolkata",
        state = "West Bengal", stateCode = "19", pincode = "700001", invoicePrefix = "INV",
        bankName = "HDFC Bank", bankAccountHolder = "Seed Traders",
        bankAccountNumber = "123456789", bankBranch = "Park Street", bankIfsc = "HDFC0000001",
        shopType = "grocery", onboardingCompletedAt = 555L, cloudCompanyId = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun party(id: String, name: String): PartyEntity = PartyEntity(
        id = id, companyId = SEED_ID, name = name,
        nameKey = name.trim().lowercase(),
        partyType = "customer", parentGroup = "Sundry Debtors", balanceType = "Dr",
        phone = null, phoneNormalized = null, email = null, address = null, city = null,
        state = null, stateCode = null, gstin = null, openingBalancePaise = 0L,
        openingBalanceDate = null, openingBalanceNote = null, currentBalancePaise = 0L,
        contactPerson = null, notes = null, leadTimeDays = null, paymentTerms = null,
        minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun stockOf(itemId: String): Long = runBlocking {
        db.stockItemDao().getById(itemId)!!.currentStockMilli
    }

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
    }
}
