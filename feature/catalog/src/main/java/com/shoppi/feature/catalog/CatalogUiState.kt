package com.shoppi.feature.catalog

import com.shoppi.data.catalog.PresetResolver
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.model.Money
import com.shoppi.model.catalog.CatalogFilters
import com.shoppi.model.catalog.CatalogSort
import com.shoppi.model.catalog.CatalogSortKey
import com.shoppi.model.catalog.ParsedCatalogQuery
import com.shoppi.model.catalog.StockBadge
import com.shoppi.model.catalog.StockStatusFilter
import com.shoppi.model.catalog.stockBadge
import com.shoppi.model.party.SupplierLookupEntry
import com.shoppi.model.preset.CategoryDefinitions
import com.shoppi.model.preset.PresetAttributeCodec
import com.shoppi.model.preset.needsDetails
import java.math.BigDecimal

/** Catalog destination readiness (shell-level CATALOG gate lands in T12). */
enum class CatalogAccess { LOADING, READY, RESTRICTED }

/** Structured facets extracted from the search text by the web parser. */
enum class CatalogChipFacet { CATEGORY, BRAND, SIZE, TON, STAR }

/**
 * One removable "Matching:" chip. [label] is the web chip text
 * (CatalogFilters.tsx:95-104 renders these as plain spans; Android
 * makes them removable per the Task 7 brief, clearing that facet by
 * editing the search text - see [removeChipFromSearch]).
 */
data class CatalogChip(val facet: CatalogChipFacet, val label: String)


/**
 * Hoisted catalog screen state (Task 7 brief). [rawSearch] is the text
 * field value (immediate); [debouncedSearch] is the applied query
 * after the ~300ms debounce that drives paging/counts. [visibleCount]
 * /[needsDetailsCount] are the web header counts (app.catalog.tsx
 * "N items" and the needs suffix); [totalItemCount] is the
 * unfiltered universe size used only to distinguish the two empty
 * states (web allItems.length === 0 vs filtered-empty).
 * [selectedPresetKeyForForm]/[detailItemId] are set here now and
 * consumed by the form/detail surfaces in Tasks 8-9.
 */
data class CatalogUiState(
    val access: CatalogAccess = CatalogAccess.LOADING,
    val canCreateItem: Boolean = false,
    val filters: CatalogFilters = CatalogFilters(),
    val rawSearch: String = "",
    val debouncedSearch: String = "",
    val parsedChips: List<CatalogChip> = emptyList(),
    val sort: CatalogSort = CatalogSort(),
    val brands: List<String> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(),
    /** Live suppliers (any active state) for the picker/detail/CSV seams. */
    val suppliers: List<SupplierLookupEntry> = emptyList(),
    val visibleCount: Int? = null,
    val needsDetailsCount: Int? = null,
    val totalItemCount: Int? = null,
    val selectedPresetKeyForForm: String? = null,
    val detailItemId: String? = null,
    val canEditItem: Boolean = false,
    val selectedItemIds: Set<String> = emptySet(),
    val detailItem: StockItemEntity? = null,
    val detailMovements: List<StockMovementEntity> = emptyList(),
    val detailClosingMilli: Long? = null,
    val detailNeedsDetails: Boolean = false,
    val detailIsCustom: Boolean = false,
    val detailIsCustomArchived: Boolean = false,
    val detailBusy: Boolean = false,
    val detailError: String? = null,
    val bulkBusy: Boolean = false,
    val adjustSheetOpen: Boolean = false,
    val adjustFieldErrors: Map<String, String> = emptyMap(),
    val adjustError: String? = null,
    val adjustBusy: Boolean = false,
    /** Scan exact-resolution candidates (M17 spec 5.1); empty = no sheet. */
    val scanCandidates: List<StockItemEntity> = emptyList(),
) {
    /**
     * Active filter count for the phone Filters badge (web
     * CatalogFilters.tsx activeCount: category/brand/supplier/status/
     * search only (C8 wires supplier); the needs toggle is a separate
     * param that never counts - fix round 1 ruling).
     */
    val activeFilterCount: Int
        get() = listOf(
            filters.categoryId != null,
            filters.brand != null,
            filters.supplierId != null,
            filters.stockStatus != StockStatusFilter.ALL,
            rawSearch.isNotBlank(),
        ).count { it }

    /**
     * Header counts line (web app.catalog.tsx:419-420): always
     * "N items"; the "M need details" suffix appears only while the
     * needs toggle is off and M > 0.
     */
    fun headerCountsText(): String? {
        val visible = visibleCount ?: return null
        val needs = needsDetailsCount ?: 0
        return if (!filters.needsDetailsOnly && needs > 0) {
            "$visible items · $needs need details"
        } else {
            "$visible items"
        }
    }
}

