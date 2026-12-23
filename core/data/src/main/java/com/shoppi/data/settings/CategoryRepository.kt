package com.shoppi.data.settings

import com.shoppi.data.catalog.CategorySeeder
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.dao.CategoryDao
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.preset.slugifyCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import org.json.JSONObject
import java.util.UUID

/**
 * Company category create/rename/delete for one company, mirroring the
 * web CategoryManager (src/components/settings/CategoryManager.tsx) and
 * its mutations (useCreateCategory / useUpdateCategory /
 * useDeleteCategory in src/hooks/useInventoryMutations.ts).
 *
 * Parity rules:
 * - Names are trimmed; a blank name is rejected with the web message
 *   "Name is required" and nothing is written.
 * - A duplicate name in the same company is rejected with the web
 *   message "Category already exists". The comparison is
 *   case-insensitive against live (non-tombstoned) categories only,
 *   exactly like the web validate() over its category list; on rename
 *   the category itself is excluded (web excludeId), so renaming to the
 *   same name in a different case succeeds. The same name in a
 *   different company is allowed.
 * - Slug lifecycle (M8): slug = slugifyCategory(trimmed name) set on
 *   create (web useCreateCategory at useInventoryMutations.ts:316 via
 *   slugifyCategory at :299-307); rename leaves the slug unchanged (web
 *   useUpdateCategory never patches slug). Pre-v3 rows were backfilled
 *   by the 2->3 migration; rows created between v3 and this task with a
 *   null slug stay null on rename, per the set-on-create rule.
 * - Counts are real (M8): observeCategoriesWithCounts counts
 *   non-tombstoned stock_items per category, any status. Web pin:
 *   CategoryManager.tsx:41-42 counts items from useItems();
 *   useCompanyItems.ts:57-66 fetches all company items with no status
 *   filter, so archived rows count there too (the Plan 07 brief's
 *   "non-archived" hypothesis is contradicted by this evidence).
 * - Delete (M8): the Uncategorized fallback (slug "uncategorized") is
 *   protected — deleting it fails with the web message from
 *   useDeleteCategory (useInventoryMutations.ts:366) and writes nothing.
 *   Any other delete runs in one transaction: ensure Uncategorized
 *   (seeding it in the same tx when absent), reassign every
 *   non-tombstoned item in the category to it (web update at
 *   useInventoryMutations.ts:368-372 has no status filter, so archived
 *   items move too; each gets rowVersion+1, updatedAt, and its own
 *   stock_item UPSERT outbox row), then reassign every live custom preset
 *   referencing the category (archived-but-live included) to the same
 *   fallback in that transaction, each with rowVersion+1, updatedAt and its
 *   own company_custom_preset UPSERT outbox row, then tombstone the category
 *   with a category DELETE outbox row. Web clears custom-preset category_id
 *   via `on delete set null` (mig 00038:95, types.ts:92) when it hard-deletes
 *   a category; Android's categoryId is NOT NULL, so the null is mirrored as
 *   a reassign to Uncategorized (C11) — no orphaned live custom points at a
 *   tombstoned category. Category FKs are NO ACTION and categories only
 *   soft-delete (UPDATE, never row DELETE), so the FKs never fire on this
 *   path; reassignment still precedes the tombstone.
 *
 * Recorded deviation retained: web ordering is by sort_order
 * (useCompanyReference orders categories by sort_order ASC). The Android
 * categories entity has no sort_order column, so live lists order by
 * name (case-insensitive) instead.
 *
 * A category that is missing, tombstoned, or owned by another company
 * resolves as NOT_FOUND and writes nothing; a missing company on create
 * is likewise NOT_FOUND.
 */
