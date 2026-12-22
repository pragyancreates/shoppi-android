package com.shoppi.model.search

import java.util.Locale

/** Catalog item shape needed for exact code, name, and model matching. */
interface SearchableItem {
    val id: String
    val name: String
    val modelNo: String?
    val sku: String?
    val barcode: String?
    /** Archived items never auto-link by name or model. */
    val isArchived: Boolean
}

enum class ItemCodeMatchKind { MATCH, MULTIPLE, NONE }

/** Result of resolving a scanned/typed code against the catalog. */
sealed interface ItemCodeMatch<T : SearchableItem> {
    val kind: ItemCodeMatchKind
    val items: List<T>

    data class Match<T : SearchableItem>(override val items: List<T>) : ItemCodeMatch<T> {
        init { require(items.size == 1) { "A single match holds exactly one item." } }
        override val kind: ItemCodeMatchKind = ItemCodeMatchKind.MATCH
    }

    data class Multiple<T : SearchableItem>(override val items: List<T>) : ItemCodeMatch<T> {
        init { require(items.size > 1) { "A multiple match holds at least two items." } }
        override val kind: ItemCodeMatchKind = ItemCodeMatchKind.MULTIPLE
    }

    data class None<T : SearchableItem>(override val items: List<T> = emptyList()) :
        ItemCodeMatch<T> {
        init { require(items.isEmpty()) { "No match holds no items." } }
        override val kind: ItemCodeMatchKind = ItemCodeMatchKind.NONE
    }
}

// Portable whitespace class [\\s\\p{Z}\\uFEFF]: no (?U) flag (Android ICU
// regex rejects it, device-verified M10), and on JVM \\s alone is
// ASCII-only, so unicode separators are named explicitly (see
// CustomerSearch WHITESPACE, the shipped pattern).
private val WHITESPACE = Regex("[\\s\\p{Z}\\uFEFF]+")

// JVM String.trim() does not strip the BOM (U+FEFF) that JS String.trim()
// removes on the web, so treat it as an explicit trim char as well. Trim both
// before and after BOM removal to handle whitespace surrounding a leading BOM.
private fun trimBom(value: String?): String = value.orEmpty().trim().trim('\uFEFF').trim()

private fun normalizeCode(value: String?): String =
    trimBom(value).lowercase(Locale.ROOT)

/** Normalize a display name for exact, case-insensitive catalog comparison. */
private fun nameKey(rawName: String?): String =
    rawName.orEmpty().trim().replace(WHITESPACE, " ").trim().lowercase(Locale.ROOT)

/** Normalize a model number for exact, case-insensitive catalog comparison. */
private fun modelKey(value: String?): String =
    value.orEmpty().trim().replace(WHITESPACE, " ").trim().uppercase(Locale.ROOT)

/**
 * Resolve a scanned/typed code to catalog item(s) by exact normalized match,
 * trying barcode first, then model number, then SKU. The first field with
 * any hit wins across the whole catalog: one hit is a match, two or more
 * are multiple (in input order), and no hit (or an empty code) is none.
 * Unlike the name/model lookups, archived filtering is the caller's choice
 * here, matching the website, whose scan callers pass the eligible list.
 */
fun <T : SearchableItem> matchItemByCode(items: List<T>, code: String): ItemCodeMatch<T> {
    val normalized = normalizeCode(code)
    if (normalized.isEmpty()) return ItemCodeMatch.None()

    val fields: List<(T) -> String?> = listOf({ it.barcode }, { it.modelNo }, { it.sku })
    for (field in fields) {
        val matches = items.filter { normalizeCode(field(it)) == normalized }
        if (matches.size == 1) return ItemCodeMatch.Match(matches)
        if (matches.size > 1) return ItemCodeMatch.Multiple(matches)
    }

    return ItemCodeMatch.None()
}

/** Snapshot for repeated editor lookups. Rebuild when the catalog changes. */
class ItemLookupIndex<T : SearchableItem>(items: List<T>) {
    private val active = items.filterNot { it.isArchived }
    private val names = active.groupBy { nameKey(it.name) }
    private val models = active.groupBy { modelKey(it.modelNo) }
    private val fields = active.map {
        listOfNotNull(it.name, it.modelNo, it.sku, it.barcode).map { value -> value.lowercase(Locale.ROOT) }
    }

    fun byName(raw: String): List<T> = nameKey(raw).let { if (it.isEmpty()) emptyList() else names[it].orEmpty() }
    fun byModel(raw: String): List<T> = modelKey(raw).let { if (it.isEmpty()) emptyList() else models[it].orEmpty() }

    fun suggestions(raw: String, limit: Int): List<T> {
        val query = raw.trim().lowercase(Locale.ROOT)
        if (query.isEmpty() || limit <= 0) return emptyList()
        return buildList {
            for (i in active.indices) {
                if (fields[i].any { query in it }) add(active[i])
                if (size == limit) break
            }
        }
    }
}

/** Return non-archived items whose display name matches exactly (case/whitespace normalized). */
fun <T : SearchableItem> findItemsByName(items: List<T>, rawName: String): List<T> {
    val key = nameKey(rawName)
    if (key.isEmpty()) return emptyList()
    return items.filter { !it.isArchived && nameKey(it.name) == key }
}

/** Return non-archived items whose model number matches exactly (case/whitespace normalized). */
fun <T : SearchableItem> findItemsByModel(items: List<T>, raw: String): List<T> {
    val key = modelKey(raw)
    if (key.isEmpty()) return emptyList()
    return items.filter { !it.isArchived && modelKey(it.modelNo) == key }
}
