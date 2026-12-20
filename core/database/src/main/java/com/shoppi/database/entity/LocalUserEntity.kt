package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "local_users",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["company_id", "username"], unique = true),
        Index(value = ["company_id", "email"], unique = true),
        // M22 schema v10: maps imported cloud users. SQLite permits multiple
        // NULLs in a UNIQUE index, so purely-local users coexist (spec §6.7).
        Index(value = ["cloud_user_id"], unique = true),
    ],
)
data class LocalUserEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "username", collate = ColumnInfo.NOCASE)
    val username: String,
    @ColumnInfo(name = "email", collate = ColumnInfo.NOCASE)
    val email: String,
    @ColumnInfo(name = "display_name")
    val displayName: String,
    @ColumnInfo(name = "role")
    val role: String,
    @ColumnInfo(name = "password_hash")
    val passwordHash: String,
    @ColumnInfo(name = "password_salt")
    val passwordSalt: String,
    @ColumnInfo(name = "password_params")
    val passwordParams: String,
    @ColumnInfo(name = "is_active")
    val isActive: Boolean,
    @ColumnInfo(name = "failed_attempts")
    val failedAttempts: Int,
    @ColumnInfo(name = "locked_until")
    val lockedUntil: Long?,
    @ColumnInfo(name = "last_login_at")
    val lastLoginAt: Long?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
    // Declared last so Room's generated v10 schema matches the additive
    // migration's appended column position (M22, spec §6.7).
    @ColumnInfo(name = "cloud_user_id")
    val cloudUserId: String? = null,
)
