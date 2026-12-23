package com.shoppi.data.catalog

import com.shoppi.data.clock.Clock
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.settings.PresetLibrary
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.CompanyPresetDao
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.preset.PRESET_SEED_MARKER_VALUE
import com.shoppi.model.preset.presetSeedMarkerKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import org.json.JSONObject

/**
 * Result of a preset enablement mutation. [Success.missingCategories]
 * mirrors web PresetEnableResult.missingCategories
 * (src/lib/company-presets.ts:35-37): slugs (system) or the carried
 * categoryId (custom, which has no slug) whose category could not be
 * seeded — the preset is still enabled and its items file under
 * Uncategorized until an admin action seeds the category.
 */
sealed interface CatalogResult {
    data class Success(val missingCategories: List<String> = emptyList()) : CatalogResult

    data class Failure(
        val reason: CatalogFailure,
        val message: String,
    ) : CatalogResult
}

enum class CatalogFailure { PERMISSION_DENIED, NOT_FOUND, VALIDATION, STORAGE }

/**
 * Company preset enablement over the company_presets table (web
 * company-presets.ts + usePresetMutations.ts),
 * mirroring CategoryRepository's one-transaction-plus-outbox patterns.
 *
 * Truth model: rows in company_presets ARE the enabled set. The M7
 * preset_disabled_keys AppSetting is read at most once — only while
 * seeding a company that has no marker — by [ensureSeeded] (via
 * [loadLegacyDisabledKeys]), to subtract legacy disabled keys from the
 * web defaults; it is never cleared or written here, and settings no
 * longer writes it.
 *
 * One-time seeding is recorded by a persisted marker row in
 * app_settings (`presets_seeded:<companyId>` = "1", shared with
 * :core:model's [presetSeedMarkerKey] and migration 9 -> 10). The old
 * row-count check re-seeded defaults after an admin disabled every
 * preset; the marker makes "all disabled" a durable state across
 * dashboard, catalog and settings entry points.
 *
 * Seeding trigger (controller ruling): [ensureSeeded] is called
 * explicitly by entry points — the settings ViewModel init path in this
 * task, the catalog picker/form in Task 8, and [enabledKeys]. The
 * [observeEnabledKeys] flow deliberately does NOT seed by itself; it is
 * a pure read of current rows. All enable entry points ([enableSystemPreset],
 * [enableCustom]) and CustomPresetRepository's create/clone/restore seed
 * via [seedDefaultsInTransaction] INSIDE their own transaction, AFTER
 * validating company and preset/category/custom existence: a manual enable
 * on an unmarked company can never suppress default seeding, while a failed
 * enable/create writes no defaults, marker or outbox row (C11 fix round).
 * A seed failure fails the mutation without writing its enable row.
 * Onboarding finish seeds through [seedDefaultsInTransaction] so a
 * brand-new company gets Uncategorized plus its defaults exactly once.
 *
 * Permissions (web RLS semantics, usePresetMutations.ts:31-34):
 * system-preset enable is allowed for any active role (the actorRole is
 * accepted for symmetry and not gated); preset disable and custom
 * enable/disable require MANAGE_PRESETS (admin). Failures write nothing.
 *
 * Every successful mutation writes its row change plus exactly its
 * outbox row (entityType "company_preset"; entityId is the preset key —
 * the table's composite PK (company_id, preset_key) has no single id, so
 * the payload carries companyId to scope sync). Re-enabling an enabled
 * preset or disabling an absent one is an idempotent success with no
 * company_preset outbox row (category seeding still runs on enable).
 */
