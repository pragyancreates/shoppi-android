package com.shoppi.model.catalog

import com.shoppi.model.preset.PresetAttributeValue
import com.shoppi.model.preset.PresetDefinition
import java.math.BigDecimal
import java.util.Locale
import java.util.regex.Pattern

/**
 * Pure catalog search logic: a line-port of web
 * src/lib/catalog-search.ts (parseCatalogQuery) and
 * src/lib/catalog-match.ts (catalogMatchScore), read-only in
 * <local-path> v-1.01. No Android or Room
 * types here, so scoring is JVM-testable over [CatalogItemRef]
 * projections. JSON attribute values arrive already decoded to
 * [PresetAttributeValue] by the caller's tolerant codec.
 */

/** Raw search-box input (brief shape; [parseCatalogQuery] takes the string). */
data class CatalogQueryInput(val raw: String)

/**
 * Live-category projection for phrase matching. [aliases] comes from
 * the taxonomy definitions for the category slug (Android categories
 * store no aliases column; see CategoryDefinitions), mapped by the
 * repository. Mirrors web Category name/slug/aliases
 * (catalog-search.ts:47-55).
 */
data class CategoryRef(
    val id: String,
    val name: String,
    val slug: String?,
    val aliases: List<String> = emptyList(),
)

/**
 * Structured result of parsing a search string. [labels] are the
 * web "Matching:" chips in parse order (category name, brand,
 * "<n> inch", "<n> ton", "<n> star"; catalog-search.ts labels).
 * [tonnage] is a Double per the brief/web number shape (the one
 * deliberate exception to the no-floating-point rule: it is a query
 * pattern parsed from text, compared for equality only).
 */
data class ParsedCatalogQuery(
    val categoryId: String?,
    val brand: String?,
    val sizeInches: Int?,
    val tonnage: Double?,
    val starRating: Int?,
    val tokens: List<String>,
    val labels: List<String> = emptyList(),
)

/**
 * Minimal item projection for scoring. Superset of the brief's
 * (name, brand, modelNo, sku, barcode, attributes): [categoryId],
 * [categoryName] and [presetKey] are required by web scoring
 * (category gate, haystack category name, preset haystack), so a
 * repository that cannot supply them cannot reproduce web results.
 * [barcode] is carried for projection completeness; the web haystack
 * deliberately excludes it (catalog-match.ts itemHaystack), and this
 * port keeps that exclusion.
 */
data class CatalogItemRef(
    val name: String,
    val brand: String?,
    val modelNo: String?,
    val sku: String,
    val barcode: String?,
    val categoryId: String,
    val categoryName: String? = null,
    val attributes: Map<String, PresetAttributeValue> = emptyMap(),
    val presetKey: String? = null,
)

private val STOP_WORDS = setOf(
    "a", "an", "and", "the", "for", "with", "of", "in", "inch", "inches",
    "ton", "tons", "star", "stars",
)

// Web escapeRegExp (catalog-search.ts:23-25) escapes regex metachars;
// Pattern.quote gives the same literal meaning via \Q...\E.
private fun escapeRegExp(value: String): String = Pattern.quote(value)

private fun phraseRegex(phrase: String): Regex = Regex(
    "(^|[^a-z0-9])" + escapeRegExp(phrase.lowercase(Locale.ROOT)) + "([^a-z0-9]|$)",
    RegexOption.IGNORE_CASE,
)

private fun removePhraseOnce(working: String, phrase: String): String {
    val match = phraseRegex(phrase).find(working) ?: return working
    val replacement = match.groupValues[1] + " " + match.groupValues[2]
    return working.replaceRange(match.range, replacement)
}

private fun removeValueOnce(working: String, value: String): String {
    val index = working.indexOf(value)
    if (index < 0) return working
    return working.replaceRange(index, index + value.length, " ")
}

/**
 * Parse a natural catalog query such as "LG 43 inch TV" into
 * structured filters, porting web catalog-search.ts:39-114 exactly:
 * longest category name/slug/alias phrase first, then longest known
 * brand phrase, then "<dd> inch"/quote, tonnage, star; remaining
 * tokens minus [STOP_WORDS]. First match wins per facet, and a match
 * is removed from the working string before the next facet runs.
 */
