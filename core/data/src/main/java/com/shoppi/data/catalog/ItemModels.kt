package com.shoppi.data.catalog

import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.Money
import com.shoppi.model.Quantity
import com.shoppi.model.preset.PresetAttributeValue

/**
 * Presence-tracked HSN input, mirroring web item-row.ts:115,127: the form
 * always sends a string, so an explicit blank means the owner cleared it
 * — with a preset it stays null (never the preset default), with no
 * resolved preset it falls back to the legacy "8528" on create (web:
 * `"" || "8528"` when neither preset nor tally guid). An omitted value
 * takes the preset default (or the legacy no-preset "8528" on create).
 */
sealed interface HsnInput {
    object Omitted : HsnInput
    data class Explicit(val value: String?) : HsnInput
}

/**
 * Presence-tracked preferred-supplier input (M10 spec section 7.1 /
 * D8, mirroring [HsnInput]): [Omitted] leaves the stored supplier
 * untouched (stock-only, bulk, and status patch callers default to
 * it and never touch the supplier), Explicit(null) clears it, and
 * Explicit(id) sets it after ItemRepository validates that the id is
 * a live supplier of the same company. The item form always sends
 * Explicit (its draft carries the picked id or null), so picking
 * "No supplier" on edit persists as a clear instead of a silent no-op.
 */
sealed interface SupplierInput {
    object Omitted : SupplierInput
    data class Explicit(val value: String?) : SupplierInput
}

/**
 * Create-item input (Plan 07 Task 4). gstRatePercent/unit are required:
 * the form seeds them from the preset (web preset-item-form.ts
 * defaultDraftForPreset:81-82), the repository only applies the web
 * row fallbacks for a blank unit (item-row.ts:129). reorderPoint null
 * means the M7 settings default (ReorderDefaultsRepository).
 */
data class ItemInput(
    val name: String,
    val brand: String? = null,
    val modelNo: String? = null,
    val modelNoNotApplicable: Boolean = false,
    val categoryId: String? = null,
    val presetKey: String? = null,
    val attributes: Map<String, PresetAttributeValue> = emptyMap(),
    val hsn: HsnInput = HsnInput.Omitted,
    val gstRatePercent: Int,
    val unit: String,
    val currentStock: Quantity = Quantity(0),
    val reorderPoint: Quantity? = null,
    val costPrice: Money = Money.ZERO,
    val sellingPrice: Money = Money.ZERO,
    val isStockTracked: Boolean = true,
    val barcode: String? = null,
    val sku: String? = null,
    val supplierId: String? = null,
)

/**
 * Edit-item patch: a null field is untouched (web item-update.ts writes
 * only present keys). Two consequences: an empty string is a deliberate
 * clear for brand/model/barcode/unit-fallback, and a blank presetKey
 * clears the preset (null alone cannot express clearing here).
 * [presetSwitch] is an explicit caller signal that the form switched
 * preset; the repository also derives a switch whenever the effective
 * presetKey differs from the stored one, and only the derived switch
 * moves the category.
 */
data class ItemPatch(
    val name: String? = null,
    val brand: String? = null,
    val modelNo: String? = null,
    val modelNoNotApplicable: Boolean? = null,
    val categoryId: String? = null,
    val presetKey: String? = null,
    val attributes: Map<String, PresetAttributeValue>? = null,
    val hsn: HsnInput? = null,
    val gstRatePercent: Int? = null,
    val unit: String? = null,
    val currentStock: Quantity? = null,
    val reorderPoint: Quantity? = null,
    val costPrice: Money? = null,
    val sellingPrice: Money? = null,
    val isStockTracked: Boolean? = null,
    val barcode: String? = null,
    val sku: String? = null,
    /**
     * Lifecycle status (active|discontinued|archived); null leaves the
     * stored status untouched. Added in M8 Task 9 for bulk status
     * updates and archive-Undo restore (web bulk update sets status
     * via the same update path, app.catalog.tsx handleBulkUpdate).
     * Always applied with fromFormSave=false by bulk/detail callers so
     * a status-only change never clears needs_review (T4 semantics).
     */
    val status: String? = null,
    /**
     * Preferred supplier (M10 D8): defaults to [SupplierInput.Omitted]
     * so every non-form patch caller (bulk category/status, barcode,
     * stock adjust via updateItem) leaves the stored supplier intact.
     */
    val supplier: SupplierInput = SupplierInput.Omitted,
    val presetSwitch: Boolean = false,
    /** Immutable row captured on opening the edit form. Commands without a form omit it. */
    val opened: StockItemEntity? = null,
)

/**
 * Result of an item mutation, following CategoryResult (SettingsModels.kt)
 * with a fieldErrors map like SettingsResult for form validation errors.
 * Messages mirror web strings where they exist (see ItemRepository KDoc).
 */
sealed interface ItemResult {
    data class Success(val itemId: String, val changed: Boolean = true) : ItemResult

    data class Failure(
        val reason: ItemFailure,
        val message: String,
        val fieldErrors: Map<String, String> = emptyMap(),
    ) : ItemResult
}

enum class ItemFailure {
    CONFLICT,
    PERMISSION_DENIED,
    NOT_FOUND,
    VALIDATION,
    DUPLICATE_SKU,
    DUPLICATE_BARCODE,
    STORAGE,
}
