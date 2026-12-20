package com.shoppi.model.dashboard

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Port of web `selectQuickAddPresets` (src/lib/preset-quick-add.ts:52-80)
 * with the Android dashboard limit of 4 (PresetQuickAdd.tsx:26-29):
 * enabled keys deduped (Set input), item-count descending, registry
 * order for system presets, custom/unknown keys after in input
 * order, zero-count presets eligible and sorted last, then sliced.
 */
class QuickAddSelectionTest {

    private fun keys(options: List<QuickAddPresetOption>): List<String> = options.map { it.key }

    @Test fun countsSortDescending() {
        val result = selectQuickAddPresets(
            enabledKeys = linkedSetOf("a", "b", "c"),
            itemCountsByKey = mapOf("a" to 1, "b" to 5, "c" to 3),
            registryOrder = listOf("a", "b", "c"),
            customKeys = emptySet(),
        )
        assertThat(keys(result)).containsExactly("b", "c", "a").inOrder()
    }

    @Test fun registryOrderBreaksCountTiesForSystemPresets() {
        val result = selectQuickAddPresets(
            enabledKeys = linkedSetOf("a", "b", "c"),
            itemCountsByKey = emptyMap(),
            registryOrder = listOf("c", "a", "b"),
            customKeys = emptySet(),
        )
        assertThat(keys(result)).containsExactly("c", "a", "b").inOrder()
    }

    @Test fun systemPresetsComeBeforeCustomsAtEqualCount() {
        val result = selectQuickAddPresets(
            enabledKeys = linkedSetOf("custom_x", "sys_b", "sys_a"),
            itemCountsByKey = mapOf("custom_x" to 2, "sys_b" to 2, "sys_a" to 2),
            registryOrder = listOf("sys_a", "sys_b"),
            customKeys = setOf("custom_x"),
        )
        assertThat(keys(result)).containsExactly("sys_a", "sys_b", "custom_x").inOrder()
        assertThat(result.map { it.isCustom }).containsExactly(false, false, true).inOrder()
    }

    @Test fun customsKeepInputOrderAfterSystemPresets() {
        val result = selectQuickAddPresets(
            enabledKeys = linkedSetOf("custom_z", "sys_a", "custom_y"),
            itemCountsByKey = emptyMap(),
            registryOrder = listOf("sys_a"),
            customKeys = setOf("custom_z", "custom_y"),
        )
        assertThat(keys(result)).containsExactly("sys_a", "custom_z", "custom_y").inOrder()
    }

    @Test fun unknownKeysSortAfterRegistryKeysInInputOrder() {
        val result = selectQuickAddPresets(
            enabledKeys = linkedSetOf("mystery_b", "sys_a", "mystery_a"),
            itemCountsByKey = emptyMap(),
            registryOrder = listOf("sys_a"),
            customKeys = emptySet(),
        )
        assertThat(keys(result)).containsExactly("sys_a", "mystery_b", "mystery_a").inOrder()
        assertThat(result.all { !it.isCustom }).isTrue()
    }

    @Test fun countBeatsRegistryOrder() {
        val result = selectQuickAddPresets(
            enabledKeys = linkedSetOf("a", "b"),
            itemCountsByKey = mapOf("a" to 0, "b" to 9),
            registryOrder = listOf("a", "b"),
            customKeys = emptySet(),
        )
        assertThat(keys(result)).containsExactly("b", "a").inOrder()
    }

    @Test fun zeroCountPresetsStayEligibleAndSortLast() {
        val result = selectQuickAddPresets(
            enabledKeys = linkedSetOf("zero", "rich"),
            itemCountsByKey = mapOf("rich" to 2),
            registryOrder = listOf("zero", "rich"),
            customKeys = emptySet(),
        )
        assertThat(keys(result)).containsExactly("rich", "zero").inOrder()
    }

    @Test fun missingCountIsTreatedAsZero() {
        val result = selectQuickAddPresets(
            enabledKeys = linkedSetOf("known", "unknown_count"),
            itemCountsByKey = mapOf("known" to 1),
            registryOrder = listOf("unknown_count", "known"),
            customKeys = emptySet(),
        )
        assertThat(keys(result)).containsExactly("known", "unknown_count").inOrder()
    }

    @Test fun defaultLimitSlicesToFour() {
        val enabled = (1..6).map { "p$it" }.toCollection(LinkedHashSet())
        val result = selectQuickAddPresets(
            enabledKeys = enabled,
            itemCountsByKey = (1..6).associate { "p$it" to it },
            registryOrder = (1..6).map { "p$it" },
            customKeys = emptySet(),
        )
        assertThat(keys(result)).containsExactly("p6", "p5", "p4", "p3").inOrder()
    }

    @Test fun explicitLimitAndNonPositiveLimits() {
        val enabled = linkedSetOf("a", "b", "c")
        val counts = mapOf("a" to 3, "b" to 2, "c" to 1)
        val registry = listOf("a", "b", "c")
        assertThat(keys(selectQuickAddPresets(enabled, counts, registry, emptySet(), limit = 2)))
            .containsExactly("a", "b").inOrder()
        assertThat(selectQuickAddPresets(enabled, counts, registry, emptySet(), limit = 0)).isEmpty()
        assertThat(selectQuickAddPresets(enabled, counts, registry, emptySet(), limit = -3)).isEmpty()
        assertThat(keys(selectQuickAddPresets(enabled, counts, registry, emptySet(), limit = 10)))
            .containsExactly("a", "b", "c").inOrder()
    }

    @Test fun fewerThanLimitReturnsAllWithoutPadding() {
        val result = selectQuickAddPresets(
            enabledKeys = linkedSetOf("only"),
            itemCountsByKey = emptyMap(),
            registryOrder = listOf("only"),
            customKeys = emptySet(),
        )
        assertThat(keys(result)).containsExactly("only").inOrder()
    }

    @Test fun emptyEnabledReturnsEmpty() {
        assertThat(
            selectQuickAddPresets(emptySet(), mapOf("a" to 5), listOf("a"), setOf("a")),
        ).isEmpty()
    }

    @Test fun customFlagFollowsCustomKeysMembership() {
        val result = selectQuickAddPresets(
            enabledKeys = linkedSetOf("sys_a", "custom_a"),
            itemCountsByKey = emptyMap(),
            registryOrder = listOf("sys_a"),
            customKeys = setOf("custom_a"),
        )
        assertThat(result).containsExactly(
            QuickAddPresetOption(key = "sys_a", isCustom = false),
            QuickAddPresetOption(key = "custom_a", isCustom = true),
        ).inOrder()
    }
}
