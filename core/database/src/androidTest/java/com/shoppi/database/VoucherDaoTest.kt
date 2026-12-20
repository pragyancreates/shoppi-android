package com.shoppi.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.dao.VoucherAgg
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.VoucherEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Schema-v7 voucher DAO tests. The fixture is a real SQLCipher file
 * database opened through [ShoppiDatabaseFactory] (same encrypted
 * test-DB pattern as ShoppiDatabaseTest/MigrationTest) rather than an
 * in-memory assumption, so the shipped journal mode, migrations and
 * encryption path are exercised.
 */
@RunWith(AndroidJUnit4::class)
class VoucherDaoTest {

    private lateinit var context: Context
    private lateinit var dbName: String
    private lateinit var db: ShoppiDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbName = "shoppi_voucher_dao_test_" + System.nanoTime() + ".db"
        db = ShoppiDatabaseFactory.create(context, KEY, dbName)
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun insertGetFindAndDeleteAreCompanyScopedAndLiveOnly(): Unit = runBlocking {
        seedCompaniesAndParties()
        val sale = voucher(id = "voucher-1", voucherNumber = "ACME/0001")
        db.voucherDao().insert(sale)

        assertThat(db.voucherDao().getById("company-1", "voucher-1")).isEqualTo(sale)
        assertThat(db.voucherDao().getById("company-2", "voucher-1")).isNull()
        assertThat(db.voucherDao().getById("company-1", "missing")).isNull()

        assertThat(
            db.voucherDao().findByNumberAndType("company-1", "Sales", "ACME/0001"),
        ).isEqualTo(sale)
        assertThat(
            db.voucherDao().findByNumberAndType("company-1", "Receipt", "ACME/0001"),
        ).isNull()
        assertThat(
            db.voucherDao().findByNumberAndType("company-2", "Sales", "ACME/0001"),
        ).isNull()

        db.voucherDao().insert(
            voucher(id = "voucher-tomb", voucherNumber = "ACME/0099", deletedAt = 99L),
        )
        assertThat(db.voucherDao().getById("company-1", "voucher-tomb")).isNull()
        assertThat(
            db.voucherDao().findByNumberAndType("company-1", "Sales", "ACME/0099"),
        ).isNull()

        db.voucherDao().deleteById("company-2", "voucher-1")
        assertThat(db.voucherDao().getById("company-1", "voucher-1")).isEqualTo(sale)
        db.voucherDao().deleteById("company-1", "voucher-1")
        assertThat(db.voucherDao().getById("company-1", "voucher-1")).isNull()
        assertThat(
            db.voucherDao().findByNumberAndType("company-1", "Sales", "ACME/0001"),
        ).isNull()

        // Same primary key is reusable in another company after the delete.
        db.voucherDao().insert(
            voucher(
                id = "voucher-1",
                companyId = "company-2",
                voucherNumber = "OTHER/0001",
                partyId = "party-2",
            ),
        )
        assertThat(db.voucherDao().getById("company-2", "voucher-1")?.companyId)
            .isEqualTo("company-2")
    }

    @Test
    fun listPageOrdersByVoucherDateDescThenIdDescAndPaginates(): Unit = runBlocking {
        seedCompaniesAndParties()
        db.voucherDao().insert(voucher(id = "voucher-feb", voucherDate = "2026-02-01", voucherNumber = "V/1"))
        db.voucherDao().insert(voucher(id = "voucher-jan-b", voucherDate = "2026-01-02", voucherNumber = "V/2"))
        db.voucherDao().insert(voucher(id = "voucher-jan-a", voucherDate = "2026-01-02", voucherNumber = "V/3"))
        db.voucherDao().insert(voucher(id = "voucher-jan-c", voucherDate = "2026-01-01", voucherNumber = "V/4"))
        db.voucherDao().insert(voucher(id = "voucher-tomb", voucherDate = "2026-03-01", deletedAt = 99L))
        db.voucherDao().insert(
            voucher(id = "voucher-other", companyId = "company-2", voucherDate = "2026-03-01"),
        )

        assertThat(
            db.voucherDao().listPage("company-1", null, null, null, null, 10, 0).map { it.id },
        ).containsExactly("voucher-feb", "voucher-jan-b", "voucher-jan-a", "voucher-jan-c").inOrder()
        assertThat(
            db.voucherDao().listPage("company-1", null, null, null, null, 2, 0).map { it.id },
        ).containsExactly("voucher-feb", "voucher-jan-b").inOrder()
        assertThat(
            db.voucherDao().listPage("company-1", null, null, null, null, 2, 2).map { it.id },
        ).containsExactly("voucher-jan-a", "voucher-jan-c").inOrder()
        assertThat(
            db.voucherDao().listPage("company-1", null, null, null, null, 2, 4),
        ).isEmpty()
        assertThat(
            db.voucherDao().listAllFiltered("company-1", null, null, null, null).map { it.id },
        ).containsExactly("voucher-feb", "voucher-jan-b", "voucher-jan-a", "voucher-jan-c").inOrder()
    }