class CategoryRepository(
    private val transactionRunner: TransactionRunner,
    private val categoryDao: CategoryDao,
    private val outboxWriter: OutboxWriter,
    private val clock: Clock,
    private val softDelete: SoftDelete,
    private val categorySeeder: CategorySeeder,
) {

    fun observeCategories(companyId: String): Flow<List<CategoryEntity>> =
        categoryDao.observeLiveByCompany(companyId)

    fun observeCategoriesWithCounts(companyId: String): Flow<List<CategoryWithCount>> = combine(
        categoryDao.observeLiveByCompany(companyId),
        categoryDao.observeItemCountsByCategory(companyId),
    ) { categories, counts ->
        val countByCategoryId = counts.associate { it.categoryId to it.itemCount }
        categories.map { category ->
            CategoryWithCount(category = category, itemCount = countByCategoryId[category.id] ?: 0)
        }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    suspend fun createCategory(companyId: String, name: String): CategoryResult {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            return CategoryResult.Failure(CategoryFailure.VALIDATION, BLANK_MESSAGE)
        }
        return try {
            transactionRunner.inTransaction { db ->
                db.companyDao().getById(companyId)
                    ?: return@inTransaction CategoryResult.Failure(
                        CategoryFailure.NOT_FOUND,
                        COMPANY_NOT_FOUND_MESSAGE,
                    )
                val categoryDao = db.categoryDao()
                if (hasDuplicate(categoryDao.getLiveByCompany(companyId), trimmed, excludeId = null)) {
                    return@inTransaction CategoryResult.Failure(
                        CategoryFailure.DUPLICATE_NAME,
                        DUPLICATE_MESSAGE,
                    )
                }
                val now = clock.nowMillis()
                val category = CategoryEntity(
                    id = UUID.randomUUID().toString(),
                    companyId = companyId,
                    name = trimmed,
                    slug = slugifyCategory(trimmed, nowMillis = now),
                    createdAt = now,
                    updatedAt = now,
                    rowVersion = 1L,
                    deletedAt = null,
                )
                categoryDao.insert(category)
                outboxWriter.record(
                    entityType = ENTITY_TYPE,
                    entityId = category.id,
                    opType = OP_UPSERT,
                    payloadJson = categoryPayload(category),
                    baseRowVersion = null,
                )
                CategoryResult.Success(category.id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CategoryResult.Failure(CategoryFailure.STORAGE, STORAGE_MESSAGE)
        }
    }

    suspend fun renameCategory(companyId: String, categoryId: String, name: String): CategoryResult {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            return CategoryResult.Failure(CategoryFailure.VALIDATION, BLANK_MESSAGE)
        }
        return try {
            transactionRunner.inTransaction { db ->
                val categoryDao = db.categoryDao()
                val existing = categoryDao.getById(categoryId)
                    ?.takeIf { it.companyId == companyId }
                    ?: return@inTransaction CategoryResult.Failure(
                        CategoryFailure.NOT_FOUND,
                        NOT_FOUND_MESSAGE,
                    )
                if (
                    hasDuplicate(
                        categoryDao.getLiveByCompany(companyId),
                        trimmed,
                        excludeId = existing.id,
                    )
                ) {
                    return@inTransaction CategoryResult.Failure(
                        CategoryFailure.DUPLICATE_NAME,
                        DUPLICATE_MESSAGE,
                    )
                }
                // Slug deliberately untouched: set on create, frozen on
                // rename (web useUpdateCategory never patches slug).
                val updated = existing.copy(
                    name = trimmed,
                    updatedAt = clock.nowMillis(),
                    rowVersion = existing.rowVersion + 1,
                )
                categoryDao.update(updated)
                outboxWriter.record(
                    entityType = ENTITY_TYPE,
                    entityId = updated.id,
                    opType = OP_UPSERT,
                    payloadJson = categoryPayload(updated),
                    baseRowVersion = existing.rowVersion,
                )
                CategoryResult.Success(updated.id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CategoryResult.Failure(CategoryFailure.STORAGE, STORAGE_MESSAGE)
        }
    }

    suspend fun deleteCategory(companyId: String, categoryId: String): CategoryResult {
        return try {
            transactionRunner.inTransaction { db ->
                val categoryDao = db.categoryDao()
                val existing = categoryDao.getById(categoryId)
                    ?.takeIf { it.companyId == companyId }
                    ?: return@inTransaction CategoryResult.Failure(
                        CategoryFailure.NOT_FOUND,
                        NOT_FOUND_MESSAGE,
                    )
                if (existing.slug == UNCATEGORIZED_SLUG) {
                    return@inTransaction CategoryResult.Failure(
                        CategoryFailure.PROTECTED,
                        PROTECTED_MESSAGE,
                    )
                }
                val fallback = categorySeeder.ensureUncategorized(db, companyId)
                val now = clock.nowMillis()
                val stockItemDao = db.stockItemDao()
                val pendingOps = outboxWriter.batch()
                stockItemDao.updateAll(stockItemDao.getLiveByCategory(companyId, existing.id).map { item ->
                    val reassigned = item.copy(
                        categoryId = fallback.id,
                        updatedAt = now,
                        rowVersion = item.rowVersion + 1,
                    )
                    pendingOps.record(
                        entityType = ENTITY_TYPE_STOCK_ITEM,
                        entityId = reassigned.id,
                        opType = OP_UPSERT,
                        payloadJson = stockItemPayload(reassigned),
                        baseRowVersion = item.rowVersion,
                    )
                    reassigned
                })
                // C11: web clears company_custom_presets.category_id on
                // category delete (on delete set null); Android's NOT NULL
                // column mirrors that as a reassign to Uncategorized. Tombstones
                // are excluded, archived-but-live rows included (they keep
                // resolving for existing items). Same transaction + outbox.
                val customPresetDao = db.companyCustomPresetDao()
                customPresetDao.updateAll(customPresetDao.getLiveByCategory(companyId, existing.id).map { preset ->
                    val reassigned = preset.copy(
                        categoryId = fallback.id,
                        updatedAt = now,
                        rowVersion = preset.rowVersion + 1,
                    )
                    pendingOps.record(
                        entityType = ENTITY_TYPE_CUSTOM_PRESET,
                        entityId = reassigned.id,
                        opType = OP_UPSERT,
                        payloadJson = customPresetPayload(reassigned),
                        baseRowVersion = preset.rowVersion,
                    )
                    reassigned
                })
                val tombstone = softDelete.deleteCategory(existing)
                categoryDao.update(tombstone)
                pendingOps.record(
                    entityType = ENTITY_TYPE,
                    entityId = tombstone.id,
                    opType = OP_DELETE,
                    payloadJson = categoryPayload(tombstone),
                    baseRowVersion = existing.rowVersion,
                )
                pendingOps.flush()
                CategoryResult.Success(tombstone.id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CategoryResult.Failure(CategoryFailure.STORAGE, STORAGE_MESSAGE)
        }
    }

    private fun hasDuplicate(
        live: List<CategoryEntity>,
        trimmedName: String,
        excludeId: String?,
    ): Boolean = live.any { category ->
        category.id != excludeId && category.name.equals(trimmedName, ignoreCase = true)
    }

    private fun categoryPayload(category: CategoryEntity): String = JSONObject().apply {
        put("id", category.id)
        put("companyId", category.companyId)
        put("name", category.name)
        put("slug", category.slug ?: JSONObject.NULL)
        put("createdAt", category.createdAt)
        put("updatedAt", category.updatedAt)
        put("rowVersion", category.rowVersion)
        put("deletedAt", category.deletedAt ?: JSONObject.NULL)
    }.toString()

    private fun stockItemPayload(item: StockItemEntity): String = JSONObject().apply {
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

    /** Mirrors CustomPresetRepository.customPayload so sync sees one shape. */
    private fun customPresetPayload(preset: CompanyCustomPresetEntity): String = JSONObject().apply {
        put("id", preset.id)
        put("companyId", preset.companyId)
        put("key", preset.key)
        put("label", preset.label)
        put("basePresetKey", preset.basePresetKey ?: JSONObject.NULL)
        put("fieldsJson", preset.fieldsJson)
        put("defaultHsn", preset.defaultHsn ?: JSONObject.NULL)
        put("defaultGstPercent", preset.defaultGstPercent)
        put("defaultUnit", preset.defaultUnit)
        put("defaultIsStockTracked", preset.defaultIsStockTracked)
        put("hasModelNo", preset.hasModelNo)
        put("categoryId", preset.categoryId)
        put("isActive", preset.isActive)
        put("createdAt", preset.createdAt)
        put("updatedAt", preset.updatedAt)
        put("rowVersion", preset.rowVersion)
        put("deletedAt", preset.deletedAt ?: JSONObject.NULL)
    }.toString()

    private companion object {
        const val ENTITY_TYPE = "category"
        const val ENTITY_TYPE_STOCK_ITEM = "stock_item"
        const val ENTITY_TYPE_CUSTOM_PRESET = "company_custom_preset"
        const val OP_UPSERT = "UPSERT"
        const val OP_DELETE = "DELETE"
        const val UNCATEGORIZED_SLUG = "uncategorized"
        const val BLANK_MESSAGE = "Name is required"
        const val DUPLICATE_MESSAGE = "Category already exists"
        const val PROTECTED_MESSAGE = "The Uncategorized category cannot be deleted."
        const val NOT_FOUND_MESSAGE = "Category not found."
        const val COMPANY_NOT_FOUND_MESSAGE = "Company not found."
        const val STORAGE_MESSAGE = "Could not save category. Please try again."
    }
}
