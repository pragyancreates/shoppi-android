package com.shoppi.model.gst

/**
 * Shop type picked during onboarding. Keys and labels mirror the web
 * registry verbatim (src/lib/presets/shop-types.ts SHOP_TYPES): the
 * storage value is the web key, so a company row created on either
 * platform reads the same. A shop type is only a starting suggestion;
 * it never limits later additions.
 *
 * Unknown or missing storage values fall back to [MIXED], mirroring the
 * web recorded-type fallback (src/lib/onboarding-steps.ts
 * shopTypeToRecord: selected ?? existing ?? "mixed").
 */
enum class ShopType(val storageValue: String, val label: String) {
    ELECTRONICS("electronics", "Electronics & Electrical"),
    GROCERY("grocery", "Grocery / Kirana"),
    PHARMACY("pharmacy", "Pharmacy"),
    STATIONERY("stationery", "Stationery"),
    MIXED("mixed", "Mixed / Custom"),
    ;

    companion object {
        fun fromStorage(value: String?): ShopType =
            entries.firstOrNull { it.storageValue == value } ?: MIXED
    }
}
