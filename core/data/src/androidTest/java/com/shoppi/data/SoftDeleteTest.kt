package com.shoppi.data

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.sync.SyncStateRepository
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SoftDeleteTest {

    private lateinit var context: Context
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: TestClock
    private lateinit var softDelete: SoftDelete

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ShoppiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        clock = TestClock(now = 2_000L)
        softDelete = SoftDelete(clock)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun companyTombstoneIsAbsentFromReadsAndStampsSyncColumns() = runBlocking {
        val company = company(id = "company-1")
        db.companyDao().insert(company)

        val tombstone = softDelete.deleteCompany(company)
        db.companyDao().update(tombstone)

        assertThat(tombstone.deletedAt).isEqualTo(2_000L)
        assertThat(tombstone.updatedAt).isEqualTo(2_000L)
        assertThat(tombstone.rowVersion).isEqualTo(2L)
        assertThat(db.companyDao().getById("company-1")).isNull()
        assertThat(db.companyDao().observeById("company-1").first()).isNull()
    }

    @Test
    fun userTombstoneIsAbsentFromReadsRewritesIdentifiersAndStampsSyncColumns() = runBlocking {
        db.companyDao().insert(company(id = "company-1"))
        val user = user(id = "user-1", companyId = "company-1")
        db.localUserDao().insert(user)

        val tombstone = softDelete.deleteUser(user)
        db.localUserDao().update(tombstone)

        assertThat(tombstone.username).isEqualTo("alice~deleted~user-1")
        assertThat(tombstone.email).isEqualTo("alice@example.com~deleted~user-1")
        assertThat(tombstone.deletedAt).isEqualTo(2_000L)
        assertThat(tombstone.updatedAt).isEqualTo(2_000L)
        assertThat(tombstone.rowVersion).isEqualTo(2L)
        assertThat(db.localUserDao().findByIdentifier("alice")).isNull()
        assertThat(db.localUserDao().findByIdentifier("alice@example.com")).isNull()
        assertThat(db.localUserDao().observeUsers("company-1").first()).isEmpty()
        assertThat(db.localUserDao().countActiveAdmins("company-1")).isEqualTo(0)
    }

    @Test
    fun liveUserWithSameUsernameAndEmailCanBeCreatedAfterTombstone() = runBlocking {
        db.companyDao().insert(company(id = "company-1"))
        val user = user(id = "user-1", companyId = "company-1")
        db.localUserDao().insert(user)
        db.localUserDao().update(softDelete.deleteUser(user))

        val recreated = user(id = "user-2", companyId = "company-1")
        db.localUserDao().insert(recreated)

        assertThat(db.localUserDao().findByIdentifier("alice")?.id).isEqualTo("user-2")
        assertThat(db.localUserDao().findByIdentifier("alice@example.com")?.id).isEqualTo("user-2")
    }

    @Test
    fun restoreUserStripsSuffixClearsTombstoneAndBumpsVersion() = runBlocking {
        db.companyDao().insert(company(id = "company-1"))
        val user = user(id = "user-1", companyId = "company-1")
        db.localUserDao().insert(user)
        val tombstone = softDelete.deleteUser(user)
        db.localUserDao().update(tombstone)

        clock.now = 3_000L
        val restored = softDelete.restoreUser(tombstone)
        db.localUserDao().update(restored)

        assertThat(restored.username).isEqualTo("alice")
        assertThat(restored.email).isEqualTo("alice@example.com")
        assertThat(restored.deletedAt).isNull()
        assertThat(restored.updatedAt).isEqualTo(3_000L)
        assertThat(restored.rowVersion).isEqualTo(3L)
        assertThat(db.localUserDao().findByIdentifier("alice")?.id).isEqualTo("user-1")
        assertThat(db.localUserDao().findByIdentifier("alice@example.com")?.id).isEqualTo("user-1")
    }

    @Test
    fun restoringAlreadyLiveUserIsNoOp() = runBlocking {
        val user = user(id = "user-1", companyId = "company-1")

        val restored = softDelete.restoreUser(user)

        assertThat(restored).isEqualTo(user)
    }

    @Test
    fun restoreUserFailsWhenOriginalIdentifierWasReused() {
        runBlocking {
            db.companyDao().insert(company(id = "company-1"))
            val user = user(id = "user-1", companyId = "company-1")
            db.localUserDao().insert(user)
            val tombstone = softDelete.deleteUser(user)
            db.localUserDao().update(tombstone)
            db.localUserDao().insert(user(id = "user-2", companyId = "company-1"))

            val restored = softDelete.restoreUser(tombstone)
            assertThrows(SQLiteConstraintException::class.java) {
                runBlocking { db.localUserDao().update(restored) }
            }
        }
    }

    @Test
    fun deletingUserTwiceIsIdempotent() = runBlocking {
        val user = user(id = "user-1", companyId = "company-1")

        val first = softDelete.deleteUser(user)
        clock.now = 9_999L
        val second = softDelete.deleteUser(first)

        assertThat(second).isEqualTo(first)
        assertThat(second.username).isEqualTo("alice~deleted~user-1")
        assertThat(second.email).isEqualTo("alice@example.com~deleted~user-1")
        assertThat(second.deletedAt).isEqualTo(2_000L)
        assertThat(second.updatedAt).isEqualTo(2_000L)
        assertThat(second.rowVersion).isEqualTo(2L)
    }

    @Test
    fun deletingCompanyTwiceIsIdempotent() = runBlocking {
        val company = company(id = "company-1")

        val first = softDelete.deleteCompany(company)
        clock.now = 9_999L
        val second = softDelete.deleteCompany(first)

        assertThat(second).isEqualTo(first)
        assertThat(second.deletedAt).isEqualTo(2_000L)
        assertThat(second.updatedAt).isEqualTo(2_000L)
        assertThat(second.rowVersion).isEqualTo(2L)
    }

    @Test
    fun syncStateCursorRoundTripsWithStampedUpdatedAt() = runBlocking {
        val repository = SyncStateRepository(db.syncStateDao(), clock)

        repository.put("last_pull_cursor", "cursor-1")

        assertThat(repository.get("last_pull_cursor")).isEqualTo("cursor-1")
        assertThat(db.syncStateDao().getByKey("last_pull_cursor")?.updatedAt).isEqualTo(2_000L)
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
    ): LocalUserEntity = LocalUserEntity(
        id = id,
        companyId = companyId,
        username = username,
        email = email,
        displayName = "Alice",
        role = "admin",
        passwordHash = "hash",
        passwordSalt = "salt",
        passwordParams = "params",
        isActive = true,
        failedAttempts = 0,
        lockedUntil = null,
        lastLoginAt = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }
}
