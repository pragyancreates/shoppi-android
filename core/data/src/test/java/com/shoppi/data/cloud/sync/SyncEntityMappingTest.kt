package com.shoppi.data.cloud.sync

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Wave #3 regression pin: the snapshot/delta deferral guard must use the ACTUAL
 * outbox entity_type literals repository writers store (and parent entity types
 * for nested-child tables). Divergent copies of this mapping caused repair to
 * hard-delete local-only stock_movement / purchase_order_item rows.
 */
class SyncEntityMappingTest {

    @Test
    fun `every table maps to its writer entity type literal`() {
        val expected = mapOf(
            "companies" to "company",
            "user_profiles" to "user",
            "categories" to "category",
            "company_presets" to "company_preset",
            "company_custom_presets" to "company_custom_preset",
            "parties" to "party",
            "stock_items" to "stock_item",
            "invoices" to "invoice",
            "invoice_items" to "invoice",
            "invoice_item_serial_numbers" to "invoice",
            "vouchers" to "voucher",
            "receipts" to "receipt",
            "receipt_allocations" to "receipt",
            "purchase_orders" to "purchase_order",
            "purchase_order_items" to "purchase_order_item",
            "purchase_order_receipts" to "purchase_order_receipt",
            "purchase_order_receipt_items" to "purchase_order_receipt_item",
            "stock_movements" to "stock_movement",
        )
        expected.forEach { (table, entityType) ->
            assertThat(SyncEntityMapping.keyForTable(table)?.entityType).isEqualTo(entityType)
        }
        assertThat(SyncEntityMapping.keyForTable("unknown")).isNull()
    }

    @Test
    fun `nested child tables resolve their parent id for deferral`() {
        val line = SyncEntityMapping.keyForTable("invoice_items")!!
        assertThat(line.entityType).isEqualTo("invoice")
        assertThat(line.cloudParentColumn).isEqualTo("invoice_id")
        assertThat(line.localParentColumn).isEqualTo("invoice_id")

        val serial = SyncEntityMapping.keyForTable("invoice_item_serial_numbers")!!
        assertThat(serial.entityType).isEqualTo("invoice")
        assertThat(serial.cloudParentColumn).isEqualTo("invoice_id")

        val allocation = SyncEntityMapping.keyForTable("receipt_allocations")!!
        assertThat(allocation.entityType).isEqualTo("receipt")
        assertThat(allocation.cloudParentColumn).isEqualTo("receipt_voucher_id")
        assertThat(allocation.localParentColumn).isEqualTo("receipt_id")

        // Own-op tables must not be treated as nested children.
        assertThat(SyncEntityMapping.keyForTable("stock_movements")!!.cloudParentColumn).isNull()
        assertThat(SyncEntityMapping.keyForTable("purchase_order_items")!!.localParentColumn).isNull()
        assertThat(SyncEntityMapping.keyForTable("purchase_order_receipt_items")!!.cloudParentColumn).isNull()
    }
}
