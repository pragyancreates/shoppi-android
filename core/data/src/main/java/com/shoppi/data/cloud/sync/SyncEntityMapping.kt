package com.shoppi.data.cloud.sync

import com.shoppi.database.dao.SyncOutboxDao

/** Preflight is advisory. Repeat inside the write transaction, reading the live parent
 * as well as the incoming one: moving a child can affect both aggregates. */
internal suspend fun MergeWriter.pullBlocked(
    outbox: SyncOutboxDao,
    table: String,
    id: String,
    incomingParent: String? = null,
    deleting: Boolean = false,
    dirtyKeys: Set<Pair<String, String>>? = null,
): Boolean {
    val key = SyncEntityMapping.keyForTable(table) ?: return false
    suspend fun dirty(type: String, entityId: String) =
        dirtyKeys?.contains(type to entityId) ?: (
            outbox.pendingForEntity(type, entityId).isNotEmpty() ||
                outbox.hasConflict(type, entityId, null)
            )

    if (table == "vouchers" || table == "receipts") {
        return dirty("receipt", id) || dirty("voucher", id)
    }
    if (key.localParentColumn == null) {
        return dirty(key.entityType, id) ||
            (deleting && table == "invoices" && allocatedReceipts(id).any { dirty("receipt", it) })
    }
    val localParent = parentIdOf(table, id)
    return (incomingParent != null && dirty(key.entityType, incomingParent)) ||
        (localParent != null && localParent != incomingParent && dirty(key.entityType, localParent))
}

/**
 * M23 gate-fix wave #3: single source of truth for the outbox `entity_type`
 * used by pending/conflict deferral guards in [SnapshotMerge] and
 * [ChangeLogPull]. Every [Key.entityType] is the exact writer literal stored in
 * `sync_outbox.entity_type` (grep-verified against repository OutboxWriter
 * call sites):
 *
 * | table                          | entityType                      | notes |
 * |--------------------------------|---------------------------------|-------|
 * | companies                      | company                         | own ops |
 * | user_profiles                  | user                            | own ops |
 * | categories                     | category                        | own ops |
 * | company_presets                | company_preset                  | own ops |
 * | company_custom_presets         | company_custom_preset           | own ops |
 * | parties                        | party                           | own ops |
 * | stock_items                    | stock_item                      | own ops |
 * | invoices                       | invoice                         | own ops |
 * | invoice_items                  | invoice                         | no own ops; parent invoice_id |
 * | invoice_item_serial_numbers    | invoice                         | no own ops; parent invoice_id |
 * | vouchers                       | voucher                         | own ops |
 * | receipts                       | receipt                         | local receipt synthesis (id == app-receipt voucher id) |
 * | receipt_allocations            | receipt                         | no own ops; parent receipt_voucher_id == local receipt.id (canonical key) |
 * | purchase_orders                | purchase_order                  | own ops |
 * | purchase_order_items           | purchase_order_item             | own ops |
 * | purchase_order_receipts        | purchase_order_receipt          | own ops |
 * | purchase_order_receipt_items   | purchase_order_receipt_item     | own ops (not a child-only table) |
 * | stock_movements                | stock_movement                  | own ops |
 *
 * Nested child tables without their own outbox ops are keyed on the PARENT
 * entity type AND the parent id (cloud column from the row JSON, local column
 * via [MergeWriter.parentIdOf] for local-only absence-delete candidates), so a
 * pending parent op blocks child updates/deletes while it is outstanding.
 *
 * Allocation keying invariant (Wave #4): local `receipt_allocations.receipt_id`
 * stores the local receipt ENTITY id. Server `receipt_allocations.receipt_voucher_id`
 * is that same id — v2 create_receipt_voucher_v2 is called with
 * clientVoucherId = local receipt id (the RPC returns/uses that voucher id), and
 * M22 import synthesizes local receipts with id = server voucher id. The pending
 * receipt op is also keyed by the local receipt id, so cloud and local parent
 * resolution both match pendingForEntity("receipt", receiptId) directly.
 */
internal object SyncEntityMapping {

    data class Key(
        val entityType: String,
        /** Cloud JSON column holding the parent id, or null when the table owns its ops. */
        val cloudParentColumn: String? = null,
        /** Local Room column holding the parent id, or null when the table owns its ops. */
        val localParentColumn: String? = null,
    )

    fun keyForTable(table: String): Key? = when (table) {
        "companies" -> Key("company")
        "user_profiles" -> Key("user")
        "categories" -> Key("category")
        "company_presets" -> Key("company_preset")
        "company_custom_presets" -> Key("company_custom_preset")
        "parties" -> Key("party")
        "stock_items" -> Key("stock_item")
        "invoices" -> Key("invoice")
        "invoice_items" -> Key("invoice", cloudParentColumn = "invoice_id", localParentColumn = "invoice_id")
        "invoice_item_serial_numbers" ->
            Key("invoice", cloudParentColumn = "invoice_id", localParentColumn = "invoice_id")
        "vouchers" -> Key("voucher")
        "receipts" -> Key("receipt")
        "receipt_allocations" ->
            Key("receipt", cloudParentColumn = "receipt_voucher_id", localParentColumn = "receipt_id")
        "purchase_orders" -> Key("purchase_order")
        "purchase_order_items" -> Key("purchase_order_item")
        "purchase_order_receipts" -> Key("purchase_order_receipt")
        "purchase_order_receipt_items" -> Key("purchase_order_receipt_item")
        "stock_movements" -> Key("stock_movement")
        else -> null
    }
}
