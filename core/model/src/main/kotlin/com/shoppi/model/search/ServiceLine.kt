package com.shoppi.model.search

import java.util.Locale

/** SAC used for taxable services; distinct from the default goods HSN. */
const val SERVICE_SAC = "9987"

/** Default goods HSN restored when a line leaves service mode. */
const val GOODS_HSN_DEFAULT = "8528"

/** Result of parsing a description/model value for service intent. */
data class ServiceParse(val isService: Boolean, val detail: String)

// Portable whitespace class [\\s\\p{Z}\\uFEFF]: no (?U) flag (Android ICU
// regex rejects it, device-verified M10), and on JVM \\s alone is
// ASCII-only, so unicode separators are named explicitly (see
// CustomerSearch WHITESPACE, the shipped pattern).
private val WHITESPACE = Regex("[\\s\\p{Z}\\uFEFF]+")

private val SERVICE_WORDS = setOf(
    "installation",
    "install",
    "repair",
    "delivery",
    "deliver",
    "amc",
    "maintenance",
    "labour",
    "labor",
    "fitting",
    "fit",
    "demo",
    "visit",
    "cleaning",
    "gas",
    "charging",
    "call",
    "charge",
)

private val SEPARATOR_PATTERN = Regex("service\\s*[-:/]\\s*(.*)", RegexOption.IGNORE_CASE)
private val WORD_PATTERN = Regex("service\\s+(.+)", RegexOption.IGNORE_CASE)

/** Trim and collapse whitespace without changing the case of a user-entered detail. */
private fun clean(value: String): String = value.trim().replace(WHITESPACE, " ").trim()

/**
 * Return the service detail when a single field describes a service, else null.
 * Detection is case-insensitive; the returned detail keeps the original casing.
 */
private fun detectService(raw: String): String? {
    val value = clean(raw)

    if (value.lowercase(Locale.ROOT) == "service") return ""

    SEPARATOR_PATTERN.matchEntire(value)?.let { match ->
        return match.groupValues[1].trim()
    }

    WORD_PATTERN.matchEntire(value)?.let { match ->
        val wordDetail = match.groupValues[1]
        val firstWord = wordDetail.split(" ").firstOrNull().orEmpty().lowercase(Locale.ROOT)
        if (firstWord in SERVICE_WORDS) return wordDetail.trim()
    }

    return null
}

/** Prefer the line description; fall back to the model number for legacy rows. */
fun parseServiceValue(description: String, modelNo: String): ServiceParse {
    detectService(description)?.let { detail ->
        return ServiceParse(isService = true, detail = detail)
    }
    detectService(modelNo)?.let { detail ->
        return ServiceParse(isService = true, detail = detail)
    }
    return ServiceParse(isService = false, detail = "")
}

fun isServiceLine(description: String, modelNo: String): Boolean =
    parseServiceValue(description, modelNo).isService

/** Switch a goods/default line onto the service SAC, preserving custom HSN codes. */
fun nextHsnForService(currentHsn: String): String {
    val hsn = currentHsn.trim()
    return if (hsn.isEmpty() || hsn == GOODS_HSN_DEFAULT) SERVICE_SAC else currentHsn
}

/** Return from a service line to the default goods HSN, preserving custom codes. */
fun nextHsnAfterService(currentHsn: String): String {
    val hsn = currentHsn.trim()
    return if (hsn.isEmpty() || hsn == SERVICE_SAC) GOODS_HSN_DEFAULT else currentHsn
}

/**
 * Minimal draft-line shape used by the service transition helpers.
 * Implementations are data classes whose [copyWith] delegates to their
 * generated `copy`, preserving any extra fields (such as a line id).
 */
interface ServiceDraftLine {
    val description: String
    val modelNo: String
    val hsnCode: String
    val serviceNote: String
    val isService: Boolean
    val serialNos: List<String>
    val itemId: String?
    val isStockTracked: Boolean
    val presetKey: String?

    /** Return a copy of this line with every draft field replaced. */
    fun copyWith(
        description: String,
        modelNo: String,
        hsnCode: String,
        serviceNote: String,
        isService: Boolean,
        serialNos: List<String>,
        itemId: String?,
        isStockTracked: Boolean,
        presetKey: String?,
    ): ServiceDraftLine
}

/** The line field currently being edited in the invoice editor. */
enum class ServiceDraftField { DESCRIPTION, MODEL }

/** Copy this line changing only the given fields, keeping the concrete type. */
@Suppress("UNCHECKED_CAST")
private fun <T : ServiceDraftLine> T.copyChanged(
    description: String = this.description,
    modelNo: String = this.modelNo,
    hsnCode: String = this.hsnCode,
    serviceNote: String = this.serviceNote,
    isService: Boolean = this.isService,
    serialNos: List<String> = this.serialNos,
    itemId: String? = this.itemId,
    isStockTracked: Boolean = this.isStockTracked,
    presetKey: String? = this.presetKey,
): T = copyWith(
    description = description,
    modelNo = modelNo,
    hsnCode = hsnCode,
    serviceNote = serviceNote,
    isService = isService,
    serialNos = serialNos,
    itemId = itemId,
    isStockTracked = isStockTracked,
    presetKey = presetKey,
) as T

/**
 * Per-keystroke update: only the edited field changes. Service detection is
 * deliberately deferred to blur so incremental typing cannot rewrite the
 * field mid-phrase (see [commitServiceLine]).
 */
fun <T : ServiceDraftLine> setDraftField(line: T, field: ServiceDraftField, value: String): T =
    if (field == ServiceDraftField.DESCRIPTION) {
        line.copyChanged(description = value)
    } else {
        line.copyChanged(modelNo = value)
    }

/**
 * Commit a blurred description/model value. Service lines are rewritten to
 * the canonical `Service` description with the parsed detail as their note,
 * clearing model, serials, linked item, stock tracking, and preset. Goods
 * lines coming out of service mode only flip the flag and restore the goods
 * HSN, so the caller can re-run name/model auto-link on the edited value.
 */
fun <T : ServiceDraftLine> commitServiceLine(line: T, field: ServiceDraftField): T {
    val parsed = parseServiceValue(
        description = if (field == ServiceDraftField.DESCRIPTION) line.description else "",
        modelNo = if (field == ServiceDraftField.MODEL) line.modelNo else "",
    )

    if (!parsed.isService) {
        return if (line.isService) {
            line.copyChanged(isService = false, hsnCode = nextHsnAfterService(line.hsnCode))
        } else {
            line
        }
    }

    return line.copyChanged(
        description = "Service",
        modelNo = "",
        serialNos = emptyList(),
        itemId = null,
        isStockTracked = false,
        presetKey = null,
        hsnCode = nextHsnForService(line.hsnCode),
        serviceNote = line.serviceNote.trim().ifEmpty { parsed.detail.trim() },
        isService = true,
    )
}
