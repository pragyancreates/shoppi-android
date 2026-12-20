package com.shoppi.model.party

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SupplierResolutionTest {

    @Test
    fun `empty and blank values resolve to null without warning`() {
        val suppliers = listOf(SupplierLookupEntry(id = "s1", name = "Acme", isActive = true))
        assertThat(resolveSupplierId(suppliers, "")).isEqualTo(SupplierResolution(id = null, warning = null))
        assertThat(resolveSupplierId(suppliers, "   ")).isEqualTo(SupplierResolution(id = null, warning = null))
    }

    @Test
    fun `exact active match is case and trim insensitive`() {
        val suppliers = listOf(SupplierLookupEntry(id = "s1", name = "Acme Traders", isActive = true))
        assertThat(resolveSupplierId(suppliers, "  acme traders ")).isEqualTo(
            SupplierResolution(id = "s1", warning = null),
        )
    }

    @Test
    fun `inactive only match warns inactive`() {
        val suppliers = listOf(SupplierLookupEntry(id = "s1", name = "Acme", isActive = false))
        assertThat(resolveSupplierId(suppliers, "Acme")).isEqualTo(
            SupplierResolution(
                id = null,
                warning = "Supplier \"Acme\" is inactive. Saving without a supplier.",
            ),
        )
    }

    @Test
    fun `unknown supplier warns not found`() {
        val suppliers = listOf(SupplierLookupEntry(id = "s1", name = "Acme", isActive = true))
        assertThat(resolveSupplierId(suppliers, "  Missing Co ")).isEqualTo(
            SupplierResolution(
                id = null,
                warning = "Supplier \"Missing Co\" was not found. Saving without a supplier.",
            ),
        )
    }

    @Test
    fun `two distinct active suppliers with same name are ambiguous`() {
        val suppliers = listOf(
            SupplierLookupEntry(id = "s1", name = "Acme", isActive = true),
            SupplierLookupEntry(id = "s2", name = "ACME", isActive = true),
        )
        assertThat(resolveSupplierId(suppliers, "Acme")).isEqualTo(
            SupplierResolution(
                id = null,
                warning = "Supplier \"Acme\" is ambiguous (multiple active suppliers share this name). Saving without a supplier.",
            ),
        )
    }

    @Test
    fun `duplicate entries of same active supplier id resolve`() {
        val suppliers = listOf(
            SupplierLookupEntry(id = "s1", name = "Acme", isActive = true),
            SupplierLookupEntry(id = "s1", name = "Acme", isActive = true),
        )
        assertThat(resolveSupplierId(suppliers, "Acme")).isEqualTo(
            SupplierResolution(id = "s1", warning = null),
        )
    }
}