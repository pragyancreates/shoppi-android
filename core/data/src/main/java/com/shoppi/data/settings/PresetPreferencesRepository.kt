package com.shoppi.data.settings

import com.shoppi.data.clock.Clock
import com.shoppi.database.dao.AppSettingDao
import com.shoppi.database.entity.AppSettingEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray

/**
 * Legacy M7 disabled-preset-keys store (JSON array under the global
 * app_settings key preset_disabled_keys; v1 is single-company per
 * device, so the key is not company-scoped).
 *
 * M8 status: retained ONLY as the legacy-seed reader for
 * CompanyPresetRepository.ensureSeeded, which reads the disabled set
 * once via [loadDisabledKeys] when seeding company_presets rows for
 * the first time. Settings no longer writes this store (toggles write
 * company_presets rows); the key is deliberately not cleared after
 * seeding. [observeDisabledKeys]/[setEnabled] are retained for the
 * legacy store's own tests and rollback, not used by production
 * settings paths after M8 Task 3.
 *
 * Load is tolerant, following ReorderDefaultsRepository: a missing
 * key, corrupt/non-array JSON, or non-string array elements load as
 * the empty set (string elements are kept, in stored order) and never
 * crash. A subsequent [setEnabled] call rewrites the value as a clean
 * JSON array, repairing a corrupt stored value.
 */
class PresetPreferencesRepository(
    private val appSettingDao: AppSettingDao,
    private val clock: Clock,
) {

    suspend fun loadDisabledKeys(): Set<String> =
        parse(appSettingDao.getByKey(KEY)?.value)

    fun observeDisabledKeys(): Flow<Set<String>> =
        appSettingDao.observeByKey(KEY).map { parse(it?.value) }

    suspend fun setEnabled(key: String, enabled: Boolean) {
        if (key.isBlank()) return
        val current = LinkedHashSet(loadDisabledKeys())
        if (enabled) {
            current.remove(key)
        } else {
            current.add(key)
        }
        try {
            appSettingDao.put(
                AppSettingEntity(
                    key = KEY,
                    value = encode(current),
                    updatedAt = clock.nowMillis(),
                ),
            )
        } catch (e: CancellationException) {
            throw e
        }
    }

    private fun parse(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return try {
            val array = JSONArray(raw)
            val keys = LinkedHashSet<String>()
            for (i in 0 until array.length()) {
                val element: Any? = array.opt(i)
                if (element is String && element.isNotBlank()) {
                    keys.add(element)
                }
            }
            keys
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptySet()
        }
    }

    private fun encode(keys: Set<String>): String {
        val array = JSONArray()
        for (key in keys) {
            array.put(key)
        }
        return array.toString()
    }

    private companion object {
        const val KEY = "preset_disabled_keys"
    }
}
