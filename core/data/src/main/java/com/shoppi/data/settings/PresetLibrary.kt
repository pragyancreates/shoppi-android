
package com.shoppi.data.settings

import android.content.Context
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.PresetFieldDef
import com.shoppi.model.preset.PresetFieldType
import com.shoppi.model.preset.PresetValidation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.InputStream

/**
 * One row of the preset spine: the subset of a web preset the M7
 * settings screens need (identity, display label, grouping). The
 * full preset definitions are parsed strictly underneath; settings
 * keeps consuming this spine until the M8 settings rewire.
 */
data class PresetSpineItem(
    val key: String,
    val label: String,
    val group: String,
    val shopType: String,
)

/**
 * One preset group, mirroring PresetGroup in the web
 * src/lib/presets/shop-types.ts (PRESET_GROUPS): key, label, owning
 * shop type, and whether onboarding enables the group by default.
 */
data class PresetGroupSpine(
    val key: String,
    val label: String,
    val shopType: String,
    val defaultEnabled: Boolean,
)

/**
 * The preset library: the committed asset assets/preset-library.json
 * (full definitions extracted from the web PRESETS registry in
 * src/lib/presets/index.ts, in registry order) plus the web group
 * ordering semantics.
 *
 * Parsing uses kotlinx-serialization-json generic elements (no
 * @Serializable types) so parsing is pure Kotlin and JVM-unit-testable,
 * unlike org.json whose android.jar stub throws in local unit tests.
 * The repositories that persist sync payloads keep using org.json per
 * codebase convention; only this asset loader uses the serialization
 * runtime.
 *
 * [parseDefinitions] is strict about the full definition contract:
 * the root must be a JSON array of objects, every entry must carry
 * the required fields with the right JSON types, preset keys must be
 * unique, field keys must be canonical snake_case (per
 * [PresetValidation.normalizePresetFieldKey]) and unique within a
 * preset, field types must be text/number/select/boolean, and
 * defaultGst must be an integer percent in 0..28. Unknown extra
 * fields are ignored for forward compatibility. Violations throw
 * IllegalArgumentException; a corrupt committed asset should fail
 * loud in tests rather than silently shorten the library.
 *
 * [parse] and [load] keep the M7 spine contract for settings: they
 * run the same strict full parse and project each definition down
 * to a [PresetSpineItem], so spine-only JSON is now rejected.
 */
object PresetLibrary {

    const val ASSET_NAME = "preset-library.json"

    /** Web PRESET_GROUPS verbatim (src/lib/presets/shop-types.ts), registry order. */
    val PRESET_GROUPS: List<PresetGroupSpine> = listOf(
        PresetGroupSpine("home_appliances", "Home Appliances", "electronics", defaultEnabled = true),
        PresetGroupSpine("mobile_accessories", "Mobile & Accessories", "electronics", defaultEnabled = true),
        PresetGroupSpine("electrical_hardware", "Electrical & Hardware", "electronics", defaultEnabled = true),
        PresetGroupSpine("general_commercial", "General & Commercial", "electronics", defaultEnabled = false),
        PresetGroupSpine("grocery", "Grocery / Kirana", "grocery", defaultEnabled = true),
        PresetGroupSpine("pharmacy", "Pharmacy", "pharmacy", defaultEnabled = true),
        PresetGroupSpine("stationery", "Stationery", "stationery", defaultEnabled = true),
    )

    fun parseDefinitions(json: String): List<PresetDefinition> {
        val root = try {
            Json.parseToJsonElement(json)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid preset library JSON: " + e.message, e)
        }
        val array = try {
            root.jsonArray
        } catch (e: Exception) {
            throw IllegalArgumentException("Preset library root must be a JSON array", e)
        }
        val seenKeys = mutableSetOf<String>()
        return array.mapIndexed { index, element ->
            val obj = try {
                element.jsonObject
            } catch (e: Exception) {
                throw IllegalArgumentException("Preset library entry " + index + " must be a JSON object", e)
            }
            val definition = parseDefinition(obj, index)
            if (!seenKeys.add(definition.key)) {
                throw IllegalArgumentException(
                    "Preset library entry " + index + " duplicates key '" + definition.key + "'",
                )
            }
            definition
        }
    }

    fun parseDefinitions(input: InputStream): List<PresetDefinition> =
        parseDefinitions(input.readBytes().toString(Charsets.UTF_8))

    fun parse(json: String): List<PresetSpineItem> =
        parseDefinitions(json).map { definition ->
            PresetSpineItem(
                key = definition.key,
                label = definition.label,
                group = definition.group,
                shopType = definition.shopType,
            )
        }

    fun parse(input: InputStream): List<PresetSpineItem> =
        parseDefinitions(input).map { definition ->
            PresetSpineItem(
                key = definition.key,
                label = definition.label,
                group = definition.group,
                shopType = definition.shopType,
            )
        }

