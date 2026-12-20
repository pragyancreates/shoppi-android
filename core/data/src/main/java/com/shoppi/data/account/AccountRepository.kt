package com.shoppi.data.account

import android.database.sqlite.SQLiteConstraintException
import com.shoppi.data.auth.PasswordHasher
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

/**
 * Creates the first company and its admin in one transaction.
 *
 * No device id is involved: companies/local_users are master data with
 * updated_at/row_version/deleted_at, not append-only device_id rows.
 *
 * Password storage: the Argon2 encoded hash is stored in password_hash.
 * Argon2's encoded value is self-describing (salt and cost parameters are
 * embedded in it), so password_salt and password_params are stored as ""
 * and are reserved for a future non-self-describing algorithm / PBKDF2
 * fallback. The raw password is never stored or logged, and the caller
 * keeps ownership of its CharArray (it is not cleared here).
 *
 * Blank required draft fields are a programming error and throw
 * IllegalArgumentException via require(...). Expected storage conflicts
 * (duplicate username/email, other storage failures) return
 * [CreateAccountResult.Failure] instead. Failure messages contain no PII
 * or secrets.
 *
 * Duplicate handling: the user insert is guarded by the
 * (company_id, username) / (company_id, email) unique indexes, and an
 * android.database.sqlite.SQLiteConstraintException from an insert is
 * mapped by message (username/email, else STORAGE). SQLCipher 4.21 ships
 * no SQLiteConstraintException class of its own in its jar, so the
 * framework type is expected to propagate. Because a new company gets a
 * fresh UUID, those composite indexes alone cannot reject a username/email
 * already used under a previously seeded company on this single-company
 * (v1) device, so the transaction also checks live users globally via
 * findByIdentifier (still inside the transaction, after the company
 * insert). Throwing there rolls the company insert back together with
 * any partial work, exactly like the constraint path. Cross-column
 * collisions fail closed and are classified by the existing column that
 * matched: a new username equal (case-insensitively) to an existing email
 * reports DUPLICATE_EMAIL, and a new email equal to an existing username
 * reports DUPLICATE_USERNAME. The username identifier is checked first.
 *
 * Outbox rows use baseRowVersion = null for both entities: a creation has
 * no predecessor row version. The payloads carry the resulting
 * rowVersion = 1 snapshot and never any password material.
 *
 * [onboardingCompletedAt] defaults to null, preserving the plain
 * first-company creation. The onboarding finish passes the current
 * time so the company is created already completed in this same
 * transaction (and the company outbox payload, built from the entity,
 * carries the stamp).
 */
