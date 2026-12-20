package com.shoppi.database

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShoppiDatabaseTest {

    private lateinit var context: Context
    private lateinit var db: ShoppiDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ShoppiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun companyInsertAndRead() = runBlocking {
        db.companyDao().insert(company(id = "company-1"))

        val stored = db.companyDao().getById("company-1")
        assertThat(stored).isNotNull()
        assertThat(stored!!.name).isEqualTo("Acme Traders")
        assertThat(stored.invoicePrefix).isEqualTo("A/")

        val observed = db.companyDao().observeById("company-1").first()
        assertThat(observed).isEqualTo(stored)
    }

    @Test
    fun duplicateUsernameRejectedCaseInsensitively(): Unit = runBlocking {
        db.companyDao().insert(company(id = "company-1"))
        db.localUserDao().insert(user(id = "user-1", companyId = "company-1", username = "Alice", email = "alice@example.com"))

        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                db.localUserDao().insert(
                    user(id = "user-2", companyId = "company-1", username = "ALICE", email = "other@example.com"),
                )
            }
        }
    }

    @Test
    fun duplicateEmailRejectedCaseInsensitively(): Unit = runBlocking {
        db.companyDao().insert(company(id = "company-1"))
        db.localUserDao().insert(user(id = "user-1", companyId = "company-1", username = "alice", email = "alice@example.com"))

        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                db.localUserDao().insert(
                    user(id = "user-2", companyId = "company-1", username = "bob", email = "ALICE@EXAMPLE.COM"),
                )
            }
        }
    }

    @Test
    fun foreignKeyRejectsUserWithoutCompany() {
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                db.localUserDao().insert(user(id = "user-1", companyId = "missing-company"))
            }
        }
    }

    @Test
    fun findByIdentifierMatchesUsernameOrEmailCaseInsensitively() = runBlocking {
        db.companyDao().insert(company(id = "company-1"))
        db.localUserDao().insert(user(id = "user-1", companyId = "company-1", username = "Alice", email = "alice@example.com"))

        assertThat(db.localUserDao().findByIdentifier("alice")?.id).isEqualTo("user-1")
        assertThat(db.localUserDao().findByIdentifier("ALICE@EXAMPLE.COM")?.id).isEqualTo("user-1")
        assertThat(db.localUserDao().findByIdentifier("nobody")).isNull()
    }

    @Test
    fun appSettingPutUpserts() = runBlocking {
        db.appSettingDao().put(AppSettingEntity(key = "device_id", value = "first", updatedAt = 1L))
        db.appSettingDao().put(AppSettingEntity(key = "device_id", value = "second", updatedAt = 2L))

        val stored = db.appSettingDao().getByKey("device_id")
        assertThat(stored?.value).isEqualTo("second")
        assertThat(stored?.updatedAt).isEqualTo(2L)
    }

    @Test
    fun syncStatePutAndGet() = runBlocking {
        assertThat(db.syncStateDao().getByKey("last_pull_cursor")).isNull()

        db.syncStateDao().put(SyncStateEntity(key = "last_pull_cursor", value = "cursor-1", updatedAt = 1L))
        db.syncStateDao().put(SyncStateEntity(key = "last_pull_cursor", value = "cursor-2", updatedAt = 2L))

        assertThat(db.syncStateDao().getByKey("last_pull_cursor")?.value).isEqualTo("cursor-2")
    }

    @Test
    fun outboxInsertPendingAndUpdateStatus(): Unit = runBlocking {
        db.syncOutboxDao().insert(outbox(opId = "op-1", createdAt = 2L))
        db.syncOutboxDao().insert(outbox(opId = "op-2", createdAt = 1L))
        db.syncOutboxDao().insert(outbox(opId = "op-3", createdAt = 3L, status = "SENT"))

        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending.map { it.opId }).containsExactly("op-2", "op-1").inOrder()

        assertThat(db.syncOutboxDao().pending(limit = 1).map { it.opId }).containsExactly("op-2")

        db.syncOutboxDao().updateStatus(opId = "op-2", status = "FAILED", error = "network")
        assertThat(db.syncOutboxDao().pending(limit = 10).map { it.opId }).containsExactly("op-1")
    }

    @Test
    fun outboxV11SchemaHasCompanyAttemptColumnsAndBothIndices(): Unit = runBlocking {
        val columns = mutableMapOf<String, Triple<String, Boolean, String?>>()
        db.query("PRAGMA table_info(sync_outbox)", arrayOf<Any?>()).use { cursor ->
            while (cursor.moveToNext()) {
                columns[cursor.getString(1)] = Triple(
                    cursor.getString(2),
                    cursor.getInt(3) == 1,
                    if (cursor.isNull(4)) null else cursor.getString(4),
                )
            }
        }
        assertThat(columns).containsEntry("company_id", Triple("TEXT", false, null))
        assertThat(columns).containsEntry("attempt_count", Triple("INTEGER", true, "0"))
        assertThat(columns).containsEntry("next_attempt_at", Triple("INTEGER", true, "0"))

        val indexNames = mutableListOf<String>()
        db.query("PRAGMA index_list(sync_outbox)", arrayOf<Any?>()).use { cursor ->
            while (cursor.moveToNext()) indexNames += cursor.getString(1)
        }
        fun indexColumns(name: String): List<String> {
            val cols = mutableListOf<String>()
            db.query("PRAGMA index_info('" + name + "')", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) cols += cursor.getString(2)
            }
            return cols
        }
        assertThat(indexNames).contains("index_sync_outbox_status_created_at")
        assertThat(indexNames).contains("index_sync_outbox_status_next_attempt_at")
        assertThat(indexColumns("index_sync_outbox_status_created_at"))
            .containsExactly("status", "created_at").inOrder()
        assertThat(indexColumns("index_sync_outbox_status_next_attempt_at"))
            .containsExactly("status", "next_attempt_at").inOrder()
    }

    @Test
    fun dueReturnsPendingInInsertionOrderPlusElapsedFailuresOnly(): Unit = runBlocking {
        val now = 1_000L
        // Same created_at for all PENDING rows: deterministic order must come
        // from SQLite rowid (insertion order), not the timestamp.
        db.syncOutboxDao().insert(outbox(opId = "op-a", createdAt = 500L))
        db.syncOutboxDao().insert(outbox(opId = "op-b", createdAt = 500L))
        db.syncOutboxDao().insert(outbox(opId = "op-c", createdAt = 500L))
        db.syncOutboxDao().insert(
            outbox(opId = "op-future", createdAt = 400L, status = "FAILED", nextAttemptAt = now + 1),
        )
        db.syncOutboxDao().insert(
            outbox(opId = "op-elapsed", createdAt = 400L, status = "FAILED", nextAttemptAt = now),
        )
        db.syncOutboxDao().insert(outbox(opId = "op-conflict", createdAt = 400L, status = "CONFLICT"))

        assertThat(db.syncOutboxDao().due(nowMillis = now, limit = 10).map { it.opId })
            .containsExactly("op-a", "op-b", "op-c", "op-elapsed").inOrder()
        assertThat(db.syncOutboxDao().due(nowMillis = now, limit = 2).map { it.opId })
            .containsExactly("op-a", "op-b").inOrder()
    }

    @Test
    fun ackMarkFailedAndMarkConflictPersistExactFields(): Unit = runBlocking {
        db.syncOutboxDao().insert(outbox(opId = "op-1", createdAt = 1L))
        db.syncOutboxDao().insert(outbox(opId = "op-2", createdAt = 2L))
        db.syncOutboxDao().insert(outbox(opId = "op-3", createdAt = 3L))

        db.syncOutboxDao().markFailed(
            opId = "op-1", attempt = 3, nextAttemptAt = 999L, error = "network down",
        )
        db.syncOutboxDao().markConflict(opId = "op-2", error = "server refused")

        val failed = db.syncOutboxDao().due(nowMillis = 1_000L, limit = 10).single { it.opId == "op-1" }
        assertThat(failed.status).isEqualTo("FAILED")
        assertThat(failed.attemptCount).isEqualTo(3)
        assertThat(failed.nextAttemptAt).isEqualTo(999L)
        assertThat(failed.error).isEqualTo("network down")

        assertThat(db.syncOutboxDao().conflicts().map { it.opId }).containsExactly("op-2")
        assertThat(db.syncOutboxDao().conflicts().single().error).isEqualTo("server refused")

        db.syncOutboxDao().ack(listOf("op-1", "op-missing"))
        val remaining = mutableListOf<String>()
        db.query("SELECT op_id FROM sync_outbox ORDER BY rowid", arrayOf<Any?>()).use { cursor ->
            while (cursor.moveToNext()) remaining += cursor.getString(0)
        }
        assertThat(remaining).containsExactly("op-2", "op-3").inOrder()
    }

    @Test
    fun countPendingAndPendingForEntityPinNonTerminalSemantics(): Unit = runBlocking {
        db.syncOutboxDao().insert(outbox(opId = "op-p", createdAt = 1L, entityId = "party-1"))
        db.syncOutboxDao().insert(
            outbox(opId = "op-f", createdAt = 2L, entityId = "party-1", status = "FAILED", nextAttemptAt = 9_999L),
        )
        db.syncOutboxDao().insert(outbox(opId = "op-c", createdAt = 3L, entityId = "party-1", status = "CONFLICT"))
        db.syncOutboxDao().insert(outbox(opId = "op-other", createdAt = 4L, entityId = "party-2"))

        // Count = all actionable work (PENDING + FAILED), including scheduled
        // future retries; CONFLICT rows are excluded.
        assertThat(db.syncOutboxDao().countPending()).isEqualTo(3)
        assertThat(db.syncOutboxDao().pendingForEntity("company", "party-1").map { it.opId })
            .containsExactly("op-p", "op-f").inOrder()
        assertThat(db.syncOutboxDao().pendingForEntity("company", "party-2").map { it.opId })
            .containsExactly("op-other")
        assertThat(db.syncOutboxDao().pendingForEntity("company", "missing")).isEmpty()
    }

    @Test
    fun encryptedFileDatabaseOpensAndReadsThroughFactory() {
        val name = "shoppi_encrypted_test_" + System.nanoTime() + ".db"
        val key = ByteArray(32) { (it + 1).toByte() }
        try {
            val encryptedDb = ShoppiDatabaseFactory.create(context, key, name)
            try {
                encryptedDb.query("PRAGMA journal_mode", null).use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getString(0)).isEqualTo("wal")
                }
                runBlocking {
                    encryptedDb.companyDao().insert(company(id = "company-1"))
                }
            } finally {
                encryptedDb.close()
            }

            val reopened = ShoppiDatabaseFactory.create(context, key, name)
            try {
                val stored = runBlocking { reopened.companyDao().getById("company-1") }
                assertThat(stored).isNotNull()
                assertThat(stored!!.name).isEqualTo("Acme Traders")
            } finally {
                reopened.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun countActiveAdminsCountsOnlyActiveAdminsCaseInsensitively() = runBlocking {
        db.companyDao().insert(company(id = "company-1"))
        db.localUserDao().insert(
            user(id = "user-admin-lower", companyId = "company-1", username = "admin1", email = "admin1@example.com", role = "admin"),
        )
        db.localUserDao().insert(
            user(id = "user-admin-upper", companyId = "company-1", username = "admin2", email = "admin2@example.com", role = "ADMIN"),
        )
        db.localUserDao().insert(
            user(id = "user-inventor", companyId = "company-1", username = "inventor1", email = "inventor1@example.com", role = "inventor"),
        )
        db.localUserDao().insert(
            user(
                id = "user-admin-inactive",
                companyId = "company-1",
                username = "admin3",
                email = "admin3@example.com",
                role = "admin",
                isActive = false,
            ),
        )
        db.localUserDao().insert(
            user(
                id = "user-admin-deleted",
                companyId = "company-1",
                username = "admin4",
                email = "admin4@example.com",
                role = "admin",
                deletedAt = 99L,
            ),
        )

        assertThat(db.localUserDao().countActiveAdmins("company-1")).isEqualTo(2)
    }

    @Test
    fun observeUsersReturnsCompanyUsersExcludingDeleted() = runBlocking {
        db.companyDao().insert(company(id = "company-1"))
        db.companyDao().insert(company(id = "company-2"))
        db.localUserDao().insert(
            user(id = "user-bob", companyId = "company-1", username = "bob", email = "bob@example.com", displayName = "Bob"),
        )
        db.localUserDao().insert(
            user(id = "user-alice", companyId = "company-1", username = "alice", email = "alice@example.com", displayName = "Alice"),
        )
        db.localUserDao().insert(
            user(
                id = "user-deleted",
                companyId = "company-1",
                username = "gone",
                email = "gone@example.com",
                displayName = "Aaron",
                deletedAt = 99L,
            ),
        )
        db.localUserDao().insert(
            user(id = "user-other-company", companyId = "company-2", username = "carol", email = "carol@example.com", displayName = "Carol"),
        )

        val observed = db.localUserDao().observeUsers("company-1").first()
        assertThat(observed.map { it.id }).containsExactly("user-alice", "user-bob").inOrder()
    }

    @Test
    fun userUpdateAppliesChanges() = runBlocking {
        db.companyDao().insert(company(id = "company-1"))
        val original = user(id = "user-1", companyId = "company-1")
        db.localUserDao().insert(original)

        db.localUserDao().update(
            original.copy(displayName = "Alice Updated", failedAttempts = 3, isActive = false),
        )

        val stored = db.localUserDao().findByIdentifier("alice")
        assertThat(stored?.displayName).isEqualTo("Alice Updated")
        assertThat(stored?.failedAttempts).isEqualTo(3)
        assertThat(stored?.isActive).isFalse()
    }

    @Test
    fun receiptInsertAllocationsAndReadsRoundTrip(): Unit = runBlocking {
        seedReceiptFixtures()
        val receipt = receipt(id = "receipt-1")
        db.receiptDao().insert(receipt)
        val opening = allocation(
            id = "alloc-opening",
            receiptId = "receipt-1",
            allocationType = "opening",
            invoiceId = null,
            invoiceNo = null,
            amountPaise = 50_000L,
        )
        val invoiceAlloc = allocation(
            id = "alloc-invoice",
            receiptId = "receipt-1",
            allocationType = "invoice",
            invoiceId = "invoice-1",
            invoiceNo = "A/0001",
            amountPaise = 30_000L,
        )
        db.receiptAllocationDao().insertAll(listOf(opening, invoiceAlloc))

        assertThat(db.receiptDao().getById("company-1", "receipt-1")).isEqualTo(receipt)
        assertThat(db.receiptDao().getById("company-2", "receipt-1")).isNull()
        assertThat(db.receiptDao().getById("company-1", "missing")).isNull()
        assertThat(db.receiptDao().getByIdempotencyKey("company-1", "idem-receipt-1")).isEqualTo(receipt)
        assertThat(db.receiptDao().getByIdempotencyKey("company-1", "missing")).isNull()
        assertThat(db.receiptDao().existsByReceiptNo("company-1", "RCPT/20260105/001")).isTrue()
        assertThat(db.receiptDao().existsByReceiptNo("company-1", "RCPT/20260105/999")).isFalse()
        assertThat(db.receiptDao().existsByReceiptNo("company-2", "RCPT/20260105/001")).isFalse()

        // Insertion order is preserved for receipt allocations.
        assertThat(db.receiptAllocationDao().listForReceipt("company-1", "receipt-1"))
            .containsExactly(opening, invoiceAlloc).inOrder()
        assertThat(db.receiptAllocationDao().listForInvoice("company-1", "invoice-1"))
            .containsExactly(invoiceAlloc)
        assertThat(db.receiptAllocationDao().countForInvoice("company-1", "invoice-1")).isEqualTo(1)
        assertThat(db.receiptAllocationDao().countForInvoice("company-1", "missing")).isEqualTo(0)
        assertThat(db.receiptAllocationDao().openingPaidPaise("company-1", "party-1")).isEqualTo(50_000L)
        assertThat(db.receiptAllocationDao().openingPaidPaise("company-1", "party-other")).isEqualTo(0L)
        assertThat(db.receiptAllocationDao().openingPaidPaise("company-2", "party-1")).isEqualTo(0L)

        db.receiptAllocationDao().deleteForReceipt("company-1", "receipt-1")
        assertThat(db.receiptAllocationDao().listForReceipt("company-1", "receipt-1")).isEmpty()
        assertThat(db.receiptAllocationDao().countForInvoice("company-1", "invoice-1")).isEqualTo(0)
        assertThat(db.receiptDao().getById("company-1", "receipt-1")).isEqualTo(receipt)
    }

    @Test
    fun duplicateReceiptNoRejectedPerCompany(): Unit = runBlocking {
        seedReceiptFixtures()
        db.receiptDao().insert(receipt(id = "receipt-1"))

        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                db.receiptDao().insert(
                    receipt(id = "receipt-2", idempotencyKey = "idem-receipt-2"),
                )
            }
        }

        // Same receipt_no is allowed for another company.
        db.receiptDao().insert(
            receipt(id = "receipt-other", companyId = "company-2", partyId = "party-2"),
        )
        assertThat(db.receiptDao().existsByReceiptNo("company-2", "RCPT/20260105/001")).isTrue()
    }

    @Test
    fun duplicateIdempotencyKeyRejectedPerCompany(): Unit = runBlocking {
        seedReceiptFixtures()
        db.receiptDao().insert(receipt(id = "receipt-1"))

        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                db.receiptDao().insert(
                    receipt(
                        id = "receipt-2",
                        receiptNo = "RCPT/20260105/002",
                    ),
                )
            }
        }

        // Same idempotency key is allowed for another company.
        db.receiptDao().insert(
            receipt(
                id = "receipt-other",
                companyId = "company-2",
                partyId = "party-2",
                receiptNo = "RCPT/20260105/002",
                idempotencyKey = "idem-receipt-1",
            ),
        )
    }

    @Test
    fun deletingReceiptRowCascadesAllocations(): Unit = runBlocking {
        seedReceiptFixtures()
        db.receiptDao().insert(receipt(id = "receipt-1"))
        db.receiptAllocationDao().insertAll(
            listOf(
                allocation(
                    id = "alloc-opening",
                    receiptId = "receipt-1",
                    allocationType = "opening",
                    invoiceId = null,
                    invoiceNo = null,
                    amountPaise = 50_000L,
                ),
                allocation(
                    id = "alloc-invoice",
                    receiptId = "receipt-1",
                    allocationType = "invoice",
                    invoiceId = "invoice-1",
                    invoiceNo = "A/0001",
                    amountPaise = 30_000L,
                ),
            ),
        )

        db.receiptDao().deleteById("company-1", "receipt-1")

        assertThat(db.receiptDao().getById("company-1", "receipt-1")).isNull()
        assertThat(db.receiptAllocationDao().listForReceipt("company-1", "receipt-1")).isEmpty()
        assertThat(db.receiptAllocationDao().listForInvoice("company-1", "invoice-1")).isEmpty()
        assertThat(db.receiptAllocationDao().countForInvoice("company-1", "invoice-1")).isEqualTo(0)
        assertThat(db.receiptAllocationDao().openingPaidPaise("company-1", "party-1")).isEqualTo(0L)
    }

    @Test
    fun openingPaidPaiseSumsLiveOpeningAllocationsOnly(): Unit = runBlocking {
        seedReceiptFixtures()
        db.receiptDao().insert(receipt(id = "receipt-1", idempotencyKey = "idem-1"))
        db.receiptDao().insert(
            receipt(
                id = "receipt-deleted",
                receiptNo = "RCPT/20260105/002",
                idempotencyKey = "idem-2",
                deletedAt = 99L,
            ),
        )
        db.receiptDao().insert(
            receipt(
                id = "receipt-alloc-deleted",
                receiptNo = "RCPT/20260105/003",
                idempotencyKey = "idem-3",
            ),
        )
        db.receiptAllocationDao().insertAll(
            listOf(
                allocation(
                    id = "alloc-live",
                    receiptId = "receipt-1",
                    allocationType = "opening",
                    invoiceId = null,
                    invoiceNo = null,
                    amountPaise = 40_000L,
                ),
                allocation(
                    id = "alloc-under-deleted-receipt",
                    receiptId = "receipt-deleted",
                    allocationType = "opening",
                    invoiceId = null,
                    invoiceNo = null,
                    amountPaise = 7_000L,
                ),
                allocation(
                    id = "alloc-deleted",
                    receiptId = "receipt-alloc-deleted",
                    allocationType = "opening",
                    invoiceId = null,
                    invoiceNo = null,
                    amountPaise = 9_000L,
                    deletedAt = 99L,
                ),
                allocation(
                    id = "alloc-invoice",
                    receiptId = "receipt-1",
                    allocationType = "invoice",
                    invoiceId = "invoice-1",
                    invoiceNo = "A/0001",
                    amountPaise = 11_000L,
                ),
            ),
        )

        assertThat(db.receiptAllocationDao().openingPaidPaise("company-1", "party-1")).isEqualTo(40_000L)
    }

    @Test
    fun receiptListForPageOrdersPagesAndMatchesEscapedPattern(): Unit = runBlocking {
        seedReceiptFixtures()
        db.receiptDao().insert(
            receipt(
                id = "receipt-1",
                receiptNo = "RCPT/20260102/002",
                receiptDate = "2026-01-02",
                partyName = "Acme Stores",
                idempotencyKey = "idem-1",
            ),
        )
        db.receiptDao().insert(
            receipt(
                id = "receipt-2",
                receiptNo = "RCPT/20260103/001",
                receiptDate = "2026-01-03",
                partyName = "Bravo Stores",
                idempotencyKey = "idem-2",
            ),
        )
        db.receiptDao().insert(
            receipt(
                id = "receipt-3",
                receiptNo = "RCPT/20260103/002",
                receiptDate = "2026-01-03",
                partyName = "Acme Traders",
                idempotencyKey = "idem-3",
            ),
        )
        db.receiptDao().insert(
            receipt(
                id = "receipt-4",
                receiptNo = "RCPT/20260101/001",
                receiptDate = "2026-01-01",
                partyName = "1000 Store",
                idempotencyKey = "idem-4",
            ),
        )
        db.receiptDao().insert(
            receipt(
                id = "receipt-5",
                receiptNo = "RCPT/20260101/002",
                receiptDate = "2026-01-01",
                partyName = "Sale 100% Offer",
                idempotencyKey = "idem-5",
            ),
        )

        // receipt_date DESC, receipt_no DESC.
        assertThat(
            db.receiptDao().listForPage("company-1", pattern = null, limit = 10, offset = 0).map { it.id },
        ).containsExactly("receipt-3", "receipt-2", "receipt-1", "receipt-5", "receipt-4").inOrder()
        assertThat(
            db.receiptDao().listForPage("company-1", pattern = null, limit = 2, offset = 0).map { it.id },
        ).containsExactly("receipt-3", "receipt-2").inOrder()
        assertThat(
            db.receiptDao().listForPage("company-1", pattern = null, limit = 2, offset = 4).map { it.id },
        ).containsExactly("receipt-4").inOrder()
        assertThat(db.receiptDao().countForQuery("company-1", pattern = null)).isEqualTo(5)

        // Case-insensitive substring over lower(receipt_no)/lower(party_name).
        assertThat(
            db.receiptDao().listForPage("company-1", pattern = "%acme%", limit = 10, offset = 0).map { it.id },
        ).containsExactly("receipt-3", "receipt-1").inOrder()
        assertThat(db.receiptDao().countForQuery("company-1", pattern = "%acme%")).isEqualTo(2)
        assertThat(db.receiptDao().countForQuery("company-1", pattern = "%missing%")).isEqualTo(0)

        // Caller-escaped LIKE: \% matches a literal percent sign only.
        assertThat(
            db.receiptDao().listForPage("company-1", pattern = "%100\\%%", limit = 10, offset = 0).map { it.id },
        ).containsExactly("receipt-5")
        assertThat(db.receiptDao().countForQuery("company-1", pattern = "%100\\%%")).isEqualTo(1)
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

    private fun user(
        id: String,
        companyId: String,
        username: String = "alice",
        email: String = "alice@example.com",
        displayName: String = "Alice",
        role: String = "admin",
        isActive: Boolean = true,
        deletedAt: Long? = null,
    ): LocalUserEntity = LocalUserEntity(
        id = id,
        companyId = companyId,
        username = username,
        email = email,
        displayName = displayName,
        role = role,
        passwordHash = "hash",
        passwordSalt = "salt",
        passwordParams = "params",
        isActive = isActive,
        failedAttempts = 0,
        lockedUntil = null,
        lastLoginAt = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )

    private fun outbox(
        opId: String,
        createdAt: Long,
        status: String = "PENDING",
        companyId: String? = null,
        attemptCount: Int = 0,
        nextAttemptAt: Long = 0L,
        entityId: String = "company-1",
    ): SyncOutboxEntity = SyncOutboxEntity(
        opId = opId,
        entityType = "company",
        entityId = entityId,
        opType = "UPSERT",
        payloadJson = "{}",
        baseRowVersion = null,
        createdAt = createdAt,
        status = status,
        error = null,
        companyId = companyId,
        attemptCount = attemptCount,
        nextAttemptAt = nextAttemptAt,
    )

    private suspend fun seedReceiptFixtures() {
        db.companyDao().insert(company(id = "company-1"))
        db.companyDao().insert(company(id = "company-2"))
        db.partyDao().insert(party(id = "party-1", companyId = "company-1", name = "Acme Stores"))
        db.partyDao().insert(party(id = "party-2", companyId = "company-2", name = "Other Stores"))
        db.invoiceDao().insert(invoice(id = "invoice-1", companyId = "company-1", partyId = "party-1"))
    }

    private fun party(id: String, companyId: String, name: String): PartyEntity = PartyEntity(
        id = id,
        companyId = companyId,
        name = name,
        nameKey = name.trim().lowercase(),
        partyType = "customer",
        parentGroup = "Sundry Debtors",
        balanceType = "Dr",
        phone = null,
        phoneNormalized = null,
        email = null,
        address = null,
        city = null,
        state = null,
        stateCode = null,
        gstin = null,
        openingBalancePaise = 0L,
        openingBalanceDate = null,
        openingBalanceNote = null,
        currentBalancePaise = 0L,
        contactPerson = null,
        notes = null,
        leadTimeDays = null,
        paymentTerms = null,
        minOrderQtyMilli = null,
        isActive = true,
        tallyGuid = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun invoice(id: String, companyId: String, partyId: String): InvoiceEntity = InvoiceEntity(
        id = id,
        companyId = companyId,
        invoiceNo = "A/0001",
        invoiceDate = "2026-01-03",
        buyerName = "Acme Stores",
        buyerNameKey = "acme stores",
        buyerContact = null,
        buyerAddress = null,
        buyerGstin = null,
        buyerState = null,
        buyerStateCode = null,
        placeOfSupply = null,
        placeOfSupplyCode = null,
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100_000L,
        cgstTotalPaise = 9_000L,
        sgstTotalPaise = 9_000L,
        igstTotalPaise = 0L,
        grandTotalPaise = 118_000L,
        roundOffPaise = 0L,
        amountPaidPaise = 18_000L,
        partyId = partyId,
        sellerName = "Acme Traders",
        sellerGstin = null,
        sellerAddressLine1 = null,
        sellerAddressLine2 = null,
        sellerCity = null,
        sellerState = null,
        sellerStateCode = null,
        sellerPincode = null,
        sellerPhone = null,
        sellerEmail = null,
        sellerBankName = null,
        sellerBankAccountHolder = null,
        sellerBankAccountNumber = null,
        sellerBankBranch = null,
        sellerBankIfsc = null,
        voucherId = null,
        idempotencyKey = "idem-invoice-1",
        payloadFingerprint = "fingerprint-1",
        source = "app",
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun receipt(
        id: String,
        companyId: String = "company-1",
        partyId: String = "party-1",
        receiptNo: String = "RCPT/20260105/001",
        receiptDate: String = "2026-01-05",
        partyName: String = "Acme Stores",
        idempotencyKey: String = "idem-receipt-1",
        deletedAt: Long? = null,
    ): ReceiptEntity = ReceiptEntity(
        id = id,
        companyId = companyId,
        receiptNo = receiptNo,
        receiptDate = receiptDate,
        partyId = partyId,
        partyName = partyName,
        partyPhone = null,
        amountPaise = 80_000L,
        paymentMode = "Cash",
        note = null,
        idempotencyKey = idempotencyKey,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )

    private fun allocation(
        id: String,
        receiptId: String,
        allocationType: String,
        invoiceId: String?,
        invoiceNo: String?,
        amountPaise: Long,
        companyId: String = "company-1",
        deletedAt: Long? = null,
    ): ReceiptAllocationEntity = ReceiptAllocationEntity(
        id = id,
        companyId = companyId,
        receiptId = receiptId,
        invoiceId = invoiceId,
        allocationType = allocationType,
        invoiceNo = invoiceNo,
        amountPaise = amountPaise,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )
}
