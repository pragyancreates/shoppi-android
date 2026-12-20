
package com.shoppi.model.preset

import java.util.Locale

private val NON_SLUG_CHARS = Regex("[^a-z0-9]+")
private val EDGE_HYPHENS = Regex("^-+|-+$")

/**
 * Category slug from a display name, ported exactly from web
 * slugifyCategory (src/hooks/useInventoryMutations.ts:299-307):
 * lowercase, trim, ampersand becomes "and" with no added spaces,
 * every run of non [a-z0-9] characters collapses to one hyphen,
 * edge hyphens are stripped, and the result is sliced to 60 chars
 * (the slice runs last and does not re-strip, so a hyphen at the
 * cut point survives). An empty result falls back to
 * "category-" plus the base-36 clock, matching the web
 * Date.now().toString(36); [nowMillis] is the injectable clock
 * seam for deterministic tests. Lowercasing uses ROOT locale for
 * cross-device determinism (web engine lowercasing is likewise
 * locale-independent for the inputs that matter here).
 */
fun slugifyCategory(name: String, nowMillis: Long = System.currentTimeMillis()): String {
    val slug = name
        .lowercase(Locale.ROOT)
        .trim()
        .replace("&", "and")
        .replace(NON_SLUG_CHARS, "-")
        .replace(EDGE_HYPHENS, "")
        .take(60)
    return slug.ifEmpty { "category-" + nowMillis.toString(36) }
}
