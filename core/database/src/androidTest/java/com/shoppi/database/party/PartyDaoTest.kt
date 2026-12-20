package com.shoppi.database.party

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PartyDaoTest {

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
    fun insertAndObserveLiveByCompanyFiltersTombstonedTypeAndCompany(): Unit = runBlocking {
        seedCompanyAndCategory()
        db.partyDao().insert(
            party(id = "party-bravo", companyId = "company-1", name = "Bravo Traders", partyType = "customer"),
        )
        db.partyDao().insert(
            party(id = "party-alpha", companyId = "company-1", name = "alpha stores", partyType = "customer"),
        )
        db.partyDao().insert(
            party(id = "party-supplier", companyId = "company-1", name = "Charlie Supplies", partyType = "supplier"),
        )
        db.partyDao().insert(
            party(
                id = "party-tomb",
                companyId = "company-1",
                name = "Delta Deleted",
                partyType = "customer",
                deletedAt = 99L,
            ),
        )
        db.partyDao().insert(
            party(id = "party-other", companyId = "company-2", name = "Echo Other", partyType = "customer"),
        )

        val observed = db.partyDao().observeLiveByCompany("company-1", "customer").first()
        // name COLLATE NOCASE, id tie-break: alpha before Bravo.
        assertThat(observed.map { it.id }).containsExactly("party-alpha", "party-bravo").inOrder()
        assertThat(db.partyDao().observeLiveByCompany("company-1", "supplier").first().map { it.id })
            .containsExactly("party-supplier")
    }

    @Test
    fun getByIdExcludesTombstonedButIncludingTombstonedResolvesIt() = runBlocking {
        seedCompanyAndCategory()
        val tombstoned = party(
            id = "party-tomb",
            companyId = "company-1",
            name = "Delta Deleted",
            partyType = "supplier",
            deletedAt = 99L,
        )
        db.partyDao().insert(tombstoned)
        db.partyDao().insert(party(id = "party-live", companyId = "company-1", name = "Live One", partyType = "supplier"))

        assertThat(db.partyDao().getById("party-tomb")).isNull()
        assertThat(db.partyDao().getByIdIncludingTombstoned("party-tomb")).isEqualTo(tombstoned)
        assertThat(db.partyDao().getById("party-live")?.name).isEqualTo("Live One")
        assertThat(db.partyDao().getById("missing")).isNull()
        assertThat(db.partyDao().getByIdIncludingTombstoned("missing")).isNull()
    }

    @Test
    fun getLiveByNameKeyAndGetLiveByCompanyScopeByCompanyAndType(): Unit = runBlocking {
        seedCompanyAndCategory()
        db.partyDao().insert(
            party(id = "party-1", companyId = "company-1", name = "Acme Stores", partyType = "customer"),
        )
        db.partyDao().insert(
            party(id = "party-2", companyId = "company-1", name = "Acme Stores", partyType = "supplier"),
        )
        db.partyDao().insert(
            party(id = "party-3", companyId = "company-2", name = "Acme Stores", partyType = "customer"),
        )
        db.partyDao().insert(
            party(
                id = "party-tomb",
                companyId = "company-1",
                name = "Gone Stores",
                partyType = "customer",
                deletedAt = 99L,
            ),
        )

        assertThat(db.partyDao().getLiveByNameKey("company-1", "customer", "acme stores")?.id).isEqualTo("party-1")
        assertThat(db.partyDao().getLiveByNameKey("company-1", "supplier", "acme stores")?.id).isEqualTo("party-2")
        assertThat(db.partyDao().getLiveByNameKey("company-2", "customer", "acme stores")?.id).isEqualTo("party-3")
        assertThat(db.partyDao().getLiveByNameKey("company-1", "customer", "gone stores")).isNull()
        assertThat(db.partyDao().getLiveByCompany("company-1", "customer").map { it.id })
            .containsExactly("party-1")
    }

    @Test
    fun duplicateLiveNameKeyRejectedPerCompanyAndType(): Unit = runBlocking {
        seedCompanyAndCategory()
        db.partyDao().insert(
            party(id = "party-1", companyId = "company-1", name = "Acme Stores", partyType = "customer"),
        )

        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                db.partyDao().insert(
                    party(id = "party-2", companyId = "company-1", name = "ACME STORES", partyType = "customer"),
                )
            }
        }

        // Same name_key is allowed for a different type or company.
        db.partyDao().insert(
            party(id = "party-3", companyId = "company-1", name = "Acme Stores", partyType = "supplier"),
        )
        db.partyDao().insert(
            party(id = "party-4", companyId = "company-2", name = "Acme Stores", partyType = "customer"),
        )
    }

    @Test
    fun updateAppliesChanges() = runBlocking {
        seedCompanyAndCategory()
        val original = party(id = "party-1", companyId = "company-1", name = "Acme Stores", partyType = "customer")
        db.partyDao().insert(original)

        db.partyDao().update(
            original.copy(phone = "9876543210", openingBalancePaise = 12_500L, rowVersion = 2L),
        )

        val stored = db.partyDao().getById("party-1")
        assertThat(stored?.phone).isEqualTo("9876543210")
        assertThat(stored?.openingBalancePaise).isEqualTo(12_500L)
        assertThat(stored?.rowVersion).isEqualTo(2L)
    }

    @Test
    fun getLiveBySupplierReturnsArchivedAndActiveExcludingTombstonedAndOtherCompany() = runBlocking {
        seedCompanyAndCategory()
        db.stockItemDao().insert(
            item(id = "item-bravo", companyId = "company-1", categoryId = "cat-1", sku = "STK-B", name = "Bravo", supplierId = "supplier-1"),
        )
        db.stockItemDao().insert(
            item(
                id = "item-alpha",
                companyId = "company-1",
                categoryId = "cat-1",
                sku = "STK-A",
                name = "Alpha",
                supplierId = "supplier-1",
                status = "archived",
            ),
        )
        db.stockItemDao().insert(
            item(
                id = "item-tomb",
                companyId = "company-1",
                categoryId = "cat-1",
                sku = "STK-T",
                name = "Charlie",
                supplierId = "supplier-1",
                deletedAt = 99L,
            ),
        )
        db.stockItemDao().insert(
            item(id = "item-other-company", companyId = "company-2", categoryId = "cat-2", sku = "STK-O", name = "Delta", supplierId = "supplier-1"),
        )
        db.stockItemDao().insert(
            item(id = "item-other-supplier", companyId = "company-1", categoryId = "cat-1", sku = "STK-S", name = "Echo", supplierId = "supplier-2"),
        )
        db.stockItemDao().insert(
            item(id = "item-no-supplier", companyId = "company-1", categoryId = "cat-1", sku = "STK-N", name = "Foxtrot", supplierId = null),
        )

        val linked = db.stockItemDao().getLiveBySupplier("company-1", "supplier-1")
        assertThat(linked.map { it.id }).containsExactly("item-alpha", "item-bravo").inOrder()
        assertThat(db.stockItemDao().countLiveBySupplier("company-1", "supplier-1")).isEqualTo(2)
        assertThat(db.stockItemDao().countLiveBySupplier("company-2", "supplier-1")).isEqualTo(1)
        assertThat(db.stockItemDao().countLiveBySupplier("company-1", "supplier-missing")).isEqualTo(0)
    }

    private suspend fun seedCompanyAndCategory() {
        db.companyDao().insert(company(id = "company-1"))
        db.companyDao().insert(company(id = "company-2"))
        db.categoryDao().insert(category(id = "cat-1", companyId = "company-1", name = "Televisions"))
        db.categoryDao().insert(category(id = "cat-2", companyId = "company-2", name = "Televisions"))
    }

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

    private fun category(id: String, companyId: String, name: String): CategoryEntity = CategoryEntity(
        id = id,
        companyId = companyId,
        name = name,
        slug = name.lowercase(),
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun party(
        id: String,
        companyId: String,
        name: String,
        partyType: String,
        deletedAt: Long? = null,
    ): PartyEntity = PartyEntity(
        id = id,
        companyId = companyId,
        name = name,
        nameKey = name.trim().lowercase(),
        partyType = partyType,
        parentGroup = if (partyType == "supplier") "Sundry Creditors" else "Sundry Debtors",
        balanceType = if (partyType == "supplier") "Cr" else "Dr",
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
        deletedAt = deletedAt,
    )

    private fun item(
        id: String,
        companyId: String,
        categoryId: String,
        sku: String,
        name: String = "Widget",
        supplierId: String? = null,
        status: String = "active",
        deletedAt: Long? = null,
    ): StockItemEntity = StockItemEntity(
        id = id,
        companyId = companyId,
        sku = sku,
        barcode = null,
        barcodeKey = null,
        name = name,
        brand = null,
        modelNo = null,
        categoryId = categoryId,
        sourceName = name,
        hsnSac = null,
        gstRateBp = 1_800L,
        unit = "Nos",
        currentStockMilli = 0L,
        reorderPointMilli = 10_000L,
        costPricePaise = 0L,
        sellingPricePaise = 0L,
        supplierId = supplierId,
        status = status,
        isStockTracked = true,
        attributesJson = "{}",
        presetKey = null,
        modelNoNotApplicable = false,
        needsReview = false,
        tallyGuid = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )
}
