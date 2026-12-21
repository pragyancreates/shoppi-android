package com.shoppi.data.cloud.sync

import com.shoppi.data.cloud.CloudGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** A transport can return normally (or fail) even after cancellation. Check
 * both paths before a caller can apply a reply or record a retry. The SDK can
 * also drop a session independently of an explicit sign-out. */
internal class LinkedGateway(
    private val remote: CloudGateway,
    private val stillLinked: suspend () -> Boolean,
) : CloudGateway by remote {
    private suspend inline fun <T> checked(call: () -> T): T {
        currentCoroutineContext().ensureActive()
        try {
            return call()
        } finally {
            currentCoroutineContext().ensureActive()
            if (!stillLinked()) throw CancellationException("Sync link expired")
        }
    }

    override suspend fun fetchCompanyById(companyId: String) = checked { remote.fetchCompanyById(companyId) }
    override suspend fun fetchPage(table: String, companyId: String, from: Int, to: Int) =
        checked { remote.fetchPage(table, companyId, from, to) }
    override suspend fun fetchCount(table: String, companyId: String) =
        checked { remote.fetchCount(table, companyId) }
    override suspend fun upsertMaster(table: String, row: JsonObject, expectedVersion: Long?) =
        checked { remote.upsertMaster(table, row, expectedVersion) }
    override suspend fun deleteMasterRow(table: String, id: String, expectedVersion: Long?) =
        checked { remote.deleteMasterRow(table, id, expectedVersion) }
    override suspend fun createInvoiceV2(payload: JsonObject, items: JsonArray, idempotencyKey: String, clientInvoiceId: String) =
        checked { remote.createInvoiceV2(payload, items, idempotencyKey, clientInvoiceId) }
    override suspend fun deleteInvoiceRpc(invoiceId: String) = checked { remote.deleteInvoiceRpc(invoiceId) }
    override suspend fun createReceiptV2(payload: JsonObject, idempotencyKey: String, clientVoucherId: String) =
        checked { remote.createReceiptV2(payload, idempotencyKey, clientVoucherId) }
    override suspend fun deleteReceiptRpc(voucherId: String) = checked { remote.deleteReceiptRpc(voucherId) }
    override suspend fun setOpeningDebt(partyId: String, amountRupees: String, dateIso: String, note: String?) =
        checked { remote.setOpeningDebt(partyId, amountRupees, dateIso, note) }
    override suspend fun createPurchaseOrderV2(payload: JsonObject, items: JsonArray, idempotencyKey: String, clientPoId: String) =
        checked { remote.createPurchaseOrderV2(payload, items, idempotencyKey, clientPoId) }
    override suspend fun updatePurchaseOrderRpc(poId: String, payload: JsonObject, items: JsonArray) =
        checked { remote.updatePurchaseOrderRpc(poId, payload, items) }
    override suspend fun cancelPurchaseOrderRpc(poId: String) = checked { remote.cancelPurchaseOrderRpc(poId) }
    override suspend fun receivePurchaseOrderV2(poId: String, items: JsonArray, idempotencyKey: String, notes: String?, clientReceiptId: String) =
        checked { remote.receivePurchaseOrderV2(poId, items, idempotencyKey, notes, clientReceiptId) }
    override suspend fun recordMovementV2(call: PushPayloads.MovementCall) = checked { remote.recordMovementV2(call) }
    override suspend fun fetchChangeLog(companyId: String, afterSeq: Long, limit: Int) =
        checked { remote.fetchChangeLog(companyId, afterSeq, limit) }
    override suspend fun fetchRowsByIds(table: String, companyId: String, ids: List<String>, idColumn: String) =
        checked { remote.fetchRowsByIds(table, companyId, ids, idColumn) }
    override suspend fun minChangeSeq(companyId: String) = checked { remote.minChangeSeq(companyId) }
    override suspend fun maxChangeSeq(companyId: String) = checked { remote.maxChangeSeq(companyId) }
}
