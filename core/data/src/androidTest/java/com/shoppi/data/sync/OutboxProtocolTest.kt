package com.shoppi.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.CloudSessionStore
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** M23 Task 3: outbox protocol fields, stamping and sync-state key pins. */
@RunWith(AndroidJUnit4::class)
class OutboxProtocolTest {

    private lateinit var db: ShoppiDatabase
    private val clock = object : Clock {
        override fun nowMillis(): Long = 1_700_000_000_000L
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ShoppiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun writer(): OutboxWriter = OutboxWriter(
        { db.syncOutboxDao() },
        clock,
    ) { db.syncStateDao().getByKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID)?.value }

    @Test
    fun writerStampsCloudCompanyIdWhenLinked() = runBlocking {
        db.syncStateDao().put(
            SyncStateEntity(
                key = CloudSessionStore.KEY_CLOUD_COMPANY_ID,
                value = "cloud-company-1",
                updatedAt = 1L,
            ),
        )

        writer().record(
            entityType = "party",
            entityId = "party-1",
            opType = "UPSERT",
            payloadJson = "{}",
            baseRowVersion = 7L,
        )

        val row = db.syncOutboxDao().due(nowMillis = clock.nowMillis(), limit = 10).single()
        assertThat(row.companyId).isEqualTo("cloud-company-1")
        assertThat(row.attemptCount).isEqualTo(0)
        assertThat(row.nextAttemptAt).isEqualTo(0L)
        assertThat(row.status).isEqualTo("PENDING")
        assertThat(row.baseRowVersion).isEqualTo(7L)
    }

    @Test
    fun writerLeavesCompanyIdNullBeforeLinkOrInLocalMode() = runBlocking {
        writer().record(
            entityType = "company",
            entityId = "company-1",
            opType = "UPSERT",
            payloadJson = "{}",
        )

        val row = db.syncOutboxDao().due(nowMillis = clock.nowMillis(), limit = 10).single()
        assertThat(row.companyId).isNull()
    }

    @Test
    fun syncStateKeysArePinnedAndRoundTripThroughRepository() = runBlocking {
        assertThat(SyncStateKeys.SYNC_CURSOR_SEQ).isEqualTo("sync_cursor_seq")
        assertThat(SyncStateKeys.SYNC_LAST_PULL_AT).isEqualTo("sync_last_pull_at")
        assertThat(SyncStateKeys.SYNC_LAST_PUSH_AT).isEqualTo("sync_last_push_at")
        assertThat(SyncStateKeys.SYNC_LAST_RESULT).isEqualTo("sync_last_result")
        assertThat(SyncStateKeys.SYNC_LAST_ERROR).isEqualTo("sync_last_error")
        assertThat(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT).isEqualTo("sync_snapshot_verified_at")

        val repository = SyncStateRepository(db.syncStateDao(), clock)
        assertThat(repository.get(SyncStateKeys.SYNC_CURSOR_SEQ)).isNull()
        repository.put(SyncStateKeys.SYNC_CURSOR_SEQ, "42")
        repository.put(SyncStateKeys.SYNC_LAST_RESULT, "OK")
        assertThat(repository.get(SyncStateKeys.SYNC_CURSOR_SEQ)).isEqualTo("42")
        assertThat(repository.get(SyncStateKeys.SYNC_LAST_RESULT)).isEqualTo("OK")
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.updatedAt)
            .isEqualTo(clock.nowMillis())
    }
}
