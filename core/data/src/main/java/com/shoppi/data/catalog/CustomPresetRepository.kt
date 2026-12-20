package com.shoppi.data.catalog

import com.shoppi.data.clock.Clock
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.CompanyCustomPresetDao
import com.shoppi.database.dao.CompanyPresetDao
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.preset.CustomPresetDraftInput
import com.shoppi.model.preset.CustomPresetFieldDraft
import com.shoppi.model.preset.PresetFieldDef
import com.shoppi.model.preset.PresetValidation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import kotlin.random.Random

/**
 * Company custom presets: create/clone/edit/archive/restore over
 * company_custom_presets + company_presets, mirroring web
 * src/lib/company-preset-writes.ts, src/lib/company-presets.ts,
 * src/lib/presets/custom-preset-validation.ts (via the T1
 * [PresetValidation.validateCustomPresetInput] port), and
 * src/hooks/usePresetMutations.ts. Every mutation is ONE Room
 * transaction writing its row(s) + outbox row(s) (Plan 07 recorded
 * deviation 3: web's compensating two-step writes become atomic
 * rollback here).
 *
 * Web pins:
 * - Create inserts the custom row and enables it (source "custom") so
 *   picker and chips see both (company-preset-writes.ts:48);
 *   the enable-failure compensating delete (createCustomPresetRow :48-95) is the rollback
 *   this transaction replaces. Row normalization (trimmed label,
 *   blank HSN to null) is company-preset-writes.ts:14-28.
 * - Key: `custom_<slug>_<6char>` (company-presets.ts:90-106): slug is
 *   the lowercased label with non [a-z0-9] runs collapsed to
 *   underscores, edge underscores stripped, sliced to 40, falling
 *   back to "preset"; the 6-char suffix retries against existing
 *   company keys. [keySuffixProvider] is the injected suffix seam
 *   (production: random [a-z0-9]{6}, web Math.random alphabet).
 * - Validation errors are the web messages verbatim and write
 *   nothing; the category must additionally be a live category of
 *   the company (web editor offers only live categories and the DB
 *   FK rejects anything else, so "Category not found." is a recorded
 *   Android-only friendly message with no web counterpart).
 * - Clone copies fields/HSN/GST/unit/stock-tracked/hasModelNo from
 *   the system preset at create time only, label "Copy of X"
 *   (CustomPresetDialog.tsx:87-106, basePresetKey :144-146), with the
 *   category reset to blank for the user to choose — this repository
 *   therefore requires a non-blank live [categoryId] argument and
 *   fails validation ("Category is required") without one.
 * - Edit applies only present patch fields (company-preset-writes.ts
 *   customPresetPatch :31-46; update :97-112 returns early on an
 *   empty patch), never touches key/company/isActive, and re-validates
 *   the merged result before writing.
 * - Archive = isActive=false + delete the company_presets row
 *   (company-preset-writes.ts archiveCustomPresetRow, compensating
 *   restore of the prior flag replaced by the single transaction);
 *   restore reverses both. Archived customs keep resolving for
 *   existing items through [PresetResolver] (T3 contract).
 * - Duplicate labels are allowed: neither web validation
 *   (custom-preset-validation.ts validateCustomPreset) nor the write
 *   layer imposes label uniqueness; key uniqueness comes from the
 *   suffix retry. Pinned by test.
 *
 * Identity: [customId] parameters accept the entity id, and — because
 * web addresses customs by key (update/archive/restore take the key)
 * — also resolve by key when no id matches. Both lookups are
 * company-scoped and tombstone-excluding.
 *
 * Permissions (web RLS semantics, usePresetMutations.ts:31-34):
 * every mutation here requires MANAGE_PRESETS (admin); failures write
 * nothing. Seed-before-enable (final-review fix wave, tightened in C11):
 * create/clone (clone delegates to create) and restore still seed on a
 * fresh company so a first manual enable cannot suppress defaults, but
 * C11 validates company/category/custom existence FIRST and then calls
 * [CompanyPresetRepository.seedDefaultsInTransaction] INSIDE the same
 * transaction as the custom write. Defaults, their categories, the
 * persisted `presets_seeded:<companyId>` marker (C5 gating) and the
 * custom/enablement rows therefore commit or roll back together: a failed
 * create writes no defaults and does not burn the marker, and a seeding
 * failure fails the mutation without writing the custom/enablement row.
 * Idempotent no-ops (empty/no-change patch, re-archive of an
 * archived+disabled preset, re-restore of an active+enabled preset)
 * succeed with no rowVersion bump and no outbox row, mirroring the
 * T3/T4 repository conventions.
 */
