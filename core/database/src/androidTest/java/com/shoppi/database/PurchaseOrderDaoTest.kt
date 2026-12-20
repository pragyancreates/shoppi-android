package com.shoppi.database

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.PurchaseOrderReceiptEntity
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity
import com.shoppi.database.entity.VoucherEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Schema-v8 purchase-order DAO tests. The fixture is a real SQLCipher
 * file database opened through [ShoppiDatabaseFactory] (same
 * encrypted-provider pattern as VoucherDaoTest, M15 R3), so the
 * shipped journal mode, migrations and encryption path are exercised.
 */
@RunWith(AndroidJUnit4::class)
class PurchaseOrderDaoTest {

    private lateinit var context: Context
    private lateinit var dbName: String
    private lateinit var db: ShoppiDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbName = "shoppi_po_dao_test_" + System.nanoTime() + ".db"
        db = ShoppiDatabaseFactory.create(context, KEY, dbName)
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun insertHeaderLinesReceiptsAndReceiptLinesRoundTripAndUpdate(): Unit = runBlocking {
        seedCompanies()
        db.voucherDao().insert(voucher(id = "voucher-1"))

        val po = purchaseOrder(
            id = "po-1",
            poNumber = "PO/1",
            idempotencyKey = "idem-po-1",
            totalCostPaise = 370_350L,
        )
        db.purchaseOrderDao().insert(po)

        // Ids are deliberately not alphabetical in payload order: line
        // reads must return insertion (rowid) order, never id order.
        val lines = listOf(
            poItem(id = "line-zeta", purchaseOrderId = "po-1", itemName = "Widget Zeta"),
            poItem(id = "line-alpha", purchaseOrderId = "po-1", itemName = "Widget Alpha"),
            poItem(id = "line-mid", purchaseOrderId = "po-1", itemName = "Widget Mid"),
        )
        db.purchaseOrderItemDao().insertAll(lines)

        assertThat(db.purchaseOrderDao().getById("company-1", "po-1")).isEqualTo(po)
        assertThat(db.purchaseOrderDao().getById("company-2", "po-1")).isNull()
        assertThat(db.purchaseOrderDao().getById("company-1", "missing")).isNull()
        assertThat(db.purchaseOrderDao().getByIdempotencyKey("company-1", "idem-po-1"))
            .isEqualTo(po)
        assertThat(db.purchaseOrderDao().getByIdempotencyKey("company-2", "idem-po-1")).isNull()
        assertThat(db.purchaseOrderDao().listPoNumbers("company-1")).containsExactly("PO/1")
        assertThat(db.purchaseOrderDao().listPoNumbers("company-2")).isEmpty()
        assertThat(db.purchaseOrderDao().existsByPoNumber("company-1", "PO/1")).isTrue()
        assertThat(db.purchaseOrderDao().existsByPoNumber("company-1", "PO/9")).isFalse()
        assertThat(db.purchaseOrderDao().existsByPoNumber("company-2", "PO/1")).isFalse()

        assertThat(db.purchaseOrderItemDao().listByPo("company-1", "po-1", activeOnly = true))
            .containsExactlyElementsIn(lines).inOrder()
        assertThat(db.purchaseOrderItemDao().listByPo("company-1", "po-1", activeOnly = false))
            .containsExactlyElementsIn(lines).inOrder()
        assertThat(db.purchaseOrderItemDao().listByPo("company-2", "po-1", activeOnly = false))
            .isEmpty()
        assertThat(db.purchaseOrderItemDao().getById("company-1", "line-alpha"))
            .isEqualTo(lines[1])
        assertThat(db.purchaseOrderItemDao().getById("company-2", "line-alpha")).isNull()

        // Soft-remove one line: activeOnly drops it, getById still sees
        // it (any removed state), insertion order is unchanged.
        val removed = lines[1].copy(removedAt = 99L, updatedAt = 2L, rowVersion = 2L)
        db.purchaseOrderItemDao().update(removed)
        assertThat(db.purchaseOrderItemDao().getById("company-1", "line-alpha")).isEqualTo(removed)
        assertThat(
            db.purchaseOrderItemDao().listByPo("company-1", "po-1", activeOnly = true).map { it.id },
        ).containsExactly("line-zeta", "line-mid").inOrder()
        assertThat(
            db.purchaseOrderItemDao().listByPo("company-1", "po-1", activeOnly = false).map { it.id },
        ).containsExactly("line-zeta", "line-alpha", "line-mid").inOrder()

        // Header update round-trips.
        val received = po.copy(
            status = "received",
            receivedAt = 5L,
            updatedAt = 2L,
            rowVersion = 2L,
        )
        db.purchaseOrderDao().update(received)
        assertThat(db.purchaseOrderDao().getById("company-1", "po-1")).isEqualTo(received)

        // Tombstoned headers are invisible to every live read.
        val tombstone = purchaseOrder(
            id = "po-tomb",
            poNumber = "PO/99",
            idempotencyKey = "idem-po-tomb",
            deletedAt = 99L,
        )
        db.purchaseOrderDao().insert(tombstone)
        assertThat(db.purchaseOrderDao().getById("company-1", "po-tomb")).isNull()
        assertThat(db.purchaseOrderDao().getByIdempotencyKey("company-1", "idem-po-tomb")).isNull()
        assertThat(db.purchaseOrderDao().listPoNumbers("company-1")).containsExactly("PO/1")
        assertThat(db.purchaseOrderDao().existsByPoNumber("company-1", "PO/99")).isFalse()

        // Receipts: numbering helpers and newest-first listing.
        val emptyPo = purchaseOrder(id = "po-empty", poNumber = "PO/2")
        db.purchaseOrderDao().insert(emptyPo)
        assertThat(db.purchaseOrderReceiptDao().maxReceiptNumber("company-1", "po-empty")).isEqualTo(0)
        assertThat(db.purchaseOrderReceiptDao().hasAnyForPo("company-1", "po-empty")).isFalse()
        assertThat(db.purchaseOrderReceiptDao().listByPo("company-1", "po-empty")).isEmpty()

        val receipt1 = poReceipt(
            id = "receipt-1",
            purchaseOrderId = "po-1",
            receiptNumber = 1,
            voucherId = "voucher-1",
            idempotencyKey = "idem-receipt-1",
        )
        val receipt2 = poReceipt(id = "receipt-2", purchaseOrderId = "po-1", receiptNumber = 2)
        db.purchaseOrderReceiptDao().insert(receipt1)
        db.purchaseOrderReceiptDao().insert(receipt2)

        assertThat(db.purchaseOrderReceiptDao().getById("company-1", "receipt-1")).isEqualTo(receipt1)
        assertThat(db.purchaseOrderReceiptDao().getById("company-2", "receipt-1")).isNull()
        assertThat(db.purchaseOrderReceiptDao().getByIdempotencyKey("company-1", "idem-receipt-1"))
            .isEqualTo(receipt1)
        assertThat(
            db.purchaseOrderReceiptDao().getByIdempotencyKey("company-2", "idem-receipt-1"),
        ).isNull()
        assertThat(db.purchaseOrderReceiptDao().maxReceiptNumber("company-1", "po-1")).isEqualTo(2)
        assertThat(db.purchaseOrderReceiptDao().maxReceiptNumber("company-1", "po-empty")).isEqualTo(0)
        assertThat(db.purchaseOrderReceiptDao().hasAnyForPo("company-1", "po-1")).isTrue()
        assertThat(
            db.purchaseOrderReceiptDao().listByPo("company-1", "po-1").map { it.id },
        ).containsExactly("receipt-2", "receipt-1").inOrder()
        assertThat(db.purchaseOrderReceiptDao().listByPo("company-2", "po-1")).isEmpty()

        // Receipt lines in insertion (rowid) order, single and batched.
        val receiptLines = listOf(
            poReceiptItem(id = "rline-zeta", receiptId = "receipt-1", purchaseOrderItemId = "line-zeta"),
            poReceiptItem(id = "rline-alpha", receiptId = "receipt-1", purchaseOrderItemId = "line-alpha"),
        )
        db.purchaseOrderReceiptItemDao().insertAll(receiptLines)
        val receipt2Line = poReceiptItem(
            id = "rline-mid",
            receiptId = "receipt-2",
            purchaseOrderItemId = "line-mid",
        )
        db.purchaseOrderReceiptItemDao().insertAll(listOf(receipt2Line))

        assertThat(db.purchaseOrderReceiptItemDao().listByReceipt("company-1", "receipt-1"))
            .containsExactlyElementsIn(receiptLines).inOrder()
        assertThat(db.purchaseOrderReceiptItemDao().listByReceipt("company-2", "receipt-1")).isEmpty()
        assertThat(
            db.purchaseOrderReceiptItemDao()
                .listByReceiptIds("company-1", listOf("receipt-1", "receipt-2"))
                .map { it.id },
        ).containsExactly("rline-zeta", "rline-alpha", "rline-mid").inOrder()
        assertThat(
            db.purchaseOrderReceiptItemDao().listByReceiptIds("company-2", listOf("receipt-1")),
        ).isEmpty()
        assertThat(
            db.purchaseOrderReceiptItemDao().listByReceiptIds("company-1", emptyList()),
        ).isEmpty()
    }

