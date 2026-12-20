package com.shoppi.data.settings

import com.shoppi.data.clock.Clock
import com.shoppi.database.dao.AppSettingDao
import com.shoppi.database.entity.AppSettingEntity
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * Persists the global reorder defaults as one JSON payload under the
 * app_settings key reorder_defaults, following the OnboardingRepository
 * draft-storage pattern (org.json payload, AppSettingEntity.updatedAt
 * from the clock).
 *
 * Defaults are the web FACTORY values (ReorderDefaults.tsx:9;
 * demo-store.ts:54): reorderPoint 10, leadTimeDays 7,
 * safetyMultiplier 1.5, orderQuantity 25. A missing key loads as
 * FACTORY. Malformed stored JSON (unparseable, missing fields, or
 * out-of-bounds/non-finite values) falls back per field to FACTORY and
 * never crashes.
 *
 * Save validation mirrors the web handleSave bounds
 * (ReorderDefaults.tsx:26): reorderPoint >= 0, leadTimeDays >= 1,
 * safetyMultiplier >= 1, orderQuantity >= 1. Non-finite values are also
 * rejected (the web number inputs cannot produce them through its
 * Number(v) || 0 setter, and org.json cannot serialize them). An
 * invalid save returns false and writes nothing.
 */
class ReorderDefaultsRepository(
    private val appSettingDao: AppSettingDao,
    private val clock: Clock,
) {

    suspend fun load(): ReorderDefaults {
        val raw = appSettingDao.getByKey(KEY)?.value ?: return ReorderDefaults.FACTORY
        return try {
            parse(JSONObject(raw))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ReorderDefaults.FACTORY
        }
    }

    suspend fun save(defaults: ReorderDefaults): Boolean {
        if (!isValid(defaults)) return false
        return try {
            appSettingDao.put(
                AppSettingEntity(
                    key = KEY,
                    value = payload(defaults),
                    updatedAt = clock.nowMillis(),
                ),
            )
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    private fun parse(json: JSONObject): ReorderDefaults {
        val factory = ReorderDefaults.FACTORY
        val reorderPoint = json.optFiniteDouble("reorderPoint", factory.reorderPoint)
            .takeIf { it >= 0 } ?: factory.reorderPoint
        val leadTimeDays = json.optInt("leadTimeDays", factory.leadTimeDays)
            .takeIf { it >= 1 } ?: factory.leadTimeDays
        val safetyMultiplier = json.optFiniteDouble("safetyMultiplier", factory.safetyMultiplier)
            .takeIf { it >= 1 } ?: factory.safetyMultiplier
        val orderQuantity = json.optFiniteDouble("orderQuantity", factory.orderQuantity)
            .takeIf { it >= 1 } ?: factory.orderQuantity
        return ReorderDefaults(
            reorderPoint = reorderPoint,
            leadTimeDays = leadTimeDays,
            safetyMultiplier = safetyMultiplier,
            orderQuantity = orderQuantity,
        )
    }

    private fun JSONObject.optFiniteDouble(name: String, fallback: Double): Double {
        if (!has(name) || isNull(name)) return fallback
        val value = optDouble(name, Double.NaN)
        return if (value.isFinite()) value else fallback
    }

    private fun isValid(defaults: ReorderDefaults): Boolean =
        defaults.reorderPoint.isFinite() && defaults.reorderPoint >= 0 &&
            defaults.leadTimeDays >= 1 &&
            defaults.safetyMultiplier.isFinite() && defaults.safetyMultiplier >= 1 &&
            defaults.orderQuantity.isFinite() && defaults.orderQuantity >= 1

    private fun payload(defaults: ReorderDefaults): String = JSONObject().apply {
        put("reorderPoint", defaults.reorderPoint)
        put("leadTimeDays", defaults.leadTimeDays)
        put("safetyMultiplier", defaults.safetyMultiplier)
        put("orderQuantity", defaults.orderQuantity)
    }.toString()

    private companion object {
        const val KEY = "reorder_defaults"
    }
}