class CustomPresetRepository(
    private val transactionRunner: TransactionRunner,
    private val customPresetDao: CompanyCustomPresetDao,
    @Suppress("unused") private val companyPresetDao: CompanyPresetDao,
    private val companyPresetRepository: CompanyPresetRepository,
    private val presetResolver: PresetResolver,
    private val clock: Clock,
    private val outboxWriter: OutboxWriter,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
    private val keySuffixProvider: () -> String = { randomKeySuffix() },
) {

    suspend fun createCustomPreset(
        companyId: String,
        actorRole: Role,
        input: CustomPresetInput,
    ): CustomPresetResult {
        if (!RolePermissions.allows(actorRole, Permission.MANAGE_PRESETS)) {
            return failure(CatalogFailure.PERMISSION_DENIED, PERMISSION_MESSAGE)
        }
        val errors = PresetValidation.validateCustomPresetInput(input.toDraft())
        if (errors.isNotEmpty()) {
            return CustomPresetResult.Failure(CatalogFailure.VALIDATION, errors.first(), errors)
        }
        return try {
            transactionRunner.inTransaction { db ->
                db.companyDao().getById(companyId)
                    ?: return@inTransaction failure(CatalogFailure.NOT_FOUND, COMPANY_NOT_FOUND_MESSAGE)
                val categoryId = input.categoryId.trim()
                liveCategory(db, companyId, categoryId)
                    ?: return@inTransaction CustomPresetResult.Failure(
                        CatalogFailure.VALIDATION, CATEGORY_NOT_FOUND_MESSAGE,
                        listOf(CATEGORY_NOT_FOUND_MESSAGE),
                    )
                // C11: company/category validation above runs BEFORE any
                // seeding. Seed inside this same transaction (clone delegates
                // here): the defaults, marker and custom write commit or roll
                // back together, so a failed create on a fresh company neither
                // writes defaults nor burns presets_seeded. Marker-gated by
                // seedDefaultsInTransaction (C5). A seed failure fails the
                // create with no custom/enablement row written.
                val seedResult = companyPresetRepository.seedDefaultsInTransaction(db, companyId)
                if (seedResult is CatalogResult.Failure) {
                    return@inTransaction failure(seedResult.reason, seedResult.message)
                }
                val now = clock.nowMillis()
                val key = generateKey(db, companyId, input.label)
                val preset = CompanyCustomPresetEntity(
                    id = idProvider(),
                    companyId = companyId,
                    key = key,
                    label = input.label.trim(),
                    basePresetKey = input.basePresetKey?.trim()?.takeIf { it.isNotEmpty() },
                    fieldsJson = PresetFieldCodec.encode(input.fields),
                    defaultHsn = input.defaultHsn?.trim()?.takeIf { it.isNotEmpty() },
                    defaultGstPercent = input.defaultGstPercent,
                    defaultUnit = input.defaultUnit.trim(),
                    defaultIsStockTracked = input.defaultIsStockTracked,
                    hasModelNo = input.hasModelNo,
                    categoryId = categoryId,
                    isActive = true,
                    createdAt = now,
                    updatedAt = now,
                    rowVersion = 1L,
                    deletedAt = null,
                )
                db.companyCustomPresetDao().insert(preset)
                outboxWriter.record(
                    entityType = ENTITY_TYPE_CUSTOM,
                    entityId = preset.id,
                    opType = OP_UPSERT,
                    payloadJson = customPayload(preset),
                    baseRowVersion = null,
                )
                insertEnabledRow(db, companyId, key, now)
                CustomPresetResult.Success(preset)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure(CatalogFailure.STORAGE, STORAGE_MESSAGE)
        }
    }

    /**
     * Copy-at-create clone of a system preset (see class KDoc).
     * [newLabel] blank/null defaults to "Copy of <system label>";
     * [categoryId] starts blank by design and the caller must supply
     * a live category — blank fails validation like the web editor.
     */
    suspend fun cloneFromSystem(
        companyId: String,
        actorRole: Role,
        systemKey: String,
        newLabel: String? = null,
        categoryId: String = "",
    ): CustomPresetResult {
        if (!RolePermissions.allows(actorRole, Permission.MANAGE_PRESETS)) {
            return failure(CatalogFailure.PERMISSION_DENIED, PERMISSION_MESSAGE)
        }
        val source = presetResolver.resolveSystem(systemKey)
            ?: return failure(CatalogFailure.NOT_FOUND, NOT_FOUND_MESSAGE)
        val label = newLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "Copy of ${source.label}"
        return createCustomPreset(
            companyId = companyId,
            actorRole = actorRole,
            input = CustomPresetInput(
                label = label,
                basePresetKey = source.key,
                fields = source.fields.toList(),
                defaultHsn = source.defaultHsn,
                defaultGstPercent = source.defaultGstPercent,
                defaultUnit = source.defaultUnit,
                defaultIsStockTracked = source.defaultIsStockTracked,
                hasModelNo = source.hasModelNo,
                categoryId = categoryId,
            ),
        )
    }

    suspend fun updateCustomPreset(
        companyId: String,
        actorRole: Role,
        customId: String,
        patch: CustomPresetPatch,
    ): CustomPresetResult {
        if (!RolePermissions.allows(actorRole, Permission.MANAGE_PRESETS)) {
            return failure(CatalogFailure.PERMISSION_DENIED, PERMISSION_MESSAGE)
        }
        return try {
            transactionRunner.inTransaction { db ->
                db.companyDao().getById(companyId)
                    ?: return@inTransaction failure(CatalogFailure.NOT_FOUND, COMPANY_NOT_FOUND_MESSAGE)
                val existing = loadCustom(db, companyId, customId)
                    ?: return@inTransaction failure(CatalogFailure.NOT_FOUND, CUSTOM_NOT_FOUND_MESSAGE)

                val mergedFields = patch.fields ?: PresetFieldCodec.decode(existing.fieldsJson)
                val merged = existing.copy(
                    label = patch.label?.trim() ?: existing.label,
                    basePresetKey = patch.basePresetKey?.let { raw ->
                        raw.trim().takeIf { it.isNotEmpty() }
                    } ?: existing.basePresetKey.takeIf { patch.basePresetKey == null },
                    fieldsJson = if (patch.fields != null) {
                        PresetFieldCodec.encode(mergedFields)
                    } else {
                        existing.fieldsJson
                    },
                    defaultHsn = patch.defaultHsn?.let { raw ->
                        raw.trim().takeIf { it.isNotEmpty() }
                    } ?: existing.defaultHsn.takeIf { patch.defaultHsn == null },
                    defaultGstPercent = patch.defaultGstPercent ?: existing.defaultGstPercent,
                    defaultUnit = patch.defaultUnit?.trim() ?: existing.defaultUnit,
                    defaultIsStockTracked = patch.defaultIsStockTracked
                        ?: existing.defaultIsStockTracked,
                    hasModelNo = patch.hasModelNo ?: existing.hasModelNo,
                    categoryId = patch.categoryId?.trim() ?: existing.categoryId,
                )

                val errors = PresetValidation.validateCustomPresetInput(merged.toDraft(mergedFields))
                if (errors.isNotEmpty()) {
                    return@inTransaction CustomPresetResult.Failure(
                        CatalogFailure.VALIDATION, errors.first(), errors,
                    )
                }
                liveCategory(db, companyId, merged.categoryId)
                    ?: return@inTransaction CustomPresetResult.Failure(
                        CatalogFailure.VALIDATION, CATEGORY_NOT_FOUND_MESSAGE,
                        listOf(CATEGORY_NOT_FOUND_MESSAGE),
                    )

                if (merged == existing) {
                    return@inTransaction CustomPresetResult.Success(existing)
                }
                val updated = merged.copy(
                    updatedAt = clock.nowMillis(),
                    rowVersion = existing.rowVersion + 1,
                )
                db.companyCustomPresetDao().update(updated)
                outboxWriter.record(
                    entityType = ENTITY_TYPE_CUSTOM,
                    entityId = updated.id,
                    opType = OP_UPSERT,
                    payloadJson = customPayload(updated),
                    baseRowVersion = existing.rowVersion,
                )
                CustomPresetResult.Success(updated)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure(CatalogFailure.STORAGE, STORAGE_MESSAGE)
        }
    }

    suspend fun archiveCustomPreset(
        companyId: String,
        actorRole: Role,
        customId: String,
    ): CustomPresetResult {
        if (!RolePermissions.allows(actorRole, Permission.MANAGE_PRESETS)) {
            return failure(CatalogFailure.PERMISSION_DENIED, PERMISSION_MESSAGE)
        }
        return try {
            transactionRunner.inTransaction { db ->
                db.companyDao().getById(companyId)
                    ?: return@inTransaction failure(CatalogFailure.NOT_FOUND, COMPANY_NOT_FOUND_MESSAGE)
                val existing = loadCustom(db, companyId, customId)
                    ?: return@inTransaction failure(CatalogFailure.NOT_FOUND, CUSTOM_NOT_FOUND_MESSAGE)
                val presetDao = db.companyPresetDao()
                val enabledRow = presetDao.getByKey(companyId, existing.key)
                if (!existing.isActive && enabledRow == null) {
                    return@inTransaction CustomPresetResult.Success(existing)
                }
                var result = existing
                if (existing.isActive) {
                    val now = clock.nowMillis()
                    val updated = existing.copy(
                        isActive = false,
                        updatedAt = now,
                        rowVersion = existing.rowVersion + 1,
                    )
                    db.companyCustomPresetDao().update(updated)
                    outboxWriter.record(
                        entityType = ENTITY_TYPE_CUSTOM,
                        entityId = updated.id,
                        opType = OP_UPSERT,
                        payloadJson = customPayload(updated),
                        baseRowVersion = existing.rowVersion,
                    )
                    result = updated
                }
                if (enabledRow != null) {
                    presetDao.delete(companyId, existing.key)
                    outboxWriter.record(
                        entityType = ENTITY_TYPE_PRESET,
                        entityId = existing.key,
                        opType = OP_DELETE,
                        payloadJson = presetPayload(enabledRow),
                        baseRowVersion = null,
                    )
                }
                CustomPresetResult.Success(result)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure(CatalogFailure.STORAGE, STORAGE_MESSAGE)
        }
    }

    suspend fun restoreCustomPreset(
        companyId: String,
        actorRole: Role,
        customId: String,
    ): CustomPresetResult {
        if (!RolePermissions.allows(actorRole, Permission.MANAGE_PRESETS)) {
            return failure(CatalogFailure.PERMISSION_DENIED, PERMISSION_MESSAGE)
        }
        return try {
            transactionRunner.inTransaction { db ->
                db.companyDao().getById(companyId)
                    ?: return@inTransaction failure(CatalogFailure.NOT_FOUND, COMPANY_NOT_FOUND_MESSAGE)
                val existing = loadCustom(db, companyId, customId)
                    ?: return@inTransaction failure(CatalogFailure.NOT_FOUND, CUSTOM_NOT_FOUND_MESSAGE)
                // C11: existence is validated above; seed in this same
                // transaction (marker-gated by seedDefaultsInTransaction) so
                // a missing company/custom never seeds or burns the marker,
                // and a later failure rolls the seed back with the restore.
                val seedResult = companyPresetRepository.seedDefaultsInTransaction(db, companyId)
                if (seedResult is CatalogResult.Failure) {
                    return@inTransaction failure(seedResult.reason, seedResult.message)
                }
                val enabledRow = db.companyPresetDao().getByKey(companyId, existing.key)
                if (existing.isActive && enabledRow != null) {
                    return@inTransaction CustomPresetResult.Success(existing)
                }
                var result = existing
                val now = clock.nowMillis()
                if (!existing.isActive) {
                    val updated = existing.copy(
                        isActive = true,
                        updatedAt = now,
                        rowVersion = existing.rowVersion + 1,
                    )
                    db.companyCustomPresetDao().update(updated)
                    outboxWriter.record(
                        entityType = ENTITY_TYPE_CUSTOM,
                        entityId = updated.id,
                        opType = OP_UPSERT,
                        payloadJson = customPayload(updated),
                        baseRowVersion = existing.rowVersion,
                    )
                    result = updated
                }
                if (enabledRow == null) {
                    insertEnabledRow(db, companyId, existing.key, now)
                }
                CustomPresetResult.Success(result)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure(CatalogFailure.STORAGE, STORAGE_MESSAGE)
        }
    }

    /** Live customs; [includeArchived] false limits to isActive rows. */
    fun observeCustomPresets(companyId: String, includeArchived: Boolean): Flow<List<CompanyCustomPresetEntity>> =
        if (includeArchived) {
            customPresetDao.observeLiveByCompany(companyId)
        } else {
            customPresetDao.observeActiveByCompany(companyId)
        }

    /** One custom by entity id or by key (see class KDoc), archived included. */
    suspend fun getCustom(companyId: String, customId: String): CompanyCustomPresetEntity? =
        customPresetDao.getById(customId)?.takeIf { it.companyId == companyId }
            ?: customPresetDao.getByKey(companyId, customId)

    private suspend fun loadCustom(
        db: ShoppiDatabase,
        companyId: String,
        customId: String,
    ): CompanyCustomPresetEntity? =
        db.companyCustomPresetDao().getById(customId)?.takeIf { it.companyId == companyId }
            ?: db.companyCustomPresetDao().getByKey(companyId, customId)

    private suspend fun liveCategory(
        db: ShoppiDatabase,
        companyId: String,
        categoryId: String,
    ) = db.categoryDao().getById(categoryId)?.takeIf { it.companyId == companyId }

    /** Inserts the enablement row (and its outbox) unless already enabled. */
    private suspend fun insertEnabledRow(
        db: ShoppiDatabase,
        companyId: String,
        key: String,
        now: Long,
    ) {
        val presetDao = db.companyPresetDao()
        if (presetDao.getByKey(companyId, key) != null) return
        val row = CompanyPresetEntity(
            companyId = companyId, presetKey = key, source = SOURCE_CUSTOM, createdAt = now,
        )
        presetDao.insertIgnore(row)
        outboxWriter.record(
            entityType = ENTITY_TYPE_PRESET,
            entityId = key,
            opType = OP_UPSERT,
            payloadJson = presetPayload(row),
            baseRowVersion = null,
        )
    }

    private suspend fun generateKey(db: ShoppiDatabase, companyId: String, label: String): String {
        val slug = slugForLabel(label)
        val customDao = db.companyCustomPresetDao()
        repeat(KEY_ATTEMPTS) {
            val candidate = "${CUSTOM_PREFIX}${slug}_${normalizedSuffix()}"
            if (customDao.getByKey(companyId, candidate) == null) return candidate
        }
        // Web fallback after 10 collisions (company-presets.ts:90-106):
        // clock-derived base-36 suffix; counter keeps retrying locally.
        val clockSuffix = clock.nowMillis().toString(36).takeLast(KEY_SUFFIX_LENGTH)
        var attempt = 0
        while (true) {
            val candidate = "${CUSTOM_PREFIX}${slug}_${clockSuffix}$attempt"
            if (customDao.getByKey(companyId, candidate) == null) return candidate
            attempt++
        }
    }

    /** Key-seam contract is [KEY_SUFFIX_LENGTH] chars of [a-z0-9]; normalize defensively. */
    private fun normalizedSuffix(): String {
        val filtered = keySuffixProvider().lowercase(Locale.ROOT)
            .filter { it in 'a'..'z' || it in '0'..'9' }
            .take(KEY_SUFFIX_LENGTH)
        return filtered.padEnd(KEY_SUFFIX_LENGTH, '0')
    }

    private fun failure(reason: CatalogFailure, message: String) =
        CustomPresetResult.Failure(reason, message, listOf(message))

    private fun CustomPresetInput.toDraft() = draft(
        label = label,
        categoryId = categoryId,
        fields = fields,
        defaultHsn = defaultHsn,
        defaultGstPercent = defaultGstPercent,
        defaultUnit = defaultUnit,
        defaultIsStockTracked = defaultIsStockTracked,
        hasModelNo = hasModelNo,
    )

    private fun CompanyCustomPresetEntity.toDraft(fields: List<PresetFieldDef>) = draft(
        label = label,
        categoryId = categoryId,
        fields = fields,
        defaultHsn = defaultHsn,
        defaultGstPercent = defaultGstPercent,
        defaultUnit = defaultUnit,
        defaultIsStockTracked = defaultIsStockTracked,
        hasModelNo = hasModelNo,
    )

    private fun draft(
        label: String,
        categoryId: String,
        fields: List<PresetFieldDef>,
        defaultHsn: String?,
        defaultGstPercent: Int,
        defaultUnit: String,
        defaultIsStockTracked: Boolean,
        hasModelNo: Boolean,
    ) = CustomPresetDraftInput(
        label = label,
        categoryId = categoryId,
        fields = fields.map { field ->
            CustomPresetFieldDraft(
                key = field.key,
                label = field.label,
                type = field.type,
                unit = field.unit,
                options = field.options,
                placeholder = field.placeholder,
            )
        },
        defaultHsn = defaultHsn,
        defaultGstPercent = defaultGstPercent,
        defaultUnit = defaultUnit,
        defaultIsStockTracked = defaultIsStockTracked,
        hasModelNo = hasModelNo,
    )

    private fun customPayload(preset: CompanyCustomPresetEntity): String = JSONObject().apply {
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

    private fun presetPayload(row: CompanyPresetEntity): String = JSONObject().apply {
        put("companyId", row.companyId)
        put("presetKey", row.presetKey)
        put("source", row.source)
        put("createdAt", row.createdAt)
    }.toString()

    private companion object {
        const val ENTITY_TYPE_CUSTOM = "company_custom_preset"
        const val ENTITY_TYPE_PRESET = "company_preset"
        const val OP_UPSERT = "UPSERT"
        const val OP_DELETE = "DELETE"
        const val SOURCE_CUSTOM = "custom"
        const val CUSTOM_PREFIX = "custom_"
        const val KEY_SUFFIX_LENGTH = 6
        const val KEY_ATTEMPTS = 10
        const val KEY_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
        const val PERMISSION_MESSAGE = "Only an admin can manage presets."
        const val NOT_FOUND_MESSAGE = "Preset not found."
        const val CUSTOM_NOT_FOUND_MESSAGE = "Custom preset not found."
        const val COMPANY_NOT_FOUND_MESSAGE = "Company not found."
        const val CATEGORY_NOT_FOUND_MESSAGE = "Category not found."
        const val STORAGE_MESSAGE = "Could not save preset. Please try again."

        fun randomKeySuffix(): String = buildString(KEY_SUFFIX_LENGTH) {
            repeat(KEY_SUFFIX_LENGTH) {
                append(KEY_ALPHABET[Random.nextInt(KEY_ALPHABET.length)])
            }
        }

        /** Web slug for custom keys (company-presets.ts:90-98). */
        fun slugForLabel(label: String): String =
            label.lowercase(Locale.ROOT).trim()
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .take(40)
                .ifEmpty { "preset" }
    }
}