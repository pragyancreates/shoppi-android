package com.shoppi.database.catalog

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StockMovementDaoTest {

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
    fun insertAndObserveByItemReturnsNewestFirst() = runBlocking {
        seedItem()
        val oldest = movement(id = "mov-1", itemId = "item-1", createdAt = 1L)
        val newest = movement(id = "mov-3", itemId = "item-1", createdAt = 3L, type = "adjustment", delta = -500L)
        val middle = movement(id = "mov-2", itemId = "item-1", createdAt = 2L)
        db.stockMovementDao().insert(oldest)
        db.stockMovementDao().insert(newest)
        db.stockMovementDao().insert(middle)
        db.stockMovementDao().insert(movement(id = "mov-other", itemId = "item-2", createdAt = 9L))

        val observed = db.stockMovementDao().observeByItem("company-1", "item-1").first()
        assertThat(observed.map { it.id }).containsExactly("mov-3", "mov-2", "mov-1").inOrder()
        assertThat(db.stockMovementDao().getById("mov-3")).isEqualTo(newest)
        assertThat(db.stockMovementDao().observeByItem("company-2", "item-1").first()).isEmpty()
    }

    @Test
    fun tombstonedMovementIsInvisibleToLedgerReads() = runBlocking {
        seedItem()
        db.stockMovementDao().insert(movement(id = "mov-live", itemId = "item-1", createdAt = 2L))
        db.stockMovementDao().insert(movement(id = "mov-tomb", itemId = "item-1", createdAt = 3L))

        // Direct tombstone update (no DAO update exists on the append-only
        // ledger, mirroring the raw-delete fixture below): sync may set
        // deleted_at later, and reads must then hide the row.
        db.openHelper.writableDatabase.execSQL(
            "UPDATE stock_movements SET deleted_at = ? WHERE id = ?",
            arrayOf<Any?>(99L, "mov-tomb"),
        )

        val observed = db.stockMovementDao().observeByItem("company-1", "item-1").first()
        assertThat(observed.map { it.id }).containsExactly("mov-live").inOrder()
        assertThat(db.stockMovementDao().getById("mov-tomb")).isNull()
        assertThat(db.stockMovementDao().getById("mov-live")?.id).isEqualTo("mov-live")
    }

    @Test
    fun hardDeletingItemPreservesMovementWithNullItemId() = runBlocking {
        seedItem()
        db.stockMovementDao().insert(movement(id = "mov-1", itemId = "item-1", createdAt = 1L))

        // No hard-delete exists on StockItemDao (archive is a status update);
        // this raw delete only proves the ledger FK is ON DELETE SET NULL,
        // mirroring web mig 00021 (ledger rows survive item removal).
        db.openHelper.writableDatabase.execSQL(
            "DELETE FROM stock_items WHERE id = ?",
            arrayOf<Any?>("item-1"),
        )

        assertThat(db.stockMovementDao().getById("mov-1")?.itemId).isNull()
        assertThat(db.stockMovementDao().getById("mov-1")?.movementType).isEqualTo("opening")
    }

    private suspend fun seedItem() {
        db.companyDao().insert(company(id = "company-1"))
        db.companyDao().insert(company(id = "company-2"))
        db.categoryDao().insert(category(id = "cat-1", companyId = "company-1"))
        db.categoryDao().insert(category(id = "cat-2", companyId = "company-2"))
        db.stockItemDao().insert(item(id = "item-1", companyId = "company-1", categoryId = "cat-1", sku = "STK-1"))
        db.stockItemDao().insert(item(id = "item-2", companyId = "company-2", categoryId = "cat-2", sku = "STK-1"))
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

    private fun category(id: String, companyId: String): CategoryEntity = CategoryEntity(
        id = id,
        companyId = companyId,
        name = "Televisions",
        slug = "televisions",
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun item(id: String, companyId: String, categoryId: String, sku: String): StockItemEntity =
        StockItemEntity(
            id = id,
            companyId = companyId,
            sku = sku,
            barcode = null,
            barcodeKey = null,
            name = "Widget",
            brand = null,
            modelNo = null,
            categoryId = categoryId,
            sourceName = "Widget",
            hsnSac = null,
            gstRateBp = 1_800L,
            unit = "Nos",
            currentStockMilli = 0L,
            reorderPointMilli = 10_000L,
            costPricePaise = 0L,
            sellingPricePaise = 0L,
            supplierId = null,
            status = "active",
            isStockTracked = true,
            attributesJson = "{}",
            presetKey = null,
            modelNoNotApplicable = false,
            needsReview = false,
            tallyGuid = null,
            createdAt = 1L,
            updatedAt = 1L,
            rowVersion = 1L,
            deletedAt = null,
        )

    private fun movement(
        id: String,
        itemId: String?,
        createdAt: Long,
        type: String = "opening",
        delta: Long = 1_000L,
    ): StockMovementEntity = StockMovementEntity(
        id = id,
        companyId = "company-1",
        itemId = itemId,
        movementType = type,
        quantityDeltaMilli = delta,
        referenceType = "manual",
        referenceId = null,
        referenceNo = "Item created",
        notes = null,
        performedBy = "user-1",
        createdAt = createdAt,
        updatedAt = createdAt,
        rowVersion = 1L,
        deletedAt = null,
    )
}
