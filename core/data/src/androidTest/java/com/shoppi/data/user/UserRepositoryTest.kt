package com.shoppi.data.user

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.PasswordHash
import com.shoppi.data.auth.PasswordHasher
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.Executors

@RunWith(AndroidJUnit4::class)
class UserRepositoryTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var databaseName: String
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: TestClock
    private lateinit var hasher: FakePasswordHasher
    private lateinit var repository: UserRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dataStoreFile = File(context.cacheDir, "shoppi_user_test_" + System.nanoTime() + ".preferences_pb")
        databaseName = "shoppi_user_test_" + System.nanoTime() + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = TestClock(now = NOW)
        hasher = FakePasswordHasher()
        db = runBlocking { dbProvider.database() }
        repository = UserRepository(
            transactionRunner = TransactionRunner(dbProvider),
            localUserDao = db.localUserDao(),
            passwordHasher = hasher,
            clock = clock,
            softDelete = SoftDelete(clock),
            outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        )
        runBlocking {
            db.companyDao().insert(company(OTHER_COMPANY_ID))
            db.companyDao().insert(company(COMPANY_ID))
            db.localUserDao().insert(adminUser())
        }
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) {
            db.close()
        }
        runBlocking { keyManager.clearForTests() }
        if (::dataStoreScope.isInitialized) {
            dataStoreScope.cancel()
            runBlocking { dataStoreScope.coroutineContext[Job]?.join() }
        }
        context.deleteDatabase(databaseName)
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete()
        File(dbPath + "-shm").delete()
        dataStoreFile.delete()
    }

    @Test
    fun addUserStoresAdminAndInventorWithSecretFreeOutbox() {
        runBlocking {
            hasher.expectedPassword = "BobPass1!"
            val adminResult = repository.addUser(
                ADMIN_ID,
                UserDraft("Bob Admin", "bob", "bob@example.com", Role.ADMIN),
                "BobPass1!".toCharArray(),
            )
            val inventorResult = repository.addUser(
                ADMIN_ID,
                UserDraft("Carol Inventor", "carol", "carol@example.com", Role.INVENTOR),
                "CarolPass2!".toCharArray(),
            )

            assertThat(adminResult).isEqualTo(UserMutationResult.Success)
            assertThat(inventorResult).isEqualTo(UserMutationResult.Success)

            val admin = db.localUserDao().findByIdentifier("BOB")
            assertThat(admin).isNotNull()
            assertThat(admin!!.companyId).isEqualTo(COMPANY_ID)
            assertThat(admin.role).isEqualTo("admin")
            assertThat(admin.passwordHash).isEqualTo("fake-hash-1")
            assertThat(admin.passwordSalt).isEmpty()
            assertThat(admin.passwordParams).isEmpty()
            assertThat(admin.isActive).isTrue()
            assertThat(admin.failedAttempts).isEqualTo(0)
            assertThat(admin.lockedUntil).isNull()
            assertThat(admin.lastLoginAt).isNull()
            assertThat(admin.createdAt).isEqualTo(NOW)
            assertThat(admin.updatedAt).isEqualTo(NOW)
            assertThat(admin.rowVersion).isEqualTo(1L)
            assertThat(admin.deletedAt).isNull()
            assertThat(hasher.verify("BobPass1!".toCharArray(), admin.passwordHash)).isTrue()

            val inventor = db.localUserDao().findByIdentifier("carol@example.com")
            assertThat(inventor).isNotNull()
            assertThat(inventor!!.role).isEqualTo("inventor")
            assertThat(inventor.passwordHash).isEqualTo("fake-hash-2")
            assertThat(inventor.passwordSalt).isEmpty()
            assertThat(inventor.passwordParams).isEmpty()

            val outbox = db.syncOutboxDao().pending(limit = 10)
            assertThat(outbox).hasSize(2)
            val adminOutbox = outbox.single { it.entityId == admin.id }
            assertThat(adminOutbox.entityType).isEqualTo("user")
            assertThat(adminOutbox.opType).isEqualTo("UPSERT")
            assertThat(adminOutbox.payloadJson).doesNotContain("fake-hash-1")
            assertThat(adminOutbox.payloadJson).doesNotContain("BobPass1!")
            assertThat(adminOutbox.payloadJson).doesNotContain("passwordHash")
            val adminPayload = JSONObject(adminOutbox.payloadJson)
            assertThat(adminPayload.getString("id")).isEqualTo(admin.id)
            assertThat(adminPayload.getString("username")).isEqualTo("bob")
            assertThat(adminPayload.getString("role")).isEqualTo("admin")
            assertThat(adminPayload.has("passwordHash")).isFalse()
            assertThat(adminPayload.has("passwordSalt")).isFalse()
            assertThat(adminPayload.has("passwordParams")).isFalse()

            val inventorOutbox = outbox.single { it.entityId == inventor.id }
            assertThat(inventorOutbox.opType).isEqualTo("UPSERT")
            assertThat(inventorOutbox.payloadJson).doesNotContain("fake-hash-2")
            assertThat(inventorOutbox.payloadJson).doesNotContain("CarolPass2!")
        }
    }

    @Test
    fun duplicateUsernameCaseInsensitivelyFailsAndRollsBack() {
        runBlocking {
            val result = repository.addUser(
                ADMIN_ID,
                UserDraft("Alice Clone", "ALICE", "other@example.com", Role.INVENTOR),
                "SomePass1!".toCharArray(),
            )

            val failure = result as UserMutationResult.Failure
            assertThat(failure.reason).isEqualTo(UserFailure.DUPLICATE_USERNAME)
            assertThat(db.localUserDao().observeUsers(COMPANY_ID).first()).hasSize(1)
            assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        }
    }

    @Test
    fun duplicateEmailCaseInsensitivelyFailsAndRollsBack() {
        runBlocking {
            val result = repository.addUser(
                ADMIN_ID,
                UserDraft("Alice Clone", "alice2", "ALICE@EXAMPLE.COM", Role.INVENTOR),
                "SomePass1!".toCharArray(),
            )

            val failure = result as UserMutationResult.Failure
            assertThat(failure.reason).isEqualTo(UserFailure.DUPLICATE_EMAIL)
            assertThat(db.localUserDao().observeUsers(COMPANY_ID).first()).hasSize(1)
            assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        }
    }

    @Test
    fun inventorActorIsDeniedOnEveryMutationAndNothingIsWritten() {
        runBlocking {
            db.localUserDao().insert(
                userEntity(
                    id = INVENTOR_ACTOR_ID,
                    username = "ivy",
                    email = "ivy@example.com",
                    displayName = "Ivy Inventor",
                    role = "inventor",
                ),
            )

            assertThrows(PermissionDeniedException::class.java) {
                runBlocking {
                    repository.addUser(
                        INVENTOR_ACTOR_ID,
                        UserDraft("New User", "newbie", "newbie@example.com", Role.INVENTOR),
                        "SomePass1!".toCharArray(),
                    )
                }
            }
            assertThrows(PermissionDeniedException::class.java) {
                runBlocking { repository.updateRole(INVENTOR_ACTOR_ID, ADMIN_ID, Role.INVENTOR) }
            }
            assertThrows(PermissionDeniedException::class.java) {
                runBlocking { repository.setActive(INVENTOR_ACTOR_ID, ADMIN_ID, false) }
            }
            assertThrows(PermissionDeniedException::class.java) {
                runBlocking {
                    repository.resetPassword(INVENTOR_ACTOR_ID, ADMIN_ID, "SomePass1!".toCharArray())
                }
            }
            assertThrows(PermissionDeniedException::class.java) {
                runBlocking { repository.deleteUser(INVENTOR_ACTOR_ID, ADMIN_ID) }
            }

            val admin = db.localUserDao().getById(ADMIN_ID)
            assertThat(admin).isNotNull()
            assertThat(admin!!.role).isEqualTo("admin")
            assertThat(admin.isActive).isTrue()
            assertThat(admin.passwordHash).isEqualTo("seed-hash")
            assertThat(admin.rowVersion).isEqualTo(1L)
            assertThat(db.localUserDao().observeUsers(COMPANY_ID).first()).hasSize(2)
            assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        }
    }

    @Test
    fun inactiveAdminActorIsDeniedAndNothingIsWritten() {
        runBlocking {
            db.localUserDao().insert(
                userEntity(
                    id = "inactive-admin",
                    username = "inactive",
                    email = "inactive@example.com",
                    displayName = "Inactive Admin",
                    role = "admin",
                    isActive = false,
                ),
            )

            assertThrows(PermissionDeniedException::class.java) {
                runBlocking {
                    repository.addUser(
                        "inactive-admin",
                        UserDraft("New User", "newbie", "newbie@example.com", Role.INVENTOR),
                        "SomePass1!".toCharArray(),
                    )
                }
            }
            assertThat(db.localUserDao().observeUsers(COMPANY_ID).first()).hasSize(2)
            assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        }
    }

    @Test
    fun lastActiveAdminCannotBeDemoted() {
        runBlocking {
            val result = repository.updateRole(ADMIN_ID, ADMIN_ID, Role.INVENTOR)

            val failure = result as UserMutationResult.Failure
            assertThat(failure.reason).isEqualTo(UserFailure.LAST_ADMIN)
            val admin = db.localUserDao().getById(ADMIN_ID)
            assertThat(admin!!.role).isEqualTo("admin")
            assertThat(admin.rowVersion).isEqualTo(1L)
            assertThat(admin.updatedAt).isEqualTo(100L)
            assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        }
    }

    @Test
    fun lastActiveAdminCannotBeDeactivated() {
        runBlocking {
            val result = repository.setActive(ADMIN_ID, ADMIN_ID, false)

            val failure = result as UserMutationResult.Failure
            assertThat(failure.reason).isEqualTo(UserFailure.LAST_ADMIN)
            val admin = db.localUserDao().getById(ADMIN_ID)
            assertThat(admin!!.isActive).isTrue()
            assertThat(admin.rowVersion).isEqualTo(1L)
            assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        }
    }

    @Test
    fun lastActiveAdminCannotBeDeleted() {
        runBlocking {
            val result = repository.deleteUser(ADMIN_ID, ADMIN_ID)

            val failure = result as UserMutationResult.Failure
            assertThat(failure.reason).isEqualTo(UserFailure.LAST_ADMIN)
            val admin = db.localUserDao().getById(ADMIN_ID)
            assertThat(admin).isNotNull()
            assertThat(admin!!.deletedAt).isNull()
            assertThat(admin.username).isEqualTo("alice")
            assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        }
    }

    @Test
    fun withTwoAdminsOneCanBeDemotedDeactivatedReactivatedAndDeleted() {
        runBlocking {
            db.localUserDao().insert(
                userEntity(
                    id = SECOND_ADMIN_ID,
                    username = "dave",
                    email = "dave@example.com",
                    displayName = "Dave Admin",
                    role = "admin",
                ),
            )
            assertThat(db.localUserDao().countActiveAdmins(COMPANY_ID)).isEqualTo(2)

            clock.now = NOW + 1_000L
            assertThat(repository.updateRole(ADMIN_ID, SECOND_ADMIN_ID, Role.INVENTOR))
                .isEqualTo(UserMutationResult.Success)
            var second = db.localUserDao().getById(SECOND_ADMIN_ID)
            assertThat(second!!.role).isEqualTo("inventor")
            assertThat(second.rowVersion).isEqualTo(2L)
            assertThat(second.updatedAt).isEqualTo(NOW + 1_000L)

            assertThat(repository.updateRole(ADMIN_ID, SECOND_ADMIN_ID, Role.ADMIN))
                .isEqualTo(UserMutationResult.Success)
            second = db.localUserDao().getById(SECOND_ADMIN_ID)
            assertThat(second!!.role).isEqualTo("admin")
            assertThat(second.rowVersion).isEqualTo(3L)

            assertThat(repository.setActive(ADMIN_ID, SECOND_ADMIN_ID, false))
                .isEqualTo(UserMutationResult.Success)
            second = db.localUserDao().getById(SECOND_ADMIN_ID)
            assertThat(second!!.isActive).isFalse()
            assertThat(second.rowVersion).isEqualTo(4L)
            assertThat(db.localUserDao().countActiveAdmins(COMPANY_ID)).isEqualTo(1)

            assertThat(repository.setActive(ADMIN_ID, SECOND_ADMIN_ID, true))
                .isEqualTo(UserMutationResult.Success)
            second = db.localUserDao().getById(SECOND_ADMIN_ID)
            assertThat(second!!.isActive).isTrue()
            assertThat(second.rowVersion).isEqualTo(5L)
            assertThat(db.localUserDao().countActiveAdmins(COMPANY_ID)).isEqualTo(2)

            clock.now = NOW + 2_000L
            assertThat(repository.deleteUser(ADMIN_ID, SECOND_ADMIN_ID))
                .isEqualTo(UserMutationResult.Success)
            assertThat(db.localUserDao().getById(SECOND_ADMIN_ID)).isNull()
            assertThat(db.localUserDao().countActiveAdmins(COMPANY_ID)).isEqualTo(1)

            val outbox = db.syncOutboxDao().pending(limit = 10)
            assertThat(outbox).hasSize(5)
            assertThat(outbox.count { it.opType == "UPSERT" }).isEqualTo(4)
            assertThat(outbox.count { it.opType == "DELETE" }).isEqualTo(1)
            assertThat(outbox.all { it.entityType == "user" && it.entityId == SECOND_ADMIN_ID }).isTrue()
        }
    }

    @Test
    fun resetPasswordChangesHashResetsLockoutAndWritesSecretFreeOutbox() {
        runBlocking {
            db.localUserDao().insert(
                userEntity(
                    id = "user-bob",
                    username = "bob",
                    email = "bob@example.com",
                    displayName = "Bob",
                    role = "inventor",
                    passwordHash = "old-hash",
                    failedAttempts = 4,
                    lockedUntil = 123_456L,
                    rowVersion = 3L,
                ),
            )
            hasher.expectedPassword = "NewPass9!"
            clock.now = NOW + 5_000L

            val result = repository.resetPassword(ADMIN_ID, "user-bob", "NewPass9!".toCharArray())

            assertThat(result).isEqualTo(UserMutationResult.Success)
            val bob = db.localUserDao().getById("user-bob")
            assertThat(bob).isNotNull()
            assertThat(bob!!.passwordHash).isEqualTo("fake-hash-1")
            assertThat(bob.passwordHash).isNotEqualTo("old-hash")
            assertThat(bob.passwordSalt).isEmpty()
            assertThat(bob.passwordParams).isEmpty()
            assertThat(bob.failedAttempts).isEqualTo(0)
            assertThat(bob.lockedUntil).isNull()
            assertThat(bob.rowVersion).isEqualTo(4L)
            assertThat(bob.updatedAt).isEqualTo(NOW + 5_000L)
            assertThat(bob.createdAt).isEqualTo(100L)
            assertThat(hasher.verify("NewPass9!".toCharArray(), bob.passwordHash)).isTrue()

            val outbox = db.syncOutboxDao().pending(limit = 10)
            assertThat(outbox).hasSize(1)
            val row = outbox.single()
            assertThat(row.entityType).isEqualTo("user")
            assertThat(row.entityId).isEqualTo("user-bob")
            assertThat(row.opType).isEqualTo("UPSERT")
            assertThat(row.payloadJson).doesNotContain("fake-hash-1")
            assertThat(row.payloadJson).doesNotContain("NewPass9!")
            assertThat(row.payloadJson).doesNotContain("passwordHash")
            assertThat(JSONObject(row.payloadJson).getLong("rowVersion")).isEqualTo(4L)
        }
    }

    @Test
    fun deleteUserSoftDeletesRowAndWritesDeleteOutbox() {
        runBlocking {
            db.localUserDao().insert(
                userEntity(
                    id = "user-bob",
                    username = "bob",
                    email = "bob@example.com",
                    displayName = "Bob",
                    role = "inventor",
                ),
            )
            clock.now = NOW + 7_000L

            val result = repository.deleteUser(ADMIN_ID, "user-bob")

            assertThat(result).isEqualTo(UserMutationResult.Success)
            db.query(
                "SELECT username, email, deleted_at, updated_at, row_version " +
                    "FROM local_users WHERE id = ?",
                arrayOf("user-bob"),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("bob~deleted~user-bob")
                assertThat(cursor.getString(1)).isEqualTo("bob@example.com~deleted~user-bob")
                assertThat(cursor.getLong(2)).isEqualTo(NOW + 7_000L)
                assertThat(cursor.getLong(3)).isEqualTo(NOW + 7_000L)
                assertThat(cursor.getLong(4)).isEqualTo(2L)
            }
            assertThat(db.localUserDao().getById("user-bob")).isNull()
            assertThat(db.localUserDao().findByIdentifier("bob")).isNull()
            assertThat(db.localUserDao().findByIdentifier("bob@example.com")).isNull()
            assertThat(repository.listUsers(COMPANY_ID).first().map { it.id })
                .doesNotContain("user-bob")
            assertThat(db.localUserDao().countActiveAdmins(COMPANY_ID)).isEqualTo(1)

            val outbox = db.syncOutboxDao().pending(limit = 10)
            assertThat(outbox).hasSize(1)
            val row = outbox.single()
            assertThat(row.entityType).isEqualTo("user")
            assertThat(row.entityId).isEqualTo("user-bob")
            assertThat(row.opType).isEqualTo("DELETE")
            assertThat(row.payloadJson).doesNotContain("seed-hash")
            assertThat(row.payloadJson).contains("bob~deleted~user-bob")
            assertThat(JSONObject(row.payloadJson).getLong("deletedAt")).isEqualTo(NOW + 7_000L)
        }
    }

    @Test
    fun deleteUserStoresCloudIdInDeletePayloadWhenImported() {
        runBlocking {
            db.localUserDao().insert(
                userEntity(
                    id = "user-cloud",
                    username = "cloudy",
                    email = "cloudy@example.com",
                    role = "inventor",
                    cloudUserId = "cloud-user-7",
                ),
            )

            assertThat(repository.deleteUser(ADMIN_ID, "user-cloud"))
                .isEqualTo(UserMutationResult.Success)

            val row = db.syncOutboxDao().pending(limit = 10).single { it.entityId == "user-cloud" }
            assertThat(row.entityType).isEqualTo("user")
            assertThat(row.opType).isEqualTo("DELETE")
            val payload = JSONObject(row.payloadJson)
            assertThat(payload.getString("cloudUserId")).isEqualTo("cloud-user-7")
            assertThat(payload.has("passwordHash")).isFalse()
            assertThat(payload.has("passwordSalt")).isFalse()
        }
    }

    @Test
    fun deleteUserStoresExplicitNullCloudIdForLocalOnlyUser() {
        runBlocking {
            db.localUserDao().insert(
                userEntity(
                    id = "user-local",
                    username = "local",
                    email = "local@example.com",
                    role = "inventor",
                ),
            )

            assertThat(repository.deleteUser(ADMIN_ID, "user-local"))
                .isEqualTo(UserMutationResult.Success)

            val row = db.syncOutboxDao().pending(limit = 10).single { it.entityId == "user-local" }
            assertThat(row.opType).isEqualTo("DELETE")
            val payload = JSONObject(row.payloadJson)
            assertThat(payload.has("cloudUserId")).isTrue()
            assertThat(payload.isNull("cloudUserId")).isTrue()
        }
    }
    @Test
    fun listUsersReturnsOnlyLiveUsersOfTheCompany() {
        runBlocking {
            db.localUserDao().insert(
                userEntity(
                    id = "user-bob",
                    username = "bob",
                    email = "bob@example.com",
                    displayName = "Bob",
                    role = "inventor",
                ),
            )
            db.localUserDao().insert(
                userEntity(
                    id = "user-inactive",
                    username = "inactive",
                    email = "inactive@example.com",
                    displayName = "Inactive Ivy",
                    role = "inventor",
                    isActive = false,
                ),
            )
            db.localUserDao().insert(
                userEntity(
                    id = "user-gone",
                    username = "gone",
                    email = "gone@example.com",
                    displayName = "Gone",
                    role = "inventor",
                    deletedAt = 999L,
                ),
            )
            db.localUserDao().insert(
                userEntity(
                    id = "user-other",
                    companyId = OTHER_COMPANY_ID,
                    username = "other",
                    email = "other@example.com",
                    displayName = "Other Company User",
                    role = "admin",
                ),
            )

            val users = repository.listUsers(COMPANY_ID).first()

            assertThat(users.map { it.id })
                .containsExactlyElementsIn(listOf(ADMIN_ID, "user-bob", "user-inactive"))
            assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        }
    }

    @Test
    fun unknownTargetReturnsNotFoundAndWritesNothing() {
        runBlocking {
            val roleResult = repository.updateRole(ADMIN_ID, "missing-user", Role.INVENTOR)
            val activeResult = repository.setActive(ADMIN_ID, "missing-user", false)
            val resetResult = repository.resetPassword(
                ADMIN_ID,
                "missing-user",
                "SomePass1!".toCharArray(),
            )
            val deleteResult = repository.deleteUser(ADMIN_ID, "missing-user")

            for (result in listOf(roleResult, activeResult, resetResult, deleteResult)) {
                val failure = result as UserMutationResult.Failure
                assertThat(failure.reason).isEqualTo(UserFailure.NOT_FOUND)
            }
            assertThat(db.localUserDao().observeUsers(COMPANY_ID).first()).hasSize(1)
            assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        }
    }

    @Test
    fun unknownActorAndCrossCompanyTargetReturnNotFound() {
        runBlocking {
            db.localUserDao().insert(
                userEntity(
                    id = "user-other",
                    companyId = OTHER_COMPANY_ID,
                    username = "other",
                    email = "other@example.com",
                    displayName = "Other Admin",
                    role = "admin",
                ),
            )

            val unknownActor = repository.updateRole("missing-actor", ADMIN_ID, Role.INVENTOR)
            assertThat((unknownActor as UserMutationResult.Failure).reason)
                .isEqualTo(UserFailure.NOT_FOUND)

            val crossCompany = repository.updateRole(ADMIN_ID, "user-other", Role.INVENTOR)
            assertThat((crossCompany as UserMutationResult.Failure).reason)
                .isEqualTo(UserFailure.NOT_FOUND)

            val other = db.localUserDao().getById("user-other")
            assertThat(other!!.role).isEqualTo("admin")
            assertThat(other.rowVersion).isEqualTo(1L)
            assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        }
    }

    @Test
    fun blankDraftFieldsAndEmptyPasswordsThrow() {
        runBlocking {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    repository.addUser(
                        ADMIN_ID,
                        UserDraft("  ", "newbie", "newbie@example.com", Role.INVENTOR),
                        "SomePass1!".toCharArray(),
                    )
                }
            }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    repository.addUser(
                        ADMIN_ID,
                        UserDraft("New User", " ", "newbie@example.com", Role.INVENTOR),
                        "SomePass1!".toCharArray(),
                    )
                }
            }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    repository.addUser(
                        ADMIN_ID,
                        UserDraft("New User", "newbie", "", Role.INVENTOR),
                        "SomePass1!".toCharArray(),
                    )
                }
            }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    repository.addUser(
                        ADMIN_ID,
                        UserDraft("New User", "newbie", "newbie@example.com", Role.INVENTOR),
                        CharArray(0),
                    )
                }
            }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { repository.resetPassword(ADMIN_ID, ADMIN_ID, CharArray(0)) }
            }
            assertThat(db.localUserDao().observeUsers(COMPANY_ID).first()).hasSize(1)
            assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        }
    }


    @Test
    fun addUserTrimsPaddedIdentifiersAndStillDetectsPaddedDuplicates() {
        runBlocking {
            val result = repository.addUser(
                ADMIN_ID,
                UserDraft("  Bob User  ", " bob ", " BoB@Example.com ", Role.INVENTOR),
                "BobPass1!".toCharArray(),
            )

            assertThat(result).isEqualTo(UserMutationResult.Success)
            val bob = db.localUserDao().findByIdentifier("bob")
            assertThat(bob).isNotNull()
            // Trimmed before storage; case is preserved.
            assertThat(bob!!.username).isEqualTo("bob")
            assertThat(bob.email).isEqualTo("BoB@Example.com")
            assertThat(bob.displayName).isEqualTo("Bob User")

            val duplicateUsername = repository.addUser(
                ADMIN_ID,
                UserDraft("Alice Clone", " alice ", "clone@example.com", Role.INVENTOR),
                "ClonePass1!".toCharArray(),
            )
            assertThat((duplicateUsername as UserMutationResult.Failure).reason)
                .isEqualTo(UserFailure.DUPLICATE_USERNAME)

            val duplicateEmail = repository.addUser(
                ADMIN_ID,
                UserDraft("Alice Clone", "robert", " ALICE@EXAMPLE.COM ", Role.INVENTOR),
                "ClonePass1!".toCharArray(),
            )
            assertThat((duplicateEmail as UserMutationResult.Failure).reason)
                .isEqualTo(UserFailure.DUPLICATE_EMAIL)

            assertThat(db.localUserDao().observeUsers(COMPANY_ID).first()).hasSize(2)
        }
    }

    @Test
    fun hashingRunsOnPasswordDispatcher() = runBlocking {
        val capturedNames = mutableListOf<String>()
        val capturingHasher = object : PasswordHasher {
            override fun hash(password: CharArray): PasswordHash {
                // Coroutines debug mode may append " @coroutine#N".
                capturedNames += Thread.currentThread().name
                return PasswordHash("captured-hash")
            }
            override fun verify(password: CharArray, encoded: String): Boolean = false
        }
        val dispatcher = Executors.newSingleThreadExecutor { r ->
            Thread(r, "password-test")
        }.asCoroutineDispatcher()
        try {
            val capturingRepository = UserRepository(
                transactionRunner = TransactionRunner(dbProvider),
                localUserDao = db.localUserDao(),
                passwordHasher = capturingHasher,
                clock = clock,
                softDelete = SoftDelete(clock),
                outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
                passwordDispatcher = dispatcher,
            )
            val result = capturingRepository.addUser(
                ADMIN_ID,
                UserDraft("Dave User", "dave", "dave@example.com", Role.ADMIN),
                "DavePass1!".toCharArray(),
            )
            assertThat(result).isEqualTo(UserMutationResult.Success)
            assertThat(capturedNames).hasSize(1)
            assertThat(capturedNames.first()).startsWith("password-test")
        } finally {
            dispatcher.close()
        }
    }

    private fun adminUser(): LocalUserEntity = userEntity(
        id = ADMIN_ID,
        username = "alice",
        email = "alice@example.com",
        displayName = "Alice Admin",
        role = "admin",
    )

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

    private fun userEntity(
        id: String,
        companyId: String = COMPANY_ID,
        username: String = id,
        email: String = "$id@example.com",
        displayName: String = id,
        role: String = "admin",
        passwordHash: String = "seed-hash",
        passwordSalt: String = "seed-salt",
        passwordParams: String = "seed-params",
        isActive: Boolean = true,
        failedAttempts: Int = 0,
        lockedUntil: Long? = null,
        lastLoginAt: Long? = null,
        createdAt: Long = 100L,
        updatedAt: Long = 100L,
        rowVersion: Long = 1L,
        deletedAt: Long? = null,
        cloudUserId: String? = null,
    ): LocalUserEntity = LocalUserEntity(
        id = id,
        companyId = companyId,
        username = username,
        email = email,
        displayName = displayName,
        role = role,
        passwordHash = passwordHash,
        passwordSalt = passwordSalt,
        passwordParams = passwordParams,
        isActive = isActive,
        failedAttempts = failedAttempts,
        lockedUntil = lockedUntil,
        lastLoginAt = lastLoginAt,
        createdAt = createdAt,
        updatedAt = updatedAt,
        rowVersion = rowVersion,
        deletedAt = deletedAt,
        cloudUserId = cloudUserId,
    )

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private class FakePasswordHasher : PasswordHasher {
        private var counter = 0
        var expectedPassword: String? = null

        override fun hash(password: CharArray): PasswordHash {
            counter++
            return PasswordHash("fake-hash-$counter")
        }

        override fun verify(password: CharArray, encoded: String): Boolean =
            encoded.startsWith("fake-hash-") &&
                expectedPassword != null &&
                password.concatToString() == expectedPassword
    }

    private companion object {
        const val COMPANY_ID = "company-1"
        const val OTHER_COMPANY_ID = "company-2"
        const val ADMIN_ID = "admin-1"
        const val SECOND_ADMIN_ID = "admin-2"
        const val INVENTOR_ACTOR_ID = "inventor-1"
        const val NOW = 1_700_000_000_000L
    }
}
