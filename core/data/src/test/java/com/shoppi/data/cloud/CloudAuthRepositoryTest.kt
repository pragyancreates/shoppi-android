package com.shoppi.data.cloud

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.database.dao.SyncStateDao
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.runBlocking
import com.shoppi.data.cloud.sync.PushPayloads
import com.shoppi.data.cloud.sync.RpcOutcome
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test
import java.io.IOException

/**
 * JVM tests for web-parity sign-in outcome mapping (M22 T2).
 *
 * Web truth: `src/hooks/useRoleSession.ts:282-350` (trim/lowercase + `@`
 * pre-check, sign-in, mandatory profile/company, post-auth gate) and
 * `useRoleSession.ts:353-373` (revoke-then-clear logout, C7).
 *
 * All identifiers are synthetic; no real credentials or tokens appear here.
 */
class CloudAuthRepositoryTest {

    private val clock = object : Clock {
        override fun nowMillis(): Long = 1_700_000_000_000L
    }

    private fun repository(
        gateway: FakeGateway = FakeGateway(),
        config: CloudConfig = CloudConfig("https://example.invalid", "dummy-key"),
        store: CloudSessionStore = CloudSessionStore(FakeSyncStateDao(), clock),
        canRelinkLocalStore: suspend (String) -> Boolean = { false },
        healNullStampedOutbox: suspend (String) -> Unit = {},
    ): Triple<CloudAuthRepository, FakeGateway, CloudSessionStore> =
        Triple(
            CloudAuthRepository(
                gateway, store, clock, config, canRelinkLocalStore, healNullStampedOutbox,
                activeRelinkUser = { true }, relinkTransaction = { it() },
            ),
            gateway,
            store,
        )

    @Test
    fun `identifier without at sign is invalid credentials with zero gateway calls`(): Unit = runBlocking {
        val (repo, gateway) = repository()

        val outcome = repo.signIn("  alice  ", "pw")

        assertThat(outcome).isEqualTo(CloudAuthOutcome.InvalidCredentials)
        assertThat(gateway.authCalls).isEmpty()
        assertThat(gateway.maintenanceCalls).isEqualTo(0)
        assertThat(gateway.profileCalls).isEqualTo(0)
        assertThat(gateway.revokeCalls).isEqualTo(0)
    }

    @Test
    fun `email is trimmed and lowercased before sign in`(): Unit = runBlocking {
        val (repo, gateway) = repository()

        assertThat(repo.signIn("  Alice@Example.COM  ", " pw ")).isEqualTo(CloudAuthOutcome.SignedIn(profile, company))
        assertThat(gateway.authCalls).containsExactly("alice@example.com" to "pw")
    }

    @Test
    fun `gateway rejected credentials map to invalid credentials`(): Unit = runBlocking {
        val gateway = FakeGateway(authResult = GatewayAuthResult.InvalidCredentials)
        val (repo, g) = repository(gateway)

        assertThat(repo.signIn("alice@example.com", "wrong")).isEqualTo(CloudAuthOutcome.InvalidCredentials)
        assertThat(g.authCalls).hasSize(1)
        assertThat(g.revokeCalls).isEqualTo(0)
    }

    @Test
    fun `transport IOException maps to network error`(): Unit = runBlocking {
        val gateway = FakeGateway(authResult = GatewayAuthResult.TransportError(IOException("offline")))
        val (repo) = repository(gateway)

        assertThat(repo.signIn("alice@example.com", "pw")).isEqualTo(CloudAuthOutcome.NetworkError)
    }

    @Test
    fun `null profile revokes and returns no profile`(): Unit = runBlocking {
        val gateway = FakeGateway(profileResult = null)
        val (repo, g) = repository(gateway)

        assertThat(repo.signIn("alice@example.com", "pw")).isEqualTo(CloudAuthOutcome.NoProfile)
        assertThat(g.revokeCalls).isEqualTo(1)
    }

    @Test
    fun `null company revokes and returns no profile`(): Unit = runBlocking {
        val gateway = FakeGateway(companyResult = null)
        val (repo, g) = repository(gateway)

        assertThat(repo.signIn("alice@example.com", "pw")).isEqualTo(CloudAuthOutcome.NoProfile)
        assertThat(g.revokeCalls).isEqualTo(1)
    }

