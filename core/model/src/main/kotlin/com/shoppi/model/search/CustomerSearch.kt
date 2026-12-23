package com.shoppi.model.search

import java.util.Locale
import kotlin.math.abs

interface SearchableCustomer {
    val id: String
    val name: String
    val phone: String?
    val address: String?
    val gstin: String?
}

enum class CustomerMatchKind { EXACT, PREFIX, SUBSTRING, CONTACT, SIMILAR }

data class CustomerMatch<T : SearchableCustomer>(
    val customer: T,
    val kind: CustomerMatchKind,
    val distance: Int? = null,
)

private const val DEFAULT_LIMIT = 20

// Explicit portable whitespace class [\s\p{Z}\uFEFF] in both
// patterns: no (?U) flag (Android ICU regex rejects it, device-
// verified M10 Task 5), and on JVM \s alone is ASCII-only, so NBSP
// and other unicode separators are named explicitly (\p{Z} + BOM,
// matching web \s). On Android ICU \s is already unicode-aware;
// the union is harmless.
private val NON_LETTER_OR_NUMBER_OR_SPACE = Regex("[^\\p{L}\\p{N}\\s\\p{Z}\\uFEFF]")
private val WHITESPACE = Regex("[\\s\\p{Z}\\uFEFF]+")

/** Lowercase, trim, strip punctuation and collapse whitespace for comparison. */
private fun normalize(value: String?): String =
    value.orEmpty()
        .lowercase(Locale.ROOT)
        .trim()
        .replace(NON_LETTER_OR_NUMBER_OR_SPACE, "")
        .replace(WHITESPACE, " ")
        .trim()

/**
 * Levenshtein distance bounded by [maxDistance]. Returns `maxDistance + 1` when
 * the bound cannot be met, so callers can treat any bounded result as a match.
 * The length-difference and per-row minimum checks keep short-name searches cheap.
 */
private fun boundedLevenshtein(first: String, second: String, maxDistance: Int): Int {
    if (abs(first.length - second.length) > maxDistance) return maxDistance + 1
    if (first == second) return 0

    // Keep the longer string as the row dimension so the shorter string sets the
    // column width and allocations stay small.
    var a = first
    var b = second
    if (a.length < b.length) {
        val tmp = a
        a = b
        b = tmp
    }

    val width = b.length
    var previous = IntArray(width + 1) { index -> index }
    for (i in 1..a.length) {
        val current = IntArray(width + 1)
        current[0] = i
        var rowMin = i
        for (j in 1..width) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            val value = minOf(
                previous[j] + 1,
                current[j - 1] + 1,
                previous[j - 1] + cost,
            )
            current[j] = value
            if (value < rowMin) rowMin = value
        }
        if (rowMin > maxDistance) return maxDistance + 1
        previous = current
    }
    return previous[width]
}

/** One edit for short names, two for longer ones. */
private fun fuzzyThreshold(length: Int): Int = if (length <= 6) 1 else 2

/**
 * Best bounded distance between the query and the full name or any of its
 * words. Comparing words too catches the common "Jiban"/"Jibon" typo in a
 * two-word name, where the full name is too long to pass the length gate.
 */
private fun fuzzyDistance(query: String, name: String): Int? {
    val words = name.split(" ").filter { it.isNotEmpty() }
    val candidates = if (words.size > 1) listOf(name) + words else listOf(name)
    var best: Int? = null
    for (candidate in candidates) {
        if (candidate.length < 3) continue
        val threshold = fuzzyThreshold(candidate.length)
        val distance = boundedLevenshtein(query, candidate, threshold)
        val currentBest = best
        if (distance <= threshold && (currentBest == null || distance < currentBest)) {
            best = distance
        }
    }
    return best
}

/** Reuse only text keys, never a customer or balance from an earlier query. */
class CustomerSearchKeys {
    private data class Text(val name: String, val phone: String?, val address: String?, val gstin: String?)
    internal class Keys(customer: SearchableCustomer) {
        val name = normalize(customer.name)
        private val phone = normalize(customer.phone)
        private val address = normalize(customer.address)
        private val gstin = normalize(customer.gstin)

        fun hasContact(query: String) =
            phone.contains(query) || address.contains(query) || gstin.contains(query)
    }

    // Each scan publishes an immutable snapshot. Concurrent scans may miss a hit,
    // but always match all four fields; stale ids and edited contacts are harmless.
    @Volatile private var previous: Map<Text, Keys> = emptyMap()

    internal fun prepare(customers: List<SearchableCustomer>): List<Keys> {
        val old = previous
        val next = HashMap<Text, Keys>()
        val result = customers.map { customer ->
            val text = Text(customer.name, customer.phone, customer.address, customer.gstin)
            val keys = old[text] ?: Keys(customer)
            if (next.size < 4096) next[text] = keys
            keys
        }
        previous = next
        return result
    }
}

private fun <T : SearchableCustomer> dedupeById(customers: List<T>): List<T> {
    val seen = mutableSetOf<String>()
    return customers.filter { seen.add(it.id) }
}

private data class ScoredCustomer<T : SearchableCustomer>(
    val match: CustomerMatch<T>,
    val rank: Int,
)

/**
 * Relevance-rank customers for a typed name: exact, prefix, substring, contact
 * detail, then conservative fuzzy matches. Every match carries the kind shown
 * in the UI; only fuzzy matches carry the edit distance.
 */
fun <T : SearchableCustomer> rankCustomers(
    query: String,
    customers: List<T>,
    limit: Int = DEFAULT_LIMIT,
    cache: CustomerSearchKeys? = null,
): List<CustomerMatch<T>> {
    val normalizedQuery = normalize(query)
    val unique = dedupeById(customers)

    if (normalizedQuery.isEmpty()) {
        return unique.take(limit).map { CustomerMatch(it, CustomerMatchKind.EXACT) }
    }

    val scored = mutableListOf<ScoredCustomer<T>>()
    val prepared = cache?.prepare(unique)
    for ((index, customer) in unique.withIndex()) {
        val keys = prepared?.get(index) ?: CustomerSearchKeys.Keys(customer)
        val name = keys.name
        var kind: CustomerMatchKind? = null
        var distance: Int? = null
        var rank = 0

        when {
            name == normalizedQuery -> {
                kind = CustomerMatchKind.EXACT
                rank = 0
            }
            name.startsWith(normalizedQuery) -> {
                kind = CustomerMatchKind.PREFIX
                rank = 10
            }
            name.contains(normalizedQuery) -> {
                kind = CustomerMatchKind.SUBSTRING
                rank = 20
            }
            keys.hasContact(normalizedQuery) -> {
                kind = CustomerMatchKind.CONTACT
                rank = 30
            }
            else -> {
                val fuzzy = fuzzyDistance(normalizedQuery, name)
                if (fuzzy != null) {
                    kind = CustomerMatchKind.SIMILAR
                    distance = fuzzy
                    rank = 40 + fuzzy
                }
            }
        }

        if (kind != null) {
            scored.add(ScoredCustomer(CustomerMatch(customer, kind, distance), rank))
        }
    }

    return scored
        .sortedWith(
            compareBy<ScoredCustomer<T>> { it.rank }
                .thenBy { it.match.customer.name },
        )
        .take(limit)
        .map { it.match }
}