/** Catalog screen intents (settings onEvent precedent). */
sealed interface CatalogEvent {
    data class SearchChanged(val text: String) : CatalogEvent
    data class ChipRemoved(val chip: CatalogChip) : CatalogEvent
    data class CategorySelected(val categoryId: String?) : CatalogEvent
    data class BrandSelected(val brand: String?) : CatalogEvent
    /** Web CatalogFilters supplier dropdown; null = All Suppliers. */
    data class SupplierSelected(val supplierId: String?) : CatalogEvent
    data class StockStatusSelected(val status: StockStatusFilter) : CatalogEvent
    data object NeedsDetailsToggled : CatalogEvent
    data object ClearAll : CatalogEvent
    data class SortHeaderClicked(val key: CatalogSortKey) : CatalogEvent
    data class ItemClicked(val itemId: String) : CatalogEvent
    data object NewItemRequested : CatalogEvent
    data class FormPresetSelected(val presetKey: String?) : CatalogEvent
    data class SelectionToggled(val itemId: String) : CatalogEvent
    data class SelectAllOnPage(val itemIds: List<String>) : CatalogEvent
    data object SelectionCleared : CatalogEvent
    data object DetailClosed : CatalogEvent
    data object DetailArchiveConfirmed : CatalogEvent
    data class DetailBarcodeSave(val value: String) : CatalogEvent
    data object DetailAdjustStockRequested : CatalogEvent
    data object DetailAdjustStockDismissed : CatalogEvent
    data class DetailAdjustStockSave(val newStockText: String, val note: String?) : CatalogEvent
    data class BulkCategorySelected(val categoryId: String) : CatalogEvent
    /** Web BulkActionBar onUpdateSupplier (active suppliers only). */
    data class BulkSupplierSelected(val supplierId: String) : CatalogEvent
    data class BulkStatusSelected(val status: String) : CatalogEvent
    /** Exact-code scan resolution (M17 spec 5.1): barcode -> model -> SKU. */
    data class ScannedCode(val code: String) : CatalogEvent
    data class ScanCandidatePicked(val itemId: String) : CatalogEvent
    data object ScanCandidatesDismissed : CatalogEvent
}

/**
 * One-shot catalog effects collected by [CatalogRoute] at scaffold
 * level, so archive/bulk snackbars outlive the detail pane and the
 * bulk bar that triggered them (Task 8 review lesson, Plan 07
 * controller binding). The route owns the SnackbarHostState.
 */
sealed interface CatalogEffect {
    data class ArchiveCompleted(val itemId: String, val itemName: String) : CatalogEffect
    data class BulkCompleted(val message: String) : CatalogEffect
    data class StockAdjusted(val itemName: String) : CatalogEffect
    /** Scanned code matched nothing (M17 spec 5.1); [code] is trimmed. */
    data class ScanNoMatch(val code: String) : CatalogEffect
}


/**
 * One rendered catalog row, projected from the entity exactly like
 * web CatalogTable rowTags/classification: preset label (system or
 * resolved custom, archived customs included), Custom /
 * Custom (archived) tag flags, Needs-details predicate, and the
 * stock badge definitions from :core:model (negative stock distinct,
 * CatalogTable.tsx stockStatus:27-32 / StatusBadge.tsx labels).
 */
data class CatalogRowUi(
    val item: StockItemEntity,
    val categoryName: String,
    val presetLabel: String,
    val isCustom: Boolean,
    val isCustomArchived: Boolean,
    val needsDetails: Boolean,
    val stockBadge: StockBadge,
)

fun StockItemEntity.toCatalogRowUi(
    categoryName: String?,
    customs: List<CompanyCustomPresetEntity>,
    resolver: PresetResolver,
    scoredNeedsDetails: Boolean? = null,
): CatalogRowUi {
    val preset = presetKey?.let { resolver.presetFor(it, customs) }
    val custom = presetKey?.let { key ->
        customs.firstOrNull { it.key == key && it.deletedAt == null }
    }
    // Web classification (CatalogTable.tsx): no presetKey ->
    // "Unclassified"; otherwise presetLabelFor, whose fallback for an
    // unresolved key is the key itself (presets/index.ts).
    val key = presetKey
    val label = when {
        key == null -> "Unclassified"
        preset != null -> preset.label
        else -> key
    }
    return CatalogRowUi(
        item = this,
        categoryName = categoryName ?: "Uncategorized",
        presetLabel = label,
        isCustom = custom != null,
        isCustomArchived = custom?.isActive == false,
        needsDetails = scoredNeedsDetails ?: needsDetails(
            preset, PresetAttributeCodec.decodeTolerant(attributesJson), modelNo, modelNoNotApplicable, needsReview,
        ),
        stockBadge = stockBadge(currentStockMilli, reorderPointMilli),
    )
}


