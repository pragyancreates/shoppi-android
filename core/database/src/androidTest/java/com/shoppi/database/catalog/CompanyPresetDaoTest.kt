package com.shoppi.database.catalog

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyPresetEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompanyPresetDaoTest {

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
    fun insertIgnoreIsIdempotentAndKeysObserveSorted() = runBlocking {
        db.companyDao().insert(company(id = "company-1"))
        db.companyDao().insert(company(id = "company-2"))
        val television = preset(companyId = "company-1", presetKey = "television", createdAt = 2L)
        db.companyPresetDao().insertIgnore(television)
        // Re-enabling an already-enabled preset is a no-op (web enable uses
        // upsert-ignore-duplicates): the original row survives untouched.
        db.companyPresetDao().insertIgnore(television.copy(createdAt = 9L))
        db.companyPresetDao().insertIgnore(preset(companyId = "company-1", presetKey = "ac", source = "system"))
        db.companyPresetDao().insertIgnore(preset(companyId = "company-2", presetKey = "television"))

        assertThat(db.companyPresetDao().countByCompany("company-1")).isEqualTo(2)
        assertThat(db.companyPresetDao().observeKeysByCompany("company-1").first())
            .containsExactly("ac", "television")
            .inOrder()
        assertThat(db.companyPresetDao().getKeysByCompany("company-2")).containsExactly("television")
        val stored = db.companyPresetDao().getByKey("company-1", "television")
        assertThat(stored?.createdAt).isEqualTo(2L)
    }

    @Test
    fun upsertReplacesExistingRowAndDeleteRemovesIt() = runBlocking {
        db.companyDao().insert(company(id = "company-1"))
        db.companyPresetDao().upsert(preset(companyId = "company-1", presetKey = "custom_foo_abc123", source = "custom", createdAt = 1L))
        db.companyPresetDao().upsert(preset(companyId = "company-1", presetKey = "custom_foo_abc123", source = "custom", createdAt = 7L))

        assertThat(db.companyPresetDao().countByCompany("company-1")).isEqualTo(1)
        assertThat(db.companyPresetDao().getByKey("company-1", "custom_foo_abc123")?.createdAt).isEqualTo(7L)

        assertThat(db.companyPresetDao().delete("company-1", "custom_foo_abc123")).isEqualTo(1)
        assertThat(db.companyPresetDao().delete("company-1", "custom_foo_abc123")).isEqualTo(0)
        assertThat(db.companyPresetDao().countByCompany("company-1")).isEqualTo(0)
        assertThat(db.companyPresetDao().getByKey("company-1", "custom_foo_abc123")).isNull()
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

    private fun preset(
        companyId: String,
        presetKey: String,
        source: String = "system",
        createdAt: Long = 1L,
    ): CompanyPresetEntity = CompanyPresetEntity(
        companyId = companyId,
        presetKey = presetKey,
        source = source,
        createdAt = createdAt,
    )
}
