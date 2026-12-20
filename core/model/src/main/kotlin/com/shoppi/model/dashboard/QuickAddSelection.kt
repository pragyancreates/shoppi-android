package com.shoppi.model.dashboard

/**
 * One enabled preset offered in the dashboard quick-add row.
 * [isCustom] marks company-authored presets (web Custom badge in
 * PresetQuickAdd.tsx); labels are resolved by the caller (web
 * `presetLabelFor`, src/lib/presets/index.ts).
 */
data class QuickAddPresetOption(
    val key: String,
    val isCustom: Boolean,
)

/**
 * The enabled presets the dashboard quick-add row should show.
 * Pure port of web `selectQuickAddPresets`
 * (src/lib/preset-quick-add.ts:52-80) with Android's dashboard
 * limit (PresetQuickAdd.tsx:26-29, limit 4):
 *
 * 1. item count descending (a preset with zero items is still a
 *    valid quick-add and simply sorts last),
 * 2. registry order for system presets ([registryOrder] is the
 *    system registry key order),
 * 3. company/input order for custom or unknown keys (registry
 *    keys win ties; [customKeys] membership only drives
 *    [QuickAddPresetOption.isCustom]).
 *
 * Input order is [enabledKeys] iteration order (the DAO emits
 * preset_key ASC; web emits its enabled-set order). Fewer than
 * [limit] enabled presets returns all of them, without padding;
 * a non-positive limit returns empty (web `Math.max(0, limit)`).
 * Blank keys are skipped (web guard).
 */
fun selectQuickAddPresets(
    enabledKeys: Set<String>,
    itemCountsByKey: Map<String, Int>,
    registryOrder: List<String>,
    customKeys: Set<String>,
    limit: Int = 4,
): List<QuickAddPresetOption> {
    val keys = mutableListOf<String>()
    val seen = mutableSetOf<String>()
    for (key in enabledKeys) {
        if (key.isBlank() || !seen.add(key)) continue
        keys.add(key)
    }
    val inputOrder = keys.withIndex().associate { (index, key) -> key to index }
    val registryIndex = registryOrder.withIndex().associate { (index, key) -> key to index }

    val sorted = keys.sortedWith { a, b ->
        val countDifference = (itemCountsByKey[b] ?: 0) - (itemCountsByKey[a] ?: 0)
        if (countDifference != 0) {
            countDifference
        } else {
            val aRegistry = registryIndex[a]
            val bRegistry = registryIndex[b]
            when {
                aRegistry != null && bRegistry != null -> aRegistry - bRegistry
                aRegistry != null -> -1
                bRegistry != null -> 1
                else -> (inputOrder[a] ?: 0) - (inputOrder[b] ?: 0)
            }
        }
    }
    return sorted.take(limit.coerceAtLeast(0)).map { key ->
        QuickAddPresetOption(key = key, isCustom = key in customKeys)
    }
}
