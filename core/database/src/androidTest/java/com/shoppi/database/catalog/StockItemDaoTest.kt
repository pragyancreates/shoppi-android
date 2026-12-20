package com.shoppi.database.catalog

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.StockItemEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StockItemDaoTest {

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
    fun insertAndReadRoundTrip() = runBlocking {
        seedCompanyAndCategory()
        val item = item(
            id = "item-1",
            companyId = "company-1",
            categoryId = "cat-1",
            sku = "STK-1",
            barcode = "ABC123",
            barcodeKey = "abc123",
        )

        db.stockItemDao().insert(item)

        assertThat(db.stockItemDao().getById("item-1")).isEqualTo(item)
        assertThat(db.stockItemDao().getBySku("company-1", "STK-1")?.id).isEqualTo("item-1")
        assertThat(db.stockItemDao().getByBarcodeKey("company-1", "abc123")?.id).isEqualTo("item-1")
        assertThat(db.stockItemDao().getBySku("company-1", "STK-NONE")).isNull()
        assertThat(db.stockItemDao().getBySku("company-2", "STK-1")).isNull()
    }

    @Test
    fun duplicateSkuRejectedPerCompanyButAllowedAcrossCompanies(): Unit = runBlocking {
        seedCompanyAndCategory()
        db.stockItemDao().insert(item(id = "item-1", companyId = "company-1", categoryId = "cat-1", sku = "STK-1"))

        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                db.stockItemDao().insert(
                    item(id = "item-2", companyId = "company-1", categoryId = "cat-1", sku = "STK-1"),
                )
            }
        }

        db.stockItemDao().insert(item(id = "item-3", companyId = "company-2", categoryId = "cat-2", sku = "STK-1"))
        assertThat(db.stockItemDao().getBySku("company-2", "STK-1")?.id).isEqualTo("item-3")
    }

    @Test
    fun duplicateBarcodeKeyRejectedPerCompanyBlankKeysCoexist(): Unit = runBlocking {
        seedCompanyAndCategory()
        db.stockItemDao().insert(
            item(id = "item-1", companyId = "company-1", categoryId = "cat-1", sku = "STK-1", barcodeKey = "abc123"),
        )

        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                db.stockItemDao().insert(
                    item(
                        id = "item-2",
                        companyId = "company-1",
                        categoryId = "cat-1",
                        sku = "STK-2",
                        barcodeKey = "abc123",
                    ),
                )
            }
        }

        // Blank barcodes normalize to a null barcodeKey and coexist (SQLite
        // exempts nulls from the unique index), per company and across.
        db.stockItemDao().insert(item(id = "item-3", companyId = "company-1", categoryId = "cat-1", sku = "STK-3"))
        db.stockItemDao().insert(item(id = "item-4", companyId = "company-1", categoryId = "cat-1", sku = "STK-4"))
        db.stockItemDao().insert(
            item(id = "item-5", companyId = "company-2", categoryId = "cat-2", sku = "STK-1", barcodeKey = "abc123"),
        )
    }

    @Test
    fun observeLiveByCompanyExcludesArchivedTombstonedAndOtherCompanies() = runBlocking {
        seedCompanyAndCategory()
        db.stockItemDao().insert(item(id = "item-active", companyId = "company-1", categoryId = "cat-1", sku = "STK-A", name = "Bravo"))
        db.stockItemDao().insert(
            item(id = "item-disc", companyId = "company-1", categoryId = "cat-1", sku = "STK-D", name = "Alpha", status = "discontinued"),
        )
        db.stockItemDao().insert(
            item(id = "item-archived", companyId = "company-1", categoryId = "cat-1", sku = "STK-X", name = "Charlie", status = "archived"),
        )
        db.stockItemDao().insert(
            item(id = "item-tomb", companyId = "company-1", categoryId = "cat-1", sku = "STK-T", name = "Delta", deletedAt = 99L),
        )
        db.stockItemDao().insert(item(id = "item-other", companyId = "company-2", categoryId = "cat-2", sku = "STK-A", name = "Echo"))

        val observed = db.stockItemDao().observeLiveByCompany("company-1").first()
        assertThat(observed.map { it.id }).containsExactly("item-disc", "item-active").inOrder()

        // getById still resolves archived rows (tombstoned rows excluded):
        // uniqueness pre-checks in the item repository must see archived SKUs.
        assertThat(db.stockItemDao().getById("item-archived")?.status).isEqualTo("archived")
        assertThat(db.stockItemDao().getById("item-tomb")).isNull()
    }

    @Test
    fun updateAppliesChangesAndGetLiveByCategoryScopesByCompany() = runBlocking {
        seedCompanyAndCategory()
        val original = item(id = "item-1", companyId = "company-1", categoryId = "cat-1", sku = "STK-1")
        db.stockItemDao().insert(original)
        db.stockItemDao().insert(item(id = "item-2", companyId = "company-1", categoryId = "cat-1", sku = "STK-2"))

        db.stockItemDao().update(
            original.copy(categoryId = "cat-other", currentStockMilli = 5_000L, rowVersion = 2L),
        )

        assertThat(db.stockItemDao().getById("item-1")?.currentStockMilli).isEqualTo(5_000L)
        assertThat(db.stockItemDao().getLiveByCategory("company-1", "cat-1").map { it.id })
            .containsExactly("item-2")
        assertThat(db.stockItemDao().getLiveByCategory("company-1", "cat-other").map { it.id })
            .containsExactly("item-1")
        assertThat(db.stockItemDao().getLiveByCategory("company-2", "cat-other")).isEmpty()
    }

    private suspend fun seedCompanyAndCategory() {
        db.companyDao().insert(company(id = "company-1"))
        db.companyDao().insert(company(id = "company-2"))
        db.categoryDao().insert(category(id = "cat-1", companyId = "company-1", name = "Televisions"))
        db.categoryDao().insert(category(id = "cat-other", companyId = "company-1", name = "Audio"))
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

    private fun item(
        id: String,
        companyId: String,
        categoryId: String,
        sku: String,
        name: String = "Widget",
        barcode: String? = null,
        barcodeKey: String? = null,
        status: String = "active",
        deletedAt: Long? = null,
    ): StockItemEntity = StockItemEntity(
        id = id,
        companyId = companyId,
        sku = sku,
        barcode = barcode,
        barcodeKey = barcodeKey,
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
        supplierId = null,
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
