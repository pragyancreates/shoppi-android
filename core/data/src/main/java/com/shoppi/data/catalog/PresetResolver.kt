package com.shoppi.data.catalog

import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.PresetFieldDef
import com.shoppi.model.preset.PresetFieldType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * Codec for [CompanyCustomPresetEntity.fieldsJson]: the PresetFieldDef
 * list of a custom preset as a JSON array of
 * {key,label,type,unit?,options,placeholder?} objects (type lowercase:
 * text/number/select/boolean).
 *
 * [decode] is tolerant, mirroring the web mapFields filter
 * (src/lib/company-preset-mapping.ts:31-40): malformed JSON, a non-array
 * root, entries missing a string key/label, and entries with an unknown
 * type are dropped instead of failing item loading. [encode] is
 * deterministic (field order preserved, null unit/placeholder omitted).
 * Task 5 writes fieldsJson through [encode]; the resolver reads it here,
 * so both sides share this single format.
 */
object PresetFieldCodec {

    fun encode(fields: List<PresetFieldDef>): String {
        val parts = fields.map { field ->
            val entries = mutableListOf<String>()
            entries += "\"key\":" + JsonPrimitive(field.key).toString()
            entries += "\"label\":" + JsonPrimitive(field.label).toString()
            entries += "\"type\":" + JsonPrimitive(fieldTypeName(field.type)).toString()
            field.unit?.let { entries += "\"unit\":" + JsonPrimitive(it).toString() }
            entries += "\"options\":" + field.options.joinToString(
                separator = ",", prefix = "[", postfix = "]",
            ) { JsonPrimitive(it).toString() }
            field.placeholder?.let { entries += "\"placeholder\":" + JsonPrimitive(it).toString() }
            entries.joinToString(separator = ",", prefix = "{", postfix = "}")
        }
        return parts.joinToString(separator = ",", prefix = "[", postfix = "]")
    }

    fun decode(json: String): List<PresetFieldDef> {
        val root = try {
            Json.parseToJsonElement(json)
        } catch (e: Exception) {
            return emptyList()
        }
        val array = try {
            root.jsonArray
        } catch (e: Exception) {
            return emptyList()
        }
        return array.mapNotNull { element ->
            val obj = try {
                element.jsonObject
            } catch (e: Exception) {
                return@mapNotNull null
            }
            val key = stringField(obj, "key")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val label = stringField(obj, "label")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val type = stringField(obj, "type")?.let { fieldTypeOrNull(it) } ?: return@mapNotNull null
            PresetFieldDef(
                key = key,
                label = label,
                type = type,
                unit = stringField(obj, "unit"),
                options = stringListField(obj, "options"),
                placeholder = stringField(obj, "placeholder"),
            )
        }
    }

    private fun fieldTypeName(type: PresetFieldType): String = when (type) {
        PresetFieldType.TEXT -> "text"
        PresetFieldType.NUMBER -> "number"
        PresetFieldType.SELECT -> "select"
        PresetFieldType.BOOLEAN -> "boolean"
    }

    private fun fieldTypeOrNull(raw: String): PresetFieldType? = when (raw) {
        "text" -> PresetFieldType.TEXT
        "number" -> PresetFieldType.NUMBER
        "select" -> PresetFieldType.SELECT
        "boolean" -> PresetFieldType.BOOLEAN
        else -> null
    }

    private fun stringField(obj: JsonObject, name: String): String? {
        val primitive = obj[name] as? JsonPrimitive ?: return null
        return if (primitive.isString) primitive.contentOrNull else null
    }

    private fun stringListField(obj: JsonObject, name: String): List<String> {
        val array = try {
            obj[name]?.jsonArray
        } catch (e: Exception) {
            null
        } ?: return emptyList()
        return array.mapNotNull { element ->
            val primitive = element as? JsonPrimitive ?: return@mapNotNull null
            // Tolerate stray booleans/numbers by keeping their text form only
            // for strings; non-strings are dropped (web mapFields posture).
            if (primitive.isString) primitive.contentOrNull else null
        }
    }
}

/**
 * Resolves a preset key to its definition: system registry first, then
 * company customs (archived included, mirroring web presetFor at
 * src/lib/presets/index.ts:98-104), so items already using an archived
 * custom preset keep resolving. Tombstoned customs (deletedAt != null)
 * never resolve, regardless of caller list provenance (fix round 1).
 *
 * Custom conversion mirrors web asPresetLike for customs
 * (src/lib/presets/index.ts:73-96) and mapCustomPresetRow
 * (src/lib/company-preset-mapping.ts:57-71): displayNoun = label,
 * hasBrand = true, modelNoRequired = false, aliases/keywords/keyFields
 * empty. Two shape adaptations: PresetDefinition requires non-null
 * shopType/group/categorySlug, so customs carry "" there (the web
 * PresetLike leaves them undefined and carries categoryId instead —
 * callers needing a custom's category use CategorySeeder's custom
 * overload on the entity, not this definition); a blank custom HSN maps
 * to null (web ""), and a blank unit falls back to "Nos" (web mapping).
 */
class PresetResolver(
    val systemDefinitions: List<PresetDefinition>,
) {

    fun resolveSystem(key: String): PresetDefinition? = resolveSystem(systemDefinitions, key)

    fun toDefinition(custom: CompanyCustomPresetEntity): PresetDefinition = toDefinitionOf(custom)

    fun presetFor(key: String, customs: List<CompanyCustomPresetEntity>): PresetDefinition? =
        presetFor(systemDefinitions, key, customs)

    companion object {

        fun resolveSystem(definitions: List<PresetDefinition>, key: String): PresetDefinition? =
            definitions.firstOrNull { it.key == key }

        fun toDefinition(custom: CompanyCustomPresetEntity): PresetDefinition = toDefinitionOf(custom)

        fun presetFor(
            definitions: List<PresetDefinition>,
            key: String,
            customs: List<CompanyCustomPresetEntity>,
        ): PresetDefinition? =
            resolveSystem(definitions, key)
                ?: customs.firstOrNull { it.key == key && it.deletedAt == null }
                    ?.let { toDefinitionOf(it) }

        private fun toDefinitionOf(custom: CompanyCustomPresetEntity): PresetDefinition = PresetDefinition(
            key = custom.key,
            label = custom.label,
            displayNoun = custom.label,
            shopType = "",
            group = "",
            categorySlug = "",
            aliases = emptyList(),
            keywords = emptyList(),
            fields = PresetFieldCodec.decode(custom.fieldsJson),
            hasBrand = true,
            hasModelNo = custom.hasModelNo,
            modelNoRequired = false,
            defaultHsn = custom.defaultHsn?.takeIf { it.isNotBlank() },
            defaultGstPercent = custom.defaultGstPercent,
            defaultUnit = custom.defaultUnit.takeIf { it.isNotBlank() } ?: "Nos",
            defaultIsStockTracked = custom.defaultIsStockTracked,
            keyFields = emptyList(),
        )
    }
}