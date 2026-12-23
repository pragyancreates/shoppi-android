package com.shoppi.data.cloud.sync

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.CloudCompanySnapshot
import com.shoppi.data.cloud.CloudGateway
import com.shoppi.data.cloud.CloudProfile
import com.shoppi.data.cloud.GatewayAuthResult
import com.shoppi.data.cloud.SyncChange
import com.shoppi.data.sync.SyncStateKeys
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.dao.SyncStateDao
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.InvoiceSerialEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.PurchaseOrderReceiptEntity
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.SyncStateEntity
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.data.voucher.VoucherIds
import com.shoppi.data.voucher.MovementIds
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonNull
import org.junit.Test
import java.util.UUID

/** M23 Task 6 JVM financial-push tests: strict fake gateway, hand DAOs/readers. */
class FinancialPushTest {
    private val now = 1_800_000_000_000L
    private val link = "cloud-company-1"

    private data class Call(val method: String, val args: Map<String, String?>) {
        fun arg(key: String): String? = args[key]
    }

    private class Outbox : SyncOutboxDao {
        override suspend fun countConflicts() = conflicts().size
        override suspend fun hasConflict(type: String, id: String, company: String?) =
            conflicts().any { it.entityType == type && it.entityId == id && (company == null || it.companyId == company) }
        override suspend fun scanPage(after: Long, through: Long, now: Long, limit: Int, type: String?, company: String?) =
            fakePage(after, through, now, limit, type, company)
        val rows = mutableListOf<SyncOutboxEntity>()
        var seq = 0
        override suspend fun insertAll(rows: List<SyncOutboxEntity>) { rows.forEach { insert(it) } }

        override suspend fun insert(entry: SyncOutboxEntity) { rows.add(entry.copy(createdAt = (++seq).toLong())) }
        override suspend fun pending(limit: Int) = rows.filter { it.status == "PENDING" }.take(limit)
        override suspend fun updateStatus(opId: String, status: String, error: String?) {
            val i = rows.indexOfFirst { it.opId == opId }
            if (i >= 0) rows[i] = rows[i].copy(status = status, error = error)
        }
        override suspend fun due(nowMillis: Long, limit: Int) = rows
            .filter { it.status == "PENDING" || (it.status == "FAILED" && it.nextAttemptAt <= nowMillis) }
            .sortedBy { it.createdAt }.take(limit)
        override suspend fun ack(opIds: List<String>) { rows.removeAll { it.opId in opIds } }
        override suspend fun markFailed(opId: String, attempt: Int, nextAttemptAt: Long, error: String) {
            val i = rows.indexOfFirst { it.opId == opId }
            if (i >= 0) rows[i] = rows[i].copy(status = "FAILED", attemptCount = attempt, nextAttemptAt = nextAttemptAt, error = error)
        }
        override suspend fun markConflict(opId: String, error: String) {
            val i = rows.indexOfFirst { it.opId == opId }
            if (i >= 0) rows[i] = rows[i].copy(status = "CONFLICT", error = error)
        }
        override suspend fun pendingForEntity(entityType: String, entityId: String) =
            rows.filter { it.entityType == entityType && it.entityId == entityId && it.status in setOf("PENDING", "FAILED") }
        override suspend fun allNonTerminalForType(entityType: String, limit: Int) =
            rows.filter { it.entityType == entityType && it.status in setOf("PENDING", "FAILED", "CONFLICT") }
                .sortedBy { it.createdAt }.take(limit)
        override suspend fun countPending() = rows.count { it.status in setOf("PENDING", "FAILED") }
        override suspend fun conflicts() = rows.filter { it.status == "CONFLICT" }
        override suspend fun stampNullCompany(companyId: String): Int {
            var n = 0
            rows.replaceAll { i ->
                if (i.companyId == null) { n++; i.copy(companyId = companyId) } else i
            }
            return n
        }
    }

    private class State : SyncStateDao {
        val rows = mutableMapOf<String, SyncStateEntity>()
        override suspend fun getByKey(key: String) = rows[key]
        override suspend fun put(state: SyncStateEntity) { rows[state.key] = state }
        override suspend fun deleteByKey(key: String) { rows.remove(key) }
        fun link() {
            rows["cloud_company_id"] = SyncStateEntity("cloud_company_id", "cloud-company-1", 1L)
            rows[SyncStateKeys.SYNC_CURSOR_SEQ] = SyncStateEntity(SyncStateKeys.SYNC_CURSOR_SEQ, "0", 1L)
        }
    }

    /** Live-shaped SDK failure: PostgREST throws this for a bad column/filter. */
    private class PostgrestRestException(message: String) : RuntimeException(message)

    /** Strict: any unscripted write throws instead of silently succeeding. */
    private class Gateway : CloudGateway {
        val calls = mutableListOf<Call>()
        private val queued = mutableMapOf<String, MutableList<RpcOutcome>>()
        var rowsFor: (String, String, List<String>, String) -> List<JsonObject> = { _, _, _, _ -> emptyList() }
        fun script(method: String, vararg outcomes: RpcOutcome) {
            queued.getOrPut(method) { mutableListOf() }.addAll(outcomes)
        }
        private fun add(method: String, vararg args: Pair<String, String?>) {
            calls.add(Call(method, args.toMap()))
        }
        private fun verdict(method: String): RpcOutcome =
            queued[method]?.let { if (it.isNotEmpty()) it.removeAt(0) else null }
                ?: throw IllegalStateException("Unscripted gateway call: $method")

        override suspend fun signInWithPassword(email: String, password: String) = GatewayAuthResult.InvalidCredentials
        override suspend fun signInWithGoogleIdToken(idToken: String) = GatewayAuthResult.InvalidCredentials
        override suspend fun fetchProfileAndCompany(authUserId: String): Pair<CloudProfile?, CloudCompanySnapshot?> = null to null
        override suspend fun isMaintenanceMode() = false
        override suspend fun currentUserEmail(): String? = null
        override suspend fun revokeSession() = Unit
        override suspend fun fetchCompanyById(companyId: String): JsonObject? = null
        override suspend fun fetchPage(table: String, companyId: String, from: Int, to: Int) = emptyList<JsonObject>()
        override suspend fun fetchCount(table: String, companyId: String) = 0

        override suspend fun upsertMaster(table: String, row: JsonObject, expectedVersion: Long?): RpcOutcome {
            add("upsertMaster", "table" to table, "row" to row.toString(), "expected" to expectedVersion?.toString())
            return verdict("upsertMaster")
        }
        override suspend fun deleteMasterRow(table: String, id: String, expectedVersion: Long?) = verdict("deleteMasterRow")
        override suspend fun createInvoiceV2(payload: JsonObject, items: JsonArray, idempotencyKey: String, clientInvoiceId: String): RpcOutcome {
            add("createInvoiceV2", "key" to idempotencyKey, "clientId" to clientInvoiceId,
                "items" to items.toString(), "payload" to payload.toString())
            return verdict("createInvoiceV2")
        }
        override suspend fun deleteInvoiceRpc(invoiceId: String): RpcOutcome { add("deleteInvoiceRpc", "id" to invoiceId); return verdict("deleteInvoiceRpc") }
        override suspend fun createReceiptV2(payload: JsonObject, idempotencyKey: String, clientVoucherId: String): RpcOutcome {
            add("createReceiptV2", "key" to idempotencyKey, "clientId" to clientVoucherId); return verdict("createReceiptV2")
        }
        override suspend fun deleteReceiptRpc(voucherId: String): RpcOutcome { add("deleteReceiptRpc", "id" to voucherId); return verdict("deleteReceiptRpc") }
        override suspend fun setOpeningDebt(partyId: String, amountRupees: String, dateIso: String, note: String?) = verdict("setOpeningDebt")
        override suspend fun createPurchaseOrderV2(payload: JsonObject, items: JsonArray, idempotencyKey: String, clientPoId: String): RpcOutcome {
            add("createPurchaseOrderV2", "key" to idempotencyKey, "clientId" to clientPoId); return verdict("createPurchaseOrderV2")
        }
        override suspend fun updatePurchaseOrderRpc(poId: String, payload: JsonObject, items: JsonArray): RpcOutcome {
            add("updatePurchaseOrderRpc", "id" to poId, "payload" to payload.toString(), "items" to items.toString())
            return verdict("updatePurchaseOrderRpc")
        }
        override suspend fun cancelPurchaseOrderRpc(poId: String): RpcOutcome { add("cancelPurchaseOrderRpc", "id" to poId); return verdict("cancelPurchaseOrderRpc") }
        override suspend fun receivePurchaseOrderV2(poId: String, items: JsonArray, idempotencyKey: String, notes: String?, clientReceiptId: String): RpcOutcome {
            add("receivePurchaseOrderV2", "id" to poId, "clientId" to clientReceiptId); return verdict("receivePurchaseOrderV2")
        }
        override suspend fun recordMovementV2(call: PushPayloads.MovementCall): RpcOutcome {
            add("recordMovementV2", "ref" to call.clientRef, "itemId" to call.itemId, "mid" to (call.clientMovementId ?: ""))
            return verdict("recordMovementV2")
        }
        var changes = emptyList<SyncChange>()
        override suspend fun fetchChangeLog(companyId: String, afterSeq: Long, limit: Int) = changes
        override suspend fun fetchRowsByIds(table: String, companyId: String, ids: List<String>, idColumn: String): List<JsonObject> {
            add("fetchRowsByIds", "table" to table, "ids" to ids.joinToString(","), "idColumn" to idColumn)
            return rowsFor(table, companyId, ids, idColumn)
        }
        override suspend fun minChangeSeq(companyId: String): Long? = null
        override suspend fun maxChangeSeq(companyId: String): Long = 0L
    }