fun parseCatalogQuery(
    raw: String,
    categories: List<CategoryRef>,
    brands: List<String>,
): ParsedCatalogQuery {
    if (raw.trim().isEmpty()) return ParsedCatalogQuery(null, null, null, null, null, emptyList())

    var categoryId: String? = null
    var brand: String? = null
    var sizeInches: Int? = null
    var tonnage: Double? = null
    var starRating: Int? = null
    val labels = mutableListOf<String>()

    var working = " " + raw.lowercase(Locale.ROOT).replace("\u201c", "\"").replace("\u201d", "\"").trim() + " "

    // 1. Category aliases (longest phrase first so "washing machine"
    // wins over "machine").
    val aliases: List<Pair<String, CategoryRef>> = categories
        .flatMap { category ->
            val names = listOfNotNull(
                category.name,
                category.slug?.replace("-", " "),
            ) + category.aliases
            names.map { alias -> alias.lowercase(Locale.ROOT).trim() to category }
        }
        .filter { (alias, _) -> alias.length >= 2 }
        .sortedByDescending { (alias, _) -> alias.length }

    for ((alias, category) in aliases) {
        if (categoryId != null) break
        if (phraseRegex(alias).containsMatchIn(working)) {
            categoryId = category.id
            labels.add(category.name)
            working = removePhraseOnce(working, alias)
        }
    }

    // 2. Brands present in the catalog (longest first, so "blue star"
    // beats "star"). Web dedupes trimmed non-blank brands before the
    // length sort (stable for equal lengths).
    val knownBrands = brands
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .sortedByDescending { it.length }

    for (candidate in knownBrands) {
        if (brand != null) break
        if (phraseRegex(candidate).containsMatchIn(working)) {
            brand = candidate
            labels.add(candidate)
            working = removePhraseOnce(working, candidate)
        }
    }

    // 3. Size in inches: 43 inch, 43", 43 in.
    val sizeMatch = Regex("\\b(\\d{2})\\s*(?:inch(?:es)?|\"|in\\b)", RegexOption.IGNORE_CASE).find(working)
    if (sizeMatch != null) {
        sizeInches = sizeMatch.groupValues[1].toInt()
        labels.add(sizeMatch.groupValues[1] + " inch")
        working = removeValueOnce(working, sizeMatch.value)
    }

    val tonnageMatch = Regex("\\b(\\d+(?:\\.\\d+)?)\\s*ton\\b", RegexOption.IGNORE_CASE).find(working)
    if (tonnageMatch != null) {
        tonnage = tonnageMatch.groupValues[1].toDouble()
        labels.add(tonnageMatch.groupValues[1] + " ton")
        working = removeValueOnce(working, tonnageMatch.value)
    }

    val starMatch = Regex("\\b(\\d)\\s*star\\b", RegexOption.IGNORE_CASE).find(working)
    if (starMatch != null) {
        starRating = starMatch.groupValues[1].toInt()
        labels.add(starMatch.groupValues[1] + " star")
        working = removeValueOnce(working, starMatch.value)
    }

    val tokens = working
        .replace(Regex("[\"'()\\[\\],]"), " ")
        .split(Regex("\\s+"))
        .map { it.trim() }
        .filter { it.isNotEmpty() && it !in STOP_WORDS }

    return ParsedCatalogQuery(categoryId, brand, sizeInches, tonnage, starRating, tokens, labels)
}

/** Convenience overload for [CatalogQueryInput] callers. */
fun parseCatalogQuery(
    input: CatalogQueryInput,
    categories: List<CategoryRef>,
    brands: List<String>,
): ParsedCatalogQuery = parseCatalogQuery(input.raw, categories, brands)

/** Unit words for structured attribute keys (catalog-match.ts ATTRIBUTE_UNITS). */
private val ATTRIBUTE_UNITS: Map<String, List<String>> = mapOf(
    "size_in_inches" to listOf("inch", "inches", "in"),
    "size_inches" to listOf("inch", "inches", "in"),
    "capacity_ton" to listOf("ton", "tons"),
    "tonnage" to listOf("ton", "tons"),
    "capacity_litres" to listOf("litre", "litres", "liter", "liters", "ltr"),
    "capacity_l" to listOf("litre", "litres", "liter", "liters", "ltr"),
    "capacity_ml" to listOf("ml", "millilitre", "milliliter"),
    "capacity_kg" to listOf("kg", "kgs", "kilogram", "kilograms"),
    "weight_kg" to listOf("kg", "kgs", "kilogram", "kilograms"),
    "weight" to listOf("kg", "kgs", "kilogram", "kilograms", "g", "gm", "gram", "grams"),
    "wattage" to listOf("watt", "watts", "w"),
    "watts" to listOf("watt", "watts", "w"),
    "star_rating" to listOf("star", "stars"),
)

private fun quantityDecimal(milli: Long): BigDecimal =
    BigDecimal.valueOf(milli).movePointLeft(3).stripTrailingZeros()

private fun attributeText(value: PresetAttributeValue): String? = when (value) {
    is PresetAttributeValue.Text -> value.value.trim().lowercase(Locale.ROOT)
    is PresetAttributeValue.Number -> quantityDecimal(value.value.milli).toPlainString()
    is PresetAttributeValue.Bool -> null
}