    @Test
    fun `role outside admin and inventor revokes and returns no profile`(): Unit = runBlocking {
        val gateway = FakeGateway(profileResult = profile.copy(role = "manager"))
        val (repo, g) = repository(gateway)

        assertThat(repo.signIn("alice@example.com", "pw")).isEqualTo(CloudAuthOutcome.NoProfile)
        assertThat(g.revokeCalls).isEqualTo(1)
    }

    @Test
    fun `both admin and inventor roles are valid`(): Unit = runBlocking {
        val (repo, g) = repository(FakeGateway(profileResult = profile.copy(role = "inventor")))

        assertThat(repo.signIn("alice@example.com", "pw")).isEqualTo(CloudAuthOutcome.SignedIn(profile.copy(role = "inventor"), company))
        assertThat(g.revokeCalls).isEqualTo(0)
    }

    @Test
    fun `maintenance true with valid profile returns maintenance blocked after profile fetch`(): Unit = runBlocking {
        val (repo, g) = repository(FakeGateway(maintenance = true))

        assertThat(repo.signIn("alice@example.com", "pw")).isEqualTo(CloudAuthOutcome.MaintenanceBlocked)
        assertThat(g.profileCalls).isEqualTo(1)
        assertThat(g.maintenanceCalls).isEqualTo(1)
        assertThat(g.revokeCalls).isEqualTo(0)
    }

    @Test
    fun `maintenance on and missing profile returns no profile with revoke`(): Unit = runBlocking {
        val (repo, g) = repository(FakeGateway(maintenance = true, profileResult = null))

        // Web validates the profile before the gate; a blocked account with no
        // profile must be revoked, not left with a persisted session.
        assertThat(repo.signIn("alice@example.com", "pw")).isEqualTo(CloudAuthOutcome.NoProfile)
        assertThat(g.profileCalls).isEqualTo(1)
        assertThat(g.maintenanceCalls).isEqualTo(0)
        assertThat(g.revokeCalls).isEqualTo(1)
    }

    @Test
    fun `maintenance on and invalid role returns no profile with revoke`(): Unit = runBlocking {
        val (repo, g) = repository(
            FakeGateway(maintenance = true, profileResult = profile.copy(role = "manager")),
        )

        assertThat(repo.signIn("alice@example.com", "pw")).isEqualTo(CloudAuthOutcome.NoProfile)
        assertThat(g.maintenanceCalls).isEqualTo(0)
        assertThat(g.revokeCalls).isEqualTo(1)
    }

    @Test
    fun `maintenance RPC failure fails open and sign in proceeds`(): Unit = runBlocking {
        val (repo, g) = repository(FakeGateway(maintenanceThrows = IOException("rpc down")))

        assertThat(repo.signIn("alice@example.com", "pw")).isEqualTo(CloudAuthOutcome.SignedIn(profile, company))
        assertThat(g.maintenanceCalls).isEqualTo(1)
        assertThat(g.profileCalls).isEqualTo(1)
    }

    @Test
    fun `IOException from profile fetch maps to network error and clears session`(): Unit = runBlocking {
        val store = CloudSessionStore(FakeSyncStateDao(), clock)
        store.save("dummy-session-json")
        val gateway = FakeGateway(fetchThrows = IOException("offline"))
        val (repo, g) = repository(gateway, store = store)

        assertThat(repo.signIn("alice@example.com", "pw")).isEqualTo(CloudAuthOutcome.NetworkError)
        assertThat(g.profileCalls).isEqualTo(1)
        assertThat(g.maintenanceCalls).isEqualTo(0)
        assertThat(g.revokeCalls).isEqualTo(1)
        assertThat(store.load()).isNull()
    }

    @Test
    fun `non IO exception from profile fetch maps to no profile and clears session`(): Unit = runBlocking {
        val store = CloudSessionStore(FakeSyncStateDao(), clock)
        store.save("dummy-session-json")
        val gateway = FakeGateway(fetchThrows = IllegalStateException("sdk rest error"))
        val (repo, g) = repository(gateway, store = store)

        // Web maps a PostgREST profile-fetch error to the forced-sign-out route
        // (useRoleSession.ts:322-324); no SDK exception type escapes signIn.
        assertThat(repo.signIn("alice@example.com", "pw")).isEqualTo(CloudAuthOutcome.NoProfile)
        assertThat(g.revokeCalls).isEqualTo(1)
        assertThat(store.load()).isNull()
    }