    @Test
    fun typeFilterIsCaseInsensitiveWhileRangeCountIgnoresIt(): Unit = runBlocking {
        seedCompaniesAndParties()
        db.voucherDao().insert(voucher(id = "voucher-sales", voucherType = "Sales", voucherDate = "2026-01-02"))
        db.voucherDao().insert(voucher(id = "voucher-receipt", voucherType = "Receipt", voucherDate = "2026-01-03"))
        db.voucherDao().insert(voucher(id = "voucher-purchase", voucherType = "Purchase", voucherDate = "2026-01-04"))
        db.voucherDao().insert(voucher(id = "voucher-tomb", voucherType = "Sales", deletedAt = 99L))
        db.voucherDao().insert(
            voucher(id = "voucher-other", companyId = "company-2", voucherType = "Sales"),
        )

        assertThat(
            db.voucherDao().listPage("company-1", null, null, "sales", null, 10, 0).map { it.id },
        ).containsExactly("voucher-sales")
        assertThat(
            db.voucherDao().listPage("company-1", null, null, "SALES", null, 10, 0).map { it.id },
        ).containsExactly("voucher-sales")
        assertThat(
            db.voucherDao().listPage("company-1", null, null, "receipt", null, 10, 0).map { it.id },
        ).containsExactly("voucher-receipt")
        assertThat(
            db.voucherDao().listAllFiltered("company-1", null, null, "PURCHASE", null).map { it.id },
        ).containsExactly("voucher-purchase")

        // Range count is pre-filter: every live row in range, any type.
        assertThat(db.voucherDao().countInRange("company-1", "2026-01-01", "2026-01-31")).isEqualTo(3)
        assertThat(db.voucherDao().countInRange("company-1", null, null)).isEqualTo(3)
        assertThat(db.voucherDao().countInRange("company-1", "2026-01-03", "2026-01-04")).isEqualTo(2)
        assertThat(
            db.voucherDao().observeCountInRange("company-1", "2026-01-01", "2026-01-31").first(),
        ).isEqualTo(3)
    }