    fun load(context: Context): List<PresetSpineItem> =
        context.assets.open(ASSET_NAME).use { parse(it) }

    fun loadDefinitions(context: Context): List<PresetDefinition> =
        context.assets.open(ASSET_NAME).use { parseDefinitions(it) }

    /**
     * Mirrors web orderedGroups (src/hooks/usePresetSettings.ts): the
     * company's shop-type groups first (registry order within each
     * partition), every other group after in registry order. A null
     * shop type, or a shop type with no groups ("mixed"), returns
     * registry order unchanged.
     */
    fun orderedGroups(shopType: String?): List<PresetGroupSpine> {
        if (shopType == null) return PRESET_GROUPS
        return PRESET_GROUPS.filter { it.shopType == shopType } +
            PRESET_GROUPS.filter { it.shopType != shopType }
    }

    /**
     * Item-level equivalent of [orderedGroups]: items whose shopType
     * matches first, then the rest, each partition preserving registry
     * order. Every spine group belongs to exactly one shopType and the
     * registry order already blocks items by group, so partitioning by
     * shopType yields the same block order as ordering groups first.
     * A null shop type returns [items] unchanged.
     */
    fun orderedForShopType(items: List<PresetSpineItem>, shopType: String?): List<PresetSpineItem> {
        if (shopType == null) return items
        return items.filter { it.shopType == shopType } + items.filter { it.shopType != shopType }
    }

    /**
     * Every registry preset key a new shop of this type starts with, in
     * registry order. Mirrors web defaultPresetKeysForShopType
     * (src/lib/presets/index.ts:59-62) over defaultGroupKeysForShopType
     * (src/lib/presets/shop-types.ts:44-48): only groups with
     * defaultEnabled for the shop type seed. Null/unknown/"mixed" shop
     * types have no default groups and return empty.
     */
    fun defaultPresetKeysForShopType(
        shopType: String?,
        definitions: List<PresetDefinition>,
    ): List<String> {
        if (shopType == null) return emptyList()
        val defaultGroupKeys = PRESET_GROUPS
            .filter { it.shopType == shopType && it.defaultEnabled }
            .map { it.key }
            .toSet()
        return definitions.filter { it.group in defaultGroupKeys }.map { it.key }
    }

    private fun parseDefinition(obj: JsonObject, index: Int): PresetDefinition {
        return PresetDefinition(
            key = requiredString(obj, "key", index),
            label = requiredString(obj, "label", index),
            displayNoun = requiredString(obj, "displayNoun", index),
            shopType = requiredString(obj, "shopType", index),
            group = requiredString(obj, "group", index),
            categorySlug = requiredString(obj, "categorySlug", index),
            aliases = requiredStringList(obj, "aliases", index),
            keywords = requiredStringList(obj, "keywords", index),
            fields = parseFields(requiredFieldArray(obj, "fields", index), index),
            hasBrand = requiredBoolean(obj, "hasBrand", index),
            hasModelNo = requiredBoolean(obj, "hasModelNo", index),
            modelNoRequired = requiredBoolean(obj, "modelNoRequired", index),
            defaultHsn = optionalHsn(obj, index),
            defaultGstPercent = requiredGstPercent(obj, index),
            defaultUnit = requiredString(obj, "defaultUnit", index),
            defaultIsStockTracked = requiredBoolean(obj, "defaultIsStockTracked", index),
            keyFields = requiredStringList(obj, "keyFields", index),
        )
    }

    private fun parseFields(
        array: kotlinx.serialization.json.JsonArray,
        index: Int,
    ): List<PresetFieldDef> {
        val seenFieldKeys = mutableSetOf<String>()
        return array.mapIndexed { fieldIndex, element ->
            val obj = try {
                element.jsonObject
            } catch (e: Exception) {
                throw IllegalArgumentException(
                    "Preset library entry " + index + " field " + fieldIndex + " must be a JSON object",
                    e,
                )
            }
            val key = requiredString(obj, "key", index, fieldIndex)
            if (PresetValidation.normalizePresetFieldKey(key) != key) {
                throw IllegalArgumentException(
                    "Preset library entry " + index + " field " + fieldIndex +
                        " has invalid field key '" + key + "'",
                )
            }
            if (!seenFieldKeys.add(key)) {
                throw IllegalArgumentException(
                    "Preset library entry " + index + " duplicates field key '" + key + "'",
                )
            }
            PresetFieldDef(
                key = key,
                label = requiredString(obj, "label", index, fieldIndex),
                type = requiredFieldType(obj, index, fieldIndex),
                unit = optionalString(obj, "unit", index, fieldIndex),
                options = optionalStringList(obj, "options", index, fieldIndex),
                placeholder = optionalString(obj, "placeholder", index, fieldIndex),
            )
        }
    }