    @Test
    fun `no profile revoke failure still clears session`(): Unit = runBlocking {
        val store = CloudSessionStore(FakeSyncStateDao(), clock)
        store.save("dummy-session-json")
        val gateway = FakeGateway(
            profileResult = null,
            revokeErrorToThrow = IOException("offline"),
        )
        val (repo, g) = repository(gateway, store = store)

        assertThat(repo.signIn("alice@example.com", "pw")).isEqualTo(CloudAuthOutcome.NoProfile)
        assertThat(g.revokeCalls).isEqualTo(1)
        assertThat(store.load()).isNull()
    }

    @Test
    fun `sign out attempts revoke and clears store even when revoke throws`(): Unit = runBlocking {
        val gateway = FakeGateway(revokeErrorToThrow = IOException("offline"))
        val store = CloudSessionStore(FakeSyncStateDao(), clock)
        store.save("dummy-session-json")
        val (repo, g) = repository(gateway, store = store)
        assertThat(store.load()).isEqualTo("dummy-session-json")

        repo.signOut()

        assertThat(g.revokeCalls).isEqualTo(1)
        assertThat(store.load()).isNull()
    }

    @Test
    fun `authenticated session without imported cloud company id is not linked`(): Unit = runBlocking {
        val store = CloudSessionStore(FakeSyncStateDao(), clock)
        store.save("dummy-session-json")
        val (repo) = repository(store = store)

        assertThat(repo.isLinked()).isTrue()
        assertThat(repo.linkedCloudCompanyId()).isNull()
        assertThat(repo.isImportedLink()).isFalse()
    }

    @Test
    fun `session with import written cloud company id is linked`(): Unit = runBlocking {
        val store = CloudSessionStore(FakeSyncStateDao(), clock)
        store.save("dummy-session-json")
        store.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID).save("synthetic-cloud-company")
        val (repo) = repository(store = store)