    private class Reader : MasterEntityReader, FinancialEntityReader {
        val items = mutableMapOf<String, StockItemEntity>()
        val parties = mutableMapOf<String, PartyEntity>()
        val invoices = mutableMapOf<String, InvoiceEntity>()
        val lines = mutableMapOf<String, List<InvoiceLineEntity>>()
        val serials = mutableMapOf<String, List<InvoiceSerialEntity>>()
        val receipts = mutableMapOf<String, ReceiptEntity>()
        val allocations = mutableMapOf<String, List<ReceiptAllocationEntity>>()
        val pos = mutableMapOf<String, PurchaseOrderEntity>()
        val poItems = mutableMapOf<String, List<PurchaseOrderItemEntity>>()
        val poReceipts = mutableMapOf<String, PurchaseOrderReceiptEntity>()
        val poReceiptItems = mutableMapOf<String, List<PurchaseOrderReceiptItemEntity>>()
        val movements = mutableMapOf<String, StockMovementEntity>()
        override suspend fun company(id: String) = null
        override suspend fun category(id: String): CategoryEntity? = null
        override suspend fun party(id: String) = parties[id]
        override suspend fun stockItem(id: String) = items[id]
        override suspend fun companyPreset(companyId: String, presetKey: String): CompanyPresetEntity? = null
        override suspend fun customPreset(id: String): CompanyCustomPresetEntity? = null
        override suspend fun user(id: String): LocalUserEntity? = null
        override suspend fun invoice(id: String) = invoices[id]
        override suspend fun invoiceLines(invoiceId: String) = lines[invoiceId].orEmpty()
        override suspend fun invoiceSerials(invoiceId: String) = serials[invoiceId].orEmpty()
        override suspend fun receipt(id: String) = receipts[id]
        override suspend fun allocationsForReceipt(receiptId: String) = allocations[receiptId].orEmpty()
        override suspend fun purchaseOrder(id: String) = pos[id]
        override suspend fun poItems(poId: String) = poItems[poId].orEmpty()
        override suspend fun poReceipt(receiptId: String) = poReceipts[receiptId]
        override suspend fun poReceiptItems(receiptId: String) = poReceiptItems[receiptId].orEmpty()
        override suspend fun stockMovement(id: String) = movements[id]
    }

    private class Writer : FinancialEntityWriter {
        val restamps = mutableListOf<String>()
        var replaced: List<ReceiptAllocationEntity> = emptyList()
        override suspend fun restampReceiptNumber(companyId: String, receiptId: String, number: String) {
            restamps += "receipt:$receiptId:$number"
        }
        override suspend fun restampPoNumber(companyId: String, poId: String, number: String) {
            restamps += "po:$poId:$number"
        }
        override suspend fun restampPoReceiptNumber(companyId: String, receiptId: String, number: Int) {
            restamps += "poreceipt:$receiptId:$number"
        }
        override suspend fun replaceAllocations(companyId: String, receiptId: String, rows: List<ReceiptAllocationEntity>) {
            replaced = rows
        }
        val upsertedVouchers = mutableListOf<VoucherEntity>()
        val deletedVouchers = mutableListOf<String>()
        val repointed = mutableListOf<String>()
        override suspend fun upsertVoucher(voucher: VoucherEntity) { upsertedVouchers += voucher }
        override suspend fun deleteVoucher(companyId: String, voucherId: String) { deletedVouchers += voucherId }
        override suspend fun repointInvoiceVoucher(companyId: String, invoiceId: String, voucherId: String) {
            repointed += "invoice:$invoiceId:$voucherId"
        }
        override suspend fun repointReceiptVoucher(companyId: String, receiptId: String, voucherId: String) {
            repointed += "receipt:$receiptId:$voucherId"
        }
        override suspend fun repointPurchaseOrderReceiptVoucher(companyId: String, receiptId: String, voucherId: String) {
            repointed += "poreceipt:$receiptId:$voucherId"
        }
        override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
    }

    private fun engine(outbox: Outbox, state: State, gw: Gateway, reader: Reader, writer: Writer,
                       merge: MergeWriter = NoopMergeWriter) = SyncEngine(
        outboxDao = outbox, syncStateDao = state, gateway = gw, entityReader = reader,
        hasSession = { true }, clock = object : Clock { override fun nowMillis() = now },
        financialReader = reader, financialWriter = writer, mergeWriter = merge,
        hasLocalBusinessRows = { false },
    )

    private fun op(
        entityType: String, entityId: String, opType: String = "UPSERT", base: Long? = null,
        id: String = UUID.randomUUID().toString(), payload: String = "{}", stamp: String? = link,
    ) = SyncOutboxEntity(opId = id, entityType = entityType, entityId = entityId, opType = opType,
        payloadJson = payload, baseRowVersion = base, createdAt = 1L, status = "PENDING", error = null,
        companyId = stamp)

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject
    private fun applied(body: JsonObject = obj("""{"success":true}""")) = RpcOutcome.Applied(body)
    private fun duplicate(body: JsonObject = obj("""{"success":true,"duplicate":true}""")) = RpcOutcome.Duplicate(body)
    private fun rejected(msg: String) = RpcOutcome.Rejected(msg)

