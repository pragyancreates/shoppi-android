package com.shoppi.data.cloud

import com.shoppi.data.cloud.sync.StoreSync

import com.shoppi.data.clock.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException

/**
 * Web-parity cloud sign-in outcomes. See `src/hooks/useRoleSession.ts:282-350`.
 */
sealed interface CloudAuthOutcome {
    data class SignedIn(
        val profile: CloudProfile,
        val company: CloudCompanySnapshot,
        /** Wave #4: true when a same-company sign-in restored an existing local link (no import). */
        val relinked: Boolean = false,
    ) : CloudAuthOutcome
    data object InvalidCredentials : CloudAuthOutcome
    data object NetworkError : CloudAuthOutcome
    data object NoProfile : CloudAuthOutcome
    data object MaintenanceBlocked : CloudAuthOutcome
}

/**
 * Owns the sign-in pipeline: trim/lowercase + `@` pre-check, auth, mandatory
 * profile/company/role validation, maintenance gate (fail-open), then sign-out
 * semantics. Profile validation precedes the gate to match web
 * (`useRoleSession.ts:315-348`) — a blocked, profile-less account is a
 * no-profile account, not a maintenance-blocked one.
 *
 * M22 T8: [signInWithGoogle] shares [completeSignIn] with [signIn]; only
 * the authentication call differs, so no-provider/inventor/maintenance and
 * revoke semantics are identical for email/password and native Google.
 *
 * Final constructor (M22 T2): [gateway], [sessionStore], [clock] (retained for
 * plan-signature parity), plus [config] for `isConfigured()` — see Task 2 report.
 */
