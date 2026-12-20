package com.shoppi.feature.catalog.form

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.settings.PresetLibrary
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiSearchField
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.gst.ShopType
import com.shoppi.model.preset.PresetDefinition
import java.util.Locale

/** One picker row outcome (web PresetSearchResult, index.ts:186-209). */
data class PresetPickerResult(
    val preset: PresetDefinition,
    val enabled: Boolean,
    val isCustom: Boolean,
)

private fun pickerSearchTerms(preset: PresetDefinition): List<String> =
    listOf(preset.label, preset.displayNoun) + preset.aliases + preset.keywords

private fun pickerTokenizeTerms(terms: List<String>): List<String> =
    terms.joinToString(" ").lowercase(Locale.ROOT)
        .split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

private fun pickerHasWholeToken(preset: PresetDefinition, query: String): Boolean =
    pickerTokenizeTerms(pickerSearchTerms(preset)).contains(query)

/**
 * Full web searchPresetList semantics (src/lib/presets/index.ts:139-209),
 * reconciled into the picker layer per the Task 8 controller ruling:
 * T1's `searchPresets` deliberately excludes group/shop-type labels and
 * carries no ranking, but the web picker search includes group and
 * shop-type labels for queries of four or more characters (index.ts:
 * 139-145,167), matches shorter queries as whole label/alias/keyword
 * tokens only (160-168), ranks enabled first, then exact-label, then
 * whole-token, then combined registry order with customs appended
 * after system presets (186-205). Archived customs are excluded by
 * the caller passing only active customs (PresetPicker.tsx).
 */
fun searchPresetListForPicker(
    query: String,
    systemPresets: List<PresetDefinition>,
    activeCustoms: List<CompanyCustomPresetEntity>,
    enabledKeys: Set<String>,
    groupLabel: (String) -> String? = { key ->
        PresetLibrary.PRESET_GROUPS.firstOrNull { it.key == key }?.label
    },
    shopTypeLabel: (String) -> String? = { key ->
        ShopType.entries.firstOrNull { it.storageValue == key }?.label
    },
): List<PresetPickerResult> {
    val normalizedQuery = query.trim().lowercase(Locale.ROOT)
    data class Indexed(val result: PresetPickerResult, val index: Int)

    val combined: List<Pair<PresetDefinition, Boolean>> =
        systemPresets.map { it to false } +
            activeCustoms.map { PresetResolver.toDefinition(it) to true }

    fun matches(preset: PresetDefinition): Boolean {
        if (normalizedQuery.isEmpty()) return true
        val terms = pickerSearchTerms(preset)
        if (normalizedQuery.length < 4) {
            val tokens = terms.flatMap { term ->
                term.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+"))
            }.filter { it.isNotEmpty() }.toSet()
            val words = normalizedQuery.split(Regex("\\s+")).filter { it.isNotEmpty() }
            return words.all { tokens.contains(it) }
        }
        val context = listOfNotNull(
            preset.group.takeIf { it.isNotBlank() }?.let(groupLabel),
            preset.shopType.takeIf { it.isNotBlank() }?.let(shopTypeLabel),
        )
        return (terms + context).joinToString(" ").lowercase(Locale.ROOT)
            .contains(normalizedQuery)
    }

    return combined
        .mapIndexed { index, (preset, isCustom) ->
            Indexed(
                PresetPickerResult(
                    preset = preset,
                    enabled = enabledKeys.contains(preset.key),
                    isCustom = isCustom,
                ),
                index,
            )
        }
        .filter { matches(it.result.preset) }
        .sortedWith { a, b ->
            if (a.result.enabled != b.result.enabled) {
                return@sortedWith if (a.result.enabled) -1 else 1
            }
            val aExact = a.result.preset.label.lowercase(Locale.ROOT) == normalizedQuery
            val bExact = b.result.preset.label.lowercase(Locale.ROOT) == normalizedQuery
            if (aExact != bExact) return@sortedWith if (aExact) -1 else 1
            val aToken = pickerHasWholeToken(a.result.preset, normalizedQuery)
            val bToken = pickerHasWholeToken(b.result.preset, normalizedQuery)
            if (aToken != bToken) return@sortedWith if (aToken) -1 else 1
            a.index.compareTo(b.index)
        }
        .map { it.result }
}

