package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One company-scoped catalog item, mirroring the web StockItemRow
 * (src/lib/item-row.ts:55-80) with Android integer types: money in
 * paise, quantities in milli-units, GST rate in basis points
 * (1800 = 18%). Sync columns follow CategoryEntity.
 *
 * barcodeKey is the uniqueness key: the lower-trimmed barcode, null
 * when blank. SQLite unique indexes exempt nulls, so any number of
 * barcode-less items coexist per company while duplicate non-blank
 * barcodes are rejected. The writer (items repository) computes it;
 * this entity only stores it.
 *
 * supplierId is plain TEXT with no FK (spec D4): SQLite cannot express web's partial-column SET NULL composite FK, so tenant safety is repository-enforced. status is active|discontinued|archived (web
 * demo check mig 00019); archive is a status update, never a hard
 * delete in the app flows. tallyGuid carries a non-unique index in
 * M8 (web enforces uniqueness in mig 00018; uniqueness is an M26
 * concern, recorded in the spec).
 *
 * The category FK is NO ACTION: web mig 00015 uses ON DELETE SET NULL
 * with a nullable category_id, but categoryId is NOT NULL here (every
 * item files under a live category, Uncategorized at worst), so the
 * app path is reassign-then-soft-delete (M8 Task 3) and the FK only
 * blocks accidental hard deletes of a referenced category.
 */
@Entity(
    tableName = "stock_items",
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
        Index(value = ["company_id", "sku"], unique = true),
        Index(value = ["company_id", "barcode_key"], unique = true),
        Index(value = ["company_id", "category_id"]),
        Index(value = ["company_id", "status"]),
        Index(value = ["company_id", "tally_guid"]),
    ],
)
data class StockItemEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "sku")
    val sku: String,
    @ColumnInfo(name = "barcode")
    val barcode: String?,
    @ColumnInfo(name = "barcode_key")
    val barcodeKey: String?,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "brand")
    val brand: String?,
    @ColumnInfo(name = "model_no")
    val modelNo: String?,
    @ColumnInfo(name = "category_id")
    val categoryId: String,
    @ColumnInfo(name = "source_name")
    val sourceName: String,
    @ColumnInfo(name = "hsn_sac")
    val hsnSac: String?,
    @ColumnInfo(name = "gst_rate_bp")
    val gstRateBp: Long,
    @ColumnInfo(name = "unit")
    val unit: String,
    @ColumnInfo(name = "current_stock_milli")
    val currentStockMilli: Long,
    @ColumnInfo(name = "reorder_point_milli")
    val reorderPointMilli: Long,
    @ColumnInfo(name = "cost_price_paise")
    val costPricePaise: Long,
    @ColumnInfo(name = "selling_price_paise")
    val sellingPricePaise: Long,
    @ColumnInfo(name = "supplier_id")
    val supplierId: String?,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "is_stock_tracked")
    val isStockTracked: Boolean,
    @ColumnInfo(name = "attributes_json")
    val attributesJson: String,
    @ColumnInfo(name = "preset_key")
    val presetKey: String?,
    @ColumnInfo(name = "model_no_not_applicable")
    val modelNoNotApplicable: Boolean,
    @ColumnInfo(name = "needs_review")
    val needsReview: Boolean,
    @ColumnInfo(name = "tally_guid")
    val tallyGuid: String?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)