    @Test
    fun searchMatchesPartyNumberNarrationAndTreatsWildcardsLiterally(): Unit = runBlocking {
        seedCompaniesAndParties()
        db.voucherDao().insert(
            voucher(
                id = "voucher-acme",
                voucherNumber = "A/0001",
                partyName = "Acme Stores",
                narration = "Tax Invoice A/0001 to Acme Stores",
            ),
        )
        db.voucherDao().insert(
            voucher(
                id = "voucher-bravo",
                voucherNumber = "A/0002",
                partyName = "Bravo Traders",
                narration = "Counter sale",
            ),
        )
        db.voucherDao().insert(
            voucher(
                id = "voucher-percent",
                voucherNumber = "A/0003",
                partyName = "Sale 100% Offer",
                narration = "Discount",
            ),
        )
        db.voucherDao().insert(
            voucher(
                id = "voucher-underscore",
                voucherNumber = "A/0004",
                partyName = "A_B Stores",
                narration = "underscore",
            ),
        )
        db.voucherDao().insert(
            voucher(
                id = "voucher-axb",
                voucherNumber = "A/0005",
                partyName = "AXB Stores",
                narration = "plain",
            ),
        )
        db.voucherDao().insert(
            voucher(
                id = "voucher-other",
                companyId = "company-2",
                voucherNumber = "A/0001",
                partyName = "Acme Stores",
                narration = "Tax Invoice A/0001 to Acme Stores",
            ),
        )

        fun page(pattern: String): List<String?> =
            runBlocking { db.voucherDao().listPage("company-1", null, null, null, pattern, 10, 0).map { it.id } }

        assertThat(page("%acme%")).containsExactly("voucher-acme")
        assertThat(page("%a/0002%")).containsExactly("voucher-bravo")
        assertThat(page("%counter%")).containsExactly("voucher-bravo")
        assertThat(page("%100\\%%")).containsExactly("voucher-percent")
        // Caller-escaped LIKE: \% / \_ match the literal characters only.
        assertThat(page("%a\\_b%")).containsExactly("voucher-underscore")
        // Without the escape `_` is a single-character wildcard, so both
        // A_B and AXB match (it is not a literal underscore).
        assertThat(page("%a_b%")).containsExactly("voucher-underscore", "voucher-axb")
        assertThat(page("%missing%")).isEmpty()
        assertThat(
            db.voucherDao().listAllFiltered("company-1", null, null, null, "%counter%").map { it.id },
        ).containsExactly("voucher-bravo")
    }

    @Test
    fun totalsSplitDebitCreditByTypeBlankNonPositiveAmountsAndApplyFilters(): Unit = runBlocking {
        seedCompaniesAndParties()
        db.voucherDao().insert(
            voucher(
                id = "voucher-sales",
                voucherType = "Sales",
                voucherDate = "2026-01-02",
                partyName = "Acme Stores",
                totalAmountPaise = 118_000L,
            ),
        )
        db.voucherDao().insert(
            voucher(
                id = "voucher-payment",
                voucherType = "Payment",
                voucherDate = "2026-01-03",
                partyName = "Acme Stores",
                totalAmountPaise = 50_000L,
            ),
        )
        db.voucherDao().insert(
            voucher(
                id = "voucher-receipt",
                voucherType = "Receipt",
                voucherDate = "2026-01-04",
                partyName = "Bravo Traders",
                totalAmountPaise = 30_000L,
            ),
        )
        db.voucherDao().insert(
            voucher(
                id = "voucher-purchase",
                voucherType = "Purchase",
                voucherDate = "2026-01-05",
                partyName = "Charlie Supplies",
                totalAmountPaise = 200_000L,
            ),
        )
        db.voucherDao().insert(
            voucher(
                id = "voucher-zero",
                voucherType = "Sales",
                voucherDate = "2026-01-06",
                partyName = "Acme Stores",
                totalAmountPaise = 0L,
            ),
        )
        db.voucherDao().insert(
            voucher(
                id = "voucher-negative",
                voucherType = "Receipt",
                voucherDate = "2026-01-07",
                partyName = "Bravo Traders",
                totalAmountPaise = -5_000L,
            ),
        )
        db.voucherDao().insert(
            voucher(id = "voucher-feb", voucherType = "Sales", voucherDate = "2026-02-01", totalAmountPaise = 9_000L),
        )
        db.voucherDao().insert(
            voucher(id = "voucher-tomb", voucherType = "Sales", totalAmountPaise = 77_000L, deletedAt = 99L),
        )
        db.voucherDao().insert(
            voucher(id = "voucher-other", companyId = "company-2", voucherType = "Sales", totalAmountPaise = 88_000L),
        )

        val january = db.voucherDao().totals("company-1", "2026-01-01", "2026-01-31", null, null)
        assertThat(january).isEqualTo(VoucherAgg(debitPaise = 168_000L, creditPaise = 230_000L, voucherCount = 6))

        val salesOnly = db.voucherDao().totals("company-1", "2026-01-01", "2026-01-31", "sales", null)
        assertThat(salesOnly).isEqualTo(VoucherAgg(debitPaise = 118_000L, creditPaise = 0L, voucherCount = 2))

        val acmeSearch = db.voucherDao().totals("company-1", "2026-01-01", "2026-01-31", null, "%acme%")
        assertThat(acmeSearch).isEqualTo(VoucherAgg(debitPaise = 168_000L, creditPaise = 0L, voucherCount = 3))

        assertThat(
            db.voucherDao().observeTotals("company-1", "2026-01-01", "2026-01-31", "sales", null).first(),
        ).isEqualTo(salesOnly)
        assertThat(db.voucherDao().totals("company-1", "2026-03-01", "2026-03-31", null, null))
            .isEqualTo(VoucherAgg(debitPaise = 0L, creditPaise = 0L, voucherCount = 0))
    }

