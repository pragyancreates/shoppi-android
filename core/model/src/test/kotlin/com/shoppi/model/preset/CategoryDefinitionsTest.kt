package com.shoppi.model.preset

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CategoryDefinitionsTest {

    @Test
    fun definitionsMatchWebRegistryVerbatim() {
        // Web src/lib/presets/categories.ts:11-114 (17 rows).
        assertThat(CategoryDefinitions.ALL).hasSize(17)
        assertThat(CategoryDefinitions.ALL.map { it.slug }).containsExactly(
            "televisions", "refrigeration", "air-conditioners", "washing-machines",
            "kitchen-appliances", "fans-air-treatment", "small-appliances",
            "power-electrical", "mobile-computing", "audio-video", "furniture-other",
            "services-consumables", "commercial-equipment", "grocery-staples",
            "pharmacy-wellness", "stationery-office", "uncategorized",
        ).inOrder()
        assertThat(CategoryDefinitions.definitionForSlug("televisions")?.name).isEqualTo("Televisions")
        assertThat(CategoryDefinitions.definitionForSlug("uncategorized")?.name).isEqualTo("Uncategorized")
        assertThat(CategoryDefinitions.UNCATEGORIZED_SLUG).isEqualTo("uncategorized")
        assertThat(CategoryDefinitions.definitionForSlug("no-such-slug")).isNull()
    }
}