/** The first structured attribute that holds a finite number. */
private fun attributeNumber(
    attributes: Map<String, PresetAttributeValue>,
    keys: List<String>,
): Double? {
    for (key in keys) {
        val raw = attributes[key] ?: continue
        val value = when (raw) {
            is PresetAttributeValue.Number -> quantityDecimal(raw.value.milli).toDouble()
            is PresetAttributeValue.Text -> raw.value.trim().toDoubleOrNull()
            is PresetAttributeValue.Bool -> continue
        }
        if (value != null && value.isFinite()) return value
    }
    return null
}

/** Web JS number interpolation for regexes: 2.0 renders "2", 1.5 renders "1.5". */
private fun jsNumber(value: Double): String =
    BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

private fun itemMatchesSize(item: CatalogItemRef, size: Int): Boolean {
    if (attributeNumber(item.attributes, listOf("size_in_inches", "size_inches")) == size.toDouble()) return true
    val haystack = item.name + " " + (item.modelNo ?: "")
    return Regex("\\b$size\\s*(?:inch(?:es)?|\"|in\\b)", RegexOption.IGNORE_CASE).containsMatchIn(haystack) ||
        Regex("\\bTV[\\s-]$size\\b", RegexOption.IGNORE_CASE).containsMatchIn(haystack) ||
        Regex("\\b$size(?:LR|LM|LF|UR|UM)\\d", RegexOption.IGNORE_CASE).containsMatchIn(haystack)
}

/**
 * Attribute values plus their unit phrasings, e.g. "236 litre", "236l".
 * Text and numbers only: booleans carry no searchable meaning (web).
 */
private fun attributeHaystack(attributes: Map<String, PresetAttributeValue>): String {
    val parts = mutableListOf<String>()
    for ((key, raw) in attributes) {
        val text = attributeText(raw) ?: continue
        if (text.isEmpty()) continue
        parts.add(text)
        for (unit in ATTRIBUTE_UNITS[key] ?: emptyList()) {
            parts.add(text + " " + unit)
            parts.add(text + unit)
        }
    }
    return parts.joinToString(" ")
}

/**
 * Preset label (system or resolved custom label via [preset]) plus
 * raw key words, so "air conditioner" finds every AC even when the
 * item name is just "Voltas 1.5 Ton".
 */
private fun presetHaystack(item: CatalogItemRef, preset: PresetDefinition?): String {
    val parts = mutableListOf<String>()
    preset?.label?.let { parts.add(it) }
    item.presetKey?.let { key ->
        parts.add(key.replace(Regex("[_-]+"), " "))
        parts.add(key)
    }
    return parts.joinToString(" ")
}

private fun itemHaystack(item: CatalogItemRef, preset: PresetDefinition?): String {
    // Web also includes a description field; Android items have none
    // (recorded M8 omission), so it contributes nothing here.
    return listOfNotNull(
        item.name,
        item.brand,
        item.modelNo,
        item.sku,
        item.categoryName,
        attributeHaystack(item.attributes).takeIf { it.isNotEmpty() },
        presetHaystack(item, preset).takeIf { it.isNotEmpty() },
    ).joinToString(" ").lowercase(Locale.ROOT)
}

/** Split a haystack into whole tokens; decimal points stay inside "1.5". */
private fun haystackTokens(haystack: String): Set<String> =
    haystack.split(Regex("[^a-z0-9.]+")).filter { it.isNotEmpty() }.toSet()

/** True when the item's brand is exactly the requested brand or a brand phrase containing it. */
private fun brandMatches(itemBrand: String?, requested: String): Boolean {
    if (itemBrand == null) return false
    val b = itemBrand.lowercase(Locale.ROOT).trim()
    val r = requested.lowercase(Locale.ROOT).trim()
    if (b == r || b.startsWith(r + " ")) return true
    val tokens = b.split(Regex("[^a-z0-9&]+")).filter { it.isNotEmpty() }
    return tokens.contains(r)
}

/**
 * Relevance score for one item, or null when it does not match
 * (web -1 sentinel in catalogMatchScore). Structured filters are
 * ANDed and must all pass. Free-text tokens must each appear: a
 * whole-token match scores +2, a substring match +1 for tokens of
 * 3+ characters, so "wire" ranks the cable above "wireless"
 * earphones. With no free-text tokens a structured pass scores 0.
 * There is deliberately no per-field weighting (web scores the joined
 * haystack), so an attribute hit and a name hit score equally; ties
 * keep the caller's candidate order under a stable sort.
 */