    @Test
    fun supplierPurchaseReadsUseTypeSetAndPartyIdIsNotANamePredicate(): Unit = runBlocking {
        seedCompaniesAndParties()
        db.voucherDao().insert(
            voucher(
                id = "voucher-purchase-1",
                voucherType = "Purchase",
                partyId = "party-1",
                partyName = "Acme Supplies",
            ),
        )
        db.voucherDao().insert(
            voucher(
                id = "voucher-payment",
                voucherType = "Payment",
                partyId = null,
                partyName = "Acme  Supplies",
            ),
        )
        db.voucherDao().insert(
            voucher(
                id = "voucher-debit-note",
                voucherType = "Debit Note",
                partyId = "party-2",
                partyName = "Acme Supplies",
            ),
        )
        db.voucherDao().insert(
            voucher(id = "voucher-sales", voucherType = "Sales", partyId = "party-1", partyName = "Sales Only"),
        )
        db.voucherDao().insert(
            voucher(id = "voucher-receipt", voucherType = "Receipt", partyId = "party-1", partyName = "Receipt Only"),
        )
        db.voucherDao().insert(
            voucher(id = "voucher-tomb", voucherType = "Purchase", partyId = "party-1", deletedAt = 99L),
        )
        db.voucherDao().insert(
            voucher(
                id = "voucher-other",
                companyId = "company-2",
                voucherType = "Purchase",
                partyId = "party-2",
                partyName = "Other Company Supplies",
            ),
        )

        assertThat(db.voucherDao().countSupplierPurchaseByPartyId("company-1", "party-1")).isEqualTo(1)
        assertThat(db.voucherDao().countSupplierPurchaseByPartyId("company-1", "party-2")).isEqualTo(1)
        assertThat(db.voucherDao().countSupplierPurchaseByPartyId("company-1", "party-missing")).isEqualTo(0)
        assertThat(db.voucherDao().countSupplierPurchaseByPartyId("company-2", "party-2")).isEqualTo(1)

        // Same type set, no party_id predicate: the name scan sees every
        // purchase-side row of the company, linked or not.
        assertThat(db.voucherDao().listSupplierPurchasePartyNames("company-1"))
            .containsExactly("Acme Supplies", "Acme  Supplies", "Acme Supplies")
        assertThat(db.voucherDao().listSupplierPurchasePartyNames("company-2"))
            .containsExactly("Other Company Supplies")
    }

