package com.shoppi.model.gst

/**
 * "Name (code)" only when the stored place-of-supply name resolves to the
 * stored code; a non-canonical or mismatched name prints without a code.
 * A blank name resolves to the canonical name for the stored code.
 *
 * Port of web `invoice-tax-view.ts` `formatPlaceOfSupply`.
 */
fun formatPlaceOfSupply(placeOfSupplyName: String, placeOfSupplyCode: String): String {
    val raw = placeOfSupplyName.trim()
    val state = if (placeOfSupplyCode.isNotEmpty()) {
        IndianStates.stateForCode(placeOfSupplyCode)
    } else {
        null
    }
    if (raw.isEmpty()) return state?.let { "${it.name} (${it.code})" } ?: ""
    if (state != null && IndianStates.codeForState(raw) == state.code) {
        return "$raw (${state.code})"
    }
    return raw
}