class AccountRepository(
    private val transactionRunner: TransactionRunner,
    private val outboxWriter: OutboxWriter,
    private val passwordHasher: PasswordHasher,
    private val clock: Clock,
    private val passwordDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    suspend fun createCompanyWithAdmin(
        company: CompanyDraft,
        admin: AdminDraft,
        password: CharArray,
        onboardingCompletedAt: Long? = null,
    ): CreateAccountResult {
        require(company.name.isNotBlank()) { "Company name must not be blank" }
        require(company.invoicePrefix.isNotBlank()) { "Invoice prefix must not be blank" }
        require(admin.displayName.isNotBlank()) { "Display name must not be blank" }
        require(admin.username.isNotBlank()) { "Username must not be blank" }
        require(admin.email.isNotBlank()) { "Email must not be blank" }

        // Trim identifiers before duplicate checks and storage; case is
        // preserved and lookups stay case-insensitive (NOCASE).
        val username = admin.username.trim()
        val email = admin.email.trim()
        val displayName = admin.displayName.trim()

        // Hash before opening the transaction: Argon2 is slow, and a hasher
        // failure (including the hasher rejecting an empty password) must
        // write nothing.
        val passwordHash = try {
            // Argon2 is CPU-bound: hash off the caller's (typically Main)
            // thread, still before any transaction is opened.
            withContext(passwordDispatcher) {
                passwordHasher.hash(password)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return CreateAccountResult.Failure(
                reason = CreateAccountFailure.STORAGE,
                message = STORAGE_MESSAGE,
            )
        }

        return try {
            transactionRunner.inTransaction { db ->
                val now = clock.nowMillis()
                val companyEntity = CompanyEntity(
                    id = UUID.randomUUID().toString(),
                    name = company.name,
                    gstin = company.gstin,
                    phone = company.phone,
                    email = company.email,
                    addressLine1 = company.addressLine1,
                    addressLine2 = company.addressLine2,
                    city = company.city,
                    state = company.state,
                    stateCode = company.stateCode,
                    pincode = company.pincode,
                    invoicePrefix = company.invoicePrefix,
                    bankName = null,
                    bankAccountHolder = null,
                    bankAccountNumber = null,
                    bankBranch = null,
                    bankIfsc = null,
                    shopType = company.shopType,
                    onboardingCompletedAt = onboardingCompletedAt,
                    cloudCompanyId = null,
                    createdAt = now,
                    updatedAt = now,
                    rowVersion = 1L,
                    deletedAt = null,
                )
                db.companyDao().insert(companyEntity)

                // Inside-transaction duplicate check (see class KDoc): a live
                // user anywhere on this device with the same username/email,
                // compared case-insensitively by the NOCASE query/columns.
                db.localUserDao().findByIdentifier(username)?.let { existing ->
                    when {
                        existing.username.equals(username, ignoreCase = true) ->
                            throw DuplicateAccountException(CreateAccountFailure.DUPLICATE_USERNAME)
                        existing.email.equals(username, ignoreCase = true) ->
                            throw DuplicateAccountException(CreateAccountFailure.DUPLICATE_EMAIL)
                    }
                }
                db.localUserDao().findByIdentifier(email)?.let { existing ->
                    when {
                        existing.email.equals(email, ignoreCase = true) ->
                            throw DuplicateAccountException(CreateAccountFailure.DUPLICATE_EMAIL)
                        existing.username.equals(email, ignoreCase = true) ->
                            throw DuplicateAccountException(CreateAccountFailure.DUPLICATE_USERNAME)
                    }
                }

                val adminEntity = LocalUserEntity(
                    id = UUID.randomUUID().toString(),
                    companyId = companyEntity.id,
                    username = username,
                    email = email,
                    displayName = displayName,
                    role = "admin",
                    passwordHash = passwordHash.encoded,
                    passwordSalt = "",
                    passwordParams = "",
                    isActive = true,
                    failedAttempts = 0,
                    lockedUntil = null,
                    lastLoginAt = null,
                    createdAt = now,
                    updatedAt = now,
                    rowVersion = 1L,
                    deletedAt = null,
                )
                db.localUserDao().insert(adminEntity)

                outboxWriter.record(
                    entityType = "company",
                    entityId = companyEntity.id,
                    opType = "UPSERT",
                    payloadJson = companyPayload(companyEntity),
                    baseRowVersion = null,
                )
                outboxWriter.record(
                    entityType = "user",
                    entityId = adminEntity.id,
                    opType = "UPSERT",
                    payloadJson = userPayload(adminEntity),
                    baseRowVersion = null,
                )

                CreateAccountResult.Success(adminEntity.id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DuplicateAccountException) {
            CreateAccountResult.Failure(
                reason = e.failure,
                message = messageFor(e.failure),
            )
        } catch (e: SQLiteConstraintException) {
            val failure = when {
                e.message.orEmpty().contains("username") ->
                    CreateAccountFailure.DUPLICATE_USERNAME
                e.message.orEmpty().contains("email") ->
                    CreateAccountFailure.DUPLICATE_EMAIL
                else -> CreateAccountFailure.STORAGE
            }
            CreateAccountResult.Failure(
                reason = failure,
                message = messageFor(failure),
            )
        } catch (e: Exception) {
            CreateAccountResult.Failure(
                reason = CreateAccountFailure.STORAGE,
                message = STORAGE_MESSAGE,
            )
        }
    }

    private fun messageFor(failure: CreateAccountFailure): String = when (failure) {
        CreateAccountFailure.DUPLICATE_USERNAME -> "That username is already taken."
        CreateAccountFailure.DUPLICATE_EMAIL -> "That email is already registered."
        CreateAccountFailure.STORAGE -> STORAGE_MESSAGE
    }

    private fun companyPayload(company: CompanyEntity): String = JSONObject().apply {
        put("id", company.id)
        put("name", company.name)
        put("gstin", company.gstin ?: JSONObject.NULL)
        put("phone", company.phone ?: JSONObject.NULL)
        put("email", company.email ?: JSONObject.NULL)
        put("addressLine1", company.addressLine1 ?: JSONObject.NULL)
        put("addressLine2", company.addressLine2 ?: JSONObject.NULL)
        put("city", company.city ?: JSONObject.NULL)
        put("state", company.state ?: JSONObject.NULL)
        put("stateCode", company.stateCode ?: JSONObject.NULL)
        put("pincode", company.pincode ?: JSONObject.NULL)
        put("invoicePrefix", company.invoicePrefix)
        put("bankName", company.bankName ?: JSONObject.NULL)
        put("bankAccountHolder", company.bankAccountHolder ?: JSONObject.NULL)
        put("bankAccountNumber", company.bankAccountNumber ?: JSONObject.NULL)
        put("bankBranch", company.bankBranch ?: JSONObject.NULL)
        put("bankIfsc", company.bankIfsc ?: JSONObject.NULL)
        put("shopType", company.shopType ?: JSONObject.NULL)
        put("onboardingCompletedAt", company.onboardingCompletedAt ?: JSONObject.NULL)
        put("cloudCompanyId", company.cloudCompanyId ?: JSONObject.NULL)
        put("createdAt", company.createdAt)
        put("updatedAt", company.updatedAt)
        put("rowVersion", company.rowVersion)
        put("deletedAt", company.deletedAt ?: JSONObject.NULL)
    }.toString()

    private fun userPayload(user: LocalUserEntity): String = JSONObject().apply {
        // Deliberately excludes passwordHash/passwordSalt/passwordParams.
        put("id", user.id)
        put("companyId", user.companyId)
        put("username", user.username)
        put("email", user.email)
        put("displayName", user.displayName)
        put("role", user.role)
        put("isActive", user.isActive)
        put("failedAttempts", user.failedAttempts)
        put("lockedUntil", user.lockedUntil ?: JSONObject.NULL)
        put("lastLoginAt", user.lastLoginAt ?: JSONObject.NULL)
        put("createdAt", user.createdAt)
        put("updatedAt", user.updatedAt)
        put("rowVersion", user.rowVersion)
        put("deletedAt", user.deletedAt ?: JSONObject.NULL)
    }.toString()

    private class DuplicateAccountException(
        val failure: CreateAccountFailure,
    ) : Exception()

    private companion object {
        const val STORAGE_MESSAGE = "Could not create the account. Please try again."
    }
}
