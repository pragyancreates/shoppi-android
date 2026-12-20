package com.shoppi.data.cloud

/**
 * Wave #5 pull-fetch policy (Important: chunking + companies fetch).
 *
 * - PostgREST `in.(...)` URL length and gateway request budgets require ids to
 *   be requested in bounded chunks; [fetchRowsChunks] is the single pure rule.
 * - `companies` has no `company_id` column: every other company-scoped table is
 *   filtered by (company_id, id), while companies are matched by id only
 *   (callers already scope the id to the authenticated company).
 */
internal const val FETCH_ROWS_CHUNK = 100

internal fun fetchRowsChunks(ids: List<String>): List<List<String>> {
    if (ids.isEmpty()) return emptyList()
    return ids.distinct().chunked(FETCH_ROWS_CHUNK)
}

internal fun tableFiltersByCompany(table: String): Boolean = table != "companies"
