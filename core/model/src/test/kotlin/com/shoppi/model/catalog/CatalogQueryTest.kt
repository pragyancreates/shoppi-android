package com.shoppi.model.catalog

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.Quantity
import com.shoppi.model.preset.PresetAttributeValue
import com.shoppi.model.preset.PresetDefinition
import org.junit.Test

/**
 * Fixtures ported from web behavior (Shoppi v-1.01, read-only):
 * src/lib/catalog-search.ts (parseCatalogQuery :39-, STOP_WORDS :18,
 * size :86, tonnage :93, star :100) and src/lib/catalog-match.ts
 * (catalogMatchScore :120-, whole-token +2 :158-159, substring +1 for
 * tokens of 3+ chars :160-161), CatalogTable.tsx stockStatus (:27)
 * for badges, app.catalog.tsx:285-288 for status filters.
 */
class CatalogQueryTest {

    private val tv = CategoryRef("cat-tv", "Televisions", "televisions", listOf("tv", "television", "led tv", "smart tv", "oled"))
    private val wash = CategoryRef("cat-wash", "Washing Machines", "washing-machines", listOf("washing machine", "washer", "top load", "front load"))
    private val commercial = CategoryRef("cat-comm", "Commercial Equipment", "commercial-equipment", listOf("machine", "commercial"))
    private val ac = CategoryRef("cat-ac", "Air Conditioners", "air-conditioners", listOf("ac", "air conditioner", "split ac", "window ac", "cooling"))
    private val categories = listOf(tv, wash, commercial, ac)

    private fun item(
        name: String,
        brand: String? = null,
        modelNo: String? = null,
        sku: String = "SKU-1",
        barcode: String? = null,
        categoryId: String = "cat-tv",
        categoryName: String? = "Televisions",
        attributes: Map<String, PresetAttributeValue> = emptyMap(),
        presetKey: String? = null,
    ) = CatalogItemRef(
        name = name, brand = brand, modelNo = modelNo, sku = sku, barcode = barcode,
        categoryId = categoryId, categoryName = categoryName, attributes = attributes, presetKey = presetKey,
    )

    private fun parsed(
        categoryId: String? = null,
        brand: String? = null,
        sizeInches: Int? = null,
        tonnage: Double? = null,
        starRating: Int? = null,
        tokens: List<String> = emptyList(),
    ) = ParsedCatalogQuery(categoryId, brand, sizeInches, tonnage, starRating, tokens)

    private fun acPreset() = PresetDefinition(
        key = "air_conditioner", label = "Air Conditioner", displayNoun = "AC",
        shopType = "electronics", group = "home_appliances", categorySlug = "air-conditioners",
        aliases = listOf("ac"), keywords = emptyList(), fields = emptyList(),
        hasBrand = true, hasModelNo = true, modelNoRequired = false,
        defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Nos",
        defaultIsStockTracked = true, keyFields = emptyList(),
    )

    // ---------- parse: category ----------

    @Test fun longestCategoryAliasWins() {
        val result = parseCatalogQuery("washing machine lg", categories, listOf("LG"))
        assertThat(result.categoryId).isEqualTo("cat-wash")
        assertThat(result.brand).isEqualTo("LG")
        assertThat(result.labels).containsExactly("Washing Machines", "LG").inOrder()
    }

    @Test fun categoryNameAndSlugPhrasesMatch() {
        assertThat(parseCatalogQuery("air conditioners", categories, emptyList()).categoryId).isEqualTo("cat-ac")
        assertThat(parseCatalogQuery("split ac voltas", categories, listOf("Voltas")).categoryId).isEqualTo("cat-ac")
        assertThat(parseCatalogQuery("machine", categories, emptyList()).categoryId).isEqualTo("cat-comm")
    }

    // ---------- parse: brand / size / ton / star ----------

    @Test fun longestBrandPhraseWinsAndSizeParses() {
        val result = parseCatalogQuery("blue star 43 inch tv", listOf(tv), listOf("Star", "Blue Star", "Blue"))
        assertThat(result.brand).isEqualTo("Blue Star")
        assertThat(result.sizeInches).isEqualTo(43)
        assertThat(result.categoryId).isEqualTo("cat-tv")
        assertThat(result.tokens).isEmpty()
        assertThat(result.labels).containsExactly("Televisions", "Blue Star", "43 inch").inOrder()
    }

    @Test fun sizeFormsParse() {
        assertThat(parseCatalogQuery("43 inch", categories, emptyList()).sizeInches).isEqualTo(43)
        assertThat(parseCatalogQuery("43\"", categories, emptyList()).sizeInches).isEqualTo(43)
        assertThat(parseCatalogQuery("55 inches tv", categories, emptyList()).sizeInches).isEqualTo(55)
        assertThat(parseCatalogQuery("43 in tv", categories, emptyList()).sizeInches).isEqualTo(43)
    }

    @Test fun curlyClosingQuoteCountsAsInchMark() {
        // web catalog-search.ts replaces U+201C/U+201D with " before parsing.
        assertThat(parseCatalogQuery("43\u201d tv", categories, emptyList()).sizeInches).isEqualTo(43)
    }

