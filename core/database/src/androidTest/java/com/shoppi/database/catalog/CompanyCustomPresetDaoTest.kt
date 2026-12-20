package com.shoppi.database.catalog

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompanyCustomPresetDaoTest {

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
    fun insertGetByKeyAndUpdateArchiving(): Unit = runBlocking {
        seed()
        val custom = custom(id = "custom-1", companyId = "company-1", key = "custom_foo_abc123", categoryId = "cat-1")
        db.companyCustomPresetDao().insert(custom)

        assertThat(db.companyCustomPresetDao().getByKey("company-1", "custom_foo_abc123")).isEqualTo(custom)
        assertThat(db.companyCustomPresetDao().getById("custom-1")).isEqualTo(custom)
        assertThat(db.companyCustomPresetDao().observeActiveByCompany("company-1").first().map { it.id })
            .containsExactly("custom-1")

        // Archive is an update flipping isActive (web semantics): the row
        // stays resolvable by key so existing items keep their preset, but
        // drops out of the active list.
        db.companyCustomPresetDao().update(custom.copy(isActive = false, updatedAt = 2L, rowVersion = 2L))
        assertThat(db.companyCustomPresetDao().observeActiveByCompany("company-1").first()).isEmpty()
        assertThat(db.companyCustomPresetDao().getByKey("company-1", "custom_foo_abc123")?.isActive).isFalse()
        assertThat(db.companyCustomPresetDao().observeLiveByCompany("company-1").first().map { it.id })
            .containsExactly("custom-1")
    }

    @Test
    fun duplicateKeyRejectedPerCompanyButAllowedAcrossCompanies(): Unit = runBlocking {
        seed()
        db.companyCustomPresetDao().insert(
            custom(id = "custom-1", companyId = "company-1", key = "custom_foo_abc123", categoryId = "cat-1"),
        )

        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                db.companyCustomPresetDao().insert(
                    custom(id = "custom-2", companyId = "company-1", key = "custom_foo_abc123", categoryId = "cat-1"),
                )
            }
        }

        db.companyCustomPresetDao().insert(
            custom(id = "custom-3", companyId = "company-2", key = "custom_foo_abc123", categoryId = "cat-2"),
        )
        assertThat(db.companyCustomPresetDao().getByKey("company-2", "custom_foo_abc123")?.id).isEqualTo("custom-3")
    }

    @Test
    fun liveQueriesExcludeTombstones() = runBlocking {
        seed()
        db.companyCustomPresetDao().insert(
            custom(id = "custom-gone", companyId = "company-1", key = "custom_gone_abc123", categoryId = "cat-1", deletedAt = 99L),
        )

        assertThat(db.companyCustomPresetDao().observeLiveByCompany("company-1").first()).isEmpty()
        assertThat(db.companyCustomPresetDao().observeActiveByCompany("company-1").first()).isEmpty()
        assertThat(db.companyCustomPresetDao().getByKey("company-1", "custom_gone_abc123")).isNull()
        assertThat(db.companyCustomPresetDao().getById("custom-gone")).isNull()
    }

    private suspend fun seed() {
        db.companyDao().insert(company(id = "company-1"))
        db.companyDao().insert(company(id = "company-2"))
        db.categoryDao().insert(category(id = "cat-1", companyId = "company-1"))
        db.categoryDao().insert(category(id = "cat-2", companyId = "company-2"))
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

    private fun custom(
        id: String,
        companyId: String,
        key: String,
        categoryId: String,
        isActive: Boolean = true,
        deletedAt: Long? = null,
    ): CompanyCustomPresetEntity = CompanyCustomPresetEntity(
        id = id,
        companyId = companyId,
        key = key,
        label = "Foo",
        basePresetKey = null,
        fieldsJson = "[]",
        defaultHsn = null,
        defaultGstPercent = 18,
        defaultUnit = "Nos",
        defaultIsStockTracked = true,
        hasModelNo = false,
        categoryId = categoryId,
        isActive = isActive,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )
}
