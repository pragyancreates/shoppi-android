package com.shoppi.data.db

import com.shoppi.data.clock.Clock
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.PartyEntity

/**
 * Builds sync-safe soft-delete (tombstone) copies of master-data rows.
 *
 * Pure helper: it returns a modified copy and never touches the database.
 * The caller persists the copy with the DAO's `update()` method, in the
 * same transaction as any other writes (for example the sync outbox row),
 * so the tombstone and its version bump commit or roll back together.
 *
 * Tombstone semantics: `deletedAt` and `updatedAt` are stamped with the
 * same `clock.nowMillis()` value and `rowVersion` is incremented by one.
 * Deleting an already-deleted row is idempotent: the row is returned
 * unchanged, with no re-stamp, no second version bump, and (for users) no
 * second identifier suffix.
 *
 * Master-data read queries exclude tombstones (`deleted_at IS NULL`), so
 * a persisted tombstone disappears from `getById`/`findByIdentifier`,
 * observe flows, and counts without deleting the database row. The row
 * remains available for sync/backup as the delete tombstone.
 */
class SoftDelete(
    private val clock: Clock,
) {

    /**
     * Returns [company] tombstoned, or unchanged if it is already deleted.
     */
    fun deleteCompany(company: CompanyEntity): CompanyEntity {
        if (company.deletedAt != null) return company
        val now = clock.nowMillis()
        return company.copy(
            deletedAt = now,
            updatedAt = now,
            rowVersion = company.rowVersion + 1,
        )
    }

    /**
     * Returns [category] tombstoned, or unchanged if it is already deleted.
     *
     * Unlike users, categories have no unique index on their name, so
     * the tombstone keeps its name unchanged and the name becomes
     * reusable for a new live category in the same company (matching
     * the web, where deletion removes the row).
     */
    fun deleteCategory(category: CategoryEntity): CategoryEntity {
        if (category.deletedAt != null) return category
        val now = clock.nowMillis()
        return category.copy(
            deletedAt = now,
            updatedAt = now,
            rowVersion = category.rowVersion + 1,
        )
    }

    /**
     * Returns [party] tombstoned, or unchanged if it is already deleted.
     *
     * The unique (company_id, party_type, name_key) index is not
     * partial, so the tombstone rewrites nameKey to the unique
     * deleted-row key `deleted:<id>` (spec B7, mirroring [deleteUser]'s
     * identifier freeing): the display name stays untouched and a new
     * live party can reuse it in the same company and type.
     */
    fun deleteParty(party: PartyEntity): PartyEntity {
        if (party.deletedAt != null) return party
        val now = clock.nowMillis()
        return party.copy(
            nameKey = "deleted:" + party.id,
            deletedAt = now,
            updatedAt = now,
            rowVersion = party.rowVersion + 1,
        )
    }

    /**
     * Returns [user] tombstoned, or unchanged if it is already deleted.
     *
     * The unique indexes on `(company_id, username)` and
     * `(company_id, email)` are not partial, so a tombstone would keep
     * blocking reuse of the original identifiers. To free them, this
     * helper deterministically rewrites **both** identifiers by appending
     * the suffix `~deleted~<id>` (for example `alice~deleted~user-1`
     * and `alice@example.com~deleted~user-1`). A new live user can then
     * be created with the original username/email in the same company.
     *
     * Deactivation (`isActive = false`) is unrelated: it keeps the
     * identifiers and is not handled here.
     */
    fun deleteUser(user: LocalUserEntity): LocalUserEntity {
        if (user.deletedAt != null) return user
        val now = clock.nowMillis()
        val suffix = deletedIdentifierSuffix(user.id)
        return user.copy(
            username = user.username + suffix,
            email = user.email + suffix,
            deletedAt = now,
            updatedAt = now,
            rowVersion = user.rowVersion + 1,
        )
    }

    /**
     * Returns [user] restored from a tombstone, or unchanged if it is
     * not deleted (restoring an already-live user is a no-op).
     *
     * Strips exactly the `~deleted~<id>` suffix written by [deleteUser]
     * from both identifiers (identifiers without that suffix are left
     * as-is), clears `deletedAt`, stamps `updatedAt`, and increments
     * `rowVersion`.
     *
     * If the original username/email has since been reused by another
     * live user, persisting the restored copy is rejected by the
     * non-partial unique indexes. That failure is intentional: there is
     * no fallback renaming, and the caller must surface the conflict
     * rather than silently inventing a new identifier.
     */
    fun restoreUser(user: LocalUserEntity): LocalUserEntity {
        if (user.deletedAt == null) return user
        val suffix = deletedIdentifierSuffix(user.id)
        return user.copy(
            username = user.username.removeSuffix(suffix),
            email = user.email.removeSuffix(suffix),
            deletedAt = null,
            updatedAt = clock.nowMillis(),
            rowVersion = user.rowVersion + 1,
        )
    }

    private fun deletedIdentifierSuffix(userId: String): String = "~deleted~$userId"
}