    @Test
    fun duplicatePoNumberThrowsAndSameNumberInAnotherCompanyIsOk(): Unit = runBlocking {
        seedCompanies()
        db.purchaseOrderDao().insert(purchaseOrder(id = "po-1", poNumber = "PO/1"))

        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                db.purchaseOrderDao().insert(purchaseOrder(id = "po-2", poNumber = "PO/1"))
            }
        }

        db.purchaseOrderDao().insert(
            purchaseOrder(id = "po-1-c2", companyId = "company-2", poNumber = "PO/1"),
        )
        assertThat(db.purchaseOrderDao().listPoNumbers("company-1")).containsExactly("PO/1")
        assertThat(db.purchaseOrderDao().listPoNumbers("company-2")).containsExactly("PO/1")
        assertThat(db.purchaseOrderDao().existsByPoNumber("company-2", "PO/1")).isTrue()
    }

    @Test
    fun nullIdempotencyKeysCoexistDuplicateNonNullKeysThrow(): Unit = runBlocking {
        seedCompanies()
        db.purchaseOrderDao().insert(purchaseOrder(id = "po-a", poNumber = "PO/1"))
        db.purchaseOrderDao().insert(purchaseOrder(id = "po-b", poNumber = "PO/2"))

        db.purchaseOrderReceiptDao().insert(
            poReceipt(id = "receipt-a", purchaseOrderId = "po-a", receiptNumber = 1),
        )
        db.purchaseOrderReceiptDao().insert(
            poReceipt(id = "receipt-b", purchaseOrderId = "po-a", receiptNumber = 2),
        )

        db.purchaseOrderDao().insert(
            purchaseOrder(id = "po-c", poNumber = "PO/3", idempotencyKey = "idem-po-1"),
        )
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                db.purchaseOrderDao().insert(
                    purchaseOrder(id = "po-d", poNumber = "PO/4", idempotencyKey = "idem-po-1"),
                )
            }
        }

        db.purchaseOrderReceiptDao().insert(
            poReceipt(
                id = "receipt-c",
                purchaseOrderId = "po-c",
                receiptNumber = 1,
                idempotencyKey = "idem-r-1",
            ),
        )
        // Same receipt key for a different PO of the same company throws.
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                db.purchaseOrderReceiptDao().insert(
                    poReceipt(
                        id = "receipt-d",
                        purchaseOrderId = "po-b",
                        receiptNumber = 1,
                        idempotencyKey = "idem-r-1",
                    ),
                )
            }
        }
        // Duplicate (purchase_order_id, receipt_number) throws.
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                db.purchaseOrderReceiptDao().insert(
                    poReceipt(id = "receipt-e", purchaseOrderId = "po-c", receiptNumber = 1),
                )
            }
        }
    }

    @Test
    fun deletingVoucherSetsReceiptVoucherIdNull(): Unit = runBlocking {
        seedCompanies()
        db.voucherDao().insert(voucher(id = "voucher-1"))
        db.purchaseOrderDao().insert(purchaseOrder(id = "po-1", poNumber = "PO/1"))
        val receipt = poReceipt(
            id = "receipt-1",
            purchaseOrderId = "po-1",
            receiptNumber = 1,
            voucherId = "voucher-1",
        )
        db.purchaseOrderReceiptDao().insert(receipt)
        assertThat(db.purchaseOrderReceiptDao().getById("company-1", "receipt-1")?.voucherId)
            .isEqualTo("voucher-1")

        db.voucherDao().deleteById("company-1", "voucher-1")

        val after = db.purchaseOrderReceiptDao().getById("company-1", "receipt-1")
        assertThat(after).isNotNull()
        assertThat(after?.voucherId).isNull()
    }

    @Test
    fun listPageFiltersStatusSupplierBoundsOrderingAndItemCount(): Unit = runBlocking {
        seedCompanies()
        val zone = ZoneId.systemDefault()
        fun at(dateTime: String): Long =
            LocalDateTime.parse(dateTime).atZone(zone).toInstant().toEpochMilli()
        val jan10Start = at("2026-01-10T00:00")
        val jan12Start = at("2026-01-12T00:00")

        val dao = db.purchaseOrderDao()
        dao.insert(purchaseOrder(id = "po-before", poNumber = "PO/1", supplierId = "supplier-1", totalCostPaise = 100L, createdAt = at("2026-01-09T23:59")))
        dao.insert(purchaseOrder(id = "po-from-edge", poNumber = "PO/2", supplierId = "supplier-1", totalCostPaise = 200L, createdAt = jan10Start))
        dao.insert(purchaseOrder(id = "po-mid", poNumber = "PO/3", supplierId = "supplier-2", supplierName = "Beta Traders", status = "received", totalCostPaise = 300L, createdAt = at("2026-01-10T09:00")))
        dao.insert(purchaseOrder(id = "po-late", poNumber = "PO/4", supplierId = "supplier-1", totalCostPaise = 400L, createdAt = at("2026-01-11T23:59:59")))
        dao.insert(purchaseOrder(id = "po-after", poNumber = "PO/5", supplierId = "supplier-1", status = "cancelled", totalCostPaise = 500L, createdAt = jan12Start))
        dao.insert(purchaseOrder(id = "po-tie-a", poNumber = "PO/6", supplierId = "supplier-1", totalCostPaise = 600L, createdAt = at("2026-01-10T12:00")))
        dao.insert(purchaseOrder(id = "po-tie-b", poNumber = "PO/7", supplierId = "supplier-1", totalCostPaise = 700L, createdAt = at("2026-01-10T12:00")))
        dao.insert(purchaseOrder(id = "po-tomb", poNumber = "PO/8", supplierId = "supplier-1", totalCostPaise = 800L, createdAt = at("2026-01-11T10:00"), deletedAt = 99L))
        dao.insert(purchaseOrder(id = "po-other-company", companyId = "company-2", poNumber = "PO/1", supplierId = "supplier-1", totalCostPaise = 999L, createdAt = at("2026-01-11T12:00")))

        // po-late carries 2 active + 1 soft-removed + 1 tombstoned line:
        // itemCount counts active lines only.
        db.purchaseOrderItemDao().insertAll(
            listOf(
                poItem(id = "late-active-1", purchaseOrderId = "po-late"),
                poItem(id = "late-active-2", purchaseOrderId = "po-late"),
                poItem(id = "late-removed", purchaseOrderId = "po-late", removedAt = 7L),
                poItem(id = "late-deleted", purchaseOrderId = "po-late", deletedAt = 7L),
            ),
        )

        val allStatuses = listOf("submitted", "received", "cancelled")

        // Unfiltered: created DESC, id DESC tie-break (po-tie-b before
        // po-tie-a); tombstoned and other-company rows excluded.
        val unfiltered = dao.listPage("company-1", allStatuses, null, null, null, 100, 0)
        assertThat(unfiltered.map { it.id }).containsExactly(
            "po-after", "po-late", "po-tie-b", "po-tie-a", "po-mid", "po-from-edge", "po-before",
        ).inOrder()

        // Row mapping pin on the first row.
        val after = unfiltered.first()
        assertThat(after.poNumber).isEqualTo("PO/5")
        assertThat(after.supplierId).isEqualTo("supplier-1")
        assertThat(after.supplierName).isEqualTo("Acme Supplies")
        assertThat(after.status).isEqualTo("cancelled")
        assertThat(after.expectedDeliveryDate).isEqualTo("2026-12-20")
        assertThat(after.totalCostPaise).isEqualTo(500L)
        assertThat(after.itemCount).isEqualTo(0)
        assertThat(after.createdAt).isEqualTo(jan12Start)
        assertThat(unfiltered.single { it.id == "po-late" }.itemCount).isEqualTo(2)

        // Status set narrows.
        val submittedOnly = dao.listPage("company-1", listOf("submitted"), null, null, null, 100, 0)
        assertThat(submittedOnly.map { it.id }).containsExactly(
            "po-late", "po-tie-b", "po-tie-a", "po-from-edge", "po-before",
        ).inOrder()

        // Supplier equality narrows.
        val supplier2 = dao.listPage("company-1", allStatuses, "supplier-2", null, null, 100, 0)
        assertThat(supplier2.map { it.id }).containsExactly("po-mid").inOrder()
        assertThat(supplier2.single().supplierName).isEqualTo("Beta Traders")

        // Day bounds [from, toExclusive): the row at exactly `from` is
        // in, the late-in-day row is in, the row at exactly
        // `toExclusive` (Jan 12 00:00) is out, the Jan 9 row is out.
        val bounded = dao.listPage("company-1", allStatuses, null, jan10Start, jan12Start, 100, 0)
        assertThat(bounded.map { it.id }).containsExactly(
            "po-late", "po-tie-b", "po-tie-a", "po-mid", "po-from-edge",
        ).inOrder()

        // Limit/offset slice across the tie pair.
        val slice = dao.listPage("company-1", allStatuses, null, null, null, 2, 2)
        assertThat(slice.map { it.id }).containsExactly("po-tie-b", "po-tie-a").inOrder()

        // Other company sees only its own row.
        val other = dao.listPage("company-2", allStatuses, null, null, null, 100, 0)
        assertThat(other.map { it.id }).containsExactly("po-other-company").inOrder()
    }

    @Test
    fun statsOverFilteredSetAndUnfilteredCrossCheck(): Unit = runBlocking {
        seedCompanies()
        val zone = ZoneId.systemDefault()
        fun at(dateTime: String): Long =
            LocalDateTime.parse(dateTime).atZone(zone).toInstant().toEpochMilli()
        val allStatuses = listOf("submitted", "received", "cancelled")
        val dao = db.purchaseOrderDao()

        dao.insert(purchaseOrder(id = "s-1", poNumber = "PO/1", supplierId = "supplier-1", status = "submitted", totalCostPaise = 1_000L, createdAt = at("2026-01-10T10:00")))
        dao.insert(purchaseOrder(id = "s-2", poNumber = "PO/2", supplierId = "supplier-2", status = "submitted", totalCostPaise = 2_000L, createdAt = at("2026-01-10T11:00")))
        dao.insert(purchaseOrder(id = "r-1", poNumber = "PO/3", supplierId = "supplier-1", status = "received", totalCostPaise = 3_000L, createdAt = at("2026-01-11T10:00")))
        dao.insert(purchaseOrder(id = "c-1", poNumber = "PO/4", supplierId = "supplier-1", status = "cancelled", totalCostPaise = 4_000L, createdAt = at("2026-01-11T11:00")))
        dao.insert(purchaseOrder(id = "tomb", poNumber = "PO/5", supplierId = "supplier-1", status = "submitted", totalCostPaise = 9_999L, createdAt = at("2026-01-11T12:00"), deletedAt = 99L))
        dao.insert(purchaseOrder(id = "other", companyId = "company-2", poNumber = "PO/1", supplierId = "supplier-1", status = "submitted", totalCostPaise = 8_888L, createdAt = at("2026-01-11T12:00")))

        // Unfiltered cross-check (spec Dv9: stats cover the whole set).
        val unfiltered = dao.stats("company-1", allStatuses, null, null, null)
        assertThat(unfiltered.totalCount).isEqualTo(4)
        assertThat(unfiltered.submittedCount).isEqualTo(2)
        assertThat(unfiltered.submittedTotalPaise).isEqualTo(3_000L)
        assertThat(unfiltered.receivedCount).isEqualTo(1)
        assertThat(unfiltered.receivedTotalPaise).isEqualTo(3_000L)
        assertThat(unfiltered.cancelledCount).isEqualTo(1)

        // Status-filtered: received/cancelled twins zero out.
        val submittedOnly = dao.stats("company-1", listOf("submitted"), null, null, null)
        assertThat(submittedOnly.totalCount).isEqualTo(2)
        assertThat(submittedOnly.submittedCount).isEqualTo(2)
        assertThat(submittedOnly.submittedTotalPaise).isEqualTo(3_000L)
        assertThat(submittedOnly.receivedCount).isEqualTo(0)
        assertThat(submittedOnly.receivedTotalPaise).isEqualTo(0L)
        assertThat(submittedOnly.cancelledCount).isEqualTo(0)

        // Supplier-filtered set.
        val supplier1 = dao.stats("company-1", allStatuses, "supplier-1", null, null)
        assertThat(supplier1.totalCount).isEqualTo(3)
        assertThat(supplier1.submittedCount).isEqualTo(1)
        assertThat(supplier1.submittedTotalPaise).isEqualTo(1_000L)
        assertThat(supplier1.receivedCount).isEqualTo(1)
        assertThat(supplier1.receivedTotalPaise).isEqualTo(3_000L)
        assertThat(supplier1.cancelledCount).isEqualTo(1)

        // Day-bounded set [Jan 11, Jan 12): received + cancelled only.
        val jan11 = dao.stats(
            "company-1", allStatuses, null,
            at("2026-01-11T00:00"), at("2026-01-12T00:00"),
        )
        assertThat(jan11.totalCount).isEqualTo(2)
        assertThat(jan11.submittedCount).isEqualTo(0)
        assertThat(jan11.submittedTotalPaise).isEqualTo(0L)
        assertThat(jan11.receivedCount).isEqualTo(1)
        assertThat(jan11.receivedTotalPaise).isEqualTo(3_000L)
        assertThat(jan11.cancelledCount).isEqualTo(1)

        // Empty filtered set: COALESCE zeroes (no null sums leak).
        val empty = dao.stats("company-1", allStatuses, "supplier-nobody", null, null)
        assertThat(empty.totalCount).isEqualTo(0)
        assertThat(empty.submittedCount).isEqualTo(0)
        assertThat(empty.submittedTotalPaise).isEqualTo(0L)
        assertThat(empty.receivedCount).isEqualTo(0)
        assertThat(empty.receivedTotalPaise).isEqualTo(0L)
        assertThat(empty.cancelledCount).isEqualTo(0)

        // Company isolation.
        val other = dao.stats("company-2", allStatuses, null, null, null)
        assertThat(other.totalCount).isEqualTo(1)
        assertThat(other.submittedTotalPaise).isEqualTo(8_888L)
    }

    @Test
    fun supplierListOrderLimitAndIds(): Unit = runBlocking {
        seedCompanies()
        val zone = ZoneId.systemDefault()
        fun at(dateTime: String): Long =
            LocalDateTime.parse(dateTime).atZone(zone).toInstant().toEpochMilli()
        val dao = db.purchaseOrderDao()

        dao.insert(purchaseOrder(id = "sup-jan09", poNumber = "PO/1", supplierId = "supplier-1", createdAt = at("2026-01-09T10:00")))
        dao.insert(purchaseOrder(id = "sup-jan10", poNumber = "PO/2", supplierId = "supplier-1", createdAt = at("2026-01-10T10:00")))
        dao.insert(purchaseOrder(id = "sup-jan11", poNumber = "PO/3", supplierId = "supplier-1", createdAt = at("2026-01-11T10:00")))
        dao.insert(purchaseOrder(id = "sup-tomb", poNumber = "PO/4", supplierId = "supplier-1", createdAt = at("2026-01-12T10:00"), deletedAt = 99L))
        dao.insert(purchaseOrder(id = "other-sup", poNumber = "PO/5", supplierId = "supplier-2", createdAt = at("2026-01-12T10:00")))
        db.purchaseOrderItemDao().insertAll(
            listOf(
                poItem(id = "jan11-active", purchaseOrderId = "sup-jan11"),
                poItem(id = "jan11-removed", purchaseOrderId = "sup-jan11", removedAt = 3L),
            ),
        )

        val all = dao.listBySupplier("company-1", "supplier-1", 10)
        assertThat(all.map { it.id }).containsExactly("sup-jan11", "sup-jan10", "sup-jan09").inOrder()
        assertThat(all.first().itemCount).isEqualTo(1)
        assertThat(all.first().createdAt).isEqualTo(at("2026-01-11T10:00"))

        val limited = dao.listBySupplier("company-1", "supplier-1", 2)
        assertThat(limited.map { it.id }).containsExactly("sup-jan11", "sup-jan10").inOrder()

        assertThat(dao.listIdsBySupplier("company-1", "supplier-1"))
            .containsExactly("sup-jan11", "sup-jan10", "sup-jan09").inOrder()
        assertThat(dao.listIdsBySupplier("company-1", "supplier-nobody")).isEmpty()
        assertThat(dao.listIdsBySupplier("company-2", "supplier-1")).isEmpty()
        assertThat(dao.listBySupplier("company-2", "supplier-1", 10)).isEmpty()
    }

    private suspend fun seedCompanies() {
        db.companyDao().insert(company(id = "company-1"))
        db.companyDao().insert(company(id = "company-2"))
    }

    private fun purchaseOrder(
        id: String,
        companyId: String = "company-1",
        poNumber: String = "PO/1",
        idempotencyKey: String? = null,
        supplierId: String = "supplier-1",
        supplierName: String = "Acme Supplies",
        status: String = "submitted",
        expectedDeliveryDate: String? = "2026-12-20",
        notes: String? = null,
        totalCostPaise: Long = 370_350L,
        receivedAt: Long? = null,
        cancelledAt: Long? = null,
        createdAt: Long = 1L,
        deletedAt: Long? = null,
    ): PurchaseOrderEntity = PurchaseOrderEntity(
        id = id,
        companyId = companyId,
        poNumber = poNumber,
        idempotencyKey = idempotencyKey,
        supplierId = supplierId,
        supplierName = supplierName,
        status = status,
        expectedDeliveryDate = expectedDeliveryDate,
        notes = notes,
        totalCostPaise = totalCostPaise,
        receivedAt = receivedAt,
        cancelledAt = cancelledAt,
        createdAt = createdAt,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )

    private fun poItem(
        id: String,
        purchaseOrderId: String,
        companyId: String = "company-1",
        itemId: String? = "item-1",
        itemName: String = "Widget",
        sku: String? = "SKU-1",
        modelNo: String? = null,
        quantityOrderedMilli: Long = 10_000L,
        quantityReceivedMilli: Long = 0L,
        unitCostPaise: Long = 12_345L,
        lineTotalPaise: Long = 123_450L,
        removedAt: Long? = null,
        deletedAt: Long? = null,
    ): PurchaseOrderItemEntity = PurchaseOrderItemEntity(
        id = id,
        companyId = companyId,
        purchaseOrderId = purchaseOrderId,
        itemId = itemId,
        itemName = itemName,
        sku = sku,
        modelNo = modelNo,
        quantityOrderedMilli = quantityOrderedMilli,
        quantityReceivedMilli = quantityReceivedMilli,
        unitCostPaise = unitCostPaise,
        lineTotalPaise = lineTotalPaise,
        removedAt = removedAt,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )

    private fun poReceipt(
        id: String,
        purchaseOrderId: String,
        companyId: String = "company-1",
        receiptNumber: Int = 1,
        voucherId: String? = null,
        idempotencyKey: String? = null,
        totalAmountPaise: Long = 123_450L,
        notes: String? = null,
        deletedAt: Long? = null,
    ): PurchaseOrderReceiptEntity = PurchaseOrderReceiptEntity(
        id = id,
        companyId = companyId,
        purchaseOrderId = purchaseOrderId,
        receiptNumber = receiptNumber,
        voucherId = voucherId,
        idempotencyKey = idempotencyKey,
        totalAmountPaise = totalAmountPaise,
        notes = notes,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )

    private fun poReceiptItem(
        id: String,
        receiptId: String,
        purchaseOrderItemId: String,
        companyId: String = "company-1",
        quantityMilli: Long = 10_000L,
        unitCostPaise: Long = 12_345L,
        lineTotalPaise: Long = 123_450L,
        deletedAt: Long? = null,
    ): PurchaseOrderReceiptItemEntity = PurchaseOrderReceiptItemEntity(
        id = id,
        companyId = companyId,
        receiptId = receiptId,
        purchaseOrderItemId = purchaseOrderItemId,
        quantityMilli = quantityMilli,
        unitCostPaise = unitCostPaise,
        lineTotalPaise = lineTotalPaise,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )

    private fun voucher(
        id: String,
        companyId: String = "company-1",
    ): VoucherEntity = VoucherEntity(
        id = id,
        companyId = companyId,
        voucherNumber = "PO/1",
        voucherType = "Purchase",
        voucherDate = "2026-01-02",
        partyId = null,
        partyName = "Acme Supplies",
        totalAmountPaise = 123_450L,
        narration = "Purchase receipt 1 against purchase order PO/1",
        stateName = null,
        paymentMode = null,
        source = "app",
        tallyGuid = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun company(id: String): CompanyEntity = CompanyEntity(
        id = id,
        name = "Acme Traders",
        gstin = null,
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
        shopType = "electronics",
        onboardingCompletedAt = null,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private companion object {
        val KEY = ByteArray(32) { (it + 1).toByte() }
    }
}
