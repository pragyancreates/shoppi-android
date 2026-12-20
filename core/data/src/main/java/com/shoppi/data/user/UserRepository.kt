package com.shoppi.data.user

import android.database.sqlite.SQLiteConstraintException
import com.shoppi.data.auth.PasswordHasher
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.dao.LocalUserDao
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * Admin user management for one company.
 *
 * Every mutation resolves the actor and target inside a
 * TransactionRunner transaction (via the transaction database, as in
 * AccountRepository/AuthRepository) and requires MANAGE_USERS via
 * RolePermissions.require; PermissionDeniedException propagates to the
 * caller (it is not mapped to a UserFailure) and nothing is written.
 * An inactive actor is denied the same way, and an actor or target
 * that is missing, soft-deleted, or in another company yields NOT_FOUND.
 *
 * The last active admin of a company cannot be demoted, deactivated,
 * or deleted: those paths check LocalUserDao.countActiveAdmins before
 * writing and return UserFailure.LAST_ADMIN.
 *
 * Password columns: password_hash stores the self-describing encoded
 * hash returned by PasswordHasher (it embeds its algorithm parameters,
 * so verification needs nothing else). password_salt and
 * password_params are therefore stored as empty strings and are
 * reserved for a future non-self-describing algorithm, matching
 * AccountRepository. Raw passwords and hashes are never logged and
 * never appear in outbox payloads. Hashing happens before opening the
 * transaction, and a hasher failure returns STORAGE having written
 * nothing (an empty password instead throws via require, before hashing).
 *
 * Duplicates are rejected inside the transaction via
 * LocalUserDao.findByIdentifier (case-insensitive, classified by the
 * existing column that matched, exactly as in AccountRepository), with
 * the (company_id, username) / (company_id, email) unique indexes as
 * the backstop: an SQLiteConstraintException from the insert is mapped
 * by message (username/email, else STORAGE). Because login looks users
 * up globally by identifier, the in-transaction check is global rather
 * than per-company.
 *
 * Every mutation writes a sync_outbox row (entityType = user) in the
 * same transaction as the user change, with a JSONObject snapshot
 * payload (as in AccountRepository) that contains no password material.
 * OutboxWriter resolves its DAO at call time (production passes a
 * lambda over the app database provider), so record() joins the
 * caller's transaction on the same database.
 * localUserDao serves listUsers, the one read that needs no
 * transaction.
 */
