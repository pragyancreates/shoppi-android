package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

/**
 * One enabled-preset row for a company, mirroring web company_presets
 * (mig 00038): composite PK (company_id, preset_key), rows exist only
 * while a preset is enabled, disabling deletes the row. source is
 * system|custom (writer-owned; Room has no CHECK constraint).
 *
 * There are deliberately no updated_at/row_version/deleted_at sync
 * columns: enablement is insert-or-delete only, and the outbox payload
 * for the delete op needs no version (deleting an absent row is an
 * idempotent no-op). createdAt is the enable timestamp (web
 * enabled_at).
 */
@Entity(
    tableName = "company_presets",
    primaryKeys = ["company_id", "preset_key"],
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class CompanyPresetEntity(
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "preset_key")
    val presetKey: String,
    @ColumnInfo(name = "source")
    val source: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
)