class CompanyPresetRepository(
    private val transactionRunner: TransactionRunner,
    private val companyPresetDao: CompanyPresetDao,
    private val presetResolver: PresetResolver,
    private val categorySeeder: CategorySeeder,
    private val loadLegacyDisabledKeys: suspend () -> Set<String>,
    private val clock: Clock,
    private val outboxWriter: OutboxWriter,
) {

    /**
     * Idempotent lazy seed: returns Success immediately when the
     * company carries the persisted `presets_seeded:<companyId>`
     * marker, regardless of how many preset rows are enabled. Otherwise
     * [seedDefaultsInTransaction] inserts the web defaults for the
     * company shop type minus legacy M7 disabled keys, seeding each
     * category best-effort inside the same transaction, then writes the
     * marker in that transaction. A missing company seeds nothing and
     * writes no marker.
     *
     * Failure semantics: seeding is all-or-nothing against the legacy
     * snapshot. If the legacy load fails, seeding aborts BEFORE any
     * write and returns Failure - defaults are never seeded including
     * legacy-disabled keys, because rows would then be truth forever.
     * A transaction failure likewise surfaces as Failure with nothing
     * committed (no marker), so the next entry point retries.
     *
     * The marker check runs inside the transaction BEFORE the legacy
     * load, so an already-seeded company never touches the legacy load
     * and can never surface Failure from it - even when every preset
     * has since been disabled.
     */
    suspend fun ensureSeeded(companyId: String): CatalogResult = try {
        transactionRunner.inTransaction { db ->
            seedDefaultsInTransaction(db, companyId)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CatalogResult.Failure(CatalogFailure.STORAGE, STORAGE_MESSAGE)
    }

    /**
     * Seeding body for callers that already own a Room transaction:
     * onboarding finish (wired in AppGraph) and, since C11, custom preset
     * create/restore. MUST run inside
     * [transactionRunner]'s inTransaction or an equivalent Room
     * transaction: the marker is written in the same transaction as the
     * default rows, their categories and the outbox rows, so a failed
     * seed leaves no marker and a later entry point retries.
     *
     * Mirrors the web finish contract (src/lib/onboarding-finish.ts:
     * 126-166): a brand-new company gets its selected shop type's
     * presets and the Uncategorized category; re-running writes nothing
     * twice. Android persists the "already seeded" decision in
     * app_settings rather than re-deriving it from a preset row count.
     */
    suspend fun seedDefaultsInTransaction(
        db: ShoppiDatabase,
        companyId: String,
    ): CatalogResult {
        val company = db.companyDao().getById(companyId)
            ?: return CatalogResult.Success(emptyList())
        if (db.appSettingDao().getByKey(presetSeedMarkerKey(companyId)) != null) {
            return CatalogResult.Success(emptyList())
        }
        val legacyDisabled = try {
            loadLegacyDisabledKeys()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return CatalogResult.Failure(CatalogFailure.STORAGE, LEGACY_LOAD_MESSAGE)
        }
        val defaults = PresetLibrary.defaultPresetKeysForShopType(
            shopType = company.shopType,
            definitions = presetResolver.systemDefinitions,
        )
        val now = clock.nowMillis()
        val presetDao = db.companyPresetDao()
        for (key in defaults) {
            if (key in legacyDisabled) continue
            val definition = presetResolver.resolveSystem(key) ?: continue
            if (presetDao.getByKey(companyId, key) != null) continue
            val row = CompanyPresetEntity(
                companyId = companyId, presetKey = key, source = SOURCE_SYSTEM, createdAt = now,
            )
            presetDao.insertIgnore(row)
            outboxWriter.record(
                entityType = ENTITY_TYPE,
                entityId = key,
                opType = OP_UPSERT,
                payloadJson = presetPayload(row),
                baseRowVersion = null,
            )
            categorySeeder.ensurePresetCategory(db, companyId, definition)
        }
        db.appSettingDao().put(
            AppSettingEntity(
                key = presetSeedMarkerKey(companyId),
                value = PRESET_SEED_MARKER_VALUE,
                updatedAt = now,
            ),
        )
        return CatalogResult.Success(emptyList())
    }

    /**
     * Seeds (explicit entry point) then returns the enabled keys. A seed
     * failure ([ensureSeeded] Failure) does not throw here: current rows
     * are returned and the next entry retries seeding, since this method
     * invokes [ensureSeeded] on every call.
     */
    suspend fun enabledKeys(companyId: String): Set<String> {
        ensureSeeded(companyId)
        return companyPresetDao.getKeysByCompany(companyId).toSet()
    }

    /** Pure read of current rows; never seeds (see class KDoc). */
    fun observeEnabledKeys(companyId: String): Flow<Set<String>> =
        companyPresetDao.observeKeysByCompany(companyId).map { it.toSet() }.flowOn(Dispatchers.Default)

    suspend fun enableSystemPreset(companyId: String, actorRole: Role, key: String): CatalogResult {
        val definition = presetResolver.resolveSystem(key)
            ?: return CatalogResult.Failure(CatalogFailure.NOT_FOUND, NOT_FOUND_MESSAGE)
        return try {
            transactionRunner.inTransaction { db ->
                db.companyDao().getById(companyId)
                    ?: return@inTransaction CatalogResult.Failure(
                        CatalogFailure.NOT_FOUND, COMPANY_NOT_FOUND_MESSAGE,
                    )
                // Fix round: system-key existence (definition above) and
                // company existence are validated before seeding. Seed in
                // this same transaction: a failed enable writes no defaults,
                // marker or outbox row. A valid still-enable seeds once (C5).
                val seedResult = seedDefaultsInTransaction(db, companyId)
                if (seedResult is CatalogResult.Failure) return@inTransaction seedResult
                val presetDao = db.companyPresetDao()
                val now = clock.nowMillis()
                if (presetDao.getByKey(companyId, key) == null) {
                    val row = CompanyPresetEntity(
                        companyId = companyId, presetKey = key, source = SOURCE_SYSTEM, createdAt = now,
                    )
                    presetDao.insertIgnore(row)
                    outboxWriter.record(
                        entityType = ENTITY_TYPE,
                        entityId = key,
                        opType = OP_UPSERT,
                        payloadJson = presetPayload(row),
                        baseRowVersion = null,
                    )
                }
                val category = categorySeeder.ensurePresetCategory(db, companyId, definition)
                val missing = if (category == null) listOf(definition.categorySlug) else emptyList()
                CatalogResult.Success(missing)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CatalogResult.Failure(CatalogFailure.STORAGE, STORAGE_MESSAGE)
        }
    }

    suspend fun disablePreset(companyId: String, actorRole: Role, key: String): CatalogResult {
        if (!RolePermissions.allows(actorRole, Permission.MANAGE_PRESETS)) {
            return CatalogResult.Failure(CatalogFailure.PERMISSION_DENIED, PERMISSION_MESSAGE)
        }
        return deletePresetRow(companyId, key)
    }

    /**
     * Admin-only custom enable. Deliberately NO isActive check (fix
     * round 1): the web custom-enable branch upserts the enablement row
     * with no isActive gate (usePresetMutations.ts:95-110); archive/
     * restore isActive semantics are owned by the T5 archive/restore
     * transaction, not by enablement here.
     */
    suspend fun enableCustom(companyId: String, actorRole: Role, key: String): CatalogResult {
        if (!RolePermissions.allows(actorRole, Permission.MANAGE_PRESETS)) {
            return CatalogResult.Failure(CatalogFailure.PERMISSION_DENIED, PERMISSION_MESSAGE)
        }
        return try {
            transactionRunner.inTransaction { db ->
                db.companyDao().getById(companyId)
                    ?: return@inTransaction CatalogResult.Failure(
                        CatalogFailure.NOT_FOUND, COMPANY_NOT_FOUND_MESSAGE,
                    )
                val custom = db.companyCustomPresetDao().getByKey(companyId, key)
                    ?: return@inTransaction CatalogResult.Failure(
                        CatalogFailure.NOT_FOUND, NOT_FOUND_MESSAGE,
                    )
                // Fix round: company + custom-key existence validated above.
                // Seed in this same transaction so a missing company/custom
                // cannot seed defaults or burn the marker; a valid enable
                // still seeds exactly once (C5), and a seed failure fails
                // the enable without writing the enablement row.
                val seedResult = seedDefaultsInTransaction(db, companyId)
                if (seedResult is CatalogResult.Failure) return@inTransaction seedResult
                val presetDao = db.companyPresetDao()
                val now = clock.nowMillis()
                if (presetDao.getByKey(companyId, key) == null) {
                    val row = CompanyPresetEntity(
                        companyId = companyId, presetKey = key, source = SOURCE_CUSTOM, createdAt = now,
                    )
                    presetDao.insertIgnore(row)
                    outboxWriter.record(
                        entityType = ENTITY_TYPE,
                        entityId = key,
                        opType = OP_UPSERT,
                        payloadJson = presetPayload(row),
                        baseRowVersion = null,
                    )
                }
                val category = categorySeeder.ensurePresetCategory(db, companyId, custom)
                val missing = if (category == null) listOf(custom.categoryId) else emptyList()
                CatalogResult.Success(missing)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CatalogResult.Failure(CatalogFailure.STORAGE, STORAGE_MESSAGE)
        }
    }

    suspend fun disableCustom(companyId: String, actorRole: Role, key: String): CatalogResult {
        if (!RolePermissions.allows(actorRole, Permission.MANAGE_PRESETS)) {
            return CatalogResult.Failure(CatalogFailure.PERMISSION_DENIED, PERMISSION_MESSAGE)
        }
        return deletePresetRow(companyId, key)
    }

    private suspend fun deletePresetRow(companyId: String, key: String): CatalogResult = try {
        transactionRunner.inTransaction { db ->
            db.companyDao().getById(companyId)
                ?: return@inTransaction CatalogResult.Failure(
                    CatalogFailure.NOT_FOUND, COMPANY_NOT_FOUND_MESSAGE,
                )
            val presetDao = db.companyPresetDao()
            val existing = presetDao.getByKey(companyId, key)
            if (existing != null) {
                presetDao.delete(companyId, key)
                outboxWriter.record(
                    entityType = ENTITY_TYPE,
                    entityId = key,
                    opType = OP_DELETE,
                    payloadJson = presetPayload(existing),
                    baseRowVersion = null,
                )
            }
            CatalogResult.Success(emptyList())
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CatalogResult.Failure(CatalogFailure.STORAGE, STORAGE_MESSAGE)
    }

    private fun presetPayload(row: CompanyPresetEntity): String = JSONObject().apply {
        put("companyId", row.companyId)
        put("presetKey", row.presetKey)
        put("source", row.source)
        put("createdAt", row.createdAt)
    }.toString()

    private companion object {
        const val ENTITY_TYPE = "company_preset"
        const val OP_UPSERT = "UPSERT"
        const val OP_DELETE = "DELETE"
        const val SOURCE_SYSTEM = "system"
        const val SOURCE_CUSTOM = "custom"
        const val PERMISSION_MESSAGE = "Only an admin can manage presets."
        const val NOT_FOUND_MESSAGE = "Preset not found."
        const val COMPANY_NOT_FOUND_MESSAGE = "Company not found."
        const val LEGACY_LOAD_MESSAGE = "Could not load preset preferences."
        const val STORAGE_MESSAGE = "Could not save preset. Please try again."
    }
}