        assertThat(repo.linkedCloudCompanyId()).isEqualTo("synthetic-cloud-company")
        assertThat(repo.isImportedLink()).isTrue()
    }

    @Test
    fun `imported cloud company id without session is not linked after sign out`(): Unit = runBlocking {
        val store = CloudSessionStore(FakeSyncStateDao(), clock)
        store.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID).save("synthetic-cloud-company")
        val (repo) = repository(store = store)

        assertThat(repo.isLinked()).isFalse()
        assertThat(repo.isImportedLink()).isFalse()
    }

    @Test
    fun `sign out clears cloud company id and status so a later session is not an imported link`(): Unit =
        runBlocking {
            val store = CloudSessionStore(FakeSyncStateDao(), clock)
            store.save("dummy-session-json")
            store.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID).save("synthetic-cloud-company")
            store.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS).save("suspended")
            val (repo) = repository(store = store)

            repo.signOut()

            assertThat(store.load()).isNull()
            assertThat(repo.linkedCloudCompanyId()).isNull()
            assertThat(repo.linkedCompanyStatus()).isNull()
            // Even if a session is somehow present again, the link identity is gone.
            store.save("dummy-session-json")
            assertThat(repo.isLinked()).isTrue()
            assertThat(repo.isImportedLink()).isFalse()
        }

    @Test
    fun `sign out retains last linked company id while clearing link identity`(): Unit =
        runBlocking {
            val store = CloudSessionStore(FakeSyncStateDao(), clock)
            store.save("dummy-session-json")
            store.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID).save("company-1")
            store.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS).save("active")
            store.forKey(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID).save("company-1")
            val (repo) = repository(store = store)

            repo.signOut()

            assertThat(store.load()).isNull()
            assertThat(repo.linkedCloudCompanyId()).isNull()
            assertThat(repo.linkedCompanyStatus()).isNull()
            assertThat(
                store.forKey(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID).load(),
            ).isEqualTo("company-1")
        }

    @Test
    fun `sign out also clears the PKCE verifier key`(): Unit = runBlocking {
        val store = CloudSessionStore(FakeSyncStateDao(), clock)
        store.forKey(CloudSessionStore.KEY_PKCE_VERIFIER).save("pkce-verifier-secret")
        store.save("dummy-session-json")
        val (repo) = repository(store = store)

        repo.signOut()

        assertThat(store.forKey(CloudSessionStore.KEY_PKCE_VERIFIER).load()).isNull()
    }

    @Test
    fun `interrupted healing leaves no link or status after reopening`(): Unit = runBlocking {
        val dao = FakeSyncStateDao()
        val store = CloudSessionStore(dao, clock)
        store.forKey(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID).save(company.id)
        val (repo) = repository(store = store, canRelinkLocalStore = { true },
            healNullStampedOutbox = { error("interrupted") })
        assertThat(repo.signIn("alice@example.com", "pw")).isEqualTo(CloudAuthOutcome.NetworkError)
        val reopened = CloudSessionStore(dao, clock)
        assertThat(reopened.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID).load()).isNull()
        assertThat(reopened.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS).load()).isNull()
    }

    @Test
    fun `only active same company inventors may restore a link`(): Unit = runBlocking {
        for (active in listOf(false, true)) {
            val store = CloudSessionStore(FakeSyncStateDao(), clock)
            store.forKey(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID).save(company.id)
            val inventor = profile.copy(role = "inventor")
            var healed = false
            val repo = CloudAuthRepository(FakeGateway(profileResult = inventor), store, clock,
                CloudConfig("https://example.invalid", "dummy-key"), { true }, { healed = true },
                activeRelinkUser = { active }, relinkTransaction = { it() })
            val result = repo.signIn("alice@example.com", "pw")
            assertThat(healed).isEqualTo(active)
            assertThat(repo.linkedCloudCompanyId()).isEqualTo(if (active) company.id else null)
            if (active) assertThat(result).isEqualTo(CloudAuthOutcome.SignedIn(inventor, company, true))
            else assertThat(result).isEqualTo(CloudAuthOutcome.NoProfile)
        }
    }

    @Test
    fun `relink heals null-stamped outbox for the relinked company only once`(): Unit = runBlocking {
        val store = CloudSessionStore(FakeSyncStateDao(), clock)
        store.forKey(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID).save("company-1")
        val healed = mutableListOf<String>()
        val (repo) = repository(
            store = store,
            canRelinkLocalStore = { it == "company-1" },
            healNullStampedOutbox = { healed += it },
        )

        val outcome = repo.signIn("alice@example.com", "pw")

        assertThat(outcome).isInstanceOf(CloudAuthOutcome.SignedIn::class.java)
        assertThat((outcome as CloudAuthOutcome.SignedIn).relinked).isTrue()
        assertThat(healed).containsExactly("company-1")

        // Non-relink sign-in must never heal (wrong local store / missing key).
        val normal = mutableListOf<String>()
        val (repo2) = repository(
            store = CloudSessionStore(FakeSyncStateDao(), clock),
            healNullStampedOutbox = { normal += it },
        )
        val outcome2 = repo2.signIn("alice@example.com", "pw")
        assertThat((outcome2 as CloudAuthOutcome.SignedIn).relinked).isFalse()
        assertThat(normal).isEmpty()
    }

    @Test
    fun `same company sign in relinks matching local store and refreshes status from company row`(): Unit =
        runBlocking {
            val store = CloudSessionStore(FakeSyncStateDao(), clock)
            store.forKey(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID).save("company-1")
            val gateway = FakeGateway(
                companyByIdRow = JsonObject(mapOf("status" to JsonPrimitive("suspended"))),
            )
            val (repo, g) = repository(
                gateway = gateway,
                store = store,
                canRelinkLocalStore = { it == "company-1" },
            )

            val outcome = repo.signIn("alice@example.com", "pw")

            assertThat(outcome).isEqualTo(
                CloudAuthOutcome.SignedIn(profile, company, relinked = true),
            )
            assertThat(g.companyByIdCalls).isEqualTo(1)
            assertThat(g.revokeCalls).isEqualTo(0)
            assertThat(
                store.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID).load(),
            ).isEqualTo("company-1")
            assertThat(
                store.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS).load(),
            ).isEqualTo("suspended")
            assertThat(
                store.forKey(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID).load(),
            ).isEqualTo("company-1")
        }

    @Test
    fun `relink status falls back to detected company status when company row is absent`(): Unit =
        runBlocking {
            val store = CloudSessionStore(FakeSyncStateDao(), clock)
            store.forKey(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID).save("company-1")
            val (repo, g) = repository(store = store, canRelinkLocalStore = { true })

            val outcome = repo.signIn("alice@example.com", "pw")

            assertThat(outcome).isEqualTo(
                CloudAuthOutcome.SignedIn(profile, company, relinked = true),
            )
            assertThat(g.companyByIdCalls).isEqualTo(1)
            assertThat(
                store.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS).load(),
            ).isEqualTo("active")
        }

    @Test
    fun `sign in does not relink when last company differs local store mismatches or key missing`(): Unit =
        runBlocking {
            fun freshStore(): CloudSessionStore = CloudSessionStore(FakeSyncStateDao(), clock)

            // Last-linked company differs from detected company.
            val mismatched = freshStore()
            mismatched.forKey(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID).save("other-company")
            mismatched.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID).save("other-company")
            mismatched.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS).save("active")
            val (repo1, g1) = repository(
                store = mismatched,
                canRelinkLocalStore = { true },
            )
            assertThat(repo1.signIn("alice@example.com", "pw"))
                .isEqualTo(CloudAuthOutcome.SignedIn(profile, company))
            assertThat(repo1.linkedCloudCompanyId()).isNull()
            assertThat(mismatched.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS).load()).isNull()
            assertThat(g1.companyByIdCalls).isEqualTo(0)

            // Same last-linked company but local store guard rejects (different local store).
            val differentLocal = freshStore()
            differentLocal.forKey(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID).save("company-1")
            val (repo2, g2) = repository(
                store = differentLocal,
                canRelinkLocalStore = { false },
            )
            assertThat(repo2.signIn("alice@example.com", "pw"))
                .isEqualTo(CloudAuthOutcome.SignedIn(profile, company))
            assertThat(repo2.linkedCloudCompanyId()).isNull()
            assertThat(g2.companyByIdCalls).isEqualTo(0)

            // Missing last-linked key (fresh tablet / old state).
            val missing = freshStore()
            val (repo3, g3) = repository(store = missing, canRelinkLocalStore = { true })
            assertThat(repo3.signIn("alice@example.com", "pw"))
                .isEqualTo(CloudAuthOutcome.SignedIn(profile, company))
            assertThat(repo3.linkedCloudCompanyId()).isNull()
            assertThat(g3.companyByIdCalls).isEqualTo(0)
        }

    @Test
    fun `is configured delegates to cloud config`(): Unit = runBlocking {
        val (configured) = repository(config = CloudConfig("https://example.invalid", "dummy-key"))
        val (unconfigured) = repository(config = CloudConfig("", ""))

        assertThat(configured.isConfigured()).isTrue()
        assertThat(unconfigured.isConfigured()).isFalse()
    }

    // ------------------------------------------------- M22 T8: Google ID token

    @Test
    fun `google id token success shares the same post auth pipeline as password`(): Unit = runBlocking {
        val (repo, g) = repository()

        val viaGoogle = repo.signInWithGoogle("synthetic-google-id-token")
        val viaPassword = repo.signIn("alice@example.com", "pw")

        assertThat(viaGoogle).isEqualTo(CloudAuthOutcome.SignedIn(profile, company))
        assertThat(viaGoogle).isEqualTo(viaPassword)
        assertThat(g.googleAuthTokens).containsExactly("synthetic-google-id-token")
        assertThat(g.authCalls).containsExactly("alice@example.com" to "pw")
        assertThat(g.profileCalls).isEqualTo(2)
        assertThat(g.maintenanceCalls).isEqualTo(2)
        assertThat(g.revokeCalls).isEqualTo(0)
    }

    @Test
    fun `google rejected token maps to invalid credentials with no profile fetch`(): Unit = runBlocking {
        val gateway = FakeGateway(googleAuthResult = GatewayAuthResult.InvalidCredentials)
        val (repo, g) = repository(gateway)

        assertThat(repo.signInWithGoogle("bad-token")).isEqualTo(CloudAuthOutcome.InvalidCredentials)
        assertThat(g.googleAuthTokens).containsExactly("bad-token")
        assertThat(g.profileCalls).isEqualTo(0)
        assertThat(g.maintenanceCalls).isEqualTo(0)
        assertThat(g.revokeCalls).isEqualTo(0)
    }

    @Test
    fun `google transport error maps to network error`(): Unit = runBlocking {
        val gateway = FakeGateway(googleAuthResult = GatewayAuthResult.TransportError(IOException("offline")))
        val (repo, g) = repository(gateway)

        assertThat(repo.signInWithGoogle("synthetic-google-id-token")).isEqualTo(CloudAuthOutcome.NetworkError)
        assertThat(g.googleAuthTokens).hasSize(1)
        assertThat(g.profileCalls).isEqualTo(0)
    }

    @Test
    fun `google unknown account revokes and returns no profile`(): Unit = runBlocking {
        val gateway = FakeGateway(googleProfileResult = null)
        val (repo, g) = repository(gateway)

        assertThat(repo.signInWithGoogle("synthetic-google-id-token")).isEqualTo(CloudAuthOutcome.NoProfile)
        assertThat(g.profileCalls).isEqualTo(1)
        assertThat(g.maintenanceCalls).isEqualTo(0)
        assertThat(g.revokeCalls).isEqualTo(1)
    }

    @Test
    fun `google maintenance gate follows profile validation exactly as password`(): Unit = runBlocking {
        val (repo, g) = repository(FakeGateway(maintenance = true))

        assertThat(repo.signInWithGoogle("synthetic-google-id-token")).isEqualTo(CloudAuthOutcome.MaintenanceBlocked)
        assertThat(g.profileCalls).isEqualTo(1)
        assertThat(g.maintenanceCalls).isEqualTo(1)
        assertThat(g.revokeCalls).isEqualTo(0)
    }

    @Test
    fun `google profile fetch io error maps to network error and clears session`(): Unit = runBlocking {
        val store = CloudSessionStore(FakeSyncStateDao(), clock)
        store.save("dummy-session-json")
        val gateway = FakeGateway(googleFetchThrows = IOException("offline"))
        val (repo, g) = repository(gateway, store = store)

        assertThat(repo.signInWithGoogle("synthetic-google-id-token")).isEqualTo(CloudAuthOutcome.NetworkError)
        assertThat(g.profileCalls).isEqualTo(1)
        assertThat(g.revokeCalls).isEqualTo(1)
        assertThat(store.load()).isNull()
    }

    private companion object {
        val profile = CloudProfile(
            authUserId = "auth-1",
            companyId = "company-1",
            username = "alice",
            email = "alice@example.com",
            fullName = "Alice",
            role = "admin",
        )
        val company = CloudCompanySnapshot(
            id = "company-1",
            name = "Test Store",
            status = "active",
            onboardingCompletedAtEpochMs = 1_700_000_000_000L,
            shopType = "grocery",
        )
    }

    private class FakeSyncStateDao : SyncStateDao {
        private val rows = linkedMapOf<String, SyncStateEntity>()

        override suspend fun getByKey(key: String): SyncStateEntity? = rows[key]

        override suspend fun put(state: SyncStateEntity) {
            rows[state.key] = state
        }

        override suspend fun deleteByKey(key: String) {
            rows.remove(key)
        }
    }

    private class FakeGateway(
        private val authResult: GatewayAuthResult = GatewayAuthResult.Success("auth-1"),
        private val googleAuthResult: GatewayAuthResult = GatewayAuthResult.Success("auth-1"),
        private val googleFetchThrows: Throwable? = null,
        private val googleProfileResult: CloudProfile? = profile,
        private val profileResult: CloudProfile? = profile,
        private val companyResult: CloudCompanySnapshot? = company,
        private val maintenance: Boolean = false,
        private val maintenanceThrows: Throwable? = null,
        private val fetchThrows: Throwable? = null,
        private val revokeErrorToThrow: Throwable? = null,
        private val companyByIdRow: JsonObject? = null,
    ) : CloudGateway {
        val authCalls = mutableListOf<Pair<String, String>>()
        val googleAuthTokens = mutableListOf<String>()
        var profileCalls = 0
        var maintenanceCalls = 0
        var revokeCalls = 0
        var companyByIdCalls = 0

        override suspend fun signInWithPassword(email: String, password: String): GatewayAuthResult {
            authCalls += email to password
            return authResult
        }

        override suspend fun signInWithGoogleIdToken(idToken: String): GatewayAuthResult {
            googleAuthTokens += idToken
            return googleAuthResult
        }

        override suspend fun fetchProfileAndCompany(authUserId: String): Pair<CloudProfile?, CloudCompanySnapshot?> {
            profileCalls++
            fetchThrows?.let { throw it }
            googleFetchThrows?.let { throw it }
            val effectiveProfile = if (googleAuthTokens.isNotEmpty()) googleProfileResult else profileResult
            return effectiveProfile to companyResult
        }

        override suspend fun isMaintenanceMode(): Boolean {
            maintenanceCalls++
            maintenanceThrows?.let { throw it }
            return maintenance
        }

        // Fix round 1 / Important 2: display-only seam; T2 tests never use it.
        override suspend fun currentUserEmail(): String? = null

        override suspend fun revokeSession() {
            revokeCalls++
            revokeErrorToThrow?.let { throw it }
        }

        // M22 T3 paged-read seam: T2 auth tests never call these; fail loudly
        // if a future T2 change accidentally reaches them.
        override suspend fun fetchCompanyById(companyId: String): JsonObject? {
            companyByIdCalls++
            return companyByIdRow
        }

        override suspend fun fetchPage(table: String, companyId: String, from: Int, to: Int): List<JsonObject> =
            throw UnsupportedOperationException("T3 seam unused by T2")

        override suspend fun fetchCount(table: String, companyId: String): Int =
            throw UnsupportedOperationException("T3 seam unused by T2")

        // ---- M23 Task 4 write surface: unused by these M22 suites ----
        override suspend fun upsertMaster(table: String, row: JsonObject, expectedVersion: Long?): RpcOutcome =
            RpcOutcome.Transport

        override suspend fun deleteMasterRow(table: String, id: String, expectedVersion: Long?): RpcOutcome =
            RpcOutcome.Transport

        override suspend fun createInvoiceV2(
            payload: JsonObject,
            items: JsonArray,
            idempotencyKey: String,
            clientInvoiceId: String,
        ): RpcOutcome = RpcOutcome.Transport

        override suspend fun deleteInvoiceRpc(invoiceId: String): RpcOutcome = RpcOutcome.Transport

        override suspend fun createReceiptV2(
            payload: JsonObject,
            idempotencyKey: String,
            clientVoucherId: String,
        ): RpcOutcome = RpcOutcome.Transport

        override suspend fun deleteReceiptRpc(voucherId: String): RpcOutcome = RpcOutcome.Transport

        override suspend fun setOpeningDebt(
            partyId: String,
            amountRupees: String,
            dateIso: String,
            note: String?,
        ): RpcOutcome = RpcOutcome.Transport

        override suspend fun createPurchaseOrderV2(
            payload: JsonObject,
            items: JsonArray,
            idempotencyKey: String,
            clientPoId: String,
        ): RpcOutcome = RpcOutcome.Transport

        override suspend fun updatePurchaseOrderRpc(
            poId: String,
            payload: JsonObject,
            items: JsonArray,
        ): RpcOutcome = RpcOutcome.Transport

        override suspend fun cancelPurchaseOrderRpc(poId: String): RpcOutcome = RpcOutcome.Transport

        override suspend fun receivePurchaseOrderV2(
            poId: String,
            items: JsonArray,
            idempotencyKey: String,
            notes: String?,
            clientReceiptId: String,
        ): RpcOutcome = RpcOutcome.Transport

        override suspend fun recordMovementV2(call: PushPayloads.MovementCall): RpcOutcome =
            RpcOutcome.Transport

        override suspend fun fetchChangeLog(companyId: String, afterSeq: Long, limit: Int): List<SyncChange> =
            emptyList()

        override suspend fun fetchRowsByIds(
            table: String,
            companyId: String,
            ids: List<String>,
            idColumn: String,
        ): List<JsonObject> = emptyList()

        override suspend fun minChangeSeq(companyId: String): Long? = null
        override suspend fun maxChangeSeq(companyId: String): Long = 0L
    }
}
