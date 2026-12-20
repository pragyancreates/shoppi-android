package com.shoppi.data.auth

/**
 * An encoded password hash, stored verbatim (for example in
 * local_users.password_hash).
 *
 * The encoded value is self-describing: it carries the algorithm,
 * version, cost parameters, salt, and hash output, so verification
 * does not need the parameters stored separately.
 */
data class PasswordHash(val encoded: String)

/**
 * Hashes and verifies passwords.
 *
 * Caller contract:
 * - Passwords must be non-empty. Callers reject empty passwords
 *   before calling; implementations also reject an empty
 *   CharArray rather than silently hashing it.
 * - Passwords and hashes must never be logged.
 * - The password is passed as a CharArray so the caller can clear
 *   it after the call. Implementations must not retain the array
 *   or anything derived from it beyond the returned hash, and must
 *   not clear or modify the caller's array.
 * - verify returns false rather than throwing when encoded
 *   is malformed or is not an Argon2id hash this implementation
 *   produced.
 */
interface PasswordHasher {
    fun hash(password: CharArray): PasswordHash

    fun verify(password: CharArray, encoded: String): Boolean
}