/**
 * Chips for a parsed query, in web label order (category, brand,
 * size, ton, star - catalog-search.ts labels). Labels align by facet
 * order; a missing label falls back to the formatted facet value.
 */
fun buildCatalogChips(
    parsed: ParsedCatalogQuery,
    categories: List<CategoryEntity>,
): List<CatalogChip> {
    val chips = mutableListOf<CatalogChip>()
    var labelIndex = 0
    fun nextLabel(fallback: String): String =
        parsed.labels.getOrNull(labelIndex++) ?: fallback

    if (parsed.categoryId != null) {
        val name = categories.firstOrNull { it.id == parsed.categoryId }?.name ?: "Category"
        chips += CatalogChip(CatalogChipFacet.CATEGORY, nextLabel(name))
    }
    val brand = parsed.brand
    if (brand != null) {
        chips += CatalogChip(CatalogChipFacet.BRAND, nextLabel(brand))
    }
    if (parsed.sizeInches != null) {
        chips += CatalogChip(CatalogChipFacet.SIZE, nextLabel(parsed.sizeInches.toString() + " inch"))
    }
    val tonnage = parsed.tonnage
    if (tonnage != null) {
        val ton = BigDecimal.valueOf(tonnage).stripTrailingZeros().toPlainString()
        chips += CatalogChip(CatalogChipFacet.TON, nextLabel("$ton ton"))
    }
    if (parsed.starRating != null) {
        chips += CatalogChip(CatalogChipFacet.STAR, nextLabel(parsed.starRating.toString() + " star"))
    }
    return chips
}

/**
 * Removes one chip's facet from the raw search text so re-parsing no
 * longer extracts it. The label is removed first; for a category the
 * typed alias/slug phrases are tried next (the label is the canonical
 * category name, e.g. raw "tv" -> chip "Televisions"), longest first;
 * size/ton/star fall back to their web regex shapes
 * (catalog-search.ts). Returns [raw] unchanged when nothing matches.
 */
fun removeChipFromSearch(
    raw: String,
    chip: CatalogChip,
    categories: List<CategoryEntity>,
): String {
    var result = raw

    fun removePhraseOnce(phrase: String): Boolean {
        if (phrase.isBlank()) return false
        val index = result.indexOf(phrase, ignoreCase = true)
        if (index < 0) return false
        result = result.substring(0, index) + " " + result.substring(index + phrase.length)
        return true
    }

    fun removePatternOnce(pattern: String): Boolean {
        val match = Regex(pattern, RegexOption.IGNORE_CASE).find(result) ?: return false
        result = result.replaceRange(match.range, " ")
        return true
    }

    when (chip.facet) {
        CatalogChipFacet.CATEGORY -> {
            val category = categories.firstOrNull {
                it.name.equals(chip.label, ignoreCase = true)
            }
            val phrases = mutableListOf(chip.label)
            if (category != null) {
                phrases += category.name
                category.slug?.replace("-", " ")?.let { phrases += it }
                CategoryDefinitions.definitionForSlug(category.slug ?: "")
                    ?.aliases
                    ?.let { phrases += it }
            }
            for (phrase in phrases.sortedByDescending { it.length }) {
                if (removePhraseOnce(phrase)) return result
            }
        }

        CatalogChipFacet.BRAND -> removePhraseOnce(chip.label)
        CatalogChipFacet.SIZE -> {
            if (!removePhraseOnce(chip.label)) {
                removePatternOnce("\\d{2}\\s*(?:inch(?:es)?|\"|in\\b)")
            }
        }

        CatalogChipFacet.TON -> {
            if (!removePhraseOnce(chip.label)) {
                removePatternOnce("\\d+(?:\\.\\d+)?\\s*ton\\b")
            }
        }

        CatalogChipFacet.STAR -> {
            if (!removePhraseOnce(chip.label)) {
                removePatternOnce("\\b\\d\\s*star\\b")
            }
        }
    }
    return result
}

/** Stock quantity text (web prints the raw number): milli trimmed. */
fun formatStockQuantity(milli: Long): String =
    BigDecimal.valueOf(milli).movePointLeft(3).stripTrailingZeros().toPlainString()

/**
 * Rate cell (web CatalogTable.tsx): selling price when > 0, else cost
 * price when > 0, else an em dash. Whole rupees render without the
 * ".00" suffix web's number formatting produces.
 */
fun formatRateText(sellingPaise: Long, costPaise: Long): String {
    val paise = when {
        sellingPaise > 0 -> sellingPaise
        costPaise > 0 -> costPaise
        else -> return "\u2014"
    }
    val formatted = Money(paise).formatInr()
    return if (formatted.endsWith(".00")) formatted.dropLast(3) else formatted
}
