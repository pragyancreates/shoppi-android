
package com.shoppi.model.preset

import com.shoppi.model.Quantity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.math.BigDecimal

/**
 * One stored preset attribute value. SELECT values are stored as
 * [Text]; [Number] uses milli-quantity precision (scale at most 3),
 * matching the platform-wide Quantity type.
 */
sealed interface PresetAttributeValue {
    data class Text(val value: String) : PresetAttributeValue
    data class Number(val value: Quantity) : PresetAttributeValue
    data class Bool(val value: Boolean) : PresetAttributeValue
}

/**
 * JSON codec for the preset attributes map persisted on an item.
 *
 * [decode] is strict: malformed JSON, a non-object root, blank keys,
 * null/object/array values, negative numbers, and numbers with more
 * than three decimal places all throw IllegalArgumentException, so
 * corrupt stored data fails loud in tests and validators.
 * [decodeTolerant] is the production load path: it drops invalid
 * entries (and returns an empty map for blank or wholly malformed
 * input) instead of breaking item loading, mirroring the tolerant
 * posture of the existing asset loaders while keeping a strict codec
 * available for write-path validation.
 */
object PresetAttributeCodec {

    fun encode(attributes: Map<String, PresetAttributeValue>): String {
        val parts = mutableListOf<String>()
        for ((key, value) in attributes.toSortedMap()) {
            val keyJson = JsonPrimitive(key).toString()
            val valueJson = when (value) {
                is PresetAttributeValue.Text -> JsonPrimitive(value.value).toString()
                is PresetAttributeValue.Bool -> JsonPrimitive(value.value).toString()
                is PresetAttributeValue.Number -> quantityDecimal(value.value).toPlainString()
            }
            parts.add(keyJson + ":" + valueJson)
        }
        return parts.joinToString(separator = ",", prefix = "{", postfix = "}")
    }

    fun decode(json: String): Map<String, PresetAttributeValue> {
        val root = try {
            Json.parseToJsonElement(json)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid preset attributes JSON: " + e.message, e)
        }
        val obj = root as? JsonObject
            ?: throw IllegalArgumentException("Preset attributes JSON root must be an object")
        val result = LinkedHashMap<String, PresetAttributeValue>()
        for ((key, element) in obj) {
            if (key.isBlank()) {
                throw IllegalArgumentException("Preset attribute key must not be blank")
            }
            result[key] = decodeValue(key, element)
        }
        return result
    }

    /** Tolerant load-path decode: invalid entries are dropped, never thrown. */
    fun decodeTolerant(json: String?): Map<String, PresetAttributeValue> {
        if (json.isNullOrBlank()) return emptyMap()
        val root = try {
            Json.parseToJsonElement(json)
        } catch (e: Exception) {
            return emptyMap()
        }
        val obj = root as? JsonObject ?: return emptyMap()
        val result = LinkedHashMap<String, PresetAttributeValue>()
        for ((key, element) in obj) {
            if (key.isBlank()) continue
            try {
                result[key] = decodeValue(key, element)
            } catch (e: IllegalArgumentException) {
                // Drop the invalid entry; keep loading the rest of the item.
            }
        }
        return result
    }

    private fun quantityDecimal(quantity: Quantity): BigDecimal =
        BigDecimal.valueOf(quantity.milli).movePointLeft(3).stripTrailingZeros()

    private fun decodeValue(key: String, element: kotlinx.serialization.json.JsonElement): PresetAttributeValue {
        val primitive = element as? JsonPrimitive
            ?: throw IllegalArgumentException("Invalid preset attribute value for '" + key + "': expected a scalar")
        if (primitive.isString) {
            return PresetAttributeValue.Text(primitive.contentOrNull ?: "")
        }
        val boolValue = primitive.booleanOrNull
        if (boolValue != null) {
            return PresetAttributeValue.Bool(boolValue)
        }
        val quantity = Quantity.parse(primitive.content)
            ?: throw IllegalArgumentException(
                "Invalid preset attribute number for '" + key + "': " + primitive.content,
            )
        return PresetAttributeValue.Number(quantity)
    }
}