    private fun requiredFieldType(obj: JsonObject, index: Int, fieldIndex: Int): PresetFieldType {
        val raw = requiredString(obj, "type", index, fieldIndex)
        return when (raw) {
            "text" -> PresetFieldType.TEXT
            "number" -> PresetFieldType.NUMBER
            "select" -> PresetFieldType.SELECT
            "boolean" -> PresetFieldType.BOOLEAN
            else -> throw IllegalArgumentException(
                "Preset library entry " + index + " field " + fieldIndex +
                    " has unknown type '" + raw + "'",
            )
        }
    }

    private fun requiredString(obj: JsonObject, name: String, index: Int): String =
        requiredString(obj, name, index, null)

    private fun requiredString(
        obj: JsonObject,
        name: String,
        index: Int,
        fieldIndex: Int?,
    ): String {
        val primitive = obj[name] as? JsonPrimitive
        val value: String? = if (primitive?.isString == true) primitive.contentOrNull else null
        if (value == null || value.isBlank()) {
            val where = if (fieldIndex == null) {
                "Preset library entry " + index
            } else {
                "Preset library entry " + index + " field " + fieldIndex
            }
            throw IllegalArgumentException(where + ": '" + name + "' must be a non-blank string")
        }
        return value
    }

    private fun requiredBoolean(obj: JsonObject, name: String, index: Int): Boolean {
        val primitive = obj[name] as? JsonPrimitive
        val value: Boolean? = if (primitive?.isString == false) primitive.booleanOrNull else null
        if (value == null) {
            throw IllegalArgumentException(
                "Preset library entry " + index + ": '" + name + "' must be a boolean",
            )
        }
        return value
    }

    private fun requiredGstPercent(obj: JsonObject, index: Int): Int {
        val primitive = obj["defaultGst"] as? JsonPrimitive
        val raw: String? = if (primitive?.isString == false) primitive.contentOrNull else null
        val value: Int? = raw?.toIntOrNull()
        if (value == null || value < 0 || value > 28) {
            throw IllegalArgumentException(
                "Preset library entry " + index +
                    ": 'defaultGst' must be an integer percent between 0 and 28",
            )
        }
        return value
    }

    private fun optionalHsn(obj: JsonObject, index: Int): String? {
        val element = obj["defaultHsn"] ?: return null
        if (element == JsonNull) return null
        val primitive = element as? JsonPrimitive
        if (primitive?.isString != true) {
            throw IllegalArgumentException(
                "Preset library entry " + index + ": 'defaultHsn' must be a string or null",
            )
        }
        return primitive.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private fun optionalString(
        obj: JsonObject,
        name: String,
        index: Int,
        fieldIndex: Int,
    ): String? {
        val element = obj[name] ?: return null
        if (element == JsonNull) return null
        val primitive = element as? JsonPrimitive
        val value: String? = if (primitive?.isString == true) primitive.contentOrNull else null
        if (value == null || value.isBlank()) {
            throw IllegalArgumentException(
                "Preset library entry " + index + " field " + fieldIndex +
                    ": '" + name + "' must be a non-blank string when present",
            )
        }
        return value
    }

    private fun requiredFieldArray(
        obj: JsonObject,
        name: String,
        index: Int,
    ): kotlinx.serialization.json.JsonArray {
        val element: JsonElement? = obj[name]
        val array = try {
            element?.jsonArray
        } catch (e: Exception) {
            null
        }
        if (array == null) {
            throw IllegalArgumentException(
                "Preset library entry " + index + ": '" + name + "' must be a JSON array",
            )
        }
        return array
    }

    private fun requiredStringList(obj: JsonObject, name: String, index: Int): List<String> {
        val array = requiredFieldArray(obj, name, index)
        return array.mapIndexed { elementIndex, element ->
            val primitive = element as? JsonPrimitive
            val value: String? = if (primitive?.isString == true) primitive.contentOrNull else null
            if (value == null || value.isBlank()) {
                throw IllegalArgumentException(
                    "Preset library entry " + index + ": '" + name + "' element " + elementIndex +
                        " must be a non-blank string",
                )
            }
            value
        }
    }

    private fun optionalStringList(
        obj: JsonObject,
        name: String,
        index: Int,
        fieldIndex: Int,
    ): List<String> {
        val element = obj[name] ?: return emptyList()
        if (element == JsonNull) return emptyList()
        val array = try {
            element.jsonArray
        } catch (e: Exception) {
            throw IllegalArgumentException(
                "Preset library entry " + index + " field " + fieldIndex +
                    ": '" + name + "' must be a JSON array when present",
                e,
            )
        }
        return array.mapIndexed { elementIndex, item ->
            val primitive = item as? JsonPrimitive
            val value: String? = if (primitive?.isString == true) primitive.contentOrNull else null
            if (value == null || value.isBlank()) {
                throw IllegalArgumentException(
                    "Preset library entry " + index + " field " + fieldIndex +
                        ": '" + name + "' element " + elementIndex + " must be a non-blank string",
                )
            }
            value
        }
    }
}
