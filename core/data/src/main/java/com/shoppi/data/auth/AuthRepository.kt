package com.shoppi.data.auth

import com.shoppi.data.clock.Clock
import com.shoppi.data.db.TransactionRunner
import com.shoppi.database.dao.LocalUserDao
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Outcome of a local login attempt.
 *
 * There is deliberately no distinct result for an unknown identifier:
 * unknown identifiers, wrong passwords, and inactive users all return
 * [InvalidCredentials], so a caller cannot enumerate which identifiers
 * exist.
 */
sealed interface LoginResult {
    data class Success(val userId: String) : LoginResult

    data object InvalidCredentials : LoginResult

    data class Locked(val untilMillis: Long) : LoginResult
}

/**
 * Local username/email-and-password login with per-user throttling.
 *
 * The identifier is trimmed before lookup (case is preserved; lookup
 * stays case-insensitive via [LocalUserDao.findByIdentifier]).
 * An inactive user is rejected as [LoginResult.InvalidCredentials]
 * without verifying the password. A user whose lockedUntil is in
 * the future is rejected as [LoginResult.Locked] before verification,
 * even if the password is correct, and their counters are left
 * unchanged.
 *
 * A wrong password increments failedAttempts. Once the new count
 * reaches five, the account locks for
 * min(30s * 2^(count - 5), 300s) and [LoginResult.Locked] is
 * returned; below the threshold [LoginResult.InvalidCredentials] is
 * returned. A successful login resets failedAttempts and
 * lockedUntil, stamps lastLoginAt, and bumps updatedAt and
 * rowVersion. Counter and lock updates persist in a
 * [TransactionRunner] transaction, re-reading the row by id inside
 * the transaction. The fresh row is revalidated against the
 * pre-verification snapshot: a password reset, deactivation, or new
 * lock that happened while the password was being verified causes
 * the attempt to be rejected with [LoginResult.InvalidCredentials]
 * and nothing is written, so a stale successful login cannot
 * resurrect an old password or clear a fresh lock. A failed attempt
 * likewise writes no counters if the fresh row was deactivated or
 * its password hash changed. If the fresh row is missing, the
 * attempt returns [LoginResult.InvalidCredentials] and writes
 * nothing.
 *
 * Authentication counters, lock state, and lastLoginAt are
 * device-local security state, not synced master data, so login
 * writes no sync outbox row. Passwords, hashes, and identifiers are
 * never logged. The caller's password array is not cleared or
 * modified; ownership stays with the caller. An empty password is a
 * failed attempt and is never passed to [PasswordHasher], whose
 * contract rejects empty passwords.
 */
class AuthRepository(
    private val transactionRunner: TransactionRunner,
    private val localUserDao: LocalUserDao,
    private val passwordHasher: PasswordHasher,
    private val clock: Clock,
    private val passwordDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    suspend fun login(identifier: String, password: CharArray): LoginResult {
        val now = clock.nowMillis()
        val user = localUserDao.findByIdentifier(identifier.trim())
            ?: return LoginResult.InvalidCredentials

        if (!user.isActive) return LoginResult.InvalidCredentials

        val lockedUntil = user.lockedUntil
        if (lockedUntil != null && lockedUntil > now) {
            return LoginResult.Locked(lockedUntil)
        }

        // Argon2 verification is CPU-bound: keep it off the caller's
        // (typically Main) thread. The short-circuit still guarantees
        // an empty password is never handed to the hasher.
        val verified = password.isNotEmpty() &&
            withContext(passwordDispatcher) {
                passwordHasher.verify(password, user.passwordHash)
            }
        if (verified) {
            return transactionRunner.inTransaction { transactionDb ->
                val fresh = transactionDb.localUserDao().getById(user.id)
                    ?: return@inTransaction LoginResult.InvalidCredentials
                val freshLockedUntil = fresh.lockedUntil
                val stillValid = fresh.passwordHash == user.passwordHash &&
                    fresh.isActive &&
                    (freshLockedUntil == null || freshLockedUntil <= now)
                if (!stillValid) return@inTransaction LoginResult.InvalidCredentials
                transactionDb.localUserDao().update(
                    fresh.copy(
                        failedAttempts = 0,
                        lockedUntil = null,
                        lastLoginAt = now,
                        updatedAt = now,
                        rowVersion = fresh.rowVersion + 1,
                    ),
                )
                LoginResult.Success(fresh.id)
            }
        }

        return transactionRunner.inTransaction { transactionDb ->
            val fresh = transactionDb.localUserDao().getById(user.id)
                ?: return@inTransaction LoginResult.InvalidCredentials
            if (!fresh.isActive || fresh.passwordHash != user.passwordHash) {
                return@inTransaction LoginResult.InvalidCredentials
            }
            val newFailedAttempts = fresh.failedAttempts + 1
            if (newFailedAttempts >= LOCK_THRESHOLD_ATTEMPTS) {
                val until = now + lockDurationMillis(newFailedAttempts)
                transactionDb.localUserDao().update(
                    fresh.copy(
                        failedAttempts = newFailedAttempts,
                        lockedUntil = until,
                        updatedAt = now,
                        rowVersion = fresh.rowVersion + 1,
                    ),
                )
                LoginResult.Locked(until)
            } else {
                transactionDb.localUserDao().update(
                    fresh.copy(
                        failedAttempts = newFailedAttempts,
                        updatedAt = now,
                        rowVersion = fresh.rowVersion + 1,
                    ),
                )
                LoginResult.InvalidCredentials
            }
        }
    }

    private fun lockDurationMillis(newFailedAttempts: Int): Long {
        val exponent = newFailedAttempts - LOCK_THRESHOLD_ATTEMPTS
        // 30s * 2^4 = 480s already exceeds the cap; avoid shifting
        // for larger counts.
        if (exponent >= 4) return MAX_LOCK_MILLIS
        return minOf(BASE_LOCK_MILLIS * (1L shl exponent), MAX_LOCK_MILLIS)
    }

    private companion object {
        const val LOCK_THRESHOLD_ATTEMPTS = 5
        const val BASE_LOCK_MILLIS = 30_000L
        const val MAX_LOCK_MILLIS = 300_000L
    }
}
