package com.shoppi.app.ledgers

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.ledger.LedgerRepository
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.receipt.ReceiptCreateInput
import com.shoppi.data.receipt.ReceiptCreateResult
import com.shoppi.data.receipt.ReceiptRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.ReceiptAllocationDao
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.feature.ledgers.document.StatementCompanyHeader
import com.shoppi.feature.ledgers.document.buildStatement
import com.shoppi.feature.ledgers.document.planStatementPages
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StatementSnapshotTest {
    @Test fun paymentDuringExportCommitsBeforeLayoutWithoutChangingTheCapturedDebt() {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), ShoppiDatabase::class.java,
        ).build()
        try {
            runBlocking { withTimeout(30_000) { verifyExport(db) } }
        } finally {
            db.close()
        }
    }

    private suspend fun verifyExport(db: ShoppiDatabase) = kotlinx.coroutines.coroutineScope {
        seed(db)
        val clock = object : Clock { override fun nowMillis() = 1_768_435_200_000L }
        val tx = TransactionRunner { db }
        val outbox = OutboxWriter({ db.syncOutboxDao() }, clock)
        val parties = PartyRepository(
            transactionRunner = tx, partyDao = db.partyDao(), stockItemDao = db.stockItemDao(),
            invoiceDao = db.invoiceDao(), receiptAllocationDao = db.receiptAllocationDao(),
            outboxWriter = outbox, clock = clock, softDelete = SoftDelete(clock),
            permissionAllows = RolePermissions::allows,
        )
        val started = CompletableDeferred<Unit>()
        val writer = TransactionRunner {
            started.complete(Unit)
            db
        }
        val payments = ReceiptRepository(
            transactionRunner = writer, receiptDao = db.receiptDao(), receiptAllocationDao = db.receiptAllocationDao(),
            invoiceDao = db.invoiceDao(), invoiceLineDao = db.invoiceLineDao(),
            invoiceSerialDao = db.invoiceSerialDao(), partyDao = db.partyDao(),
            outboxWriter = outbox, clock = clock, permissionAllows = RolePermissions::allows,
        )
        val inject = CompletableDeferred<Unit>()
        val payment = async(Dispatchers.IO) {
            inject.await()
            payments.createReceipt("c", Role.ADMIN, ReceiptCreateInput(
                partyId = "p", receiptDateIso = "2026-01-15", amountPaise = 4_000L,
                paymentMode = "Cash", note = null, idempotencyKey = "payment",
            ))
        }
        val allocations = db.receiptAllocationDao()
        val duringExport = object : ReceiptAllocationDao by allocations {
            override suspend fun listForParty(companyId: String, partyId: String) =
                allocations.listForParty(companyId, partyId).also {
                    if (inject.complete(Unit)) {
                        started.await()
                        // Force the torn read on an unprotected export. A transaction
                        // owns Room's writer until the snapshot has been returned.
                        if (!db.inTransaction()) payment.await()
                    }
                }
        }
        val ledger = LedgerRepository(tx, db.partyDao(), db.invoiceDao(), db.receiptDao(), duringExport, parties)
        val before = checkNotNull(ledger.statementData("c", "p"))
        val committed = payment.await() as ReceiptCreateResult.Success
        assertThat(committed.result.totalDebtAfterPaise).isEqualTo(6_000L)
        val header = StatementCompanyHeader("Store", emptyList(), null, null, null)
        val document = buildStatement(before, header, "2026-01-15")
        assertThat(before.receipts).isEmpty()
        assertThat(before.invoices.single().paidPaise).isEqualTo(0L)
        assertThat(document.totalDuePaise).isEqualTo(10_000L)
        assertThat(document.adjustmentPaise).isEqualTo(0L)
        assertThat(planStatementPages(document)).isNotEmpty()
        val after = checkNotNull(ledger.statementData("c", "p"))
        assertThat(after.receipts.single().allocations.single().amountPaise).isEqualTo(4_000L)
        assertThat(after.invoices.single().paidPaise).isEqualTo(4_000L)
        val next = buildStatement(after, header, "2026-01-15")
        assertThat(next.totalDuePaise).isEqualTo(6_000L)
        assertThat(next.adjustmentPaise).isEqualTo(0L)

        // A later pull can bring an independent invoice under the original number
        // and an allocation without a display number. Keep the captured print intact.
        val original = checkNotNull(db.invoiceDao().getById("c", "i"))
        db.invoiceDao().update(original.copy(invoiceNo = "INV/002"))
        val independent = original.copy(
            id = "server", idempotencyKey = "server-sale", amountPaidPaise = 0L,
        )
        val allocation = allocations.listForReceipt("c", committed.result.receiptId).single()
        repeat(2) {
            db.invoiceDao().upsert(independent)
            allocations.upsertAll(listOf(allocation.copy(invoiceNo = null)))
            val current = checkNotNull(ledger.statementData("c", "p"))
            assertThat(current.receipts.single().allocations.single().invoiceNo).isEqualTo("INV/002")
            val print = buildStatement(current, header, "2026-01-15")
            assertThat(print.payments.single().appliedTo).containsExactly("INV/002")
            assertThat(print.totalDuePaise).isEqualTo(16_000L)
            assertThat(planStatementPages(print)).isNotEmpty()
            assertThat(db.invoiceDao().getById("c", "server")).isEqualTo(independent)
        }
        assertThat(next.payments.single().appliedTo).containsExactly("INV/001")
    }

    private suspend fun seed(db: ShoppiDatabase) {
        db.companyDao().insert(CompanyEntity(
            id = "c", name = "Store", gstin = null, phone = null, email = null,
            addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
            pincode = null, invoicePrefix = "INV", bankName = null, bankAccountHolder = null,
            bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = null,
            onboardingCompletedAt = null, cloudCompanyId = null, createdAt = 1L, updatedAt = 1L,
            rowVersion = 1L, deletedAt = null,
        ))
        db.partyDao().insert(PartyEntity(
            id = "p", companyId = "c", name = "Buyer", nameKey = "buyer", partyType = "customer",
            parentGroup = "Sundry Debtors", balanceType = "Dr", phone = null, phoneNormalized = null,
            email = null, address = null, city = null, state = null, stateCode = null, gstin = null,
            openingBalancePaise = 0L, openingBalanceDate = null, openingBalanceNote = null,
            currentBalancePaise = 0L, contactPerson = null, notes = null, leadTimeDays = null,
            paymentTerms = null, minOrderQtyMilli = null, isActive = true, tallyGuid = null,
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        ))
        db.invoiceDao().insert(InvoiceEntity(
            id = "i", companyId = "c", invoiceNo = "INV/001", invoiceDate = "2026-01-05",
            buyerName = "Buyer", buyerNameKey = "buyer", buyerContact = null, buyerAddress = null,
            buyerGstin = null, buyerState = null, buyerStateCode = null, placeOfSupply = null,
            placeOfSupplyCode = null, paymentTerms = "Cash / UPI", taxableSubtotalPaise = 10_000L,
            cgstTotalPaise = 0L, sgstTotalPaise = 0L, igstTotalPaise = 0L, grandTotalPaise = 10_000L,
            roundOffPaise = 0L, amountPaidPaise = 0L, partyId = "p", sellerName = "Store",
            sellerGstin = null, sellerAddressLine1 = null, sellerAddressLine2 = null, sellerCity = null,
            sellerState = null, sellerStateCode = null, sellerPincode = null, sellerPhone = null,
            sellerEmail = null, sellerBankName = null, sellerBankAccountHolder = null,
            sellerBankAccountNumber = null, sellerBankBranch = null, sellerBankIfsc = null,
            voucherId = null, idempotencyKey = "sale", payloadFingerprint = "sale", source = "app",
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        ))
    }
}