    @Test
    fun pageProjectionCarriesLiveCompanyScopedInvoiceAndReceiptBacklinks(): Unit = runBlocking {
        seedCompaniesAndParties()
        db.voucherDao().insert(voucher(id = "voucher-sales", voucherNumber = "A/0001"))
        db.voucherDao().insert(
            voucher(id = "voucher-receipt", voucherType = "Receipt", voucherNumber = "R/0001"),
        )
        db.voucherDao().insert(voucher(id = "voucher-plain", voucherNumber = "J/0001"))

        db.invoiceDao().insert(
            invoice(id = "invoice-1", companyId = "company-1", partyId = "party-1", voucherId = "voucher-sales"),
        )
        db.invoiceDao().insert(
            invoice(
                id = "invoice-deleted",
                companyId = "company-1",
                partyId = "party-1",
                voucherId = "voucher-plain",
                deletedAt = 99L,
            ),
        )
        db.invoiceDao().insert(
            invoice(id = "invoice-other", companyId = "company-2", partyId = "party-2", voucherId = "voucher-sales"),
        )
        db.receiptDao().insert(
            receipt(id = "receipt-1", partyId = "party-1", voucherId = "voucher-receipt"),
        )
        db.receiptDao().insert(
            receipt(
                id = "receipt-deleted",
                partyId = "party-1",
                receiptNo = "RCPT/20260105/002",
                voucherId = "voucher-plain",
                deletedAt = 99L,
            ),
        )

        val rows = db.voucherDao().listPage("company-1", null, null, null, null, 10, 0).associateBy { it.id }
        assertThat(rows.getValue("voucher-sales").invoiceId).isEqualTo("invoice-1")
        assertThat(rows.getValue("voucher-sales").receiptId).isNull()
        assertThat(rows.getValue("voucher-receipt").receiptId).isEqualTo("receipt-1")
        assertThat(rows.getValue("voucher-receipt").invoiceId).isNull()
        assertThat(rows.getValue("voucher-plain").invoiceId).isNull()
        assertThat(rows.getValue("voucher-plain").receiptId).isNull()

        val all = db.voucherDao().listAllFiltered("company-1", null, null, null, null).associateBy { it.id }
        assertThat(all.getValue("voucher-sales").invoiceId).isEqualTo("invoice-1")
        assertThat(all.getValue("voucher-receipt").receiptId).isEqualTo("receipt-1")
    }

    private suspend fun seedCompaniesAndParties() {
        db.companyDao().insert(company(id = "company-1"))
        db.companyDao().insert(company(id = "company-2"))
        db.partyDao().insert(party(id = "party-1", companyId = "company-1", name = "Acme Stores"))
        db.partyDao().insert(party(id = "party-2", companyId = "company-2", name = "Other Stores"))
    }

    private fun voucher(
        id: String,
        companyId: String = "company-1",
        voucherNumber: String = "V/0001",
        voucherType: String = "Sales",
        voucherDate: String = "2026-01-02",
        partyId: String? = "party-1",
        partyName: String = "Acme Stores",
        totalAmountPaise: Long = 118_000L,
        narration: String = "Daybook voucher",
        stateName: String? = null,
        paymentMode: String? = null,
        source: String = "app",
        tallyGuid: String? = null,
        deletedAt: Long? = null,
    ): VoucherEntity = VoucherEntity(
        id = id,
        companyId = companyId,
        voucherNumber = voucherNumber,
        voucherType = voucherType,
        voucherDate = voucherDate,
        partyId = partyId,
        partyName = partyName,
        totalAmountPaise = totalAmountPaise,
        narration = narration,
        stateName = stateName,
        paymentMode = paymentMode,
        source = source,
        tallyGuid = tallyGuid,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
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

    private fun invoice(
        id: String,
        companyId: String,
        partyId: String,
        voucherId: String?,
        deletedAt: Long? = null,
    ): InvoiceEntity = InvoiceEntity(
        id = id,
        companyId = companyId,
        invoiceNo = "A/" + id,
        invoiceDate = "2026-01-02",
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
        voucherId = voucherId,
        idempotencyKey = "idem-" + id,
        payloadFingerprint = "fp-" + id,
        source = "app",
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )

    private fun receipt(
        id: String,
        partyId: String,
        voucherId: String?,
        receiptNo: String = "RCPT/20260105/001",
        deletedAt: Long? = null,
    ): ReceiptEntity = ReceiptEntity(
        id = id,
        companyId = "company-1",
        receiptNo = receiptNo,
        receiptDate = "2026-01-05",
        partyId = partyId,
        partyName = "Acme Stores",
        partyPhone = null,
        amountPaise = 80_000L,
        paymentMode = "Cash",
        note = null,
        idempotencyKey = "idem-" + id,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
        voucherId = voucherId,
    )

    private companion object {
        val KEY = ByteArray(32) { (it + 1).toByte() }
    }
}