fun scoreCatalogItem(
    parsed: ParsedCatalogQuery,
    item: CatalogItemRef,
    preset: PresetDefinition?,
): Int? {
    if (parsed.categoryId != null && item.categoryId != parsed.categoryId) return null
    if (parsed.brand != null && !brandMatches(item.brand, parsed.brand)) return null
    if (parsed.sizeInches != null && !itemMatchesSize(item, parsed.sizeInches)) return null

    if (parsed.tonnage != null) {
        val attr = attributeNumber(item.attributes, listOf("capacity_ton", "tonnage"))
        val haystack = item.name + " " + (item.modelNo ?: "")
        val matches = attr == parsed.tonnage ||
            Regex("\\b" + Regex.escape(jsNumber(parsed.tonnage)) + "\\s*ton\\b", RegexOption.IGNORE_CASE)
                .containsMatchIn(haystack)
        if (!matches) return null
    }

    if (parsed.starRating != null) {
        val attr = attributeNumber(item.attributes, listOf("star_rating"))
        val haystack = item.name + " " + (item.modelNo ?: "")
        val matches = attr == parsed.starRating.toDouble() ||
            Regex("\\b" + parsed.starRating + "\\s*star\\b", RegexOption.IGNORE_CASE)
                .containsMatchIn(haystack)
        if (!matches) return null
    }

    if (parsed.tokens.isEmpty()) return 0

    val haystack = itemHaystack(item, preset)
    val tokens = haystackTokens(haystack)
    var score = 0
    for (token in parsed.tokens) {
        if (tokens.contains(token)) {
            score += 2
        } else if (token.length >= 3 && haystack.contains(token)) {
            score += 1
        } else {
            return null
        }
    }
    return score
}

/** Apply a parsed query to a single catalog item. All criteria are ANDed. */
fun matchesCatalogQuery(
    parsed: ParsedCatalogQuery,
    item: CatalogItemRef,
    preset: PresetDefinition?,
): Boolean = scoreCatalogItem(parsed, item, preset) != null

/**
 * Stock-status dropdown filter (web app.catalog.tsx:286-292).
 * Delegates to [stockStatusOf], the canonical threshold source:
 * IN_STOCK matches IN, LOW matches LOW, OUT matches OUT, ALL
 * matches everything. Negative stock matches only ALL (recorded
 * web gap, replicated deliberately) because the filter has no
 * negative bucket. Quantities are milli-units; ordering is
 * unit-free. Untracked items (PCL-0022, web
 * app.catalog.tsx status branches) match only ALL: they
 * carry no stock bucket.
 */
enum class StockStatusFilter {
    ALL, IN_STOCK, LOW, OUT;

    fun matches(
        stockMilli: Long,
        reorderMilli: Long,
        isStockTracked: Boolean = true,
    ): Boolean {
        if (!isStockTracked) return this == ALL
        val status = stockStatusOf(stockMilli, reorderMilli)
        return when (this) {
            ALL -> true
            IN_STOCK -> status == StockStatus.IN
            LOW -> status == StockStatus.LOW
            OUT -> status == StockStatus.OUT
        }
    }
}

/**
 * Row/detail stock badge (web CatalogTable.tsx stockStatus:27-32).
 * Delegates to [stockStatusOf], the canonical threshold source:
 * NEGATIVE/OUT/LOW/IN map straight across. Deliberately separate
 * from [StockStatusFilter]: negative stock has its own badge even
 * though the filter has no negative bucket.
 */
enum class StockBadge { NEGATIVE, OUT, LOW, IN }

fun stockBadge(stockMilli: Long, reorderMilli: Long): StockBadge =
    when (stockStatusOf(stockMilli, reorderMilli)) {
        StockStatus.NEGATIVE -> StockBadge.NEGATIVE
        StockStatus.OUT -> StockBadge.OUT
        StockStatus.LOW -> StockBadge.LOW
        StockStatus.IN -> StockBadge.IN
    }

/** Sortable catalog columns (web CatalogTable SortKey). */
enum class CatalogSortKey { NAME, MODEL_NO, BRAND, CURRENT_STOCK, SELLING_PRICE, HSN_SAC }

/**
 * Explicit user sort. A null [key] means unsorted: relevance order
 * while searching, otherwise the repository's default candidate
 * order (web tableSort in app.catalog.tsx: explicit sort suppresses
 * relevance only when the user actually chose one).
 */
data class CatalogSort(
    val key: CatalogSortKey? = null,
    val ascending: Boolean = true,
)

/** Dropdown/toggle filter state. [supplierId] is an exact preferred-
 * supplier match, mirroring web inventory-selectors.ts filterInventoryItems
 * (`i.supplierId === filters.supplierId`); null means All Suppliers.
 */
data class CatalogFilters(
    val categoryId: String? = null,
    val brand: String? = null,
    val supplierId: String? = null,
    val stockStatus: StockStatusFilter = StockStatusFilter.ALL,
    val needsDetailsOnly: Boolean = false,
)