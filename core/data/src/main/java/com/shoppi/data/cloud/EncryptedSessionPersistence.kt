package com.shoppi.data.cloud

import io.github.jan.supabase.auth.CodeVerifierCache
import io.github.jan.supabase.auth.SessionManager
import io.github.jan.supabase.auth.exception.NoSessionFoundException
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.serialization.json.Json

private val sessionJson = Json { encodeDefaults = true }

/**
 * supabase-kt 3.9.0 `SessionManager` backed by [CloudSessionStore].
 *
 * The SDK's default `SettingsSessionManager` serialises `UserSession` into a
 * multiplatform-settings backend (plaintext SharedPreferences on Android) and
 * is deliberately NOT used here — tokens must exist only in SQLCipher
 * (spec §6.1, §8.2). Serialisation mirrors the SDK's own
 * `SettingsSessionManager` (`Json { encodeDefaults = true }`) so the `UserSession`
 * round-trip is byte-compatible with the SDK's expectations.
 *
 * Source: supabase-kt 3.9.0 `Auth/.../SessionManager.kt`,
 * `Auth/.../settingsMain/.../SettingsSessionManager.kt`.
 */
class EncryptedSessionManager(
    private val store: CloudSessionStore,
) : SessionManager {

    override suspend fun saveSession(session: UserSession) {
        store.save(sessionJson.encodeToString(session))
    }

    override suspend fun loadSession(): UserSession {
        val raw = store.load() ?: throw NoSessionFoundException()
        return try {
            sessionJson.decodeFromString<UserSession>(raw)
        } catch (_: Exception) {
            // Corrupt/unreadable stored session = logged-out state (fail closed).
            // Never log the payload: it may contain token material.
            throw NoSessionFoundException()
        }
    }

    override suspend fun deleteSession() {
        store.clear()
    }
}

/**
 * supabase-kt 3.9.0 `CodeVerifierCache` backed by the same encrypted store
 * under a separate `sync_state` key. The SDK's `SettingsCodeVerifierCache`
 * writes the raw PKCE verifier to plaintext settings, so it is replaced here
 * (spec §6.1 / Task 2 brief). Source: supabase-kt 3.9.0
 * `Auth/.../CodeVerifierCache.kt` and `SettingsCodeVerifierCache.kt`.
 */
class EncryptedCodeVerifierCache(
    private val store: CloudSessionStore,
) : CodeVerifierCache {

    override suspend fun saveCodeVerifier(codeVerifier: String) {
        store.save(codeVerifier)
    }

    override suspend fun loadCodeVerifier(): String? = store.load()

    override suspend fun deleteCodeVerifier() {
        store.clear()
    }
}
