package com.shoppi.data.catalog

import com.shoppi.data.clock.Clock
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.model.preset.CategoryDefinitions
import com.shoppi.model.preset.PresetDefinition
import org.json.JSONObject
import java.util.UUID

/**
 * Category seeding for preset enablement and item filing, mirroring the
 * web ensureCompanyCategories / findCategoryIdBySlug helpers
 * (src/lib/company-presets.ts:168-195,281-296).
 *
 * Transaction contract (controller ruling for Tasks 4/5): every method
 * takes the caller's [ShoppiDatabase] pair and MUST be called inside the
 * caller's transactionRunner.inTransaction block. Seeding writes its
 * category row and category outbox row in that outer transaction, so an
 * enable + its category (or an item + its category) commit or roll back
 * together — a deliberate local-first strengthening of the web's
 * best-effort separate category write.
 *
 * Adoption semantics: a live category with the requested slug is returned
 * unchanged (manual categories are adopted, never duplicated or renamed).
 * Only when no live slug match exists is a new row created from the web
 * CATEGORY_DEFINITIONS name for that slug; unknown slugs create nothing
 * and return null (custom keys never invent a category).
 */
class CategorySeeder(
    private val clock: Clock,
    private val outboxWriter: OutboxWriter,
) {

    suspend fun ensureCategoryForSlug(
        db: ShoppiDatabase,
        companyId: String,
        slug: String,
    ): CategoryEntity? {
        val trimmedSlug = slug.trim()
        if (trimmedSlug.isEmpty()) return null
        val categoryDao = db.categoryDao()
        categoryDao.getLiveBySlug(companyId, trimmedSlug)?.let { return it }
        val definition = CategoryDefinitions.definitionForSlug(trimmedSlug) ?: return null
        val now = clock.nowMillis()
        val category = CategoryEntity(
            id = UUID.randomUUID().toString(),
            companyId = companyId,
            name = definition.name,
            slug = definition.slug,
            createdAt = now,
            updatedAt = now,
            rowVersion = 1L,
            deletedAt = null,
        )
        categoryDao.insert(category)
        outboxWriter.record(
            entityType = ENTITY_TYPE_CATEGORY,
            entityId = category.id,
            opType = OP_UPSERT,
            payloadJson = categoryPayload(category),
            baseRowVersion = null,
        )
        return category
    }

    /** System preset: seed/adopt by its registry categorySlug. */
    suspend fun ensurePresetCategory(
        db: ShoppiDatabase,
        companyId: String,
        preset: PresetDefinition,
    ): CategoryEntity? {
        if (preset.categorySlug.isBlank()) return null
        return ensureCategoryForSlug(db, companyId, preset.categorySlug)
    }

    /**
     * Custom preset: validate its carried categoryId is a live category
     * of this company. Never creates — the custom editor requires an
     * existing category, so a missing/tombstoned/other-company id
     * resolves to null and the caller falls back / reports it.
     */
    suspend fun ensurePresetCategory(
        db: ShoppiDatabase,
        companyId: String,
        custom: CompanyCustomPresetEntity,
    ): CategoryEntity? = db.categoryDao().getById(custom.categoryId)
        ?.takeIf { it.companyId == companyId }

    suspend fun ensureUncategorized(db: ShoppiDatabase, companyId: String): CategoryEntity {
        ensureCategoryForSlug(db, companyId, CategoryDefinitions.UNCATEGORIZED_SLUG)?.let { return it }
        // Unreachable while the definition exists; create directly rather
        // than fail an item filing - Uncategorized must always exist.
        val now = clock.nowMillis()
        val category = CategoryEntity(
            id = UUID.randomUUID().toString(),
            companyId = companyId,
            name = "Uncategorized",
            slug = CategoryDefinitions.UNCATEGORIZED_SLUG,
            createdAt = now,
            updatedAt = now,
            rowVersion = 1L,
            deletedAt = null,
        )
        db.categoryDao().insert(category)
        outboxWriter.record(
            entityType = ENTITY_TYPE_CATEGORY,
            entityId = category.id,
            opType = OP_UPSERT,
            payloadJson = categoryPayload(category),
            baseRowVersion = null,
        )
        return category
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

    private companion object {
        const val ENTITY_TYPE_CATEGORY = "category"
        const val OP_UPSERT = "UPSERT"
    }
}