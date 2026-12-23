package com.shoppi.data.catalog

import com.shoppi.data.clock.Clock
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.settings.ReorderDefaultsRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.CategoryDao
import com.shoppi.database.dao.CompanyCustomPresetDao
import com.shoppi.database.dao.CompanyDao
import com.shoppi.database.dao.StockItemDao
import com.shoppi.database.dao.StockMovementDao
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.model.Money
import com.shoppi.model.Quantity
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.preset.PresetAttributeCodec
import com.shoppi.model.preset.PresetAttributeValue
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.PresetItemValidationResult
import com.shoppi.model.preset.PresetValidation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import java.util.UUID

/**
 * Invoice movement types/references (M11 spec section 9; web mig 00043
 * sale / invoice_reversal / invoice). Single home beside the existing
 * ItemRepository movement constants: invoice save (Task 3) and invoice
 * delete (Task 4) both read these instead of minting literals.
 */
internal const val MOVEMENT_SALE = "sale"
internal const val MOVEMENT_INVOICE_REVERSAL = "invoice_reversal"
internal const val REFERENCE_INVOICE = "invoice"

/**
 * Item write core: create/edit/archive with opening/adjustment movements
 * in the same Room transaction as the item row and its outbox row(s)
 * (Plan 07 recorded deviation 1: web writes movements in a second,
 * non-atomic step and flags needs_review on failure â€”
 * useInventoryMutations.ts:95-120,232-252; Android rolls back instead).
 *
 * Web pins (Shoppi v-1.01, read-only):
 * - Row building/defaults: src/lib/item-row.ts buildStockItemRow
 *   (:103-141): trimmed name is source_name (:126), preset without a
 *   model forces model null + not-applicable (:110-111), HSN omitted
 *   takes preset default and only the legacy no-preset/non-Tally path
 *   falls back to "8528" (:115,127), unit blank -> preset default ->
 *   "Nos" (:129), needs_review starts false (:136).
 * - Preset/category resolution on create: src/lib/item-create.ts
 *   resolveItemPreset (:32-52, explicit > system > custom) and
 *   resolveItemCategoryId (:55-78, requested > preset slug >
 *   preset categoryId > Uncategorized seeded). Android additionally
 *   requires a requested category to be live+company-owned (brief
 *   "requested live"); an invalid requested id falls through.
 * - Form tracking rule: src/lib/preset-item-form.ts toSaveData
 *   (:217-243): a preset with defaultIsStockTracked=false forces the
 *   item untracked regardless of the draft flag. Untracked items clamp
 *   current stock to 0 (brief pin; web form drafts carry 0 there).
 * - Movement rules: src/hooks/useInventoryMutations.ts opening
 *   (:95-110, type opening, manual/"Item created",
 *   "Opening stock for <name>") and adjustment (:235-240,
 *   manual/"Stock edited", "Manual stock adjustment for <name>").
 *   shouldCreateOpeningMovement (item-row.ts:149-157): tracked and
 *   stock != 0 only.
 * - Update merge: src/lib/item-update.ts buildStockItemUpdate
 *   (:37-84, present keys only, source_name never touched :34,
 *   needs_review cleared only when markReviewed :43) over
 *   mergeItemAttributes (item-row.ts:164-181: absent declared keys
 *   cleared, undeclared legacy keys preserved; preset change replaces).
 *   filterAttributesToPreset is preset-item-form.ts:136-148.
 * - Preset-switch category: item-create.ts
 *   resolveCategoryForPresetUpdate (:89-99) never downgrades a known
 *   category to Uncategorized; useInventoryMutations.ts:195-211
 *   applies it on edit. Android brief order: an explicit live
 *   patch.categoryId wins over the switch move (web form never sends
 *   both, preset-item-form.ts toSaveData categoryId undefined with
 *   a preset).
 * - SKU: ItemFormSheet.tsx:65-66 `STK-<base36Now uppercase>`, :294-297
 *   "SKU is required" / "SKU already exists" (case-sensitive compare
 *   per audit 04 section 1.1). Duplicate barcode friendly message:
 *   src/lib/item-write-errors.ts:8-10 verbatim.
 * - Permissions: app.catalog.tsx PermissionGate create_item (:435)
 *   / edit_item (:595); T1 mapped both roles to CREATE_ITEM/EDIT_ITEM
 *   (RolePermissions.kt:28-29,40-41), so both ADMIN and INVENTOR pass
 *   in production. [permissionAllows] is a test seam defaulting to
 *   RolePermissions.allows so the denial path (write nothing) is
 *   testable at all.
 *
 * Pins where the brief/web leave a choice (recorded):
 * - HSN explicit blank follows web item-row.ts:115,127 exactly
 *   (fix round 1, controller ruling: web wins over the brief pin):
 *   with a preset it stays null (never the preset default); with no
 *   resolved preset it falls back to the legacy "8528" (tallyGuid is
 *   always null in M8, so web's preset||tally collapses to preset).
 * - Update HSN Omitted => keep stored (presence only matters on
 *   create); Explicit blank clears, Explicit(v) sets trimmed v.
 * - Update draft validation runs only when identity fields are
 *   touched (name/brand/model/attributes/presetKey), mirroring web
 *   where only the form validates (stock-only/bulk updates do not).
 *   Clean-name stays preset-flow-only inside PresetValidation.
 * - Attributes on a preset switch with patch.attributes absent are
 *   left untouched (web buildStockItemUpdate writes attributes only
 *   when present, item-update.ts:68-82); present attributes replace
 *   wholesale filtered to the new preset.
 * - Stock: an adjustment movement is written iff the stored stock
 *   value changes for any reason (explicit stock edit, or the
 *   untracked-after-patch clamp to 0), delta = final - stored, in the
 *   same transaction. This extends web's form-save behaviour (which
 *   always sends currentStock) to tracked-flip-only patches so the
 *   ledger always explains the stored column.
 * - Numerics present on create/update must be >= 0 even when stock
 *   fields are hidden for untracked items (typed API; stricter than
 *   web's hidden-field skip in preset-item-form.ts validateDraft).
 * - Status/movementType values are app-layer literals only
 *   ("active"/"archived"; "opening"/"adjustment"): schema v3 has no
 *   DB CHECK (T2), so this repository owns enum validity.
 * - Uniqueness: pre-checks inside the transaction see live rows incl.
 *   archived (StockItemDao getBySku/getByBarcodeKey exclude only
 *   tombstones). The T2 unique indexes are non-partial, so a
 *   tombstoned SKU/barcode (or a race) passes pre-checks and throws
 *   at insert/update; those SQLite constraint violations are mapped
 *   to the same friendly DUPLICATE_* failures (controller pointer).
 * - Barcode charset printable ASCII (0x20..0x7E) is validated at save
 *   (recorded deviation 6; audit 04 section 9.3) with an Android-only
 *   message (web has no counterpart).
 * - A no-change update (incl. empty patch) is a no-op success with no
 *   rowVersion bump and no outbox row (web returns early on an empty
 *   patch, useInventoryMutations.ts:215-217). Archiving an already
 *   archived item is likewise an idempotent no-op success.
 * - observeItem is the live-catalog view (archived reads as null via
 *   StockItemDao.observeLiveItem); getItem still resolves
 *   archived rows. CategorySeeder methods are called only inside the
 *   transaction below (their db-pair contract, Task 3).
 */
