package com.shoppi.app

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ShellAccountTest {
    @Test fun onlyActiveUsersInTheFirstLiveCompanyCanResume() {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), ShoppiDatabase::class.java,
        ).build()
        try {
            runBlocking {
                withTimeout(10_000) {
                    val companies = db.companyDao()
                    val users = db.localUserDao()
                    val company = CompanyEntity(
                        id = "first", name = "First", gstin = null, phone = null, email = null,
                        addressLine1 = null, addressLine2 = null, city = null, state = null,
                        stateCode = null, pincode = null, invoicePrefix = "INV", bankName = null,
                        bankAccountHolder = null, bankAccountNumber = null, bankBranch = null,
                        bankIfsc = null, shopType = null, onboardingCompletedAt = null,
                        cloudCompanyId = null, createdAt = 1, updatedAt = 1, rowVersion = 1, deletedAt = null,
                    )
                    companies.insert(company)
                    companies.insert(company.copy(id = "second", createdAt = 2))
                    val user = LocalUserEntity(
                        id = "u", companyId = "first", username = "owner", email = "owner@example.test",
                        displayName = "Owner", role = "admin", passwordHash = "", passwordSalt = "",
                        passwordParams = "", isActive = true, failedAttempts = 0, lockedUntil = null,
                        lastLoginAt = null, createdAt = 1, updatedAt = 1, rowVersion = 1, deletedAt = null,
                    )
                    users.insert(user)
                    val account = companies.observeShellAccount("u")
                    assertThat(account.first()?.companyId).isEqualTo("first")
                    users.update(user.copy(isActive = false))
                    assertThat(account.first()).isNull()
                    users.update(user.copy(deletedAt = 3))
                    assertThat(account.first()).isNull()
                    users.update(user.copy(companyId = "second"))
                    assertThat(account.first()).isNull()
                    companies.update(company.copy(deletedAt = 4))
                    assertThat(account.first()?.companyId).isEqualTo("second")
                }
            }
        } finally {
            db.close()
        }
    }
}