    // ---------- entity factories ----------
    private fun item(id: String = "i1", stockMilli: Long = 7_000L) = StockItemEntity(
        id = id, companyId = link, sku = "SKU-$id", barcode = null, barcodeKey = null, name = "Widget",
        brand = null, modelNo = null, categoryId = "cat1", sourceName = "manual", hsnSac = null,
        gstRateBp = 1800L, unit = "pcs", currentStockMilli = stockMilli, reorderPointMilli = 1000L,
        costPricePaise = 10000L, sellingPricePaise = 15000L, supplierId = null, status = "active",
        isStockTracked = true, attributesJson = "{}", presetKey = null, modelNoNotApplicable = false,
        needsReview = false, tallyGuid = null, createdAt = 1L, updatedAt = 1L, rowVersion = 3L, deletedAt = null,
    )
    private fun party(id: String = "p1") = PartyEntity(
        id = id, companyId = link, name = "Acme", nameKey = "acme", partyType = "customer", parentGroup = "",
        balanceType = "debit", phone = null, phoneNormalized = null, email = null, address = null, city = null,
        state = null, stateCode = null, gstin = null, openingBalancePaise = 0L, openingBalanceDate = null,
        openingBalanceNote = null, currentBalancePaise = 0L, contactPerson = null, notes = null, leadTimeDays = null,
        paymentTerms = null, minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun invoice(id: String = "inv1", no: String = "INV-1", paid: Long = 0L, total: Long = 30_000L) = InvoiceEntity(
        id = id, companyId = link, invoiceNo = no, invoiceDate = "2026-01-15", buyerName = "Acme",
        buyerNameKey = "acme", buyerContact = null, buyerAddress = null, buyerGstin = null, buyerState = null,
        buyerStateCode = null, placeOfSupply = null, placeOfSupplyCode = null, paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = total, cgstTotalPaise = 0L, sgstTotalPaise = 0L, igstTotalPaise = 0L,
        grandTotalPaise = total, roundOffPaise = 0L, amountPaidPaise = paid, partyId = "p1", sellerName = "Shop",
        sellerGstin = null, sellerAddressLine1 = null, sellerAddressLine2 = null, sellerCity = null, sellerState = null,
        sellerStateCode = null, sellerPincode = null, sellerPhone = null, sellerEmail = null, sellerBankName = null,
        sellerBankAccountHolder = null, sellerBankAccountNumber = null, sellerBankBranch = null, sellerBankIfsc = null,
        voucherId = VoucherIds.voucherIdForSales(id), idempotencyKey = "idem-$id", payloadFingerprint = "fp",
        source = "app", createdAt = 1L, updatedAt = 1L, rowVersion = 2L, deletedAt = null,
    )
    private fun line(id: String, invId: String, itemId: String = "i1", qty: Long = 3_000L) = InvoiceLineEntity(
        id = id, companyId = link, invoiceId = invId, itemId = itemId, position = 1, description = "Widget",
        modelNo = null, hsnSac = null, quantityMilli = qty, unit = "pcs", rateInclusivePaise = 10_000L,
        gstRatePercent = 0, discountBps = 0, taxableAmountPaise = 30_000L, cgstAmountPaise = 0L,
        sgstAmountPaise = 0L, igstAmountPaise = 0L, lineTotalPaise = 30_000L, serialNo = "", isStockTracked = true,
        serviceNote = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun movement(id: String, itemId: String, type: String, delta: Long, refType: String?, refId: String?) = StockMovementEntity(
        id = id, companyId = link, itemId = itemId, movementType = type, quantityDeltaMilli = delta,
        referenceType = refType, referenceId = refId, referenceNo = null, notes = null, performedBy = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun movementPayload(m: StockMovementEntity) = buildJsonObject {
        put("id", JsonPrimitive(m.id)); put("itemId", m.itemId?.let(::JsonPrimitive) ?: JsonNull)
        put("movementType", JsonPrimitive(m.movementType)); put("quantityDeltaMilli", JsonPrimitive(m.quantityDeltaMilli))
        if (m.referenceType != null) put("referenceType", JsonPrimitive(m.referenceType)) else put("referenceType", JsonNull)
        if (m.referenceId != null) put("referenceId", JsonPrimitive(m.referenceId)) else put("referenceId", JsonNull)
    }.toString()
    private fun receipt(
        id: String = "r1",
        no: String = "RCPT-1",
        voucherId: String? = VoucherIds.voucherIdForReceipt(id),
    ) = ReceiptEntity(
        id = id, companyId = link, receiptNo = no, receiptDate = "2026-01-16", partyId = "p1", partyName = "Acme",
        partyPhone = null, amountPaise = 5_000L, paymentMode = "Cash", note = null, idempotencyKey = "idem-$id",
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null, voucherId = voucherId,
    )
    private fun allocation(id: String, receiptId: String, invoiceId: String, paise: Long) = ReceiptAllocationEntity(
        id = id, companyId = link, receiptId = receiptId, invoiceId = invoiceId, allocationType = "invoice",
        invoiceNo = "INV-1", amountPaise = paise, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun po(id: String = "po1", no: String = "PO-1", status: String = "submitted") = PurchaseOrderEntity(
        id = id, companyId = link, poNumber = no, idempotencyKey = "idem-$id", supplierId = "p1", supplierName = "Acme",
        status = status, expectedDeliveryDate = null, notes = null, totalCostPaise = 10_000L, receivedAt = null,
        cancelledAt = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun poItem(id: String, poId: String, itemId: String = "i1", qty: Long = 2_000L) = PurchaseOrderItemEntity(
        id = id, companyId = link, purchaseOrderId = poId, itemId = itemId, itemName = "Widget", sku = null,
        modelNo = null, quantityOrderedMilli = qty, quantityReceivedMilli = 0L, unitCostPaise = 10_000L,
        lineTotalPaise = 20_000L, removedAt = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun poReceipt(id: String, poId: String, number: Int = 1) = PurchaseOrderReceiptEntity(
        id = id, companyId = link, purchaseOrderId = poId, receiptNumber = number, voucherId = "v-po-$id",
        idempotencyKey = "idem-$id", totalAmountPaise = 10_000L, notes = "first", createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )
    private fun poReceiptItem(id: String, receiptId: String, poItemId: String, qty: Long = 2_000L) = PurchaseOrderReceiptItemEntity(
        id = id, companyId = link, receiptId = receiptId, purchaseOrderItemId = poItemId, quantityMilli = qty,
        unitCostPaise = 10_000L, lineTotalPaise = 20_000L, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    // ---------- tests ----------
    @Test fun `501 sales restore opening stock before the first upload and converge`(): Unit = runBlocking {
        val outbox = Outbox()
        val reader = Reader()
        val gateway = Gateway()
        reader.items["i1"] = item(stockMilli = 7_000L)
        outbox.rows += op("stock_item", "i1", base = 1L)
        outbox.rows += op("stock_movement", "foreign", stamp = "elsewhere")
        repeat(501) { index ->
            val id = "sale-$index"
            reader.invoices[id] = invoice(id, "INV-$index")
            reader.lines[id] = listOf(line("line-$index", id, qty = 1_000L))
            val movement = movement("move-$index", "i1", "sale", -1_000L, "invoice", id)
            outbox.rows += op("invoice", id)
            outbox.rows += op("stock_movement", movement.id, payload = movementPayload(movement))
        }
        gateway.script("upsertMaster", applied())
        gateway.script("createInvoiceV2", *Array(501) { applied() })
        val engine = engine(outbox, State().also { it.link() }, gateway, reader, Writer())
        assertThat(engine.runPushOnly().acked).isEqualTo(1003)
        val opening = obj(gateway.calls.first().arg("row")!!)["current_stock"]
        assertThat(opening).isEqualTo(JsonPrimitive("508.000"))
        val sales = gateway.calls.filter { it.method == "createInvoiceV2" }
        assertThat(sales.map { it.arg("clientId") }.toSet()).hasSize(501)
        val sold = sales.sumOf {
            val lines = Json.parseToJsonElement(it.arg("items")!!) as JsonArray
            ((lines.single() as JsonObject)["quantity"] as JsonPrimitive).content.toBigDecimal()
        }
        assertThat((opening as JsonPrimitive).content.toBigDecimal() - sold).isEqualTo("7.000".toBigDecimal())
        assertThat(outbox.rows.single().entityId).isEqualTo("foreign")
        assertThat(engine.runPushOnly().acked).isEqualTo(0)
    }

    @Test fun `500 inert vouchers do not hide a retry behind them`(): Unit = runBlocking {
        val outbox = Outbox()
        repeat(500) { outbox.rows += op("voucher", "inert-$it") }
        outbox.rows += op("party", "later").copy(status = "FAILED", nextAttemptAt = now + 1)
        outbox.rows += op("party", "p1").copy(status = "FAILED", nextAttemptAt = now)
        val gateway = Gateway().apply { script("upsertMaster", applied()) }
        val reader = Reader().apply { parties["p1"] = party() }
        val report = engine(outbox, State().also { it.link() }, gateway, reader, Writer()).runPushOnly()
        assertThat(report.acked).isEqualTo(1)
        assertThat(gateway.calls.single().arg("table")).isEqualTo("parties")
        assertThat(outbox.rows).hasSize(501)
        assertThat(outbox.rows.last().entityId).isEqualTo("later")
    }

    @Test
    fun `invoice create pushes party then adjusted item before RPC and supersedes movement and voucher`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.parties["p1"] = party()
        reader.items["i1"] = item(stockMilli = 7_000L)
        val inv = invoice(); reader.invoices["inv1"] = inv; reader.lines["inv1"] = listOf(line("l1", "inv1"))
        val sale = movement("m1", "i1", "sale", -3_000L, "invoice", "inv1")
        reader.movements["m1"] = sale
        outbox.rows.add(op("party", "p1"))
        outbox.rows.add(op("invoice", "inv1", id = "op-inv"))
        outbox.rows.add(op("stock_movement", "m1", id = "op-m1", payload = movementPayload(sale)))
        outbox.rows.add(op("voucher", VoucherIds.voucherIdForSales("inv1"), id = "op-v"))
        outbox.rows.add(op("stock_item", "i1", base = 1L, id = "op-i1"))
        gw.script("upsertMaster", applied(), applied())
        gw.script("createInvoiceV2", applied())

        val report = engine(outbox, state, gw, reader, writer).runPushOnly()

        assertThat(report.acked).isEqualTo(5)
        assertThat(gw.calls.map { it.method }).containsExactly("upsertMaster", "upsertMaster", "createInvoiceV2").inOrder()
        assertThat(gw.calls[0].arg("table")).isEqualTo("parties")
        assertThat(gw.calls[1].arg("table")).isEqualTo("stock_items")
        assertThat(obj(gw.calls[1].arg("row")!!)["current_stock"]).isEqualTo(JsonPrimitive("10.000"))
        assertThat(gw.calls[2].arg("key")).isEqualTo("op-inv")
        assertThat(gw.calls.map { it.method }.filter { it == "recordMovementV2" }).isEmpty()
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `invoice create duplicate acks without re-push`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.invoices["inv1"] = invoice(); outbox.rows.add(op("invoice", "inv1", id = "op-inv"))
        gw.script("createInvoiceV2", duplicate())
        assertThat(engine(outbox, state, gw, reader, writer).runPushOnly().acked).isEqualTo(1)
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `invoice fingerprint mismatch conflicts with verbatim marker`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.invoices["inv1"] = invoice(); outbox.rows.add(op("invoice", "inv1"))
        gw.script("createInvoiceV2", rejected("$OUTCOME_FINGERPRINT_MISMATCH Invoice fingerprint changed on the server; the original submission was kept."))
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.conflicts).isEqualTo(1)
        assertThat(outbox.rows.single().error).contains(OUTCOME_FINGERPRINT_MISMATCH)
    }

    @Test
    fun `invoice number collision rejected conflicts verbatim`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.invoices["inv1"] = invoice(paid = 5_000L)
        outbox.rows.add(op("invoice", "inv1", payload = """{"invoice_no":"INV-1","amount_paid_paise":1000}"""))
        outbox.rows.add(op("invoice", "inv1", base = 1L, payload = """{"amount_paid_paise":5000}"""))
        gw.script("createInvoiceV2", rejected("invoice_no already exists for company"))
        assertThat(engine(outbox, state, gw, reader, writer).runPushOnly().conflicts).isEqualTo(2)
        outbox.rows.forEach { assertThat(it.error).isEqualTo("invoice_no already exists for company") }

        reader.invoices["inv1"] = invoice(no = "INV-2", paid = 5_000L)
        outbox.rows.forEach { outbox.updateStatus(it.opId, "PENDING", null) }
        gw.script("createInvoiceV2", applied())
        val retry = engine(outbox, state, gw, reader, writer)
        assertThat(retry.runPushOnly().acked).isEqualTo(2)
        assertThat(retry.runPushOnly().acked).isEqualTo(0)
        assertThat(gw.calls.map { it.method }).containsExactly("createInvoiceV2", "createInvoiceV2")
        assertThat(gw.calls.map { it.arg("clientId") }).containsExactly("inv1", "inv1")
        assertThat(gw.calls.map { obj(it.arg("payload")!!)["invoice_no"] })
            .containsExactly(JsonPrimitive("INV-1"), JsonPrimitive("INV-2")).inOrder()
        assertThat(obj(gw.calls.last().arg("payload")!!)["amount_paid"]).isEqualTo(JsonPrimitive("10.00"))
    }

    @Test
    fun `invoice delete absent server acks and supersedes reversal movement and voucher`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        outbox.rows.add(op("invoice", "inv1", opType = "DELETE", base = 2L, id = "op-del"))
        val rev = movement("m2", "i1", "invoice_reversal", 3_000L, "invoice", "inv1")
        outbox.rows.add(op("stock_movement", "m2", payload = movementPayload(rev)))
        outbox.rows.add(op("voucher", VoucherIds.voucherIdForSales("inv1")))
        gw.rowsFor = { table, _, _, _ -> if (table == "invoices") emptyList() else emptyList() }
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.acked).isEqualTo(3)
        assertThat(gw.calls.none { it.method == "deleteInvoiceRpc" }).isTrue()
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `invoice delete present applied adjusts covered item and supersedes movement`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.items["i1"] = item(stockMilli = 10_000L)
        outbox.rows.add(op("invoice", "inv1", opType = "DELETE", base = 2L, id = "op-del"))
        val rev = movement("m2", "i1", "invoice_reversal", 3_000L, "invoice", "inv1")
        outbox.rows.add(op("stock_movement", "m2", payload = movementPayload(rev)))
        outbox.rows.add(op("stock_item", "i1", base = 3L, id = "op-i1"))
        gw.rowsFor = { table, _, _, _ -> if (table == "invoices") listOf(obj("""{"id":"inv1"}""")) else emptyList() }
        gw.script("upsertMaster", applied())
        gw.script("deleteInvoiceRpc", applied())
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.acked).isEqualTo(3)
        assertThat(gw.calls.map { it.method }).containsExactly("fetchRowsByIds", "upsertMaster", "deleteInvoiceRpc").inOrder()
        assertThat(obj(gw.calls[1].arg("row")!!)["current_stock"]).isEqualTo(JsonPrimitive("7.000"))
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `invoice delete refused conflicts verbatim`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        outbox.rows.add(op("invoice", "inv1", opType = "DELETE", base = 2L))
        gw.rowsFor = { table, _, _, _ -> if (table == "invoices") listOf(obj("""{"id":"inv1"}""")) else emptyList() }
        gw.script("deleteInvoiceRpc", rejected("receipt allocations exist"))
        assertThat(engine(outbox, state, gw, reader, writer).runPushOnly().conflicts).isEqualTo(1)
        assertThat(outbox.rows.single().error).isEqualTo("receipt allocations exist")
    }

    @Test
    fun `receipt reverse precedes invoice update which supersedes as equal`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.invoices["inv1"] = invoice(paid = 0L)
        outbox.rows.add(op("receipt", "r1", opType = "DELETE", base = 1L, id = "op-r"))
        outbox.rows.add(op("invoice", "inv1", base = 1L, id = "op-inv"))
        outbox.rows.add(op("voucher", VoucherIds.voucherIdForReceipt("r1")))
        gw.rowsFor = { table, _, _, _ -> when (table) {
            "vouchers" -> listOf(obj("""{"id":"r1"}"""))
            "invoices" -> listOf(obj("""{"id":"inv1","invoice_no":"INV-1","invoice_date":"2026-01-15","buyer_name":"Acme","buyer_contact":null,"buyer_address":null,"buyer_gstin":null,"buyer_state":null,"buyer_state_code":null,"place_of_supply":null,"payment_terms":"Cash / UPI","party_id":"p1","amount_paid":"0.00","grand_total":"300.00","taxable_subtotal":"300.00","cgst_total":"0.00","sgst_total":"0.00","igst_total":"0.00","round_off":"0.00"}"""))
            else -> emptyList() } }
        gw.script("deleteReceiptRpc", applied())
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.acked).isEqualTo(3)
        assertThat(gw.calls.map { it.method }).containsExactly("fetchRowsByIds", "deleteReceiptRpc", "fetchRowsByIds").inOrder()
        assertThat(gw.calls.first().arg("table")).isEqualTo("vouchers")
        assertThat(gw.calls.none { it.method == "createInvoiceV2" }).isTrue()
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `post push invoice edit conflicts with kind marker`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.invoices["inv1"] = invoice(paid = 500L)
        outbox.rows.add(op("invoice", "inv1", base = 1L))
        gw.rowsFor = { table, _, _, _ -> if (table == "invoices") listOf(obj("""{"id":"inv1","invoice_no":"INV-1","invoice_date":"2026-01-15","party_id":"p1","amount_paid":"0.00","grand_total":"300.00","taxable_subtotal":"300.00","cgst_total":"0.00","sgst_total":"0.00","igst_total":"0.00","round_off":"0.00"}""")) else emptyList() }
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.conflicts).isEqualTo(1)
        assertThat(outbox.rows.single().error).contains(OUTCOME_POST_PUSH_EDIT)
        assertThat(gw.calls.none { it.method == "createInvoiceV2" }).isTrue()
    }

    @Test
    fun `invoice update absent server becomes create`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.invoices["inv1"] = invoice(); outbox.rows.add(op("invoice", "inv1", base = 1L))
        gw.rowsFor = { _, _, _, _ -> emptyList() }
        gw.script("createInvoiceV2", applied())
        assertThat(engine(outbox, state, gw, reader, writer).runPushOnly().acked).isEqualTo(1)
        assertThat(gw.calls.map { it.method }).containsExactly("fetchRowsByIds", "createInvoiceV2").inOrder()
    }

    @Test
    fun `receipt create defers while its invoice group is pending`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.receipts["r1"] = receipt(); reader.allocations["r1"] = listOf(allocation("a1", "r1", "inv1", 5_000L))
        reader.invoices["inv1"] = invoice()
        outbox.rows.add(op("invoice", "inv1", id = "op-inv"))
        outbox.rows.add(op("receipt", "r1", id = "op-r"))
        gw.script("createInvoiceV2", RpcOutcome.Transport)
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.failed).isEqualTo(1); assertThat(report.deferred).isEqualTo(1)
        assertThat(gw.calls.none { it.method == "createReceiptV2" }).isTrue()
        assertThat(outbox.rows.single { it.entityType == "receipt" }.status).isEqualTo("PENDING")
    }

    @Test
    fun `receipt pushes before its own paid amount comparison and stays retryable on transport failure`(): Unit = runBlocking {
        val box = Outbox()
        val reader = Reader()
        reader.receipts["r1"] = receipt()
        reader.allocations["r1"] = listOf(allocation("a1", "r1", "inv1", 5000))
        reader.invoices["inv1"] = invoice(paid = 5000)
        box.rows.add(op("receipt", "r1"))
        box.rows.add(op("invoice", "inv1", base = 1, payload = """{"receiptSource":"r1"}"""))
        val gw = Gateway()
        gw.script("createReceiptV2", RpcOutcome.Transport)
        val sync = engine(box, State().also { it.link() }, gw, reader, Writer())
        assertThat(sync.runPushOnly().failed).isEqualTo(1)
        assertThat(box.conflicts()).isEmpty()
        assertThat(gw.calls.map { it.method }).containsExactly("createReceiptV2")
        val failed = box.rows.single { it.entityType == "receipt" }
        box.rows[box.rows.indexOf(failed)] = failed.copy(status = "PENDING", nextAttemptAt = 0L)
        gw.script("createReceiptV2", applied(obj("""{"success":true,"receipt_no":"RCPT-99"}""")))
        gw.rowsFor = { table, _, _, _ -> when (table) {
            "receipt_allocations" -> listOf(obj("""{"id":"a1","receipt_voucher_id":"r1","invoice_id":"inv1","allocation_type":"invoice","amount":"50.00"}"""))
            "invoices" -> listOf(obj("""{"id":"inv1","invoice_no":"INV-1","invoice_date":"2026-01-15","buyer_name":"Acme","payment_terms":"Cash / UPI","party_id":"p1","amount_paid":"50.00","grand_total":"300.00","taxable_subtotal":"300.00"}"""))
            else -> emptyList()
        } }
        assertThat(sync.runPushOnly().acked).isEqualTo(2)
        assertThat(box.rows).isEmpty()
    }

    @Test
    fun `receipt create restamps number and replaces allocations from server`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.receipts["r1"] = receipt(); reader.allocations["r1"] = listOf(allocation("a1", "r1", "inv1", 5_000L))
        reader.invoices["inv1"] = invoice()
        outbox.rows.add(op("receipt", "r1", id = "op-r"))
        outbox.rows.add(op("voucher", VoucherIds.voucherIdForReceipt("r1")))
        gw.script("createReceiptV2", applied(obj("""{"success":true,"receipt_no":"RCPT-99","allocations":[]}""")))
        // Wave #4 canonical keying pin: even if the server row carries a differently
        // derived receipt column, the mapped LOCAL row is keyed by the receipt entity id
        // (the same id replaceAllocations deletes by and detail reads query by).
        gw.rowsFor = { table, _, _, idColumn -> if (table == "receipt_allocations") listOf(obj("""{"id":"srv-a1","receipt_voucher_id":"voucher-derived-should-not-win","invoice_id":"inv1","allocation_type":"invoice","amount":"50.00"}""")) else emptyList() }
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.acked).isEqualTo(2)
        assertThat(writer.restamps).containsExactly("receipt:r1:RCPT-99")
        assertThat(writer.replaced.map { it.id }).containsExactly("srv-a1")
        assertThat(writer.replaced.single().receiptId).isEqualTo("r1")
        assertThat(writer.replaced.single().amountPaise).isEqualTo(5_000L)
        assertThat(gw.calls.first { it.method == "fetchRowsByIds" }.arg("idColumn")).isEqualTo("receipt_voucher_id")
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `receipt allocation fetch server error stays retryable failed with message preserved`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.receipts["r1"] = receipt()
        outbox.rows.add(op("receipt", "r1", id = "op-r"))
        gw.script("createReceiptV2", applied(obj("""{"success":true,"receipt_no":"RCPT-99"}""")))
        gw.rowsFor = { table, _, _, _ ->
            if (table == "receipt_allocations") {
                throw PostgrestRestException("column receipt_allocations.receipt_id does not exist")
            } else {
                emptyList()
            }
        }
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.failed).isEqualTo(1)
        assertThat(report.conflicts).isEqualTo(0)
        val row = outbox.rows.single()
        assertThat(row.status).isEqualTo("FAILED")
        assertThat(row.attemptCount).isEqualTo(1)
        assertThat(row.nextAttemptAt - now in 48_000L..60_000L).isTrue()
        assertThat(row.error).isEqualTo("column receipt_allocations.receipt_id does not exist")
        assertThat(row.error).doesNotContain("mapping")
        assertThat(writer.restamps).isEmpty()
        assertThat(writer.replaced).isEmpty()
    }

    @Test
    fun `receipt create empty allocation fetch fails group without ack`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.receipts["r1"] = receipt()
        outbox.rows.add(op("receipt", "r1", id = "op-r"))
        gw.script("createReceiptV2", applied(obj("""{"success":true,"receipt_no":"RCPT-99"}""")))
        gw.rowsFor = { _, _, _, _ -> emptyList() }
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.failed).isEqualTo(1)
        assertThat(outbox.rows.single().status).isEqualTo("FAILED")
        assertThat(writer.restamps).isEmpty()
    }

    @Test
    fun `receipt reverse absent acks with no RPC and present calls delete`(): Unit = runBlocking {
        run {
            val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
            outbox.rows.add(op("receipt", "r1", opType = "DELETE"))
            gw.rowsFor = { _, _, _, _ -> emptyList() }
            assertThat(engine(outbox, state, gw, reader, writer).runPushOnly().acked).isEqualTo(1)
            assertThat(gw.calls.none { it.method == "deleteReceiptRpc" }).isTrue()
        }
        run {
            // Locally-created receipt shape: voucherId field is the deterministic
            // local hash, while the server voucher id is the receipt id passed as
            // p_client_voucher_id; the reverse pre-reads `vouchers` by receipt id.
            val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
            reader.receipts["r1"] = receipt(id = "r1", voucherId = VoucherIds.voucherIdForReceipt("r1"))
            outbox.rows.add(op("receipt", "r1", opType = "DELETE"))
            gw.rowsFor = { table, _, _, _ -> if (table == "vouchers") listOf(obj("""{"id":"r1"}""")) else emptyList() }
            gw.script("deleteReceiptRpc", applied())
            assertThat(engine(outbox, state, gw, reader, writer).runPushOnly().acked).isEqualTo(1)
            assertThat(gw.calls.first().arg("table")).isEqualTo("vouchers")
            assertThat(gw.calls.single { it.method == "deleteReceiptRpc" }.arg("id")).isEqualTo("r1")
        }
        run {
            // Imported receipt shape: receipt.id == voucher id == server id and
            // the voucherId field holds the server voucher id.
            val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
            reader.receipts["srv-r1"] = receipt(id = "srv-r1", voucherId = "srv-r1")
            outbox.rows.add(op("receipt", "srv-r1", opType = "DELETE"))
            gw.rowsFor = { table, _, _, _ -> if (table == "vouchers") listOf(obj("""{"id":"srv-r1"}""")) else emptyList() }
            gw.script("deleteReceiptRpc", applied())
            assertThat(engine(outbox, state, gw, reader, writer).runPushOnly().acked).isEqualTo(1)
            assertThat(gw.calls.first().arg("table")).isEqualTo("vouchers")
            assertThat(gw.calls.single { it.method == "deleteReceiptRpc" }.arg("id")).isEqualTo("srv-r1")
        }
    }

    @Test
    fun `po create and update coalesce to single create with latest state and number restamp`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.pos["po1"] = po(); reader.poItems["po1"] = listOf(poItem("pi1", "po1"))
        outbox.rows.add(op("purchase_order", "po1", id = "op-po1"))
        outbox.rows.add(op("purchase_order", "po1", base = 1L, id = "op-po2"))
        outbox.rows.add(op("purchase_order_item", "pi1", base = 1L, id = "op-pi"))
        gw.script("createPurchaseOrderV2", applied(obj("""{"success":true,"po_number":"PO-777"}""")))
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.acked).isEqualTo(3)
        assertThat(gw.calls.count { it.method == "createPurchaseOrderV2" }).isEqualTo(1)
        assertThat(gw.calls.single { it.method == "createPurchaseOrderV2" }.arg("key")).isEqualTo("op-po1")
        assertThat(writer.restamps).containsExactly("po:po1:PO-777")
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `po update after server create calls update rpc`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.pos["po1"] = po(); reader.poItems["po1"] = listOf(poItem("pi1", "po1"))
        outbox.rows.add(op("purchase_order", "po1", base = 1L, id = "op-po"))
        gw.rowsFor = { table, _, _, _ -> if (table == "purchase_orders") listOf(obj("""{"id":"po1"}""")) else emptyList() }
        gw.script("updatePurchaseOrderRpc", applied())
        assertThat(engine(outbox, state, gw, reader, writer).runPushOnly().acked).isEqualTo(1)
        assertThat(gw.calls.map { it.method }).containsExactly("fetchRowsByIds", "updatePurchaseOrderRpc").inOrder()
    }

    @Test
    fun `po cancel calls cancel rpc`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.pos["po1"] = po(status = "cancelled")
        outbox.rows.add(op("purchase_order", "po1", base = 1L, id = "op-po"))
        gw.rowsFor = { table, _, _, _ -> if (table == "purchase_orders") listOf(obj("""{"id":"po1"}""")) else emptyList() }
        gw.script("cancelPurchaseOrderRpc", applied())
        assertThat(engine(outbox, state, gw, reader, writer).runPushOnly().acked).isEqualTo(1)
        assertThat(gw.calls.map { it.method }).containsExactly("fetchRowsByIds", "cancelPurchaseOrderRpc").inOrder()
    }

    @Test
    fun `po receive after create same pass orders create before receive and restamps`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.pos["po1"] = po(status = "received"); reader.items["i1"] = item(stockMilli = 9_000L)
        reader.poItems["po1"] = listOf(poItem("pi1", "po1"))
        val pr = poReceipt("pr1", "po1", number = 2)
        reader.poReceipts["pr1"] = pr
        reader.poReceiptItems["pr1"] = listOf(poReceiptItem("pri1", "pr1", "pi1"))
        val recvMove = movement("m3", "i1", "purchase", 2_000L, "purchase_order", "po1")
        reader.movements["m3"] = recvMove
        outbox.rows.add(op("purchase_order", "po1", id = "op-create"))
        outbox.rows.add(op("purchase_order_receipt", "pr1", id = "op-recv"))
        outbox.rows.add(op("purchase_order_receipt_item", "pri1", id = "op-pri"))
        outbox.rows.add(op("stock_movement", "m3", payload = movementPayload(recvMove)))
        outbox.rows.add(op("stock_item", "i1", base = 3L, id = "op-item"))
        outbox.rows.add(op("voucher", "v-po-pr1"))
        gw.script("createPurchaseOrderV2", applied(obj("""{"success":true,"po_number":"PO-1"}""")))
        gw.script("upsertMaster", applied())
        gw.script("receivePurchaseOrderV2", applied(obj("""{"success":true,"receipt_number":2,"voucher_no":"PV-2"}""")))
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.acked).isEqualTo(6)
        assertThat(gw.calls.map { it.method }).containsExactly("createPurchaseOrderV2", "upsertMaster", "receivePurchaseOrderV2").inOrder()
        assertThat(obj(gw.calls[1].arg("row")!!)["current_stock"]).isEqualTo(JsonPrimitive("7.000"))
        assertThat(writer.restamps).contains("po:po1:PO-1")
        assertThat(writer.restamps).contains("poreceipt:pr1:2")
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `po receive duplicate acks and restamps`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.pos["po1"] = po(status = "received")
        reader.poReceipts["pr1"] = poReceipt("pr1", "po1")
        reader.poReceiptItems["pr1"] = listOf(poReceiptItem("pri1", "pr1", "pi1"))
        outbox.rows.add(op("purchase_order_receipt", "pr1", id = "op-recv"))
        outbox.rows.add(op("purchase_order_receipt_item", "pri1", id = "op-pri"))
        gw.script("receivePurchaseOrderV2", duplicate(obj("""{"success":true,"duplicate":true,"receipt_number":2}""")))
        assertThat(engine(outbox, state, gw, reader, writer).runPushOnly().acked).isEqualTo(2)
        assertThat(writer.restamps).contains("poreceipt:pr1:2")
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `po update after receive rejected conflicts`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.pos["po1"] = po(status = "received")
        outbox.rows.add(op("purchase_order", "po1", base = 3L, id = "op-po"))
        gw.rowsFor = { table, _, _, _ -> if (table == "purchase_orders") listOf(obj("""{"id":"po1"}""")) else emptyList() }
        gw.script("updatePurchaseOrderRpc", rejected("order already received"))
        assertThat(engine(outbox, state, gw, reader, writer).runPushOnly().conflicts).isEqualTo(1)
        assertThat(outbox.rows.single().error).isEqualTo("order already received")
    }

    @Test
    fun `standalone movement uses v2 with client ref while aggregate referenced movement is superseded`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.items["i1"] = item(stockMilli = 12_000L)
        val manual = movement("mm", "i1", "adjustment", 2_000L, "manual", null)
        val agg = movement("ma", "i1", "sale", -3_000L, "invoice", "inv1")
        reader.movements["mm"] = manual; reader.movements["ma"] = agg
        outbox.rows.add(op("invoice", "inv1", id = "op-inv"))
        reader.invoices["inv1"] = invoice(); reader.lines["inv1"] = listOf(line("l1", "inv1"))
        outbox.rows.add(op("stock_movement", "mm", id = "op-mm", payload = movementPayload(manual)))
        outbox.rows.add(op("stock_movement", "ma", id = "op-ma", payload = movementPayload(agg)))
        outbox.rows.add(op("stock_item", "i1", base = 1L, id = "op-item"))
        gw.script("upsertMaster", applied())
        gw.script("createInvoiceV2", applied())
        gw.script("recordMovementV2", applied())
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.acked).isEqualTo(4)
        val mv = gw.calls.filter { it.method == "recordMovementV2" }
        assertThat(mv).hasSize(1)
        assertThat(mv.single().arg("ref")).isEqualTo("op-mm")
        assertThat(mv.single().arg("mid")).isEqualTo("mm")
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `standalone movement with missing local row still pushes from its outbox payload`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.items["i1"] = item(stockMilli = 12_000L)
        val manual = movement("mm", "i1", "adjustment", 5_000L, "manual", null)
        // Wave #2 live defect: reader.movements deliberately NOT populated — the
        // adjustment movement row is gone locally, but the outbox payload is intact.
        outbox.rows.add(op("stock_movement", "mm", id = "op-mm", payload = movementPayload(manual)))
        outbox.rows.add(op("stock_item", "i1", base = 1L, id = "op-item"))
        gw.script("upsertMaster", applied())
        gw.script("recordMovementV2", applied())
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.failed).isEqualTo(0)
        assertThat(outbox.rows).isEmpty()
        val mv = gw.calls.filter { it.method == "recordMovementV2" }
        assertThat(mv).hasSize(1)
        assertThat(mv.single().arg("ref")).isEqualTo("op-mm")
        assertThat(mv.single().arg("mid")).isEqualTo("mm")
        assertThat(mv.single().arg("itemId")).isEqualTo("i1")
    }

    @Test
    fun `unsuperseded voucher and unknown movement reference are deferred untouched`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        outbox.rows.add(op("voucher", "orphan-v"))
        val weird = movement("mx", "i1", "purchase", 1_000L, "mystery", "x")
        outbox.rows.add(op("stock_movement", "mx", payload = movementPayload(weird)))
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.deferred).isEqualTo(2)
        assertThat(gw.calls).isEmpty()
        assertThat(outbox.rows.map { it.status }).containsExactly("PENDING", "PENDING")
    }

    @Test
    fun `malformed movement payload defers item and aggregate with no wrong push`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.invoices["inv1"] = invoice(); reader.items["i1"] = item()
        reader.lines["inv1"] = listOf(line("l1", "inv1"))
        outbox.rows.add(op("invoice", "inv1", id = "op-inv"))
        outbox.rows.add(op("stock_movement", "bad", payload = "NOT-JSON"))
        outbox.rows.add(op("stock_item", "i1", id = "op-i1"))
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.deferred).isEqualTo(3)
        assertThat(gw.calls).isEmpty()
        assertThat(outbox.rows.map { it.status }).containsExactly("PENDING", "PENDING", "PENDING")
    }

    // ---------- fix round I1-I5 + minors ----------

    private fun receiveFixture(outbox: Outbox, reader: Reader) {
        reader.pos["po1"] = po(status = "received")
        reader.items["i1"] = item(stockMilli = 9_000L)
        reader.poItems["po1"] = listOf(poItem("pi1", "po1"))
        reader.poReceipts["pr1"] = poReceipt("pr1", "po1")
        reader.poReceiptItems["pr1"] = listOf(poReceiptItem("pri1", "pr1", "pi1"))
        outbox.rows.add(op("purchase_order", "po1", id = "op-create"))
        outbox.rows.add(op("purchase_order_receipt", "pr1", id = "op-recv"))
    }

    @Test
    fun `receive deferred after create transport with zero receive calls`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        receiveFixture(outbox, reader)
        gw.script("createPurchaseOrderV2", RpcOutcome.Transport)
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.failed).isEqualTo(1)
        assertThat(report.deferred).isEqualTo(1)
        assertThat(gw.calls.none { it.method == "receivePurchaseOrderV2" }).isTrue()
        assertThat(outbox.rows.single { it.entityType == "purchase_order_receipt" }.status).isEqualTo("PENDING")
    }

    @Test
    fun `receive deferred after create rejected with zero receive calls`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        receiveFixture(outbox, reader)
        gw.script("createPurchaseOrderV2", rejected("po number collision"))
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.conflicts).isEqualTo(1)
        assertThat(report.deferred).isEqualTo(1)
        assertThat(gw.calls.none { it.method == "receivePurchaseOrderV2" }).isTrue()
    }

    @Test
    fun `invoice update deferred after reverse transport then equal supersedes next pass`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.invoices["inv1"] = invoice(paid = 0L)
        outbox.rows.add(op("receipt", "r1", opType = "DELETE", base = 1L, id = "op-r"))
        outbox.rows.add(op("invoice", "inv1", base = 1L, id = "op-inv"))
        outbox.rows.add(op("voucher", VoucherIds.voucherIdForReceipt("r1")))
        gw.rowsFor = { table, _, _, _ -> when (table) {
            "vouchers" -> listOf(obj("""{"id":"r1"}"""))
            "invoices" -> listOf(obj("""{"id":"inv1","invoice_no":"INV-1","invoice_date":"2026-01-15","buyer_name":"Acme","payment_terms":"Cash / UPI","party_id":"p1","amount_paid":"0.00","grand_total":"300.00","taxable_subtotal":"300.00","cgst_total":"0.00","sgst_total":"0.00","igst_total":"0.00","round_off":"0.00"}"""))
            else -> emptyList() } }
        gw.script("deleteReceiptRpc", RpcOutcome.Transport)
        val first = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(first.failed).isEqualTo(1)
        assertThat(outbox.rows.first { it.entityType == "invoice" }.status).isEqualTo("PENDING")
        assertThat(gw.calls.none { it.method == "deleteInvoiceRpc" }).isTrue()
        assertThat(gw.calls.none { it.arg("table") == "invoices" && it.method == "fetchRowsByIds" && it.arg("ids") == "inv1" }).isTrue()

        outbox.rows.first { it.status == "FAILED" }.let { outbox.updateStatus(it.opId, "PENDING", null) }
        gw.script("deleteReceiptRpc", applied())
        val second = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(second.conflicts).isEqualTo(0)
        assertThat(outbox.rows).isEmpty()
        assertThat(gw.calls.none { it.method == "createInvoiceV2" }).isTrue()
    }

    @Test
    fun `receipt deferred while its invoice is in failed backoff outside due`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.receipts["r1"] = receipt(); reader.allocations["r1"] = listOf(allocation("a1", "r1", "inv1", 5_000L))
        outbox.rows.add(outbox.rows.let {
            op("invoice", "inv1", id = "op-inv").copy(status = "FAILED", nextAttemptAt = now + 60_000L)
        })
        outbox.rows.add(op("receipt", "r1", id = "op-r"))
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.deferred).isEqualTo(1)
        assertThat(outbox.rows.single { it.entityType == "receipt" }.status).isEqualTo("PENDING")
        assertThat(gw.calls).isEmpty()
    }

    @Test
    fun `covered item deferred when its aggregate is outside due`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.items["i1"] = item(stockMilli = 7_000L)
        reader.invoices["inv1"] = invoice(); reader.lines["inv1"] = listOf(line("l1", "inv1"))
        val sale = movement("m1", "i1", "sale", -3_000L, "invoice", "inv1")
        outbox.rows.add(op("invoice", "inv1", id = "op-inv").copy(status = "FAILED", nextAttemptAt = now + 60_000L))
        outbox.rows.add(op("stock_movement", "m1", payload = movementPayload(sale)))
        outbox.rows.add(op("stock_item", "i1", id = "op-item"))
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        // deferred counts DUE ops only; the backoff invoice is not counted this pass.
        assertThat(report.deferred).isEqualTo(2)
        assertThat(gw.calls).isEmpty()
        assertThat(outbox.rows.map { it.status }).containsExactly("FAILED", "PENDING", "PENDING")
    }

    @Test
    fun `po update before receive in same pass sends update payload then receive`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.pos["po1"] = po(status = "received")
        reader.items["i1"] = item(stockMilli = 9_000L)
        reader.poItems["po1"] = listOf(poItem("pi1", "po1"))
        reader.poReceipts["pr1"] = poReceipt("pr1", "po1")
        reader.poReceiptItems["pr1"] = listOf(poReceiptItem("pri1", "pr1", "pi1"))
        val recvMove = movement("m3", "i1", "purchase", 2_000L, "purchase_order", "po1")
        reader.movements["m3"] = recvMove
        outbox.rows.add(op("purchase_order_item", "pi1", base = 2L, id = "op-pi-update"))
        outbox.rows.add(op("purchase_order", "po1", base = 2L, id = "op-po-update"))
        outbox.rows.add(op("purchase_order_receipt", "pr1", id = "op-recv"))
        outbox.rows.add(op("purchase_order_receipt_item", "pri1", id = "op-pri"))
        outbox.rows.add(op("stock_movement", "m3", payload = movementPayload(recvMove)))
        outbox.rows.add(op("stock_item", "i1", base = 3L, id = "op-item"))
        gw.rowsFor = { table, _, _, _ -> if (table == "purchase_orders") listOf(obj("""{"id":"po1"}""")) else emptyList() }
        gw.script("updatePurchaseOrderRpc", applied())
        gw.script("upsertMaster", applied())
        gw.script("receivePurchaseOrderV2", applied(obj("""{"success":true,"receipt_number":2}""")))

        val report = engine(outbox, state, gw, reader, writer).runPushOnly()

        assertThat(gw.calls.map { it.method }).containsExactly(
            "fetchRowsByIds", "updatePurchaseOrderRpc", "upsertMaster", "receivePurchaseOrderV2").inOrder()
        assertThat(gw.calls.first { it.method == "updatePurchaseOrderRpc" }.arg("payload")).contains("supplier_id")
        assertThat(report.acked).isEqualTo(6)
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `failed po update defers receive this pass`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.pos["po1"] = po(status = "received")
        reader.poReceipts["pr1"] = poReceipt("pr1", "po1")
        outbox.rows.add(op("purchase_order", "po1", base = 2L, id = "op-po-update"))
        outbox.rows.add(op("purchase_order_receipt", "pr1", id = "op-recv"))
        gw.rowsFor = { table, _, _, _ -> if (table == "purchase_orders") listOf(obj("""{"id":"po1"}""")) else emptyList() }
        gw.script("updatePurchaseOrderRpc", RpcOutcome.Transport)
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.failed).isEqualTo(1)
        assertThat(report.deferred).isEqualTo(1)
        assertThat(gw.calls.none { it.method == "receivePurchaseOrderV2" }).isTrue()
    }

    @Test
    fun `unit throw is contained to one group and other groups still push`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.invoices["inv1"] = invoice("inv1"); reader.invoices["inv2"] = invoice("inv2")
        outbox.rows.add(op("invoice", "inv1", id = "op-1"))
        outbox.rows.add(op("invoice", "inv2", id = "op-2"))
        gw.script("createInvoiceV2", applied())
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.acked).isEqualTo(1)
        assertThat(report.failed).isEqualTo(1)
        assertThat(outbox.rows.single().opId).isEqualTo("op-2")
    }

    @Test
    fun `missing restamp numbers fail groups before ack`(): Unit = runBlocking {
        run {
            val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
            reader.receipts["r1"] = receipt(); outbox.rows.add(op("receipt", "r1"))
            gw.script("createReceiptV2", applied(obj("""{"success":true}""")))
            gw.rowsFor = { table, _, _, _ -> if (table == "receipt_allocations") listOf(obj("""{"id":"a1","receipt_id":"r1","amount":"50.00"}""")) else emptyList() }
            assertThat(engine(outbox, state, gw, reader, writer).runPushOnly().failed).isEqualTo(1)
            assertThat(writer.restamps).isEmpty()
        }
        run {
            val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
            reader.pos["po1"] = po(); outbox.rows.add(op("purchase_order", "po1"))
            gw.script("createPurchaseOrderV2", applied(obj("""{"success":true}""")))
            assertThat(engine(outbox, state, gw, reader, writer).runPushOnly().failed).isEqualTo(1)
            assertThat(writer.restamps).isEmpty()
        }
        run {
            val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
            reader.pos["po1"] = po(); reader.poReceipts["pr1"] = poReceipt("pr1", "po1"); reader.poReceiptItems["pr1"] = emptyList()
            outbox.rows.add(op("purchase_order_receipt", "pr1"))
            gw.script("receivePurchaseOrderV2", applied(obj("""{"success":true}""")))
            assertThat(engine(outbox, state, gw, reader, writer).runPushOnly().failed).isEqualTo(1)
            assertThat(writer.restamps).isEmpty()
        }
    }

    @Test
    fun `create and cancel before first push acks as never existed`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.pos["po1"] = po(status = "cancelled")
        reader.poItems["po1"] = listOf(poItem("pi1", "po1"))
        outbox.rows.add(op("purchase_order", "po1", id = "op-create"))
        outbox.rows.add(op("purchase_order_item", "pi1", base = 1L, id = "op-pi"))
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.acked).isEqualTo(2)
        assertThat(gw.calls.none { it.method == "cancelPurchaseOrderRpc" }).isTrue()
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `invoice update header widening detects buyer field drift`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.invoices["inv1"] = invoice().copy(buyerGstin = "GST-LOCAL")
        outbox.rows.add(op("invoice", "inv1", base = 1L, id = "op-inv"))
        gw.rowsFor = { table, _, _, _ -> if (table == "invoices") listOf(obj("""{"id":"inv1","invoice_no":"INV-1","invoice_date":"2026-01-15","buyer_name":"Acme","buyer_gstin":"GST-SERVER","payment_terms":"Cash / UPI","party_id":"p1","amount_paid":"0.00","grand_total":"300.00","taxable_subtotal":"300.00","cgst_total":"0.00","sgst_total":"0.00","igst_total":"0.00","round_off":"0.00"}""")) else emptyList() }
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.conflicts).isEqualTo(1)
        assertThat(outbox.rows.single().error).contains(OUTCOME_POST_PUSH_EDIT)
    }
    @Test
    fun `voucher op recorded before receive op is still superseded`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.pos["po1"] = po(status = "received"); reader.items["i1"] = item(stockMilli = 9_000L)
        reader.poItems["po1"] = listOf(poItem("pi1", "po1"))
        reader.poReceipts["pr1"] = poReceipt("pr1", "po1", number = 2)
        reader.poReceiptItems["pr1"] = listOf(poReceiptItem("pri1", "pr1", "pi1"))
        val recvMove = movement("m3", "i1", "purchase", 2_000L, "purchase_order", "po1")
        reader.movements["m3"] = recvMove
        // N1: realistic receive-tx order — the voucher op is recorded BEFORE the
        // receive op (PurchaseOrderRepository:739-754), so a due-index cutoff alone
        // would strand it. It must be exempted and superseded anyway.
        outbox.rows.add(op("purchase_order", "po1", id = "op-create"))
        outbox.rows.add(op("voucher", "v-po-pr1", id = "op-v"))
        outbox.rows.add(op("purchase_order_receipt", "pr1", id = "op-recv"))
        outbox.rows.add(op("purchase_order_receipt_item", "pri1", id = "op-pri"))
        outbox.rows.add(op("stock_movement", "m3", payload = movementPayload(recvMove)))
        outbox.rows.add(op("stock_item", "i1", base = 3L, id = "op-item"))
        gw.script("createPurchaseOrderV2", applied(obj("""{"success":true,"po_number":"PO-1"}""")))
        gw.script("upsertMaster", applied())
        gw.script("receivePurchaseOrderV2", applied(obj("""{"success":true,"receipt_number":2,"voucher_no":"PV-2"}""")))
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(report.acked).isEqualTo(6)
        assertThat(outbox.rows).isEmpty() // voucher op was superseded, not replayed
    }

    @Test
    fun `null-stamped invoice op does not block receipt dependency gate`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.receipts["r1"] = receipt(); reader.allocations["r1"] = listOf(allocation("a1", "r1", "inv1", 5_000L))
        reader.invoices["inv1"] = invoice()
        // N3: null stamp defers at its own group level but must NOT count in the
        // current link's dependency gate.
        outbox.rows.add(op("invoice", "inv1", id = "op-null", stamp = null))
        outbox.rows.add(op("receipt", "r1", id = "op-r"))
        outbox.rows.add(op("voucher", VoucherIds.voucherIdForReceipt("r1")))
        gw.script("createReceiptV2", applied(obj("""{"success":true,"receipt_no":"RCPT-99"}""")))
        gw.rowsFor = { table, _, _, _ ->
            if (table == "receipt_allocations") listOf(obj("""{"id":"srv-a1","receipt_id":"r1","invoice_id":"inv1","allocation_type":"invoice","amount":"50.00"}""")) else emptyList()
        }
        val report = engine(outbox, state, gw, reader, writer).runPushOnly()
        assertThat(gw.calls.any { it.method == "createReceiptV2" }).isTrue()
        assertThat(report.acked).isEqualTo(2)
    }

    @Test
    fun `use cloud retries offline and missing rows then applies a direct read exactly once`(): Unit = runBlocking {
        val box = Outbox()
        val conflict = op("category", "cat", id = "chosen").copy(status = "CONFLICT", error = versionMismatch("old").message)
        val unrelated = op("party", "p")
        box.rows.addAll(listOf(conflict, unrelated))
        val gateway = Gateway()
        val writes = mutableListOf<String>()
        val merge = object : MergeWriter by NoopMergeWriter {
            override suspend fun upsert(table: String, entity: Any) {
                writes += (entity as com.shoppi.database.entity.CategoryEntity).name
            }
            override suspend fun delete(table: String, entityId: String) { writes += "delete:$entityId" }
        }
        val state = State().also { it.link() }
        state.put(SyncStateEntity(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT, now.toString(), now))
        val sync = engine(box, state, gateway, Reader(), Writer(), merge)
        gateway.rowsFor = { _, _, _, _ -> throw java.io.IOException() }
        assertThat(sync.resolveVersionConflict("chosen")).isFalse()
        gateway.rowsFor = { _, _, _, _ -> emptyList() }
        assertThat(sync.resolveVersionConflict("chosen")).isFalse()
        assertThat(box.rows).containsExactly(conflict, unrelated)
        val later = op("category", "cat")
        gateway.rowsFor = { _, _, _, _ ->
            box.rows.add(later)
            listOf(obj("""{"id":"cat","company_id":"$link","name":"Books"}"""))
        }
        assertThat(sync.resolveVersionConflict("chosen")).isFalse()
        assertThat(box.rows).containsExactly(conflict, unrelated, later)
        assertThat(writes).isEmpty()
        box.rows.remove(later)
        box.rows.add(conflict.copy(opId = "coalesced"))
        gateway.rowsFor = { _, _, _, _ -> listOf(obj("""{"id":"cat","company_id":"$link","name":"Books"}""")) }
        assertThat(sync.resolveVersionConflict("chosen")).isTrue()
        assertThat(sync.resolveVersionConflict("chosen")).isFalse()
        assertThat(box.rows).containsExactly(unrelated)
        box.rows.add(conflict.copy(opId = "gone"))
        gateway.rowsFor = { _, _, _, _ -> emptyList() }
        gateway.changes = listOf(SyncChange(1, "categories", "cat", "DELETE"))
        assertThat(sync.resolveVersionConflict("gone")).isTrue()
        assertThat(writes).containsExactly("Books", "delete:cat").inOrder()
    }

    @Test
    fun `discard invoice clears voucher movement and covered item side effects`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.invoices["inv1"] = invoice()
        reader.lines["inv1"] = listOf(line("line1", "inv1"))
        reader.items["i1"] = item()
        val move = movement("m1", "i1", "sale", -3_000L, "invoice", "inv1")
        reader.movements["m1"] = move
        outbox.rows.add(op("invoice", "inv1", id = "op-invoice").copy(status = "CONFLICT", error = "invoice number collision"))
        outbox.rows.add(op("voucher", VoucherIds.voucherIdForSales("inv1"), id = "op-voucher"))
        outbox.rows.add(op("stock_movement", move.id, id = "op-move", payload = movementPayload(move)))
        outbox.rows.add(op("stock_item", "i1", id = "op-item", payload = """{"stockSource":"invoice:inv1"}"""))
        val price = op("stock_item", "i1", id = "price", payload = """{"selling_price":200}""").copy(createdAt = 2)
        outbox.rows.add(price)

        val removed = engine(outbox, state, gw, reader, writer).discardUpload("invoice", "inv1")

        assertThat(removed).isEqualTo(4)
        assertThat(outbox.rows).containsExactly(price)
    }

    @Test
    fun `discard one delivery keeps the other delivery on the same order`() = runBlocking {
        val box = Outbox()
        val reader = Reader()
        for (id in listOf("a", "b")) {
            reader.poReceipts[id] = poReceipt(id, "po1")
            reader.poReceiptItems[id] = listOf(poReceiptItem("line$id", id, "pi1"))
            box.rows.add(op("purchase_order_receipt", id, id = id).copy(status = "CONFLICT"))
            box.rows.add(op("purchase_order", "po1", id = "po$id", payload = """{"deliverySource":"$id"}"""))
            box.rows.add(op("purchase_order_item", "pi1", id = "line$id", payload = """{"deliverySource":"$id"}"""))
            val move = movement(MovementIds.receiveMovementId(id, "line$id"), "i1", "purchase", 2000, "purchase_order", "po1")
            box.rows.add(op("stock_movement", move.id, id = "move$id", payload = movementPayload(move)))
        }
        val sync = engine(box, State().also { it.link() }, Gateway(), reader, Writer())
        assertThat(sync.discardConflict("a")).isEqualTo(4)
        assertThat(box.rows.map { it.opId }).containsExactly("b", "moveb", "pob", "lineb")
        Unit
    }

    @Test
    fun `invoice create acks and adopts server voucher deleting deterministic local voucher`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.invoices["inv1"] = invoice()
        reader.lines["inv1"] = emptyList()
        val localVoucherId = VoucherIds.voucherIdForSales("inv1")
        outbox.rows.add(op("invoice", "inv1", id = "op-inv"))
        outbox.rows.add(op("voucher", localVoucherId, id = "op-voucher"))
        gw.script("createInvoiceV2", applied(obj("""{"success":true,"invoice_id":"inv1","voucher_id":"srv-v1"}""")))
        gw.rowsFor = { table, _, _, _ ->
            if (table == "vouchers") listOf(obj(
                """{"id":"srv-v1","company_id":"$link","voucher_number":"INV/1","voucher_type":"Sales","voucher_date":"2026-01-15","party_id":"p1","party_name":"Acme","total_amount":"300.00","narration":"Tax Invoice","source":"app"}""",
            )) else emptyList()
        }

        val report = engine(outbox, state, gw, reader, writer).runPushOnly()

        assertThat(report.acked).isEqualTo(2)
        assertThat(outbox.rows).isEmpty()
        assertThat(writer.upsertedVouchers.map { it.id }).containsExactly("srv-v1")
        assertThat(writer.deletedVouchers).containsExactly(localVoucherId)
        assertThat(writer.repointed).containsExactly("invoice:inv1:srv-v1")
    }

    @Test
    fun `receipt create adopts server voucher receipt id and repoints receipt backlink`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        reader.receipts["r1"] = receipt()
        reader.allocations["r1"] = listOf(allocation("a1", "r1", "inv1", 5_000L))
        val localVoucherId = VoucherIds.voucherIdForReceipt("r1")
        outbox.rows.add(op("receipt", "r1", id = "op-r"))
        outbox.rows.add(op("voucher", localVoucherId, id = "op-voucher"))
        gw.script("createReceiptV2", applied(obj("""{"success":true,"receipt_no":"RCPT-99","receipt_id":"r1"}""")))
        gw.rowsFor = { table, _, _, _ ->
            when (table) {
                "vouchers" -> listOf(obj(
                    """{"id":"r1","company_id":"$link","voucher_number":"RCPT-99","voucher_type":"Receipt","voucher_date":"2026-01-16","party_id":"p1","party_name":"Acme","total_amount":"50.00","raw_payload":{"source":"app","payment_mode":"Cash"},"source":"app"}""",
                ))
                "receipt_allocations" -> listOf(obj(
                    """{"id":"srv-a1","receipt_voucher_id":"r1","invoice_id":"inv1","allocation_type":"invoice","amount":"50.00"}""",
                ))
                else -> emptyList()
            }
        }

        val report = engine(outbox, state, gw, reader, writer).runPushOnly()

        assertThat(report.acked).isEqualTo(2)
        assertThat(outbox.rows).isEmpty()
        assertThat(writer.upsertedVouchers.map { it.id }).containsExactly("r1")
        assertThat(writer.deletedVouchers).containsExactly(localVoucherId)
        assertThat(writer.repointed).containsExactly("receipt:r1:r1")
    }

    @Test
    fun `po receive adopts server purchase voucher deleting divergent local voucher`(): Unit = runBlocking {
        val outbox = Outbox(); val state = State().also { it.link() }; val gw = Gateway(); val reader = Reader(); val writer = Writer()
        receiveFixture(outbox, reader)
        gw.script("createPurchaseOrderV2", applied(obj("""{"success":true,"po_number":"PO-9"}""")))
        gw.script("receivePurchaseOrderV2", applied(obj("""{"success":true,"receipt_number":2,"voucher_no":"PV-2","voucher_id":"srv-po-v"}""")))
        gw.rowsFor = { table, _, _, _ ->
            if (table == "vouchers") listOf(obj(
                """{"id":"srv-po-v","company_id":"$link","voucher_number":"PO-9","voucher_type":"Purchase","voucher_date":"2026-01-16","party_id":"p1","party_name":"Acme","total_amount":"200.00","source":"app"}""",
            )) else emptyList()
        }

        val report = engine(outbox, state, gw, reader, writer).runPushOnly()

        assertThat(report.acked).isEqualTo(2)
        assertThat(outbox.rows).isEmpty()
        assertThat(writer.upsertedVouchers.map { it.id }).containsExactly("srv-po-v")
        assertThat(writer.deletedVouchers).containsExactly("v-po-pr1")
        assertThat(writer.repointed).containsExactly("poreceipt:pr1:srv-po-v")
    }
}
