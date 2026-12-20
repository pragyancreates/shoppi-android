package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One company-authored preset, mirroring web company_custom_presets
 * (mig 00038; columns per src/lib/company-preset-mapping.ts:9-10)
 * with fieldsJson storing the PresetFieldDef list encoded by the
 * :core:model attribute codec (opaque text at this layer).
 *
 * key is unique per company (web unique (company_id, key); the
 * custom_ prefix shape is writer-validated per Task 1 validation,
 * not a DB check). categoryId is NOT NULL here although the web
 * column is nullable SET NULL: the web editor requires a category,
 * so Android makes it a required FK (NO ACTION; categories are
 * soft-deleted only). Archive is isActive = false via update, not a
 * tombstone, so archived customs keep resolving for existing items.
 */
@Entity(
    tableName = "company_custom_presets",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["category_id"],
            onDelete = ForeignKey.NO_ACTION,
        ),
    ],
    indices = [
        Index(value = ["company_id", "key"], unique = true),
        Index(value = ["company_id", "is_active"]),
    ],
)
data class CompanyCustomPresetEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "key")
    val key: String,
    @ColumnInfo(name = "label")
    val label: String,
    @ColumnInfo(name = "base_preset_key")
    val basePresetKey: String?,
    @ColumnInfo(name = "fields_json")
    val fieldsJson: String,
    @ColumnInfo(name = "default_hsn")
    val defaultHsn: String?,
    @ColumnInfo(name = "default_gst_percent")
    val defaultGstPercent: Int,
    @ColumnInfo(name = "default_unit")
    val defaultUnit: String,
    @ColumnInfo(name = "default_is_stock_tracked")
    val defaultIsStockTracked: Boolean,
    @ColumnInfo(name = "has_model_no")
    val hasModelNo: Boolean,
    @ColumnInfo(name = "category_id")
    val categoryId: String,
    @ColumnInfo(name = "is_active")
    val isActive: Boolean,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)