class CloudAuthRepository(
    private val gateway: CloudGateway,
    private val sessionStore: CloudSessionStore,
    @Suppress("UNUSED_PARAMETER") private val clock: Clock,
    private val config: CloudConfig,
    /**
     * Wave #4 relink guard: true only when the tablet's live local company row
     * id equals the detected cloud company id (never relink a different local
     * store). :app supplies the Room-backed check; default false keeps older
     * test constructions on the original FIRST_RUN / SETTINGS_REPLACE flows.
     */
    private val canRelinkLocalStore: suspend (detectedCompanyId: String) -> Boolean = { false },
    /**
     * Wave #5: on relink success, stamp operations created while signed out
     * (company_id IS NULL) to the relinked company id so they push normally.
     * :app wires a single UPDATE sync_outbox SET company_id=? WHERE company_id IS NULL.
     */
    private val healNullStampedOutbox: suspend (relinkedCompanyId: String) -> Unit = {},
    private val activeRelinkUser: suspend (CloudProfile) -> Boolean,
    private val relinkTransaction: suspend (suspend () -> Boolean) -> Boolean,
) {

    suspend fun signIn(email: String, password: String): CloudAuthOutcome {
        // Web parity: identifier trimmed + lowercased; `@` required, username
        // identifiers rejected before any network call (useRoleSession.ts:283-301).
        val cleanEmail = email.trim().lowercase()
        val cleanPassword = password.trim()
        if (!cleanEmail.contains("@")) return CloudAuthOutcome.InvalidCredentials

        // Identity provider differs; everything after authentication is shared.
        return StoreSync.changeLink {
            clearOrphanLink()
            completeSignIn(gateway.signInWithPassword(cleanEmail, cleanPassword))
        }
    }

    /**
     * M22 T8: Google ID token sign-in. Only the gateway call differs from
     * [signIn] — no `@` pre-check applies to a native token — and both funnel
     * into [completeSignIn] so profile validation, revoke, maintenance gate,
     * role backstop and outcomes stay byte-for-byte identical (Dv2).
     */
    suspend fun signInWithGoogle(idToken: String): CloudAuthOutcome =
        StoreSync.changeLink {
            clearOrphanLink()
            completeSignIn(gateway.signInWithGoogleIdToken(idToken))
        }

    // The SDK can persist a session before validation. Never pair it with
    // orphaned link keys from a previous interrupted sign-out.
    private suspend fun clearOrphanLink() {
        if (sessionStore.load() == null) {
            sessionStore.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID).clear()
            sessionStore.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS).clear()
        }
    }

    private suspend fun completeSignIn(authResult: GatewayAuthResult): CloudAuthOutcome {
        val authUserId = when (authResult) {
            is GatewayAuthResult.Success -> authResult.authUserId
            GatewayAuthResult.InvalidCredentials -> return CloudAuthOutcome.InvalidCredentials
            is GatewayAuthResult.TransportError -> return CloudAuthOutcome.NetworkError
        }

        // Profile/company/role validation precedes the maintenance gate, as on
        // web (useRoleSession.ts:315-332 then :347-348). No SDK exception type
        // escapes this seam: a connectivity failure is a network outcome, and
        // any other fetch failure follows web's forced-sign-out route.
        val fetched = try {
            gateway.fetchProfileAndCompany(authUserId)
        } catch (_: IOException) {
            revokeAndClear()
            return CloudAuthOutcome.NetworkError
        } catch (_: Exception) {
            revokeAndClear()
            return CloudAuthOutcome.NoProfile
        }
        val (profile, company) = fetched
        if (profile == null || company == null || profile.role !in VALID_ROLES ||
            profile.authUserId != authUserId || company.id.isBlank() || profile.companyId != company.id
        ) {
            // Web forces sign-out when profile/company is missing
            // (useRoleSession.ts:322-332, §6.3). Role validation is the Android
            // backstop; inventor-vs-admin import gating is Task 6 (C2).
            revokeAndClear()
            return CloudAuthOutcome.NoProfile
        }

        // Maintenance gate resolves only after the identity is valid; an RPC
        // failure fails open (web migration 00036 / §6.3).
        val maintenanceBlocked = try {
            gateway.isMaintenanceMode()
        } catch (_: Exception) {
            false
        }
        if (maintenanceBlocked) return CloudAuthOutcome.MaintenanceBlocked

        // Wave #4 (spec §6.1 relink): a sign-in for the same company this tablet
        // last linked, on the matching local store, restores the link keys and
        // is reported as already linked — CloudViewModel routes straight to the
        // unlock/home path with NO import and NO BlockedChoice. Any mismatch or
        // missing last-linked key falls through to the existing flows unchanged.
        val lastLinkedCompanyId = sessionStore.forKey(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID).load()
        val relinkable = lastLinkedCompanyId != null && lastLinkedCompanyId == company.id &&
            try {
                canRelinkLocalStore(company.id)
            } catch (_: Exception) {
                false
            }
        if (relinkable) {
            val refreshedStatus = try {
                (gateway.fetchCompanyById(company.id)?.get("status") as? JsonPrimitive)?.content
                    ?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            } ?: company.status
            val committed = try {
                relinkTransaction {
                    if (!canRelinkLocalStore(company.id) || !activeRelinkUser(profile) ||
                        sessionStore.forKey(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID).load() != company.id
                    ) return@relinkTransaction false
                    healNullStampedOutbox(company.id)
                    sessionStore.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS).save(refreshedStatus)
                    sessionStore.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID).save(company.id)
                    true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                revokeAndClear()
                return CloudAuthOutcome.NetworkError
            }
            if (!committed) {
                revokeAndClear()
                return CloudAuthOutcome.NoProfile
            }
            return CloudAuthOutcome.SignedIn(profile, company, relinked = true)
        }

        return CloudAuthOutcome.SignedIn(profile, company)
    }

    /** C7: attempt server revoke, then clear the local session regardless.
     *  Returns false when the server revoke failed (e.g. offline) so Settings
     *  can show an honest notice; the local clear still always happens. */
    private suspend fun revokeAndClear(): Boolean {
        val revoked = try {
            gateway.revokeSession()
            true
        } catch (_: Exception) {
            // A failed revoke must not leave the encrypted session behind.
            false
        }
        sessionStore.clear()
        // End the imported-link identity too: a stale cloud_company_id/status
        // would keep the tablet shown as linked after sign-out (display pairing).
        sessionStore.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID).clear()
        sessionStore.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS).clear()
        // Wave #5 hygiene: never leave a PKCE verifier behind after sign-out.
        sessionStore.forKey(CloudSessionStore.KEY_PKCE_VERIFIER).clear()
        return revoked
    }

    /**
     * C7: attempt server revoke first, then clear the local session regardless
     * of outcome (web `useRoleSession.ts:353-373`).
     */
    suspend fun signOut() {
        StoreSync.changeLink { revokeAndClear() }
    }

    /**
     * Settings-hosted cloud sign-out (C7, spec §6.8). Same revoke-then-clear as
     * [signOut], but reports whether the server revoke succeeded so the
     * Settings block can distinguish a clean unlink from an offline revoke.
     * Never touches local shop data, the local unlock, or the last-user row.
     */
    suspend fun signOutForSettings(): Boolean = StoreSync.changeLink { revokeAndClear() }

    /** Session presence only. Sign-in persists this before detection/import,
     *  so it is NOT sufficient to claim the store is linked. */
    suspend fun isLinked(): Boolean = sessionStore.load() != null

    /**
     * Fix round 1 / Important 3: the import writes cloud_company_id into
     * sync_state in the same transaction as the store (CloudImportRepository).
     * Its presence distinguishes an actually imported/linked company from a
     * merely authenticated cloud session (e.g. BlockedChoice then dismissed).
     */
    suspend fun linkedCloudCompanyId(): String? =
        sessionStore.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID)
            .load()?.takeIf { it.isNotBlank() }

    /** Linked = authenticated AND an import actually replaced the local store. */
    suspend fun isImportedLink(): Boolean = isLinked() && linkedCloudCompanyId() != null

    /** Suspended/archived flag mirrored into sync_state by the import (C1/Dv6). */
    suspend fun linkedCompanyStatus(): String? =
        sessionStore.forKey(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS)
            .load()?.takeIf { it.isNotBlank() }

    /**
     * Display-only email from the SDK current user (never persisted by us,
     * never a password). Null when there is no cloud session, the SDK has no
     * email for it, or the narrow read fails.
     */
    suspend fun currentUserEmail(): String? {
        if (!isLinked()) return null
        return try {
            gateway.currentUserEmail()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    fun isConfigured(): Boolean = config.isConfigured

    private companion object {
        val VALID_ROLES = setOf("admin", "inventor")
    }
}
