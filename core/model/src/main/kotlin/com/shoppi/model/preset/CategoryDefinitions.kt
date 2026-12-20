package com.shoppi.model.preset

/**
 * One row of the global category taxonomy, mirroring web
 * CategoryDefinition (src/lib/presets/types.ts:48-53).
 */
data class CategoryDefinition(
    val slug: String,
    val name: String,
    val aliases: List<String>,
    val sortOrder: Int,
)

/**
 * The global catalog taxonomy verbatim (web
 * src/lib/presets/categories.ts:11-114, 17 rows). Onboarding and preset
 * enablement copy only the categories a company references (plus
 * [UNCATEGORIZED_SLUG]) into the company categories table; Android stores
 * only slug+name per company row (no aliases/sort_order columns — see
 * CategoryEntity), so aliases/sortOrder are carried here for search parity
 * in later tasks, not persisted by the seeder.
 *
 * This extraction was expected from Task 1 but did not land there; Task 3
 * adds it verbatim so the seeder has a single source.
 */
object CategoryDefinitions {

    const val UNCATEGORIZED_SLUG = "uncategorized"

    val ALL: List<CategoryDefinition> = listOf(
        CategoryDefinition("televisions", "Televisions", listOf("tv", "television", "led tv", "smart tv", "oled"), 10),
        CategoryDefinition("refrigeration", "Refrigeration", listOf("fridge", "refrigerator", "deep fridge", "freezer", "visi cooler"), 20),
        CategoryDefinition("air-conditioners", "Air Conditioners", listOf("ac", "air conditioner", "split ac", "window ac", "cooling"), 30),
        CategoryDefinition("washing-machines", "Washing Machines", listOf("washing machine", "washer", "top load", "front load"), 40),
        CategoryDefinition("kitchen-appliances", "Kitchen Appliances", listOf("mixer", "grinder", "cooker", "oven", "kitchen", "induction"), 50),
        CategoryDefinition("fans-air-treatment", "Fans & Air", listOf("fan", "cooler", "air cooler", "chimney", "exhaust"), 60),
        CategoryDefinition("small-appliances", "Small Appliances", listOf("iron", "kettle", "geyser", "heater", "vacuum", "trimmer"), 70),
        CategoryDefinition("power-electrical", "Power & Electrical", listOf("inverter", "battery", "stabilizer", "wire", "light", "bulb", "led light", "switch", "mcb"), 80),
        CategoryDefinition("mobile-computing", "Mobile & Computing", listOf("mobile", "phone", "laptop", "computer", "tablet", "printer"), 90),
        CategoryDefinition("audio-video", "Audio & Video", listOf("speaker", "sound bar", "home theatre", "dvd", "audio"), 100),
        CategoryDefinition("furniture-other", "Furniture & Other", listOf("trolley", "stand", "furniture", "rack"), 110),
        CategoryDefinition("services-consumables", "Services", listOf("gas", "installation", "packing", "service", "repair", "consumable"), 120),
        CategoryDefinition("commercial-equipment", "Commercial Equipment", listOf("machinery", "machine", "commercial", "industrial"), 130),
        CategoryDefinition("grocery-staples", "Grocery & Staples", listOf("grocery", "kirana", "staples", "rice", "atta", "dal", "oil", "masala", "snacks"), 140),
        CategoryDefinition("pharmacy-wellness", "Pharmacy & Wellness", listOf("pharmacy", "medicine", "medical", "tablet", "syrup", "wellness", "health"), 150),
        CategoryDefinition("stationery-office", "Stationery & Office", listOf("stationery", "pen", "pencil", "notebook", "office", "school", "paper"), 160),
        CategoryDefinition(UNCATEGORIZED_SLUG, "Uncategorized", listOf("other", "general", "misc"), 999),
    )

    fun definitionForSlug(slug: String): CategoryDefinition? = ALL.firstOrNull { it.slug == slug }
}

/** Web CATEGORY_DEFINITIONS alias (src/lib/presets/categories.ts:11). */
val CATEGORY_DEFINITIONS: List<CategoryDefinition> = CategoryDefinitions.ALL