    @Test fun singleDigitSizeDoesNotParse() {
        // web regex requires exactly two digits (\d{2}).
        val result = parseCatalogQuery("5 inch tv", categories, emptyList())
        assertThat(result.sizeInches).isNull()
        assertThat(result.tokens).containsExactly("5")
    }

    @Test fun tonnageAndStarParseSingularForms() {
        val ton = parseCatalogQuery("1.5 ton ac", categories, emptyList())
        assertThat(ton.tonnage).isEqualTo(1.5)
        assertThat(ton.labels).contains("1.5 ton")
        val star = parseCatalogQuery("5 star washer", categories, emptyList())
        assertThat(star.starRating).isEqualTo(5)
        assertThat(star.categoryId).isEqualTo("cat-wash")
    }

    @Test fun pluralTonsAndStarsDoNotParseWebQuirk() {
        // Web regexes end in \b after ton/star (catalog-search.ts:93,100),
        // so "2 tons"/"5 stars" leave the number as a free-text token and
        // the plural word is a stopword. Pinned faithfully.
        val tons = parseCatalogQuery("2 tons ac", categories, emptyList())
        assertThat(tons.tonnage).isNull()
        assertThat(tons.tokens).containsExactly("2")
        assertThat(parseCatalogQuery("5 stars washer", categories, emptyList()).starRating).isNull()
    }

    @Test fun stopwordsDroppedFromTokens() {
        val result = parseCatalogQuery("the lg tv for home and kitchen", listOf(tv), listOf("LG"))
        assertThat(result.tokens).containsExactly("home", "kitchen").inOrder()
    }

    @Test fun blankQueryParsesToNothing() {
        val result = parseCatalogQuery("   ", categories, listOf("LG"))
        assertThat(result.categoryId).isNull()
        assertThat(result.brand).isNull()
        assertThat(result.sizeInches).isNull()
        assertThat(result.tonnage).isNull()
        assertThat(result.starRating).isNull()
        assertThat(result.tokens).isEmpty()
        assertThat(result.labels).isEmpty()
    }

    // ---------- score: token rules ----------

    @Test fun wholeTokenOutranksSubstring() {
        val q = parsed(tokens = listOf("wire"))
        assertThat(scoreCatalogItem(q, item("Copper Wire Cable"), null)).isEqualTo(2)
        // Web catalog-match.ts:160-161: a 3+ char substring still matches (+1).
        assertThat(scoreCatalogItem(q, item("Wireless Earbuds"), null)).isEqualTo(1)
    }

    @Test fun shortTokenNeedsWholeToken() {
        val q = parsed(tokens = listOf("tv"))
        assertThat(scoreCatalogItem(q, item("CTV Cable"), null)).isNull()
        assertThat(scoreCatalogItem(q, item("TV Cable"), null)).isEqualTo(2)
    }

    @Test fun everyTokenMustAppear() {
        val q = parsed(tokens = listOf("wire", "zzz"))
        assertThat(scoreCatalogItem(q, item("Copper Wire Cable"), null)).isNull()
    }

    @Test fun attributeWholeTokenScoresSameAsNameWholeToken() {
        // Web scores the joined haystack with no per-field weighting
        // (catalog-match.ts itemHaystack/score), so an attribute hit and
        // a name hit both score +2; ordering between equal scores is the
        // caller's stable candidate order.
        val q = parsed(tokens = listOf("copper"))
        assertThat(scoreCatalogItem(q, item("Copper Wire"), null)).isEqualTo(2)
        assertThat(
            scoreCatalogItem(
                q,
                item("Wire", attributes = mapOf("finish" to PresetAttributeValue.Text("Copper"))),
                null,
            ),
        ).isEqualTo(2)
    }

    @Test fun attributeUnitPhrasingsAreSearchable() {
        val fridge = item(
            "Fridge",
            attributes = mapOf("capacity_litres" to PresetAttributeValue.Number(Quantity(236_000))),
        )
        assertThat(scoreCatalogItem(parsed(tokens = listOf("236")), fridge, null)).isEqualTo(2)
        // No bare "l" unit in the web map, so "236l" only matches as a
        // substring of "236litre" (+1, catalog-match.ts:160-161).
        assertThat(scoreCatalogItem(parsed(tokens = listOf("236l")), fridge, null)).isEqualTo(1)
        assertThat(scoreCatalogItem(parsed(tokens = listOf("litre")), fridge, null)).isEqualTo(2)
    }

    @Test fun decimalTokenStaysWhole() {
        assertThat(scoreCatalogItem(parsed(tokens = listOf("1.5")), item("Voltas 1.5 Ton"), null)).isEqualTo(2)
        assertThat(scoreCatalogItem(parsed(tokens = listOf("1.5")), item("Model 115"), null)).isNull()
    }

    @Test fun presetLabelAndKeyWordsAreSearchable() {
        val it = item("Voltas 1.5 Ton", presetKey = "air_conditioner")
        val q = parsed(tokens = listOf("air", "conditioner"))
        assertThat(scoreCatalogItem(q, it, acPreset())).isEqualTo(4)
        // Key words alone (legacy/no-preset-param path) also match.
        assertThat(scoreCatalogItem(q, it, null)).isEqualTo(4)
    }