/** Web PresetPicker secondaryLabel (PresetPicker.tsx:47-61). */
fun presetPickerSecondaryLabel(
    result: PresetPickerResult,
    groupLabel: (String) -> String? = { key ->
        PresetLibrary.PRESET_GROUPS.firstOrNull { it.key == key }?.label
    },
    shopTypeLabel: (String) -> String? = { key ->
        ShopType.entries.firstOrNull { it.storageValue == key }?.label
    },
): String {
    val preset = result.preset
    if (result.isCustom) return "Company preset"
    val from = preset.shopType.takeIf { it.isNotBlank() }?.let(shopTypeLabel)
        ?.let { "From $it" } ?: ""
    if (result.enabled) {
        val group = preset.group.takeIf { it.isNotBlank() }?.let(groupLabel)
        return listOfNotNull(group, from.takeIf { it.isNotEmpty() }).joinToString(" · ")
            .ifEmpty { preset.categorySlug }
    }
    return from
}

/**
 * Preset picker panel (web PresetPicker.tsx): search field, enabled
 * section pinned first, library section second, "Add" badge on
 * not-yet-enabled rows, custom-preset action behind the admin gate
 * (PresetPickerCustomAction). Presentation is native DS rows; copy
 * mirrors web verbatim.
 */
@Composable
fun PresetPicker(
    query: String,
    onQueryChange: (String) -> Unit,
    enabledResults: List<PresetPickerResult>,
    libraryResults: List<PresetPickerResult>,
    onPick: (PresetPickerResult) -> Unit,
    onCreateCustom: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        ShoppiSearchField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = "Search presets… e.g. charger, rice, pen",
            modifier = Modifier.fillMaxWidth().testTag("presetPickerSearch"),
        )
        PresetPickerSection(
            title = "Enabled for your store",
            results = enabledResults,
            onPick = onPick,
            modifier = Modifier.padding(top = ShoppiSpacing.large),
        )
        PresetPickerSection(
            title = "All presets",
            results = libraryResults,
            onPick = onPick,
            modifier = Modifier.padding(top = ShoppiSpacing.large),
        )
        if (enabledResults.isEmpty() && libraryResults.isEmpty()) {
            Text(
                text = "No presets match “${query.trim()}”. Create a custom preset to add this kind of item.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = ShoppiSpacing.large).testTag("presetPickerEmpty"),
            )
        }
        if (onCreateCustom != null) {
            ShoppiOutlinedButton(
                text = "Create custom preset",
                onClick = onCreateCustom,
                leadingIcon = ShoppiIcons.Add,
                modifier = Modifier.fillMaxWidth().padding(top = ShoppiSpacing.large)
                    .testTag("createCustomPresetButton"),
            )
        }
    }
}

@Composable
private fun PresetPickerSection(
    title: String,
    results: List<PresetPickerResult>,
    onPick: (PresetPickerResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (results.isEmpty()) return
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        results.forEach { result ->
            PresetPickerRow(result = result, onPick = { onPick(result) })
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun PresetPickerRow(
    result: PresetPickerResult,
    onPick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = ShoppiSpacing.extraLarge * 2)
            .clickable(onClick = onPick)
            .padding(vertical = ShoppiSpacing.small)
            .testTag("presetRow-" + result.preset.key),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = result.preset.label,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val secondary = presetPickerSecondaryLabel(result)
            if (secondary.isNotEmpty()) {
                Text(
                    text = secondary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (result.isCustom) {
            ShoppiBadge(text = "Custom", tone = ShoppiBadgeTone.Neutral)
        }
        if (!result.enabled) {
            ShoppiBadge(
                text = "Add",
                tone = ShoppiBadgeTone.Neutral,
                modifier = Modifier.padding(start = ShoppiSpacing.small),
            )
        }
    }
}