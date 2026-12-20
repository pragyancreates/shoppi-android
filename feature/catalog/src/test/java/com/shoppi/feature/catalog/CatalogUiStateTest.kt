package com.shoppi.feature.catalog

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.catalog.CatalogFilters
import com.shoppi.model.catalog.StockStatusFilter
import com.shoppi.model.catalog.parseCatalogQuery
import org.junit.Test

class CatalogUiStateTest {

    private fun chipsFor(raw: String): List<CatalogChip> {
        val parsed = parseCatalogQuery(raw, testCategoryRefs(testCategories), testBrands)
        return buildCatalogChips(parsed, testCategories)
    }

    @Test
    fun chipsFollowWebParseOrderCategoryBrandSizeTonStar() {
        val chips = chipsFor("LG 43 inch TV")
        assertThat(chips.map { it.facet }).containsExactly(
            CatalogChipFacet.CATEGORY,
            CatalogChipFacet.BRAND,
            CatalogChipFacet.SIZE,
        ).inOrder()
        assertThat(chips.map { it.label })
            .containsExactly("Televisions", "LG", "43 inch").inOrder()
    }

    @Test
    fun removingCategoryChipRemovesTypedAliasPhrase() {
        // "tv" is the typed alias; the chip label is the category name.
        val raw = removeChipFromSearch(
            raw = " tv lg",
            chip = CatalogChip(CatalogChipFacet.CATEGORY, "Televisions"),
            categories = testCategories,
        )
        assertThat(raw.trim()).isEqualTo("lg")
    }

    @Test
    fun removingSizeChipRemovesTheInchPhrase() {
        val raw = removeChipFromSearch(
            raw = "43 inch tv",
            chip = CatalogChip(CatalogChipFacet.SIZE, "43 inch"),
            categories = testCategories,
        )
        assertThat(raw).doesNotContain("43")
        assertThat(raw).contains("tv")
    }

    @Test
    fun removingStarAndTonChipsClearTheirPhrases() {
        val tonRaw = removeChipFromSearch(
            raw = "1.5 ton ac",
            chip = CatalogChip(CatalogChipFacet.TON, "1.5 ton"),
            categories = testCategories,
        )
        assertThat(tonRaw.trim()).isEqualTo("ac")

        val starRaw = removeChipFromSearch(
            raw = "5 star washer",
            chip = CatalogChip(CatalogChipFacet.STAR, "5 star"),
            categories = testCategories,
        )
        assertThat(starRaw.trim()).isEqualTo("washer")
    }

    @Test
    fun headerCountsTextMirrorsWebSuffixRules() {
        assertThat(
            CatalogUiState(access = CatalogAccess.READY).headerCountsText(),
        ).isNull()

        assertThat(
            CatalogUiState(
                access = CatalogAccess.READY,
                visibleCount = 4,
                needsDetailsCount = 1,
            ).headerCountsText(),
        ).isEqualTo("4 items \u00b7 1 need details")

        assertThat(
            CatalogUiState(
                access = CatalogAccess.READY,
                visibleCount = 4,
                needsDetailsCount = 0,
            ).headerCountsText(),
        ).isEqualTo("4 items")

        // While the needs toggle is on, web hides the suffix.
        assertThat(
            CatalogUiState(
                access = CatalogAccess.READY,
                visibleCount = 1,
                needsDetailsCount = 1,
                filters = CatalogFilters(needsDetailsOnly = true),
            ).headerCountsText(),
        ).isEqualTo("1 items")
    }

    @Test
    fun activeFilterCountCountsDropdownsAndSearchButNotNeeds() {
        assertThat(CatalogUiState().activeFilterCount).isEqualTo(0)
        assertThat(
            CatalogUiState(
                filters = CatalogFilters(
                    categoryId = catTv.id,
                    stockStatus = StockStatusFilter.LOW,
                    needsDetailsOnly = true,
                ),
                rawSearch = "lg",
            ).activeFilterCount,
        ).isEqualTo(3)
        // Web parity (CatalogFilters.tsx activeCount): the needs
        // toggle is a separate param and never counts.
        assertThat(
            CatalogUiState(
                filters = CatalogFilters(needsDetailsOnly = true),
            ).activeFilterCount,
        ).isEqualTo(0)
    }

    @Test
    fun stockQuantityFormattingTrimsTrailingZeros() {
        assertThat(formatStockQuantity(5000L)).isEqualTo("5")
        assertThat(formatStockQuantity(5500L)).isEqualTo("5.5")
        assertThat(formatStockQuantity(1250L)).isEqualTo("1.25")
        assertThat(formatStockQuantity(0L)).isEqualTo("0")
        assertThat(formatStockQuantity(-2000L)).isEqualTo("-2")
    }

    @Test
    fun rateTextMirrorsWebSellingThenCostThenDash() {
        assertThat(formatRateText(sellingPaise = 2199900L, costPaise = 1800000L))
            .isEqualTo("\u20b921,999")
        assertThat(formatRateText(sellingPaise = 0L, costPaise = 1800000L))
            .isEqualTo("\u20b918,000")
        assertThat(formatRateText(sellingPaise = 0L, costPaise = 0L)).isEqualTo("\u2014")
        assertThat(formatRateText(sellingPaise = 2199950L, costPaise = 0L))
            .isEqualTo("\u20b921,999.50")
    }

    @Test
    fun rowUiResolvesLabelsTagsAndNeedsLikeWebTable() {
        val tv = testItems.first { it.id == "item-1" }.toCatalogRowUi(
            categoryName = catTv.name,
            customs = testCustoms,
            resolver = testResolver,
        )
        assertThat(tv.presetLabel).isEqualTo("Television")
        assertThat(tv.isCustom).isFalse()
        assertThat(tv.isCustomArchived).isFalse()
        assertThat(tv.needsDetails).isFalse()
        assertThat(tv.stockBadge).isEqualTo(com.shoppi.model.catalog.StockBadge.IN)

        val speaker = testItems.first { it.id == "item-2" }.toCatalogRowUi(
            categoryName = catAudio.name,
            customs = testCustoms,
            resolver = testResolver,
        )
        assertThat(speaker.presetLabel).isEqualTo("Unclassified")
        assertThat(speaker.needsDetails).isTrue()
        assertThat(speaker.stockBadge).isEqualTo(com.shoppi.model.catalog.StockBadge.OUT)

        val ac = testItems.first { it.id == "item-3" }.toCatalogRowUi(
            categoryName = catAc.name,
            customs = testCustoms,
            resolver = testResolver,
        )
        assertThat(ac.presetLabel).isEqualTo("My AC")
        assertThat(ac.isCustom).isTrue()
        assertThat(ac.isCustomArchived).isTrue()
        assertThat(ac.stockBadge).isEqualTo(com.shoppi.model.catalog.StockBadge.LOW)

        val earbuds = testItems.first { it.id == "item-4" }.toCatalogRowUi(
            categoryName = catAudio.name,
            customs = testCustoms,
            resolver = testResolver,
        )
        assertThat(earbuds.stockBadge).isEqualTo(com.shoppi.model.catalog.StockBadge.NEGATIVE)
    }
}