    // ---------- score: structured filters ----------

    @Test fun categoryMismatchExcludesEvenWhenTokensMatch() {
        val q = parsed(categoryId = "cat-tv", tokens = listOf("wire"))
        assertThat(scoreCatalogItem(q, item("Copper Wire", categoryId = "cat-wash"), null)).isNull()
    }

    @Test fun structuredOnlyMatchScoresZero() {
        assertThat(scoreCatalogItem(parsed(categoryId = "cat-tv"), item("Anything"), null)).isEqualTo(0)
        assertThat(scoreCatalogItem(parsed(categoryId = "cat-tv"), item("Anything", categoryId = "cat-wash"), null)).isNull()
    }

    @Test fun brandPhraseContainsMatches() {
        val q = parsed(brand = "Blue Star")
        assertThat(scoreCatalogItem(q, item("Cooler", brand = "Blue Star Ltd"), null)).isEqualTo(0)
        assertThat(scoreCatalogItem(q, item("Cooler", brand = "Blue"), null)).isNull()
        assertThat(scoreCatalogItem(q, item("Cooler", brand = null), null)).isNull()
    }

    @Test fun sizeMatchesAttributeOrNamePatterns() {
        val q = parsed(sizeInches = 43)
        val byAttr = item(
            "Big Screen",
            attributes = mapOf("size_in_inches" to PresetAttributeValue.Number(Quantity(43_000))),
        )
        assertThat(scoreCatalogItem(q, byAttr, null)).isEqualTo(0)
        assertThat(scoreCatalogItem(q, item("Big Screen"), null)).isNull()
        assertThat(scoreCatalogItem(q, item("LG TV-43"), null)).isEqualTo(0)
        assertThat(scoreCatalogItem(q, item("Screen", modelNo = "43LM6100"), null)).isEqualTo(0)
    }

    @Test fun tonnageMatchesAttributeOrName() {
        val q = parsed(tonnage = 1.5)
        assertThat(scoreCatalogItem(q, item("Voltas 1.5 Ton"), null)).isEqualTo(0)
        assertThat(scoreCatalogItem(q, item("Voltas 2 Ton"), null)).isNull()
        val byAttr = item(
            "Voltas AC",
            attributes = mapOf("capacity_ton" to PresetAttributeValue.Number(Quantity(1_500))),
        )
        assertThat(scoreCatalogItem(q, byAttr, null)).isEqualTo(0)
    }

    @Test fun starMatchesAttributeOrName() {
        val q = parsed(starRating = 5)
        assertThat(scoreCatalogItem(q, item("Voltas 5 Star"), null)).isEqualTo(0)
        assertThat(scoreCatalogItem(q, item("Voltas 3 Star"), null)).isNull()
        val byAttr = item(
            "Voltas AC",
            attributes = mapOf("star_rating" to PresetAttributeValue.Number(Quantity(5_000))),
        )
        assertThat(scoreCatalogItem(q, byAttr, null)).isEqualTo(0)
    }

    // ---------- badge vs filter (separate definitions, as web) ----------

    @Test fun stockBadgeMatrix() {
        assertThat(stockBadge(-1, 10_000)).isEqualTo(StockBadge.NEGATIVE)
        assertThat(stockBadge(0, 10_000)).isEqualTo(StockBadge.OUT)
        assertThat(stockBadge(1, 10_000)).isEqualTo(StockBadge.LOW)
        assertThat(stockBadge(10_000, 10_000)).isEqualTo(StockBadge.LOW)
        assertThat(stockBadge(10_001, 10_000)).isEqualTo(StockBadge.IN)
        assertThat(stockBadge(5_000, 0)).isEqualTo(StockBadge.IN)
    }

    @Test fun stockStatusFilterMatrix() {
        // Filter definitions app.catalog.tsx:286-288; negative stock only
        // matches ALL (recorded web gap, replicated).
        assertThat(StockStatusFilter.ALL.matches(-5_000, 10_000)).isTrue()
        assertThat(StockStatusFilter.IN_STOCK.matches(15_000, 10_000)).isTrue()
        assertThat(StockStatusFilter.IN_STOCK.matches(10_000, 10_000)).isFalse()
        assertThat(StockStatusFilter.IN_STOCK.matches(-5_000, 10_000)).isFalse()
        assertThat(StockStatusFilter.LOW.matches(5_000, 10_000)).isTrue()
        assertThat(StockStatusFilter.LOW.matches(10_000, 10_000)).isTrue()
        assertThat(StockStatusFilter.LOW.matches(0, 10_000)).isFalse()
        assertThat(StockStatusFilter.LOW.matches(-5_000, 10_000)).isFalse()
        assertThat(StockStatusFilter.OUT.matches(0, 10_000)).isTrue()
        assertThat(StockStatusFilter.OUT.matches(-5_000, 10_000)).isFalse()
        assertThat(StockStatusFilter.OUT.matches(5_000, 10_000)).isFalse()
    }
}