class UserRepository(
    private val transactionRunner: TransactionRunner,
    private val localUserDao: LocalUserDao,
    private val passwordHasher: PasswordHasher,
    private val clock: Clock,
    private val softDelete: SoftDelete,
    private val outboxWriter: OutboxWriter,
    private val passwordDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    suspend fun listUsers(companyId: String): Flow<List<LocalUserEntity>> =
        localUserDao.observeUsers(companyId)

    suspend fun addUser(
        actorId: String,
        draft: UserDraft,
        password: CharArray,
    ): UserMutationResult {
        require(draft.displayName.isNotBlank()) { "Display name must not be blank" }
        require(draft.username.isNotBlank()) { "Username must not be blank" }
        require(draft.email.isNotBlank()) { "Email must not be blank" }
        require(password.isNotEmpty()) { "Password must not be empty" }

        val encodedHash = hashOrNull(password)
            ?: return failure(UserFailure.STORAGE)

        val username = draft.username.trim()
        val email = draft.email.trim()

        return try {
            transactionRunner.inTransaction { db ->
                val userDao = db.localUserDao()
                val actor = userDao.getById(actorId)
                    ?: return@inTransaction failure(UserFailure.NOT_FOUND, "Actor not found")
                requireAdminActor(actor)

                checkDuplicates(userDao, username, email)

                val now = clock.nowMillis()
                val user = LocalUserEntity(
                    id = UUID.randomUUID().toString(),
                    companyId = actor.companyId,
                    username = username,
                    email = email,
                    displayName = draft.displayName.trim(),
                    role = draft.role.name.lowercase(Locale.ROOT),
                    passwordHash = encodedHash,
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
                userDao.insert(user)
                outboxWriter.record(
                    entityType = ENTITY_TYPE,
                    entityId = user.id,
                    opType = OP_UPSERT,
                    payloadJson = userPayload(user),
                    baseRowVersion = null,
                )
                UserMutationResult.Success
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PermissionDeniedException) {
            throw e
        } catch (e: DuplicateUserException) {
            failure(e.failure)
        } catch (e: SQLiteConstraintException) {
            failure(constraintFailure(e))
        } catch (e: Exception) {
            failure(UserFailure.STORAGE)
        }
    }

    suspend fun updateRole(
        actorId: String,
        targetId: String,
        role: Role,
    ): UserMutationResult = mutate(actorId, targetId) { userDao, _, target ->
        if (role != Role.ADMIN && isOnlyActiveAdmin(userDao, target)) {
            return@mutate failure(
                UserFailure.LAST_ADMIN,
                "The last active admin cannot be demoted",
            )
        }

        val updated = target.copy(
            role = role.name.lowercase(Locale.ROOT),
            updatedAt = clock.nowMillis(),
            rowVersion = target.rowVersion + 1,
        )
        userDao.update(updated)
        outboxWriter.record(
            entityType = ENTITY_TYPE,
            entityId = updated.id,
            opType = OP_UPSERT,
            payloadJson = userPayload(updated),
            baseRowVersion = target.rowVersion,
        )
        UserMutationResult.Success
    }

    suspend fun setActive(
        actorId: String,
        targetId: String,
        active: Boolean,
    ): UserMutationResult = mutate(actorId, targetId) { userDao, _, target ->
        if (!active && isOnlyActiveAdmin(userDao, target)) {
            return@mutate failure(
                UserFailure.LAST_ADMIN,
                "The last active admin cannot be deactivated",
            )
        }

        val updated = target.copy(
            isActive = active,
            updatedAt = clock.nowMillis(),
            rowVersion = target.rowVersion + 1,
        )
        userDao.update(updated)
        outboxWriter.record(
            entityType = ENTITY_TYPE,
            entityId = updated.id,
            opType = OP_UPSERT,
            payloadJson = userPayload(updated),
            baseRowVersion = target.rowVersion,
        )
        UserMutationResult.Success
    }

    suspend fun resetPassword(
        actorId: String,
        targetId: String,
        password: CharArray,
    ): UserMutationResult {
        require(password.isNotEmpty()) { "Password must not be empty" }

        val encodedHash = hashOrNull(password)
            ?: return failure(UserFailure.STORAGE)

        return mutate(actorId, targetId) { userDao, _, target ->
            val updated = target.copy(
                passwordHash = encodedHash,
                passwordSalt = "",
                passwordParams = "",
                failedAttempts = 0,
                lockedUntil = null,
                updatedAt = clock.nowMillis(),
                rowVersion = target.rowVersion + 1,
            )
            userDao.update(updated)
            outboxWriter.record(
                entityType = ENTITY_TYPE,
                entityId = updated.id,
                opType = OP_UPSERT,
                payloadJson = userPayload(updated),
                baseRowVersion = target.rowVersion,
            )
            UserMutationResult.Success
        }
    }

    suspend fun deleteUser(
        actorId: String,
        targetId: String,
    ): UserMutationResult = mutate(actorId, targetId) { userDao, _, target ->
        if (isOnlyActiveAdmin(userDao, target)) {
            return@mutate failure(
                UserFailure.LAST_ADMIN,
                "The last active admin cannot be deleted",
            )
        }

        val tombstone = softDelete.deleteUser(target)
        userDao.update(tombstone)
        outboxWriter.record(
            entityType = ENTITY_TYPE,
            entityId = tombstone.id,
            opType = OP_DELETE,
            payloadJson = userDeletePayload(tombstone),
            baseRowVersion = target.rowVersion,
        )
        UserMutationResult.Success
    }

    /**
     * Shared mutation skeleton: one transaction, actor resolved and
     * required to hold MANAGE_USERS while active, target resolved in
     * the actor company. Cancellation and permission denials propagate;
     * other failures map to STORAGE with the transaction rolled back.
     */
    private suspend fun mutate(
        actorId: String,
        targetId: String,
        block: suspend (LocalUserDao, LocalUserEntity, LocalUserEntity) -> UserMutationResult,
    ): UserMutationResult = try {
        transactionRunner.inTransaction { db ->
            val userDao = db.localUserDao()
            val actor = userDao.getById(actorId)
                ?: return@inTransaction failure(UserFailure.NOT_FOUND, "Actor not found")
            requireAdminActor(actor)
            val target = userDao.getById(targetId)
                ?.takeIf { it.companyId == actor.companyId }
                ?: return@inTransaction failure(UserFailure.NOT_FOUND, "User not found")
            block(userDao, actor, target)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: PermissionDeniedException) {
        throw e
    } catch (e: SQLiteConstraintException) {
        failure(constraintFailure(e))
    } catch (e: Exception) {
        failure(UserFailure.STORAGE)
    }

    private suspend fun hashOrNull(password: CharArray): String? = try {
        // Argon2 is CPU-bound: hash off the caller's (typically Main)
        // thread, still before any transaction is opened.
        withContext(passwordDispatcher) {
            passwordHasher.hash(password).encoded
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun checkDuplicates(
        userDao: LocalUserDao,
        username: String,
        email: String,
    ) {
        userDao.findByIdentifier(username)?.let { existing ->
            when {
                existing.username.equals(username, ignoreCase = true) ->
                    throw DuplicateUserException(UserFailure.DUPLICATE_USERNAME)
                existing.email.equals(username, ignoreCase = true) ->
                    throw DuplicateUserException(UserFailure.DUPLICATE_EMAIL)
            }
        }
        userDao.findByIdentifier(email)?.let { existing ->
            when {
                existing.email.equals(email, ignoreCase = true) ->
                    throw DuplicateUserException(UserFailure.DUPLICATE_EMAIL)
                existing.username.equals(email, ignoreCase = true) ->
                    throw DuplicateUserException(UserFailure.DUPLICATE_USERNAME)
            }
        }
    }

    private fun requireAdminActor(actor: LocalUserEntity) {
        val role = Role.fromStorage(actor.role)
        RolePermissions.require(role, Permission.MANAGE_USERS)
        if (!actor.isActive) {
            throw PermissionDeniedException(role, Permission.MANAGE_USERS)
        }
    }

    private suspend fun isOnlyActiveAdmin(
        userDao: LocalUserDao,
        target: LocalUserEntity,
    ): Boolean =
        target.isActive &&
            Role.fromStorage(target.role) == Role.ADMIN &&
            userDao.countActiveAdmins(target.companyId) == 1

    private fun constraintFailure(e: SQLiteConstraintException): UserFailure {
        val message = e.message.orEmpty().lowercase(Locale.ROOT)
        return when {
            "username" in message -> UserFailure.DUPLICATE_USERNAME
            "email" in message -> UserFailure.DUPLICATE_EMAIL
            else -> UserFailure.STORAGE
        }
    }

    private fun failure(reason: UserFailure, message: String = messageFor(reason)) =
        UserMutationResult.Failure(reason, message)

    private fun messageFor(reason: UserFailure): String = when (reason) {
        UserFailure.DUPLICATE_USERNAME -> "Username already exists"
        UserFailure.DUPLICATE_EMAIL -> "Email already exists"
        UserFailure.LAST_ADMIN -> "The last active admin cannot be changed this way"
        UserFailure.NOT_FOUND -> "User not found"
        UserFailure.STORAGE -> STORAGE_MESSAGE
    }

    /**
     * JSON snapshot of [user] for the sync outbox, as in
     * AccountRepository. Password material (hash, salt, params) is
     * deliberately excluded.
     */
    /**
     * R-T5-1: the delete op stores the cloud id (or an explicit null for local-only
     * users) so the sync engine can resolve a server delete after the row is gone.
     * Auth fields are untouched (secret-free payload preserved).
     */
    private fun userDeletePayload(user: LocalUserEntity): String =
        JSONObject(userPayload(user)).apply {
            put("cloudUserId", user.cloudUserId ?: JSONObject.NULL)
        }.toString()

    private fun userPayload(user: LocalUserEntity): String = JSONObject().apply {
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

    private class DuplicateUserException(
        val failure: UserFailure,
    ) : Exception()

    private companion object {
        const val ENTITY_TYPE = "user"
        const val OP_UPSERT = "UPSERT"
        const val OP_DELETE = "DELETE"
        const val STORAGE_MESSAGE = "Could not save user. Please try again."
    }
}
