package com.shoppi.feature.catalog.form

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.party.SupplierLookupEntry
import org.junit.Test

/**
 * Pure picker-option pins mirroring web SupplierSelect.tsx exactly:
 * "No supplier" first, active suppliers name-asc, then the unmatched
 * stored id as "Previous supplier", then the current inactive supplier
 * labelled "(inactive)". Inactive non-selected suppliers never offered.
 */
class SupplierPickerTest {

    private fun entry(id: String, name: String, isActive: Boolean = true) =
        SupplierLookupEntry(id = id, name = name, isActive = isActive)

    private fun triples(options: List<SupplierPickerOption>) =
        options.map { Triple(it.rawValue, it.label, it.supplierId) }

    @Test
    fun noSuppliersAndNoSelectionOffersOnlyNoSupplier() {
        assertThat(triples(supplierPickerOptions(emptyList(), null)))
            .containsExactly(Triple("", "No supplier", null))
    }

    @Test
    fun activeSuppliersAreNameAscendingAndInactiveNonSelectedHidden() {
        val suppliers = listOf(
            entry("sup-zeta", "Zeta Traders"),
            entry("sup-old", "Old Partner", isActive = false),
            entry("sup-alpha", "Alpha Supplies"),
        )
        assertThat(triples(supplierPickerOptions(suppliers, null))).containsExactly(
            Triple("", "No supplier", null),
            Triple("sup-alpha", "Alpha Supplies", "sup-alpha"),
            Triple("sup-zeta", "Zeta Traders", "sup-zeta"),
        ).inOrder()
    }

    @Test
    fun selectedActiveSupplierAddsNoExtraOption() {
        val suppliers = listOf(entry("sup-alpha", "Alpha Supplies"))
        assertThat(triples(supplierPickerOptions(suppliers, "sup-alpha"))).containsExactly(
            Triple("", "No supplier", null),
            Triple("sup-alpha", "Alpha Supplies", "sup-alpha"),
        ).inOrder()
    }

    @Test
    fun selectedInactiveSupplierIsOfferedLabelledInactiveAtEnd() {
        val suppliers = listOf(
            entry("sup-alpha", "Alpha Supplies"),
            entry("sup-old", "Old Partner", isActive = false),
        )
        assertThat(triples(supplierPickerOptions(suppliers, "sup-old"))).containsExactly(
            Triple("", "No supplier", null),
            Triple("sup-alpha", "Alpha Supplies", "sup-alpha"),
            Triple("sup-old", "Old Partner (inactive)", "sup-old"),
        ).inOrder()
    }

    @Test
    fun unmatchedStoredIdShowsAsPreviousSupplierAfterActives() {
        val suppliers = listOf(entry("sup-alpha", "Alpha Supplies"))
        assertThat(triples(supplierPickerOptions(suppliers, "sup-gone"))).containsExactly(
            Triple("", "No supplier", null),
            Triple("sup-alpha", "Alpha Supplies", "sup-alpha"),
            Triple("sup-gone", "Previous supplier", "sup-gone"),
        ).inOrder()
    }
}
