package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One company-scoped inventory category.
 *
 * Mirrors the master-data sync-column conventions of [CompanyEntity] and
 * [LocalUserEntity]: client-generated TEXT id, created/updated stamps,
 * an incrementing row_version, and a nullable deleted_at tombstone.
 * The company_id foreign key follows LocalUserEntity (ON DELETE CASCADE);
 * company removal on Android is a soft-delete, so the cascade only fires
 * on a genuine hard delete of the company row.
 *
 * slug (added in schema v3) is set on create via slugifyCategory and
 * left unchanged on rename, and is deliberately not unique-indexed
 * either: punctuation-colliding distinct names slugify alike and stay
 * distinct live categories, and tombstones retain their slug.
 *
 * There is deliberately no unique index on (company_id, name): the web
 * duplicate rule (CategoryManager) is checked against live categories
 * only, so a tombstoned name must be reusable after deletion, which a
 * non-partial unique index would block. CategoryRepository enforces the
 * rule inside its transaction instead.
 */
@Entity(
    tableName = "categories",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["company_id"]),
    ],
)
data class CategoryEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "slug")
    val slug: String?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)