class ItemRepository(
    private val transactionRunner: TransactionRunner,
    private val itemDao: StockItemDao,
    private val movementDao: StockMovementDao,
    @Suppress("unused") private val categoryDao: CategoryDao,
    @Suppress("unused") private val companyDao: CompanyDao,
    private val customPresetDao: CompanyCustomPresetDao,
    private val presetResolver: PresetResolver,
    private val categorySeeder: CategorySeeder,
    private val reorderDefaultsRepository: ReorderDefaultsRepository,
    private val outboxWriter: OutboxWriter,
    private val clock: Clock,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
    private val permissionAllows: (Role, Permission) -> Boolean = RolePermissions::allows,
) {

    suspend fun createItem(companyId: String, actorRole: Role, input: ItemInput): ItemResult {
        if (!permissionAllows(actorRole, Permission.CREATE_ITEM)) {
            return ItemResult.Failure(ItemFailure.PERMISSION_DENIED, CREATE_PERMISSION_MESSAGE)
        }
        val presetKey = input.presetKey?.trim()?.takeIf { it.isNotEmpty() }
        // Read-only resolution before the transaction (system > custom
        // incl. archived/archived customs keep resolving, T3 resolver).
        val (preset, customPreset) = resolvePresetPreTx(companyId, presetKey)

        val errors = LinkedHashMap<String, String>()
        val validation = PresetValidation.validateItemDraft(
            preset = preset,
            name = input.name,
            brand = input.brand,
            modelNo = input.modelNo,
            modelNoNotApplicable = input.modelNoNotApplicable,
            attributes = input.attributes,
        )
        errors.putAll(validation.errors)
        if (input.gstRatePercent < 0) {
            errors["gstRatePercent"] = GST_NEGATIVE_MESSAGE
        }
        if (input.currentStock.milli > Quantity.MAX_CATALOG_MILLI) errors["currentStock"] = "Current stock is too large"
        if ((input.reorderPoint?.milli ?: 0L) > Quantity.MAX_CATALOG_MILLI) errors["reorderPoint"] = "Reorder point is too large"
        if (input.costPrice.paise > Money.MAX_DOCUMENT_PAISE) errors["costPrice"] = "Cost price is too large"
        if (input.sellingPrice.paise > Money.MAX_DOCUMENT_PAISE) errors["sellingPrice"] = "Selling price is too large"
        if (input.currentStock.milli < 0) {
            errors["currentStock"] = "Current stock cannot be negative"
        }
        input.reorderPoint?.let { reorder ->
            if (reorder.milli < 0) errors["reorderPoint"] = "Reorder point cannot be negative"
        }
        if (input.costPrice.paise < 0) {
            errors["costPrice"] = "Cost price cannot be negative"
        }
        if (input.sellingPrice.paise < 0) {
            errors["sellingPrice"] = "Selling price cannot be negative"
        }
        val barcodeTrimmed = input.barcode?.trim()?.takeIf { it.isNotEmpty() }
        if (barcodeTrimmed != null && !isPrintableAscii(barcodeTrimmed)) {
            errors["barcode"] = BARCODE_CHARSET_MESSAGE
        }
        if (errors.isNotEmpty()) {
            return ItemResult.Failure(ItemFailure.VALIDATION, errors.values.first(), errors.toMap())
        }

        val tracked = input.isStockTracked && preset?.defaultIsStockTracked != false
        val stock = if (tracked) input.currentStock else Quantity(0)
        val reorder = input.reorderPoint ?: quantityFromDouble(reorderDefaultsRepository.load().reorderPoint)
        val hsnSac = when (val hsn = input.hsn) {
            // Web item-row.ts:115,127 verbatim: explicit blank sets
            // hsnSac="" then preset||tally ? ""||null : ""||"8528".
            // tallyGuid is always null in M8, so blank falls back to the
            // legacy "8528" only when no preset resolved; with a preset
            // an explicit blank stays null (never the preset default).
            is HsnInput.Explicit -> hsn.value?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (preset == null) LEGACY_HSN else null
            HsnInput.Omitted -> preset?.defaultHsn?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (preset == null) LEGACY_HSN else null
        }
        val supplierIdTrimmed = input.supplierId?.trim()?.takeIf { it.isNotEmpty() }
        val sku = input.sku?.trim()?.takeIf { it.isNotEmpty() } ?: generateSku()
        val barcodeKey = barcodeTrimmed?.lowercase(Locale.ROOT)
        val attributesForStore: Map<String, PresetAttributeValue> =
            if (preset != null) validation.attributes else input.attributes
        val now = clock.nowMillis()

        return try {
            transactionRunner.inTransaction { db ->
                db.companyDao().getById(companyId)
                    ?: return@inTransaction ItemResult.Failure(
                        ItemFailure.NOT_FOUND, COMPANY_NOT_FOUND_MESSAGE,
                    )
                // Supplier tenant-safety (M10 spec D4/7.1): a non-null
                // supplierId must be a live supplier of this company
                // (active not required); anything else writes nothing.
                if (supplierIdTrimmed != null &&
                    !isLiveSupplier(db, companyId, supplierIdTrimmed)
                ) {
                    return@inTransaction ItemResult.Failure(
                        ItemFailure.VALIDATION, SUPPLIER_UNAVAILABLE_MESSAGE,
                        mapOf("supplierId" to SUPPLIER_UNAVAILABLE_MESSAGE),
                    )
                }
                val itemDaoTx = db.stockItemDao()
                if (itemDaoTx.getBySku(companyId, sku) != null) {
                    return@inTransaction ItemResult.Failure(
                        ItemFailure.DUPLICATE_SKU, SKU_DUPLICATE_MESSAGE,
                    )
                }
                if (barcodeKey != null && itemDaoTx.getByBarcodeKey(companyId, barcodeKey) != null) {
                    return@inTransaction ItemResult.Failure(
                        ItemFailure.DUPLICATE_BARCODE, BARCODE_DUPLICATE_MESSAGE,
                    )
                }
                val category = resolveCreateCategory(
                    db = db,
                    companyId = companyId,
                    requestedCategoryId = input.categoryId,
                    preset = preset,
                    customPreset = customPreset,
                )
                val entity = StockItemEntity(
                    id = idProvider(),
                    companyId = companyId,
                    sku = sku,
                    barcode = barcodeTrimmed,
                    barcodeKey = barcodeKey,
                    name = validation.name,
                    brand = validation.brand.takeIf { it.isNotEmpty() },
                    modelNo = validation.modelNo,
                    categoryId = category.id,
                    sourceName = validation.name,
                    hsnSac = hsnSac,
                    gstRateBp = input.gstRatePercent.toLong() * 100L,
                    unit = input.unit.trim().takeIf { it.isNotEmpty() }
                        ?: preset?.defaultUnit?.trim()?.takeIf { it.isNotEmpty() }
                        ?: DEFAULT_UNIT,
                    currentStockMilli = stock.milli,
                    reorderPointMilli = reorder.milli,
                    costPricePaise = input.costPrice.paise,
                    sellingPricePaise = input.sellingPrice.paise,
                    supplierId = supplierIdTrimmed,
                    status = STATUS_ACTIVE,
                    isStockTracked = tracked,
                    attributesJson = PresetAttributeCodec.encode(attributesForStore),
                    presetKey = preset?.key,
                    modelNoNotApplicable = validation.modelNoNotApplicable,
                    needsReview = false,
                    tallyGuid = null,
                    createdAt = now,
                    updatedAt = now,
                    rowVersion = 1L,
                    deletedAt = null,
                )
                itemDaoTx.insert(entity)
                var movement: StockMovementEntity? = null
                if (tracked && stock.milli != 0L) {
                    movement = StockMovementEntity(
                        id = idProvider(),
                        companyId = companyId,
                        itemId = entity.id,
                        movementType = MOVEMENT_OPENING,
                        quantityDeltaMilli = stock.milli,
                        referenceType = REFERENCE_MANUAL,
                        referenceId = null,
                        referenceNo = OPENING_REFERENCE_NO,
                        notes = "Opening stock for " + entity.name,
                        performedBy = null,
                        createdAt = now,
                        updatedAt = now,
                        rowVersion = 1L,
                        deletedAt = null,
                    )
                    db.stockMovementDao().insert(movement)
                }
                outboxWriter.record(
                    entityType = ENTITY_TYPE_ITEM,
                    entityId = entity.id,
                    opType = OP_UPSERT,
                    payloadJson = itemPayload(entity),
                    baseRowVersion = null,
                )
                movement?.let { row ->
                    outboxWriter.record(
                        entityType = ENTITY_TYPE_MOVEMENT,
                        entityId = row.id,
                        opType = OP_UPSERT,
                        payloadJson = movementPayload(row),
                        baseRowVersion = null,
                    )
                }
                ItemResult.Success(entity.id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            duplicateFailureOrStorage(e)
        }
    }

    suspend fun updateItem(
        companyId: String,
        actorRole: Role,
        itemId: String,
        patch: ItemPatch,
        fromFormSave: Boolean,
    ): ItemResult {
        if (!permissionAllows(actorRole, Permission.EDIT_ITEM)) {
            return ItemResult.Failure(ItemFailure.PERMISSION_DENIED, EDIT_PERMISSION_MESSAGE)
        }
        return try {
            transactionRunner.inTransaction { db ->
                val itemDaoTx = db.stockItemDao()
                val stored = itemDaoTx.getById(itemId)?.takeIf { it.companyId == companyId }
                    ?: return@inTransaction ItemResult.Failure(
                        ItemFailure.NOT_FOUND, ITEM_NOT_FOUND_MESSAGE,
                    )

                if (patch.conflictsWith(stored)) {
                    return@inTransaction ItemResult.Failure(
                        ItemFailure.CONFLICT,
                        "This item changed while you were editing. Reopen it to review the latest values.",
                    )
                }

                val effectivePresetKey: String? = if (patch.presetKey != null) {
                    patch.presetKey.trim().takeIf { it.isNotEmpty() }
                } else {
                    stored.presetKey
                }
                val derivedSwitch = effectivePresetKey != stored.presetKey
                val effectiveSwitch = derivedSwitch || patch.presetSwitch
                val (effectivePreset, effectiveCustom) = resolvePresetInDb(db, companyId, effectivePresetKey)

                val identityTouched = patch.name != null || patch.brand != null ||
                    patch.modelNo != null || patch.modelNoNotApplicable != null ||
                    patch.attributes != null || patch.presetKey != null
                val existingAttributes = PresetAttributeCodec.decodeTolerant(stored.attributesJson)

                var draft: PresetItemValidationResult? = null
                val errors = LinkedHashMap<String, String>()
                if (identityTouched) {
                    draft = PresetValidation.validateItemDraft(
                        preset = effectivePreset,
                        name = patch.name ?: stored.name,
                        brand = patch.brand ?: stored.brand,
                        modelNo = patch.modelNo ?: stored.modelNo,
                        modelNoNotApplicable = patch.modelNoNotApplicable ?: stored.modelNoNotApplicable,
                        attributes = patch.attributes ?: existingAttributes,
                    )
                    errors.putAll(draft.errors)
                }
                patch.gstRatePercent?.let { gst ->
                    if (gst < 0) errors["gstRatePercent"] = GST_NEGATIVE_MESSAGE
                }
                patch.currentStock?.let { stock ->
                    if (stock.milli > Quantity.MAX_CATALOG_MILLI) errors["currentStock"] = "Current stock is too large"
                    if (stock.milli < 0) errors["currentStock"] = "Current stock cannot be negative"
                }
                patch.reorderPoint?.let { reorder ->
                    if (reorder.milli > Quantity.MAX_CATALOG_MILLI) errors["reorderPoint"] = "Reorder point is too large"
                    if (reorder.milli < 0) errors["reorderPoint"] = "Reorder point cannot be negative"
                }
                patch.costPrice?.let { cost ->
                    if (cost.paise > Money.MAX_DOCUMENT_PAISE) errors["costPrice"] = "Cost price is too large"
                    if (cost.paise < 0) errors["costPrice"] = "Cost price cannot be negative"
                }
                patch.sellingPrice?.let { selling ->
                    if (selling.paise > Money.MAX_DOCUMENT_PAISE) errors["sellingPrice"] = "Selling price is too large"
                    if (selling.paise < 0) errors["sellingPrice"] = "Selling price cannot be negative"
                }
                var patchedSku: String? = null
                patch.sku?.let { raw ->
                    patchedSku = raw.trim()
                    if (patchedSku.isEmpty()) errors["sku"] = SKU_REQUIRED_MESSAGE
                }
                patch.status?.let { status ->
                    if (status !in ITEM_STATUSES) errors["status"] = STATUS_INVALID_MESSAGE
                }
                // Supplier merge (M10 D8): Omitted keeps the stored
                // supplier untouched; Explicit(null)/blank clears;
                // Explicit(id) must name a live supplier of this
                // company (active not required), else VALIDATION and
                // nothing below is written.
                val finalSupplierId: String? = when (val supplier = patch.supplier) {
                    SupplierInput.Omitted -> stored.supplierId
                    is SupplierInput.Explicit ->
                        supplier.value?.trim()?.takeIf { it.isNotEmpty() }
                }
                if (patch.supplier is SupplierInput.Explicit &&
                    finalSupplierId != null &&
                    !isLiveSupplier(db, companyId, finalSupplierId)
                ) {
                    errors["supplierId"] = SUPPLIER_UNAVAILABLE_MESSAGE
                }
                var patchedBarcode: String? = null
                patch.barcode?.let { raw ->
                    patchedBarcode = raw.trim().takeIf { it.isNotEmpty() }
                    if (patchedBarcode != null && !isPrintableAscii(patchedBarcode)) {
                        errors["barcode"] = BARCODE_CHARSET_MESSAGE
                    }
                }
                if (errors.isNotEmpty()) {
                    return@inTransaction ItemResult.Failure(
                        ItemFailure.VALIDATION, errors.values.first(), errors.toMap(),
                    )
                }

                val finalSku = patchedSku ?: stored.sku
                val finalBarcode = if (patch.barcode != null) patchedBarcode else stored.barcode
                val finalBarcodeKey = finalBarcode?.lowercase(Locale.ROOT)
                if (finalSku != stored.sku && itemDaoTx.getBySku(companyId, finalSku)
                        ?.takeIf { it.id != itemId } != null
                ) {
                    return@inTransaction ItemResult.Failure(
                        ItemFailure.DUPLICATE_SKU, SKU_DUPLICATE_MESSAGE,
                    )
                }
                if (
                    finalBarcodeKey != null && finalBarcodeKey != stored.barcodeKey &&
                    itemDaoTx.getByBarcodeKey(companyId, finalBarcodeKey)
                        ?.takeIf { it.id != itemId } != null
                ) {
                    return@inTransaction ItemResult.Failure(
                        ItemFailure.DUPLICATE_BARCODE, BARCODE_DUPLICATE_MESSAGE,
                    )
                }

                val trackedAfter = (patch.isStockTracked ?: stored.isStockTracked) &&
                    effectivePreset?.defaultIsStockTracked != false
                val finalStockMilli = if (!trackedAfter) {
                    0L
                } else {
                    patch.currentStock?.milli ?: stored.currentStockMilli
                }

                val finalAttributes: Map<String, PresetAttributeValue> = if (patch.attributes != null) {
                    val incoming: Map<String, PresetAttributeValue> = when {
                        effectivePreset != null -> draft?.attributes ?: patch.attributes
                        else -> patch.attributes
                    }
                    if (effectiveSwitch) {
                        if (effectivePreset == null) {
                            emptyMap()
                        } else {
                            val declared = effectivePreset.fields.map { it.key }.toSet()
                            incoming.filterKeys { it in declared }
                        }
                    } else {
                        val declaredKeys = effectivePreset?.fields?.map { it.key } ?: emptyList()
                        val merged = existingAttributes.toMutableMap()
                        for (key in declaredKeys) {
                            if (key !in incoming) merged.remove(key)
                        }
                        merged.putAll(incoming)
                        merged
                    }
                } else {
                    existingAttributes
                }

                val finalName = if (draft != null && patch.name != null) {
                    draft.name
                } else if (patch.name != null) {
                    patch.name.trim()
                } else {
                    stored.name
                }
                val finalBrand: String? = when {
                    patch.brand != null -> draft?.brand?.takeIf { it.isNotEmpty() }
                    else -> stored.brand
                }
                val finalModelNo: String? = when {
                    patch.modelNo != null || patch.modelNoNotApplicable != null || patch.presetKey != null ->
                        draft?.modelNo
                    else -> stored.modelNo
                }
                val finalModelNotApplicable: Boolean = when {
                    patch.modelNo != null || patch.modelNoNotApplicable != null || patch.presetKey != null ->
                        draft?.modelNoNotApplicable ?: stored.modelNoNotApplicable
                    else -> stored.modelNoNotApplicable
                }
                val finalUnit: String = if (patch.unit != null) {
                    patch.unit.trim().takeIf { it.isNotEmpty() }
                        ?: effectivePreset?.defaultUnit?.trim()?.takeIf { it.isNotEmpty() }
                        ?: DEFAULT_UNIT
                } else {
                    stored.unit
                }
                val finalHsn: String? = when (val hsn = patch.hsn) {
                    null, HsnInput.Omitted -> stored.hsnSac
                    is HsnInput.Explicit -> hsn.value?.trim()?.takeIf { it.isNotEmpty() }
                }

                // Category resolution after uniqueness pre-checks and
                // validation, so a failure above seeds nothing; resolving
                // here may still seed inside this transaction, which
                // rolls back together with the item write on failure.
                var finalCategoryId = stored.categoryId
                val explicitCategory = patch.categoryId?.let { requested ->
                    db.categoryDao().getById(requested)?.takeIf { it.companyId == companyId }
                }
                if (explicitCategory != null) {
                    finalCategoryId = explicitCategory.id
                } else if (derivedSwitch) {
                    val resolved = resolvePresetCategoryForUpdate(
                        db = db,
                        companyId = companyId,
                        preset = effectivePreset,
                        customPreset = effectiveCustom,
                    )
                    if (resolved != null && resolved.slug != UNCATEGORIZED_SLUG) {
                        finalCategoryId = resolved.id
                    }
                    // Resolved Uncategorized (or nothing): keep old category
                    // (resolveCategoryForPresetUpdate, item-create.ts:89-99).
                }

                val now = clock.nowMillis()
                val candidate = stored.copy(
                    sku = finalSku,
                    barcode = finalBarcode,
                    barcodeKey = finalBarcodeKey,
                    name = finalName,
                    brand = finalBrand,
                    modelNo = finalModelNo,
                    categoryId = finalCategoryId,
                    hsnSac = finalHsn,
                    gstRateBp = patch.gstRatePercent?.toLong()?.times(100L) ?: stored.gstRateBp,
                    unit = finalUnit,
                    currentStockMilli = finalStockMilli,
                    reorderPointMilli = patch.reorderPoint?.milli ?: stored.reorderPointMilli,
                    status = patch.status ?: stored.status,
                    costPricePaise = patch.costPrice?.paise ?: stored.costPricePaise,
                    sellingPricePaise = patch.sellingPrice?.paise ?: stored.sellingPricePaise,
                    supplierId = finalSupplierId,
                    isStockTracked = trackedAfter,
                    attributesJson = if (patch.attributes == null) stored.attributesJson
                        else PresetAttributeCodec.encode(finalAttributes),
                    presetKey = effectivePresetKey,
                    modelNoNotApplicable = finalModelNotApplicable,
                    needsReview = if (fromFormSave) false else stored.needsReview,
                    updatedAt = now,
                    rowVersion = stored.rowVersion + 1,
                )
                // sourceName and tallyGuid are deliberately carried over untouched.
                val delta = finalStockMilli - stored.currentStockMilli
                val unchanged = candidate.copy(
                    updatedAt = stored.updatedAt,
                    rowVersion = stored.rowVersion,
                ) == stored
                if (unchanged && delta == 0L) {
                    return@inTransaction ItemResult.Success(itemId)
                }

                itemDaoTx.update(candidate)
                var movement: StockMovementEntity? = null
                if (delta != 0L) {
                    movement = StockMovementEntity(
                        id = idProvider(),
                        companyId = companyId,
                        itemId = candidate.id,
                        movementType = MOVEMENT_ADJUSTMENT,
                        quantityDeltaMilli = delta,
                        referenceType = REFERENCE_MANUAL,
                        referenceId = null,
                        referenceNo = ADJUSTMENT_REFERENCE_NO,
                        notes = "Manual stock adjustment for " + candidate.name,
                        performedBy = null,
                        createdAt = now,
                        updatedAt = now,
                        rowVersion = 1L,
                        deletedAt = null,
                    )
                    db.stockMovementDao().insert(movement)
                }
                outboxWriter.record(
                    entityType = ENTITY_TYPE_ITEM,
                    entityId = candidate.id,
                    opType = OP_UPSERT,
                    payloadJson = itemPayload(candidate),
                    baseRowVersion = stored.rowVersion,
                )
                movement?.let { row ->
                    outboxWriter.record(
                        entityType = ENTITY_TYPE_MOVEMENT,
                        entityId = row.id,
                        opType = OP_UPSERT,
                        payloadJson = movementPayload(row),
                        baseRowVersion = null,
                    )
                }
                ItemResult.Success(candidate.id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            duplicateFailureOrStorage(e)
        }
    }

    suspend fun archiveItem(companyId: String, actorRole: Role, itemId: String): ItemResult {
        if (!permissionAllows(actorRole, Permission.EDIT_ITEM)) {
            return ItemResult.Failure(ItemFailure.PERMISSION_DENIED, EDIT_PERMISSION_MESSAGE)
        }
        return try {
            transactionRunner.inTransaction { db ->
                val itemDaoTx = db.stockItemDao()
                val stored = itemDaoTx.getById(itemId)?.takeIf { it.companyId == companyId }
                    ?: return@inTransaction ItemResult.Failure(
                        ItemFailure.NOT_FOUND, ITEM_NOT_FOUND_MESSAGE,
                    )
                if (stored.status == STATUS_ARCHIVED) {
                    return@inTransaction ItemResult.Success(itemId)
                }
                val updated = stored.copy(
                    status = STATUS_ARCHIVED,
                    updatedAt = clock.nowMillis(),
                    rowVersion = stored.rowVersion + 1,
                )
                itemDaoTx.update(updated)
                outboxWriter.record(
                    entityType = ENTITY_TYPE_ITEM,
                    entityId = updated.id,
                    opType = OP_UPSERT,
                    payloadJson = itemPayload(updated),
                    baseRowVersion = stored.rowVersion,
                )
                ItemResult.Success(updated.id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            duplicateFailureOrStorage(e)
        }
    }

    /**
     * Stock-only manual adjustment (detail-path adjust): mirrors web's
     * adjustment movement (useInventoryMutations.ts:235-239, adjustment /
     * manual / "Manual stock adjustment for <name>"), except the
     * detail-path referenceNo is "Stock adjusted" (spec deviation 3; the
     * form-edit path keeps "Stock edited"). Atomic: item row, movement
     * and both outbox rows commit or roll back together, unlike web's
     * second non-atomic insert (useInventoryMutations.ts:241-252).
     */
    suspend fun adjustStock(
        companyId: String,
        actorRole: Role,
        itemId: String,
        newStock: Quantity,
        note: String?,
    ): ItemResult {
        if (!permissionAllows(actorRole, Permission.EDIT_ITEM)) {
            return ItemResult.Failure(ItemFailure.PERMISSION_DENIED, EDIT_PERMISSION_MESSAGE)
        }
        return try {
            transactionRunner.inTransaction { db ->
                val itemDaoTx = db.stockItemDao()
                // getById already excludes tombstones; live here means
                // company-owned and non-archived.
                val stored = itemDaoTx.getById(itemId)?.takeIf {
                    it.companyId == companyId && it.status != STATUS_ARCHIVED
                } ?: return@inTransaction ItemResult.Failure(
                    ItemFailure.NOT_FOUND, ITEM_NOT_FOUND_MESSAGE,
                )
                if (!stored.isStockTracked) {
                    return@inTransaction ItemResult.Failure(
                        ItemFailure.VALIDATION, STOCK_NOT_TRACKED_MESSAGE,
                    )
                }
                if (newStock.milli !in 0..Quantity.MAX_CATALOG_MILLI) {
                    val message = if (newStock.milli < 0) "Current stock cannot be negative" else "Current stock is too large"
                    return@inTransaction ItemResult.Failure(
                        ItemFailure.VALIDATION, message, mapOf("currentStock" to message),
                    )
                }
                val trimmedNote = note?.trim().orEmpty()
                if (trimmedNote.length > NOTE_MAX_LENGTH) {
                    return@inTransaction ItemResult.Failure(
                        ItemFailure.VALIDATION, NOTE_TOO_LONG_MESSAGE,
                        mapOf("note" to NOTE_TOO_LONG_MESSAGE),
                    )
                }
                val delta = newStock.milli - stored.currentStockMilli
                if (delta == 0L) {
                    return@inTransaction ItemResult.Success(itemId, changed = false)
                }
                val now = clock.nowMillis()
                val updated = stored.copy(
                    currentStockMilli = newStock.milli,
                    updatedAt = now,
                    rowVersion = stored.rowVersion + 1,
                )
                // needsReview, sourceName and tallyGuid carried untouched.
                itemDaoTx.update(updated)
                val movement = StockMovementEntity(
                    id = idProvider(),
                    companyId = companyId,
                    itemId = updated.id,
                    movementType = MOVEMENT_ADJUSTMENT,
                    quantityDeltaMilli = delta,
                    referenceType = REFERENCE_MANUAL,
                    referenceId = null,
                    referenceNo = ADJUSTED_REFERENCE_NO,
                    notes = trimmedNote.takeIf { it.isNotEmpty() }
                        ?: "Manual stock adjustment for " + stored.name,
                    performedBy = null,
                    createdAt = now,
                    updatedAt = now,
                    rowVersion = 1L,
                    deletedAt = null,
                )
                db.stockMovementDao().insert(movement)
                outboxWriter.record(
                    entityType = ENTITY_TYPE_ITEM,
                    entityId = updated.id,
                    opType = OP_UPSERT,
                    payloadJson = itemPayload(updated),
                    baseRowVersion = stored.rowVersion,
                )
                outboxWriter.record(
                    entityType = ENTITY_TYPE_MOVEMENT,
                    entityId = movement.id,
                    opType = OP_UPSERT,
                    payloadJson = movementPayload(movement),
                    baseRowVersion = null,
                )
                ItemResult.Success(updated.id, changed = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            duplicateFailureOrStorage(e)
        }
    }

    /** Live-catalog observation: archived items read as absent (see class KDoc). */
    fun observeItem(companyId: String, itemId: String): Flow<StockItemEntity?> =
        itemDao.observeLiveItem(companyId, itemId)

    /** Ledger rows for one item, newest first (detail history, Task 9). */
    fun observeMovements(companyId: String, itemId: String): Flow<List<StockMovementEntity>> =
        movementDao.observeByItem(companyId, itemId)

    fun observeMovementPreview(companyId: String, itemId: String) =
        movementDao.observePreview(companyId, itemId)

    /** Direct lookup incl. archived rows; other-company ids read as absent. */
    suspend fun getItem(companyId: String, itemId: String): StockItemEntity? =
        itemDao.getById(itemId)?.takeIf { it.companyId == companyId }

    // ---------- preset / category resolution ----------

    private suspend fun resolvePresetPreTx(
        companyId: String,
        presetKey: String?,
    ): Pair<PresetDefinition?, CompanyCustomPresetEntity?> {
        if (presetKey.isNullOrEmpty()) return null to null
        presetResolver.resolveSystem(presetKey)?.let { return it to null }
        val custom = customPresetDao.getByKey(companyId, presetKey)
        return if (custom != null) {
            presetResolver.toDefinition(custom) to custom
        } else {
            null to null
        }
    }

    private suspend fun resolvePresetInDb(
        db: ShoppiDatabase,
        companyId: String,
        presetKey: String?,
    ): Pair<PresetDefinition?, CompanyCustomPresetEntity?> {
        // Suspend DAO read inside the caller's transaction.
        if (presetKey.isNullOrEmpty()) return null to null
        presetResolver.resolveSystem(presetKey)?.let { return it to null }
        val custom = db.companyCustomPresetDao().getByKey(companyId, presetKey)
        return if (custom != null) {
            presetResolver.toDefinition(custom) to custom
        } else {
            null to null
        }
    }

    private suspend fun resolveCreateCategory(
        db: ShoppiDatabase,
        companyId: String,
        requestedCategoryId: String?,
        preset: PresetDefinition?,
        customPreset: CompanyCustomPresetEntity?,
    ): CategoryEntity {
        val requested = requestedCategoryId?.let { id ->
            db.categoryDao().getById(id)?.takeIf { it.companyId == companyId }
        }
        if (requested != null) return requested
        if (preset != null && customPreset == null) {
            categorySeeder.ensurePresetCategory(db, companyId, preset)?.let { return it }
        }
        if (customPreset != null) {
            categorySeeder.ensurePresetCategory(db, companyId, customPreset)?.let { return it }
        }
        return categorySeeder.ensureUncategorized(db, companyId)
    }

    private suspend fun resolvePresetCategoryForUpdate(
        db: ShoppiDatabase,
        companyId: String,
        preset: PresetDefinition?,
        customPreset: CompanyCustomPresetEntity?,
    ): CategoryEntity? {
        if (preset != null && customPreset == null) {
            categorySeeder.ensurePresetCategory(db, companyId, preset)?.let { return it }
        }
        if (customPreset != null) {
            categorySeeder.ensurePresetCategory(db, companyId, customPreset)?.let { return it }
        }
        return categorySeeder.ensureUncategorized(db, companyId)
    }

    // ---------- helpers ----------

    /**
     * Live-supplier check for item writes (M10 spec D4): the party row
     * must exist untombstoned (PartyDao.getById filters deleted_at),
     * belong to [companyId], and be of type supplier. Inactive
     * suppliers pass (keeping an inactive current supplier is web
     * behaviour, spec section 7.1). Suspend DAO read inside the
     * caller's transaction, following resolvePresetInDb.
     */
    private suspend fun isLiveSupplier(
        db: ShoppiDatabase,
        companyId: String,
        supplierId: String,
    ): Boolean {
        val party = db.partyDao().getById(supplierId) ?: return false
        return party.companyId == companyId && party.partyType == TYPE_SUPPLIER
    }

    private fun generateSku(): String =
        "STK-" + java.lang.Long.toString(clock.nowMillis(), 36).uppercase(Locale.ROOT)

    private fun isPrintableAscii(value: String): Boolean =
        value.all { it.code in 0x20..0x7E }

    private fun quantityFromDouble(value: Double): Quantity {
        if (!value.isFinite() || value < 0) return Quantity(SETTINGS_REORDER_FALLBACK_MILLI)
        return try {
            Quantity(
                BigDecimal.valueOf(value)
                    .setScale(3, RoundingMode.HALF_UP)
                    .movePointRight(3)
                    .longValueExact()
            )
        } catch (e: Exception) {
            Quantity(SETTINGS_REORDER_FALLBACK_MILLI)
        }
    }

    /**
     * Controller T2-review pointer: the non-partial unique indexes throw
     * raw SQLite constraint violations for tombstoned values (and races)
     * that live pre-checks cannot see. Map those to the friendly
     * duplicate failures; anything else is the generic storage failure.
     */
    private fun duplicateFailureOrStorage(error: Throwable): ItemResult.Failure {
        var current: Throwable? = error
        val seen = HashSet<Throwable>()
        while (current != null && seen.add(current)) {
            val message = current.message?.lowercase(Locale.ROOT).orEmpty()
            if (message.contains("barcode")) {
                return ItemResult.Failure(ItemFailure.DUPLICATE_BARCODE, BARCODE_DUPLICATE_MESSAGE)
            }
            if (message.contains("stock_items") && message.contains("sku")) {
                return ItemResult.Failure(ItemFailure.DUPLICATE_SKU, SKU_DUPLICATE_MESSAGE)
            }
            current = current.cause
        }
        return ItemResult.Failure(ItemFailure.STORAGE, STORAGE_MESSAGE)
    }

    // Compare only fields the save can replace. Disabling tracking also writes stock.
    private fun ItemPatch.conflictsWith(now: StockItemEntity): Boolean {
        val old = opened ?: return false
        val editsModel = modelNo != null || modelNoNotApplicable != null || presetSwitch
        val editsStock = currentStock != null || isStockTracked != null
        return old.id != now.id || old.companyId != now.companyId ||
            (name != null && old.name != now.name) ||
            (brand != null && old.brand != now.brand) ||
            (editsModel && (old.modelNo != now.modelNo ||
                old.modelNoNotApplicable != now.modelNoNotApplicable)) ||
            ((categoryId != null || presetSwitch) && old.categoryId != now.categoryId) ||
            ((presetKey != null || attributes != null || editsModel || editsStock) &&
                old.presetKey != now.presetKey) ||
            (attributes != null && old.attributesJson != now.attributesJson) ||
            (hsn is HsnInput.Explicit && old.hsnSac != now.hsnSac) ||
            (gstRatePercent != null && old.gstRateBp != now.gstRateBp) ||
            (unit != null && old.unit != now.unit) ||
            (editsStock && (old.currentStockMilli != now.currentStockMilli ||
                old.isStockTracked != now.isStockTracked)) ||
            (reorderPoint != null && old.reorderPointMilli != now.reorderPointMilli) ||
            (costPrice != null && old.costPricePaise != now.costPricePaise) ||
            (sellingPrice != null && old.sellingPricePaise != now.sellingPricePaise) ||
            (barcode != null && old.barcode != now.barcode) ||
            (sku != null && old.sku != now.sku) ||
            (supplier is SupplierInput.Explicit && old.supplierId != now.supplierId)
    }

    private fun itemPayload(item: StockItemEntity): String = stockItemOutboxPayload(item)

    private fun movementPayload(movement: StockMovementEntity): String =
        stockMovementOutboxPayload(movement)

    private companion object {
        const val ENTITY_TYPE_ITEM = "stock_item"
        const val ENTITY_TYPE_MOVEMENT = "stock_movement"
        const val OP_UPSERT = "UPSERT"
        const val STATUS_ACTIVE = "active"
        const val STATUS_ARCHIVED = "archived"
        val ITEM_STATUSES = setOf(STATUS_ACTIVE, "discontinued", STATUS_ARCHIVED)
        const val STATUS_INVALID_MESSAGE = "Invalid item status"
        const val MOVEMENT_OPENING = "opening"
        const val MOVEMENT_ADJUSTMENT = "adjustment"
        const val REFERENCE_MANUAL = "manual"
        const val OPENING_REFERENCE_NO = "Item created"
        const val ADJUSTMENT_REFERENCE_NO = "Stock edited"
        const val ADJUSTED_REFERENCE_NO = "Stock adjusted"
        const val LEGACY_HSN = "8528"
        const val DEFAULT_UNIT = "Nos"
        const val UNCATEGORIZED_SLUG = "uncategorized"
        const val SETTINGS_REORDER_FALLBACK_MILLI = 10_000L
        const val CREATE_PERMISSION_MESSAGE = "You do not have permission to create items."
        const val EDIT_PERMISSION_MESSAGE = "You do not have permission to edit items."
        const val SKU_REQUIRED_MESSAGE = "SKU is required"
        const val SKU_DUPLICATE_MESSAGE = "SKU already exists"
        const val BARCODE_DUPLICATE_MESSAGE = "This barcode is already used by another item."
        const val BARCODE_CHARSET_MESSAGE = "Barcode must contain only printable ASCII characters."
        const val GST_NEGATIVE_MESSAGE = "GST rate cannot be negative"
        const val COMPANY_NOT_FOUND_MESSAGE = "Company not found."
        const val ITEM_NOT_FOUND_MESSAGE = "Item not found for this company."
        const val STOCK_NOT_TRACKED_MESSAGE = "Stock is not tracked for this item."
        const val TYPE_SUPPLIER = "supplier"
        const val SUPPLIER_UNAVAILABLE_MESSAGE = "Selected supplier is not available."
        const val NOTE_TOO_LONG_MESSAGE = "Note is too long."
        const val NOTE_MAX_LENGTH = 500
        const val STORAGE_MESSAGE = "Could not save item. Please try again."
    }
}

/**
 * CamelCase stock_item outbox payload, moved verbatim from
 * [ItemRepository]'s former private builder so the M11 invoice save
 * reuses the one existing Android shape for this entity (spec section
 * 9 step 9) instead of minting a second snake_case shape.
 */
internal fun stockItemOutboxPayload(item: StockItemEntity, stockSource: String? = null): String = JSONObject().apply {
    if (stockSource != null) put("stockSource", stockSource)
    put("id", item.id)
    put("companyId", item.companyId)
    put("sku", item.sku)
    put("barcode", item.barcode ?: JSONObject.NULL)
    put("barcodeKey", item.barcodeKey ?: JSONObject.NULL)
    put("name", item.name)
    put("brand", item.brand ?: JSONObject.NULL)
    put("modelNo", item.modelNo ?: JSONObject.NULL)
    put("categoryId", item.categoryId)
    put("sourceName", item.sourceName)
    put("hsnSac", item.hsnSac ?: JSONObject.NULL)
    put("gstRateBp", item.gstRateBp)
    put("unit", item.unit)
    put("currentStockMilli", item.currentStockMilli)
    put("reorderPointMilli", item.reorderPointMilli)
    put("costPricePaise", item.costPricePaise)
    put("sellingPricePaise", item.sellingPricePaise)
    put("supplierId", item.supplierId ?: JSONObject.NULL)
    put("status", item.status)
    put("isStockTracked", item.isStockTracked)
    put("attributesJson", item.attributesJson)
    put("presetKey", item.presetKey ?: JSONObject.NULL)
    put("modelNoNotApplicable", item.modelNoNotApplicable)
    put("needsReview", item.needsReview)
    put("tallyGuid", item.tallyGuid ?: JSONObject.NULL)
    put("createdAt", item.createdAt)
    put("updatedAt", item.updatedAt)
    put("rowVersion", item.rowVersion)
    put("deletedAt", item.deletedAt ?: JSONObject.NULL)
}.toString()

/**
 * CamelCase stock_movement outbox payload, moved verbatim from
 * [ItemRepository]'s former private builder; reused by the M11
 * invoice save/delete transactions (spec section 9 step 9).
 */
internal fun stockMovementOutboxPayload(movement: StockMovementEntity): String =
    JSONObject().apply {
        put("id", movement.id)
        put("companyId", movement.companyId)
        put("itemId", movement.itemId ?: JSONObject.NULL)
        put("movementType", movement.movementType)
        put("quantityDeltaMilli", movement.quantityDeltaMilli)
        put("referenceType", movement.referenceType ?: JSONObject.NULL)
        put("referenceId", movement.referenceId ?: JSONObject.NULL)
        put("referenceNo", movement.referenceNo ?: JSONObject.NULL)
        put("notes", movement.notes ?: JSONObject.NULL)
        put("performedBy", movement.performedBy ?: JSONObject.NULL)
        put("createdAt", movement.createdAt)
        put("updatedAt", movement.updatedAt)
        put("rowVersion", movement.rowVersion)
        put("deletedAt", movement.deletedAt ?: JSONObject.NULL)
    }.toString()


